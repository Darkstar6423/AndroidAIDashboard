package com.george.evedashboardandroid;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

/** iCalendar parsing for the month calendar. */
public class CalDavClientTest {

    private static final ZoneId NEW_YORK = ZoneId.of("America/New_York");

    private static List<CalDavClient.Event> parse(String... lines) {
        return CalDavClient.parseEvents("BEGIN:VCALENDAR\r\n" + String.join("\r\n", lines)
                + "\r\nEND:VCALENDAR\r\n", null, NEW_YORK);
    }

    @Test
    public void utcTimesAreShownInLocalTime() {
        List<CalDavClient.Event> e = parse("BEGIN:VEVENT", "SUMMARY:Dentist",
                "DTSTART:20261228T150000Z", "DTEND:20261228T160000Z", "END:VEVENT");
        assertEquals(1, e.size());
        assertEquals("Dentist", e.get(0).title);
        assertEquals(10, e.get(0).start.getHour()); // 15:00 UTC = 10:00 in New York (winter)
        assertTrue(e.get(0).occursOn(LocalDate.of(2026, 12, 28)));
        assertFalse(e.get(0).occursOn(LocalDate.of(2026, 12, 29)));
    }

    @Test
    public void allDayEventsSpanTheirDays() {
        List<CalDavClient.Event> e = parse("BEGIN:VEVENT", "SUMMARY:Trip",
                "DTSTART;VALUE=DATE:20261230", "DTEND;VALUE=DATE:20270102", "END:VEVENT");
        assertTrue(e.get(0).allDay);
        assertTrue(e.get(0).occursOn(LocalDate.of(2026, 12, 30)));
        assertTrue(e.get(0).occursOn(LocalDate.of(2027, 1, 1)));
        assertFalse(e.get(0).occursOn(LocalDate.of(2027, 1, 2))); // DTEND is exclusive
    }

    @Test
    public void tzidFoldingEscapesAlarmsAndCancelled() {
        List<CalDavClient.Event> e = parse(
                "BEGIN:VEVENT", "SUMMARY:Long title\\, with comma", " continued",
                "DTSTART;TZID=Europe/London:20261228T090000", "DURATION:PT1H",
                "BEGIN:VALARM", "TRIGGER:-PT15M", "DTSTART:19700101T000000", "END:VALARM",
                "END:VEVENT",
                "BEGIN:VEVENT", "SUMMARY:Gone", "STATUS:CANCELLED", "DTSTART:20261228T100000Z", "END:VEVENT");
        assertEquals(1, e.size());
        assertEquals("Long title, with commacontinued", e.get(0).title);
        assertEquals(4, e.get(0).start.getHour()); // 09:00 London = 04:00 New York
        assertEquals(5, e.get(0).end.getHour());
    }

    @Test
    public void appleColours() {
        assertEquals(0xFF0082C9, CalDavClient.parseColor("#0082C9"));
        assertEquals(0xFF0082C9, CalDavClient.parseColor("#0082C9FF"));
    }
}
