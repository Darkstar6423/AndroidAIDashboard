package com.george.evedashboardandroid;

import android.app.Activity;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.text.format.DateFormat;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.core.content.ContextCompat;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.time.format.TextStyle;
import java.time.temporal.TemporalAdjusters;
import java.time.temporal.WeekFields;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * The month-grid calendar panel (layout/calendar_window.xml), filled from {@link CalDavClient}.
 * Shows the month in {@link CalendarSession}; the arrows change month, the X closes it. Each day
 * shows its first events (all-day first, then by time) coloured by calendar, and "+N more".
 */
public final class CalendarWindow {

    private final Activity activity;
    private final CalDavClient client;
    private final View panel;
    private final TextView title;
    private final TextView status;
    private final LinearLayout weekdays;
    private final LinearLayout grid;
    private final float density;

    /** Month currently drawn (null when closed), and a counter to ignore late replies. */
    private YearMonth shownMonth;
    private int loadCount;

    public CalendarWindow(Activity activity, CalDavClient client) {
        this.activity = activity;
        this.client = client;
        panel = activity.findViewById(R.id.calendar_panel);
        title = activity.findViewById(R.id.cal_title);
        status = activity.findViewById(R.id.cal_status);
        weekdays = activity.findViewById(R.id.cal_weekdays);
        grid = activity.findViewById(R.id.cal_grid);
        density = activity.getResources().getDisplayMetrics().density;

        CalendarSession session = CalendarSession.get();
        activity.findViewById(R.id.btn_cal_close).setOnClickListener(v -> session.close());
        activity.findViewById(R.id.btn_cal_prev).setOnClickListener(v ->
                session.showMonth(session.month().minusMonths(1)));
        activity.findViewById(R.id.btn_cal_next).setOnClickListener(v ->
                session.showMonth(session.month().plusMonths(1)));
    }

    /** Shows or hides the panel to match {@link CalendarSession}, loading the month if it changed. */
    public void render() {
        CalendarSession session = CalendarSession.get();
        if (!session.isVisible()) {
            panel.setVisibility(View.GONE);
            shownMonth = null;
            return;
        }
        panel.setVisibility(View.VISIBLE);
        if (!session.month().equals(shownMonth)) load(session.month());
    }

    private void load(YearMonth month) {
        shownMonth = month;
        int request = ++loadCount;

        DayOfWeek firstDay = WeekFields.of(Locale.getDefault()).getFirstDayOfWeek();
        LocalDate gridStart = month.atDay(1).with(TemporalAdjusters.previousOrSame(firstDay));
        int lead = (int) java.time.temporal.ChronoUnit.DAYS.between(gridStart, month.atDay(1));
        int weeks = (lead + month.lengthOfMonth() + 6) / 7;
        LocalDate gridEnd = gridStart.plusWeeks(weeks);

        title.setText(month.atDay(1).format(DateTimeFormatter.ofPattern("LLLL yyyy", Locale.getDefault())));
        drawWeekdays(firstDay);
        drawGrid(month, gridStart, weeks, Collections.emptyList());
        showStatus(activity.getString(R.string.cal_loading));

        client.loadEvents(gridStart, gridEnd, () -> request == loadCount, new CalDavClient.Result() {
            @Override
            public void onEvents(List<CalDavClient.Event> events) {
                if (request != loadCount) return; // a newer month was asked for meanwhile
                showStatus(null);
                drawGrid(month, gridStart, weeks, events);
            }

            @Override
            public void onError(String message) {
                if (request != loadCount) return;
                showStatus(message);
            }
        });
    }

    private void showStatus(String message) {
        // INVISIBLE, not GONE: the status line also pushes the close button to the far end.
        status.setVisibility(message == null ? View.INVISIBLE : View.VISIBLE);
        status.setText(message);
    }

    // ------------------------------------------------------------------ drawing

    private void drawWeekdays(DayOfWeek firstDay) {
        weekdays.removeAllViews();
        for (int i = 0; i < 7; i++) {
            TextView t = new TextView(activity);
            t.setText(firstDay.plus(i).getDisplayName(TextStyle.SHORT, Locale.getDefault()));
            t.setGravity(Gravity.CENTER);
            t.setTextSize(13);
            t.setTextColor(color(R.color.dash_text_dim));
            weekdays.addView(t, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        }
    }

    private void drawGrid(YearMonth month, LocalDate gridStart, int weeks, List<CalDavClient.Event> events) {
        grid.removeAllViews();
        LocalDate today = LocalDate.now();
        int maxEvents = weeks >= 6 ? 2 : 3;
        for (int w = 0; w < weeks; w++) {
            LinearLayout row = new LinearLayout(activity);
            row.setOrientation(LinearLayout.HORIZONTAL);
            for (int d = 0; d < 7; d++) {
                LocalDate day = gridStart.plusDays(w * 7L + d);
                row.addView(dayCell(day, YearMonth.from(day).equals(month), day.equals(today),
                                eventsOn(day, events), maxEvents),
                        new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1));
            }
            grid.addView(row, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));
        }
    }

    private View dayCell(LocalDate day, boolean inMonth, boolean isToday,
                         List<CalDavClient.Event> dayEvents, int maxEvents) {
        LinearLayout cell = new LinearLayout(activity);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setBackgroundResource(isToday ? R.drawable.cal_cell_today : R.drawable.cal_cell);
        int pad = dp(4);
        cell.setPadding(pad, pad, pad, pad);

        TextView number = new TextView(activity);
        number.setText(String.valueOf(day.getDayOfMonth()));
        number.setTextSize(13);
        number.setTextColor(color(inMonth ? R.color.dash_text : R.color.dash_text_dim));
        if (isToday) number.setTypeface(number.getTypeface(), Typeface.BOLD);
        cell.addView(number);

        boolean h24 = DateFormat.is24HourFormat(activity);
        DateTimeFormatter time = DateTimeFormatter.ofPattern(h24 ? "H:mm" : "h:mma", Locale.US);
        int shown = Math.min(maxEvents, dayEvents.size());
        for (int i = 0; i < shown; i++) {
            CalDavClient.Event e = dayEvents.get(i);
            TextView chip = new TextView(activity);
            String label = e.allDay || e.start == null || !e.start.toLocalDate().equals(day)
                    ? e.title : shortTime(e.start.format(time), h24) + " " + e.title;
            chip.setText(label);
            chip.setTextSize(11);
            chip.setSingleLine(true);
            chip.setEllipsize(TextUtils.TruncateAt.END);
            chip.setTextColor(color(inMonth ? R.color.dash_text : R.color.dash_text_dim));
            chip.setPadding(dp(4), 0, dp(4), 0);
            chip.setBackground(chipBackground(e.calendar != null ? e.calendar.color : 0xFF3B82F6));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.topMargin = dp(2);
            cell.addView(chip, lp);
        }
        if (dayEvents.size() > shown) {
            TextView more = new TextView(activity);
            more.setText(activity.getString(R.string.cal_more, dayEvents.size() - shown));
            more.setTextSize(11);
            more.setTextColor(color(R.color.dash_text_dim));
            cell.addView(more);
        }
        return cell;
    }

    /** "6:00PM" -> "6:00p", to keep chips short; 24-hour times unchanged. */
    private static String shortTime(String formatted, boolean h24) {
        if (h24) return formatted;
        return formatted.replace("AM", "a").replace("PM", "p");
    }

    /** The calendar's colour, see-through, with rounded corners. */
    private GradientDrawable chipBackground(int calendarColor) {
        GradientDrawable g = new GradientDrawable();
        g.setColor((calendarColor & 0x00FFFFFF) | 0x66000000);
        g.setCornerRadius(dp(4));
        return g;
    }

    /** Events on a day: all-day first, then by start time. */
    private static List<CalDavClient.Event> eventsOn(LocalDate day, List<CalDavClient.Event> events) {
        List<CalDavClient.Event> result = new ArrayList<>();
        for (CalDavClient.Event e : events) if (e.occursOn(day)) result.add(e);
        result.sort((a, b) -> {
            if (a.allDay != b.allDay) return a.allDay ? -1 : 1;
            if (a.allDay) return a.title.compareToIgnoreCase(b.title);
            return a.start.compareTo(b.start);
        });
        return result;
    }

    private int color(int res) {
        return ContextCompat.getColor(activity, res);
    }

    private int dp(int v) {
        return Math.round(v * density);
    }
}
