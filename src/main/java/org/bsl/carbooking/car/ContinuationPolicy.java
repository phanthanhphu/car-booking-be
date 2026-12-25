package org.bsl.carbooking.car;
import java.time.LocalDateTime;
/** Pure onward-leg constraints, independently testable. */
public final class ContinuationPolicy {
  private ContinuationPolicy() {}
  public static boolean sameStop(String a,String b){return a!=null&&!a.isBlank()&&a.equals(b);}
  public static boolean validWindow(LocalDateTime previousArrival,LocalDateTime pickup,LocalDateTime end,LocalDateTime now){return previousArrival!=null&&pickup!=null&&end!=null&&now!=null&&pickup.isAfter(now)&&!pickup.isBefore(previousArrival)&&end.isAfter(pickup);}
}
