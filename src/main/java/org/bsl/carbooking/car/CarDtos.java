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
      @Min(1) @Max(100) int passengers, String pickupLocationId, String destinationId, Boolean roundTrip, LocalDateTime preferredReturnAt, java.util.List<PassengerDetail> passengerDetails) {
    public CreateRequest(LocalDateTime pickupAt,LocalDateTime returnAt,String pickupLocation,String destination,String purpose,String managerEmail,int passengers,String pickupLocationId,String destinationId,Boolean roundTrip,LocalDateTime preferredReturnAt){this(pickupAt,returnAt,pickupLocation,destination,purpose,managerEmail,passengers,pickupLocationId,destinationId,roundTrip,preferredReturnAt,null);}
    public CreateRequest(LocalDateTime pickupAt,LocalDateTime returnAt,String pickupLocation,String destination,String purpose,String managerEmail,int passengers,java.util.List<PassengerDetail> passengerDetails){this(pickupAt,returnAt,pickupLocation,destination,purpose,managerEmail,passengers,null,null,null,null,passengerDetails);}
    public CreateRequest(LocalDateTime pickupAt, LocalDateTime returnAt, String pickupLocation, String destination, String purpose, String managerEmail, int passengers){this(pickupAt,returnAt,pickupLocation,destination,purpose,managerEmail,passengers,null,null,null,null,null);}
    public CreateRequest(LocalDateTime pickupAt, LocalDateTime returnAt, String pickupLocation, String destination, String purpose, String managerEmail, int passengers,String pickupLocationId,String destinationId){this(pickupAt,returnAt,pickupLocation,destination,purpose,managerEmail,passengers,pickupLocationId,destinationId,null,null,null);}
  }
  public record LocationBookingRequest(@NotNull LocalDateTime pickupAt,LocalDateTime returnAt,@NotBlank String pickupLocationId,@NotBlank String destinationId,@NotBlank String purpose,@Email String managerEmail,@Min(1) @Max(100) int passengers,Boolean roundTrip,LocalDateTime preferredReturnAt,java.util.List<PassengerDetail> passengerDetails) {
    public LocationBookingRequest(LocalDateTime pickupAt,LocalDateTime returnAt,String pickupLocationId,String destinationId,String purpose,String managerEmail,int passengers,Boolean roundTrip,LocalDateTime preferredReturnAt){this(pickupAt,returnAt,pickupLocationId,destinationId,purpose,managerEmail,passengers,roundTrip,preferredReturnAt,null);}
    public LocationBookingRequest(LocalDateTime pickupAt,LocalDateTime returnAt,String pickupLocationId,String destinationId,String purpose,String managerEmail,int passengers,java.util.List<PassengerDetail> passengerDetails){this(pickupAt,returnAt,pickupLocationId,destinationId,purpose,managerEmail,passengers,null,null,passengerDetails);}
    public LocationBookingRequest(LocalDateTime pickupAt,LocalDateTime returnAt,String pickupLocationId,String destinationId,String purpose,String managerEmail,int passengers){this(pickupAt,returnAt,pickupLocationId,destinationId,purpose,managerEmail,passengers,null,null);}
  }
  public record EditBookingRequest(@jakarta.validation.Valid @NotNull LocationBookingRequest request, Long version) {}
  public record RescheduleRequest(@NotNull LocalDateTime pickupAt, @NotNull LocalDateTime returnAt, @NotBlank @Size(max=500) String reason, Long version) {}
  public record LocationRequest(@NotBlank @Size(max=120) String name,@NotBlank @Size(max=300) String address,boolean pickupAllowed,boolean destinationAllowed,boolean active) {}
  public record ReturnToAssignmentRequest(java.util.Map<String,Long> versions, boolean wholeTrip) {}
  public record RemovePassengerRequest(@NotNull @Min(0) @Max(99) Integer passengerIndex, @NotBlank @Size(max=500) String reason, @NotNull Long version) {}
  public record ReviewRequest(String reason) {}
  public record DeleteBookingRequest(@NotBlank @Size(max=500) String reason, Long version) {}
  public record ApprovalDecisionRequest(String reason, Long version) {}
  public record FinishTripRequest(LocalDateTime completedAt, @AssertTrue boolean driverConfirmed, @Size(max=500) String note) {}
  public record AssignRequest(@NotBlank String vehicleId, @NotBlank String driverId, String note, LocalDateTime departureAt, LocalDateTime returnAt) {
    public AssignRequest(String vehicleId,String driverId,String note){this(vehicleId,driverId,note,null,null);}
    public AssignRequest(String vehicleId,String driverId,String note,LocalDateTime departureAt){this(vehicleId,driverId,note,departureAt,null);}
  }
  public record BatchAssignRequest(@NotEmpty java.util.List<@NotBlank String> bookingIds, @NotBlank String vehicleId, @NotBlank String driverId, String note, boolean routeReviewed, LocalDateTime departureAt, LocalDateTime returnAt) {
    public BatchAssignRequest(java.util.List<String> bookingIds,String vehicleId,String driverId,String note){this(bookingIds,vehicleId,driverId,note,false,null,null);}
    public BatchAssignRequest(java.util.List<String> bookingIds,String vehicleId,String driverId,String note,boolean routeReviewed){this(bookingIds,vehicleId,driverId,note,routeReviewed,null,null);}
    public BatchAssignRequest(java.util.List<String> bookingIds,String vehicleId,String driverId,String note,boolean routeReviewed,LocalDateTime departureAt){this(bookingIds,vehicleId,driverId,note,routeReviewed,departureAt,null);}
  }
  public record JoinTripRequest(@NotBlank String targetBookingId, boolean routeReviewed, LocalDateTime departureAt, LocalDateTime returnAt, java.util.List<@NotBlank String> bookingIds, boolean preserveTargetWindow) {
    public JoinTripRequest(String targetBookingId,boolean routeReviewed,LocalDateTime departureAt,LocalDateTime returnAt,java.util.List<String> bookingIds){this(targetBookingId,routeReviewed,departureAt,returnAt,bookingIds,false);}
    public JoinTripRequest(String targetBookingId){this(targetBookingId,false,null,null,null);}
    public JoinTripRequest(String targetBookingId,boolean routeReviewed){this(targetBookingId,routeReviewed,null,null,null);}
  }
  public record ChangeTripVehicleRequest(@NotBlank String vehicleId) {}
  public record ChangeTripResourcesRequest(@NotBlank String vehicleId,@NotBlank String driverId) {}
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
