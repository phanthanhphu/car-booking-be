package org.bsl.carbooking.car;

import java.time.LocalDateTime;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.Version;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

/** Unverified text is never a directory entry or booking stop. */
@Document("car_location_suggestions")
public class CarLocationSuggestion {
    @Id public String id;
    @Version public Long version;
    @Indexed public String requesterId;
    public String requesterName, requesterEmail, kind, note;
    @Indexed public String status = "PENDING";
    public String locationId, locationLabel, resolutionNote, resolvedBy;
    public LocalDateTime createdAt, resolvedAt;
}
