package org.bsl.carbooking.car;

import org.bsl.carbooking.exception.AppException;
import org.bsl.carbooking.model.MailTemplateCustomization;
import org.bsl.carbooking.repository.MailTemplateCustomizationRepository;
import org.springframework.stereotype.Service;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.util.*;
import java.time.LocalDateTime;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

@Service
public class CarMailTemplateService {
    private static final Logger log=LoggerFactory.getLogger(CarMailTemplateService.class);
    private final MailTemplateCustomizationRepository repository;
    public CarMailTemplateService(MailTemplateCustomizationRepository repository){this.repository=repository;}
    public record Editor(String event,String audience,boolean customized,Map<String,String> fields,List<String> tokens,CarMailTemplateRenderer.Rendered preview){}
    private static CarMailTemplateRenderer.Event event(String id){return CarMailTemplateRenderer.EVENTS.stream().filter(e->e.id().equals(id)).findFirst().orElseThrow(()->AppException.badRequest("INVALID_CAR_MAIL_EVENT","Unknown car mail event."));}
    private static String key(String id){return "CAR_TEMPLATE_"+id;}
    public Editor editor(String id,String root){var e=event(id);var stored=repository.findById(key(id));var fields=CarMailTemplateRenderer.merge(id,stored.map(MailTemplateCustomization::getFields).orElse(null));return new Editor(id,e.audience(),stored.isPresent(),fields,CarMailTemplateRenderer.TOKENS,sample(e,fields,root));}
    public Editor save(String id,Map<String,String> draft,String root){event(id);validate(id,draft);var fields=CarMailTemplateRenderer.merge(id,draft);repository.save(new MailTemplateCustomization(key(id),fields));return editor(id,root);}
    public Editor reset(String id,String root){event(id);repository.deleteById(key(id));return editor(id,root);}
    public CarMailTemplateRenderer.Rendered preview(String id,Map<String,String> draft,String root){var e=event(id);validate(id,draft);return sample(e,draft,root);}
    private void validate(String id,Map<String,String> draft){try{CarMailTemplateRenderer.validate(id,draft);}catch(IllegalArgumentException e){throw AppException.badRequest("INVALID_CAR_MAIL_TEMPLATE",e.getMessage());}}
    public static String link(String root,String action,String id){root=root==null?"":root.trim();if(!CarMailTemplateRenderer.validUrl(root)||id==null||java.net.URI.create(root).getRawQuery()!=null||java.net.URI.create(root).getRawFragment()!=null)return "";String result=root.replaceAll("/+$","")+action+(action.contains("?")?"&booking=":"?booking=")+URLEncoder.encode(id,StandardCharsets.UTF_8);return CarMailTemplateRenderer.validUrl(result)?result:"";}
    private static CarMailTemplateRenderer.Rendered sample(CarMailTemplateRenderer.Event e,Map<String,String> fields,String root){
        CarBooking b=new CarBooking();b.id="SAMPLE-001";b.requesterName="Sample Requester";b.requesterEmail="requester@example.com";b.managerEmail="manager@example.com";b.department="IT";b.pickupLocation="BSL Factory — Main Gate, Sample Industrial Park";b.destination="Youngone Office — Sample Office Street";b.purpose="Attend a business meeting.";b.passengers=6;
        b.pickupAt=LocalDateTime.of(2026,11,26,8,0);b.returnAt=b.pickupAt.plusHours(3);b.status=CarBookingStatus.valueOf(e.status());b.roundTrip=false;if(Set.of("ASSIGNED","COMPLETED","CANCELLED").contains(b.status.name()))b.assignedAt=b.pickupAt.minusDays(1);
        if(Set.of("ASSIGNED","DRIVER_ASSIGNED","DRIVER_REASSIGNED","DRIVER_CANCELLED","SCHEDULE_UPDATED","COMPLETED").contains(e.id())){b.assignedVehicleName="Toyota Innova";b.assignedVehiclePlate="29A-56789";b.assignedDriverName="Sample Driver";b.assignedDriverPhone="0900000002";}
        if(b.status==CarBookingStatus.REJECTED)b.managerNote=e.message();
        if(b.status==CarBookingStatus.UNABLE_TO_ASSIGN||b.status==CarBookingStatus.CANCELLED)b.closedReason=e.message();
        if(b.status==CarBookingStatus.PENDING_ASSIGNMENT){b.pendingReason="No vehicle available.";b.responseDeadline=LocalDateTime.of(2026,11,25,17,0);b.proposedPickupAt=b.pickupAt.plusHours(2);b.proposedReturnAt=b.returnAt.plusHours(2);if(e.id().equals("PROPOSAL_DECLINED")){b.proposedPickupAt=null;b.proposedReturnAt=null;b.pendingReason="Requester declined the suggested time.";}}
        // No live booking data is used in preview. A sample URL illustrates the button if not yet configured.
        String base=root!=null&&CarMailTemplateRenderer.validUrl(root.trim())?root.trim():"https://example.com";
        if(CarMailTemplateRenderer.usesReviewLayout(e.id())){b.passengerDetails=List.of(new CarDtos.PassengerDetail("Sample Requester","IT"),new CarDtos.PassengerDetail("Sample Passenger","HR"));b.passengers=2;}
        var tokens=CarMailTemplateRenderer.tokens(b,e.heading(),e.message(),link(base,e.action(),b.id),base);
        return CarMailTemplateRenderer.browserPreview(CarMailTemplateRenderer.render(e.id(),fields,tokens));
    }
    public CarMailTemplateRenderer.Rendered render(CarBooking b,String id,String heading,String message,String action,String root){return render(b,id,heading,message,action,root,null);}
    public CarMailTemplateRenderer.Rendered render(CarBooking b,String id,String heading,String message,String action,String root,String recipientName){return render(b,id,heading,message,action,root,recipientName,"");}
    public CarMailTemplateRenderer.Rendered render(CarBooking b,String id,String heading,String message,String action,String root,String recipientName,String additionalTripDetails){
        Map<String,String> fields=null;
        try{fields=repository.findById(key(id)).map(MailTemplateCustomization::getFields).orElse(null);}catch(RuntimeException e){log.warn("Cannot read car email customization; using defaults for {}",id,e);}
        var tokens=CarMailTemplateRenderer.tokens(b,heading,message,link(root,action,b.id),root);
        if(recipientName!=null)tokens.put("recipientName",recipientName);
        if(additionalTripDetails!=null&&!additionalTripDetails.isBlank())tokens.put("additionalTripDetails",additionalTripDetails);
        return CarMailTemplateRenderer.render(id,fields,tokens);
    }
}
