package org.bsl.carbooking.repository;
import org.bsl.carbooking.model.MailOutboxMessage;
import org.springframework.data.mongodb.repository.MongoRepository;
import java.util.List;
public interface MailOutboxRepository extends MongoRepository<MailOutboxMessage,String> {
    List<MailOutboxMessage> findTop100ByOrderByCreatedAtDesc();
    long countByStatus(String status);
}
