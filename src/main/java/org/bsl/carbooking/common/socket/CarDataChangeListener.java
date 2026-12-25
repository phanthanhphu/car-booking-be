package org.bsl.carbooking.common.socket;

import org.bsl.carbooking.car.*;
import org.bsl.carbooking.model.*;
import org.springframework.data.mongodb.core.mapping.event.*;
import org.springframework.stereotype.Component;

/** Invalidation only: never broadcast entity data or credentials. The publisher waits for commit. */
@Component
public class CarDataChangeListener extends AbstractMongoEventListener<Object> {
    private final AppSocketPublisher publisher;
    public CarDataChangeListener(AppSocketPublisher publisher) { this.publisher = publisher; }
    @Override public void onAfterSave(AfterSaveEvent<Object> event) {
        if (event.getSource() != null) changed(event.getSource().getClass());
    }
    @Override public void onAfterDelete(AfterDeleteEvent<Object> event) { changed(event.getType()); }
    private void changed(Class<?> type) {
        if (type == null) return;
        if (CarBooking.class.isAssignableFrom(type) || CarAuditEvent.class.isAssignableFrom(type)) publisher.publish("CAR_BOOKING_CHANGED");
        else if (Vehicle.class.isAssignableFrom(type) || Driver.class.isAssignableFrom(type)) publisher.publish("CAR_RESOURCE_CHANGED");
        else if (CarLocation.class.isAssignableFrom(type) || CarLocationSuggestion.class.isAssignableFrom(type)) publisher.publish("CAR_LOCATION_CHANGED");
        else if (RecurringSchedule.class.isAssignableFrom(type)) publisher.publish("CAR_SCHEDULE_CHANGED");
        else if (MailSettings.class.isAssignableFrom(type) || MailSenderIdentity.class.isAssignableFrom(type) || MailTemplateCustomization.class.isAssignableFrom(type)) publisher.publish("MAIL_CONFIG_CHANGED");
        else if (MailOutboxMessage.class.isAssignableFrom(type)) publisher.publish("MAIL_OUTBOX_CHANGED");
    }
}
