package org.bsl.carbooking.car;

import org.bsl.carbooking.model.User;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import static org.bsl.carbooking.car.CarBookingStatus.*;

/** Calendar presentation only: does not grant access to booking details or writes. */
final class SharedCalendarPolicy {
  static final List<CarBookingStatus> STATUSES=List.of(PENDING_APPROVAL,APPROVED,PENDING_ASSIGNMENT,ASSIGNED,IN_PROGRESS,COMPLETED);
  private SharedCalendarPolicy() {}
  static boolean visible(CarBooking b,LocalDateTime from,LocalDateTime to){
    if(b==null || b.id==null || b.adminDeletedAt!=null || b.selfReturnAt!=null || b.status==null || !STATUSES.contains(b.status)
        || b.pickupAt==null || b.returnAt==null || !b.returnAt.isAfter(b.pickupAt)
        || !b.pickupAt.isBefore(to) || !b.returnAt.isAfter(from))return false;
    // A flexible return is a waiting passenger, not a scheduled calendar slot.
    return b.parentRequestId==null || (b.status!=APPROVED && b.status!=PENDING_ASSIGNMENT)
        || (Boolean.TRUE.equals(b.advanceScheduledReturn) && b.requestedPickupAt!=null && b.requestedReturnAt!=null);
  }
  private static String key(String type,String id){
    return id==null || id.isBlank()?null:UUID.nameUUIDFromBytes(("calendar:"+type+":"+id).getBytes(StandardCharsets.UTF_8)).toString();
  }
  static String displayStatus(CarBooking b,LocalDateTime now){
    if(DispatchVisibility.draft(b))return "APPROVED";
    if(b.status==ASSIGNED&&DispatchVisibility.pending(b))return "PENDING_DISPATCH_APPROVAL";
    if(b.status==COMPLETED && Boolean.TRUE.equals(b.roundTrip) && b.parentRequestId==null)return "OUTBOUND_COMPLETED";
    if(b.status==PENDING_ASSIGNMENT && (b.proposedPickupAt!=null || b.proposedReturnAt!=null)){
      boolean expired=b.responseDeadline==null || !b.responseDeadline.isAfter(now) || b.proposedPickupAt==null || !b.proposedPickupAt.isAfter(now);
      return expired?"PROPOSAL_EXPIRED":"AWAITING_USER_CONFIRMATION";
    }
    return b.status.name();
  }
  static CarDtos.CalendarEntry entry(CarBooking b,User user,boolean canRead,LocalDateTime now){
    String display=displayStatus(b,now);
    b=DispatchVisibility.publicView(b);
    return new CarDtos.CalendarEntry(key("booking",b.id),key("trip",b.tripId),Objects.equals(b.requesterId,user.getId()),
        canRead && b.vehicleId!=null&&!Boolean.TRUE.equals(b.dispatchApprovalPending)?b.id:null,canRead?b.requesterName:null,canRead?b.purpose:null,
        b.passengers,b.pickupLocation,b.destination,b.pickupAt,b.returnAt,b.status,display,
        Boolean.TRUE.equals(b.dispatchApprovalPending)?null:b.assignedVehiclePlate,Boolean.TRUE.equals(b.dispatchApprovalPending)?null:b.assignedVehicleName,Boolean.TRUE.equals(b.dispatchApprovalPending)?null:b.assignedDriverName,b.startedAt,b.completedAt,b.startedAutomatically);
  }
}
