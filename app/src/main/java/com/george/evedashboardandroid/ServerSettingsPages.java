package com.george.evedashboardandroid;

import android.app.Activity;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;

import androidx.core.content.ContextCompat;

import com.google.android.material.textfield.TextInputLayout;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * Binds the "Voice", "Open WebUI" and "WebDAV" pages of the settings drawer: loads the saved values into
 * the fields, and handles the Save and Test connection buttons.
 */
public final class ServerSettingsPages {

    private final Activity activity;
    private final ServerSettings settings;

    private final EditText owuiUrl, owuiKey, owuiModel, owuiFollowUp;
    private final TextInputLayout owuiFollowUpLayout;
    private final TextView owuiResult;

    private final EditText davUrl, davUser, davPass;
    private final TextView davResult;

    /** The phrase boxes on the Voice page. */
    private final Map<ServerSettings.Phrases, TextInputLayout> phraseFields =
            new EnumMap<>(ServerSettings.Phrases.class);
    private final TextView voiceResult;

    /** {@code onOpenWebUiSaved} runs after the Open WebUI settings are saved. */
    public ServerSettingsPages(Activity activity, ServerSettings settings, Runnable onOpenWebUiSaved) {
        this.activity = activity;
        this.settings = settings;

        owuiUrl = activity.findViewById(R.id.owui_url);
        owuiKey = activity.findViewById(R.id.owui_key);
        owuiModel = activity.findViewById(R.id.owui_model);
        owuiFollowUp = activity.findViewById(R.id.owui_follow_up);
        owuiFollowUpLayout = activity.findViewById(R.id.owui_follow_up_layout);
        owuiResult = activity.findViewById(R.id.owui_result);
        Button owuiSave = activity.findViewById(R.id.owui_save);
        Button owuiTest = activity.findViewById(R.id.owui_test);

        davUrl = activity.findViewById(R.id.dav_url);
        davUser = activity.findViewById(R.id.dav_user);
        davPass = activity.findViewById(R.id.dav_pass);
        davResult = activity.findViewById(R.id.dav_result);
        Button davSave = activity.findViewById(R.id.dav_save);
        Button davTest = activity.findViewById(R.id.dav_test);

        phraseFields.put(ServerSettings.Phrases.WAKE, activity.findViewById(R.id.voice_wake_layout));
        phraseFields.put(ServerSettings.Phrases.SLEEP, activity.findViewById(R.id.voice_sleep_layout));
        phraseFields.put(ServerSettings.Phrases.LAUNCH, activity.findViewById(R.id.voice_launch_layout));
        phraseFields.put(ServerSettings.Phrases.CALENDAR, activity.findViewById(R.id.voice_calendar_layout));
        phraseFields.put(ServerSettings.Phrases.DASHBOARD, activity.findViewById(R.id.voice_dashboard_layout));
        phraseFields.put(ServerSettings.Phrases.APP_DRAWER, activity.findViewById(R.id.voice_app_drawer_layout));
        phraseFields.put(ServerSettings.Phrases.TIME, activity.findViewById(R.id.voice_time_layout));
        voiceResult = activity.findViewById(R.id.voice_result);
        activity.findViewById(R.id.voice_save).setOnClickListener(v -> {
            boolean ok = true;
            for (TextInputLayout field : phraseFields.values()) {
                boolean empty = ServerSettings.parsePhrases(text(field.getEditText())).isEmpty();
                field.setError(empty ? activity.getString(R.string.voice_phrases_empty) : null);
                ok &= !empty;
            }
            if (!ok) {
                // The empty box may be scrolled out of sight, so say it next to the button too.
                show(voiceResult, false, activity.getString(R.string.voice_not_saved));
                return;
            }
            phraseFields.forEach((which, field) -> {
                settings.setPhrases(which, text(field.getEditText()));
                showPhrases(field, settings.getPhrases(which)); // tidied up
            });
            show(voiceResult, true, activity.getString(R.string.server_saved));
            hideKeyboard(v);
        });
        activity.findViewById(R.id.voice_defaults).setOnClickListener(v -> {
            phraseFields.forEach((which, field) -> showPhrases(field, which.defaults));
            voiceResult.setVisibility(View.GONE);
        });

        owuiSave.setOnClickListener(v -> {
            Integer followUp = followUpSeconds();
            if (followUp == null) {
                owuiFollowUpLayout.setError(activity.getString(R.string.owui_follow_up_invalid,
                        ServerSettings.MAX_FOLLOW_UP_SECONDS));
                return;
            }
            owuiFollowUpLayout.setError(null);
            settings.setOpenWebUi(text(owuiUrl), text(owuiKey), text(owuiModel));
            settings.setFollowUpSeconds(followUp);
            show(owuiResult, true, activity.getString(R.string.server_saved));
            onOpenWebUiSaved.run();
            hideKeyboard(v);
        });
        owuiTest.setOnClickListener(v -> {
            hideKeyboard(v);
            show(owuiResult, true, activity.getString(R.string.server_testing));
            owuiTest.setEnabled(false);
            ConnectionTester.testOpenWebUi(text(owuiUrl), text(owuiKey), (ok, message) -> {
                owuiTest.setEnabled(true);
                show(owuiResult, ok, message);
            });
        });

        davSave.setOnClickListener(v -> {
            settings.setWebDav(text(davUrl), text(davUser), text(davPass));
            show(davResult, true, activity.getString(R.string.server_saved));
            hideKeyboard(v);
        });
        davTest.setOnClickListener(v -> {
            hideKeyboard(v);
            show(davResult, true, activity.getString(R.string.server_testing));
            davTest.setEnabled(false);
            ConnectionTester.testWebDav(text(davUrl), text(davUser), text(davPass), (ok, message) -> {
                davTest.setEnabled(true);
                show(davResult, ok, message);
            });
        });
    }

    /** The follow-up field as a number of seconds, or null if it isn't a whole number in range. */
    private Integer followUpSeconds() {
        try {
            int s = Integer.parseInt(text(owuiFollowUp).trim());
            return s >= 0 && s <= ServerSettings.MAX_FOLLOW_UP_SECONDS ? s : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** Puts the saved values back in the fields (discarding unsaved edits). Call when a page opens. */
    public void load() {
        owuiFollowUp.setText(String.valueOf(settings.getFollowUpSeconds()));
        owuiFollowUpLayout.setError(null);
        owuiUrl.setText(settings.getOpenWebUiUrl());
        owuiKey.setText(settings.getOpenWebUiApiKey());
        owuiModel.setText(settings.getOpenWebUiModel());
        owuiResult.setVisibility(View.GONE);

        davUrl.setText(settings.getWebDavUrl());
        davUser.setText(settings.getWebDavUsername());
        davPass.setText(settings.getWebDavPassword());
        davResult.setVisibility(View.GONE);

        phraseFields.forEach((which, field) -> showPhrases(field, settings.getPhrases(which)));
        voiceResult.setVisibility(View.GONE);
    }

    public String voiceSummary() {
        return String.join(", ", settings.getPhrases(ServerSettings.Phrases.WAKE));
    }

    private static void showPhrases(TextInputLayout field, List<String> phrases) {
        field.setError(null);
        EditText box = field.getEditText();
        if (box != null) box.setText(String.join("\n", phrases));
    }

    /** One-line summaries for the settings menu. */
    public String openWebUiSummary() {
        return settings.isOpenWebUiConfigured()
                ? settings.getOpenWebUiUrl() : activity.getString(R.string.server_not_set_up);
    }

    public String webDavSummary() {
        return settings.isWebDavConfigured()
                ? settings.getWebDavUrl() : activity.getString(R.string.server_not_set_up);
    }

    private void show(TextView view, boolean ok, String message) {
        view.setVisibility(View.VISIBLE);
        view.setText(message);
        view.setTextColor(ContextCompat.getColor(activity, ok ? R.color.dash_text : R.color.dash_error));
    }

    private void hideKeyboard(View v) {
        InputMethodManager imm = activity.getSystemService(InputMethodManager.class);
        if (imm != null) imm.hideSoftInputFromWindow(v.getWindowToken(), 0);
    }

    private static String text(EditText e) {
        return e != null && e.getText() != null ? e.getText().toString() : "";
    }
}
