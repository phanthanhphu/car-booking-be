package org.bsl.carbooking.car;

import java.time.*;
import java.util.*;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.Version;
import org.springframework.data.mongodb.core.mapping.Document;

@Document("car_recurring_schedules")
public class RecurringSchedule {
    @Id public String id;
    @Version public Long version;
    public String requesterId, requesterName, requesterEmail, managerEmail;
    public String pickupLocationId, destinationId, purpose, preferredVehicleId, preferredDriverId;
    public int passengers, durationMinutes;
    public LocalDate startDate, endDate;
    public LocalTime departureTime;
    public Set<DayOfWeek> weekdays;
    public Set<LocalDate> skippedDates = new HashSet<>();
    public boolean roundTrip, preApproved, active, emailNotificationEnabled = true;
    public boolean allowSharedTrip = true; // Missing field on older schedules remains shareable.
    public String approvedById, updatedById, createdById, requesterUsername;
    public boolean externalRequester;
    public Boolean autoAssign;
    // Null preserves legacy schedules: return uses outbound preferences.
    public Boolean returnSameResources;
    public String returnPreferredVehicleId, returnPreferredDriverId;
    public Integer returnDayOffset, returnDurationMinutes;
    public LocalTime returnDepartureTime;
    public LocalDateTime updatedAt, deletedAt;
    public String deletedById;
}
