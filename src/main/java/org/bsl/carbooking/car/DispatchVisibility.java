package org.bsl.carbooking.car;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;

/** Reservation state is internal until the dispatch plan is actually submitted and approved. */
final class DispatchVisibility {
    private DispatchVisibility() {}
    static boolean pending(CarBooking b){return Boolean.TRUE.equals(b.dispatchApprovalPending)||Boolean.TRUE.equals(b.dispatchDraft);}
    static boolean reviewedAssignment(CarBooking b){
        return b.status==CarBookingStatus.ASSIGNED&&!pending(b)&&b.startedAt==null&&b.adminDeletedAt==null
            &&Boolean.TRUE.equals(b.dispatchEverApproved)&&b.dispatchReviewedAt!=null&&present(b.dispatchReviewedById);
    }
    // Direction is relative to each requester. A one-way passenger may ride an approved return.
    static String joinReason(List<CarBooking> target,List<CarBooking> incoming,
                             LocalDateTime departure,LocalDateTime end,
                             boolean routeChanged,boolean scheduleChanged,boolean stopsChanged){
        if(routeChanged)return "ROUTE";
        if(scheduleChanged)return "TIME";
        if(stopsChanged)return "STOPS";
        if(target.isEmpty()||incoming.isEmpty()||!target.stream().allMatch(DispatchVisibility::reviewedAssignment))
            return "UNREVIEWED";
        if(target.stream().anyMatch(b->!Objects.equals(b.pickupAt,departure)||!Objects.equals(b.returnAt,end)))
            return "TIME";
        if(incoming.stream().anyMatch(b->(Boolean.TRUE.equals(b.specialRequest)||Boolean.TRUE.equals(b.operationalDispatchRequest))
                &&!Boolean.TRUE.equals(b.dispatchEverApproved)))return "SPECIAL";
        return "UNCHANGED";
    }
    static boolean joinRequiresReview(List<CarBooking> target,List<CarBooking> incoming,LocalDateTime departure,
                                      LocalDateTime end,boolean routeChanged,boolean scheduleChanged){
        return !"UNCHANGED".equals(joinReason(target,incoming,departure,end,routeChanged,scheduleChanged,false));
    }
    static boolean submitted(CarBooking b){
        return b.status==CarBookingStatus.ASSIGNED && Boolean.TRUE.equals(b.dispatchApprovalPending)
            && !Boolean.TRUE.equals(b.dispatchDraft)
            && (present(b.dispatchSubmissionId)||present(b.dispatchSubmittedById)||b.dispatchSubmittedAt!=null);
    }
    private static boolean present(String s){return s!=null&&!s.isBlank();}
    static boolean draft(CarBooking b){return b.status==CarBookingStatus.ASSIGNED&&pending(b)&&!submitted(b);}
    static CarBooking publicView(CarBooking source){
        if(!pending(source)&&source.continuationPredecessorIds==null&&source.plannedStops==null)return source;
        CarBooking b=source.detachedView();
        b.continuationPredecessorIds=null;
        redact(b,source);
        // Public booking times belong to this passenger leg, not the vehicle reservation.
        if(!pending(source)&&source.plannedStops!=null){
            b.pickupAt=PlannedStopPolicy.time(source.plannedStops,new TripRoutePolicy.Stop(source.pickupLocationId,source.pickupLocation).key(),false,source.pickupAt);
            b.returnAt=PlannedStopPolicy.time(source.plannedStops,new TripRoutePolicy.Stop(source.destinationId,source.destination).key(),true,source.returnAt);
        }
        return b;
    }
    /** Also used on the allowlisted passenger response. */
    static void redact(CarBooking b,CarBooking source){
        if(!pending(source))return;
        boolean draft=draft(source);
        b.dispatchApprovalPending=true;b.dispatchDraft=draft;
        if(draft)b.status=CarBookingStatus.APPROVED;
        b.vehicleId=null;b.driverId=null;b.assignedVehicleName=null;b.assignedVehiclePlate=null;
        b.assignedDriverName=null;b.assignedDriverPhone=null;b.assignedAt=null;b.assignmentNote=null;
        b.sameReturnResources=null;b.confirmedReturnPickupAt=null;b.confirmedReturnArrivalAt=null;b.tripId=null;b.tripRoute=null;b.plannedStops=null;b.runningJoinKind=null;b.continuationOfTripId=null;b.continuationPredecessorIds=null;b.preferredVehicleId=null;b.preferredDriverId=null;
        b.dispatchSubmissionId=null;b.dispatchApproverId=null;b.dispatchSubmittedById=null;
        b.dispatchReviewedById=null;b.dispatchReviewedAt=null;b.dispatchReviewNote=null;
    }
    static CarBooking internalView(CarBooking source){
        if(!draft(source)||Boolean.TRUE.equals(source.dispatchDraft)&&Boolean.TRUE.equals(source.dispatchApprovalPending))return source;
        CarBooking b=source.detachedView();b.dispatchDraft=true;b.dispatchApprovalPending=true;return b;
    }
}
