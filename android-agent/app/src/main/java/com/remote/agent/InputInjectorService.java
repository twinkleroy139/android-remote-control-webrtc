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

    private static float clampCoord(float val, int maxPx) {
        if (maxPx <= 4) return Math.max(1f, val);
        return Math.max(2f, Math.min(val, maxPx - 2f));
    }

    public static void injectTap(float x, float y) {
        final InputInjectorService svc = instance;
        if (svc == null) {
            Log.w(TAG, "injectTap skipped: AccessibilityService not connected");
            return;
        }
        mainHandler.post(() -> {
            try {
                int w = svc.getResources().getDisplayMetrics().widthPixels;
                int h = svc.getResources().getDisplayMetrics().heightPixels;
                float cx = clampCoord(x, w);
                float cy = clampCoord(y, h);

                Path path = new Path();
                path.moveTo(cx, cy);
                GestureDescription.StrokeDescription stroke =
                        new GestureDescription.StrokeDescription(path, 0, 120);
                GestureDescription.Builder builder = new GestureDescription.Builder();
                builder.addStroke(stroke);

                boolean dispatched = svc.dispatchGesture(builder.build(), new GestureResultCallback() {
                    @Override
                    public void onCompleted(GestureDescription gestureDescription) {
                        Log.d(TAG, "injectTap completed at (" + cx + "," + cy + ")");
                    }

                    @Override
                    public void onCancelled(GestureDescription gestureDescription) {
                        Log.w(TAG, "injectTap CANCELLED at (" + cx + "," + cy + ")");
                    }
                }, null);
                Log.d(TAG, "injectTap (" + cx + "," + cy + ") dispatched=" + dispatched);
            } catch (Throwable t) {
                Log.e(TAG, "injectTap failed", t);
            }
        });
    }

    public static void injectSwipe(float x1, float y1, float x2, float y2, long durationMs) {
        final InputInjectorService svc = instance;
        if (svc == null) {
            Log.w(TAG, "injectSwipe skipped: AccessibilityService not connected");
            return;
        }
        final long safeDuration = Math.max(150L, Math.min(durationMs, 1500L));
        mainHandler.post(() -> {
            try {
                int w = svc.getResources().getDisplayMetrics().widthPixels;
                int h = svc.getResources().getDisplayMetrics().heightPixels;
                float sx1 = clampCoord(x1, w);
                float sy1 = clampCoord(y1, h);
                float sx2 = clampCoord(x2, w);
                float sy2 = clampCoord(y2, h);

                Path path = new Path();
                path.moveTo(sx1, sy1);
                path.lineTo(sx2, sy2);
                GestureDescription.StrokeDescription stroke =
                        new GestureDescription.StrokeDescription(path, 0, safeDuration);
                GestureDescription.Builder builder = new GestureDescription.Builder();
                builder.addStroke(stroke);

                boolean dispatched = svc.dispatchGesture(builder.build(), new GestureResultCallback() {
                    @Override
                    public void onCompleted(GestureDescription gestureDescription) {
                        Log.d(TAG, "injectSwipe completed");
                    }

                    @Override
                    public void onCancelled(GestureDescription gestureDescription) {
                        Log.w(TAG, "injectSwipe CANCELLED");
                    }
                }, null);
                Log.d(TAG, "injectSwipe dispatched=" + dispatched);
            } catch (Throwable t) {
                Log.e(TAG, "injectSwipe failed", t);
            }
        });
    }

    public static void performKeyAction(String key) {
        final InputInjectorService svc = instance;
        if (svc == null || key == null) return;
        mainHandler.post(() -> {
            try {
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
            } catch (Throwable t) {
                Log.e(TAG, "performKeyAction failed", t);
            }
        });
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {}

    @Override
    public void onInterrupt() {
        Log.w(TAG, "InputInjectorService interrupted");
    }
}
