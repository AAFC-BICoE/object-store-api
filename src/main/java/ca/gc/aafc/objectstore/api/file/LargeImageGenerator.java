package ca.gc.aafc.objectstore.api.file;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.UUID;

import lombok.NonNull;
import lombok.extern.log4j.Log4j2;
import org.apache.commons.io.FilenameUtils;
import org.apache.commons.lang3.StringUtils;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import ca.gc.aafc.objectstore.api.MainConfiguration;
import ca.gc.aafc.objectstore.api.entities.DcType;
import ca.gc.aafc.objectstore.api.image.ImageConverter;
import ca.gc.aafc.objectstore.api.image.ImageOperationService;
import ca.gc.aafc.objectstore.api.storage.FileStorage;

/**
 * Generates LARGE_IMAGE derivative files (reduced size jpg) using ImageMagick.
 */
@Service
@Log4j2
public class LargeImageGenerator {

  public static final int LARGE_IMAGE_MAX_DIMENSION = 4320;
  public static final int LARGE_IMAGE_QUALITY = 85;
  public static final String LARGE_IMAGE_EXTENSION = ".jpg";
  public static final DcType LARGE_IMAGE_DC_TYPE = DcType.IMAGE;
  public static final String LARGE_IMAGE_DC_FORMAT = MediaType.IMAGE_JPEG_VALUE;

  private final FileStorage fileStorage;
  private final ImageOperationService imageOperationService;

  public LargeImageGenerator(FileStorage fileStorage, ImageOperationService imageOperationService) {
    this.fileStorage = fileStorage;
    this.imageOperationService = imageOperationService;
  }

  @Async(MainConfiguration.DINA_THREAD_POOL_BEAN_NAME)
  public void generateLargeImage(
    @NonNull UUID derivativeFileIdentifier,
    @NonNull String sourceFilename,
    @NonNull String sourceBucket,
    boolean isSourceDerivative,
    Integer rotation
  ) {
    String fileName = derivativeFileIdentifier + LARGE_IMAGE_EXTENSION;
    String sourceExtension = "." + FilenameUtils.getExtension(sourceFilename);

    try (
      InputStream originalFile = fileStorage
        .retrieveFile(sourceBucket, sourceFilename, isSourceDerivative)
        .orElseThrow(() -> new IllegalArgumentException("file not found: " + sourceFilename));
      ByteArrayOutputStream os = new ByteArrayOutputStream()
    ) {
      imageOperationService.magick(originalFile, sourceExtension, os, LARGE_IMAGE_EXTENSION,
        LARGE_IMAGE_QUALITY, rotation, LARGE_IMAGE_MAX_DIMENSION);

      try (ByteArrayInputStream largeImage = new ByteArrayInputStream(os.toByteArray())) {
        fileStorage.storeFile(sourceBucket, fileName, true, LARGE_IMAGE_DC_FORMAT, largeImage);
      }
    } catch (IOException e) {
      log.warn(() -> "A large image could not be generated for file " + sourceFilename, e);
    }
  }

  public static boolean isSupported(String fileType) {
    return ImageConverter.isToolAvailable() && StringUtils.startsWith(fileType, "image/");
  }
}
