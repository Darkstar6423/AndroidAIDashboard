package com.george.evedashboardandroid;

import android.os.SystemClock;

import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The voice chat shown on the dashboard, shared between {@link VoiceCommandService} (which
 * fills it in) and {@link MainActivity} (which displays it). Main thread only.
 *
 * The chat window opens when the first answer arrives and stays open, keeping the screen on,
 * until it is closed: by the "sleep" command or the window's close button.
 */
public final class ChatSession {

    public enum Role { USER, ASSISTANT, ERROR }

    public static final class Message {
        public final Role role;
        /** Markdown for answers, plain text otherwise. Null while the answer is still coming. */
        @Nullable public final String text;

        Message(Role role, @Nullable String text) {
            this.role = role;
            this.text = text;
        }

        public boolean isPending() {
            return text == null;
        }
    }

    /** Called on the main thread whenever the chat or its visibility changes. */
    public interface Listener {
        void onChatChanged();
    }

    private static final ChatSession INSTANCE = new ChatSession();

    public static ChatSession get() {
        return INSTANCE;
    }

    private final List<Message> messages = new ArrayList<>();
    private boolean visible;
    private boolean waiting;
    private long waitingSince;
    @Nullable private Listener listener;

    private ChatSession() {}

    public void setListener(@Nullable Listener listener) {
        this.listener = listener;
    }

    public List<Message> messages() {
        return Collections.unmodifiableList(messages);
    }

    public boolean isVisible() {
        return visible;
    }

    /** A question was sent and Open WebUI hasn't answered yet, whether or not the window is open. */
    public boolean isWaiting() {
        return waiting;
    }

    /** When the question being answered was sent (elapsedRealtime). */
    public long waitingSince() {
        return waitingSince;
    }

    /** While the window is open or an answer is on its way, the screen must not sleep. */
    public boolean keepsScreenOn() {
        return visible || waiting;
    }

    /** A question was sent: show it, with a placeholder for the answer. */
    public void addQuestion(String question) {
        messages.add(new Message(Role.USER, question));
        messages.add(new Message(Role.ASSISTANT, null));
        waiting = true;
        waitingSince = SystemClock.elapsedRealtime();
        changed();
    }

    /** The answer arrived: fill the placeholder and open the window. */
    public void setAnswer(String markdown) {
        replacePending(new Message(Role.ASSISTANT, markdown));
        waiting = false;
        visible = true;
        changed();
    }

    /**
     * The question failed. Shown in the window if it is open; if not, the failed question is
     * dropped so it doesn't appear later. (The error is spoken either way.)
     */
    public void setError(String text) {
        if (visible) replacePending(new Message(Role.ERROR, text));
        else messages.clear();
        waiting = false;
        changed();
    }

    /** Closes the window and forgets the messages. A question already sent is still answered. */
    public void close() {
        messages.clear();
        visible = false;
        changed();
    }

    /** The question was abandoned: no answer or error will follow. */
    public void cancelWaiting() {
        if (!waiting) return;
        waiting = false;
        messages.removeIf(Message::isPending);
        changed();
    }

    private void replacePending(Message message) {
        for (int i = messages.size() - 1; i >= 0; i--) {
            if (messages.get(i).isPending()) {
                messages.set(i, message);
                return;
            }
        }
        messages.add(message);
    }

    private void changed() {
        if (listener != null) listener.onChatChanged();
    }
}
