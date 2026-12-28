package com.george.evedashboardandroid;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Stored connection details for the Open WebUI and WebDAV servers.
 *
 * Kept in the private "servers" preferences file, which is excluded from backups (see
 * res/xml/backup_rules.xml and data_extraction_rules.xml). It is not encrypted: anyone with root
 * or adb backup access to the tablet could read it.
 */
public final class ServerSettings {

    private static final String PREFS = "servers";

    private static final String OPENWEBUI_URL = "openwebui_url";
    private static final String OPENWEBUI_API_KEY = "openwebui_api_key";
    private static final String OPENWEBUI_MODEL = "openwebui_model";
    private static final String FOLLOW_UP_SECONDS = "follow_up_seconds";
    /** The one Open WebUI chat the tablet talks in, and the server address it belongs to. */
    private static final String OPENWEBUI_CHAT_ID = "openwebui_chat_id";
    private static final String OPENWEBUI_CHAT_FOR = "openwebui_chat_for";

    /**
     * The phrases of the wake word and of each voice command, set in Settings › Voice. Saved one
     * per line; the defaults are used until they are changed (and if they are all removed).
     */
    public enum Phrases {
        WAKE("wake_words", "Hey Eve", "Hey Evie", "Hey Evelyn"),
        SLEEP("sleep_phrases", "Sleep", "Go to sleep", "Stop"),
        /** Followed by an app's name. */
        LAUNCH("launch_phrases", "Launch"),
        CALENDAR("calendar_phrases", "Show me my calendar"),
        DASHBOARD("dashboard_phrases", "Wake up", "Show dashboard", "Dashboard"),
        APP_DRAWER("app_drawer_phrases", "Open apps", "Show apps", "App drawer"),
        TIME("time_phrases", "What time is it", "What's the time", "Tell me the time");

        private final String key;
        public final List<String> defaults;

        Phrases(String key, String... defaults) {
            this.key = key;
            this.defaults = Collections.unmodifiableList(Arrays.asList(defaults));
        }
    }

    /** Conversation mode: how long after an answer follow-ups are taken without the wake word. */
    public static final int DEFAULT_FOLLOW_UP_SECONDS = 15;
    public static final int MAX_FOLLOW_UP_SECONDS = 300;

    private static final String WEBDAV_URL = "webdav_url";
    private static final String WEBDAV_USERNAME = "webdav_username";
    private static final String WEBDAV_PASSWORD = "webdav_password";

    private final SharedPreferences prefs;

    public ServerSettings(Context context) {
        prefs = context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    // ------------------------------------------------------------------ Open WebUI

    /** Base address, e.g. http://192.168.1.10:3000 (no trailing slash). */
    public String getOpenWebUiUrl() { return prefs.getString(OPENWEBUI_URL, ""); }
    /** API key from Open WebUI: Settings → Account → API keys. */
    public String getOpenWebUiApiKey() { return prefs.getString(OPENWEBUI_API_KEY, ""); }
    /** Model id to talk to, e.g. llama3.1:8b. */
    public String getOpenWebUiModel() { return prefs.getString(OPENWEBUI_MODEL, ""); }

    public void setOpenWebUi(String url, String apiKey, String model) {
        prefs.edit()
                .putString(OPENWEBUI_URL, cleanUrl(url))
                .putString(OPENWEBUI_API_KEY, apiKey.trim())
                .putString(OPENWEBUI_MODEL, model.trim())
                .apply();
    }

    /** Seconds after an answer that a follow-up needs no wake word. 0 turns conversation mode off. */
    /** The tablet's Open WebUI chat id, or null if none yet (or it was for another server). */
    @androidx.annotation.Nullable
    public String getOpenWebUiChatId() {
        if (!getOpenWebUiUrl().equals(prefs.getString(OPENWEBUI_CHAT_FOR, null))) return null;
        return prefs.getString(OPENWEBUI_CHAT_ID, null);
    }

    public void setOpenWebUiChatId(@androidx.annotation.Nullable String chatId) {
        prefs.edit()
                .putString(OPENWEBUI_CHAT_ID, chatId)
                .putString(OPENWEBUI_CHAT_FOR, chatId != null ? getOpenWebUiUrl() : null)
                .apply();
    }

    /** The phrases, as typed (duplicates and blank lines dropped); the defaults if none. */
    public List<String> getPhrases(Phrases which) {
        String saved = prefs.getString(which.key, null);
        if (saved == null) return which.defaults;
        List<String> phrases = parsePhrases(saved);
        return phrases.isEmpty() ? which.defaults : phrases;
    }

    /** Saves phrases from text with one per line (commas also separate them). */
    public void setPhrases(Phrases which, String text) {
        prefs.edit().putString(which.key, String.join("\n", parsePhrases(text))).apply();
    }

    /** Splits on new lines and commas, trims, and drops blanks and repeats (ignoring case). */
    static List<String> parsePhrases(String text) {
        List<String> words = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (String part : text.split("[\\n,]")) {
            String w = part.trim().replaceAll("\\s+", " ");
            if (!w.isEmpty() && seen.add(w.toLowerCase(Locale.ROOT))) words.add(w);
        }
        return words;
    }

    public int getFollowUpSeconds() {
        return prefs.getInt(FOLLOW_UP_SECONDS, DEFAULT_FOLLOW_UP_SECONDS);
    }

    public void setFollowUpSeconds(int seconds) {
        prefs.edit().putInt(FOLLOW_UP_SECONDS,
                Math.max(0, Math.min(MAX_FOLLOW_UP_SECONDS, seconds))).apply();
    }

    public boolean isOpenWebUiConfigured() {
        return !getOpenWebUiUrl().isEmpty() && !getOpenWebUiApiKey().isEmpty();
    }

    // ------------------------------------------------------------------ WebDAV

    /** Folder address, e.g. https://cloud.example.com/remote.php/dav/files/me/EVE (no trailing slash). */
    public String getWebDavUrl() { return prefs.getString(WEBDAV_URL, ""); }
    public String getWebDavUsername() { return prefs.getString(WEBDAV_USERNAME, ""); }
    public String getWebDavPassword() { return prefs.getString(WEBDAV_PASSWORD, ""); }

    public void setWebDav(String url, String username, String password) {
        prefs.edit()
                .putString(WEBDAV_URL, cleanUrl(url))
                .putString(WEBDAV_USERNAME, username.trim())
                .putString(WEBDAV_PASSWORD, password)
                .apply();
    }

    public boolean isWebDavConfigured() {
        return !getWebDavUrl().isEmpty();
    }

    // ------------------------------------------------------------------ helpers

    /** Trims spaces and trailing slashes so paths can be appended with "/...". */
    static String cleanUrl(String url) {
        String u = url.trim();
        while (u.endsWith("/")) u = u.substring(0, u.length() - 1);
        return u;
    }
}
