package org.bsl.carbooking.car;
import java.util.*;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.bsl.carbooking.car.RunningJoinPolicy.Kind.*;
class RunningJoinPolicyTest {
  private final Map<String,Integer> ranks=Map.of("1",1,"2",2,"3",3,"4",4);
  private RunningJoinPolicy.Kind kind(String a,String b,String c,String d){return RunningJoinPolicy.classify(List.of(a,b),List.of(c,d),ranks);}
  @Test void posterAndRunningCases(){assertEquals(OVERLAP,kind("1","3","1","3"));assertEquals(OVERLAP,kind("1","3","1","2"));assertEquals(OVERLAP,kind("1","3","2","3"));assertEquals(OVERLAP,kind("1","4","2","3"));assertEquals(EXTENSION,kind("1","3","2","4"));assertEquals(ONWARD,kind("1","2","2","3"));assertEquals(OVERLAP,kind("4","1","3","1"));assertEquals(ONWARD,kind("1","3","3","1"));assertNull(kind("1","3","2","1"));assertNull(kind("2","4","1","3"));}
  @Test void unconfiguredAndContradictory(){assertNull(RunningJoinPolicy.classify(List.of("1","3"),List.of("2","3"),Map.of()));assertNull(RunningJoinPolicy.classify(List.of("1","3","2"),List.of("2","3"),ranks));assertEquals(ONWARD,RunningJoinPolicy.classify(List.of("1","2"),List.of("2","3"),Map.of()));}
  @Test void windowAndExistingStopApproval(){var n=LocalDateTime.of(2026,12,16,13,0);var a=n.plusHours(1);var b=n.plusHours(2);assertTrue(RunningJoinPolicy.validWindow(OVERLAP,a,b,a.plusMinutes(30),b,n));assertFalse(RunningJoinPolicy.validWindow(OVERLAP,a,b,a.plusMinutes(30),b.plusMinutes(1),n));assertTrue(RunningJoinPolicy.validWindow(EXTENSION,a,b,a.plusMinutes(30),b.plusMinutes(1),n));assertFalse(RunningJoinPolicy.validWindow(ONWARD,a,b,a.plusMinutes(30),b,n));assertTrue(RunningJoinPolicy.isSubsequence(List.of("1","2","3"),List.of("2","3")));assertFalse(RunningJoinPolicy.isSubsequence(List.of("1","3"),List.of("2","3")));}
}
