package org.bsl.carbooking.car;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
@Component
public class RecurringScheduleJob {
    private static final Logger log=LoggerFactory.getLogger(RecurringScheduleJob.class);
    private final RecurringScheduleService service;
    public RecurringScheduleJob(RecurringScheduleService s){service=s;}
    @Scheduled(fixedDelayString="${app.car-booking.schedule-interval-ms:60000}",initialDelay=10000)
    public void generate(){for(String id:service.activeIds())try{org.bsl.carbooking.audit.AuditOperation.run("generateSchedule","car_recurring_schedules",()->service.generate(id));}catch(RuntimeException e){log.warn("Recurring schedule {} could not generate; will retry",id,e);}}
}
