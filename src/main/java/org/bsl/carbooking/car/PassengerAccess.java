package org.bsl.carbooking.car;
import java.util.*;
/** Passenger email is an invitation to read this booking, never proof of requester/approver authority. */
final class PassengerAccess {
    private PassengerAccess() {}
    static String email(String value){return value==null?"":value.trim().toLowerCase(Locale.ROOT);}
    static boolean validOptionalEmail(String value){
        String e=email(value);if(e.isEmpty())return true;
        int at=e.indexOf('@');return e.length()<=254&&at>0&&at<=64&&e.matches("[a-z0-9!#$%&'*+/=?^_`{|}~-]+(?:\\.[a-z0-9!#$%&'*+/=?^_`{|}~-]+)*@[a-z0-9](?:[a-z0-9-]*[a-z0-9])?(?:\\.[a-z0-9](?:[a-z0-9-]*[a-z0-9])?)+");
    }
    static Set<String> recipients(CarBooking b){
        Set<String> result=new LinkedHashSet<>();
        if(b.passengerDetails!=null)for(var p:b.passengerDetails){if(p!=null&&validOptionalEmail(p.email())&&!email(p.email()).isEmpty())result.add(email(p.email()));}
        result.remove(email(b.requesterEmail));return result;
    }
    static boolean canTrack(CarBooking b,String actorId,String actorEmail){return actorId!=null&&!Objects.equals(b.requesterId,actorId)&&!email(actorEmail).isEmpty()&&recipients(b).contains(email(actorEmail));}
    /** Allowlist: no approval metadata, internal notes, passenger emails or other passengers' IDs. */
    static CarBooking trackingView(CarBooking b){
        CarBooking v=new CarBooking();v.id=b.id;v.requesterName=b.requesterName;v.parentRequestId=b.parentRequestId;v.roundTrip=b.roundTrip;v.advanceScheduledReturn=b.advanceScheduledReturn;
        v.waypoints=b.waypoints;v.tripRoute=Boolean.TRUE.equals(b.dispatchApprovalPending)?null:b.tripRoute;v.pickupLocation=b.pickupLocation;v.destination=b.destination;v.pickupAt=b.pickupAt;v.returnAt=b.returnAt;v.requestedPickupAt=b.requestedPickupAt;v.requestedReturnAt=b.requestedReturnAt;if(!DispatchVisibility.pending(b)){v.pickupAt=PlannedStopPolicy.time(b.plannedStops,new TripRoutePolicy.Stop(b.pickupLocationId,b.pickupLocation).key(),false,b.pickupAt);v.returnAt=PlannedStopPolicy.time(b.plannedStops,new TripRoutePolicy.Stop(b.destinationId,b.destination).key(),true,b.returnAt);}
        v.passengers=b.passengers;v.status=b.status;v.vehicleId=b.vehicleId;v.assignedVehicleName=b.assignedVehicleName;v.assignedVehiclePlate=b.assignedVehiclePlate;v.assignedDriverName=b.assignedDriverName;v.assignedDriverPhone=b.assignedDriverPhone;
        v.proposedPickupAt=b.proposedPickupAt;v.proposedReturnAt=b.proposedReturnAt;v.responseDeadline=b.responseDeadline;v.waitingSince=b.waitingSince;v.preferredReturnAt=b.preferredReturnAt;v.selfReturnAt=b.selfReturnAt;
        v.dispatchApprovalPending=b.dispatchApprovalPending;if(Boolean.TRUE.equals(b.dispatchApprovalPending)){v.vehicleId=null;v.assignedVehicleName=null;v.assignedVehiclePlate=null;v.assignedDriverName=null;v.assignedDriverPhone=null;}
        v.assignedAt=b.assignedAt;v.startedAt=b.startedAt;v.startedAutomatically=b.startedAutomatically;v.completedAt=b.completedAt;v.cancelledAt=b.cancelledAt;v.createdAt=b.createdAt;v.updatedAt=b.updatedAt;v.adminDeletedAt=b.adminDeletedAt;
        DispatchVisibility.redact(v,b);return v;
    }
}
