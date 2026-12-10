package com.chessvision.capture;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.ComponentName;
import android.graphics.Path;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.accessibility.AccessibilityEvent;

/**
 * Optional local input bridge. The user must explicitly enable this service
 * in Android Accessibility settings and switch Auto Play on in the overlay.
 */
public class AutoPlayAccessibilityService extends AccessibilityService {
    private static volatile AutoPlayAccessibilityService instance;

    @Override public void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent event) {}

    @Override public void onInterrupt() {}

    @Override public void onDestroy() {
        if (instance == this) instance = null;
        super.onDestroy();
    }

    public static boolean isEnabled(android.content.Context context) {
        String enabled = Settings.Secure.getString(
                context.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        if (TextUtils.isEmpty(enabled)) return false;
        String target = new ComponentName(context, AutoPlayAccessibilityService.class)
                .flattenToString();
        for (String item : enabled.split(":")) {
            if (target.equalsIgnoreCase(item)) return true;
        }
        return false;
    }

    /** Dispatches a drag from one square centre to another. */
    public static boolean playMove(float fromX, float fromY, float toX, float toY) {
        AutoPlayAccessibilityService svc = instance;
        if (svc == null) return false;
        Path path = new Path();
        path.moveTo(fromX, fromY);
        path.lineTo(toX, toY);
        GestureDescription gesture = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(path, 80, 260))
                .build();
        return svc.dispatchGesture(gesture, null, null);
    }
}
