package org.bsl.carbooking.repository;
import org.bsl.carbooking.model.MailSettings;
import org.springframework.data.mongodb.repository.MongoRepository;
public interface MailSettingsRepository extends MongoRepository<MailSettings,String> {}
