package org.bsl.carbooking.common;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;

class DisplayDateTimeTest {
    @Test void formatsHumanReadableDatesWithoutChangingIdentifiersOrUrls() {
        assertEquals("Date: 07/12/2026", DisplayDateTime.inText("Date: 2026-12-07"));
        assertEquals("07/12/2026 14:30", DisplayDateTime.inText("2026-12-07T14:30:00"));
        assertEquals("07/12/2026 01:00", DisplayDateTime.inText("2026-12-06T18:00:00Z"));
        assertEquals("schedule-x-2026-12-07", DisplayDateTime.inText("schedule-x-2026-12-07"));
        assertEquals("https://example.com/2026-12-07", DisplayDateTime.inText("https://example.com/2026-12-07"));
        assertEquals("2026-02-29", DisplayDateTime.inText("2026-02-29"));
    }
}
