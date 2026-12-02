package org.bsl.carbooking.car;
import java.util.List;
import org.springframework.data.mongodb.repository.MongoRepository;
public interface RecurringScheduleRepository extends MongoRepository<RecurringSchedule,String> {
    List<RecurringSchedule> findByActiveTrue();
}
