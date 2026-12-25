package org.bsl.carbooking.car;

import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.Version;
import org.springframework.data.mongodb.core.mapping.Document;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** A proposed change never reserves the vehicle or edits any of the live bookings. */
@Document("car_join_proposals")
public class JoinProposal {
    @Id public String id;
    @Version public Long version;
    public String sourceId, submittedBy, reviewerId, state, reasonCode;
    public CarDtos.JoinTripRequest request;
    public DispatchPlanView plan;
    public List<String> requesterIds;

    boolean current(Map<String,CarBooking> rows,LocalDateTime now){
        if(!"PENDING".equals(state)||!plan.arrivalAt().isAfter(now))return false;
        for(var entry:plan.versions().entrySet()){
            CarBooking b=rows.get(entry.getKey());
            if(b==null||b.startedAt!=null||b.adminDeletedAt!=null||!Objects.equals(b.version,entry.getValue())||
               !(b.status==CarBookingStatus.ASSIGNED||b.status==CarBookingStatus.APPROVED||b.status==CarBookingStatus.PENDING_ASSIGNMENT))
                return false;
        }
        // An unchanged target may have accepted additional riders without a version bump.
        return rows.values().stream().noneMatch(b->(b.status==CarBookingStatus.ASSIGNED||b.status==CarBookingStatus.IN_PROGRESS)
            &&!plan.versions().containsKey(b.id)&&plan.versions().keySet().stream().map(rows::get)
            .anyMatch(m->m.status==CarBookingStatus.ASSIGNED&&key(m).equals(key(b))));
    }
    private static String key(CarBooking b){return b.tripId==null||b.tripId.isBlank()?b.id:b.tripId;}
    DispatchPlanView view(boolean canReview){
        var p=plan;
        return new DispatchPlanView(p.tripId(),id,p.anchorId(),p.vehicle(),p.driver(),p.departureAt(),p.arrivalAt(),
            p.route(),p.members(),p.versions(),state,p.submittedAt(),p.reviewedAt(),p.reviewer(),p.reason(),canReview,
            p.plannedStops(),p.returnArrangements());
    }
}
