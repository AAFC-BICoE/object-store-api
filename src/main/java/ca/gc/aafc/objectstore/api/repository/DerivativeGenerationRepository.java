package ca.gc.aafc.objectstore.api.repository;

import org.springframework.boot.info.BuildProperties;
import org.springframework.hateoas.RepresentationModel;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import tools.jackson.databind.ObjectMapper;
import com.toedter.spring.hateoas.jsonapi.JsonApiModelBuilder;

import ca.gc.aafc.dina.dto.JsonApiDto;
import ca.gc.aafc.dina.exception.ResourceNotFoundException;
import ca.gc.aafc.dina.jsonapi.JsonApiDocument;
import ca.gc.aafc.dina.repository.JsonApiModelAssistant;
import ca.gc.aafc.dina.security.auth.DinaAdminCUDAuthorizationService;
import ca.gc.aafc.objectstore.api.dto.DerivativeDto;
import ca.gc.aafc.objectstore.api.dto.DerivativeGenerationDto;
import ca.gc.aafc.objectstore.api.dto.ObjectStoreMetadataDto;
import ca.gc.aafc.objectstore.api.entities.Derivative;
import ca.gc.aafc.objectstore.api.entities.ObjectStoreMetadata;
import ca.gc.aafc.objectstore.api.service.DerivativeGenerationService;
import ca.gc.aafc.objectstore.api.service.ObjectStoreMetaDataService;

import static com.toedter.spring.hateoas.jsonapi.MediaTypes.JSON_API_VALUE;

import java.net.URI;
import java.util.Optional;
import java.util.Set;
import jakarta.transaction.Transactional;

/**
 * Administrative repository.
 * DINA_ADMIN role required.
 */
@RestController
@RequestMapping(value = "${dina.apiPrefix:}", produces = JSON_API_VALUE)
public class DerivativeGenerationRepository {

  private final DinaAdminCUDAuthorizationService authorizationService;
  private final ObjectStoreMetaDataService metadataService;
  private final DerivativeGenerationService derivativeGenerationService;

  private final JsonApiModelAssistant<DerivativeGenerationDto> jsonApiModelAssistant;
  private final ObjectMapper objMapper;

  public DerivativeGenerationRepository(DinaAdminCUDAuthorizationService authorizationService,
                                        ObjectStoreMetaDataService metadataService,
                                        DerivativeGenerationService derivativeGenerationService,
                                        BuildProperties buildProperties,
                                        ObjectMapper objMapper) {

    this.authorizationService = authorizationService;
    this.metadataService = metadataService;
    this.derivativeGenerationService = derivativeGenerationService;

    this.objMapper = objMapper;
    this.jsonApiModelAssistant = new JsonApiModelAssistant<>(buildProperties.getVersion());
  }

  @PostMapping(DerivativeGenerationDto.TYPENAME)
  @Transactional
  public ResponseEntity<RepresentationModel<?>> onCreate(@RequestBody JsonApiDocument postedDocument)
      throws ResourceNotFoundException {

    DerivativeGenerationDto dto = this.objMapper.convertValue(postedDocument.getAttributes(), DerivativeGenerationDto.class);

    authorizationService.authorizeCreate(dto);

    Derivative.DerivativeType requestedType = dto.getDerivativeType();
    if (requestedType != Derivative.DerivativeType.THUMBNAIL_IMAGE
      && requestedType != Derivative.DerivativeType.LARGE_IMAGE) {
      throw new IllegalArgumentException("DerivativeType can only be THUMBNAIL_IMAGE or LARGE_IMAGE");
    }

    if (requestedType == Derivative.DerivativeType.LARGE_IMAGE && dto.getDerivedFromType() != null) {
      throw new IllegalArgumentException("LARGE_IMAGE is always generated from the original file, derivedFromType not supported");
    }

    if (dto.getRotation() != null && dto.getRotation() % 90 != 0) {
      throw new IllegalArgumentException("rotation must be a multiple of 90");
    }

    ObjectStoreMetadata metadata = metadataService.findOne(dto.getMetadataUuid(),
      ObjectStoreMetadata.class, Set.of(ObjectStoreMetadata.DERIVATIVES_PROP));

    if (metadata == null) {
      throw ResourceNotFoundException.create(ObjectStoreMetadataDto.TYPENAME, dto.getMetadataUuid());
    }

    // A large image is always generated as a new derivative, even if some already exist.
    if (requestedType == Derivative.DerivativeType.LARGE_IMAGE) {
      Derivative largeImage = derivativeGenerationService.handleLargeImageGeneration(metadata, dto.getRotation());
      dto.setUuid(largeImage == null ? null : largeImage.getUuid());
      return createResponse(dto);
    }

    Optional<Derivative> existing = findDerivativeOfType(metadata, requestedType);

    // only thumbnails can be fixed
    if (existing.isPresent()) {
      derivativeGenerationService.fixIncompleteThumbnail(existing.get());
      dto.setUuid(existing.get().getUuid());
      return createResponse(dto);
    }

    // Check the source to use for the generation
    Derivative sourceDerivative = null;
    if (dto.getDerivedFromType() != null) {
      sourceDerivative = findDerivativeOfType(metadata, dto.getDerivedFromType())
        .orElseThrow(() -> new IllegalStateException("DerivedFromType not found for metadata"));
    }

    if (sourceDerivative != null) {
      derivativeGenerationService.handleThumbnailGeneration(sourceDerivative);
    } else {
      derivativeGenerationService.handleThumbnailGeneration(metadata);
    }

    metadataService.refresh(metadata);

    dto.setUuid(findDerivativeOfType(metadata, requestedType).map(Derivative::getUuid).orElse(null));
    return createResponse(dto);
  }

  private static Optional<Derivative> findDerivativeOfType(ObjectStoreMetadata metadata,
                                                           Derivative.DerivativeType type) {
    return metadata.getDerivatives().stream()
      .filter(d -> d.getDerivativeType() == type)
      .findFirst();
  }

  private ResponseEntity<RepresentationModel<?>> createResponse(DerivativeGenerationDto dto) {
    JsonApiDto<DerivativeGenerationDto> jsonApiDto = JsonApiDto.<DerivativeGenerationDto>builder()
      .dto(dto).build();
    JsonApiModelBuilder builder = this.jsonApiModelAssistant.createJsonApiModelBuilder(jsonApiDto);
    RepresentationModel<?> model = builder.build();
    // this will be available in data-export using that same uuid
    URI uri = URI.create(DerivativeDto.TYPENAME + "/" + dto.getUuid());
    return ResponseEntity.created(uri).body(model);
  }
}
