package org.bsl.carbooking.audit;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AuditOperationTest {
    @Test void independentActionsGetUniqueIds(){
        assertNotEquals(AuditOperation.create("create","car_bookings").id(),AuditOperation.create("create","car_bookings").id());
    }
    @Test void businessRecordWinsOverSideEffects(){
        var operation=AuditOperation.create("create","car_bookings");
        assertTrue(operation.priority("car_bookings")<operation.priority("notifications"));
        assertTrue(operation.priority("car_bookings")<operation.priority("mail_outbox"));
        var schedule=AuditOperation.create("create","car_recurring_schedules");
        assertTrue(schedule.priority("car_recurring_schedules")<schedule.priority("car_bookings"));
    }
    @Test void backgroundScopeIsClearedEvenOnFailure(){
        assertNull(AuditOperation.background());
        assertThrows(IllegalStateException.class,()->AuditOperation.run("autoStartDue","car_bookings",()->{
            assertNotNull(AuditOperation.background());throw new IllegalStateException();
        }));
        assertNull(AuditOperation.background());
    }
    @Test void routeIdentifiesPrimaryModule(){
        assertEquals("car_bookings",AuditOperation.primary("/api/car-bookings/123/cancel"));
        assertEquals("employee_directory",AuditOperation.primary("/api/admin/users/employees/import"));
        assertEquals("car_recurring_schedules",AuditOperation.primary("/api/car-schedules/123/resources"));
        assertEquals("mail_template_customizations",AuditOperation.primary("/api/admin/mail/car-templates"));
    }
}
