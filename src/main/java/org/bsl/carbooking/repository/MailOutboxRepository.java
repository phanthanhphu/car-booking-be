package org.bsl.carbooking.repository;
import org.bsl.carbooking.model.MailOutboxMessage;
import org.springframework.data.mongodb.repository.MongoRepository;
import java.util.List;
public interface MailOutboxRepository extends MongoRepository<MailOutboxMessage,String> {
    List<MailOutboxMessage> findTop100ByOrderByCreatedAtDesc();
    boolean existsByEventKey(String eventKey);
    @org.springframework.data.mongodb.repository.Query("{ '$and': [ { 'recipientEmail': { '$regex': ?0, '$options': 'i' } }, { '$or': [ { 'bookingId': { '$in': ?1 } }, { 'relatedBookingIds': { '$in': ?1 } } ] }, { 'eventType': { '$in': ['CAR_ASSIGNED','CAR_PASSENGER_ASSIGNED','CAR_PASSENGER_UPDATE'] } } ] }")
    List<MailOutboxMessage> findCarAssignmentHistory(String recipientPattern,List<String> bookingIds);
    long countByStatus(String status);
}
