package com.eyecare.app;

import android.accessibilityservice.AccessibilityService;
import android.util.Log;
import android.view.accessibility.AccessibilityEvent;

public class A11yService extends AccessibilityService {
    private static final String TAG = "eyecare-a11y";
    private static volatile boolean alive;
    private static volatile boolean attached;

    @Override // android.accessibilityservice.AccessibilityService
    public void onInterrupt() {
    }

    static boolean isAlive() {
        return alive;
    }

    static boolean isAttached() {
        return attached;
    }

    @Override // android.app.Service
    public void onCreate() {
        super.onCreate();
        attached = true;
    }

    @Override // android.accessibilityservice.AccessibilityService
    protected void onServiceConnected() {
        super.onServiceConnected();
        attached = true;
        alive = true;
        Log.i(TAG, "connected");
        A11yCaps.onConnected(this);
        Foreground.onServiceReady();
        WindowLedger.refresh(this);
        ReminderService.ensureRunning(this);
    }

    @Override // android.accessibilityservice.AccessibilityService
    public void onAccessibilityEvent(AccessibilityEvent accessibilityEvent) {
        A11yEvents.onEvent(this, accessibilityEvent);
    }

    @Override // android.app.Service
    public void onDestroy() {
        alive = false;
        attached = false;
        A11yCaps.onGone();
        Foreground.onA11yGone();
        super.onDestroy();
    }

    @Override // android.app.Service
    public boolean onUnbind(android.content.Intent intent) {
        alive = false;
        attached = false;
        A11yCaps.onGone();
        Foreground.onA11yGone();
        return super.onUnbind(intent);
    }
}
