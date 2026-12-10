package org.bsl.carbooking.car;

import org.bsl.carbooking.model.MailTemplateCustomization;
import org.bsl.carbooking.repository.MailTemplateCustomizationRepository;
import org.bsl.carbooking.exception.AppException;
import org.junit.jupiter.api.Test;
import java.time.LocalDateTime;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CarMailTemplateServiceTest {
    @Test void separateEventsAndSavedTemplateUsedByDelivery(){
        var repository=mock(MailTemplateCustomizationRepository.class);
        Map<String,MailTemplateCustomization> db=new HashMap<>();
        when(repository.findById(anyString())).thenAnswer(i->Optional.ofNullable(db.get(i.getArgument(0))));
        when(repository.save(any(MailTemplateCustomization.class))).thenAnswer(i->{MailTemplateCustomization doc=i.getArgument(0);db.put(doc.getId(),doc);return doc;});
        doAnswer(i->{db.remove(i.getArgument(0));return null;}).when(repository).deleteById(anyString());
        var service=new CarMailTemplateService(repository);
        service.save("SUBMITTED",Map.of("subject","Confirmed: {requesterName}","intro","{message}\n{purpose}"),"https://example.com");
        CarBooking b=new CarBooking();b.id="b1";b.requesterName="Real Person";b.purpose="<img src=x onerror=alert(1)>";b.pickupAt=LocalDateTime.of(2026,11,26,8,0);
        var mail=service.render(b,"SUBMITTED","Car request submitted","Sent to manager","/my-car-bookings","https://example.com");
        assertEquals("Confirmed: Real Person",mail.subject());assertTrue(mail.html().contains("Sent to manager"));assertTrue(mail.html().contains("&lt;img"));assertFalse(mail.html().contains("<img src=x"));assertTrue(mail.html().contains("cid:"+CarMailTemplateRenderer.BRAND_ICON_CID));assertTrue(mail.html().contains("width=\"620\""));assertTrue(mail.html().contains("/my-car-bookings?booking=b1"));
        assertFalse(service.editor("MANAGER_REVIEW","").customized());
        assertTrue(service.editor("SUBMITTED","").customized());
        assertFalse(service.reset("SUBMITTED","").customized());
        assertEquals("[Car Booking] Car request submitted",service.render(b,"SUBMITTED","Car request submitted","Sent","/my-car-bookings","").subject());
    }
    @Test void validatesUnknownFieldsTokensAndUnsafeLinks(){
        var service=new CarMailTemplateService(mock(MailTemplateCustomizationRepository.class));
        assertThrows(AppException.class,()->service.preview("SUBMITTED",Map.of("buttonUrl","javascript:alert(1)"),""));
        assertThrows(AppException.class,()->service.preview("SUBMITTED",Map.of("subject","{unknown}"),""));
        assertThrows(AppException.class,()->service.preview("SUBMITTED",Map.of("subject","x\r\ny"),""));
        assertThrows(AppException.class,()->service.preview("SUBMITTED",Map.of("notAField","x"),""));
        assertThrows(AppException.class,()->service.editor("ROOM_CREATED",""));
    }
    @Test void everyEventHasPreviewAndDriverDoesNotRequireLogin(){
        var service=new CarMailTemplateService(mock(MailTemplateCustomizationRepository.class));
        for(var event:CarMailTemplateRenderer.EVENTS){var result=service.preview(event.id(),Map.of(),"");assertFalse(result.subject().isBlank());assertTrue(result.html().contains("TRIP DETAILS"));assertTrue(result.html().contains("data:image/png;base64,"));assertTrue(result.html().contains("width=\"620\""));}
        assertFalse(service.preview("DRIVER_ASSIGNED",Map.of(),"").html().contains("href="));
    }
    @Test void everyEventUsesCompactLocationLayoutWhenRouteIsShown(){
        var service=new CarMailTemplateService(mock(MailTemplateCustomizationRepository.class));
        for(var event:CarMailTemplateRenderer.EVENTS){
            var result=service.preview(event.id(),Map.of("routeLabel","Route","routeValue","{route}"),"https://example.com");
            assertTrue(result.html().contains("font-weight:700;overflow-wrap:anywhere;'>BSL Factory</div>"),event.id());
            assertTrue(result.html().contains("font-weight:400;overflow-wrap:anywhere;'>Main Gate, Sample Industrial Park</div>"),event.id());
            assertTrue(result.html().contains("font-weight:400;overflow-wrap:anywhere;'>Sample Office Street</div>"),event.id());
        }
    }
}
