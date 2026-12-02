package org.bsl.carbooking.car;
import org.bsl.carbooking.exception.AppException;
import org.junit.jupiter.api.Test;
import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.Base64;
import static org.junit.jupiter.api.Assertions.*;
class VehiclePhotoValidatorTest {
  static String image(String type,int width,int height) throws Exception {
    var image=new BufferedImage(width,height,BufferedImage.TYPE_INT_RGB);
    var out=new ByteArrayOutputStream();ImageIO.write(image,type,out);return Base64.getEncoder().encodeToString(out.toByteArray());
  }
  @Test void jpegAccepted() throws Exception {assertNotNull(VehiclePhotoValidator.normalize(image("jpg",960,600)));}
  @Test void emptyRestoresDefault(){assertNull(VehiclePhotoValidator.normalize(""));}
  @Test void invalidBase64Rejected(){assertThrows(AppException.class,()->VehiclePhotoValidator.normalize("not-base64!"));}
  @Test void pngRejectedByServer() throws Exception {String png=image("png",10,10);assertThrows(AppException.class,()->VehiclePhotoValidator.normalize(png));}
  @Test void oversizedDimensionsRejected() throws Exception {String jpg=image("jpg",1201,10);assertThrows(AppException.class,()->VehiclePhotoValidator.normalize(jpg));}
  @Test void oversizedPayloadRejected(){assertThrows(AppException.class,()->VehiclePhotoValidator.normalize("A".repeat(400001)));}
}
