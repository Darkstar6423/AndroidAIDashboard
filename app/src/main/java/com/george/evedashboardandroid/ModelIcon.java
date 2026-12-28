package com.george.evedashboardandroid;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.widget.ImageView;

import androidx.annotation.NonNull;
import androidx.core.graphics.drawable.RoundedBitmapDrawable;
import androidx.core.graphics.drawable.RoundedBitmapDrawableFactory;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.concurrent.TimeUnit;

import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * The round icon under the clock: the profile picture of the Open WebUI model in settings, the
 * same one the Open WebUI web page shows (its default logo when the model has none).
 *
 * Downloaded from GET /api/v1/models/model/profile/image?id={model id}, cached in the app's files
 * so it shows at once after a restart, and refreshed at startup and when the Open WebUI settings
 * are saved. Until there is one, the plain white circle stays.
 */
public final class ModelIcon {

    private static final String TAG = "ModelIcon";
    private static final String CACHE_FILE = "model_icon.png";

    private static final OkHttpClient CLIENT = new OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build();

    private final Context context;
    private final ImageView view;
    private final ServerSettings settings;
    private final Handler main = new Handler(Looper.getMainLooper());

    public ModelIcon(Context context, ImageView view, ServerSettings settings) {
        this.context = context.getApplicationContext();
        this.view = view;
        this.settings = settings;
        Bitmap cached = BitmapFactory.decodeFile(cacheFile().getPath());
        if (cached != null) show(cached);
    }

    /** Fetches the current model's icon and shows it. Quietly keeps the old one on failure. */
    public void refresh() {
        if (!settings.isOpenWebUiConfigured()) return;
        HttpUrl base = HttpUrl.parse(settings.getOpenWebUiUrl());
        if (base == null) return;
        String wanted = settings.getOpenWebUiModel();

        // The setting may be a name ("Evelyn"); the image endpoint wants the id.
        get(base.newBuilder().addPathSegments("api/models").build(), body -> {
            JSONArray models = new JSONObject(new String(body, "UTF-8")).getJSONArray("data");
            JSONObject model = wanted.isEmpty() && models.length() > 0
                    ? models.getJSONObject(0) : OpenWebUiClient.findModel(models, wanted);
            if (model == null) return;
            HttpUrl image = base.newBuilder()
                    .addPathSegments("api/v1/models/model/profile/image")
                    .addQueryParameter("id", model.getString("id"))
                    .build();
            get(image, bytes -> {
                Bitmap bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
                if (bitmap == null) {
                    Log.w(TAG, "Icon is not an image Android can show (" + bytes.length + " bytes)");
                    return;
                }
                save(bitmap);
                main.post(() -> show(bitmap));
            });
        });
    }

    private void show(Bitmap bitmap) {
        RoundedBitmapDrawable round = RoundedBitmapDrawableFactory.create(context.getResources(), bitmap);
        round.setCircular(true);
        round.setAntiAlias(true);
        view.setImageDrawable(round);
    }

    private void save(Bitmap bitmap) {
        try (FileOutputStream out = new FileOutputStream(cacheFile())) {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out);
        } catch (IOException e) {
            Log.w(TAG, "Could not cache icon", e);
        }
    }

    private File cacheFile() {
        return new File(context.getFilesDir(), CACHE_FILE);
    }

    // ------------------------------------------------------------------ plumbing

    private interface BytesHandler {
        void handle(byte[] body) throws Exception;
    }

    /** GET with the API key; redirects (e.g. to the default logo) are followed. */
    private void get(HttpUrl url, BytesHandler handler) {
        Request request = new Request.Builder().url(url)
                .header("Authorization", "Bearer " + settings.getOpenWebUiApiKey())
                .build();
        CLIENT.newCall(request).enqueue(new Callback() {
            @Override
            public void onFailure(@NonNull Call call, @NonNull IOException e) {
                Log.w(TAG, "Icon request failed: " + e);
            }

            @Override
            public void onResponse(@NonNull Call call, @NonNull Response response) {
                try (ResponseBody body = response.body()) {
                    if (!response.isSuccessful() || body == null) {
                        Log.w(TAG, "Icon request: HTTP " + response.code());
                        return;
                    }
                    handler.handle(body.bytes());
                } catch (Exception e) {
                    Log.w(TAG, "Icon request: bad reply", e);
                }
            }
        });
    }
}
