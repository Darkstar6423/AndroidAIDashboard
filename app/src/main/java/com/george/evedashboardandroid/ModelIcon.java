package com.george.evedashboardandroid;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.widget.ImageView;

import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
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
 *
 * Also gives the rings behind the icon ({@link ModelPulse}) the icon's own outline.
 */
public final class ModelIcon {

    private static final String TAG = "ModelIcon";
    private static final String CACHE_FILE = "model_icon.png";

    /** Rings are drawn at the size they grow to (twice the 48dp icon), so they stay sharp. */
    private static final int RING_SIZE_DP = 96;
    private static final int RING_STROKE_DP = 4;

    private static final OkHttpClient CLIENT = new OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build();

    private final Context context;
    private final ImageView view;
    private final View[] rings;
    private final ServerSettings settings;
    private final Handler main = new Handler(Looper.getMainLooper());

    public ModelIcon(Context context, ImageView view, ServerSettings settings, View... rings) {
        this.context = context.getApplicationContext();
        this.view = view;
        this.rings = rings;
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
        Bitmap outline = outlineOf(round);
        for (View ring : rings) ring.setBackground(new BitmapDrawable(context.getResources(), outline));
        view.setImageDrawable(round);
    }

    /** A line around the visible part of the icon, whatever its shape. */
    private Bitmap outlineOf(Drawable icon) {
        float density = context.getResources().getDisplayMetrics().density;
        int size = Math.round(RING_SIZE_DP * density);
        int stroke = Math.round(RING_STROKE_DP * density);

        // Inset by the stroke, which goes around the outside.
        Bitmap picture = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        icon.setBounds(stroke, stroke, size - stroke, size - stroke);
        icon.draw(new Canvas(picture));

        // The silhouette in the ring's color. The steep alpha curve around 50% leaves out soft
        // shadows but keeps the edge smooth.
        int color = ContextCompat.getColor(context, R.color.cal_today_line);
        Paint paint = new Paint();
        paint.setColorFilter(new ColorMatrixColorFilter(new float[] {
                0, 0, 0, 0, Color.red(color),
                0, 0, 0, 0, Color.green(color),
                0, 0, 0, 0, Color.blue(color),
                0, 0, 0, 8, -4 * 255}));
        Bitmap shape = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        new Canvas(shape).drawBitmap(picture, 0, 0, paint);

        // Thicken it by the stroke in every direction, then cut the original out of the middle.
        Bitmap outline = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(outline);
        int steps = 48;
        for (int i = 0; i < steps; i++) {
            double angle = 2 * Math.PI * i / steps;
            canvas.drawBitmap(shape, (float) (stroke * Math.cos(angle)),
                    (float) (stroke * Math.sin(angle)), null);
        }
        Paint cut = new Paint();
        cut.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_OUT));
        canvas.drawBitmap(shape, 0, 0, cut);
        return outline;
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
