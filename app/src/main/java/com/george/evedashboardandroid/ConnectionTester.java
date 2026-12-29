package com.george.evedashboardandroid;

import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.util.concurrent.TimeUnit;

import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/** Checks that the Open WebUI settings actually reach a working server. */
public final class ConnectionTester {

    /** Result of a test, delivered on the main thread. */
    public interface Result {
        void onResult(boolean ok, String message);
    }

    private static final OkHttpClient CLIENT = new OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build();

    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private ConnectionTester() {}

    /** Lists the models the API key can use: GET {url}/api/models. */
    public static void testOpenWebUi(String url, String apiKey, Result result) {
        HttpUrl base = HttpUrl.parse(ServerSettings.cleanUrl(url));
        if (base == null) {
            result.onResult(false, "Enter a full address starting with http:// or https://");
            return;
        }
        if (apiKey.trim().isEmpty()) {
            result.onResult(false, "Enter an API key");
            return;
        }
        Request request = new Request.Builder()
                .url(base.newBuilder().addPathSegments("api/models").build())
                .header("Authorization", "Bearer " + apiKey.trim())
                .get()
                .build();

        run(request, result, (code, body) -> {
            if (code == 401 || code == 403) return fail("Server rejected the API key (" + code + ")");
            if (code != 200) return fail("Unexpected response " + code + ". Is this an Open WebUI address?");
            try {
                JSONArray models = new JSONObject(body).getJSONArray("data");
                return ok("Connected. " + models.length() + " models: "
                        + OpenWebUiClient.describeModels(models)
                        + ". The Model field takes either the name or the id.");
            } catch (Exception e) {
                return fail("Connected, but the reply was not an Open WebUI model list");
            }
        });
    }

    // ------------------------------------------------------------------ plumbing

    private interface Interpreter {
        Outcome interpret(int code, String body);
    }

    private static final class Outcome {
        final boolean ok;
        final String message;
        Outcome(boolean ok, String message) { this.ok = ok; this.message = message; }
    }

    private static Outcome ok(String message) { return new Outcome(true, message); }
    private static Outcome fail(String message) { return new Outcome(false, message); }

    private static void run(Request request, Result result, Interpreter interpreter) {
        CLIENT.newCall(request).enqueue(new Callback() {
            @Override
            public void onFailure(@NonNull Call call, @NonNull IOException e) {
                String why = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
                MAIN.post(() -> result.onResult(false, "Could not connect: " + why));
            }

            @Override
            public void onResponse(@NonNull Call call, @NonNull Response response) {
                Outcome outcome;
                try (ResponseBody body = response.body()) {
                    String text = body != null ? body.string() : "";
                    outcome = interpreter.interpret(response.code(), text);
                } catch (IOException e) {
                    outcome = fail("Connection dropped: " + e.getMessage());
                }
                Outcome finalOutcome = outcome;
                MAIN.post(() -> result.onResult(finalOutcome.ok, finalOutcome.message));
            }
        });
    }
}
