package com.george.evedashboardandroid;

import android.app.Activity;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.core.content.ContextCompat;

import io.noties.markwon.Markwon;
import io.noties.markwon.ext.strikethrough.StrikethroughPlugin;
import io.noties.markwon.ext.tables.TablePlugin;

/**
 * The chat panel on the dashboard (layout/chat_window.xml): shows {@link ChatSession}'s messages,
 * answers rendered as markdown, newest at the bottom.
 */
public final class ChatWindow {

    private final Activity activity;
    private final View panel;
    private final ScrollView scroll;
    private final LinearLayout list;
    private final Markwon markwon;
    private final int gap;

    public ChatWindow(Activity activity, Runnable onClose) {
        this.activity = activity;
        panel = activity.findViewById(R.id.chat_panel);
        scroll = activity.findViewById(R.id.chat_scroll);
        list = activity.findViewById(R.id.chat_messages);
        activity.findViewById(R.id.btn_chat_close).setOnClickListener(v -> onClose.run());
        markwon = Markwon.builder(activity)
                .usePlugin(TablePlugin.create(activity))
                .usePlugin(StrikethroughPlugin.create())
                .build();
        gap = activity.getResources().getDimensionPixelSize(R.dimen.chat_gap);
    }

    /** Redraws from {@link ChatSession}. Cheap enough: a voice chat is a handful of messages. */
    public void render() {
        ChatSession chat = ChatSession.get();
        panel.setVisibility(chat.isVisible() ? View.VISIBLE : View.GONE);
        if (!chat.isVisible()) {
            list.removeAllViews();
            return;
        }
        list.removeAllViews();
        for (ChatSession.Message m : chat.messages()) list.addView(viewFor(m));
        scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
    }

    private View viewFor(ChatSession.Message m) {
        TextView v = new TextView(activity);
        v.setTextSize(18);
        v.setLineSpacing(0, 1.15f);
        v.setTextColor(ContextCompat.getColor(activity, R.color.dash_text));
        v.setTextIsSelectable(m.role == ChatSession.Role.ASSISTANT && !m.isPending());

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = gap;

        if (m.role == ChatSession.Role.USER) {
            // The question: a bubble on the right.
            v.setText(m.text);
            v.setBackgroundResource(R.drawable.chat_bubble_user);
            lp.gravity = Gravity.END;
            lp.setMarginStart(gap * 6);
        } else if (m.isPending()) {
            v.setText(R.string.chat_thinking);
            v.setTypeface(v.getTypeface(), Typeface.ITALIC);
            v.setTextColor(ContextCompat.getColor(activity, R.color.dash_text_dim));
        } else if (m.role == ChatSession.Role.ERROR) {
            v.setText(m.text);
            v.setTextColor(ContextCompat.getColor(activity, R.color.dash_error));
        } else {
            // The answer: full width, markdown.
            lp.width = LinearLayout.LayoutParams.MATCH_PARENT;
            markwon.setMarkdown(v, m.text != null ? m.text : "");
        }
        v.setLayoutParams(lp);
        return v;
    }
}
