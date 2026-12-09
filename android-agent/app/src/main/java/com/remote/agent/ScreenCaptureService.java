package com.remote.agent;

import android.app.Service;
import android.content.Intent;
import android.os.IBinder;

public class ScreenCaptureService extends Service {
    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        // Initialize H.264 Encoder and WebRTC Media Stream Handler
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
