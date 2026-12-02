package org.bsl.carbooking.car;
import java.time.LocalDateTime;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;
@Document("car_booking_history")
public class CarAuditEvent {
    @Id public String id;
    public String bookingId, action, actorId, actorName, details;
    public LocalDateTime createdAt;
    public CarAuditEvent() {}
    public CarAuditEvent(String b,String a,String id,String name,String details){
       this.bookingId=b;this.action=a;this.actorId=id;this.actorName=name;this.details=details;this.createdAt=LocalDateTime.now();
    }
}
