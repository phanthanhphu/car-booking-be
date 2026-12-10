package org.bsl.carbooking.car;
import java.util.*;
import org.bsl.carbooking.car.CarDtos.PassengerDetail;
import org.bsl.carbooking.exception.AppException;

/** Remove a specific roster entry, never infer an identity from a seat count. */
final class PassengerRemovalPolicy {
  private PassengerRemovalPolicy() {}
  static boolean unstarted(CarBooking b){return b.adminDeletedAt==null&&b.startedAt==null&&b.status!=null&&switch(b.status){case PENDING_APPROVAL, APPROVED, PENDING_ASSIGNMENT, ASSIGNED -> true;default -> false;};}
  static void requireUnstarted(CarBooking b){if(!unstarted(b))throw AppException.conflict("INVALID_STATUS","Passengers can only be removed before the trip starts.");}
  static List<PassengerDetail> roster(CarBooking b){
    if(b.passengerDetails==null||b.passengerDetails.size()!=b.passengers||b.passengerDetails.stream().anyMatch(p->p==null||p.fullName()==null||p.fullName().isBlank()))throw AppException.conflict("PASSENGER_DETAILS_MISSING","The passenger roster is incomplete. Record the passenger details before removing a person.");
    return b.passengerDetails;
  }
  static List<PassengerDetail> without(CarBooking b,int index){
    requireUnstarted(b);var rows=roster(b);
    if(index<0||index>=rows.size())throw AppException.badRequest("INVALID_PASSENGER_INDEX","Passenger not found. Refresh and try again.");
    if(rows.size()<=1)throw AppException.conflict("LAST_PASSENGER","Cannot remove the last passenger. Cancel the request instead.");
    var result=new ArrayList<>(rows);result.remove(index);return List.copyOf(result);
  }
  /** Return leg may already have been edited separately. Only remove an unambiguous match. */
  static int linkedIndex(CarBooking source,CarBooking target,int index){
    var from=roster(source);var to=roster(target);
    if(from.equals(to))return index;
    PassengerDetail selected=from.get(index);int found=-1;
    for(int i=0;i<to.size();i++)if(Objects.equals(selected,to.get(i))){
      if(found!=-1||Collections.frequency(from,selected)>1)throw AppException.conflict("RETURN_PASSENGER_AMBIGUOUS","Return roster differs. Review both passenger lists before removing this person.");found=i;
    }
    // A differing roster may contain a modified entry for the same person. Never guess.
    if(found<0)throw AppException.conflict("RETURN_PASSENGER_MISMATCH","Return roster differs. Review both passenger lists before removing this person.");
    return found;
  }
}
