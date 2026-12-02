package org.bsl.carbooking.config;

import org.bsl.carbooking.model.*;
import org.bsl.carbooking.security.PasswordPolicy;
import org.springframework.beans.factory.annotation.Value;
import org.bsl.carbooking.repository.*;
import org.springframework.boot.CommandLineRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Locale;

@Configuration
public class DataInitializer {
    private static final Logger log = LoggerFactory.getLogger(DataInitializer.class);
    private static final String USERS_COLLECTION = "users";
    private static final String DEFAULT_ADMIN_USERNAME = "admin";
    private static final String DEFAULT_ADMIN_EMAIL = "admin@youngonevn.com";

    @Bean
    CommandLineRunner seed(UserRepository users, PasswordEncoder encoder, MongoTemplate mongoTemplate,
                           @Value("${app.bootstrap-admin-password:}") String bootstrapAdminPassword) {
        return args -> {
            // Normalize legacy MongoDB enum values before any UserRepository read.
            // Spring Data maps enums case-sensitively: "Admin" cannot be read as Role.ADMIN.
            normalizeLegacyRoles(mongoTemplate);
            ensureDefaultAdmin(users, encoder, bootstrapAdminPassword);

            for (User existing : users.findAll()) {
                boolean changed = false;
                if (existing.getAccountSource() == null) {
                    existing.setAccountSource(existing.getPasswordHash() == null || existing.getPasswordHash().isBlank()
                            ? AccountSource.DOMAIN : AccountSource.SYSTEM);
                    changed = true;
                }
                // Only administrator-created SYSTEM accounts get the legacy IT fallback.
                // Auto-provisioned DOMAIN accounts intentionally keep Department blank.
                if (existing.getAccountSource() == AccountSource.SYSTEM
                        && (existing.getDepartment() == null || existing.getDepartment().isBlank())) {
                    existing.setDepartment("IT");
                    changed = true;
                }
                if (changed) users.save(existing);
            }

            // Car Booking never modifies historic room/amenity collections.
        };
    }

    /**
     * MongoDB data fix: translate only recognized Role values to their canonical
     * Java enum spelling, without deleting users or changing their privileges.
     * Reading the raw collection strings first is essential: UserRepository
     * cannot deserialize legacy values such as "Admin".
     *
     * Runs at every startup, but after the first correction it has no writes.
     * Unknown roles are left untouched and logged for manual investigation.
     */
    private void normalizeLegacyRoles(MongoTemplate mongoTemplate) {
        List<String> storedRoles = mongoTemplate.findDistinct(
                new Query(), "role", USERS_COLLECTION, String.class);

        for (String storedRole : storedRoles) {
            if (storedRole == null) continue;

            String canonical = storedRole.trim().toUpperCase(Locale.ROOT);
            try {
                Role.valueOf(canonical);
            } catch (IllegalArgumentException ex) {
                log.warn("Unknown role '{}' in MongoDB users collection; needs manual review", storedRole);
                continue;
            }
            if (storedRole.equals(canonical)) continue;

            var result = mongoTemplate.updateMulti(
                    Query.query(Criteria.where("role").is(storedRole)),
                    Update.update("role", canonical),
                    USERS_COLLECTION);
            log.info("Migrated user role '{}' -> '{}' ({} user(s))",
                    storedRole, canonical, result.getModifiedCount());
        }
    }

    // Bootstrap only once. Never reset password, role, enabled state, account identity or authVersion.
    private void ensureDefaultAdmin(UserRepository users, PasswordEncoder encoder, String bootstrapPassword) {
        var existing = users.findByEmailIgnoreCase(DEFAULT_ADMIN_EMAIL)
                .or(() -> users.findByUsernameIgnoreCase(DEFAULT_ADMIN_USERNAME));
        if (existing.isPresent()) {
            // Preserve legacy credentials; flag insecure accounts for a deliberate Admin reset.
            if (existing.get().getPasswordHash()!=null && encoder.matches("123456",existing.get().getPasswordHash())) {
                log.warn("Existing bootstrap Admin still has a weak legacy password. Reset it immediately using an authorized procedure.");
            }
            if (existing.get().getRole() != Role.ADMIN || !existing.get().isEnabled()) {
                log.warn("Bootstrap admin already exists but is not enabled ADMIN; review it using an authorized recovery procedure.");
            }
            return;
        }
        if (!PasswordPolicy.isValid(bootstrapPassword)) {
            throw new IllegalStateException("To initialize a new Admin, set APP_BOOTSTRAP_ADMIN_PASSWORD "
                    + "to a 12-100 character strong password. Existing accounts will never be overwritten.");
        }
        User admin = new User();
        admin.setUsername(DEFAULT_ADMIN_USERNAME);
        admin.setEmail(DEFAULT_ADMIN_EMAIL);
        admin.setFullName("Administrator");
        admin.setDepartment("IT");
        admin.setAccountSource(AccountSource.SYSTEM);
        admin.setRole(Role.ADMIN);
        admin.setEnabled(true);
        admin.setPasswordHash(encoder.encode(bootstrapPassword));
        users.save(admin);
        log.info("Initial Admin account created. Change the bootstrap password and protect the environment secret.");
    }

}
