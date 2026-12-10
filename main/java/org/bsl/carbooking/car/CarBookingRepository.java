package org.bsl.carbooking.car;
import java.util.List;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.mongodb.repository.Query;
import org.springframework.data.mongodb.repository.MongoRepository;
public interface CarBookingRepository extends MongoRepository<CarBooking,String> {
    List<CarBooking> findByRecurringScheduleIdOrderByPickupAtDesc(String recurringScheduleId);
    List<CarBooking> findByRequesterIdOrderByCreatedAtDesc(String requesterId);
    List<CarBooking> findByManagerEmailIgnoreCaseOrderByCreatedAtDesc(String email);
    @Query(value="{ '$or': [ {'managerId':?0}, {'managerId':{'$in':[null,'']}, 'managerEmail':{'$regex':?1,'$options':'i'}} ] }",sort="{'createdAt':-1}")
    List<CarBooking> findForManager(String id,String exactEmailRegex);
    List<CarBooking> findAllByOrderByCreatedAtDesc();
    List<CarBooking> findByStatusInAndPickupAtLessThanAndReturnAtGreaterThanOrderByPickupAtAscIdAsc(
        List<CarBookingStatus> statuses, java.time.LocalDateTime end, java.time.LocalDateTime start);
    List<CarBooking> findByStatusInOrderByCreatedAtDesc(List<CarBookingStatus> statuses);
    List<CarBooking> findByStatusAndPickupAtLessThanEqualOrderByPickupAtAscIdAsc(CarBookingStatus status, java.time.LocalDateTime now);
    List<CarBooking> findByStatusAndReturnAtLessThanEqualAndRecurringScheduleIdIsNotNullOrderByReturnAtAscIdAsc(CarBookingStatus status, java.time.LocalDateTime now);
    List<CarBooking> findByRoundTripTrueAndStatus(CarBookingStatus status);
    long countByStatusIn(List<CarBookingStatus> statuses);
    Page<CarBooking> findByStatusIn(List<CarBookingStatus> statuses, Pageable pageable);
    @Query("{ 'status': { '$in': ?0 }, '$or': [ {'pickupLocation': {'$regex': ?1, '$options':'i'}}, {'destination': {'$regex': ?1, '$options':'i'}}, {'purpose': {'$regex': ?1, '$options':'i'}}, {'requesterName': {'$regex': ?1, '$options':'i'}}, {'requesterEmail': {'$regex': ?1, '$options':'i'}}, {'managerEmail': {'$regex': ?1, '$options':'i'}}, {'assignedVehiclePlate': {'$regex': ?1, '$options':'i'}} ] }")
    Page<CarBooking> searchByStatus(List<CarBookingStatus> statuses, String literalRegex, Pageable pageable);
}
