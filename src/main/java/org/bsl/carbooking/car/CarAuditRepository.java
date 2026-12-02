package org.bsl.carbooking.car;
import java.util.List;
import org.springframework.data.mongodb.repository.MongoRepository;
public interface CarAuditRepository extends MongoRepository<CarAuditEvent,String> {
    List<CarAuditEvent> findByBookingIdOrderByCreatedAtDesc(String bookingId);
}
