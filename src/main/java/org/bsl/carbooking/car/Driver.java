package org.bsl.carbooking.car;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.Version;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;
@Document("car_drivers")
public class Driver {
    public record LeaveEntry(String id, LocalDate fromDate, LocalDate toDate, String leaveType, String note) {}
    @Id public String id;
    @Indexed(unique=true, sparse=true) public String employeeCode;
    public String fullName;
    public String phone;
    public String email;
    public String licenseNumber;
    public boolean active=true;
    public List<LeaveEntry> leaveDates;
    // Photo is returned only by the authorized driver photo endpoint.
    @com.fasterxml.jackson.annotation.JsonIgnore public String photoBase64;
    @Version public Long version;
    public boolean isOnLeave(LocalDateTime start, LocalDateTime end) {
        if (leaveDates == null || leaveDates.isEmpty() || start == null) return false;
        LocalDate from = start.toLocalDate();
        LocalDate to = end == null ? from : end.toLocalDate();
        for (LeaveEntry e : leaveDates) {
            if (e == null || e.fromDate() == null) continue;
            LocalDate lf = e.fromDate();
            LocalDate lt = e.toDate() == null ? lf : e.toDate();
            if (!from.isAfter(lt) && !lf.isAfter(to)) return true;
        }
        return false;
    }
}
