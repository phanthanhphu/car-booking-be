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
  @Test void portraitAcceptedAndRemainsBounded() throws Exception {
    String result=VehiclePhotoValidator.normalizeDriver(image("jpg",640,800));
    byte[] bytes=Base64.getDecoder().decode(result);
    assertTrue(bytes.length<=300_000);
    var decoded=ImageIO.read(new java.io.ByteArrayInputStream(bytes));
    assertEquals(640,decoded.getWidth());assertEquals(800,decoded.getHeight());
  }
  @Test void detailedJpegStaysWithinLimit() throws Exception {
    var img=new BufferedImage(640,800,BufferedImage.TYPE_INT_RGB);
    var rng=new java.util.Random(42);
    for(int y=0;y<800;y++)for(int x=0;x<640;x++)img.setRGB(x,y,rng.nextInt(1<<24));
    var out=new ByteArrayOutputStream();
    var writer=ImageIO.getImageWritersByFormatName("jpeg").next();
    try(var stream=new javax.imageio.stream.MemoryCacheImageOutputStream(out)) {
      writer.setOutput(stream);var param=writer.getDefaultWriteParam();
      param.setCompressionMode(javax.imageio.ImageWriteParam.MODE_EXPLICIT);param.setCompressionQuality(.5f);
      writer.write(null,new javax.imageio.IIOImage(img,null,null),param);stream.flush();
    } finally {writer.dispose();}
    assertTrue(out.size()<=300_000);
    String result=VehiclePhotoValidator.normalizeDriver(Base64.getEncoder().encodeToString(out.toByteArray()));
    assertTrue(Base64.getDecoder().decode(result).length<=300_000);
  }
  @Test void invalidDriverUsesDriverErrorCode() {
    assertEquals("INVALID_DRIVER_PHOTO",assertThrows(AppException.class,()->VehiclePhotoValidator.normalizeDriver("bad!")).getCode());
  }
}
