package org.bsl.carbooking.car;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import java.util.Locale;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.bsl.carbooking.exception.AppException;

/** Signed, expiring navigation links. Never usable as authentication credentials. */
@Service
public class CarApprovalLink {
    private static final Base64.Encoder ENC=Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder DEC=Base64.getUrlDecoder();
    private final byte[] secret;
    private final Clock clock;
    public CarApprovalLink(@Value("${app.jwt-secret:}") String configuredSecret,Clock clock){
        this.clock=clock;
        if(configuredSecret==null||configuredSecret.isBlank()){secret=new byte[32];new SecureRandom().nextBytes(secret);}
        else secret=configuredSecret.getBytes(StandardCharsets.UTF_8);
    }
    public record Claims(String bookingId,String email,String action) {}
    private static String normalize(String s){return s==null?"":s.trim().toLowerCase(Locale.ROOT);}
    private byte[] sign(String s){try{
        Mac mac=Mac.getInstance("HmacSHA256");mac.init(new SecretKeySpec(secret,"HmacSHA256"));
        return mac.doFinal(("car-email-approval-v1:"+s).getBytes(StandardCharsets.UTF_8));
    }catch(Exception e){throw new IllegalStateException("Cannot sign approval link",e);}}
    private static boolean actionValid(String action){return "approve".equals(action)||"reject".equals(action);}
    public String issue(String id,String email,String action){
        if(id==null||id.isBlank()||id.contains("\n")||normalize(email).isBlank()||normalize(email).contains("\n")||!actionValid(action))throw new IllegalArgumentException("Invalid approval link data");
        String payload=ENC.encodeToString((id+"\n"+normalize(email)+"\n"+action+"\n"+clock.instant().plus(Duration.ofDays(7)).getEpochSecond()).getBytes(StandardCharsets.UTF_8));
        return payload+"."+ENC.encodeToString(sign(payload));
    }
    public Claims verify(String token,String email){
        String[] fields;
        long expires;
        try{
            if(token==null||token.length()>4096)throw new IllegalArgumentException();
            String[] parts=token.split("\\.",-1);
            if(parts.length!=2||!MessageDigest.isEqual(sign(parts[0]),DEC.decode(parts[1])))throw new IllegalArgumentException();
            fields=new String(DEC.decode(parts[0]),StandardCharsets.UTF_8).split("\n",-1);
            if(fields.length!=4||fields[0].isBlank()||fields[1].isBlank()||!actionValid(fields[2]))throw new IllegalArgumentException();
            expires=Long.parseLong(fields[3]);
        }catch(RuntimeException e){throw AppException.badRequest("APPROVAL_LINK_INVALID","This approval link is invalid. Open Manager Approvals to review the request.");}
        if(clock.instant().getEpochSecond()>=expires)throw AppException.badRequest("APPROVAL_LINK_EXPIRED","This approval link has expired. Open Manager Approvals to review the request.");
        if(!fields[1].equals(normalize(email)))throw AppException.forbidden("Sign in with the designated approver's company account.");
        return new Claims(fields[0],fields[1],fields[2]);
    }
    public String url(String root,String id,String email,String action){
        root=root==null?"":root.trim();
        if(!CarMailTemplateRenderer.validUrl(root))return "";
        // Fragment keeps the token out of the initial server request and ordinary HTTP access logs.
        if(java.net.URI.create(root).getRawQuery()!=null||java.net.URI.create(root).getRawFragment()!=null)return "";
        return root.replaceAll("/+$","")+"/email-car-approval#token="+issue(id,email,action);
    }
}
