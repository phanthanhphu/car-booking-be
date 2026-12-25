package org.bsl.carbooking.car;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.*;
import org.bsl.carbooking.exception.AppException;
import org.bsl.carbooking.model.*;
import org.bsl.carbooking.service.NotificationService;
import org.springframework.stereotype.Service;

@Service
public class CarLocationSuggestionService {
    private final CarLocationSuggestionRepository suggestions;
    private final CarLocationService locations;
    private final CarBookingWriteGate gate;
    private final NotificationService notifications;
    private final Clock clock;
    public CarLocationSuggestionService(CarLocationSuggestionRepository suggestions,CarLocationService locations,CarBookingWriteGate gate,NotificationService notifications,Clock clock){
        this.suggestions=suggestions;this.locations=locations;this.gate=gate;this.notifications=notifications;this.clock=clock;
    }
    private void requester(User u){if(u==null||!u.isEnabled()||u.getRole()==null||u.getRole().isReadOnly())throw AppException.forbidden("Permission to request a location is required.");}
    private void admin(User u){if(u==null||!u.isEnabled()||u.getRole()!=Role.ADMIN)throw AppException.forbidden("Admin permission required.");}
    private static String clean(String s){return s==null?"":s.trim().replaceAll("\\s+"," ");}
    public List<CarLocationSuggestion> pending(User u){admin(u);return suggestions.findByStatusOrderByCreatedAtAsc("PENDING");}
    public CarLocationSuggestion submit(String kind,String note,User u){
        requester(u);
        if(!"PICKUP".equals(kind)&&!"DESTINATION".equals(kind))throw AppException.badRequest("INVALID_LOCATION_KIND","Choose pickup or destination.");
        String value=clean(note);
        if(value.isBlank()||value.length()>500)throw AppException.badRequest("INVALID_LOCATION_NOTE","Enter a location note (max 500 characters).");
        return gate.execute(()->{
            var duplicate=suggestions.findByRequesterIdAndStatus(u.getId(),"PENDING").stream().filter(x->kind.equals(x.kind)&&value.equalsIgnoreCase(x.note)).findFirst();
            if(duplicate.isPresent())return duplicate.get();
            var item=new CarLocationSuggestion();item.requesterId=u.getId();item.requesterName=u.getFullName();item.requesterEmail=u.getEmail();item.kind=kind;item.note=value;item.createdAt=LocalDateTime.now(clock);
            var saved=suggestions.save(item);
            notifications.notifyAdminsExcept(null,NotificationType.CAR_LOCATION_REQUESTED,"New location request","A user requested a new "+kind.toLowerCase(Locale.ROOT)+" location. Verify the address before adding it.","CAR_LOCATION_SUGGESTION",saved.id,"/car-locations");
            return saved;
        });
    }
    public CarLocationSuggestion resolve(String id,Long version,String decision,String locationId,String note,User u){
        admin(u);
        if(!"APPROVED".equals(decision)&&!"REJECTED".equals(decision))throw AppException.badRequest("INVALID_LOCATION_DECISION","Choose approve or reject.");
        String reason=clean(note);
        if(reason.length()>500||("REJECTED".equals(decision)&&reason.isBlank()))throw AppException.badRequest("INVALID_LOCATION_REASON","Enter a rejection reason (max 500 characters).");
        return gate.execute(()->{
            var item=suggestions.findById(id).orElseThrow(()->AppException.notFound("Location request not found."));
            if(!"PENDING".equals(item.status)||version==null||!Objects.equals(item.version,version))throw AppException.conflict("STALE_LOCATION_REQUEST","Location request changed. Refresh and try again.");
            if("APPROVED".equals(decision)){
                if(locationId==null||locationId.isBlank())throw AppException.badRequest("LOCATION_REQUIRED","Select a verified location first.");
                var verified=locations.resolve(locationId,"PICKUP".equals(item.kind));
                item.locationId=verified.id;item.locationLabel=verified.label();
            }
            item.status=decision;item.resolutionNote=reason;item.resolvedBy=u.getId();item.resolvedAt=LocalDateTime.now(clock);
            var saved=suggestions.save(item);
            boolean approved="APPROVED".equals(decision);
            notifications.notifyUser(item.requesterId,NotificationType.CAR_LOCATION_RESOLVED,approved?"Location available":"Location request declined",approved?"You can now select "+item.locationLabel+" when booking a car.":"Reason: "+reason,"CAR_LOCATION_SUGGESTION",saved.id,"/new-car-request");
            return saved;
        });
    }
}
