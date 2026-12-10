package org.bsl.carbooking.common;

import java.time.*;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.regex.*;

/** Formats human-readable text only. API timestamps and persisted data stay unchanged. */
public final class DisplayDateTime {
    private DisplayDateTime() {}
    private static final DateTimeFormatter FORMAT = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm");
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private static final ZoneId ZONE = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final Pattern STAMP = Pattern.compile("\\b\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}(?::\\d{2}(?:\\.\\d+)?)?(?:Z|[+-]\\d{2}:\\d{2})?(?![\\d:])");
    private static final Pattern DAY = Pattern.compile("(?<![\\w/=?&-])\\d{4}-\\d{2}-\\d{2}(?![\\w:/?&=-])");
    public static String inText(String text) {
        if (text == null) return null;
        Matcher m = STAMP.matcher(text);
        StringBuffer out = new StringBuffer();
        while (m.find()) {
            String stamp = m.group(), formatted = stamp;
            try {
                LocalDateTime local;
                try { local = OffsetDateTime.parse(stamp).atZoneSameInstant(ZONE).toLocalDateTime(); }
                catch (DateTimeParseException e) { local = LocalDateTime.parse(stamp); }
                formatted = local.format(FORMAT);
            } catch (DateTimeParseException ignored) { /* keep invalid input unchanged */ }
            m.appendReplacement(out, Matcher.quoteReplacement(formatted));
        }
        m.appendTail(out);
        Matcher days = DAY.matcher(out.toString());
        StringBuffer result = new StringBuffer();
        while (days.find()) {
            String day = days.group(), formatted = day;
            try { formatted = LocalDate.parse(day).format(DATE); }
            catch (DateTimeParseException ignored) { /* preserve invalid text */ }
            days.appendReplacement(result, Matcher.quoteReplacement(formatted));
        }
        days.appendTail(result);
        return result.toString();
    }
}
