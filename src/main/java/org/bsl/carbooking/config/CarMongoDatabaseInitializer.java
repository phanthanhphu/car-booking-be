package org.bsl.carbooking.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.IndexDefinition;
import org.springframework.data.mongodb.core.index.MongoPersistentEntityIndexResolver;
import org.bsl.carbooking.car.CarBooking;
import org.bsl.carbooking.car.CarLocation;
import org.bsl.carbooking.car.Driver;
import org.bsl.carbooking.car.Vehicle;
import org.bsl.carbooking.model.AppNotification;
import org.bsl.carbooking.model.MailOutboxMessage;
import org.bsl.carbooking.model.MailSenderIdentity;
import org.bsl.carbooking.model.User;

/**
 * Create the dedicated Car Booking collections on startup, including the first
 * time the app runs with Gradle in IntelliJ. MongoDB does not list an empty
 * database until at least one collection or document is created.
 * Does not drop, overwrite or migrate any existing database.
 */
@Configuration
public class CarMongoDatabaseInitializer {
    private static final Logger log = LoggerFactory.getLogger(CarMongoDatabaseInitializer.class);
    private static final String[] COLLECTIONS = {
            "users", "car_bookings", "car_vehicles", "car_drivers", "car_booking_history", "car_locations", "employee_directory"
    };

    @Bean
    @Order(Ordered.HIGHEST_PRECEDENCE)
    CommandLineRunner ensureCarBookingCollections(
            MongoTemplate mongo,
            @Value("${spring.data.mongodb.database}") String databaseName) {
        return args -> {
            for (String collection : COLLECTIONS) {
                if (!mongo.collectionExists(collection)) {
                    mongo.createCollection(collection);
                    log.info("Created MongoDB collection: {}", collection);
                }
            }
            // Spring's global auto-index creation is disabled so that archived
            // Meeting Room @Document classes do not create legacy collections.
            // Register indexes for active Car Booking and shared services only.
            var resolver = new MongoPersistentEntityIndexResolver(mongo.getConverter().getMappingContext());
            Class<?>[] activeEntities = {
                    User.class, CarBooking.class, Vehicle.class, Driver.class, CarLocation.class,
                    AppNotification.class, MailOutboxMessage.class, MailSenderIdentity.class
            };
            for (Class<?> entity : activeEntities) {
                for (IndexDefinition index : resolver.resolveIndexFor(entity)) {
                    mongo.indexOps(entity).ensureIndex(index);
                }
            }
            log.info("Car Booking MongoDB database ready: {}", databaseName);
        };
    }
}
