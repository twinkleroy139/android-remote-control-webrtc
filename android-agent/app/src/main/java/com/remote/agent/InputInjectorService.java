package com.remote.agent;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.graphics.Path;
import android.view.accessibility.AccessibilityEvent;

public class InputInjectorService extends AccessibilityService {
    private static InputInjectorService instance;

    public static InputInjectorService getInstance() {
        return instance;
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        if (instance == this) {
            instance = null;
        }
    }

    public static void injectTap(float x, float y) {
        if (instance == null) return;
        Path path = new Path();
        path.moveTo(x, y);
        GestureDescription.Builder builder = new GestureDescription.Builder();
        builder.addStroke(new GestureDescription.StrokeDescription(path, 0, 50));
        instance.dispatchGesture(builder.build(), null, null);
    }

    public static void injectSwipe(float x1, float y1, float x2, float y2, long durationMs) {
        if (instance == null) return;
        long safeDuration = Math.max(80L, Math.min(durationMs, 1500L));
        Path path = new Path();
        path.moveTo(x1, y1);
        path.lineTo(x2, y2);
        GestureDescription.Builder builder = new GestureDescription.Builder();
        builder.addStroke(new GestureDescription.StrokeDescription(path, 0, safeDuration));
        instance.dispatchGesture(builder.build(), null, null);
    }

    public static void performKeyAction(String key) {
        if (instance == null || key == null) return;
        switch (key.toUpperCase()) {
            case "BACK":
                instance.performGlobalAction(GLOBAL_ACTION_BACK);
                break;
            case "HOME":
                instance.performGlobalAction(GLOBAL_ACTION_HOME);
                break;
            case "RECENTS":
                instance.performGlobalAction(GLOBAL_ACTION_RECENTS);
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