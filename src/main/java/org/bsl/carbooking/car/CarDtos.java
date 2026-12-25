package org.bsl.carbooking.car;
import jakarta.validation.constraints.*;
import java.time.LocalDateTime;
public class CarDtos {
  /** Read-only calendar projection. Never serialize a complete booking to unrelated users. */
  public record CalendarEntry(String id, String tripId, boolean mine, String photoBookingId,
      String requesterName, String purpose, int passengers, String pickupLocation, String destination,
      LocalDateTime pickupAt, LocalDateTime returnAt, CarBookingStatus status, String displayStatus,
      String assignedVehiclePlate, String assignedVehicleName, String assignedDriverName,
      LocalDateTime startedAt, LocalDateTime completedAt, Boolean startedAutomatically) {}
  public record PassengerDetail(String fullName, String department, String employeeId, String email) {
    public PassengerDetail(String fullName,String department){this(fullName,department,null,null);}
  }
  public record CreateRequest(
      @NotNull LocalDateTime pickupAt, LocalDateTime returnAt,
      @NotBlank String pickupLocation, @NotBlank String destination,
      @NotBlank String purpose, @Email String managerEmail,
      @Min(1) @Max(100) int passengers, String pickupLocationId, String destinationId, Boolean roundTrip, LocalDateTime preferredReturnAt, java.util.List<PassengerDetail> passengerDetails, java.util.List<TripRoutePolicy.Stop> waypoints) {
    public CreateRequest(LocalDateTime pickupAt,LocalDateTime returnAt,String pickupLocation,String destination,String purpose,String managerEmail,int passengers,String pickupLocationId,String destinationId,Boolean roundTrip,LocalDateTime preferredReturnAt,java.util.List<PassengerDetail> passengerDetails){this(pickupAt,returnAt,pickupLocation,destination,purpose,managerEmail,passengers,pickupLocationId,destinationId,roundTrip,preferredReturnAt,passengerDetails,null);}
    public CreateRequest(LocalDateTime pickupAt,LocalDateTime returnAt,String pickupLocation,String destination,String purpose,String managerEmail,int passengers,String pickupLocationId,String destinationId,Boolean roundTrip,LocalDateTime preferredReturnAt){this(pickupAt,returnAt,pickupLocation,destination,purpose,managerEmail,passengers,pickupLocationId,destinationId,roundTrip,preferredReturnAt,null);}
    public CreateRequest(LocalDateTime pickupAt,LocalDateTime returnAt,String pickupLocation,String destination,String purpose,String managerEmail,int passengers,java.util.List<PassengerDetail> passengerDetails){this(pickupAt,returnAt,pickupLocation,destination,purpose,managerEmail,passengers,null,null,null,null,passengerDetails);}
    public CreateRequest(LocalDateTime pickupAt, LocalDateTime returnAt, String pickupLocation, String destination, String purpose, String managerEmail, int passengers){this(pickupAt,returnAt,pickupLocation,destination,purpose,managerEmail,passengers,null,null,null,null,null);}
    public CreateRequest(LocalDateTime pickupAt, LocalDateTime returnAt, String pickupLocation, String destination, String purpose, String managerEmail, int passengers,String pickupLocationId,String destinationId){this(pickupAt,returnAt,pickupLocation,destination,purpose,managerEmail,passengers,pickupLocationId,destinationId,null,null,null);}
  }
  public record LocationBookingRequest(@NotNull LocalDateTime pickupAt,LocalDateTime returnAt,@NotBlank String pickupLocationId,@NotBlank String destinationId,@NotBlank String purpose,@Email String managerEmail,@Min(1) @Max(100) int passengers,Boolean roundTrip,LocalDateTime preferredReturnAt,java.util.List<PassengerDetail> passengerDetails, @Size(max=10) java.util.List<@NotBlank String> waypointIds, Boolean autoSortRoute, @Size(max=12) java.util.Map<String,String> locationNotes) {
    public LocationBookingRequest(LocalDateTime pickupAt,LocalDateTime returnAt,String pickupLocationId,String destinationId,String purpose,String managerEmail,int passengers,Boolean roundTrip,LocalDateTime preferredReturnAt,java.util.List<PassengerDetail> passengerDetails,java.util.List<String> waypointIds,Boolean autoSortRoute){this(pickupAt,returnAt,pickupLocationId,destinationId,purpose,managerEmail,passengers,roundTrip,preferredReturnAt,passengerDetails,waypointIds,autoSortRoute,null);}
    public LocationBookingRequest(LocalDateTime pickupAt,LocalDateTime returnAt,String pickupLocationId,String destinationId,String purpose,String managerEmail,int passengers,Boolean roundTrip,LocalDateTime preferredReturnAt,java.util.List<PassengerDetail> passengerDetails,java.util.List<String> waypointIds){this(pickupAt,returnAt,pickupLocationId,destinationId,purpose,managerEmail,passengers,roundTrip,preferredReturnAt,passengerDetails,waypointIds,null);}
    public LocationBookingRequest(LocalDateTime pickupAt,LocalDateTime returnAt,String pickupLocationId,String destinationId,String purpose,String managerEmail,int passengers,Boolean roundTrip,LocalDateTime preferredReturnAt,java.util.List<PassengerDetail> passengerDetails){this(pickupAt,returnAt,pickupLocationId,destinationId,purpose,managerEmail,passengers,roundTrip,preferredReturnAt,passengerDetails,null);}
    public LocationBookingRequest(LocalDateTime pickupAt,LocalDateTime returnAt,String pickupLocationId,String destinationId,String purpose,String managerEmail,int passengers,Boolean roundTrip,LocalDateTime preferredReturnAt){this(pickupAt,returnAt,pickupLocationId,destinationId,purpose,managerEmail,passengers,roundTrip,preferredReturnAt,null);}
    public LocationBookingRequest(LocalDateTime pickupAt,LocalDateTime returnAt,String pickupLocationId,String destinationId,String purpose,String managerEmail,int passengers,java.util.List<PassengerDetail> passengerDetails){this(pickupAt,returnAt,pickupLocationId,destinationId,purpose,managerEmail,passengers,null,null,passengerDetails);}
    public LocationBookingRequest(LocalDateTime pickupAt,LocalDateTime returnAt,String pickupLocationId,String destinationId,String purpose,String managerEmail,int passengers){this(pickupAt,returnAt,pickupLocationId,destinationId,purpose,managerEmail,passengers,null,null);}
  }
  public record EditBookingRequest(@jakarta.validation.Valid @NotNull LocationBookingRequest request, Long version) {}
  public record RescheduleRequest(@NotNull LocalDateTime pickupAt, @NotNull LocalDateTime returnAt, @NotBlank @Size(max=500) String reason, Long version) {}
  public record LocationRequest(@NotBlank @Size(max=120) String name,@NotBlank @Size(max=300) String address,boolean pickupAllowed,boolean destinationAllowed,boolean active,Integer sortOrder,@Size(max=80) String province,@Min(0) @Max(3) Integer zone) {
    public LocationRequest(String name,String address,boolean pickupAllowed,boolean destinationAllowed,boolean active,Integer sortOrder){this(name,address,pickupAllowed,destinationAllowed,active,sortOrder,null,null);}
    public LocationRequest(String name,String address,boolean pickupAllowed,boolean destinationAllowed,boolean active){this(name,address,pickupAllowed,destinationAllowed,active,null,null,null);}
  }
  public record LocationMoveRequest(@NotBlank String direction,@NotBlank String neighborId) {}
  public record ReturnToAssignmentRequest(java.util.Map<String,Long> versions, boolean wholeTrip) {}
  public record RemovePassengerRequest(@NotNull @Min(0) @Max(99) Integer passengerIndex, @NotBlank @Size(max=500) String reason, @NotNull Long version) {}
  public record ReviewRequest(String reason) {}
  public record DispatchDecisionRequest(@NotNull Boolean approved, @Size(max=500) String reason, @NotNull java.util.Map<String,Long> versions) {}
  public record DeleteBookingRequest(@NotBlank @Size(max=500) String reason, Long version) {}
  public record ApprovalDecisionRequest(String reason, Long version) {}
  public record TripExpenses(
      @DecimalMin("0") Double washingFee,
      @DecimalMin("0") Double accommodationFee,
      @DecimalMin("0") Double parkingFee,
      @DecimalMin("0") Double botFee,
      @DecimalMin("0") Double fuelFee,
      @DecimalMin("0") Double fuelLiters,
      @Size(max=40) String checkMark) {
    public TripExpenses(Double washingFee,Double accommodationFee,Double parkingFee,Double botFee,Double fuelFee,Double fuelLiters){
      this(washingFee,accommodationFee,parkingFee,botFee,fuelFee,fuelLiters,null);
    }
  }
  public record RoundTripFinishRequest(
      @NotNull LocalDateTime outboundArrivalAt, @NotNull LocalDateTime returnDepartureAt,
      LocalDateTime completedAt, @AssertTrue boolean driverConfirmed, @Size(max=500) String note,
      @NotEmpty java.util.Map<String,Long> versions, LocalDateTime outboundDepartureAt, Long timelineVersion,
      boolean confirmDifferentReturn, java.util.Map<String,Long> returnVersions, TripExpenses expenses) {
    public RoundTripFinishRequest(LocalDateTime arrival,LocalDateTime departure,LocalDateTime end,
        boolean confirmed,String note,java.util.Map<String,Long> versions,LocalDateTime start,Long timeline,
        boolean confirmDifferentReturn,java.util.Map<String,Long> returnVersions){
      this(arrival,departure,end,confirmed,note,versions,start,timeline,confirmDifferentReturn,returnVersions,null);
    }
    public RoundTripFinishRequest(LocalDateTime arrival,LocalDateTime departure,LocalDateTime end,
        boolean confirmed,String note,java.util.Map<String,Long> versions,LocalDateTime start,Long timeline){
      this(arrival,departure,end,confirmed,note,versions,start,timeline,false,null,null);
    }
    public RoundTripFinishRequest(LocalDateTime arrival,LocalDateTime departure,LocalDateTime end,
        boolean confirmed,String note,java.util.Map<String,Long> versions){
      this(arrival,departure,end,confirmed,note,versions,null,null,false,null,null);
    }
  }
  public record EarlyReturnStart(boolean earlyReturnConfirmed, java.util.Map<String,Long> versions) {}
  public record FinishTripRequest(LocalDateTime completedAt, @AssertTrue boolean driverConfirmed, @Size(max=500) String note, TripExpenses expenses) {
    public FinishTripRequest(LocalDateTime completedAt, boolean driverConfirmed, String note){this(completedAt,driverConfirmed,note,null);}
  }
  public record AssignRequest(@NotBlank String vehicleId, @NotBlank String driverId, String note, LocalDateTime departureAt, LocalDateTime returnAt) {
    public AssignRequest(String vehicleId,String driverId,String note){this(vehicleId,driverId,note,null,null);}
    public AssignRequest(String vehicleId,String driverId,String note,LocalDateTime departureAt){this(vehicleId,driverId,note,departureAt,null);}
  }
  public record BatchAssignRequest(@NotEmpty java.util.List<@NotBlank String> bookingIds, @NotBlank String vehicleId, @NotBlank String driverId, String note, boolean routeReviewed, LocalDateTime departureAt, LocalDateTime returnAt, java.util.List<String> routeStopKeys, java.util.List<PlannedStopPolicy.Moment> plannedStops, Boolean sameReturnResources, LocalDateTime confirmedReturnPickupAt, LocalDateTime confirmedReturnArrivalAt) {
    public BatchAssignRequest(java.util.List<String> bookingIds,String vehicleId,String driverId,String note,boolean routeReviewed,LocalDateTime departureAt,LocalDateTime returnAt,java.util.List<String> routeStopKeys,java.util.List<PlannedStopPolicy.Moment> plannedStops){this(bookingIds,vehicleId,driverId,note,routeReviewed,departureAt,returnAt,routeStopKeys,plannedStops,null,null,null);}
    public BatchAssignRequest(java.util.List<String> bookingIds,String vehicleId,String driverId,String note,boolean routeReviewed,LocalDateTime departureAt,LocalDateTime returnAt,java.util.List<String> routeStopKeys){this(bookingIds,vehicleId,driverId,note,routeReviewed,departureAt,returnAt,routeStopKeys,null);}
    public BatchAssignRequest(java.util.List<String> bookingIds,String vehicleId,String driverId,String note,boolean routeReviewed,LocalDateTime departureAt,LocalDateTime returnAt){this(bookingIds,vehicleId,driverId,note,routeReviewed,departureAt,returnAt,null);}
    public BatchAssignRequest(java.util.List<String> bookingIds,String vehicleId,String driverId,String note){this(bookingIds,vehicleId,driverId,note,false,null,null);}
    public BatchAssignRequest(java.util.List<String> bookingIds,String vehicleId,String driverId,String note,boolean routeReviewed){this(bookingIds,vehicleId,driverId,note,routeReviewed,null,null);}
    public BatchAssignRequest(java.util.List<String> bookingIds,String vehicleId,String driverId,String note,boolean routeReviewed,LocalDateTime departureAt){this(bookingIds,vehicleId,driverId,note,routeReviewed,departureAt,null);}
  }
  public record JoinTripRequest(@NotBlank String targetBookingId, boolean routeReviewed, LocalDateTime departureAt, LocalDateTime returnAt, java.util.List<@NotBlank String> bookingIds, boolean preserveTargetWindow, java.util.List<String> routeStopKeys, boolean scheduleChangeConfirmed, java.util.Map<String,Long> versions, String pickupPosition, java.util.List<PlannedStopPolicy.Moment> plannedStops, boolean extraCost) {
    public JoinTripRequest(String targetBookingId,boolean routeReviewed,LocalDateTime departureAt,LocalDateTime returnAt,
        java.util.List<String> bookingIds,boolean preserveTargetWindow,java.util.List<String> routeStopKeys,boolean scheduleChangeConfirmed,
        java.util.Map<String,Long> versions,String pickupPosition,java.util.List<PlannedStopPolicy.Moment> plannedStops){
      this(targetBookingId,routeReviewed,departureAt,returnAt,bookingIds,preserveTargetWindow,routeStopKeys,scheduleChangeConfirmed,versions,pickupPosition,plannedStops,false);
    }
    public JoinTripRequest(String targetBookingId,boolean routeReviewed,LocalDateTime departureAt,LocalDateTime returnAt,java.util.List<String> bookingIds,boolean preserveTargetWindow,java.util.List<String> routeStopKeys,boolean scheduleChangeConfirmed,java.util.Map<String,Long> versions,String pickupPosition){this(targetBookingId,routeReviewed,departureAt,returnAt,bookingIds,preserveTargetWindow,routeStopKeys,scheduleChangeConfirmed,versions,pickupPosition,null);}
    public JoinTripRequest(String targetBookingId,boolean routeReviewed,LocalDateTime departureAt,LocalDateTime returnAt,java.util.List<String> bookingIds,boolean preserveTargetWindow,java.util.List<String> routeStopKeys,boolean scheduleChangeConfirmed,java.util.Map<String,Long> versions){this(targetBookingId,routeReviewed,departureAt,returnAt,bookingIds,preserveTargetWindow,routeStopKeys,scheduleChangeConfirmed,versions,null);}
    public JoinTripRequest(String targetBookingId,boolean routeReviewed,LocalDateTime departureAt,LocalDateTime returnAt,java.util.List<String> bookingIds,boolean preserveTargetWindow,java.util.List<String> routeStopKeys){this(targetBookingId,routeReviewed,departureAt,returnAt,bookingIds,preserveTargetWindow,routeStopKeys,false,null);}
    public JoinTripRequest(String targetBookingId,boolean routeReviewed,LocalDateTime departureAt,LocalDateTime returnAt,java.util.List<String> bookingIds,boolean preserveTargetWindow){this(targetBookingId,routeReviewed,departureAt,returnAt,bookingIds,preserveTargetWindow,null);}
    public JoinTripRequest(String targetBookingId,boolean routeReviewed,LocalDateTime departureAt,LocalDateTime returnAt,java.util.List<String> bookingIds){this(targetBookingId,routeReviewed,departureAt,returnAt,bookingIds,false);}
    public JoinTripRequest(String targetBookingId){this(targetBookingId,false,null,null,null);}
    public JoinTripRequest(String targetBookingId,boolean routeReviewed){this(targetBookingId,routeReviewed,null,null,null);}
  }
  public record ChangeTripVehicleRequest(@NotBlank String vehicleId,@NotEmpty java.util.Map<String,Long> versions) {public ChangeTripVehicleRequest(String vehicleId){this(vehicleId,null);}}
  public record ChangeTripResourcesRequest(@NotBlank String vehicleId,@NotBlank String driverId,@NotEmpty java.util.Map<String,Long> versions,String reason,Boolean sameReturnResources,LocalDateTime confirmedReturnPickupAt,LocalDateTime confirmedReturnArrivalAt) {
    public ChangeTripResourcesRequest(String vehicleId,String driverId,java.util.Map<String,Long> versions){this(vehicleId,driverId,versions,null,null,null,null);}
    public ChangeTripResourcesRequest(String vehicleId,String driverId){this(vehicleId,driverId,null);}
  }
  public record PendingRequest(@NotBlank String reason, @NotNull LocalDateTime responseDeadline,
                               LocalDateTime proposedPickupAt, LocalDateTime proposedReturnAt) {}
  public record VehicleRequest(@NotBlank String plateNumber, @NotBlank String name, String type, @Min(1) int seats, boolean active, @Size(max=400000) String photoBase64) {
    // null = leave existing image unchanged; empty = restore default; JPEG base64 = replace.
    public VehicleRequest(String plateNumber,String name,String type,int seats,boolean active){this(plateNumber,name,type,seats,active,null);}
  }
  public record DriverRequest(@NotBlank String fullName, String employeeCode, String email, String phone, String licenseNumber, boolean active, @Size(max=400000) String photoBase64) {
    // null = preserve photo; empty = remove photo; JPEG base64 = replace.
    public DriverRequest(String fullName,String employeeCode,String email,String phone,String licenseNumber,boolean active){this(fullName,employeeCode,email,phone,licenseNumber,active,null);}
  }
}
