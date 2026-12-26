package com.remote.agent;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.Intent;
import android.graphics.Path;
import android.media.AudioManager;
import android.os.Build;
import android.os.PowerManager;
import android.util.DisplayMetrics;
import android.view.accessibility.AccessibilityEvent;

import org.json.JSONObject;

public class InputInjectorService extends AccessibilityService {
    private static InputInjectorService instance;

    public static InputInjectorService getInstance() {
        return instance;
    }

    public static boolean isServiceRunning() {
        return instance != null;
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
    }

    @Override
    public void onInterrupt() {
    }

    @Override
    public void onDestroy() {
        if (instance == this) {
            instance = null;
        }
        super.onDestroy();
    }

    private int[] getScreenSize() {
        DisplayMetrics dm = getResources().getDisplayMetrics();
        int w = Math.max(1, dm.widthPixels);
        int h = Math.max(1, dm.heightPixels);
        return new int[]{w, h};
    }

    private float clampPct(double pct) {
        double v = Math.max(0.5, Math.min(99.5, pct));
        return (float) (v / 100.0);
    }

    public boolean performTapPct(double xPct, double yPct) {
        int[] size = getScreenSize();
        float x = clampPct(xPct) * size[0];
        float y = clampPct(yPct) * size[1];

        Path path = new Path();
        path.moveTo(x, y);
        path.lineTo(x + 1f, y + 1f);

        GestureDescription.StrokeDescription stroke =
                new GestureDescription.StrokeDescription(path, 0L, 65L);
        GestureDescription gesture = new GestureDescription.Builder().addStroke(stroke).build();
        return dispatchGesture(gesture, null, null);
    }

    public boolean performSwipePct(double x1Pct, double y1Pct, double x2Pct, double y2Pct, long durationMs) {
        int[] size = getScreenSize();
        float x1 = clampPct(x1Pct) * size[0];
        float y1 = clampPct(y1Pct) * size[1];
        float x2 = clampPct(x2Pct) * size[0];
        float y2 = clampPct(y2Pct) * size[1];

        Path path = new Path();
        path.moveTo(x1, y1);
        path.lineTo(x2, y2);

        long dur = Math.max(140L, Math.min(durationMs > 0 ? durationMs : 240L, 1200L));
        GestureDescription.StrokeDescription stroke =
                new GestureDescription.StrokeDescription(path, 0L, dur);
        GestureDescription gesture = new GestureDescription.Builder().addStroke(stroke).build();
        return dispatchGesture(gesture, null, null);
    }

    public boolean performKeyAction(String key) {
        if (key == null) return false;
        String k = key.trim().toUpperCase();
        switch (k) {
            case "BACK":
                return performGlobalAction(GLOBAL_ACTION_BACK);
            case "HOME":
                return performGlobalAction(GLOBAL_ACTION_HOME);
            case "RECENTS":
                return performGlobalAction(GLOBAL_ACTION_RECENTS);
            case "POWER":
                return performPowerAction("POWER_MENU");
            case "VOL_UP": {
                AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
                if (am != null) {
                    am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI);
                    return true;
                }
                return false;
            }
            case "VOL_DOWN": {
                AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
                if (am != null) {
                    am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI);
                    return true;
                }
                return false;
            }
            default:
                return false;
        }
    }

    public boolean performPowerAction(String action) {
        if (action == null) return false;
        String act = action.trim().toUpperCase();
        switch (act) {
            case "LOCK_SCREEN":
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    return performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN);
                }
                return false;
            case "POWER_MENU":
                return performGlobalAction(GLOBAL_ACTION_POWER_DIALOG);
            case "WAKE_SCREEN": {
                try {
                    PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
                    if (pm != null) {
                        @SuppressWarnings("deprecation")
                        PowerManager.WakeLock wl = pm.newWakeLock(
                                PowerManager.FULL_WAKE_LOCK | PowerManager.ACQUIRE_CAUSES_WAKEUP | PowerManager.ON_AFTER_RELEASE,
                                "nexus:wake_screen"
                        );
                        wl.acquire(2500L);
                        return true;
                    }
                } catch (Exception ignored) {}
                return false;
            }
            default:
                return false;
        }
    }

    public boolean launchAppByPackage(String packageName) {
        if (packageName == null || packageName.trim().isEmpty()) return false;
        try {
            Intent launch = getPackageManager().getLaunchIntentForPackage(packageName.trim());
            if (launch == null) return false;
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(launch);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public boolean executeCommandJson(JSONObject cmd) {
        if (cmd == null) return false;
        String type = cmd.optString("type", "").toLowerCase();
        boolean ok = false;
        String detail = type;
        switch (type) {
            case "tap": {
                double x = cmd.optDouble("x_pct", 50.0);
                double y = cmd.optDouble("y_pct", 50.0);
                ok = performTapPct(x, y);
                detail = "tap(" + x + ", " + y + ")";
                break;
            }
            case "swipe": {
                double x1 = cmd.optDouble("x1_pct", 50.0);
                double y1 = cmd.optDouble("y1_pct", 70.0);
                double x2 = cmd.optDouble("x2_pct", 50.0);
                double y2 = cmd.optDouble("y2_pct", 30.0);
                long dur = cmd.optLong("duration_ms", 240L);
                ok = performSwipePct(x1, y1, x2, y2, dur);
                detail = "swipe(" + x1 + "," + y1 + "->" + x2 + "," + y2 + ")";
                break;
            }
            case "key": {
                String k = cmd.optString("key", "");
                ok = performKeyAction(k);
                detail = "key:" + k;
                break;
            }
            case "power": {
                String act = cmd.optString("action", "");
                ok = performPowerAction(act);
                detail = "power:" + act;
                break;
            }
            case "launch_app": {
                String pkg = cmd.optString("package", "");
                ok = launchAppByPackage(pkg);
                detail = "launch_app:" + pkg;
                break;
            }
            default:
                detail = "unknown:" + type;
                break;
        }

        MainActivity activeMain = MainActivity.getInstance();
        if (activeMain != null) {
            activeMain.reportCommandExecution(type, detail, ok);
        }
        return ok;
    }
}