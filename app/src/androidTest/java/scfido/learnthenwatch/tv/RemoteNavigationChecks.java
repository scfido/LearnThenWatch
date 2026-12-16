package scfido.learnthenwatch.tv;

import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.ColorDrawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityEvent;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.InputStreamReader;
import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.zip.ZipFile;
import scfido.learnthenwatch.tv.ScreenHistory.Screen;
import static scfido.learnthenwatch.tv.LearningState.*;

/** Real D-pad/confirm/back events, isolated from the child's preferences and database. */
final class RemoteNavigationChecks {
    private final Instrumentation instrument;
    private final Context context;
    private MainActivity activity;
    private LearningRepository repository;
    private Object originalSingleton;
    private Field singleton;
    private int assertions;
    private String reportedPage = "";
    private final String database = "instrumentation-remote.db", preferences = "instrumentation-remote-settings";
    private RemoteNavigationChecks(Instrumentation i, Context c) { instrument = i; context = c; }
    static int run(Instrumentation i, Context c) throws Exception {
        RemoteNavigationChecks checks = new RemoteNavigationChecks(i, c);
        try { checks.run(false); return checks.assertions; } finally { checks.close(); }
    }
    static int runAppearance(Instrumentation i, Context c) throws Exception {
        RemoteNavigationChecks checks = new RemoteNavigationChecks(i, c);
        try { checks.run(true); return checks.assertions; } finally { checks.close(); }
    }
    private static final class SyntheticLetters extends LetterRecording {
        final StringBuilder prompts = new StringBuilder();
        final Listener listener;
        final char silentLetter;
        int starts;

        SyntheticLetters(Listener listener, char silentLetter) {
            super(listener);
            this.listener = listener;
            this.silentLetter = silentLetter;
        }
        @Override void start() { starts++; listener.ready(); }
        @Override void beginWindow(String label, int seconds) {
            super.beginWindow(label, seconds);
            prompts.append(label);
        }
        @Override Clip endWindow() {
            Clip clip = super.endWindow();
            if (clip == null) return null;
            clip.size = clip.samples.length;
            if (!clip.label.isEmpty() && clip.label.charAt(0) != silentLetter) {
                for (int i = RATE; i < RATE + RATE / 4; i++)
                    clip.samples[i] = (short) (((i / 16) % 2 == 0 ? 1 : -1) * (1000 + clip.label.charAt(0)));
            }
            return clip;
        }
    }

    private void awaitUi(BooleanSupplier condition, long timeout, String message) {
        long end = SystemClock.elapsedRealtime() + timeout;
        boolean[] reached = {false};
        do {
            main(() -> reached[0] = condition.getAsBoolean());
            if (reached[0]) break;
            SystemClock.sleep(60);
        } while (SystemClock.elapsedRealtime() < end);
        check(reached[0], message);
    }

    private void checkAssistantInterruptions(LetterCollectionScreen screen, TextView record) {
        // Exercise the real focus and timer callbacks without sending global Back to the TV.
        AtomicInteger probes = new AtomicInteger(), backs = new AtomicInteger();
        XiaomiVoiceAssistant assistant = new XiaomiVoiceAssistant(new Handler(Looper.getMainLooper()),
                windowId -> probes.incrementAndGet() > 1, () -> { backs.incrementAndGet(); return true; });
        SyntheticLetters mic = new SyntheticLetters(screen, 'B');
        main(() -> screen.beginSession(mic, assistant));
        awaitUi(() -> mic.prompts.toString().equals("A"), 6000, "first cue opens after countdown");
        main(() -> {
            screen.windowFocusChanged(false);
            screen.windowFocusChanged(false);
        });
        awaitUi(() -> backs.get() == 1, 1800, "one Back after the assistant window becomes available");
        settle(450);
        check(backs.get() == 1, "same overlay gets only one Back");
        main(() -> screen.windowFocusChanged(true));
        awaitUi(() -> mic.prompts.toString().equals("AA"), 5500, "focus return repeats the interrupted letter");
        main(() -> {
            screen.pause();
            screen.windowFocusChanged(false);
        });
        awaitUi(() -> backs.get() == 2, 1800, "a second assistant overlay can be dismissed in the same round");
        main(() -> {
            check(screen.resumeSystemDialog(), "verified assistant return resumes collection");
            screen.windowFocusChanged(true);
        });
        awaitUi(() -> mic.prompts.toString().equals("AAA"), 5500, "second interruption still resumes at A");
        main(() -> {
            screen.windowFocusChanged(false);
            record.performClick();
        });
        settle(600);
        check(backs.get() == 2 && !mic.isListening(), "pause cancels pending dismissals and releases the microphone");

        XiaomiVoiceAssistant unrelated = new XiaomiVoiceAssistant(new Handler(Looper.getMainLooper()),
                windowId -> false, () -> { backs.incrementAndGet(); return true; });
        SyntheticLetters next = new SyntheticLetters(screen, 'B');
        main(() -> {
            screen.beginSession(next, unrelated);
            screen.windowFocusChanged(false);
        });
        settle(1500);
        check(backs.get() == 2, "unrelated windows never receive Back");
        main(unrelated::disconnected);
        check(!next.isListening(), "service disconnection stops capture");

        SyntheticLetters eventOnly = new SyntheticLetters(screen, 'B');
        main(() -> {
            screen.beginSession(eventOnly, assistant);
            AccessibilityEvent event = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED);
            event.setPackageName("com.xiaomi.voicecontrol");
            assistant.onWindowStateChanged(event);
            assistant.onWindowStateChanged(event);
            event.recycle();
        });
        awaitUi(() -> backs.get() == 3, 1800, "an accessibility event alone can dismiss the verified assistant");
        main(() -> record.performClick());
    }

    private void checkTimedCollection() throws Exception {
        Path temporary = Files.createTempDirectory(context.getCacheDir().toPath(), "qa-letter-");
        LetterSampleStore samples = new LetterSampleStore(temporary);
        Path output = Files.createTempFile(LetterCollectionScreen.exportDirectory(context), "qa-letter-round-", ".zip");
        LinearLayout parent = (LinearLayout) field(activity, "content");
        View[] original = new View[parent.getChildCount()];
        LinearLayout[] form = new LinearLayout[1];
        LetterCollectionScreen[] screen = new LetterCollectionScreen[1];
        SyntheticLetters[] mic = new SyntheticLetters[1];
        TextView[] prompt = new TextView[1], record = new TextView[1];
        try {
            // Use the real screen and elapsed time, with a private fixture directory and synthetic microphone.
            main(() -> {
                for (int i = 0; i < original.length; i++) original[i] = parent.getChildAt(i);
                parent.removeAllViews();
                form[0] = parent;
                screen[0] = new LetterCollectionScreen(activity, (TvUiTheme) field(activity, "theme"), parent, samples);
                parent.findViewWithTag("voice:record").requestFocus();
                prompt[0] = form[0].findViewWithTag("voice:prompt");
                record[0] = form[0].findViewWithTag("voice:record");
            });
            awaitUi(() -> form[0].findViewWithTag("voice:mode").isEnabled(), 4000, "collection progress loaded");
            main(() -> {
                check(record[0].getText().toString().contains("连读 5 组"), "light collection is the default");
                form[0].findViewWithTag("voice:mode").performClick();
            });
            settle(150);
            key(KeyEvent.KEYCODE_DPAD_UP);
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            checkAssistantInterruptions(screen[0], record[0]);
            main(() -> {
                mic[0] = new SyntheticLetters(screen[0], 'B');
                screen[0].beginSession(mic[0], null);
                check(((TextView) form[0].findViewWithTag("voice:phase")).getText().toString().contains("准备读"), "starts with preparation before capturing");
            });
            awaitUi(() -> mic[0].prompts.toString().equals("A"), 6000, "first cue opens after countdown");
            main(() -> record[0].performClick());
            settle(3200);
            check(samples.counts()[0] == 0 && mic[0].prompts.toString().equals("A"), "pause discards the partial slot and cancels its timer");
            main(() -> {
                mic[0] = new SyntheticLetters(screen[0], 'B');
                screen[0].beginSession(mic[0], null);
            });
            awaitUi(() -> mic[0].prompts.toString().equals("ABC"), 15000, "A, silent B and C appear without additional keys");
            main(() -> {
                TextView progress = form[0].findViewWithTag("voice:progress");
                check(progress.getText().toString().contains("B 未收到声音"), "the next cue reports a silent microphone immediately");
            });
            save("letter-collection-running");
            awaitUi(() -> record[0].getText().toString().contains("补录"), 90000, "round stops automatically with a missing-letter action");
            check(mic[0].starts == 1 && mic[0].prompts.toString().equals(LetterSampleStore.ALPHABET),
                    "one microphone session presents all 26 cues in order");
            int[] counts = samples.counts();
            for (int i = 0; i < counts.length; i++) check(counts[i] == (i == 1 ? 0 : 1), "saved count for letter " + i);
            main(() -> {
                mic[0] = new SyntheticLetters(screen[0], ' ');
                screen[0].beginSession(mic[0], null);
            });
            awaitUi(() -> record[0].getText().toString().equals("再录一轮"), 10000, "one-click catch-up finishes after B only");
            check(mic[0].prompts.toString().equals("B"), "only missing B was prompted again");
            check(samples.export(output) == 26, "exports one recording per letter to shared media");
            try (ZipFile zip = new ZipFile(output.toFile())) {
                byte[] manifest;
                try (java.io.InputStream in = zip.getInputStream(zip.getEntry("manifest.tsv"))) {
                    manifest = readEntry(in);
                }
                String[] rows = new String(manifest, java.nio.charset.StandardCharsets.UTF_8).trim().split("\n");
                check(rows.length == 27, "manifest has a header and 26 labelled samples");
                for (int i = 1; i < rows.length; i++) {
                    char label = LetterSampleStore.ALPHABET.charAt(i - 1);
                    String[] fields = rows[i].split("\t");
                    check(fields[1].equals(String.valueOf(label)) && fields[0].startsWith(label + "/"), "prompt label in manifest");
                    try (java.io.InputStream in = zip.getInputStream(zip.getEntry(fields[0]))) {
                        byte[] wav = readEntry(in);
                        int sample = java.nio.ByteBuffer.wrap(wav).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                                .getShort(44 + LetterRecording.RATE * 2);
                        check(wav.length == 44 + LetterRecording.RATE * 3 * 2 && sample == 1000 + label, "correct cue audio under " + label);
                    }
                }
            }
            checkSpellingCollection(screen[0], form[0], samples, output);
            checkLightCollection(screen[0], form[0], samples);
        } finally {
            main(() -> {
                if (screen[0] != null) screen[0].close();
                parent.removeAllViews();
                for (View view : original) parent.addView(view);
                parent.findViewWithTag("voice:record").requestFocus();
            });
            samples.clear(output);
            for (char letter : LetterSampleStore.ALPHABET.toCharArray()) Files.deleteIfExists(temporary.resolve(String.valueOf(letter)));
            Files.deleteIfExists(temporary.resolve("ctc"));
            Files.deleteIfExists(temporary);
        }
    }

    private void checkLightCollection(LetterCollectionScreen screen, LinearLayout form, LetterSampleStore store) throws Exception {
        TextView record = form.findViewWithTag("voice:record");
        TextView prompt = form.findViewWithTag("voice:prompt");
        main(() -> form.findViewWithTag("voice:mode").performClick());
        settle(150);
        for (int i = SpellingPlan.Type.NOISE.ordinal(); i > SpellingPlan.Type.LIGHT.ordinal(); i--) key(KeyEvent.KEYCODE_DPAD_UP);
        key(KeyEvent.KEYCODE_DPAD_CENTER);
        SyntheticLetters mic = new SyntheticLetters(screen, 'B');
        main(() -> {
            check(record.getText().toString().contains("34 秒"), "light run previews time including preparation");
            screen.beginSession(mic, null);
        });
        awaitUi(() -> mic.prompts.toString().equals("AHKMRBNXYQ"), 13000, "second group starts without another key");
        main(() -> check(prompt.getText().toString().contains("B N X Y Q") &&
                !form.findViewWithTag("voice:mode").isEnabled(), "whole cue remains visible during a hold"));
        save("letter-light-running");
        awaitUi(() -> record.getText().toString().contains("确认保存这 4 组"), 32000, "one silent group excluded");
        check(mic.starts == 1 && !mic.isListening() && mic.prompts.toString().equals("AHKMRBNXYQCGWJTDUZLFEPIVOS"),
                "one microphone start, five distinct windows, automatic stop");
        check(store.progress().count(1, SpellingPlan.Type.LIGHT) == 0, "batch awaits parent confirmation");
        save("letter-light-review");
        key(KeyEvent.KEYCODE_DPAD_LEFT);
        checkFocus("voice:row:0");
        key(KeyEvent.KEYCODE_DPAD_CENTER);
        main(() -> check(field(screen, "player") != null, "OK plays the selected draft"));
        key(KeyEvent.KEYCODE_DPAD_DOWN);
        checkFocus("voice:row:1");
        main(() -> check(field(screen, "player") == null, "moving to another group stops playback"));
        key(KeyEvent.KEYCODE_DPAD_RIGHT);
        checkFocus("voice:record");
        main(() -> {
            check(prompt.getText().toString().contains("B N X Y Q") && form.findViewWithTag("voice:redo").isEnabled()
                    && !form.findViewWithTag("voice:replay").isEnabled(), "missing second group can be redone");
            record.performClick();
        });
        awaitUi(() -> record.getText().toString().contains("补录 1 组"), 5000, "one confirmation saves all usable groups");
        check(store.progress().count(1, SpellingPlan.Type.LIGHT) == 4, "four separate light samples committed");
        SyntheticLetters retry = new SyntheticLetters(screen, ' ');
        main(() -> screen.beginSession(retry, null));
        awaitUi(() -> record.getText().toString().contains("确认保存"), 13000, "only one catch-up window");
        check(retry.prompts.toString().equals("BNXYQ"), "catch-up excludes earlier good groups and next round");
        main(record::performClick);
        awaitUi(() -> prompt.getText().toString().contains("T P C V Y"), 4000, "next hold starts at the next set");
        save("letter-collection");
        key(KeyEvent.KEYCODE_DPAD_LEFT);
        key(KeyEvent.KEYCODE_DPAD_UP);
        checkFocus("voice:page");
        key(KeyEvent.KEYCODE_DPAD_LEFT);
        key(KeyEvent.KEYCODE_DPAD_CENTER);
        main(() -> check(prompt.getText().toString().contains("A H K M R"), "previous page shows saved prompts"));
        main(() -> form.findViewWithTag("voice:row:0").requestFocus());
        key(KeyEvent.KEYCODE_DPAD_DOWN);
        key(KeyEvent.KEYCODE_DPAD_CENTER);
        awaitUi(() -> field(screen, "player") != null, 2500, "saved WAV played on TV");
        save("letter-saved");
        key(KeyEvent.KEYCODE_DPAD_CENTER);
        main(() -> check(field(screen, "player") == null, "OK stops playback"));
        key(KeyEvent.KEYCODE_DPAD_RIGHT);
        key(KeyEvent.KEYCODE_DPAD_DOWN);
        checkFocus("voice:redo");
        SyntheticLetters retake = new SyntheticLetters(screen, ' ');
        main(() -> screen.beginSession(retake, null));
        awaitUi(() -> retake.prompts.toString().equals("BNXYQ"), 5500, "retake uses only the selected saved group");
        main(record::performClick);
        main(() -> check(record.getText().toString().contains("确认替换"), "replacement requires explicit approval"));
        LetterSampleStore.Take original = store.library().takes(1, SpellingPlan.Type.LIGHT, 1).get(0);
        check(store.read(original).size == 6 * LetterRecording.RATE, "old recording is intact before confirmation");
        main(record::performClick);
        awaitUi(() -> record.getText().toString().contains("回听本组"), 4000, "retake remains selected after saving");
        check(store.library().takes(1, SpellingPlan.Type.LIGHT, 1).size() == 1
                && store.read(store.library().takes(1, SpellingPlan.Type.LIGHT, 1).get(0)).size == 10 * LetterRecording.RATE,
                "saving a retake replaces only the original WAV");
        key(KeyEvent.KEYCODE_DPAD_DOWN);
        checkFocus("voice:redo");
        key(KeyEvent.KEYCODE_DPAD_RIGHT);
        checkFocus("voice:multiple");
        key(KeyEvent.KEYCODE_DPAD_CENTER);
        awaitUi(() -> prompt.getText().toString().contains("B N X Y Q") && field(screen, "player") != null,
                9500, "continuous playback advances from the first saved group to the second");
        key(KeyEvent.KEYCODE_DPAD_CENTER);
        checkFocus("voice:multiple");
        key(KeyEvent.KEYCODE_DPAD_RIGHT);
        checkFocus("voice:skip");
        key(KeyEvent.KEYCODE_DPAD_CENTER);
        settle(200);
        key(KeyEvent.KEYCODE_DPAD_CENTER);
        check(store.progress().count(1, SpellingPlan.Type.LIGHT) == 5, "delete defaults to cancel");
        main(() -> form.findViewWithTag("voice:skip").performClick());
        settle(200);
        main(() -> ((android.app.AlertDialog) field(screen, "dialog")).getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick());
        awaitUi(() -> record.getText().toString().contains("补录 1 组"), 4000, "deleting one group restores its gap");
        main(() -> check(!form.findViewWithTag("voice:redo").isShown(), "one gap only has one recording action"));
        check(store.progress().first(1, SpellingPlan.Type.LIGHT).number == 1 &&
                store.progress().count(1, SpellingPlan.Type.LIGHT) == 4, "only the selected saved group was removed");
        main(() -> ((TvUiTheme) field(activity, "theme")).refresh(ThemeMode.LIGHT, form));
        settle(200);
        save("letter-gap-light");
        main(() -> ((TvUiTheme) field(activity, "theme")).refresh(ThemeMode.DARK, form));
    }

    private void checkSpellingCollection(LetterCollectionScreen screen, LinearLayout form,
                                         LetterSampleStore store, Path zipPath) throws Exception {
        TextView record = form.findViewWithTag("voice:record");
        TextView prompt = form.findViewWithTag("voice:prompt");
        TextView progress = form.findViewWithTag("voice:progress");
        View skip = form.findViewWithTag("voice:skip");
        View mode = form.findViewWithTag("voice:mode");
        main(mode::performClick);
        settle(150);
        for (int i = 0; i <= SpellingPlan.Type.WORD.ordinal(); i++) key(KeyEvent.KEYCODE_DPAD_DOWN);
        key(KeyEvent.KEYCODE_DPAD_CENTER);
        main(() -> {
            check(record.hasFocus() && prompt.getText().toString().contains("A P P L E"), "word task starts at APPLE");
        });
        key(KeyEvent.KEYCODE_DPAD_LEFT);
        key(KeyEvent.KEYCODE_DPAD_DOWN);
        key(KeyEvent.KEYCODE_DPAD_RIGHT);
        main(() -> {
            check(prompt.getText().toString().contains("B O O K"), "skip changes the prompt without a save");
        });
        SyntheticLetters silent = new SyntheticLetters(screen, 'B');
        main(() -> screen.beginSession(silent, null));
        awaitUi(() -> silent.prompts.toString().equals("BOOK"), 6000, "one BOOK window");
        main(() -> {
            record.performClick();
            check(!silent.isListening() && !form.findViewWithTag("voice:redo").isEnabled(),
                    "silent word is rejected without advancing");
        });
        SyntheticLetters voice = new SyntheticLetters(screen, ' ');
        main(() -> screen.beginSession(voice, null));
        awaitUi(() -> voice.prompts.toString().equals("BOOK"), 6000, "retry keeps both O letters");
        main(() -> {
            record.performClick();
            check(!voice.isListening() && record.getText().toString().contains("确认保存"), "review stops the mic");
            check(form.findViewWithTag("voice:replay").isEnabled() && form.findViewWithTag("voice:redo").isEnabled()
                    && !mode.isEnabled(), "review allows replay and redo without relabelling");
        });
        check(store.progress().total() == 0, "skipping and reviewing create no files");
        save("letter-spelling-review");
        main(record::performClick);
        awaitUi(() -> progress.getText().toString().contains("已保存 1/100") && mode.isEnabled(),
                3000, "explicit confirmation commits one full sequence");
        check(store.progress().first(1, SpellingPlan.Type.WORD).number == 0, "skipped APPLE still needs a take");
        check(store.export(zipPath) == 27, "mixed export contains all earlier A–Z takes");
        try (ZipFile zip = new ZipFile(zipPath.toFile());
             java.io.InputStream in = zip.getInputStream(zip.getEntry("training.tsv"))) {
            String table = new String(readEntry(in), java.nio.charset.StandardCharsets.UTF_8);
            check(table.contains("\tBOOK\ts01\t") && table.contains("\tword\t2\t8000\n"),
                    "one eight-second recording preserves repeated letters and task number");
        }
        View speaker = form.findViewWithTag("voice:speaker");
        main(speaker::performClick);
        settle(150);
        key(KeyEvent.KEYCODE_DPAD_DOWN);
        key(KeyEvent.KEYCODE_DPAD_CENTER);
        main(() -> check(progress.getText().toString().contains("孩子 2")
                        && progress.getText().toString().contains("已保存 0/100"),
                "switching speakers starts independent progress"));
        main(speaker::performClick);
        settle(150);
        key(KeyEvent.KEYCODE_DPAD_UP);
        key(KeyEvent.KEYCODE_DPAD_CENTER);
        main(() -> check(progress.getText().toString().contains("已保存 1/100")
                        && prompt.getText().toString().contains("A P P L E"),
                "returning to the first speaker restores the earliest gap"));
        main(mode::performClick);
        settle(150);
        key(KeyEvent.KEYCODE_DPAD_DOWN);
        key(KeyEvent.KEYCODE_DPAD_CENTER);
        SyntheticLetters noise = new SyntheticLetters(screen, ' ');
        main(() -> screen.beginSession(noise, null));
        awaitUi(() -> record.getText().toString().contains("确认保存"), 10000,
                "noise timer ends automatically and silent PCM can be reviewed");
        main(skip::performClick);
        check(store.progress().total() == 1, "discarding a reviewed take leaves committed progress intact");
    }

    private static byte[] readEntry(java.io.InputStream in) throws java.io.IOException {
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int size;
        while ((size = in.read(buffer)) != -1) bytes.write(buffer, 0, size);
        return bytes.toByteArray();
    }

    private void run(boolean appearanceOnly) throws Exception {
        if (PlaybackAccessService.instance != null) throw new IllegalStateException("Temporarily disable this app's service before isolated remote tests");
        context.deleteDatabase(database); context.getSharedPreferences(preferences, 0).edit().clear().commit();
        VocabularyCatalog full;
        try (InputStreamReader reader = new InputStreamReader(context.getAssets().open("curriculum.tsv"), "UTF-8")) { full = VocabularyCatalog.load(reader); }
        List<VocabularyCatalog.Item> items = new ArrayList<>(); items.addAll(full.stage("KET").subList(0, 65)); items.addAll(full.stage("PET").subList(0, 25));
        repository = new LearningRepository(context, new VocabularyCatalog(items), new LearningRepository.Clock() {
            public String day() { return "2031-01-01"; } public long now() { return 1924992000000L; }
        }, database, preferences);
        repository.setPin("2468"); ParentSettings settings = repository.settings(); settings.autoSpeak = false; settings.taskCount = 3; repository.saveSettings(settings);
        singleton = LearningRepository.class.getDeclaredField("singleton"); singleton.setAccessible(true);
        originalSingleton = singleton.get(null); singleton.set(null, repository);
        activity = (MainActivity) instrument.startActivitySync(new Intent(context, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        settle(250); checkPage("home"); checkFocus("home:learn"); noReturnButtons(); save("home");
        if (appearanceOnly) {
            menu("parent"); unlock(); checkPronunciationSettings(); checkAppearanceSettings();
            key(KeyEvent.KEYCODE_BACK); checkPage("home"); save("home-dark");
            menu("parent"); checkPage("pin"); save("pin-dark");
            return;
        }

        menu("map"); checkPage("map"); checkFocus("map:unit:0");
        key(KeyEvent.KEYCODE_DPAD_DOWN); key(KeyEvent.KEYCODE_DPAD_DOWN); key(KeyEvent.KEYCODE_DPAD_DOWN); checkFocus("map:unit:60");
        save("map");
        View card = focus(); check(card instanceof ViewGroup && countFocusableChildren((ViewGroup) card) == 0, "entire unit tile is one focus target");
        key(KeyEvent.KEYCODE_DPAD_CENTER); checkPage("unit"); check(route().index == 60, "confirm enters selected unit directly");
        key(KeyEvent.KEYCODE_DPAD_DOWN); key(KeyEvent.KEYCODE_DPAD_DOWN);
        String wordFocus = focusTag(); key(KeyEvent.KEYCODE_DPAD_CENTER); checkPage("word"); noReturnButtons();
        long played = audioGeneration(); key(KeyEvent.KEYCODE_DPAD_LEFT);
        check(audioGeneration() > played, "left key replays word card audio");
        played = audioGeneration(); key(KeyEvent.KEYCODE_DPAD_CENTER); check(audioGeneration() > played, "word card confirm also replays audio");
        save("word");
        key(KeyEvent.KEYCODE_BACK); checkPage("unit"); checkFocus(wordFocus);
        key(KeyEvent.KEYCODE_BACK); checkPage("map"); checkFocus("map:unit:60");
        check(route().scroll > 0, "map return retains a scrolled destination");
        key(KeyEvent.KEYCODE_DPAD_UP); key(KeyEvent.KEYCODE_DPAD_UP); key(KeyEvent.KEYCODE_DPAD_UP); settle(300);
        checkFocus("map:unit:0");
        check(((android.widget.ScrollView) field(activity, "scroll")).getScrollY() == 0, "first card restores entire page header");
        key(KeyEvent.KEYCODE_BACK); checkPage("home");

        // A normal answer selection keeps its focus when left is used to replay.
        key(KeyEvent.KEYCODE_DPAD_RIGHT); checkFocus("home:learn"); key(KeyEvent.KEYCODE_DPAD_CENTER); checkPage("study");
        checkFocus("study:intro-next");
        played = audioGeneration(); key(KeyEvent.KEYCODE_DPAD_LEFT);
        check(audioGeneration() > played, "left replays the introduction"); checkFocus("study:intro-next");
        check(repository.snapshot().totalAnswered == 0 && repository.history().get(0).newCount == 0,
                "replaying an introduction does not confirm or answer");
        key(KeyEvent.KEYCODE_DPAD_CENTER); checkFocus("study:intro-next");
        key(KeyEvent.KEYCODE_BACK); checkPage("home"); checkFocus("home:learn");
        key(KeyEvent.KEYCODE_DPAD_CENTER); checkPage("study"); checkFocus("study:intro-next");
        check(repository.pendingIntroductions(repository.currentSession().id).size() == 1,
                "Back and reenter keep the confirmed card");
        key(KeyEvent.KEYCODE_DPAD_CENTER);
        long answerFocusDeadline = SystemClock.uptimeMillis() + 2000;
        while (!"study:option:0".equals(focusTag()) && SystemClock.uptimeMillis() < answerFocusDeadline) settle(40);
        checkFocus("study:option:0");
        key(KeyEvent.KEYCODE_DPAD_DOWN); checkFocus("study:option:1");
        String taskId = repository.currentTask(repository.currentSession().id).id; int before = repository.snapshot().totalAnswered;
        played = audioGeneration(); key(KeyEvent.KEYCODE_DPAD_LEFT);
        check(audioGeneration() > played, "left key replays directly from an answer"); checkFocus("study:option:1");
        check(repository.snapshot().totalAnswered == before && repository.currentTask(repository.currentSession().id).id.equals(taskId), "replay never changes answer or task");
        key(KeyEvent.KEYCODE_DPAD_DOWN); checkFocus("study:option:2"); key(KeyEvent.KEYCODE_DPAD_DOWN); checkFocus("study:unknown");
        key(KeyEvent.KEYCODE_DPAD_UP); checkFocus("study:option:2");
        Task mainTask = repository.currentTask(repository.currentSession().id);
        for (int n = 2; n > mainTask.correct; n--) key(KeyEvent.KEYCODE_DPAD_UP);
        key(KeyEvent.KEYCODE_DPAD_CENTER);
        long replayDeadline = SystemClock.uptimeMillis() + 15000;
        while (((Task) field(field(activity, "study"), "active")).id.equals(mainTask.id)
                && SystemClock.uptimeMillis() < replayDeadline) settle(50);
        Task listening = repository.currentTask(repository.currentSession().id);
        check("LISTEN".equals(listening.type), "correct answer automatically reaches listening");
        for (int n = 0; n < 24 && !enabled("study:option:0"); n++) settle(100);
        if (enabled("study:option:0")) {
            key(KeyEvent.KEYCODE_DPAD_DOWN); checkFocus("study:option:1");
            ParentSettings silent = repository.settings(); int savedVolume = silent.volume; silent.volume = 0; repository.saveSettings(silent);
            key(KeyEvent.KEYCODE_DPAD_LEFT); settle(180); checkFocus("study:option:1");
            check(repository.snapshot().totalAnswered == before + 1, "failed replay after listening never submits an answer or steals focus");
            silent.volume = savedVolume; repository.saveSettings(silent);
            int unknownBefore = repository.snapshot().totalAnswered;
            key(KeyEvent.KEYCODE_DPAD_RIGHT);
            check(repository.snapshot().totalAnswered == unknownBefore + 1, "right without confirming records unknown");
            check(repository.snapshot().firstCorrect == before + 1, "unknown does not count as an independent correct answer");
            check(enabled("study:advance"), "unknown displays explanation before next task");
            key(KeyEvent.KEYCODE_DPAD_RIGHT); settle(300);
        }
        key(KeyEvent.KEYCODE_BACK); checkPage("home"); checkFocus("home:learn");

        seedLearning(); menu("records"); checkFocus("records:review"); save("records"); key(KeyEvent.KEYCODE_DPAD_CENTER); checkPage("review");
        String reviewFocus = focusTag(); key(KeyEvent.KEYCODE_DPAD_CENTER); checkPage("word");
        key(KeyEvent.KEYCODE_BACK); checkPage("review"); checkFocus(reviewFocus);
        key(KeyEvent.KEYCODE_BACK); checkPage("records"); checkFocus("records:review");
        key(KeyEvent.KEYCODE_BACK); checkPage("home");

        menu("parent"); checkPage("pin"); noReturnButtons(); key(KeyEvent.KEYCODE_BACK); checkPage("home"); checkFocus("nav:parent");
        key(KeyEvent.KEYCODE_DPAD_CENTER); unlock(); checkPage("parent"); checkFocus("parent:enabled");
        key(KeyEvent.KEYCODE_DPAD_CENTER); checkFocus("parent:enabled");
        check(repository.isViewingPaused(), "confirmation temporarily pauses viewing control");
        save("parent-viewing-paused");
        key(KeyEvent.KEYCODE_DPAD_CENTER); checkFocus("parent:enabled");
        check(!repository.isViewingPaused(), "confirmation resumes viewing control early");
        save("parent-viewing-active");
        int tasksBefore = repository.settings().taskCount;
        key(KeyEvent.KEYCODE_DPAD_DOWN); key(KeyEvent.KEYCODE_DPAD_CENTER);
        checkPage("parent"); checkFocus("parent:tasks");
        check(repository.settings().taskCount != tasksBefore, "confirm changes the whole setting row and preserves focus");
        save("parent");
        seek("parent:unit", KeyEvent.KEYCODE_DPAD_DOWN); key(KeyEvent.KEYCODE_DPAD_CENTER); checkPage("unitpicker");
        key(KeyEvent.KEYCODE_DPAD_DOWN); checkFocus("unitpicker:1"); key(KeyEvent.KEYCODE_DPAD_CENTER);
        checkPage("parent"); checkFocus("parent:unit"); check(repository.settings().currentUnit == 1, "unit selection returns to setting and applies chosen unit");
        key(KeyEvent.KEYCODE_DPAD_CENTER); key(KeyEvent.KEYCODE_BACK); checkPage("parent"); checkFocus("parent:unit");

        checkPronunciationSettings();
        checkAppearanceSettings();

        seek("parent:monitor", KeyEvent.KEYCODE_DPAD_DOWN); key(KeyEvent.KEYCODE_DPAD_CENTER); checkPage("monitor");
        checkFocus("monitor:system"); noReturnButtons();
        PlaybackAccessStatus monitor = PlaybackAccessService.monitorStatus(context, repository);
        check(((TextView) activity.getWindow().getDecorView().findViewWithTag("monitor:status")).getText().toString().equals(monitor.message), "monitor page uses shared live status");
        save("monitor"); key(KeyEvent.KEYCODE_BACK); checkPage("parent"); checkFocus("parent:monitor");

        seek("parent:voice", KeyEvent.KEYCODE_DPAD_UP); key(KeyEvent.KEYCODE_DPAD_CENTER);
        checkPage("voice"); checkFocus("voice:record"); noReturnButtons();
        awaitUi(() -> activity.getWindow().getDecorView().findViewWithTag("voice:mode").isEnabled(),
                6000, "recording library is ready");
        check(!enabled("voice:replay"), "the first gap has no replay action");
        if (XiaomiVoiceAssistant.isEnabled(context) && !PlaybackAccessService.isConnected()) {
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            TextView notice = activity.getWindow().getDecorView().findViewWithTag("voice:status");
            check(notice.getText().toString().contains("无障碍服务未连接")
                    && field(field(activity, "letterCollection"), "recording") == null,
                    "Xiaomi collection checks this build's service before requesting microphone access");
        }
        TextView prompt = activity.getWindow().getDecorView().findViewWithTag("voice:prompt");
        key(KeyEvent.KEYCODE_DPAD_UP);
        checkFocus("voice:mode");
        key(KeyEvent.KEYCODE_DPAD_CENTER);
        key(KeyEvent.KEYCODE_DPAD_UP);
        key(KeyEvent.KEYCODE_DPAD_CENTER);
        checkFocus("voice:record");
        String firstLetter = prompt.getText().toString();
        key(KeyEvent.KEYCODE_DPAD_LEFT);
        if (firstLetter.equals("Z")) {
            key(KeyEvent.KEYCODE_DPAD_UP);
            key(KeyEvent.KEYCODE_DPAD_LEFT);
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            key(KeyEvent.KEYCODE_DPAD_DOWN);
        } else key(firstLetter.equals("E") || firstLetter.equals("J") || firstLetter.equals("O")
                || firstLetter.equals("T") || firstLetter.equals("Y") ? KeyEvent.KEYCODE_DPAD_UP : KeyEvent.KEYCODE_DPAD_DOWN);
        key(KeyEvent.KEYCODE_DPAD_RIGHT);
        check(!prompt.getText().toString().equals(firstLetter), "remote chooses a starting letter");
        checkFocus("voice:record");
        checkTimedCollection();
        key(KeyEvent.KEYCODE_BACK); checkPage("parent"); checkFocus("parent:voice");

        seek("parent:sources", KeyEvent.KEYCODE_DPAD_DOWN); key(KeyEvent.KEYCODE_DPAD_CENTER); checkPage("sources");
        String sourceFocus = focusTag(); key(KeyEvent.KEYCODE_DPAD_CENTER); checkPage("license"); noReturnButtons();
        key(KeyEvent.KEYCODE_DPAD_DOWN); key(KeyEvent.KEYCODE_BACK); checkPage("sources"); checkFocus(sourceFocus);
        key(KeyEvent.KEYCODE_BACK); checkPage("parent"); checkFocus("parent:sources");
        seek("parent:demo", KeyEvent.KEYCODE_DPAD_UP); key(KeyEvent.KEYCODE_DPAD_CENTER); checkPage("study");
        key(KeyEvent.KEYCODE_BACK); checkPage("parent"); checkFocus("parent:demo");
        key(KeyEvent.KEYCODE_DPAD_DOWN); checkFocus("parent:records"); key(KeyEvent.KEYCODE_DPAD_CENTER); checkPage("records");
        key(KeyEvent.KEYCODE_BACK); checkPage("parent"); checkFocus("parent:records");

        seek("parent:reset", KeyEvent.KEYCODE_DPAD_DOWN); key(KeyEvent.KEYCODE_DPAD_CENTER); checkPage("confirm");
        key(KeyEvent.KEYCODE_BACK); checkPage("parent"); checkFocus("parent:reset");
        int learnedBefore = repository.snapshot().learnedCount;
        key(KeyEvent.KEYCODE_DPAD_CENTER); key(KeyEvent.KEYCODE_DPAD_DOWN); key(KeyEvent.KEYCODE_DPAD_CENTER); checkPage("pin");
        key(KeyEvent.KEYCODE_BACK); checkPage("confirm"); checkFocus("confirm:yes");
        key(KeyEvent.KEYCODE_BACK); checkPage("parent"); checkFocus("parent:reset");
        check(repository.snapshot().learnedCount == learnedBefore, "back from destructive confirmation never clears records");
        seek("parent:pin", KeyEvent.KEYCODE_DPAD_UP); key(KeyEvent.KEYCODE_DPAD_CENTER); checkPage("pin");
        key(KeyEvent.KEYCODE_BACK); checkPage("parent"); checkFocus("parent:pin");
        key(KeyEvent.KEYCODE_BACK); checkPage("home"); menu("parent"); checkPage("pin"); unlock();

        // Actual background/foreground transition must reauthenticate protected pages, not expose stale controls.
        key(KeyEvent.KEYCODE_HOME); settle(250);
        main(() -> activity.startActivity(new Intent(activity, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT | Intent.FLAG_ACTIVITY_SINGLE_TOP)));
        settle(400); checkPage("pin");
        key(KeyEvent.KEYCODE_BACK); checkPage("home");
        menu("parent"); unlock(); seek("parent:monitor", KeyEvent.KEYCODE_DPAD_DOWN);
        key(KeyEvent.KEYCODE_DPAD_CENTER); checkPage("monitor");
        key(KeyEvent.KEYCODE_HOME); settle(250);
        main(() -> activity.startActivity(new Intent(activity, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT | Intent.FLAG_ACTIVITY_SINGLE_TOP)));
        settle(400); checkPage("pin"); key(KeyEvent.KEYCODE_BACK); checkPage("home");
        menu("parent"); unlock(); seek("parent:voice", KeyEvent.KEYCODE_DPAD_DOWN);
        key(KeyEvent.KEYCODE_DPAD_CENTER); checkPage("voice");
        key(KeyEvent.KEYCODE_HOME); settle(250);
        main(() -> activity.startActivity(new Intent(activity, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT | Intent.FLAG_ACTIVITY_SINGLE_TOP)));
        settle(400); checkPage("pin"); key(KeyEvent.KEYCODE_BACK); checkPage("home");
        menu("parent"); unlock(); seek("parent:records", KeyEvent.KEYCODE_DPAD_DOWN);
        key(KeyEvent.KEYCODE_DPAD_CENTER); checkPage("records");
        key(KeyEvent.KEYCODE_HOME); settle(250);
        main(() -> activity.startActivity(new Intent(activity, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT | Intent.FLAG_ACTIVITY_SINGLE_TOP)));
        settle(400); checkPage("records");
        key(KeyEvent.KEYCODE_BACK); checkPage("pin"); // The actual parent destination is protected after backgrounding.
        key(KeyEvent.KEYCODE_BACK); checkPage("home");
        key(KeyEvent.KEYCODE_BACK); check(activity.isFinishing(), "back from the root exits without a navigation loop");
    }
    private void checkPronunciationSettings() {
        seek("parent:accent", KeyEvent.KEYCODE_DPAD_DOWN);
        key(KeyEvent.KEYCODE_DPAD_CENTER); checkPage("parent"); checkFocus("parent:accent");
        check(repository.settings().pronunciationAccent == PronunciationAccent.AMERICAN, "remote selects American pronunciation");
        save("parent-american");
        key(KeyEvent.KEYCODE_DPAD_CENTER); checkFocus("parent:accent");
        check(repository.settings().pronunciationAccent == PronunciationAccent.BRITISH, "remote selects British pronunciation");
    }
    private void checkAppearanceSettings() {
        seek("parent:theme", KeyEvent.KEYCODE_DPAD_DOWN);
        Snapshot before = repository.snapshot();
        for (ThemeMode mode : new ThemeMode[]{ThemeMode.LIGHT, ThemeMode.DARK, ThemeMode.AUTO}) {
            key(KeyEvent.KEYCODE_DPAD_CENTER); checkPage("parent"); checkFocus("parent:theme");
            check(repository.settings().themeMode == mode, "remote confirmation saves appearance " + mode);
            main(() -> {
                View root = (View) field(activity, "pageRoot");
                check(((ColorDrawable) root.getBackground()).getColor() == new TvUiTheme(activity, mode).color(TvUiTheme.Role.BACKGROUND),
                        "remote setting applies the selected palette immediately");
            });
            if (mode == ThemeMode.DARK) save("parent-dark");
        }
        key(KeyEvent.KEYCODE_DPAD_CENTER); key(KeyEvent.KEYCODE_DPAD_CENTER);
        check(repository.settings().themeMode == ThemeMode.DARK, "remaining navigation exercises dark appearance");
        Snapshot after = repository.snapshot();
        check(before.balanceMs == after.balanceMs && before.totalAnswered == after.totalAnswered,
                "appearance settings preserve the viewing balance and learning records");
    }
    private void seedLearning() {
        Session session = repository.ensureSession(); Task task; int guard = 0;
        LearningTestRunner.confirmIntroductions(repository, session.id);
        while ((task = repository.currentTask(session.id)) != null) {
            if (++guard > 30) throw new AssertionError("fixture session stuck");
            repository.submitAnswer(session.id, task.id, task.correct);
        }
        repository.completeAndGrant(session.id);
    }
    private void menu(String name) {
        if (!focusTag().startsWith("nav:")) key(KeyEvent.KEYCODE_DPAD_LEFT);
        for (int n = 0; n < 4; n++) key(KeyEvent.KEYCODE_DPAD_UP);
        int count = new String[]{"home", "map", "records", "parent"}.length;
        for (int n = 0; n < count && !focusTag().equals("nav:" + name); n++) key(KeyEvent.KEYCODE_DPAD_DOWN);
        checkFocus("nav:" + name); key(KeyEvent.KEYCODE_DPAD_CENTER);
    }
    private void unlock() {
        checkPage("pin"); checkFocus("pin:1");
        key(KeyEvent.KEYCODE_DPAD_RIGHT); key(KeyEvent.KEYCODE_DPAD_CENTER); // 2
        key(KeyEvent.KEYCODE_DPAD_DOWN); key(KeyEvent.KEYCODE_DPAD_LEFT); key(KeyEvent.KEYCODE_DPAD_CENTER); // 4
        key(KeyEvent.KEYCODE_DPAD_RIGHT); key(KeyEvent.KEYCODE_DPAD_RIGHT); key(KeyEvent.KEYCODE_DPAD_CENTER); // 6
        key(KeyEvent.KEYCODE_DPAD_DOWN); key(KeyEvent.KEYCODE_DPAD_LEFT); key(KeyEvent.KEYCODE_DPAD_CENTER); // 8
        checkFocus("pin:确认"); key(KeyEvent.KEYCODE_DPAD_CENTER);
    }
    private void seek(String tag, int direction) {
        for (int n = 0; n < 40 && !focusTag().equals(tag); n++) key(direction);
        checkFocus(tag);
    }
    private void key(int key) {
        if (!reportedPage.equals(route().name)) {
            reportedPage = route().name; android.os.Bundle status = new android.os.Bundle();
            status.putString("stream", "REMOTE verifying " + reportedPage + "\n"); instrument.sendStatus(1, status);
        }
        instrument.sendKeyDownUpSync(key); settle(100);
    }
    private void settle(int ms) { SystemClock.sleep(ms); main(() -> { }); }
    private View focus() { final View[] result = new View[1]; main(() -> result[0] = activity.getCurrentFocus()); return result[0]; }
    private String focusTag() { View view = focus(); return view != null && view.getTag() != null ? view.getTag().toString() : ""; }
    private boolean enabled(String tag) {
        final boolean[] result = new boolean[1];
        main(() -> { View view = activity.getWindow().getDecorView().findViewWithTag(tag); result[0] = view != null && view.isEnabled(); });
        return result[0];
    }
    private Screen route() { return ((ScreenHistory) field(activity, "navigation")).current(); }
    private void checkPage(String name) { check(route().name.equals(name), "expected page " + name + ", got " + route().name); }
    private void checkFocus(String tag) { check(focusTag().equals(tag), "expected focus " + tag + ", got " + focusTag()); }
    private static Object field(Object object, String name) {
        try { Field field = object.getClass().getDeclaredField(name); field.setAccessible(true); return field.get(object); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }
    private long audioGeneration() {
        Object screen = field(activity, "study"); Object audio = field(screen, "audio"); return (Long) field(audio, "generation");
    }
    private int countFocusableChildren(ViewGroup group) {
        int count = 0;
        for (int n = 0; n < group.getChildCount(); n++) {
            View child = group.getChildAt(n); if (child.isFocusable()) count++;
            if (child instanceof ViewGroup) count += countFocusableChildren((ViewGroup) child);
        }
        return count;
    }
    private void noReturnButtons() { main(() -> noReturnButtons(activity.getWindow().getDecorView())); }
    private void noReturnButtons(View view) {
        if (view.isFocusable() && view instanceof TextView) check(!((TextView) view).getText().toString().contains("返回"), "no soft return control");
        if (view instanceof ViewGroup) for (int n = 0; n < ((ViewGroup) view).getChildCount(); n++) noReturnButtons(((ViewGroup) view).getChildAt(n));
    }
    private void check(boolean condition, String message) { assertions++; if (!condition) throw new AssertionError(message); }
    private void save(String name) {
        main(() -> {
            View root = activity.getWindow().getDecorView(); Bitmap image = Bitmap.createBitmap(root.getWidth(), root.getHeight(), Bitmap.Config.ARGB_8888);
            root.draw(new Canvas(image));
            try (FileOutputStream out = new FileOutputStream(new File(context.getExternalFilesDir(null), "qa-remote-" + name + ".png"))) { image.compress(Bitmap.CompressFormat.PNG, 100, out); }
            catch (Exception e) { throw new IllegalStateException(e); }
            finally { image.recycle(); }
        });
    }
    private void main(Runnable action) {
        final Throwable[] error = new Throwable[1]; instrument.runOnMainSync(() -> { try { action.run(); } catch (Throwable failure) { error[0] = failure; } });
        if (error[0] != null) throw new AssertionError("Remote UI check failed", error[0]);
    }
    private void close() throws Exception {
        if (activity != null) { main(() -> activity.finish()); SystemClock.sleep(200); }
        if (singleton != null) singleton.set(null, originalSingleton);
        if (repository != null) repository.closeForTests();
        context.deleteDatabase(database); context.getSharedPreferences(preferences, 0).edit().clear().commit();
    }
}
