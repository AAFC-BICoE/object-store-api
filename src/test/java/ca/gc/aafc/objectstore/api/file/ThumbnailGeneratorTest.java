package ca.gc.aafc.objectstore.api.file;

import ca.gc.aafc.objectstore.api.config.MediaTypeConfiguration;
import com.google.common.io.Resources;
import org.apache.tika.mime.MimeTypeException;
import org.junit.jupiter.api.Test;

import java.io.FileInputStream;
import java.io.IOException;
import java.net.URISyntaxException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class ThumbnailGeneratorTest {

  private static final MediaTypeDetectionStrategy MTDS = new MediaTypeDetectionStrategy(new MediaTypeConfiguration());

  @Test
  public void thumbnailSupported_whenCr2_isSupportedIsFalse() throws URISyntaxException, MimeTypeException, IOException {
    try (FileInputStream fis = new FileInputStream(
        Resources.getResource("sample2CR2.CR2").toURI().getPath())) {

      MediaTypeDetectionStrategy.MediaTypeDetectionResult mtdr = MTDS.detectMediaType(fis,
          "image/x-canon-cr2", "sample2CR2.CR2");

      assertFalse(ThumbnailGenerator.isSupported(mtdr.getDetectedMediaType().toString()));
    }
  }

  @Test
  public void thumbnailSupported_whenTiff_isSupportedIsTrue() throws URISyntaxException, MimeTypeException, IOException {
    try (FileInputStream fis = new FileInputStream(
        Resources.getResource("Snow_1964_NARA_558864.tif").toURI().getPath())) {

      MediaTypeDetectionStrategy.MediaTypeDetectionResult mtdr = MTDS.detectMediaType(fis,
          "image/tiff", "Snow_1964_NARA_558864.tif");

      assertEquals("image/tiff", mtdr.getDetectedMediaType().toString());
      assertTrue(ThumbnailGenerator.isSupported(mtdr.getDetectedMediaType().toString()));
    }
  }
}
