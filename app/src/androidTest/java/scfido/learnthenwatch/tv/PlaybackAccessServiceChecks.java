package scfido.learnthenwatch.tv;

import android.app.Instrumentation;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.media.AudioManager;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.os.SystemClock;
import android.view.View;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import java.io.InputStreamReader;
import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Field;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.BooleanSupplier;
import static scfido.learnthenwatch.tv.LearningState.*;

/** Driven by check_playback_access.py using adb, without UiAutomation disconnecting accessibility. */
final class PlaybackAccessServiceChecks {
    static final String ACTION = BuildConfig.APPLICATION_ID + ".test.MONITOR_COMMAND";
    private final Instrumentation instrument;
    private final Context context;
    private final ConcurrentLinkedQueue<String> commands = new ConcurrentLinkedQueue<>();
    private final String database = "instrumentation-monitor.db", preferences = "instrumentation-monitor-settings";
    private final Field singleton, serviceRepo, serviceGate, sampleCount, studyScreen, onFinished;
    private LearningRepository repo;
    private Object original;
    private boolean installed, registered;
    private int assertions;
    private boolean testStandby;
    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            if (!ACTION.equals(i.getAction())) return;
            String command = i.getStringExtra("command");
            if ("open_video".equals(command)) openVideo();
            else if ("capture_focus".equals(command)) captureFocus();
            else if (command != null) commands.add(command);
        }
    };

    private void captureFocus() {
        try {
            PlaybackAccessService service = PlaybackAccessService.instance;
            if (!installed || service == null) return;
            View overlay = (View) serviceGate.get(service);
            if (overlay == null) overlay = warningView();
            if (overlay == null) return;
            // Draw the actual laid-out overlay: secure player surfaces can block screencap.
            Bitmap image = Bitmap.createBitmap(overlay.getWidth(), overlay.getHeight(), Bitmap.Config.ARGB_8888);
            try (FileOutputStream output = new FileOutputStream(new File(context.getExternalCacheDir(), "monitor-focus.png"))) {
                overlay.draw(new Canvas(image));
                image.compress(Bitmap.CompressFormat.PNG, 100, output);
            } finally { image.recycle(); }
        } catch (Exception error) { throw new IllegalStateException("Could not capture isolated gate focus", error); }
    }

    private void openVideo() {
        PlaybackAccessService service = PlaybackAccessService.instance;
        if (!installed || service == null) return;
        AccessibilityNodeInfo root = service.getRootInActiveWindow();
        if (root == null) return;
        try {
            if (!PlaybackAccessService.TARGET.contentEquals(root.getPackageName() == null ? "" : root.getPackageName())) return;
            for (String id : new String[]{"com.xiaodianshi.tv.yst.tab:id/image_layout1", "com.xiaodianshi.tv.yst.tab:id/rvCards"}) {
                java.util.List<AccessibilityNodeInfo> tiles = root.findAccessibilityNodeInfosByViewId(id);
                try { for (AccessibilityNodeInfo tile : tiles) if (clickTile(tile)) return; }
                finally { for (AccessibilityNodeInfo tile : tiles) tile.recycle(); }
            }
        } finally { root.recycle(); }
    }
    private boolean clickTile(AccessibilityNodeInfo node) {
        if (!node.isVisibleToUser()) return false;
        if (node.isClickable() && node.isEnabled()) return node.performAction(AccessibilityNodeInfo.ACTION_CLICK);
        for (int n = 0; n < node.getChildCount(); n++) {
            AccessibilityNodeInfo child = node.getChild(n); if (child == null) continue;
            try { if (clickTile(child)) return true; } finally { child.recycle(); }
        }
        return false;
    }

    private PlaybackAccessServiceChecks(Instrumentation i, Context c) throws Exception {
        instrument = i; context = c;
        singleton = field(LearningRepository.class, "singleton"); serviceRepo = field(PlaybackAccessService.class, "repository");
        serviceGate = field(PlaybackAccessService.class, "gate"); sampleCount = field(PlaybackAccessService.class, "samples");
        studyScreen = field(PlaybackAccessService.class, "screen"); onFinished = field(LessonScreen.class, "onFinished");
    }
    static int run(Instrumentation i, Context c, boolean standby, ThemeMode themeMode) throws Exception {
        PlaybackAccessServiceChecks checks = new PlaybackAccessServiceChecks(i, c);
        checks.testStandby = standby;
        try { checks.run(themeMode); return checks.assertions; } finally { checks.close(); }
    }
    private void run(ThemeMode themeMode) throws Exception {
        check(PlaybackAccessService.instance == null, "disable only the English service before isolated monitor checks");
        assertions += VolumeFadeDeviceChecks.run(instrument, context);
        context.deleteDatabase(database); context.getSharedPreferences(preferences, 0).edit().clear().commit();
        VocabularyCatalog curriculum;
        try (InputStreamReader reader = new InputStreamReader(context.getAssets().open("curriculum.tsv"), "UTF-8")) { curriculum = VocabularyCatalog.load(reader); }
        repo = new LearningRepository(context, curriculum, new LearningRepository.Clock() {
            public String day() { return java.time.LocalDate.now().toString(); }
            public long now() { return System.currentTimeMillis(); }
        }, database, preferences);
        repo.setPin("2468"); ParentSettings settings = repo.settings(); settings.enabled = true; settings.autoSpeak = false;
        settings.themeMode = themeMode; repo.saveSettings(settings);
        synchronized (LearningRepository.class) { original = singleton.get(null); singleton.set(null, repo); installed = true; }
        if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(receiver, new IntentFilter(ACTION), Context.RECEIVER_EXPORTED);
        else context.registerReceiver(receiver, new IntentFilter(ACTION));
        registered = true;
        phase("READY", "Enable service and start real target playback");
        await(() -> gate() != null, 60000, "zero-balance playback shows a gate");
        check(repo.snapshot().balanceMs == 0, "first viewing requires learning");
        View first = gate();
        main(() -> {
            for (int n = 0; n < 30; n++) {
                AccessibilityEvent event = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOWS_CHANGED);
                PlaybackAccessService.instance.onAccessibilityEvent(event); event.recycle();
            }
        });
        settle(1500); check(gate() == first, "duplicate window changes retain one gate and the active screen");
        check(repo.snapshot().todayUsedMs == 0, "learning does not consume viewing time");
        PlaybackAccessService service = PlaybackAccessService.instance;
        main(() -> { for (int n = 0; n < 4; n++) service.onServiceConnected(); });
        await(() -> gate() != null, 5000, "runtime reconnect restores gate from repository");
        main(() -> { for (int n = 0; n < 25; n++) service.settingsChanged(); });
        await(() -> gate() != null, 5000, "settings burst refreshes the gate");
        settle(1000); long beforeSamples = samples(); settle(3100);
        check(samples() - beforeSamples <= 5, "reconnect and settings bursts leave one periodic poll chain");
        check(repo.snapshot().balanceMs == 0 && repo.snapshot().todayUsedMs == 0, "reconnect grants and charges no time");
        checkIntroductions("INITIAL");
        checkAnswerNavigation("INITIAL");
        phase("GATE_VISIBLE", "Real overlay attached; awarding one isolated learning round");
        Session finished = repo.ensureSession(); Task task; int guard = 0;
        while ((task = repo.currentTask(finished.id)) != null) {
            if (++guard > 80) throw new AssertionError("fixture session stuck");
            repo.submitAnswer(finished.id, task.id, task.correct);
        }
        check(repo.completeAndGrant(finished.id) == 600000, "one round grants configured ten minutes");
        main(() -> {
            try {
                Object activeScreen = studyScreen.get(service);
                if (activeScreen == null) throw new AssertionError("Player left the foreground during the award; dismiss player dialogs before rerunning monitor checks");
                ((LessonScreen) activeScreen).resume();
            }
            catch (IllegalAccessException e) { throw new IllegalStateException(e); }
        });
        phase("RESULT_CONTINUE", "Select the real completion-page Continue button"); command("continue");
        await(() -> gate() == null && repo.snapshot().todayUsedMs > 1000, 15000, "completion releases overlay/focus and actual playback resumes counting");
        phase("PAUSE", "Pause the real player"); command("paused");
        settle(1500);
        check(!audio().isMusicActive(), "player audio actually paused");
        long paused = repo.snapshot().todayUsedMs; settle(2500);
        check(repo.snapshot().todayUsedMs == paused, "pause is not charged");
        check(gate() == null, "paused player with balance is not gated");
        if (testStandby) {
            phase("SLEEP", "Put television in standby"); command("asleep");
            await(() -> !interactive(), 5000, "screen is actually in standby"); settle(1300);
            long sleeping = repo.snapshot().todayUsedMs; settle(2000);
            check(repo.snapshot().todayUsedMs == sleeping && gate() == null, "standby charges no time and has no overlay");
            phase("WAKE", "Wake and resume target playback"); command("awake");
            await(() -> interactive() && repo.snapshot().todayUsedMs > sleeping, 20000, "wake resumes confirmed playback without charging standby");
            check(repo.snapshot().todayUsedMs - sleeping < 6000, "standby interval is not backfilled");
        } else {
            phase("RESUME", "Resume playback; physical standby explicitly excluded on this firmware"); command("resumed");
            await(() -> repo.snapshot().todayUsedMs > paused, 15000, "actual resumed playback counts again");
        }
        repo.consumeViewing(Math.max(0, repo.snapshot().balanceMs - 32000));
        check(warningView() == null, "no warning before the final thirty seconds");
        await(() -> warningView() != null, 6000, "final thirty seconds show the thin warning");
        main(() -> {
            View warning = warningView();
            android.view.WindowManager.LayoutParams params = (android.view.WindowManager.LayoutParams) warning.getLayoutParams();
            check(params.height == TvUiTheme.dp(context, 4)
                    && (params.flags & android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) != 0
                    && (params.flags & android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) != 0,
                    "warning is four dp high and cannot intercept remote input");
        });
        phase("WARNING_PAUSE", "Pause while the warning is visible"); command("paused"); settle(1500);
        check(!audio().isMusicActive(), "warning pause actually stops player audio");
        long warningPaused = repo.snapshot().balanceMs;
        settle(1600);
        check(repo.snapshot().balanceMs == warningPaused && warningView() != null,
                "pausing freezes the real countdown balance and retains its strip; before=" + warningPaused
                        + " after=" + repo.snapshot().balanceMs + " visible=" + (warningView() != null));
        phase("WARNING_RESUME", "Resume the final viewing seconds"); command("resumed");
        await(() -> repo.snapshot().balanceMs <= 8500, 35000, "continuous warning counts down toward the fade");
        phase("COUNTDOWN", "Record the countdown and the actual video-to-lesson transition"); command("countdown");
        long expiryStart = SystemClock.elapsedRealtime();
        int fadeOriginal = audio().getStreamVolume(AudioManager.STREAM_MUSIC);
        check(fadeOriginal > 1 && !audio().isStreamMute(AudioManager.STREAM_MUSIC), "fade starts from an audible original level");
        await(() -> repo.snapshot().balanceMs <= 3000, 12000, "final three seconds start fading");
        phase("FADE", "Observe silent volume changes during the real player fade");
        int lowest = fadeOriginal;
        boolean intermediate = false;
        long fadeDeadline = SystemClock.elapsedRealtime() + 6000;
        while (gate() == null && SystemClock.elapsedRealtime() < fadeDeadline) {
            int level = audio().getStreamVolume(AudioManager.STREAM_MUSIC);
            check(level <= lowest, "player fade is monotonic"); lowest = level;
            if (level > 0 && level < fadeOriginal) intermediate = true;
            settle(80);
        }
        check(intermediate, "actual video volume decreases through intermediate levels");
        check(lowest == 0 || audio().getStreamVolume(AudioManager.STREAM_MUSIC) == 0, "video fades to zero before lesson");
        await(() -> gate() != null, 3000, "actual playback exhausts a short balance and shows learning");
        check(repo.snapshot().balanceMs == 0, "expiry is based on persisted zero balance");
        check(SystemClock.elapsedRealtime() - expiryStart < 12500, "gate follows the remaining countdown without an extra waiting page");
        check(warningView() == null, "expiry removes the warning window");
        View transitionGate = gate();
        main(() -> check(transitionGate.findViewWithTag("study:transition") == null
                        && transitionGate.findViewWithTag("study:intro-next") != null,
                "expiry shows the real first card without a separate waiting page"));
        int answeredAtExpiry = repo.snapshot().totalAnswered;
        int newAtExpiry = repo.history().get(0).newCount;
        long usedAtExpiry = repo.snapshot().todayUsedMs;
        settle(1100);
        main(() -> {
            View card = transitionGate.findViewWithTag("study:intro-next");
            check(card != null && !card.isEnabled(), "the visible card remains locked during preparation");
            transitionGate.dispatchKeyEvent(new android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_DPAD_RIGHT));
            transitionGate.dispatchKeyEvent(new android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_DPAD_RIGHT));
        });
        check(repo.history().get(0).newCount == newAtExpiry, "preparation does not confirm the visible word");
        checkIntroductions("EXPIRED");
        checkAnswerNavigation("EXPIRED");
        check(audio().getStreamVolume(AudioManager.STREAM_MUSIC) == fadeOriginal
                && !audio().isStreamMute(AudioManager.STREAM_MUSIC), "lesson restores the exact pre-fade volume and mute state");
        check(gate() == transitionGate, "transition retains the same overlay window");
        check(repo.snapshot().todayUsedMs == usedAtExpiry && repo.snapshot().totalAnswered == answeredAtExpiry,
                "preparation neither charges viewing nor submits answers");
        String sessionId = repo.currentSession().id;
        phase("BACK", "Press Back on the learning overlay"); command("back");
        await(() -> gate() == null, 5000, "Back exits viewing and removes the overlay"); settle(1200);
        check(repo.currentSession().id.equals(sessionId), "Back preserves unfinished learning");
        phase("REENTER", "Return to the video and play"); command("reentered");
        await(() -> gate() != null, 15000, "returning to playback cannot bypass zero balance");
        phase("HOME", "Press Home while learning"); command("home");
        await(() -> gate() == null, 5000, "Home switches away and removes the overlay"); settle(2300);
        check(gate() == null, "cancelled preparation never reopens learning after Home");
        check(repo.currentSession().id.equals(sessionId), "Home preserves unfinished learning");
        phase("REENTER_AGAIN", "Return to playback for system rebind"); command("reentered");
        await(() -> gate() != null, 15000, "gate returns after Home");
        PlaybackAccessService old = PlaybackAccessService.instance;
        phase("REBIND", "Disconnect and re-enable the English accessibility service"); command("rebound");
        await(() -> PlaybackAccessService.instance != null && PlaybackAccessService.instance != old && gate() != null, 15000, "actual system unbind/rebind recreates one gate");
        check(repo.currentSession().id.equals(sessionId) && repo.snapshot().balanceMs == 0, "system rebind retains task and balance");
        check(repo.snapshot().todayRounds == 1, "lifecycle events never issue duplicate rewards");
        Session homeRound = repo.currentSession();
        while ((task = repo.currentTask(homeRound.id)) != null) {
            repo.submitAnswer(homeRound.id, task.id, task.correct);
        }
        repo.completeAndGrant(homeRound.id);
        main(() -> {
            try { ((LessonScreen) studyScreen.get(PlaybackAccessService.instance)).resume(); }
            catch (IllegalAccessException error) { throw new IllegalStateException(error); }
        });
        android.app.Instrumentation.ActivityMonitor homeMonitor = instrument.addMonitor(MainActivity.class.getName(), null, false);
        try {
            phase("RESULT_HOME", "Select the real completion-page Learning Home button"); command("result_home");
            android.app.Activity home = instrument.waitForMonitorWithTimeout(homeMonitor, 5000);
            check(home != null && gate() == null, "learning-home action closes the gate and opens the app");
            main(() -> check(home.getWindow().getDecorView().findViewWithTag("home:watch") != null,
                    "completion opens learning home rather than an old question page"));
        } finally { instrument.removeMonitor(homeMonitor); }
        phase("DONE", "All monitor assertions passed");
    }
    private View warningView() {
        final View[] result = new View[1];
        Runnable read = () -> {
            try {
                PlaybackAccessService service = PlaybackAccessService.instance;
                if (service == null) return;
                Object overlay = field(PlaybackAccessService.class, "transitionOverlay").get(service);
                if (overlay != null) result[0] = (View) field(PlaybackTransitionOverlay.class, "warning").get(overlay);
            } catch (Exception error) { throw new IllegalStateException(error); }
        };
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) read.run();
        else main(read);
        return result[0];
    }
    private void checkIntroductions(String entry) {
        Session round = repo.currentSession();
        int answered = repo.snapshot().totalAnswered;
        check(repo.pendingIntroductions(round.id).size() == 2, entry + " round starts with two new words");
        for (int remaining = 2; remaining > 0; remaining--) {
            await(() -> focused("study:intro-next"), 5000, entry + " gate focuses the card action");
            phase(entry + (remaining == 2 ? "_FIRST_CARD" : "_LAST_CARD"), "Confirm the visible card using the real D-pad");
            command("intro_next");
            int count = remaining - 1;
            await(() -> repo.pendingIntroductions(round.id).size() == count, 3000, entry + " selected card was saved");
            settle(250);
        }
        check(repo.snapshot().totalAnswered == answered, entry + " confirming cards does not submit an answer");
    }

    private void checkAnswerNavigation(String entry) {
        await(() -> focused("study:option:0"), 5000, entry + " gate initially focuses the first answer");
        int answered = repo.snapshot().totalAnswered;
        main(() -> {
            try {
                LearningGateActivity host = (LearningGateActivity) field(PlaybackAccessService.class, "gateActivity").get(PlaybackAccessService.instance);
                check(host != null && host.hasWindowFocus(), entry + " gate is hosted by a focused activity");
                check(host.getWindow().getAttributes().type <= android.view.WindowManager.LayoutParams.LAST_APPLICATION_WINDOW,
                        entry + " learning window stays below native system volume UI");
            } catch (Exception error) { throw new IllegalStateException(error); }
        });
        phase(entry + "_DOWN", "Move to the second answer with a real D-pad key"); command("down");
        await(() -> focused("study:option:1"), 3000, entry + " Down selects the second answer");
        phase(entry + "_UP", "Move back to the first answer with a real D-pad key"); command("up");
        await(() -> focused("study:option:0"), 3000, entry + " Up selects the first answer");
        check(repo.snapshot().totalAnswered == answered, entry + " navigation does not submit an answer");
        int originalVolume = audio().getStreamVolume(AudioManager.STREAM_MUSIC);
        boolean originalMute = audio().isStreamMute(AudioManager.STREAM_MUSIC);
        try {
            phase(entry + "_VOLUME", "Adjust volume through the actual system input path"); command("volume");
            View currentGate = gate();
            main(() -> check(currentGate.findViewWithTag("study:volume") == null, entry + " gate adds no custom volume indicator"));
            check(focused("study:option:0"), entry + " system volume key retains answer focus");
            check(repo.snapshot().totalAnswered == answered, entry + " system volume key never submits answers");
        } finally {
            audio().setStreamVolume(AudioManager.STREAM_MUSIC, originalVolume, 0);
            audio().adjustStreamVolume(AudioManager.STREAM_MUSIC,
                    originalMute ? AudioManager.ADJUST_MUTE : AudioManager.ADJUST_UNMUTE, 0);
        }
    }
    private boolean focused(String tag) {
        final boolean[] result = new boolean[1];
        View overlay = gate();
        main(() -> {
            View selected = overlay == null ? null : overlay.findFocus();
            result[0] = selected != null && selected.hasWindowFocus() && tag.equals(selected.getTag());
        });
        return result[0];
    }
    private void command(String expected) {
        await(() -> expected.equals(commands.poll()), 45000, "driver command " + expected);
    }
    private void phase(String event, String detail) {
        Bundle b = new Bundle(); b.putString("stream", "MONITOR_" + event + ": " + detail + "\n"); instrument.sendStatus(1, b);
    }
    private View gate() {
        final View[] result = new View[1]; main(() -> {
            PlaybackAccessService s = PlaybackAccessService.instance;
            try { if (s != null && serviceRepo.get(s) == repo) result[0] = (View) serviceGate.get(s); }
            catch (IllegalAccessException e) { throw new IllegalStateException(e); }
        }); return result[0];
    }
    private long samples() {
        final long[] result = new long[1]; main(() -> {
            try { result[0] = sampleCount.getLong(PlaybackAccessService.instance); }
            catch (IllegalAccessException e) { throw new IllegalStateException(e); }
        }); return result[0];
    }
    private boolean interactive() { return ((PowerManager) context.getSystemService(Context.POWER_SERVICE)).isInteractive(); }
    private AudioManager audio() { return (AudioManager) context.getSystemService(Context.AUDIO_SERVICE); }
    private void main(Runnable r) {
        final Throwable[] failure = new Throwable[1];
        instrument.runOnMainSync(() -> { try { r.run(); } catch (Throwable error) { failure[0] = error; } });
        if (failure[0] != null) throw new AssertionError("Monitor check failed on the main thread", failure[0]);
    }
    private void settle(int ms) { SystemClock.sleep(ms); main(() -> { }); }
    private void check(boolean value, String message) { assertions++; if (!value) throw new AssertionError(message); }
    private void await(BooleanSupplier predicate, long timeout, String message) {
        long end = SystemClock.elapsedRealtime() + timeout;
        while (!predicate.getAsBoolean()) {
            if (SystemClock.elapsedRealtime() > end) {
                java.io.StringWriter details = new java.io.StringWriter();
                main(() -> { if (PlaybackAccessService.instance != null) PlaybackAccessService.instance.dump(null, new java.io.PrintWriter(details), new String[0]); });
                throw new AssertionError(message + "\n" + details);
            }
            settle(100);
        }
        assertions++;
    }
    private static Field field(Class<?> type, String name) throws Exception { Field f = type.getDeclaredField(name); f.setAccessible(true); return f; }
    private void close() throws Exception {
        if (registered) context.unregisterReceiver(receiver);
        new File(context.getExternalCacheDir(), "monitor-focus.png").delete();
        if (installed) main(() -> {
            PlaybackAccessService s = PlaybackAccessService.instance;
            try {
                if (s != null && serviceRepo.get(s) == repo) { s.onUnbind(new Intent()); serviceRepo.set(s, null); }
            } catch (IllegalAccessException e) { throw new IllegalStateException(e); }
            synchronized (LearningRepository.class) { try { singleton.set(null, original); } catch (IllegalAccessException e) { throw new IllegalStateException(e); } }
        });
        if (repo != null) repo.closeForTests();
        context.deleteDatabase(database); context.getSharedPreferences(preferences, 0).edit().clear().commit();
    }
}
