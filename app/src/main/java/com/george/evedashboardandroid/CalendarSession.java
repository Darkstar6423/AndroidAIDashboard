package com.george.evedashboardandroid;

import androidx.annotation.Nullable;

import java.time.YearMonth;

/**
 * Whether the calendar panel is showing, and which month. Shared between
 * {@link VoiceCommandService} (the "calendar" voice command opens it, "sleep" closes it) and
 * {@link MainActivity} (which shows it). Main thread only.
 *
 * Like the chat window, an open calendar keeps the screen on until it is closed.
 */
public final class CalendarSession {

    /** Called on the main thread whenever the panel opens, closes or changes month. */
    public interface Listener {
        void onCalendarChanged();
    }

    private static final CalendarSession INSTANCE = new CalendarSession();

    public static CalendarSession get() {
        return INSTANCE;
    }

    private boolean visible;
    private YearMonth month = YearMonth.now();
    @Nullable private Listener listener;

    private CalendarSession() {}

    public void setListener(@Nullable Listener listener) {
        this.listener = listener;
    }

    public boolean isVisible() {
        return visible;
    }

    public YearMonth month() {
        return month;
    }

    /** Opens the panel on the current month. */
    public void show() {
        visible = true;
        month = YearMonth.now();
        changed();
    }

    public void showMonth(YearMonth m) {
        month = m;
        changed();
    }

    public void close() {
        if (!visible) return;
        visible = false;
        changed();
    }

    private void changed() {
        if (listener != null) listener.onCalendarChanged();
    }
}
