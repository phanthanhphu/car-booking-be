package org.bsl.carbooking.car;
import java.util.List;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.mongodb.repository.Query;
import org.springframework.data.mongodb.repository.MongoRepository;
public interface CarBookingRepository extends MongoRepository<CarBooking,String> {
    @Query("{ '$or': [ {'_id':{'$in':?0}}, {'tripId':{'$in':?0}}, {'continuationOfTripId':{'$in':?0}} ] }")
    List<CarBooking> findProgressMembers(java.util.Set<String> keys);
    List<CarBooking> findByRecurringScheduleIdOrderByPickupAtDesc(String recurringScheduleId);
    List<CarBooking> findByRequesterIdOrderByCreatedAtDesc(String requesterId);
    @Query(value="{ 'passengerDetails.email': ?0 }",sort="{'createdAt':-1}")
    List<CarBooking> findSharedByPassengerEmail(String normalizedEmail);
    List<CarBooking> findByManagerEmailIgnoreCaseOrderByCreatedAtDesc(String email);
    @Query(value="{ '$or': [ {'managerId':?0}, {'managerId':{'$in':[null,'']}, 'managerEmail':{'$regex':?1,'$options':'i'}} ] }",sort="{'createdAt':-1}")
    List<CarBooking> findForManager(String id,String exactEmailRegex);
    List<CarBooking> findAllByOrderByCreatedAtDesc();
    @Query("{ '$or': [ {'_id':?0}, {'tripId':?0}, {'continuationOfTripId':?0} ] }")
    List<CarBooking> findTimelineMembers(String key);
    List<CarBooking> findByStatusInAndPickupAtLessThanAndReturnAtGreaterThanOrderByPickupAtAscIdAsc(
        List<CarBookingStatus> statuses, java.time.LocalDateTime end, java.time.LocalDateTime start);
    List<CarBooking> findByStatusInOrderByCreatedAtDesc(List<CarBookingStatus> statuses);
    List<CarBooking> findByStatusAndPickupAtLessThanEqualOrderByPickupAtAscIdAsc(CarBookingStatus status, java.time.LocalDateTime now);
    List<CarBooking> findByRoundTripTrueAndStatus(CarBookingStatus status);
    long countByStatusIn(List<CarBookingStatus> statuses);
    Page<CarBooking> findByStatusIn(List<CarBookingStatus> statuses, Pageable pageable);
    @Query("{ 'status': { '$in': ?0 }, '$or': [ {'pickupLocation': {'$regex': ?1, '$options':'i'}}, {'destination': {'$regex': ?1, '$options':'i'}}, {'purpose': {'$regex': ?1, '$options':'i'}}, {'requesterName': {'$regex': ?1, '$options':'i'}}, {'requesterEmail': {'$regex': ?1, '$options':'i'}}, {'managerEmail': {'$regex': ?1, '$options':'i'}}, {'assignedVehiclePlate': {'$regex': ?1, '$options':'i'}} ] }")
    Page<CarBooking> searchByStatus(List<CarBookingStatus> statuses, String literalRegex, Pageable pageable);
    String ASSIGNMENT_SEARCH = "{ '$or': [ {'pickupLocation': {'$regex': ?0, '$options':'i'}}, {'destination': {'$regex': ?0, '$options':'i'}}, {'purpose': {'$regex': ?0, '$options':'i'}}, {'requesterName': {'$regex': ?0, '$options':'i'}}, {'requesterEmail': {'$regex': ?0, '$options':'i'}}, {'managerEmail': {'$regex': ?0, '$options':'i'}}, {'assignedVehiclePlate': {'$regex': ?0, '$options':'i'}} ] }";
    String SUBMISSION_EVIDENCE = "{ '$or': [ {'dispatchSubmissionId': {'$exists':true,'$nin':[null,'']}}, {'dispatchSubmittedById': {'$exists':true,'$nin':[null,'']}}, {'dispatchSubmittedAt': {'$ne':null}} ] }";
    String SUBMITTED = "{ '$and': [ {'dispatchApprovalPending':true}, {'dispatchDraft':{'$ne':true}}, " + SUBMISSION_EVIDENCE + " ] }";
    String RESERVED = "{ '$or': [ {'dispatchApprovalPending':true}, {'dispatchDraft':true} ] }";
    @Query("{ 'status':'ASSIGNED', '$and': [ " + RESERVED + ", {'$nor':[" + SUBMITTED + "]}, " + ASSIGNMENT_SEARCH + " ] }")
    Page<CarBooking> searchDispatchDrafts(String literalRegex, Pageable pageable);
    @Query("{ 'status':'ASSIGNED', '$and': [ " + SUBMITTED + ", " + ASSIGNMENT_SEARCH + " ] }")
    Page<CarBooking> searchSubmittedDispatch(String literalRegex, Pageable pageable);
    @Query("{ 'status':'ASSIGNED', '$and': [ {'$nor':[" + RESERVED + "]}, " + ASSIGNMENT_SEARCH + " ] }")
    Page<CarBooking> searchConfirmedAssignments(String literalRegex, Pageable pageable);
}
