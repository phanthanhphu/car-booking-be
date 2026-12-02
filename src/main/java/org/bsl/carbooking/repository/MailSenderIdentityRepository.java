package org.bsl.carbooking.repository;
import org.bsl.carbooking.model.MailSenderIdentity;
import org.springframework.data.mongodb.repository.MongoRepository;
import java.util.Optional;
import java.util.List;
public interface MailSenderIdentityRepository extends MongoRepository<MailSenderIdentity,String> {
    Optional<MailSenderIdentity> findByEmailIgnoreCase(String email);
    List<MailSenderIdentity> findAllByOrderByEmailAsc();
}
