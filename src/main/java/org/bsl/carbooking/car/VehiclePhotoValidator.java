package org.bsl.carbooking.car;

import org.bsl.carbooking.exception.AppException;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.ImageWriteParam;
import javax.imageio.IIOImage;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Base64;
import java.util.Iterator;

/** Validate and re-encode a bounded JPEG. Never persist supplied URLs, SVG or arbitrary files. */
final class VehiclePhotoValidator {
    private static final int MAX_BYTES = 300_000;
    private VehiclePhotoValidator() {}
    // Reuse the same image limits and metadata stripping for driver photos.
    static String normalizeDriver(String base64) {
        try { return normalize(base64); }
        catch (AppException e) {
            if (!"INVALID_VEHICLE_PHOTO".equals(e.getCode())) throw e;
            throw AppException.badRequest("INVALID_DRIVER_PHOTO", "Upload a valid JPEG driver photo (up to 300 KB after resizing).");
        }
    }
    static String normalize(String base64) {
        if (base64.isEmpty()) return null;
        if (base64.length() > 400_000) throw invalid();
        try {
            byte[] bytes = Base64.getDecoder().decode(base64);
            if (bytes.length < 4 || bytes.length > MAX_BYTES || (bytes[0]&255)!=255 || (bytes[1]&255)!=216) throw invalid();
            try (var in = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
                Iterator<ImageReader> readers = ImageIO.getImageReaders(in);
                if (!readers.hasNext()) throw invalid();
                ImageReader reader = readers.next();
                try {
                    if (!"JPEG".equalsIgnoreCase(reader.getFormatName())) throw invalid();
                    reader.setInput(in, true, true);
                    int w=reader.getWidth(0), h=reader.getHeight(0);
                    if (w<1 || h<1 || w>1200 || h>800 || (long)w*h>960_000) throw invalid();
                    BufferedImage image=reader.read(0);
                    if(image==null) throw invalid();
                    BufferedImage rgb=new BufferedImage(w,h,BufferedImage.TYPE_INT_RGB);
                    var graphics=rgb.createGraphics();
                    try { graphics.drawImage(image,0,0,null); } finally { graphics.dispose(); }
                    return encodeBoundedJpeg(rgb);
                } finally {reader.dispose();}
            }
        } catch (IOException | IllegalArgumentException e) {throw invalid();}
    }
    // Re-encode without supplied metadata, starting at high quality and enforcing the same byte limit.
    private static String encodeBoundedJpeg(BufferedImage rgb) throws IOException {
        var writers=ImageIO.getImageWritersByFormatName("jpeg");
        if(!writers.hasNext()) throw invalid();
        var writer=writers.next();
        try {
            for(float quality : new float[]{0.95f,0.92f,0.90f,0.85f,0.80f,0.75f,0.65f,0.55f,0.40f,0.30f,0.20f,0.10f}) {
                ByteArrayOutputStream out=new ByteArrayOutputStream();
                try(var stream=new MemoryCacheImageOutputStream(out)) {
                    writer.setOutput(stream);
                    ImageWriteParam param=writer.getDefaultWriteParam();
                    param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                    param.setCompressionQuality(quality);
                    writer.write(null,new IIOImage(rgb,null,null),param);
                    stream.flush();
                } finally { writer.reset(); }
                if(out.size()<=MAX_BYTES) return Base64.getEncoder().encodeToString(out.toByteArray());
            }
            throw invalid();
        } finally { writer.dispose(); }
    }
    private static AppException invalid(){return AppException.badRequest("INVALID_VEHICLE_PHOTO","Upload a valid JPEG vehicle photo (up to 300 KB after resizing).");}
}
