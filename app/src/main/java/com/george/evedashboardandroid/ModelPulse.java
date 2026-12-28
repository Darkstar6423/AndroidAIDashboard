package com.george.evedashboardandroid;

import android.animation.Animator;
import android.animation.ObjectAnimator;
import android.animation.PropertyValuesHolder;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.view.View;
import android.view.animation.AccelerateDecelerateInterpolator;
import android.view.animation.DecelerateInterpolator;

import java.util.ArrayList;
import java.util.List;

/**
 * Brings the model's icon under the clock to life while it is answering: the icon breathes and
 * rings ripple out from behind it.
 */
final class ModelPulse {

    private static final long BREATH_MS = 900;
    private static final long RIPPLE_MS = 2_000;

    private final View icon;
    private final View[] rings;
    private final List<Animator> animators = new ArrayList<>();
    private boolean running;

    ModelPulse(Activity activity) {
        icon = activity.findViewById(R.id.status_icon);
        rings = new View[] {activity.findViewById(R.id.model_ring_1), activity.findViewById(R.id.model_ring_2)};

        ObjectAnimator breath = ObjectAnimator.ofPropertyValuesHolder(icon,
                PropertyValuesHolder.ofFloat(View.SCALE_X, 1f, 1.15f),
                PropertyValuesHolder.ofFloat(View.SCALE_Y, 1f, 1.15f));
        breath.setDuration(BREATH_MS);
        breath.setRepeatCount(ValueAnimator.INFINITE);
        breath.setRepeatMode(ValueAnimator.REVERSE);
        breath.setInterpolator(new AccelerateDecelerateInterpolator());
        animators.add(breath);

        for (int i = 0; i < rings.length; i++) {
            ObjectAnimator ripple = ObjectAnimator.ofPropertyValuesHolder(rings[i],
                    PropertyValuesHolder.ofFloat(View.SCALE_X, 1f, 2f),
                    PropertyValuesHolder.ofFloat(View.SCALE_Y, 1f, 2f),
                    PropertyValuesHolder.ofFloat(View.ALPHA, 0.9f, 0f));
            ripple.setDuration(RIPPLE_MS);
            ripple.setStartDelay(i * RIPPLE_MS / rings.length); // evenly spaced ripples
            ripple.setRepeatCount(ValueAnimator.INFINITE);
            ripple.setInterpolator(new DecelerateInterpolator());
            animators.add(ripple);
        }
    }

    void setRunning(boolean run) {
        if (run == running) return;
        running = run;
        if (run) {
            for (Animator a : animators) a.start();
            return;
        }
        for (Animator a : animators) a.cancel();
        icon.animate().scaleX(1f).scaleY(1f).setDuration(200);
        for (View ring : rings) ring.setAlpha(0f);
    }
}
