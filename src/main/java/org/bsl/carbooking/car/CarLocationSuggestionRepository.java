package org.bsl.carbooking.car;

import java.util.List;
import org.springframework.data.mongodb.repository.MongoRepository;

public interface CarLocationSuggestionRepository extends MongoRepository<CarLocationSuggestion,String> {
    List<CarLocationSuggestion> findByStatusOrderByCreatedAtAsc(String status);
    List<CarLocationSuggestion> findByRequesterIdAndStatus(String requesterId,String status);
}
