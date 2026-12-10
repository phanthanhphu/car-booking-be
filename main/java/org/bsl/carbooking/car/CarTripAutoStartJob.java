package org.bsl.carbooking.car;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Backend-only scheduled departure and recurring completion. No browser session is required. */
@Component
public class CarTripAutoStartJob {
    private static final Logger log=LoggerFactory.getLogger(CarTripAutoStartJob.class);
    private final CarBookingService service;
    public CarTripAutoStartJob(CarBookingService service){this.service=service;}
    @Scheduled(fixedDelayString="${app.car-booking.return-recovery-interval-ms:60000}",initialDelay=10000)
    public void recoverReturns(){
        for(String id:service.completedRoundTripIds()){
            try{service.recoverReturnLeg(id);}catch(RuntimeException e){log.warn("Could not recover return leg for {}",id,e);}
        }
    }
    @Scheduled(fixedDelayString="${app.car-booking.auto-end-interval-ms:10000}",initialDelay=4000)
    public void endDueRecurringTrips(){
        for(String id:service.dueRecurringCompletionIds()){
            try{service.autoFinishDue(id);}
            catch(RuntimeException e){log.warn("Could not auto-end recurring booking {}; will recheck next cycle",id,e);}
        }
    }
    @Scheduled(fixedDelayString="${app.car-booking.auto-start-interval-ms:10000}",initialDelay=5000)
    public void startDueTrips(){
        for(String id:service.dueDepartureIds()){
            try{service.autoStartDue(id);}
            catch(RuntimeException e){log.warn("Could not auto-start car booking {}; will recheck next cycle",id,e);}
        }
    }
}
