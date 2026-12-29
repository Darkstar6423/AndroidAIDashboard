package com.george.evedashboardandroid;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.content.Context;
import android.content.Intent;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityManager;
import android.view.accessibility.AccessibilityNodeInfo;

import androidx.annotation.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * Presses the call button in a WhatsApp chat, for the "video call" and "voice call" commands:
 * WhatsApp gives other apps no way to start a call by number, only to open the chat.
 *
 * It does nothing except in the seconds after {@link #request}, and only presses the button once
 * the chat's header shows the requested person, so a chat that was already open is never called.
 * If anything looks different than expected (a WhatsApp update, say) it leaves the chat open.
 * The user turns it on in Android's accessibility settings. Main thread only.
 */
public final class WhatsAppCaller extends AccessibilityService {

    private static final String TAG = "WhatsAppCaller";
    static final String WHATSAPP = "com.whatsapp";
    private static final String HEADER_NAME_ID = "com.whatsapp:id/conversation_contact_name";

    /** How long the chat may take to open, including unlocking the tablet. */
    static final long TIMEOUT_MS = 15_000L;
    /** After the button: how long to answer a menu or an "are you sure" question. */
    private static final long CONFIRM_MS = 4_000L;
    private static final long CHECK_EVERY_MS = 300L;

    interface OnFailed {
        /** The chat may be open, but the call wasn't started. {@code reason} can be read aloud. */
        void onFailed(String reason);
    }

    private static final class Request {
        final String name;
        final String number;
        final boolean video;
        final OnFailed onFailed;
        long deadline = SystemClock.elapsedRealtime() + TIMEOUT_MS;
        /** A chat came to the front since the request. */
        boolean chatOpened;
        boolean otherPerson;
        boolean pressed;

        Request(String name, String number, boolean video, OnFailed onFailed) {
            this.name = name;
            this.number = number;
            this.video = video;
            this.onFailed = onFailed;
        }
    }

    @Nullable private static WhatsAppCaller instance;
    @Nullable private Request request;
    private final Handler handler = new Handler(Looper.getMainLooper());

    /** Turned on in Android's settings. */
    static boolean isEnabled(Context context) {
        AccessibilityManager am = context.getSystemService(AccessibilityManager.class);
        if (am == null) return false;
        for (AccessibilityServiceInfo info
                : am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)) {
            String id = info.getId();
            if (id != null && id.startsWith(context.getPackageName() + "/")
                    && id.endsWith(WhatsAppCaller.class.getSimpleName())) return true;
        }
        return false;
    }

    /** Presses the call button once this person's chat opens. False if the service isn't on. */
    static boolean request(String name, String number, boolean video, OnFailed onFailed) {
        if (instance == null) return false;
        instance.handler.removeCallbacksAndMessages(null);
        instance.request = new Request(name, number, video, onFailed);
        instance.handler.postDelayed(instance.check, CHECK_EVERY_MS);
        return true;
    }

    @Override
    protected void onServiceConnected() {
        instance = this;
    }

    @Override
    public boolean onUnbind(Intent intent) {
        stop();
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        stop();
        super.onDestroy();
    }

    private void stop() {
        handler.removeCallbacksAndMessages(null);
        request = null;
        if (instance == this) instance = null;
    }

    @Override
    public void onInterrupt() {}

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (request == null || event.getEventType() != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                || !WHATSAPP.contentEquals(orEmpty(event.getPackageName()))) return;
        String screen = orEmpty(event.getClassName()).toString();
        if (screen.endsWith(".Conversation")) request.chatOpened = true;
        // The call screen: done.
        if (request.pressed && screen.toLowerCase(java.util.Locale.ROOT).contains("voip")) finish();
    }

    // ------------------------------------------------------------------ the steps

    private final Runnable check = this::check;

    private void check() {
        Request r = request;
        if (r == null) return;
        if (SystemClock.elapsedRealtime() > r.deadline) {
            finish();
            if (r.pressed) return; // no question came up: the call is on its way
            Log.w(TAG, "Gave up: chatOpened=" + r.chatOpened + " otherPerson=" + r.otherPerson);
            r.onFailed.onFailed(r.otherPerson
                    ? "WhatsApp shows a different name for that chat, so I didn't press call."
                    : "I couldn't press the call button in WhatsApp.");
            return;
        }
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root != null && WHATSAPP.contentEquals(orEmpty(root.getPackageName()))) {
            if (r.pressed) confirm(root, r);
            else pressCall(root, r);
        }
        if (request != null) handler.postDelayed(check, CHECK_EVERY_MS);
    }

    private void finish() {
        handler.removeCallbacksAndMessages(null);
        request = null;
    }

    /** In the right chat, presses the call button in the header. */
    private void pressCall(AccessibilityNodeInfo root, Request r) {
        if (!r.chatOpened) return;
        AccessibilityNodeInfo header = headerName(root);
        if (header == null) return;
        r.otherPerson = !isPerson(orEmpty(header.getText()).toString(), r.name, r.number);
        if (r.otherPerson) return;

        // Only buttons level with the name: messages below may say "Missed video call".
        Rect name = new Rect();
        header.getBoundsInScreen(name);
        AccessibilityNodeInfo exact = null, general = null;
        List<String> seen = new ArrayList<>();
        for (AccessibilityNodeInfo node : allNodes(root)) {
            Rect b = new Rect();
            node.getBoundsInScreen(b);
            if (b.isEmpty() || b.left < name.left || name.centerY() < b.top || name.centerY() > b.bottom) continue;
            String label = label(node);
            if (label.isEmpty() || node.equals(header)) continue;
            if (AppMatcher.words(label).contains("call")) seen.add(label);
            if (exact == null && isCallLabel(label, r.video)) exact = node;
            else if (general == null && isGeneralCallLabel(label)) general = node;
        }
        AccessibilityNodeInfo button = exact != null ? exact : general;
        if (button == null || !click(button)) return;
        Log.i(TAG, "Pressed \"" + label(button) + "\" of " + seen);
        r.pressed = true;
        r.deadline = SystemClock.elapsedRealtime() + CONFIRM_MS;
    }

    /** Picks the kind of call from a menu, or agrees to "Start video call?". */
    private void confirm(AccessibilityNodeInfo root, Request r) {
        if (headerName(root) != null) return; // still the chat itself, no menu or question over it
        for (AccessibilityNodeInfo node : allNodes(root)) {
            String label = label(node);
            // The question's own text may also be "Video call": only what can be pressed counts.
            if ((isCallLabel(label, r.video) || isGeneralCallLabel(label)) && click(node)) {
                Log.i(TAG, "Confirmed with \"" + label + "\"");
                finish();
                return;
            }
        }
    }

    // ------------------------------------------------------------------ recognizing things

    /** The chat header shows this person: the same name, or their number if WhatsApp has no name. */
    static boolean isPerson(String header, String name, String number) {
        String h = AppMatcher.words(header).replace(" ", "");
        if (h.isEmpty()) return false;
        if (h.equals(AppMatcher.words(name).replace(" ", ""))) return true;
        boolean isNumber = !header.matches("(?s).*\\p{L}.*");
        return isNumber && header.replaceAll("\\D", "").equals(number.replaceAll("\\D", ""));
    }

    static boolean isCallLabel(String label, boolean video) {
        String l = AppMatcher.words(label);
        return video ? l.equals("video call") || l.equals("start video call")
                : l.equals("voice call") || l.equals("audio call") || l.equals("start voice call");
    }

    /** A button for both kinds of call, or the "Call" in a question. */
    static boolean isGeneralCallLabel(String label) {
        String l = AppMatcher.words(label);
        return l.equals("call") || l.equals("start call");
    }

    // ------------------------------------------------------------------ screen contents

    @Nullable
    private static AccessibilityNodeInfo headerName(AccessibilityNodeInfo root) {
        List<AccessibilityNodeInfo> found = root.findAccessibilityNodeInfosByViewId(HEADER_NAME_ID);
        return found.isEmpty() ? null : found.get(0);
    }

    private static List<AccessibilityNodeInfo> allNodes(AccessibilityNodeInfo root) {
        List<AccessibilityNodeInfo> result = new ArrayList<>();
        Deque<AccessibilityNodeInfo> queue = new ArrayDeque<>();
        queue.add(root);
        while (!queue.isEmpty()) {
            AccessibilityNodeInfo node = queue.remove();
            result.add(node);
            for (int i = 0; i < node.getChildCount(); i++) {
                AccessibilityNodeInfo child = node.getChild(i);
                if (child != null) queue.add(child);
            }
        }
        return result;
    }

    private static String label(AccessibilityNodeInfo node) {
        CharSequence d = node.getContentDescription();
        return (d != null && d.length() > 0 ? d : orEmpty(node.getText())).toString();
    }

    /** Presses the node, or the closest thing around it that can be pressed. */
    private static boolean click(AccessibilityNodeInfo node) {
        AccessibilityNodeInfo n = node;
        for (int i = 0; n != null && i < 3; i++, n = n.getParent()) {
            if (n.isClickable()) return n.isEnabled() && n.performAction(AccessibilityNodeInfo.ACTION_CLICK);
        }
        return false;
    }

    private static CharSequence orEmpty(@Nullable CharSequence s) {
        return s != null ? s : "";
    }
}
