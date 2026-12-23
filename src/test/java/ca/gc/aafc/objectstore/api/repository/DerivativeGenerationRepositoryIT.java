package ca.gc.aafc.objectstore.api.repository;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.security.NoSuchAlgorithmException;
import java.util.Optional;
import java.util.UUID;
import javax.imageio.ImageIO;
import jakarta.inject.Inject;
import jakarta.persistence.criteria.Predicate;

import org.apache.tika.mime.MimeTypeException;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ResourceLoader;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;

import ca.gc.aafc.dina.exception.ResourceNotFoundException;
import ca.gc.aafc.dina.jsonapi.JsonApiDocument;
import ca.gc.aafc.dina.jsonapi.JsonApiDocuments;
import ca.gc.aafc.dina.repository.JsonApiModelAssistant;
import ca.gc.aafc.dina.testsupport.jsonapi.JsonAPITestHelper;
import ca.gc.aafc.objectstore.api.BaseIntegrationTest;
import ca.gc.aafc.objectstore.api.config.AsyncOverrideConfig;
import ca.gc.aafc.objectstore.api.dto.DerivativeGenerationDto;
import ca.gc.aafc.objectstore.api.entities.Derivative;
import ca.gc.aafc.objectstore.api.entities.ObjectStoreMetadata;
import ca.gc.aafc.objectstore.api.file.FileController;
import ca.gc.aafc.objectstore.api.file.LargeImageGenerator;
import ca.gc.aafc.objectstore.api.image.ImageConverter;
import ca.gc.aafc.objectstore.api.storage.FileStorage;
import ca.gc.aafc.objectstore.api.testsupport.factories.DerivativeFactory;
import ca.gc.aafc.objectstore.api.testsupport.factories.MultipartFileFactory;
import ca.gc.aafc.objectstore.api.testsupport.factories.ObjectStoreMetadataFactory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests the on-demand derivative generation endpoint (DerivativeGenerationRepository) for thumbnails.
 * Each test checks that a missing thumbnail can be recovered in two scenarios:
 * 1) the thumbnail entity exists but its file is missing from storage (the file is regenerated),
 * 2) the thumbnail entity itself is missing (a new thumbnail entity and file are created).
 * AsyncOverrideConfig is imported so automatic thumbnail generation runs synchronously.
 */
@Import(AsyncOverrideConfig.class)
public class DerivativeGenerationRepositoryIT extends BaseIntegrationTest {

  private static final String BUCKET_NAME = "derivative-generation-it-bucket";

  @Inject
  private ResourceLoader resourceLoader;

  @Inject
  private FileController fileController;

  @Inject
  private FileStorage fileStorage;

  @Inject
  private DerivativeGenerationRepository derivativeGenerationRepository;

  /**
   * The thumbnail is generated from a derivative (a jpg) of a non-image original (a txt file),
   * so the generated thumbnail is linked to the derivative rather than to the metadata.
   */
  @Test
  public void derivativeGeneration_generatedFromDerivativeThumbnailMissing_generationSucceed()
    throws IOException, MimeTypeException, NoSuchAlgorithmException, ResourceNotFoundException {

    // setup original file (txt file)
    MockMultipartFile originalMultipart = MultipartFileFactory.createMockMultipartFile(
      resourceLoader, "testfile.txt", MediaType.TEXT_PLAIN_VALUE);

    var uploadResponse = fileController.handleFileUpload(originalMultipart, BUCKET_NAME);
    UUID objectUploadUuid = JsonApiModelAssistant.extractUUIDFromRepresentationModelLink(uploadResponse);

    ObjectStoreMetadata acDerivedFrom = ObjectStoreMetadataFactory.newObjectStoreMetadata()
      .fileIdentifier(objectUploadUuid).build();
    objectStoreMetaDataService.create(acDerivedFrom);

    // setup derivative (jpg of the txt file)
    MockMultipartFile derivativeMultipart = MultipartFileFactory.createMockMultipartFile(
      resourceLoader, "testfile.jpg", MediaType.IMAGE_JPEG_VALUE);

    var derivativeUploadResponse = fileController.handleDerivativeUpload(derivativeMultipart, BUCKET_NAME);
    UUID derivativeObjectUploadUuid = JsonApiModelAssistant.extractUUIDFromRepresentationModelLink(derivativeUploadResponse);

    Derivative derivative = DerivativeFactory.newDerivative(acDerivedFrom, derivativeObjectUploadUuid).build();
    derivativeService.create(derivative);

    // make sure the thumbnail exists
    Derivative thumbResult = findThumbnailByGeneratedFromDerivative(derivative)
      .orElseGet(() -> Assertions.fail("A derivative for a thumbnail should of been generated"));
    UUID firstThumbnailUUID = thumbResult.getUuid();

    // Scenario 1: the thumbnail entity exists but not the file
    // delete the file directly in the FileStorage but keep the entity
    fileStorage.deleteFile(thumbResult.getBucket(), thumbResult.getInternalFilename(), true);

    JsonApiDocument docToCreate = JsonApiDocuments.createJsonApiDocument(
      null, DerivativeGenerationDto.TYPENAME,
      JsonAPITestHelper.toAttributeMap(DerivativeGenerationDto.builder()
        .metadataUuid(acDerivedFrom.getUuid())
        .derivativeType(Derivative.DerivativeType.THUMBNAIL_IMAGE)
        .derivedFromType(Derivative.DerivativeType.LARGE_IMAGE).build()));

    derivativeGenerationRepository.onCreate(docToCreate);

    assertTrue(fileStorage.getFileInfo(thumbResult.getBucket(), thumbResult.getInternalFilename(), true).isPresent());

    // Scenario 2: thumbnail entity doesn't exist
    // delete the derivative entity
    derivativeService.delete(thumbResult);
    derivativeService.refresh(derivative);
    assertTrue(findThumbnailByGeneratedFromDerivative(derivative).isEmpty());


    docToCreate = JsonApiDocuments.createJsonApiDocument(
      null, DerivativeGenerationDto.TYPENAME,
      JsonAPITestHelper.toAttributeMap(DerivativeGenerationDto.builder()
      .metadataUuid(acDerivedFrom.getUuid())
      .derivativeType(Derivative.DerivativeType.THUMBNAIL_IMAGE)
      .derivedFromType(Derivative.DerivativeType.LARGE_IMAGE).build()));

      derivativeGenerationRepository.onCreate(docToCreate);

    Derivative thumbResult2 = findThumbnailByGeneratedFromDerivative(derivative)
      .orElseGet(() -> Assertions.fail("A derivative for a thumbnail should of been generated"));
    assertNotEquals(firstThumbnailUUID, thumbResult2.getUuid());
    assertTrue(fileStorage.getFileInfo(thumbResult2.getBucket(), thumbResult2.getInternalFilename(), true).isPresent());
  }

  /**
   * The thumbnail is generated directly from the uploaded image (a jpg) of the metadata.
   */
  @Test
  public void derivativeGeneration_ThumbnailMissing_generationSucceed()
    throws IOException, MimeTypeException, NoSuchAlgorithmException, ResourceNotFoundException {

    MockMultipartFile multipartUpload = MultipartFileFactory.createMockMultipartFile(
      resourceLoader, "testfile.jpg", MediaType.IMAGE_JPEG_VALUE);

    var uploadResponse = fileController.handleFileUpload(multipartUpload, BUCKET_NAME);
    UUID objectUploadUuid = JsonApiModelAssistant.extractUUIDFromRepresentationModelLink(uploadResponse);

    ObjectStoreMetadata osMetadata = ObjectStoreMetadataFactory.newObjectStoreMetadata()
      .bucket(BUCKET_NAME)
      .fileIdentifier(objectUploadUuid).build();
    objectStoreMetaDataService.create(osMetadata);

    // make sure the thumbnail exists
    Derivative thumbResult = derivativeGenerationService.findThumbnailDerivativeForMetadata(osMetadata)
      .orElseGet(() -> Assertions.fail("A derivative for a thumbnail should of been generated"));
    UUID firstThumbnailUUID = thumbResult.getUuid();

    // Scenario 1: the thumbnail entity exists but not the file
    // delete the file directly in the FileStorage but keep the entity
    fileStorage.deleteFile(thumbResult.getBucket(), thumbResult.getInternalFilename(), true);

    // force refresh since it is done in asyn
    derivativeService.refresh(osMetadata);

    JsonApiDocument docToCreate = JsonApiDocuments.createJsonApiDocument(
      null, DerivativeGenerationDto.TYPENAME,
      JsonAPITestHelper.toAttributeMap(DerivativeGenerationDto.builder()
        .metadataUuid(osMetadata.getUuid())
        .derivativeType(Derivative.DerivativeType.THUMBNAIL_IMAGE)
        .build()));
    derivativeGenerationRepository.onCreate(docToCreate);

    assertTrue(fileStorage.getFileInfo(thumbResult.getBucket(), thumbResult.getInternalFilename(), true).isPresent());

    // Scenario 2: thumbnail entity doesn't exist
    // delete the derivative entity
    derivativeService.delete(thumbResult);
    derivativeService.refresh(osMetadata);
    assertTrue(derivativeGenerationService.findThumbnailDerivativeForMetadata(osMetadata).isEmpty());

    docToCreate = JsonApiDocuments.createJsonApiDocument(
      null, DerivativeGenerationDto.TYPENAME,
      JsonAPITestHelper.toAttributeMap(DerivativeGenerationDto.builder()
        .metadataUuid(osMetadata.getUuid())
        .derivativeType(Derivative.DerivativeType.THUMBNAIL_IMAGE)
        .build()));
    derivativeGenerationRepository.onCreate(docToCreate);

    Derivative thumbResult2 = derivativeGenerationService.findThumbnailDerivativeForMetadata(osMetadata)
      .orElseGet(() -> Assertions.fail("A derivative for a thumbnail should of been generated"));
    assertNotEquals(firstThumbnailUUID, thumbResult2.getUuid());
    assertTrue(fileStorage.getFileInfo(thumbResult2.getBucket(), thumbResult2.getInternalFilename(), true).isPresent());
  }

  /**
   * A tiff image is supported: the thumbnail is generated automatically on metadata creation.
   */
  @Test
  public void derivativeGeneration_tiffImage_thumbnailGenerated()
    throws IOException, MimeTypeException, NoSuchAlgorithmException {

    MockMultipartFile multipartUpload = MultipartFileFactory.createMockMultipartFile(
      resourceLoader, "Snow_1964_NARA_558864.tif", "image/tiff");

    var uploadResponse = fileController.handleFileUpload(multipartUpload, BUCKET_NAME);
    UUID objectUploadUuid = JsonApiModelAssistant.extractUUIDFromRepresentationModelLink(uploadResponse);

    ObjectStoreMetadata osMetadata = ObjectStoreMetadataFactory.newObjectStoreMetadata()
      .bucket(BUCKET_NAME)
      .dcFormat("image/tiff")
      .fileExtension(".tif")
      .fileIdentifier(objectUploadUuid).build();
    objectStoreMetaDataService.create(osMetadata);

    Derivative thumbResult = derivativeGenerationService.findThumbnailDerivativeForMetadata(osMetadata)
      .orElseGet(() -> Assertions.fail("A derivative for a thumbnail should of been generated"));
    assertTrue(fileStorage.getFileInfo(thumbResult.getBucket(), thumbResult.getInternalFilename(), true).isPresent());
  }

  /**
   * A large image is generated from the original jpg. Skipped if ImageMagick is not available.
   */
  @Test
  public void derivativeGeneration_largeImage_generationSucceed()
    throws IOException, MimeTypeException, NoSuchAlgorithmException, ResourceNotFoundException {

    Assumptions.assumeTrue(ImageConverter.isToolAvailable(), "ImageMagick 7 not available");

    MockMultipartFile multipartUpload = MultipartFileFactory.createMockMultipartFile(
      resourceLoader, "testfile.jpg", MediaType.IMAGE_JPEG_VALUE);

    var uploadResponse = fileController.handleFileUpload(multipartUpload, BUCKET_NAME);
    UUID objectUploadUuid = JsonApiModelAssistant.extractUUIDFromRepresentationModelLink(uploadResponse);

    ObjectStoreMetadata osMetadata = ObjectStoreMetadataFactory.newObjectStoreMetadata()
      .bucket(BUCKET_NAME)
      .fileIdentifier(objectUploadUuid).build();
    objectStoreMetaDataService.create(osMetadata);

    JsonApiDocument docToCreate = JsonApiDocuments.createJsonApiDocument(
      null, DerivativeGenerationDto.TYPENAME,
      JsonAPITestHelper.toAttributeMap(DerivativeGenerationDto.builder()
        .metadataUuid(osMetadata.getUuid())
        .derivativeType(Derivative.DerivativeType.LARGE_IMAGE)
        .build()));
    derivativeGenerationRepository.onCreate(docToCreate);

    derivativeService.refresh(osMetadata);
    Derivative large = osMetadata.getDerivatives().stream()
      .filter(d -> d.getDerivativeType() == Derivative.DerivativeType.LARGE_IMAGE)
      .findFirst()
      .orElseGet(() -> Assertions.fail("A derivative for a large image should of been generated"));
    assertTrue(fileStorage.getFileInfo(large.getBucket(), large.getInternalFilename(), true).isPresent());

    // a second request adds another large image
    derivativeGenerationRepository.onCreate(docToCreate);
    derivativeService.refresh(osMetadata);
    assertEquals(2, osMetadata.getDerivatives().stream()
      .filter(d -> d.getDerivativeType() == Derivative.DerivativeType.LARGE_IMAGE).count());
  }

  /**
   * A large image is generated from a raw CR2 file, which can only be read by ImageMagick.
   * The output must be a jpg limited to the large image max dimension.
   */
  @Test
  public void derivativeGeneration_largeImageFromCr2_generationSucceed()
    throws IOException, MimeTypeException, NoSuchAlgorithmException, ResourceNotFoundException {

    Assumptions.assumeTrue(ImageConverter.isToolAvailable(), "ImageMagick 7 not available");

    MockMultipartFile multipartUpload = MultipartFileFactory.createMockMultipartFile(
      resourceLoader, "sample2CR2.CR2", "image/x-canon-cr2");

    var uploadResponse = fileController.handleFileUpload(multipartUpload, BUCKET_NAME);
    UUID objectUploadUuid = JsonApiModelAssistant.extractUUIDFromRepresentationModelLink(uploadResponse);

    ObjectStoreMetadata osMetadata = ObjectStoreMetadataFactory.newObjectStoreMetadata()
      .bucket(BUCKET_NAME)
      .dcFormat("image/x-canon-cr2")
      .fileExtension(".CR2")
      .fileIdentifier(objectUploadUuid).build();
    objectStoreMetaDataService.create(osMetadata);

    JsonApiDocument docToCreate = JsonApiDocuments.createJsonApiDocument(
      null, DerivativeGenerationDto.TYPENAME,
      JsonAPITestHelper.toAttributeMap(DerivativeGenerationDto.builder()
        .metadataUuid(osMetadata.getUuid())
        .rotation(270)
        .derivativeType(Derivative.DerivativeType.LARGE_IMAGE)
        .build()));
    derivativeGenerationRepository.onCreate(docToCreate);

    derivativeService.refresh(osMetadata);
    Derivative large = osMetadata.getDerivatives().stream()
      .filter(d -> d.getDerivativeType() == Derivative.DerivativeType.LARGE_IMAGE)
      .findFirst()
      .orElseGet(() -> Assertions.fail("A derivative for a large image should of been generated"));

    try (InputStream is = fileStorage.retrieveFile(large.getBucket(), large.getInternalFilename(), true)
      .orElseGet(() -> Assertions.fail("Large image file not found"))) {
      BufferedImage image = ImageIO.read(is);
      assertNotNull(image);
      // the landscape source is rotated to portrait
      assertTrue(image.getHeight() > image.getWidth());
      assertTrue(image.getWidth() <= LargeImageGenerator.LARGE_IMAGE_MAX_DIMENSION);
      assertTrue(image.getHeight() <= LargeImageGenerator.LARGE_IMAGE_MAX_DIMENSION);
    }
  }

  // Finds the thumbnail derivative that was generated from the given derivative, if any.
  private Optional<Derivative> findThumbnailByGeneratedFromDerivative(Derivative derivative) {
    return derivativeService.findAll(
        Derivative.class, (criteriaBuilder, derivativeRoot) -> new Predicate[]{
          criteriaBuilder.equal(derivativeRoot.get(Derivative.GENERATED_FROM_DERIVATIVE_PROP), derivative),
        }, null, 0, 1)
      .stream().findFirst();
  }

}
