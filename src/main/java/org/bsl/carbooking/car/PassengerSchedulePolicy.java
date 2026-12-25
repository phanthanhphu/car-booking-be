package org.bsl.carbooking.car;

import java.text.Normalizer;
import java.util.*;
import org.bsl.carbooking.car.CarDtos.PassengerDetail;

/** Identity of the traveller, not the owner of the request. */
final class PassengerSchedulePolicy {
  private PassengerSchedulePolicy() {}
  record Identity(String employeeId,String email,String name,String department,String legacyOwner) {}
  private static String norm(String s){return s==null?"":Normalizer.normalize(s,Normalizer.Form.NFC).strip().replaceAll("\\s+"," ").toLowerCase(Locale.ROOT);}
  static List<Identity> identities(List<PassengerDetail> rows,String ownerId,String ownerName,String ownerEmail,String department){
    if(rows==null||rows.isEmpty()){
      // Legacy/recurring records have no manifest. Only the known owner can be checked.
      return List.of(new Identity("",norm(ownerEmail),norm(ownerName),norm(department),norm(ownerId)));
    }
    return rows.stream().filter(Objects::nonNull).map(p->new Identity(norm(p.employeeId()),norm(p.email()),norm(p.fullName()),norm(p.department()),"")).toList();
  }
  static List<Identity> identities(CarBooking b){return identities(b.passengerDetails,b.requesterId,b.requesterName,b.requesterEmail,b.department);}
  private static boolean present(String a,String b){return !a.isEmpty()&&!b.isEmpty();}
  private static boolean equal(String a,String b){return present(a,b)&&a.equals(b);}
  static boolean same(Identity a,Identity b){
    if(present(a.legacyOwner(),b.legacyOwner()))return equal(a.legacyOwner(),b.legacyOwner());
    if(equal(a.employeeId(),b.employeeId())||equal(a.email(),b.email()))return true;
    // Distinct known IDs/emails must not be treated as identical merely because names match.
    if(present(a.employeeId(),b.employeeId())||present(a.email(),b.email()))return false;
    return equal(a.name(),b.name())&&(!present(a.department(),b.department())||equal(a.department(),b.department()));
  }
  static boolean windowsOverlap(java.time.LocalDateTime a,java.time.LocalDateTime b,java.time.LocalDateTime c,java.time.LocalDateTime d){return a!=null&&b!=null&&c!=null&&d!=null&&a.isBefore(b)&&c.isBefore(d)&&a.isBefore(d)&&c.isBefore(b);}
  static boolean overlaps(List<Identity> a,List<Identity> b){return a.stream().anyMatch(x->b.stream().anyMatch(y->same(x,y)));}
  static boolean hasDuplicates(List<Identity> rows){
    for(int i=0;i<rows.size();i++)for(int j=0;j<i;j++)if(same(rows.get(i),rows.get(j)))return true;
    return false;
  }
}
