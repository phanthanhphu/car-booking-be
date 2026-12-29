package org.bsl.carbooking.car;
import jakarta.validation.Valid;
import org.bsl.carbooking.car.CarDtos.*;
import org.bsl.carbooking.service.AuthService;
import org.springframework.web.bind.annotation.*;
import java.util.List;
@RestController
@RequestMapping("/api/car-bookings")
public class CarBookingController {
  private final CarBookingService service;private final AuthService auth;private final CarLocationService locations;
  public CarBookingController(CarBookingService s,AuthService a,CarLocationService locations){service=s;auth=a;this.locations=locations;}
  @PostMapping public CarBooking create(@Valid @RequestBody LocationBookingRequest r){var actor=auth.current();service.requestPolicy(actor);return service.create(locations.resolveRequest(r),actor);}
  @PostMapping("/special") public CarBooking createSpecial(@Valid @RequestBody LocationBookingRequest r){return service.createSpecial(locations.resolveRequest(r),auth.current());}
  @GetMapping("/request-policy") public CarBookingService.RequestPolicy requestPolicy(){return service.requestPolicy(auth.current());}
  @GetMapping("/reporting-manager") public CarBookingService.ReportingManager reportingManager(){return service.reportingManager(auth.current());}
  @GetMapping("/calendar") public List<CalendarEntry> calendar(@RequestParam("start") String start){return service.calendar(start,auth.current());}
  @GetMapping("/shared") public List<CarBooking> shared(){return service.shared(auth.current());}
  @GetMapping("/mine") public List<CarBooking> mine(){return service.mine(auth.current());}
  @GetMapping("/manager") public List<CarBooking> manager(){return service.managerInbox(auth.current());}
  @GetMapping("/admin/pending-without-approver") public List<CarBooking> pendingWithoutApprover(){return service.pendingWithoutApprover(auth.current());}
  public record ReassignApproverRequest(String email,Long version) {}
  @PatchMapping("/{id}/reassign-approver") public CarBooking reassignApprover(@PathVariable("id") String id,@RequestBody ReassignApproverRequest req){return service.reassignApprover(id,req.email(),req.version(),auth.current());}
  @GetMapping("/admin") public List<CarBooking> admin(){return service.adminList(auth.current());}
  @GetMapping("/dashboard") public List<CarBooking> dashboard(){return service.dashboardList(auth.current());}
  public record TestResetRequest(String confirmation) {}
  @PostMapping("/admin/test-reset") public CarBookingService.TestResetResult resetTestData(@RequestBody TestResetRequest r){return service.clearTestBookingData(r.confirmation(),auth.current());}
  @GetMapping("/admin/progress")
  public CarBookingService.ProgressBoard progress(
      @RequestParam("from") @org.springframework.format.annotation.DateTimeFormat(iso=org.springframework.format.annotation.DateTimeFormat.ISO.DATE) java.time.LocalDate from,
      @RequestParam("to") @org.springframework.format.annotation.DateTimeFormat(iso=org.springframework.format.annotation.DateTimeFormat.ISO.DATE) java.time.LocalDate to){
    return service.progress(from,to,auth.current());
  }
  @GetMapping("/admin/dispatch") public CarBookingService.DispatchData dispatch(){return service.dispatchData(auth.current());}
  @GetMapping("/admin/requests") public CarBookingService.HistoryPage adminRequests(@RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="10") int size,@RequestParam(defaultValue="ALL") String status,@RequestParam(defaultValue="") String q,@RequestParam(defaultValue="activity") String order){return service.adminRequests(page,size,status,q,auth.current(),order);}
  @GetMapping("/admin/history") public CarBookingService.HistoryPage adminHistory(@RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="10") int size,@RequestParam(defaultValue="ALL") String status,@RequestParam(defaultValue="") String q,@RequestParam(defaultValue="activity") String order){return service.adminHistory(page,size,status,q,auth.current(),order);}
  @GetMapping("/admin/trip-history") public TripHistoryQuery.TripPage tripHistory(@RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="10") int size,@RequestParam(defaultValue="CLOSED") String status,@RequestParam(defaultValue="") String q,@RequestParam(defaultValue="activity") String order){return service.tripHistory(page,size,status,q,auth.current(),order);}
  @GetMapping("/{id}") public CarBooking read(@PathVariable String id){return service.read(id,auth.current());}
  @GetMapping("/{id}/completed-details")
  public CarBookingService.ClosedDetails closedDetails(@PathVariable String id){
    return service.closedDetails(id,auth.current());
  }
  @PatchMapping("/{id}/completed-details")
  public CarBooking correctCompleted(@PathVariable String id,@RequestBody CarBookingService.ClosedCorrection r){
    return service.correctCompleted(id,r,auth.current());
  }
  @PatchMapping("/{id}/expenses")
  public CarBooking updateExpenses(@PathVariable String id,@Valid @RequestBody CarDtos.TripExpenses r){
    return service.updateTripExpenses(id,r,auth.current());
  }
  @GetMapping("/{id}/timeline") public CarBookingService.TimelineView timeline(@PathVariable String id){return service.timeline(id,auth.current());}
  @PatchMapping("/{id}/timeline") public CarBookingService.TimelineView updateTimeline(@PathVariable String id,@RequestBody CarBookingService.TimelineUpdate req){return service.updateTimeline(id,req,auth.current());}
  @GetMapping("/{id}/vehicle-photo") public CarBookingService.VehiclePhoto vehiclePhoto(@PathVariable String id){return service.bookingVehiclePhoto(id,auth.current());}
  @GetMapping("/{id}/history") public List<CarAuditEvent> history(@PathVariable String id){return service.history(id,auth.current());}
  @PatchMapping("/{id}/edit") public CarBooking edit(@PathVariable String id,@Valid @RequestBody EditBookingRequest r){return service.edit(id,locations.resolveRequest(r.request()),r.version(),auth.current());}
  @PatchMapping("/{id}/remove-passenger") public CarBooking removePassenger(@PathVariable String id,@Valid @RequestBody RemovePassengerRequest r){return service.removePassenger(id,r,auth.current());}
  @PatchMapping("/{id}/reschedule") public CarBooking reschedule(@PathVariable String id,@Valid @RequestBody RescheduleRequest r){return service.reschedule(id,r,auth.current());}
  @PatchMapping("/{id}/approve") public CarBooking approve(@PathVariable String id,@RequestBody ApprovalDecisionRequest r){return service.approve(id,auth.current(),r.version());}
  @PatchMapping("/{id}/reject") public CarBooking reject(@PathVariable String id,@RequestBody ApprovalDecisionRequest r){return service.reject(id,r.reason(),auth.current(),r.version());}
  public record DispatchVersions(java.util.Map<String,Long> versions,String reviewerId) {}
  @GetMapping("/{id}/dispatch-reviewers") public List<CarBookingService.DispatchReviewer> dispatchReviewers(@PathVariable String id){return service.dispatchReviewers(id,auth.current());}
  @GetMapping("/dispatch-approvals") public List<DispatchPlanView> dispatchApprovals(){return service.dispatchInbox(auth.current());}
  @GetMapping("/dispatch-approval-history") public List<DispatchPlanView> dispatchApprovalHistory(){return service.dispatchHistory(auth.current());}
  @PatchMapping("/{id}/submit-dispatch") public List<CarBooking> submitDispatch(@PathVariable String id,@RequestBody DispatchVersions r){return service.submitDispatch(id,r.versions(),r.reviewerId(),auth.current());}
  @PatchMapping("/{id}/recall-dispatch") public List<CarBooking> recallDispatch(@PathVariable String id,@RequestBody DispatchVersions r){return service.recallDispatch(id,r.versions(),auth.current());}
  @PatchMapping("/{id}/dispatch-decision") public List<CarBooking> dispatchDecision(@PathVariable String id,@Valid @RequestBody DispatchDecisionRequest r){return service.reviewDispatch(id,r,auth.current());}
  @PatchMapping("/{id}/assign") public CarBooking assign(@PathVariable String id,@Valid @RequestBody AssignRequest r){return service.assign(id,r,auth.current());}
  @PostMapping("/assign-trip") public List<CarBooking> assignTrip(@Valid @RequestBody BatchAssignRequest r){return service.assignTrip(r,auth.current());}
  @PostMapping("/{id}/join-preview") public CarBookingService.JoinPreview previewJoin(@PathVariable String id,@Valid @RequestBody JoinTripRequest r){
    return service.previewJoin(id,r,auth.current());
  }
  @PostMapping("/{id}/join-proposals") public DispatchPlanView proposeJoin(@PathVariable String id,@RequestParam String reviewerId,@Valid @RequestBody JoinTripRequest r){
    return service.proposeJoin(id,r,reviewerId,auth.current());
  }
  @PatchMapping("/join-proposals/{id}/decision") public DispatchPlanView decideJoin(@PathVariable String id,@Valid @RequestBody DispatchDecisionRequest r){
    return service.decideJoin(id,r,auth.current());
  }
  @PatchMapping("/join-proposals/{id}/recall") public void recallJoin(@PathVariable String id){
    service.recallJoin(id,auth.current());
  }
  @PatchMapping("/{id}/join-trip") public CarBooking joinTrip(@PathVariable String id,@Valid @RequestBody JoinTripRequest r){return service.joinTrip(id,r,auth.current());}
  @PatchMapping("/{id}/change-trip-resources") public List<CarBooking> changeTripResources(@PathVariable String id,@Valid @RequestBody ChangeTripResourcesRequest r){return service.changeTripResources(id,r,auth.current());}
  @PatchMapping("/{id}/change-trip-vehicle") public List<CarBooking> changeTripVehicle(@PathVariable String id,@Valid @RequestBody ChangeTripVehicleRequest r){return service.changeTripVehicle(id,r,auth.current());}
  @PatchMapping("/{id}/pending") public CarBooking pending(@PathVariable String id,@Valid @RequestBody PendingRequest r){return service.pending(id,r,auth.current());}
  public record ActionVersion(Long version) {}
  @PatchMapping("/{id}/accept-proposal") public CarBooking acceptProposal(@PathVariable String id,@RequestBody ActionVersion r){return service.acceptProposal(id,auth.current(),r.version());}
  @PatchMapping("/{id}/decline-proposal") public CarBooking declineProposal(@PathVariable String id,@RequestBody ActionVersion r){return service.declineProposal(id,auth.current(),r.version());}
  @PatchMapping("/{id}/unable") public CarBooking unable(@PathVariable String id,@RequestBody ReviewRequest r){return service.unable(id,r.reason(),auth.current());}
  @PatchMapping("/{id}/start") public CarBooking start(@PathVariable String id,@RequestParam(defaultValue="false") boolean pickupConfirmed,@RequestParam(required=false) Long version,
      @RequestBody(required=false) EarlyReturnStart early){
    return service.start(id,auth.current(),pickupConfirmed,version,early);
  }
  @PatchMapping("/{id}/finish-round-trip")
  public CarBooking finishRoundTrip(@PathVariable String id,@Valid @RequestBody RoundTripFinishRequest r){
    return service.finishRoundTrip(id,r,auth.current());
  }
  @PatchMapping("/{id}/finish") public CarBooking finish(@PathVariable String id,@Valid @RequestBody FinishTripRequest r){return service.finish(id,r,auth.current());}
  @PatchMapping("/{id}/return-to-assignment") public List<CarBooking> returnToAssignment(@PathVariable String id,@RequestBody ReturnToAssignmentRequest r){return service.returnToAssignment(id,r,auth.current());}
  @PatchMapping("/{id}/remove-from-trip") public CarBooking removeFromTrip(@PathVariable String id){return service.removeFromTrip(id,auth.current());}
  @PatchMapping("/{id}/delete") public CarBooking delete(@PathVariable String id,@Valid @RequestBody DeleteBookingRequest r){return service.deleteRequest(id,r,auth.current());}
  @PatchMapping("/{id}/self-return") public CarBooking selfReturn(@PathVariable String id,@Valid @RequestBody DeleteBookingRequest r){return service.selfReturn(id,r,auth.current());}
  @PatchMapping("/{id}/cancel") public CarBooking cancel(@PathVariable String id,@RequestBody ActionVersion r){return service.cancel(id,auth.current(),r.version());}
}
