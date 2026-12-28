package com.george.evedashboardandroid;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import androidx.annotation.Nullable;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;

import okhttp3.Credentials;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * Reads calendar events over CalDAV (the calendar side of WebDAV), using the WebDAV address and
 * login from {@link ServerSettings}. Works with Nextcloud and other standard CalDAV servers.
 *
 * Calendars are found the standard way, starting from the WebDAV folder address:
 *   1. PROPFIND -> current-user-principal, asked of the WebDAV address, then of the DAV root
 *      above it (Nextcloud only answers there: /remote.php/dav/), then of /.well-known/caldav
 *   2. PROPFIND {principal}        -> calendar-home-set
 *   3. PROPFIND {home}, Depth 1    -> every calendar that holds events (name, colour)
 * Events come from a calendar-query REPORT per calendar with a time range. The query asks the
 * server to expand repeating events into single occurrences (in UTC), so no recurrence rules
 * need handling here.
 */
public final class CalDavClient {

    private static final String TAG = "CalDavClient";

    private static final String DAV = "DAV:";
    private static final String CALDAV = "urn:ietf:params:xml:ns:caldav";
    private static final String APPLE = "http://apple.com/ns/ical/";
    private static final MediaType XML = MediaType.get("application/xml; charset=utf-8");
    private static final DateTimeFormatter UTC_STAMP =
            DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'", Locale.ROOT).withZone(ZoneOffset.UTC);

    /** One calendar on the server. */
    public static final class Calendar {
        public final String href;
        public final String name;
        /** ARGB, from the calendar's colour in Nextcloud. */
        public final int color;

        Calendar(String href, String name, int color) {
            this.href = href;
            this.name = name;
            this.color = color;
        }
    }

    /** One event (or one occurrence of a repeating event). */
    public static final class Event {
        public final String title;
        @Nullable public final Calendar calendar;
        public final boolean allDay;
        /** All-day events: first day, and the day after the last (exclusive). */
        @Nullable public final LocalDate startDate, endDate;
        /** Timed events, in the tablet's time zone. */
        @Nullable public final ZonedDateTime start, end;

        Event(String title, @Nullable Calendar calendar, LocalDate startDate, LocalDate endDate) {
            this.title = title;
            this.calendar = calendar;
            this.allDay = true;
            this.startDate = startDate;
            this.endDate = endDate;
            this.start = null;
            this.end = null;
        }

        Event(String title, @Nullable Calendar calendar, ZonedDateTime start, ZonedDateTime end) {
            this.title = title;
            this.calendar = calendar;
            this.allDay = false;
            this.startDate = null;
            this.endDate = null;
            this.start = start;
            this.end = end;
        }

        /** True if any part of the event falls on {@code day}. */
        public boolean occursOn(LocalDate day) {
            if (allDay) return !day.isBefore(startDate) && day.isBefore(endDate);
            ZonedDateTime dayStart = day.atStartOfDay(start.getZone());
            ZonedDateTime dayEnd = day.plusDays(1).atStartOfDay(start.getZone());
            if (!end.isAfter(start)) return !start.isBefore(dayStart) && start.isBefore(dayEnd);
            return start.isBefore(dayEnd) && end.isAfter(dayStart);
        }
    }

    /** Called on the main thread. */
    public interface Result {
        void onEvents(List<Event> events);
        void onError(String message);
    }

    private final ServerSettings settings;
    private final OkHttpClient client = new OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .followRedirects(false) // request() follows them itself, keeping the method
            .build();
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());

    /** Calendars found last time, and for which address + user (re-found if those change). */
    private List<Calendar> calendars;
    private String calendarsFor;

    public CalDavClient(ServerSettings settings) {
        this.settings = settings;
    }

    /**
     * Loads every event between {@code from} and {@code toExclusive} from all calendars. Requests
     * run one at a time; one whose {@code stillWanted} is false by its turn is skipped (e.g. a
     * month paged past).
     */
    public void loadEvents(LocalDate from, LocalDate toExclusive,
                           java.util.function.BooleanSupplier stillWanted, Result result) {
        worker.execute(() -> {
            if (!stillWanted.getAsBoolean()) return;
            try {
                List<Event> events = fetchEvents(from, toExclusive);
                main.post(() -> result.onEvents(events));
            } catch (CalDavException e) {
                Log.w(TAG, e.getMessage(), e.getCause());
                main.post(() -> result.onError(e.getMessage()));
            }
        });
    }

    // ------------------------------------------------------------------ requests (worker thread)

    private List<Event> fetchEvents(LocalDate from, LocalDate toExclusive) throws CalDavException {
        if (!settings.isWebDavConfigured()) throw new CalDavException("WebDAV isn't set up yet. Add it in Settings.");
        HttpUrl base = HttpUrl.parse(settings.getWebDavUrl() + "/");
        if (base == null) throw new CalDavException("The WebDAV address in Settings isn't valid.");

        String key = settings.getWebDavUrl() + "|" + settings.getWebDavUsername();
        if (calendars == null || !key.equals(calendarsFor)) {
            calendars = findCalendars(base);
            calendarsFor = key;
            Log.i(TAG, "Found " + calendars.size() + " calendars");
        }

        ZoneId zone = ZoneId.systemDefault();
        String start = UTC_STAMP.format(from.atStartOfDay(zone));
        String end = UTC_STAMP.format(toExclusive.atStartOfDay(zone));
        String query = "<?xml version=\"1.0\" encoding=\"utf-8\"?>"
                + "<c:calendar-query xmlns:d=\"DAV:\" xmlns:c=\"" + CALDAV + "\">"
                + "<d:prop><c:calendar-data><c:expand start=\"" + start + "\" end=\"" + end + "\"/></c:calendar-data></d:prop>"
                + "<c:filter><c:comp-filter name=\"VCALENDAR\"><c:comp-filter name=\"VEVENT\">"
                + "<c:time-range start=\"" + start + "\" end=\"" + end + "\"/>"
                + "</c:comp-filter></c:comp-filter></c:filter></c:calendar-query>";

        List<Event> events = new ArrayList<>();
        for (Calendar calendar : calendars) {
            Document doc = request("REPORT", base.resolve(calendar.href), 1, query);
            NodeList data = doc.getElementsByTagNameNS(CALDAV, "calendar-data");
            for (int i = 0; i < data.getLength(); i++) {
                events.addAll(parseEvents(data.item(i).getTextContent(), calendar, zone));
            }
        }
        return events;
    }

    /** Where to ask for the principal, most specific first. */
    private static List<HttpUrl> principalCandidates(HttpUrl base) {
        List<HttpUrl> list = new ArrayList<>();
        list.add(base);
        String path = base.encodedPath();
        int dav = path.indexOf("/dav/");
        if (dav >= 0) {
            HttpUrl root = base.resolve(path.substring(0, dav + 5));
            if (root != null && !root.equals(base)) list.add(root);
        }
        HttpUrl wellKnown = base.resolve("/.well-known/caldav");
        if (wellKnown != null) list.add(wellKnown);
        return list;
    }

    private List<Calendar> findCalendars(HttpUrl base) throws CalDavException {
        HttpUrl principal = null;
        CalDavException lastError = null;
        for (HttpUrl candidate : principalCandidates(base)) {
            try {
                String href = firstHref(request("PROPFIND", candidate, 0,
                        "<d:propfind xmlns:d=\"DAV:\"><d:prop><d:current-user-principal/></d:prop></d:propfind>"),
                        DAV, "current-user-principal");
                if (href != null) {
                    principal = candidate.resolve(href);
                    break;
                }
            } catch (CalDavException e) {
                lastError = e;
            }
        }
        if (principal == null) {
            if (lastError != null && lastError.getMessage().contains("login")) throw lastError;
            throw new CalDavException("This WebDAV server doesn't offer calendars.");
        }

        String home = firstHref(request("PROPFIND", principal, 0,
                "<d:propfind xmlns:d=\"DAV:\" xmlns:c=\"" + CALDAV + "\"><d:prop><c:calendar-home-set/></d:prop></d:propfind>"),
                CALDAV, "calendar-home-set");
        if (home == null) throw new CalDavException("This WebDAV server doesn't offer calendars.");

        Document doc = request("PROPFIND", base.resolve(home), 1,
                "<d:propfind xmlns:d=\"DAV:\" xmlns:c=\"" + CALDAV + "\" xmlns:a=\"" + APPLE + "\"><d:prop>"
                        + "<d:resourcetype/><d:displayname/><a:calendar-color/><c:supported-calendar-component-set/>"
                        + "</d:prop></d:propfind>");
        List<Calendar> found = new ArrayList<>();
        NodeList responses = doc.getElementsByTagNameNS(DAV, "response");
        for (int i = 0; i < responses.getLength(); i++) {
            Element r = (Element) responses.item(i);
            Element type = first(r, DAV, "resourcetype");
            if (type == null || first(type, CALDAV, "calendar") == null) continue;
            if (!holdsEvents(r)) continue;
            Element href = first(r, DAV, "href");
            if (href == null) continue;
            Element name = first(r, DAV, "displayname");
            Element color = first(r, APPLE, "calendar-color");
            found.add(new Calendar(href.getTextContent().trim(),
                    name != null ? name.getTextContent().trim() : "",
                    parseColor(color != null ? color.getTextContent() : null)));
        }
        if (found.isEmpty()) throw new CalDavException("No calendars found on the WebDAV server.");
        return found;
    }

    /** Calendars that say which components they hold must list VEVENT (skips task-only lists). */
    private static boolean holdsEvents(Element response) {
        Element set = first(response, CALDAV, "supported-calendar-component-set");
        if (set == null) return true;
        NodeList comps = set.getElementsByTagNameNS(CALDAV, "comp");
        if (comps.getLength() == 0) return true;
        for (int i = 0; i < comps.getLength(); i++) {
            if ("VEVENT".equalsIgnoreCase(((Element) comps.item(i)).getAttribute("name"))) return true;
        }
        return false;
    }

    private Document request(String method, HttpUrl url, int depth, String body) throws CalDavException {
        // OkHttp doesn't follow redirects for PROPFIND/REPORT (e.g. /.well-known/caldav): do it here.
        for (int hop = 0; hop < 4; hop++) {
            Request.Builder rb = new Request.Builder()
                    .url(url)
                    .header("Depth", String.valueOf(depth))
                    .method(method, RequestBody.create(body, XML));
            if (!settings.getWebDavUsername().isEmpty()) {
                rb.header("Authorization", Credentials.basic(settings.getWebDavUsername(), settings.getWebDavPassword()));
            }
            try (Response response = client.newCall(rb.build()).execute(); ResponseBody rbody = response.body()) {
                int code = response.code();
                String location = response.header("Location");
                if (code >= 301 && code <= 308 && location != null) {
                    HttpUrl next = url.resolve(location);
                    // Only follow within the same server, so the login isn't sent elsewhere.
                    if (next == null || !next.host().equals(url.host())) {
                        throw new CalDavException("The calendar server redirected somewhere else.");
                    }
                    url = next;
                    continue;
                }
                if (code == 401 || code == 403) throw new CalDavException("The WebDAV login was rejected.");
                if (code != 207) throw new CalDavException("The calendar server returned an error (" + code + ").");
                return parseXml(rbody != null ? rbody.string() : "");
            } catch (IOException e) {
                throw new CalDavException("Couldn't reach the calendar server.", e);
            }
        }
        throw new CalDavException("The calendar server redirected too many times.");
    }

    // ------------------------------------------------------------------ XML helpers

    private static Document parseXml(String xml) throws CalDavException {
        try {
            DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
            f.setNamespaceAware(true);
            DocumentBuilder b = f.newDocumentBuilder();
            return b.parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new CalDavException("The calendar server sent a reply that couldn't be read.", e);
        }
    }

    @Nullable
    private static Element first(Element parent, String ns, String name) {
        NodeList list = parent.getElementsByTagNameNS(ns, name);
        return list.getLength() > 0 ? (Element) list.item(0) : null;
    }

    /** The href inside the first {ns}name element of the reply. */
    @Nullable
    private static String firstHref(Document doc, String ns, String name) {
        NodeList list = doc.getElementsByTagNameNS(ns, name);
        if (list.getLength() == 0) return null;
        Element href = first((Element) list.item(0), DAV, "href");
        return href != null ? href.getTextContent().trim() : null;
    }

    /** "#RRGGBB" or "#RRGGBBAA" (Apple's format) to ARGB; a calm blue if missing. */
    static int parseColor(@Nullable String value) {
        int fallback = 0xFF3B82F6;
        if (value == null) return fallback;
        String v = value.trim();
        if (v.startsWith("#")) v = v.substring(1);
        try {
            if (v.length() == 6) return 0xFF000000 | Integer.parseInt(v, 16);
            if (v.length() == 8) {
                long rgba = Long.parseLong(v, 16);
                return (int) (((rgba & 0xFF) << 24) | (rgba >> 8));
            }
        } catch (NumberFormatException ignored) {
            // fall through
        }
        return fallback;
    }

    // ------------------------------------------------------------------ iCalendar

    /**
     * Reads the VEVENTs from iCalendar text. Handles UTC times (what an expanded query returns),
     * floating and TZID local times, all-day dates, DTEND or DURATION, and skips cancelled events.
     */
    static List<Event> parseEvents(String ics, @Nullable Calendar calendar, ZoneId zone) {
        if (ics == null) return Collections.emptyList();
        String unfolded = ics.replace("\r\n", "\n").replace("\n ", "").replace("\n\t", "");
        List<Event> events = new ArrayList<>();
        Map<String, String[]> props = null; // name -> {params, value}
        int nesting = 0; // VALARMs inside a VEVENT have their own DTSTART etc.: ignore them
        for (String line : unfolded.split("\n")) {
            if (line.isEmpty()) continue;
            if (line.equalsIgnoreCase("BEGIN:VEVENT")) {
                props = new HashMap<>();
                nesting = 0;
                continue;
            }
            if (props == null) continue;
            if (line.toUpperCase(Locale.ROOT).startsWith("BEGIN:")) { nesting++; continue; }
            if (line.toUpperCase(Locale.ROOT).startsWith("END:") && nesting > 0) { nesting--; continue; }
            if (line.equalsIgnoreCase("END:VEVENT")) {
                Event e = toEvent(props, calendar, zone);
                if (e != null) events.add(e);
                props = null;
                continue;
            }
            if (nesting > 0) continue;
            int colon = indexOfValueColon(line);
            if (colon < 0) continue;
            String head = line.substring(0, colon);
            int semi = head.indexOf(';');
            String name = (semi < 0 ? head : head.substring(0, semi)).toUpperCase(Locale.ROOT);
            String params = semi < 0 ? "" : head.substring(semi + 1);
            props.put(name, new String[]{params, line.substring(colon + 1)});
        }
        return events;
    }

    /** The colon that starts the value, skipping colons inside quoted parameters. */
    private static int indexOfValueColon(String line) {
        boolean quoted = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '"') quoted = !quoted;
            else if (c == ':' && !quoted) return i;
        }
        return -1;
    }

    @Nullable
    private static Event toEvent(Map<String, String[]> props, @Nullable Calendar calendar, ZoneId zone) {
        String[] status = props.get("STATUS");
        if (status != null && status[1].trim().equalsIgnoreCase("CANCELLED")) return null;
        String[] dtStart = props.get("DTSTART");
        if (dtStart == null) return null;
        String[] summary = props.get("SUMMARY");
        String title = summary != null ? unescape(summary[1]) : "(no title)";

        Object start = parseTime(dtStart[0], dtStart[1], zone);
        if (start == null) return null;
        String[] dtEnd = props.get("DTEND");
        String[] duration = props.get("DURATION");
        Object end = dtEnd != null ? parseTime(dtEnd[0], dtEnd[1], zone) : null;

        if (start instanceof LocalDate) {
            LocalDate s = (LocalDate) start;
            LocalDate e = end instanceof LocalDate ? (LocalDate) end : null;
            if (e == null && duration != null) {
                Duration d = parseDuration(duration[1]);
                if (d != null) e = s.plusDays(Math.max(1, d.toDays()));
            }
            if (e == null || !e.isAfter(s)) e = s.plusDays(1);
            return new Event(title, calendar, s, e);
        }
        ZonedDateTime s = (ZonedDateTime) start;
        ZonedDateTime e = end instanceof ZonedDateTime ? (ZonedDateTime) end : null;
        if (e == null && duration != null) {
            Duration d = parseDuration(duration[1]);
            if (d != null) e = s.plus(d);
        }
        if (e == null) e = s;
        return new Event(title, calendar, s, e);
    }

    /** A LocalDate for dates, a ZonedDateTime (in {@code zone}) for date-times; null if unreadable. */
    @Nullable
    private static Object parseTime(String params, String value, ZoneId zone) {
        String v = value.trim();
        try {
            if (params.toUpperCase(Locale.ROOT).contains("VALUE=DATE") && !params.toUpperCase(Locale.ROOT).contains("VALUE=DATE-TIME")
                    || v.length() == 8) {
                return LocalDate.parse(v, DateTimeFormatter.BASIC_ISO_DATE);
            }
            if (v.endsWith("Z")) {
                LocalDateTime utc = LocalDateTime.parse(v.substring(0, v.length() - 1),
                        DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss", Locale.ROOT));
                return utc.atOffset(ZoneOffset.UTC).atZoneSameInstant(zone);
            }
            LocalDateTime local = LocalDateTime.parse(v, DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss", Locale.ROOT));
            ZoneId tz = zone;
            for (String p : params.split(";")) {
                if (p.toUpperCase(Locale.ROOT).startsWith("TZID=")) {
                    try {
                        tz = ZoneId.of(p.substring(5).replace("\"", ""));
                    } catch (Exception ignored) {
                        // unknown zone name: keep the tablet's
                    }
                }
            }
            return local.atZone(tz).withZoneSameInstant(zone);
        } catch (Exception e) {
            return null;
        }
    }

    /** iCalendar durations: like ISO 8601 but may use weeks (P1W). */
    @Nullable
    private static Duration parseDuration(String value) {
        String v = value.trim();
        boolean negative = v.startsWith("-");
        if (negative || v.startsWith("+")) v = v.substring(1);
        try {
            Duration d;
            if (v.matches("P\\d+W")) d = Duration.ofDays(7L * Long.parseLong(v.substring(1, v.length() - 1)));
            else d = Duration.parse(v);
            return negative ? d.negated() : d;
        } catch (Exception e) {
            return null;
        }
    }

    private static String unescape(String text) {
        return text.replace("\\n", " ").replace("\\N", " ").replace("\\,", ",")
                .replace("\\;", ";").replace("\\\\", "\\").trim();
    }

    /** An error with a message fit to show on screen. */
    private static final class CalDavException extends Exception {
        CalDavException(String message) { super(message); }
        CalDavException(String message, Throwable cause) { super(message, cause); }
    }
}
