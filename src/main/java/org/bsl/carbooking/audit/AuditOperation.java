package org.bsl.carbooking.audit;

import java.util.UUID;
import java.util.function.Supplier;

/** A server-generated correlation scope; never use a client-supplied ID or timestamp. */
public record AuditOperation(String id, String name, String primaryCollection) {
    private static final ThreadLocal<AuditOperation> BACKGROUND = new ThreadLocal<>();
    public static AuditOperation create(String name, String primaryCollection) {
        return new AuditOperation(UUID.randomUUID().toString(), name, primaryCollection);
    }
    public static AuditOperation background() { return BACKGROUND.get(); }
    public static void run(String name, String primaryCollection, Runnable task) {
        AuditOperation previous = BACKGROUND.get();
        BACKGROUND.set(create(name, primaryCollection));
        try { task.run(); }
        finally { if (previous == null) BACKGROUND.remove(); else BACKGROUND.set(previous); }
    }
    public int priority(String collection) {
        if (collection.equals(primaryCollection)) return 0;
        if (collection.equals("notifications") || collection.equals("mail_outbox")) return 2;
        return 1;
    }
    public static String primary(String path) {
        if (path.contains("/car-bookings") && path.endsWith("/timeline")) return "car_trip_timelines";
        if (path.contains("/car-bookings")) return "car_bookings";
        if (path.contains("/car-schedules")) return "car_recurring_schedules";
        if (path.contains("/car-resources/vehicles")) return "car_vehicles";
        if (path.contains("/car-resources/drivers")) return "car_drivers";
        if (path.contains("/car-location-suggestions")) return "car_location_suggestions";
        if (path.contains("/car-locations")) return "car_locations";
        if (path.contains("/admin/users/employees") || path.contains("/admin/users/approvers")) return "employee_directory";
        if (path.contains("/admin/users")) return "users";
        if (path.contains("/notifications")) return "notifications";
        if (path.contains("/mail") && (path.contains("/templates") || path.contains("/car-templates"))) return "mail_template_customizations";
        if (path.contains("/mail") && (path.contains("/senders") || path.contains("/default-sender"))) return "mail_sender_identities";
        if (path.contains("/mail") && path.contains("/outbox")) return "mail_outbox";
        if (path.contains("/mail")) return "mail_settings";
        return "";
    }
}
