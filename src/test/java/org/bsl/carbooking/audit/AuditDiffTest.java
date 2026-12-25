package org.bsl.carbooking.audit;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
class AuditDiffTest {
 @Test void changedFieldsOnly(){var changes=AuditDiff.between(Map.of("status","OLD","same",1),Map.of("status","NEW","same",1));assertEquals(List.of(new AuditDiff.Change("status","OLD","NEW")),changes);}
 @Test void credentialAndMailBodyNeverRetained(){var changes=AuditDiff.between(Map.of("passwordHash","old-hash","htmlBody","approval-secret"),Map.of("passwordHash","new-hash","htmlBody","new-secret"));assertEquals(2,changes.size());assertTrue(changes.stream().allMatch(c->"[REDACTED]".equals(c.before())&&"[REDACTED]".equals(c.after())));}
 @Test void nestedCredentialRedacted(){var changes=AuditDiff.between(null,Map.of("profile",Map.of("name","A","apiKey","hidden")));assertTrue(changes.get(0).after().contains("[REDACTED]"));assertFalse(changes.get(0).after().contains("hidden"));}
 @Test void deletesRetainPreviousValues(){var changes=AuditDiff.between(Map.of("active",true),null);assertEquals(List.of(new AuditDiff.Change("active","true",null)),changes);}
 @Test void imagePayloadOmitted(){assertEquals("[BINARY OMITTED]",AuditDiff.between(null,Map.of("photoUrl","data:image/png;base64,abc")).get(0).after());}
 @Test void approvalTokenUrlRedacted(){var c=AuditDiff.between(null,Map.of("url","https://example.test/?token=secret123&x=1")).get(0);assertFalse(c.after().contains("secret123"));}
}
