package org.bsl.carbooking.repository;

import org.bsl.carbooking.model.MailTemplateCustomization;
import org.springframework.data.mongodb.repository.MongoRepository;

public interface MailTemplateCustomizationRepository extends MongoRepository<MailTemplateCustomization,String> {}
