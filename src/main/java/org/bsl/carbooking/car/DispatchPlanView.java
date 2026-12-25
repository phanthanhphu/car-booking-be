package org.bsl.carbooking.car;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
/** Immutable trip snapshot. Decisions are against the entire member/version map. */
public record DispatchPlanView(String tripId,String submissionId,String anchorId,String vehicle,String driver,
    LocalDateTime departureAt,LocalDateTime arrivalAt,List<String> route,List<Member> members,
    Map<String,Long> versions,String state,LocalDateTime submittedAt,LocalDateTime reviewedAt,String reviewer,String reason,boolean canReview,List<PlannedStopPolicy.Moment> plannedStops,List<ReturnArrangement> returnArrangements) {
  public record ReturnArrangement(String requestId,String requester,String pickup,String destination,String vehicle,String driver,LocalDateTime pickupAt,LocalDateTime arrivalAt) {}
  public record Member(String id,String requester,String pickup,String destination,int passengers,String purpose,Boolean joining) {
    public Member(String id,String requester,String pickup,String destination,int passengers,String purpose){
      this(id,requester,pickup,destination,passengers,purpose,null);
    }
  }
}
