package com.chessvision.capture;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.ComponentName;
import android.content.Context;
import android.graphics.Path;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.accessibility.AccessibilityEvent;

/**
 * Local input bridge used by Auto Play. The user must explicitly enable this
 * service in Android Accessibility settings and switch Auto Play on in the
 * app or the floating panel.
 *
 * The service is only alive while the user keeps it enabled in system
 * settings. All gestures are dispatched on screen coordinates (pixels).
 */
public class AutoPlayAccessibilityService extends AccessibilityService {
    private static volatile AutoPlayAccessibilityService instance;

    @Override public void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent event) {}

    @Override public void onInterrupt() {}

    @Override public boolean onUnbind(android.content.Intent intent) {
        if (instance == this) instance = null;
        return super.onUnbind(intent);
    }

    @Override public void onDestroy() {
        if (instance == this) instance = null;
        super.onDestroy();
    }

    /** True when the user has enabled the service in system settings. */
    public static boolean isEnabled(Context context) {
        String enabled = Settings.Secure.getString(
                context.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        if (TextUtils.isEmpty(enabled)) return false;
        String target = new ComponentName(context, AutoPlayAccessibilityService.class)
                .flattenToString();
        String shortTarget = new ComponentName(context, AutoPlayAccessibilityService.class)
                .flattenToShortString();
        for (String item : enabled.split(":")) {
            if (target.equalsIgnoreCase(item) || shortTarget.equalsIgnoreCase(item)) return true;
        }
        return false;
    }

    /** True when the service is enabled AND connected, so gestures can be sent. */
    public static boolean isConnected() {
        return instance != null;
    }

    /**
     * Dispatches a drag from one screen point to another. Used to move a piece.
     * Returns false when the service is not connected or Android rejects the gesture.
     */
    public static boolean playMove(float fromX, float fromY, float toX, float toY) {
        AutoPlayAccessibilityService svc = instance;
        if (svc == null) return false;
        if (!Float.isFinite(fromX) || !Float.isFinite(fromY)
                || !Float.isFinite(toX) || !Float.isFinite(toY)) return false;
        Path path = new Path();
        path.moveTo(fromX, fromY);
        path.lineTo(toX, toY);
        GestureDescription gesture = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(path, 60, 320))
                .build();
        return svc.dispatchGesture(gesture, null, null);
    }

    /** Dispatches a single tap on a screen point. Used for promotion choices. */
    public static boolean tap(float x, float y) {
        AutoPlayAccessibilityService svc = instance;
        if (svc == null) return false;
        Path path = new Path();
        path.moveTo(x, y);
        GestureDescription gesture = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(path, 40, 70))
                .build();
        return svc.dispatchGesture(gesture, null, null);
    }
}
