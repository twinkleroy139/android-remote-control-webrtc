package com.remote.agent;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.graphics.Path;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.accessibility.AccessibilityEvent;

public class InputInjectorService extends AccessibilityService {
    private static final String TAG = "NexusInput";
    private static InputInjectorService instance;
    private static final Handler mainHandler = new Handler(Looper.getMainLooper());

    public static InputInjectorService getInstance() {
        return instance;
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        Log.d(TAG, "InputInjectorService connected");
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        if (instance == this) {
            instance = null;
        }
    }

    public static void injectTap(float x, float y) {
        final InputInjectorService svc = instance;
        if (svc == null) return;
        mainHandler.post(() -> {
            try {
                Path path = new Path();
                path.moveTo(Math.max(1f, x), Math.max(1f, y));
                GestureDescription.StrokeDescription stroke =
                        new GestureDescription.StrokeDescription(path, 0, 80);
                GestureDescription.Builder builder = new GestureDescription.Builder();
                builder.addStroke(stroke);
                boolean ok = svc.dispatchGesture(builder.build(), null, null);
                Log.d(TAG, "injectTap (" + x + "," + y + ") dispatched=" + ok);
            } catch (Throwable t) {
                Log.e(TAG, "injectTap failed", t);
            }
        });
    }

    public static void injectSwipe(float x1, float y1, float x2, float y2, long durationMs) {
        final InputInjectorService svc = instance;
        if (svc == null) return;
        final long safeDuration = Math.max(100L, Math.min(durationMs, 1500L));
        mainHandler.post(() -> {
            try {
                Path path = new Path();
                path.moveTo(Math.max(1f, x1), Math.max(1f, y1));
                path.lineTo(Math.max(1f, x2), Math.max(1f, y2));
                GestureDescription.StrokeDescription stroke =
                        new GestureDescription.StrokeDescription(path, 0, safeDuration);
                GestureDescription.Builder builder = new GestureDescription.Builder();
                builder.addStroke(stroke);
                boolean ok = svc.dispatchGesture(builder.build(), null, null);
                Log.d(TAG, "injectSwipe dispatched=" + ok);
            } catch (Throwable t) {
                Log.e(TAG, "injectSwipe failed", t);
            }
        });
    }

    public static void performKeyAction(String key) {
        final InputInjectorService svc = instance;
        if (svc == null || key == null) return;
        switch (key.toUpperCase()) {
            case "BACK":
                svc.performGlobalAction(GLOBAL_ACTION_BACK);
                break;
            case "HOME":
                svc.performGlobalAction(GLOBAL_ACTION_HOME);
                break;
            case "RECENTS":
                svc.performGlobalAction(GLOBAL_ACTION_RECENTS);
                break;
            default:
                break;
        }
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {}

    @Override
    public void onInterrupt() {}
}