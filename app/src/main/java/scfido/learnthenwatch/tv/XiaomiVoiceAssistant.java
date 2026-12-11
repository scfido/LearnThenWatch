package scfido.learnthenwatch.tv;

import android.accessibilityservice.AccessibilityService;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.PowerManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import java.util.function.Consumer;

/** Reuses the demo's delayed Back action only during an explicitly started recording. */
final class XiaomiVoiceAssistant {
    private static final String PACKAGE = "com.xiaomi.voicecontrol";
    private final AccessibilityService service;
    private final Handler handler;
    private final Runnable dismiss = this::dismiss;
    private LetterRecording recording;
    private Consumer<Boolean> result;
    private boolean assistantWindow, attempted;

    XiaomiVoiceAssistant(AccessibilityService service, Handler handler) {
        this.service = service;
        this.handler = handler;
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

    void clear() {
        handler.removeCallbacks(dismiss);
        recording = null;
        result = null;
        assistantWindow = false;
        attempted = false;
    }

    void onWindowStateChanged(AccessibilityEvent event) {
        if (recording == null || !recording.isListening() || attempted) return;
        boolean assistant = PACKAGE.equals(String.valueOf(event.getPackageName()));
        if (assistant == assistantWindow) return;
        assistantWindow = assistant;
        if (assistant) handler.postDelayed(dismiss, 350);
        else handler.removeCallbacks(dismiss);
    }

    private void dismiss() {
        if (recording == null || !recording.isListening() || !assistantWindow || attempted
                || !service.getSystemService(PowerManager.class).isInteractive()) return;
        AccessibilityNodeInfo root = service.getRootInActiveWindow();
        if (root == null) return;
        boolean assistant = PACKAGE.equals(String.valueOf(root.getPackageName()));
        root.recycle();
        if (!assistant) return;
        attempted = true;
        result.accept(service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK));
    }
}
