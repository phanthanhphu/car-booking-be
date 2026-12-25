package org.bsl.carbooking.car;
import java.time.LocalDateTime;
import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.annotation.Version;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.index.CompoundIndexes;
import org.springframework.data.mongodb.core.mapping.Document;
@Document("car_bookings")
@CompoundIndexes({
  @CompoundIndex(name="passenger_email_created",def="{'passengerDetails.email':1,'createdAt':-1}"),
  @CompoundIndex(name="requester_created",def="{'requesterId':1,'createdAt':-1}"),
  @CompoundIndex(name="recurring_schedule_pickup",def="{'recurringScheduleId':1,'pickupAt':-1}"),
  @CompoundIndex(name="auto_start_due",def="{'status':1,'pickupAt':1,'_id':1}"),
  @CompoundIndex(name="car_schedule",def="{'vehicleId':1,'status':1,'pickupAt':1,'returnAt':1}"),
  @CompoundIndex(name="driver_schedule",def="{'driverId':1,'status':1,'pickupAt':1,'returnAt':1}"),
  @CompoundIndex(name="manager_id",def="{'managerId':1,'status':1}"),
  @CompoundIndex(name="manager_email",def="{'managerEmail':1,'status':1}"),
  @CompoundIndex(name="dispatch_action",def="{'lastActionAt':-1,'createdAt':-1,'_id':-1}"),
  @CompoundIndex(name="dispatch_status_action",def="{'status':1,'lastActionAt':-1,'createdAt':-1,'_id':-1}"),
  @CompoundIndex(name="dispatch_schedule",def="{'pickupAt':-1,'createdAt':-1,'_id':-1}"),
  @CompoundIndex(name="dispatch_status_schedule",def="{'status':1,'pickupAt':-1,'createdAt':-1,'_id':-1}"),
  @CompoundIndex(name="history_status_created",def="{'status':1,'createdAt':-1,'_id':-1}")
})
public class CarBooking implements Cloneable {
    CarBooking detachedView(){
        try{return (CarBooking)super.clone();}catch(CloneNotSupportedException e){throw new IllegalStateException(e);}
    }
    @Id public String id;
    public String requesterId, requesterName, requesterEmail, department;
    public String recurringScheduleId, preferredVehicleId, preferredDriverId;
    public String scheduleCreatedById;
    public Boolean scheduleAutoAssignmentAttempted;
    public Boolean manualAssignmentRequired; // A manually withdrawn occurrence waits for dispatch, not automatic reassignment.
    public String scheduleAutoAssignmentFailure; // Last automatic assignment failure; deduplicates retry audit events.
    public Integer plannedReturnDurationMinutes;
    // A fixed recurring return can be reserved before its outbound completes.
    public Boolean advanceScheduledReturn;
    // Explicit dispatcher intent on outbound only; confirmed return is a separate booking.
    public Boolean sameReturnResources;
    public LocalDateTime confirmedReturnPickupAt, confirmedReturnArrivalAt;
    public String managerEmail, managerId;
    public Boolean operationalDispatchRequest; // Regular request created by a dispatcher (or legacy operational request); first plan must be reviewed.
    public Boolean managerApprovalExempt; // Snapshot of the configured exemption at submission.
    // Null roundTrip identifies legacy bookings; only explicit true creates a return leg.
    public Boolean roundTrip;
    public String parentRequestId; // Non-null only on the automatically created return leg.
    public LocalDateTime preferredReturnAt, waitingSince, selfReturnAt;
    public LocalDateTime pickupAt, returnAt;
    public LocalDateTime requestedPickupAt, requestedReturnAt; // Last requested schedule before dispatch confirmation.
    public String pickupLocation, destination, purpose;
    public java.util.List<PlannedStopPolicy.Moment> plannedStops; // planned stop times; separate from actual timeline
    public java.util.List<TripRoutePolicy.Stop> waypoints, tripRoute; // ordered intermediate destinations and approved physical itinerary
    public String pickupLocationId, destinationId; // Directory IDs; text fields retain booking-time snapshots.
    public int passengers;
    public java.util.List<CarDtos.PassengerDetail> passengerDetails; // null for legacy and generated recurring bookings
    public CarBookingStatus status=CarBookingStatus.PENDING_APPROVAL;
    public String managerNote, approvedById;
    public LocalDateTime approvedAt, rejectedAt;
    // ASSIGNED reserves resources; a pending dispatch plan must not start until reviewed.
    public Boolean dispatchApprovalPending, specialRequest;
    // Drafts reserve resources but are not in the approval inbox. Null preserves legacy submitted plans.
    public Boolean dispatchDraft;
    public String dispatchSubmissionId, dispatchApproverId;
    public Boolean dispatchEverApproved;
    @com.fasterxml.jackson.annotation.JsonIgnore
    public java.util.List<DispatchPlanView> dispatchDecisionHistory;
    public String dispatchSubmittedById, dispatchReviewedById, dispatchReviewNote;
    public LocalDateTime dispatchSubmittedAt, dispatchReviewedAt;
    public String tripId; // Null for legacy single-request trips.
    public String runningJoinKind; // OVERLAP or EXTENSION: independent passenger leg on a running vehicle.
    public String continuationOfTripId; // Separate leg sharing the preceding trip vehicle/driver.
    public java.util.List<String> continuationPredecessorIds; // Exact preceding member snapshot; all must complete.
    public String vehicleId, driverId, assignedVehiclePlate, assignedVehicleName, assignedDriverName, assignedDriverPhone, assignmentNote, pendingReason;
    public LocalDateTime responseDeadline, proposedPickupAt, proposedReturnAt, assignedAt, startedAt, completedAt, cancelledAt;
    public Boolean startedAutomatically; // True when the scheduler changes status, not evidence of physical departure.
    public String closedReason;
    public LocalDateTime adminDeletedAt;
    public String adminDeletedById, adminDeleteReason;
    public String completionNote, completedById;
    public CarDtos.TripExpenses expenses;
    public LocalDateTime completionRecordedAt;
    public Boolean driverConfirmedCompletion;
    @CreatedDate public LocalDateTime createdAt;
    @LastModifiedDate public LocalDateTime updatedAt;
    public LocalDateTime lastActionAt;
    @org.springframework.data.annotation.Transient public LocalDateTime timelineActualPickupAt, timelineActualDropoffAt;
    @org.springframework.data.annotation.Transient public Boolean timelineVerified;
    @Version public Long version;
}
