package scfido.learnthenwatch.tv;

import android.accessibilityservice.AccessibilityService;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.PowerManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntPredicate;

/** One verified Back per interruption, only while a collection owns the microphone. */
final class XiaomiVoiceAssistant {
    private static final String PACKAGE = "com.xiaomi.voicecontrol";
    private static final int NO_WINDOW = -1;
    private final Handler handler;
    private final IntPredicate isAssistantFocused;
    private final BooleanSupplier sendBack;
    private final Runnable dismiss = this::dismiss;
    private LetterRecording recording;
    private Consumer<Boolean> result;
    private int assistantWindow = NO_WINDOW;
    private int checks;
    private boolean focusLost, pending;

    XiaomiVoiceAssistant(AccessibilityService service, Handler handler) {
        this(handler, id -> service.getSystemService(PowerManager.class).isInteractive()
                        && assistantFocused(service, id),
                () -> service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK));
    }

    XiaomiVoiceAssistant(Handler handler, IntPredicate isAssistantFocused, BooleanSupplier sendBack) {
        this.handler = handler;
        this.isAssistantFocused = isAssistantFocused;
        this.sendBack = sendBack;
    }

    static boolean isEnabled(Context context) {
        try { return context.getPackageManager().getApplicationInfo(PACKAGE, 0).enabled; }
        catch (PackageManager.NameNotFoundException absent) { return false; }
    }

    void watch(LetterRecording recording, Consumer<Boolean> result) {
        clear();
        this.recording = recording;
        this.result = result;
    }

    void stop(LetterRecording recording) {
        if (this.recording == recording) clear();
    }

    void disconnected() {
        Consumer<Boolean> pending = result;
        clear();
        if (pending != null) pending.accept(false);
    }

    private void clear() {
        focusRestored();
        recording = null;
        result = null;
    }

    void onWindowStateChanged(AccessibilityEvent event) {
        if (recording == null) return;
        if (PACKAGE.equals(String.valueOf(event.getPackageName()))) {
            assistantWindow = event.getWindowId();
            // Some Xiaomi overlays report a window event without pausing the Activity.
            scheduleCheck();
        } else if (!focusLost) {
            focusRestored();
        } else if (event.getWindowId() == assistantWindow) {
            assistantWindow = NO_WINDOW;
        }
    }

    void focusLost() {
        focusLost = true;
        scheduleCheck();
    }

    private void scheduleCheck() {
        if (recording == null || pending) return;
        pending = true;
        checks = 0;
        handler.postDelayed(dismiss, 350);
    }

    void focusRestored() {
        handler.removeCallbacks(dismiss);
        focusLost = pending = false;
        assistantWindow = NO_WINDOW;
    }

    private void dismiss() {
        if (!pending || recording == null || !recording.isListening()) return;
        // Window focus can change before Android publishes the accessibility tree.
        if (isAssistantFocused.test(assistantWindow)) {
            result.accept(sendBack.getAsBoolean());
        } else if (++checks < 7) {
            handler.postDelayed(dismiss, 150);
        } else {
            pending = false;
        }
    }

    private static boolean assistantFocused(AccessibilityService service, int assistantWindow) {
        // A system overlay can own input focus while the active root is still the TV app.
        List<AccessibilityWindowInfo> windows = service.getWindows();
        try {
            for (AccessibilityWindowInfo window : windows) {
                if (!window.isFocused()) continue;
                AccessibilityNodeInfo root = window.getRoot();
                if (root != null) return isAssistant(root);
                if (assistantWindow >= 0 && window.getId() == assistantWindow) return true;
                break;
            }
        } finally {
            for (AccessibilityWindowInfo window : windows) window.recycle();
        }
        AccessibilityNodeInfo active = service.getRootInActiveWindow();
        return active != null && isAssistant(active);
    }

    private static boolean isAssistant(AccessibilityNodeInfo root) {
        try { return PACKAGE.equals(String.valueOf(root.getPackageName())); }
        finally { root.recycle(); }
    }
}
