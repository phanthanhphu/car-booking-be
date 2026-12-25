package org.bsl.carbooking.car;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Backend-only scheduled departure. Never calls finish; no browser session is required. */
@Component
public class CarTripAutoStartJob {
    private static final Logger log=LoggerFactory.getLogger(CarTripAutoStartJob.class);
    private final CarBookingService service;
    public CarTripAutoStartJob(CarBookingService service){this.service=service;}
    @Scheduled(fixedDelayString="${app.car-booking.return-recovery-interval-ms:60000}",initialDelay=10000)
    public void recoverReturns(){
        for(String id:service.completedRoundTripIds()){
            try{org.bsl.carbooking.audit.AuditOperation.run("recoverReturnLeg","car_bookings",()->service.recoverReturnLeg(id));}catch(RuntimeException e){log.warn("Could not recover return leg for {}",id,e);}
        }
    }
    @Scheduled(fixedDelayString="${app.car-booking.auto-start-interval-ms:10000}",initialDelay=5000)
    public void startDueTrips(){
        for(String id:service.dueDepartureIds()){
            try{org.bsl.carbooking.audit.AuditOperation.run("autoStartDue","car_bookings",()->service.autoStartDue(id));}
            catch(RuntimeException e){log.warn("Could not auto-start car booking {}; will recheck next cycle",id,e);}
        }
    }
}
