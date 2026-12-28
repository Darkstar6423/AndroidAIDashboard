package com.george.evedashboardandroid;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import androidx.annotation.NonNull;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * Sends spoken questions to Open WebUI and returns the answer as plain text ready to be read
 * aloud, with the model's tools working.
 *
 * Why it works the way it does: with native function calling (Open WebUI's default), a plain
 * /api/chat/completions request only gets the model's tool request back; nothing runs the tool.
 * Open WebUI runs tools itself only for requests tied to a chat, the way its own web page sends
 * them. So each voice conversation is a real Open WebUI chat (it shows up in the chat history):
 *
 *   1. create the chat (POST /api/v1/chats/new), or add the new question to it (POST /api/v1/chats/{id})
 *   2. start the answer (POST /api/chat/completions with chat_id, message id, session id and the
 *      model's tool ids, stream=true). Open WebUI answers at once and works in the background:
 *      the model, its tool calls, and the final reply, saved into the chat.
 *   3. poll the chat (GET /api/v1/chats/{id}) until the answer message is marked done.
 *
 * Address, API key and model come from {@link ServerSettings}. The model setting may be the id or
 * the name shown in Open WebUI; it is looked up in /api/models, which also gives the tool ids
 * attached to it (info.meta.toolIds). Verified against Open WebUI 0.14.3.
 *
 * The tablet keeps ONE Open WebUI chat ("EVE"), remembered in {@link ServerSettings} across
 * restarts. Before each question the chat is re-read from the server, so messages added on the web
 * page are kept, and the new question goes at the end of it. If the chat was deleted, a new one is
 * made. What the model is sent as context is only the current conversation, which ends after
 * {@link #CONVERSATION_TIMEOUT_MS} without a question or on "sleep" (the chat itself carries on).
 */
public final class OpenWebUiClient {

    private static final String TAG = "OpenWebUiClient";

    /** Sent with every question (not saved in the chat): the answer will be heard, not read. */
    private static final String SYSTEM_PROMPT =
            "You are EVE, a voice assistant on a tablet. Your replies are read aloud by "
                    + "text-to-speech, so answer in short, plain spoken sentences. Do not use "
                    + "markdown, bullet points, tables, code blocks, links or emoji. Keep answers "
                    + "to a few sentences unless asked for more detail.";

    /** Stop sending earlier questions as context after this long without a question. */
    private static final long CONVERSATION_TIMEOUT_MS = 5 * 60_000L;
    /** Most past messages (questions + answers) sent along with a new question. */
    private static final int MAX_HISTORY_MESSAGES = 10;
    /** How often to check the chat for the answer, and how long to wait for it at most. */
    private static final long POLL_INTERVAL_MS = 1_000L;
    private static final long ANSWER_TIMEOUT_MS = 180_000L;

    /** Answer (or error) for one question; called on the main thread. */
    public interface Result {
        /** {@code spokenText} is cleaned up for reading aloud; {@code markdown} is for display. */
        void onAnswer(String spokenText, String markdown);
        /** {@code spokenMessage} is a short explanation meant to be read aloud. */
        void onError(String spokenMessage, String detail);
    }

    private static final MediaType JSON = MediaType.get("application/json; charset=utf-8");

    private final OkHttpClient client = new OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build();

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ServerSettings settings;
    /** Identifies this tablet's requests to Open WebUI (it routes live chat events by it). */
    private final String sessionId = "eve-tablet-" + UUID.randomUUID();

    // The model, as looked up from the setting.
    private String resolvedFor;
    private String modelId;
    private String modelName;
    private JSONArray toolIds = new JSONArray();

    /** Title of the tablet's chat in Open WebUI. */
    private static final String CHAT_TITLE = "EVE";

    // The tablet's Open WebUI chat (a local copy of its message tree, re-read before each question),
    // and the current conversation: what the model is sent as context.
    private String chatId;
    private JSONObject chatMessages = new JSONObject(); // message id -> message
    private String lastMessageId;
    /** The server address {@link #chatId} was loaded for. */
    private String chatFor;
    private final List<JSONObject> context = new ArrayList<>();
    private long lastQuestionAt;

    /** Bumped by every ask() and cancel(): replies for an older question are ignored. */
    private int generation;
    private Call current;

    public OpenWebUiClient(ServerSettings settings) {
        this.settings = settings;
    }

    /** Asks a question. Only one at a time: a new question cancels one still waiting. */
    public void ask(String question, Result result) {
        cancel();
        int gen = generation;

        if (!settings.isOpenWebUiConfigured()) {
            result.onError("Open WebUI isn't set up yet. Add it in settings.", "not configured");
            return;
        }
        HttpUrl base = HttpUrl.parse(settings.getOpenWebUiUrl());
        if (base == null) {
            result.onError("The Open WebUI address in settings isn't valid.", "bad url");
            return;
        }

        long now = SystemClock.elapsedRealtime();
        if (now - lastQuestionAt > CONVERSATION_TIMEOUT_MS) context.clear();
        lastQuestionAt = now;

        String wanted = settings.getOpenWebUiModel();
        Turn turn = new Turn(gen, base, question, result);
        if (modelId != null && wanted.equals(resolvedFor)) {
            loadChat(turn);
        } else {
            resolveModel(turn, wanted);
        }
    }

    /** Cancels a question still waiting for its answer (Open WebUI may still finish it). */
    public void cancel() {
        generation++;
        if (current != null) {
            current.cancel();
            current = null;
        }
    }

    /**
     * Cancels any question and ends the conversation: the next question is asked without the
     * earlier ones as context. It still goes into the same chat.
     */
    public void reset() {
        cancel();
        context.clear();
    }

    /** The chat is gone (deleted on the server, or the server changed): the next question makes a new one. */
    private void forgetChat() {
        chatId = null;
        lastMessageId = null;
        chatMessages = new JSONObject();
        settings.setOpenWebUiChatId(null);
    }

    /** Everything one question needs as it goes through the steps. */
    private static final class Turn {
        final int gen;
        final HttpUrl base;
        final String question;
        final Result result;
        JSONObject userMessage;
        String answerId;
        long deadline;

        Turn(int gen, HttpUrl base, String question, Result result) {
            this.gen = gen;
            this.base = base;
            this.question = question;
            this.result = result;
        }
    }

    // ------------------------------------------------------------------ step 0: the model

    /**
     * Finds the id for the model setting (an exact id, else a name or id ignoring case, else the
     * first model if the setting is empty) and the tools attached to it. Then starts the turn.
     */
    private void resolveModel(Turn turn, String wanted) {
        Request request = authorized(turn.base, "api/models").get().build();
        enqueue(turn, request, body -> {
            JSONArray models = new JSONObject(body).getJSONArray("data");
            if (models.length() == 0) {
                fail(turn, "Open WebUI has no models available.", "no models");
                return;
            }
            JSONObject model = wanted.isEmpty() ? models.getJSONObject(0) : findModel(models, wanted);
            if (model == null) {
                String available = describeModels(models);
                Log.w(TAG, "No model \"" + wanted + "\". Available: " + available);
                fail(turn, "Open WebUI has no model called " + wanted + ".",
                        "no model \"" + wanted + "\"; available: " + available);
                return;
            }
            JSONObject meta = model.optJSONObject("info") != null
                    ? model.getJSONObject("info").optJSONObject("meta") : null;
            JSONArray tools = meta != null && meta.optJSONArray("toolIds") != null
                    ? meta.getJSONArray("toolIds") : new JSONArray();
            String id = model.getString("id");
            String name = model.optString("name", id);
            Log.i(TAG, "Model \"" + wanted + "\" -> " + id + ", tools " + tools);
            main.post(() -> {
                if (turn.gen != generation) return;
                resolvedFor = wanted;
                modelId = id;
                modelName = name;
                toolIds = tools;
                loadChat(turn);
            });
        });
    }

    /** The model matching the setting: an exact id, else a name or id ignoring case. */
    @androidx.annotation.Nullable
    static JSONObject findModel(JSONArray models, String wanted) throws JSONException {
        for (int i = 0; i < models.length(); i++) {
            if (models.getJSONObject(i).optString("id").equals(wanted)) return models.getJSONObject(i);
        }
        for (int i = 0; i < models.length(); i++) {
            JSONObject m = models.getJSONObject(i);
            if (m.optString("id").equalsIgnoreCase(wanted)
                    || m.optString("name").trim().equalsIgnoreCase(wanted.trim())) {
                return m;
            }
        }
        return null;
    }

    /** "Name (id), ..." for messages; just the id when the name is the same. */
    static String describeModels(JSONArray models) throws JSONException {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < models.length(); i++) {
            JSONObject m = models.getJSONObject(i);
            String id = m.optString("id");
            String name = m.optString("name", id);
            if (sb.length() > 0) sb.append(", ");
            sb.append(name.isEmpty() || name.equals(id) ? id : name + " (" + id + ")");
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------ step 1: the chat

    /**
     * Re-reads the tablet's chat from the server (it may have been added to, or deleted, on the
     * web page), then starts the turn. With no chat yet, or a deleted one, a new one is made.
     */
    private void loadChat(Turn turn) {
        if (!settings.getOpenWebUiUrl().equals(chatFor)) {
            // Server address changed (or first question): pick up the chat saved for this server.
            chatFor = settings.getOpenWebUiUrl();
            chatId = settings.getOpenWebUiChatId();
            lastMessageId = null;
            chatMessages = new JSONObject();
        }
        if (chatId == null) {
            startTurn(turn);
            return;
        }
        String id = chatId;
        Request request = authorized(turn.base, "api/v1/chats/" + id).get().build();
        Call call = client.newCall(request);
        current = call;
        call.enqueue(new Callback() {
            @Override
            public void onFailure(@NonNull Call c, @NonNull IOException e) {
                if (c.isCanceled()) return;
                Log.w(TAG, "Request failed", e);
                fail(turn, "I couldn't reach Open WebUI.", e.toString());
            }

            @Override
            public void onResponse(@NonNull Call c, @NonNull Response response) {
                try (ResponseBody body = response.body()) {
                    int code = response.code();
                    String text = body != null ? body.string() : "";
                    if (code == 401 || code == 403 || code == 404) {
                        // Open WebUI answers 401 for a chat that no longer exists. Make a new one.
                        Log.i(TAG, "Chat " + id + " is gone (HTTP " + code + "); starting a new one");
                        main.post(() -> {
                            if (turn.gen != generation) return;
                            forgetChat();
                            startTurn(turn);
                        });
                        return;
                    }
                    if (code != 200) {
                        fail(turn, "Open WebUI returned an error.", "HTTP " + code + " reading chat");
                        return;
                    }
                    JSONObject history = new JSONObject(text).getJSONObject("chat").optJSONObject("history");
                    JSONObject messages = history != null && history.optJSONObject("messages") != null
                            ? history.getJSONObject("messages") : new JSONObject();
                    String currentId = history != null && !history.isNull("currentId")
                            ? history.optString("currentId", null) : null;
                    if (currentId != null && !messages.has(currentId)) currentId = null;
                    String last = currentId;
                    main.post(() -> {
                        if (turn.gen != generation) return;
                        chatMessages = messages;
                        lastMessageId = last;
                        startTurn(turn);
                    });
                } catch (IOException | JSONException e) {
                    if (c.isCanceled()) return;
                    Log.w(TAG, "Bad chat", e);
                    fail(turn, "I couldn't understand Open WebUI's reply.", e.toString());
                }
            }
        });
    }

    /** Adds the question and an empty answer to the chat, creating the chat if needed. */
    private void startTurn(Turn turn) {
        long now = System.currentTimeMillis() / 1000;
        String userId = UUID.randomUUID().toString();
        String answerId = UUID.randomUUID().toString();
        try {
            JSONObject user = new JSONObject()
                    .put("id", userId)
                    .put("parentId", lastMessageId != null ? lastMessageId : JSONObject.NULL)
                    .put("childrenIds", new JSONArray().put(answerId))
                    .put("role", "user")
                    .put("content", turn.question)
                    .put("timestamp", now)
                    .put("models", new JSONArray().put(modelId));
            JSONObject answer = new JSONObject()
                    .put("id", answerId)
                    .put("parentId", userId)
                    .put("childrenIds", new JSONArray())
                    .put("role", "assistant")
                    .put("content", "")
                    .put("model", modelId)
                    .put("modelName", modelName)
                    .put("timestamp", now)
                    .put("done", false);
            if (lastMessageId != null && chatMessages.has(lastMessageId)) {
                chatMessages.getJSONObject(lastMessageId).getJSONArray("childrenIds").put(userId);
            }
            chatMessages.put(userId, user);
            chatMessages.put(answerId, answer);
            lastMessageId = answerId;
            turn.answerId = answerId;
            turn.userMessage = message("user", turn.question);

            JSONObject body = new JSONObject().put("chat", chatJson());
            String path = chatId == null ? "api/v1/chats/new" : "api/v1/chats/" + chatId;
            Request request = authorized(turn.base, path)
                    .post(RequestBody.create(body.toString(), JSON)).build();
            enqueue(turn, request, reply -> {
                String id = new JSONObject(reply).getString("id");
                main.post(() -> {
                    if (turn.gen != generation) return;
                    if (!id.equals(chatId)) {
                        chatId = id;
                        settings.setOpenWebUiChatId(id);
                        Log.i(TAG, "Using chat " + id);
                    }
                    sendCompletion(turn);
                });
            });
        } catch (JSONException e) {
            turn.result.onError("Something went wrong building the question.", e.toString());
        }
    }

    /** The chat as Open WebUI stores it: a message tree plus the same messages as a list. */
    private JSONObject chatJson() throws JSONException {
        JSONArray list = new JSONArray();
        // Walk back from the newest message to the first, then reverse: the conversation's path.
        List<JSONObject> path = new ArrayList<>();
        String id = lastMessageId;
        while (id != null && chatMessages.has(id)) {
            JSONObject m = chatMessages.getJSONObject(id);
            path.add(0, m);
            id = m.isNull("parentId") ? null : m.optString("parentId", null);
        }
        for (JSONObject m : path) list.put(m);

        JSONObject chat = new JSONObject()
                .put("models", new JSONArray().put(modelId))
                .put("messages", list)
                .put("history", new JSONObject().put("messages", chatMessages).put("currentId", lastMessageId))
                .put("timestamp", System.currentTimeMillis());
        if (chatId == null) chat.put("title", CHAT_TITLE);
        return chat;
    }

    // ------------------------------------------------------------------ step 2: start the answer

    private void sendCompletion(Turn turn) {
        try {
            JSONArray messages = new JSONArray().put(message("system", SYSTEM_PROMPT));
            for (JSONObject m : context) messages.put(m);
            messages.put(turn.userMessage);

            JSONObject body = new JSONObject()
                    .put("model", modelId)
                    .put("messages", messages)
                    .put("stream", true)
                    .put("chat_id", chatId)
                    .put("id", turn.answerId)
                    .put("session_id", sessionId)
                    .put("tool_ids", toolIds);

            Request request = authorized(turn.base, "api/chat/completions")
                    .post(RequestBody.create(body.toString(), JSON)).build();
            enqueue(turn, request, reply -> {
                // Open WebUI replies {"status": true, ...} at once and answers in the background.
                JSONObject r = new JSONObject(reply);
                if (!r.optBoolean("status", false)) {
                    fail(turn, "Open WebUI didn't start an answer.", "reply " + reply);
                    return;
                }
                main.post(() -> {
                    if (turn.gen != generation) return;
                    turn.deadline = SystemClock.elapsedRealtime() + ANSWER_TIMEOUT_MS;
                    main.postDelayed(() -> poll(turn), POLL_INTERVAL_MS);
                });
            });
        } catch (JSONException e) {
            turn.result.onError("Something went wrong building the question.", e.toString());
        }
    }

    // ------------------------------------------------------------------ step 3: wait for it

    private void poll(Turn turn) {
        if (turn.gen != generation) return;
        if (SystemClock.elapsedRealtime() > turn.deadline) {
            turn.result.onError("Open WebUI is taking too long to answer.", "timeout");
            return;
        }
        Request request = authorized(turn.base, "api/v1/chats/" + chatId).get().build();
        enqueue(turn, request, reply -> {
            JSONObject message = new JSONObject(reply).getJSONObject("chat")
                    .getJSONObject("history").getJSONObject("messages").optJSONObject(turn.answerId);
            JSONObject error = message != null ? message.optJSONObject("error") : null;
            if (error != null) {
                fail(turn, "Open WebUI had a problem answering.", error.optString("content", error.toString()));
            } else if (message != null && message.optBoolean("done", false)) {
                String answer = message.optString("content", "");
                String spoken = forSpeech(answer);
                String markdown = forDisplay(answer);
                main.post(() -> {
                    if (turn.gen != generation) return;
                    finish(turn, message, answer);
                    if (spoken.isEmpty()) turn.result.onError("I got an empty answer.", "empty");
                    else turn.result.onAnswer(spoken, markdown);
                });
            } else {
                main.postDelayed(() -> poll(turn), POLL_INTERVAL_MS);
            }
        });
    }

    /** Keeps the finished answer: in the local copy of the chat, and as context for follow-ups. */
    private void finish(Turn turn, JSONObject serverMessage, String answer) {
        try {
            chatMessages.put(turn.answerId, serverMessage);
        } catch (JSONException ignored) {
            // keep the placeholder
        }
        context.add(turn.userMessage);
        context.add(message("assistant", answer));
        while (context.size() > MAX_HISTORY_MESSAGES) context.remove(0);
    }

    // ------------------------------------------------------------------ plumbing

    private Request.Builder authorized(HttpUrl base, String path) {
        return new Request.Builder()
                .url(base.newBuilder().addPathSegments(path).build())
                .header("Authorization", "Bearer " + settings.getOpenWebUiApiKey());
    }

    private interface BodyHandler {
        void handle(String body) throws JSONException;
    }

    /** Runs a request; on HTTP 200 hands the body to {@code handler} (on a background thread). */
    private void enqueue(Turn turn, Request request, BodyHandler handler) {
        Call call = client.newCall(request);
        current = call;
        call.enqueue(new Callback() {
            @Override
            public void onFailure(@NonNull Call c, @NonNull IOException e) {
                if (c.isCanceled()) return;
                Log.w(TAG, "Request failed", e);
                fail(turn, "I couldn't reach Open WebUI.", e.toString());
            }

            @Override
            public void onResponse(@NonNull Call c, @NonNull Response response) {
                try (ResponseBody body = response.body()) {
                    String text = body != null ? body.string() : "";
                    int code = response.code();
                    boolean chatRequest = request.url().encodedPath().contains("/chats/");
                    if ((code == 401 || code == 403) && chatRequest) {
                        // Open WebUI answers 401 for a chat that no longer exists (e.g. deleted
                        // in the web page). Start a new chat with the next question.
                        main.post(OpenWebUiClient.this::forgetChat);
                        fail(turn, "I lost track of our conversation. Please ask again.", "HTTP " + code + " on chat");
                    } else if (code == 401 || code == 403) {
                        fail(turn, "Open WebUI rejected the API key.", "HTTP " + code);
                    } else if (code != 200) {
                        Log.w(TAG, "HTTP " + code + " for " + request.url().encodedPath() + ": " + text);
                        // A model renamed or deleted since it was looked up: look it up again next time.
                        if (text.contains("Model not found")) main.post(() -> modelId = null);
                        // The chat was deleted in Open WebUI: start a new one next time.
                        if (code == 404 && request.url().encodedPath().contains("/chats/")) {
                            main.post(OpenWebUiClient.this::forgetChat);
                        }
                        fail(turn, "Open WebUI returned an error.", "HTTP " + code);
                    } else {
                        handler.handle(text);
                    }
                } catch (IOException | JSONException e) {
                    if (c.isCanceled()) return;
                    Log.w(TAG, "Bad reply", e);
                    fail(turn, "I couldn't understand Open WebUI's reply.", e.toString());
                }
            }
        });
    }

    /** Reports an error for a turn, unless a newer question has replaced it. */
    private void fail(Turn turn, String spoken, String detail) {
        main.post(() -> {
            if (turn.gen == generation) turn.result.onError(spoken, detail);
        });
    }

    private static JSONObject message(String role, String content) {
        try {
            return new JSONObject().put("role", role).put("content", content);
        } catch (JSONException e) {
            throw new IllegalStateException(e); // cannot happen with string values
        }
    }

    /** The answer as markdown for the screen, without "thinking" and tool-call sections. */
    static String forDisplay(String text) {
        return text
                .replaceAll("(?s)<think>.*?</think>", "")
                .replaceAll("(?s)<details[^>]*>.*?</details>", "")
                .trim();
    }

    /**
     * Turns a model's answer into something pleasant to hear: drops "thinking" and tool-call
     * sections, code blocks and markdown symbols, keeps link text, and joins lines into sentences.
     */
    static String forSpeech(String text) {
        return text
                .replaceAll("(?s)<think>.*?</think>", " ")
                .replaceAll("(?s)<details[^>]*>.*?</details>", " ")
                .replaceAll("(?s)```.*?```", " ")
                .replaceAll("`([^`]*)`", "$1")
                .replaceAll("!?\\[([^\\]]*)]\\([^)]*\\)", "$1")
                .replaceAll("(?m)^\\s{0,3}#{1,6}\\s*", "")
                .replaceAll("(?m)^\\s*([-*+]|\\d+[.)])\\s+", "")
                .replaceAll("[*_~]{1,3}([^*_~]+)[*_~]{1,3}", "$1")
                .replaceAll("\\s*\\n+\\s*", "\n")
                .replaceAll("([^.!?:;,])\\n", "$1.\n")
                .replaceAll("\\s+", " ")
                .trim();
    }
}
