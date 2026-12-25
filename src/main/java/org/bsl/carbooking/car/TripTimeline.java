package org.bsl.carbooking.car;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.Version;
import org.springframework.data.mongodb.core.mapping.Document;

/** One timeline document per physical corridor / linked itinerary. */
@Document("car_trip_timelines")
public class TripTimeline {
    @Id public String id;
    @Version public Long version;
    public List<TripTimelinePolicy.Moment> moments;
    public List<TripRoutePolicy.Stop> route;
    public String lastReason, updatedBy;
    public LocalDateTime updatedAt;
}
