package org.bsl.carbooking.car;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import org.bsl.carbooking.car.CarDtos.PassengerDetail;
class PassengerSchedulePolicyTest {
  private static List<PassengerSchedulePolicy.Identity> p(String owner,PassengerDetail... rows){return PassengerSchedulePolicy.identities(List.of(rows),owner,"Owner",owner+"@example.com","IT");}
  @Test void checksTravellerRatherThanOwner(){
    var b=p("A",new PassengerDetail("B","IT","B1",null));
    assertFalse(PassengerSchedulePolicy.overlaps(b,p("A",new PassengerDetail("C","IT","C1",null))));
    assertTrue(PassengerSchedulePolicy.overlaps(b,p("D",new PassengerDetail("Other name","IT","b1",null))));
    assertFalse(PassengerSchedulePolicy.overlaps(b,p("D",new PassengerDetail("B","IT","C1",null))));
  }
  @Test void checksEmailAndNameFallback(){
    assertTrue(PassengerSchedulePolicy.overlaps(p("A",new PassengerDetail("B","IT",null,"b@example.com")),p("C",new PassengerDetail("Other","IT",null," B@EXAMPLE.COM "))));
    assertTrue(PassengerSchedulePolicy.overlaps(p("A",new PassengerDetail("B","IT")),p("C",new PassengerDetail(" b ","it"))));
    assertFalse(PassengerSchedulePolicy.overlaps(p("A",new PassengerDetail("B","IT")),p("C",new PassengerDetail("B","HR"))));
  }
  @Test void handlesLegacyAndDuplicates(){
    assertTrue(PassengerSchedulePolicy.overlaps(p("A"),p("A")));
    assertFalse(PassengerSchedulePolicy.overlaps(p("A"),p("B")));
    assertTrue(PassengerSchedulePolicy.overlaps(p("A"),p("B",new PassengerDetail("Other","IT",null,"a@example.com"))));
    assertTrue(PassengerSchedulePolicy.hasDuplicates(p("A",new PassengerDetail("B","IT","B1",null),new PassengerDetail("Other","IT","B1",null))));
  }
  @Test void passengerLegWindowsOnlyConflictWhenTheyActuallyOverlap(){
    var start=java.time.LocalDateTime.of(2026,12,16,10,30);
    var transfer=start.plusHours(4);var end=transfer.plusMinutes(90);
    assertFalse(PassengerSchedulePolicy.windowsOverlap(start,transfer,transfer,end));
    assertTrue(PassengerSchedulePolicy.windowsOverlap(start,transfer,transfer.minusMinutes(1),end));
    assertFalse(PassengerSchedulePolicy.windowsOverlap(transfer,end,start,transfer));
  }
}
