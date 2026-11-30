package scfido.learnthenwatch.tv;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.content.BroadcastReceiver;
import android.content.IntentFilter;
import android.content.res.Configuration;
import android.database.sqlite.SQLiteDatabase;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import java.io.InputStreamReader;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import static scfido.learnthenwatch.tv.LearningState.*;

/** Separate, signed test APK. Uses isolated DB/preferences and never changes the child's records. */
public final class LearningTestRunner extends Instrumentation {
    private int assertions;
    private Context context;
    private LearningRepository repo;
    private final FakeClock clock = new FakeClock();
    private final String dbName = "instrumentation-study.db";
    private final String prefsName = "instrumentation-settings";
    private Bundle arguments;

    private static final class FakeClock implements LearningRepository.Clock {
        String date = "2030-01-01";
        long time = 1893456000000L;
        public String day() { return date; }
        public long now() { return time; }
    }

    @Override public void onCreate(Bundle args) { super.onCreate(args); arguments = args; start(); }

    @Override public void onStart() {
        Bundle result = new Bundle(); context = getTargetContext();
        try {
            if (arguments != null && "true".equals(arguments.getString("recoveryFixture"))) {
                // Dedicated, newly installed debug app only. Survives reboot/standby; the
                // caller removes this disposable install afterwards, never production data.
                if (!BuildConfig.DEBUG || !context.getPackageName().endsWith(".debug")
                        || context.getDatabasePath("study.db").exists()
                        || !context.getSharedPreferences("study_settings", 0).getAll().isEmpty())
                    throw new IllegalStateException("Recovery fixture requires a fresh debug install");
                LearningRepository fixture = LearningRepository.get(context);
                fixture.setPin(String.format(java.util.Locale.ROOT, "%04d", new java.security.SecureRandom().nextInt(10000)));
                result.putString("stream", "PASS: disposable recovery fixture created in fresh debug install.\n");
                finish(Activity.RESULT_OK, result); return;
            }
            if (arguments != null && "true".equals(arguments.getString("remote"))) {
                int checks = RemoteNavigationChecks.run(this, context);
                result.putString("stream", "PASS: " + checks + " real remote navigation assertions; isolated data cleaned.\n");
                finish(Activity.RESULT_OK, result); return;
            }
            if (arguments != null && "true".equals(arguments.getString("theme"))) {
                int checks = RemoteNavigationChecks.runAppearance(this, context);
                result.putString("stream", "PASS: " + checks + " appearance setting/navigation assertions; isolated data cleaned.\n");
                finish(Activity.RESULT_OK, result); return;
            }
            if (arguments != null && "true".equals(arguments.getString("ui"))) {
                int checks = LessonLayoutChecks.run(this, context);
                result.putString("stream", "PASS: " + checks + " TV layout/input assertions; isolated UI data cleaned.\n");
                finish(Activity.RESULT_OK, result); return;
            }
            if (arguments != null && "gate".equals(arguments.getString("screen"))) {
                gateProbe();
                result.putString("stream", "PASS: isolated accessibility gate probe finished; singleton restored.\n");
                finish(Activity.RESULT_OK, result); return;
            }
            if (arguments != null && "monitor".equals(arguments.getString("screen"))) {
                int checks = PlaybackAccessServiceChecks.run(this, context, !"false".equals(arguments.getString("standby")),
                        ThemeMode.fromStored(arguments.getString("theme", "auto")));
                result.putString("stream", "PASS: " + checks + " actual monitor lifecycle/playback assertions; isolated data cleaned.\n");
                finish(Activity.RESULT_OK, result); return;
            }
            if (arguments != null && arguments.containsKey("screen")) {
                previewScreen(arguments.getString("screen"));
                result.putString("stream", "PASS: isolated screenshot preview finished; singleton restored.\n");
                finish(Activity.RESULT_OK, result); return;
            }
            defaultsAndPin();
            viewingPause();
            legacyIntroductionUpgrade();
            correctionRecoveryAndReward();
            dailyLimitsAndRollover();
            sessionConfiguration();
            transactionRollback();
            concurrentAward();
            newWordLimit();
            earlyReviewKeepsDueDate();
            completionTimeEligibility();
            staleAnswerSnapshots();
            result.putString("stream", "PASS: " + assertions + " Android SQLite assertions; isolated data cleaned.\n");
            finish(Activity.RESULT_OK, result);
        } catch (Throwable error) {
            android.util.Log.e("LearnThenWatchTest", "Repository test failed", error);
            result.putString("stream", "FAIL after " + assertions + " assertions: " + android.util.Log.getStackTraceString(error));
            finish(Activity.RESULT_CANCELED, result);
        } finally { cleanup(); }
    }

    private VocabularyCatalog fixture() {
        String[] words = {"apple", "bridge", "clever", "festival", "library", "journey",
                "achieve", "adapt", "ambitious", "analyse", "career", "challenge"};
        String[] meanings = {"苹果", "桥", "聪明的", "节日", "图书馆", "旅程", "实现", "适应", "有抱负的", "分析", "职业", "挑战"};
        String[] examples = {"I ate an apple.", "We crossed the bridge.", "She is a clever student.",
                "We enjoy the festival.", "The library is open.", "We enjoyed the journey.",
                "You can achieve your goal.", "We adapt to new situations.", "She is ambitious.",
                "We analyse the results.", "He enjoys his career.", "This is a challenge."};
        List<VocabularyCatalog.Item> items = new ArrayList<>();
        for (int i = 0; i < words.length; i++) items.add(new VocabularyCatalog.Item("test_" + i,
                i < 6 ? "KET" : "PET", "学习与生活", words[i], meanings[i], examples[i], "", "audio/test.mp3"));
        return new VocabularyCatalog(items);
    }

    private void fresh() {
        cleanup(); clock.date = "2030-01-01"; clock.time = 1893456000000L;
        repo = new LearningRepository(context, fixture(), clock, dbName, prefsName);
    }

    private void cleanup() {
        if (repo != null) { repo.closeForTests(); repo = null; }
        if (context != null) {
            context.deleteDatabase(dbName);
            context.getSharedPreferences(prefsName, 0).edit().clear().commit();
        }
    }

    private void check(boolean value, String message) { assertions++; if (!value) throw new AssertionError(message); }

    private void expectFailure(Runnable operation, String message) {
        boolean failed = false;
        try { operation.run(); } catch (RuntimeException expected) { failed = true; }
        check(failed, message);
    }

    private void viewingPause() {
        fresh();
        context.getSharedPreferences(prefsName, 0).edit().putBoolean("enabled", false).commit();
        check(!repo.isViewingPaused(), "legacy permanent disable is retired on upgrade");
        ZoneId zone = ZoneId.systemDefault();
        LocalDate date = LocalDate.parse(clock.date);
        long today = date.atTime(3, 0).atZone(zone).toInstant().toEpochMilli();
        long tomorrow = date.plusDays(1).atTime(3, 0).atZone(zone).toInstant().toEpochMilli();
        clock.time = today - 2;
        repo.toggleViewingPause();
        repo.saveSettings(repo.settings());
        repo.closeForTests();
        clock.time = today - 1;
        repo = new LearningRepository(context, fixture(), clock, dbName, prefsName);
        check(repo.isViewingPaused(), "pause persists across settings edits and repository reload");
        clock.time = today;
        check(!repo.isViewingPaused(), "watching control returns at exactly 3 AM");
        repo.toggleViewingPause();
        clock.time = tomorrow - 1;
        check(repo.isViewingPaused(), "pausing at 3 AM lasts until the following date at 3 AM");
        clock.time = tomorrow;
        check(!repo.isViewingPaused(), "pause ends the following date at 3 AM");
        repo.toggleViewingPause();
        repo.toggleViewingPause();
        check(!repo.isViewingPaused(), "parent can resume early");
        repo.toggleViewingPause();
        repo.restoreDefaults();
        check(!repo.isViewingPaused(), "restoring defaults resumes control");
    }

    private void defaultsAndPin() {
        fresh(); ParentSettings s = repo.settings();
        check(s.taskCount == 5 && s.rewardMinutes == 10 && s.dailyLimitMinutes == 60 && s.dailyNewLimit == 5, "default rules");
        check(s.themeMode == ThemeMode.AUTO, "legacy preferences default to automatic appearance");
        check(s.pronunciationAccent == PronunciationAccent.BRITISH, "legacy preferences default to British pronunciation");
        s.themeMode = ThemeMode.DARK; s.pronunciationAccent = PronunciationAccent.AMERICAN; repo.saveSettings(s);
        repo.closeForTests();
        repo = new LearningRepository(context, fixture(), clock, dbName, prefsName);
        check(repo.settings().themeMode == ThemeMode.DARK, "appearance survives reopening the repository");
        check(repo.settings().pronunciationAccent == PronunciationAccent.AMERICAN, "pronunciation accent survives reopening the repository");
        repo.restoreDefaults();
        check(repo.settings().themeMode == ThemeMode.AUTO, "defaults restore automatic appearance");
        check(repo.settings().pronunciationAccent == PronunciationAccent.BRITISH, "defaults restore British pronunciation");
        for (int night : new int[]{Configuration.UI_MODE_NIGHT_NO, Configuration.UI_MODE_NIGHT_YES}) {
            Configuration configuration = new Configuration(context.getResources().getConfiguration());
            configuration.uiMode = (configuration.uiMode & ~Configuration.UI_MODE_NIGHT_MASK) | night;
            Context configured = context.createConfigurationContext(configuration);
            for (ThemeMode mode : ThemeMode.values())
                check(new TvUiTheme(configured, mode).isDark() == mode.isDark(night == Configuration.UI_MODE_NIGHT_YES),
                        "appearance resolves Android night flag " + night + " with " + mode);
        }
        check(repo.snapshot().balanceMs == 0 && !repo.hasPin(), "new/legacy time never becomes a reward");
        Session noPin = finishRound();
        check(repo.completeAndGrant(noPin.id) == 0, "no PIN means no viewing reward");
        repo.setPin("2468"); check(repo.verifyPin("2468"), "PIN verification");
        for (int i = 0; i < 5; i++) check(!repo.verifyPin("1357"), "incorrect PIN rejected");
        check(!repo.verifyPin("2468"), "PIN lock survives valid input during cooldown");
        clock.time += 31000; check(repo.verifyPin("2468"), "PIN lock expires");
    }

    private Session finishRound() {
        Session s = repo.ensureSession(); int guard = 0;
        confirmIntroductions(repo, s.id);
        Task t;
        while ((t = repo.currentTask(s.id)) != null) {
            if (++guard > 100) throw new AssertionError("session did not terminate");
            repo.submitAnswer(s.id, t.id, t.correct);
        }
        return s;
    }

    static void confirmIntroductions(LearningRepository repository, String sessionId) {
        for (VocabularyCatalog.Item item : repository.pendingIntroductions(sessionId))
            repository.confirmIntroduction(sessionId, item.id);
    }

    private void legacyIntroductionUpgrade() {
        fresh(); repo.setPin("2468");
        Session completed = finishRound();
        repo.completeAndGrant(completed.id);
        Session unfinished = repo.ensureSession();
        Task task = repo.currentTask(unfinished.id);
        String previewed = repo.pendingIntroductions(unfinished.id).get(0).id;
        repo.confirmIntroduction(unfinished.id, previewed);
        Snapshot stored = repo.snapshot();
        int newCount = repo.history().get(0).newCount;
        repo.closeForTests();
        try (SQLiteDatabase db = context.openOrCreateDatabase(dbName, 0, null)) {
            // Recreate the shipped v1 progress schema while keeping the actual wallet, days and tasks.
            String columns = "item_id,stage,introduced_day,due_day,last_review_day,review_step,mastered,wrong_count";
            db.execSQL("ALTER TABLE progress RENAME TO progress_v2");
            db.execSQL("CREATE TABLE progress(item_id TEXT PRIMARY KEY,stage TEXT NOT NULL,introduced_day TEXT NOT NULL,"
                    + "due_day TEXT NOT NULL,last_review_day TEXT NOT NULL,review_step INTEGER NOT NULL,"
                    + "mastered INTEGER NOT NULL DEFAULT 0,wrong_count INTEGER NOT NULL DEFAULT 0)");
            db.execSQL("INSERT INTO progress(" + columns + ") SELECT " + columns + " FROM progress_v2");
            db.execSQL("DROP TABLE progress_v2");
            db.execSQL("CREATE INDEX progress_due ON progress(stage,due_day)");
            db.setVersion(1);
        }
        repo = new LearningRepository(context, fixture(), clock, dbName, prefsName);
        check(repo.ensureSession().id.equals(unfinished.id)
                        && Arrays.equals(task.options, repo.currentTask(unfinished.id).options),
                "v1 session and answer options survive upgrade");
        check(repo.pendingIntroductions(unfinished.id).get(0).id.equals(previewed),
                "a v1 preview without a first answer still requires a real introduction");
        repo.confirmIntroduction(unfinished.id, previewed);
        check(repo.history().get(0).newCount == newCount, "confirming a legacy preview does not count it twice");
        Snapshot upgraded = repo.snapshot();
        check(upgraded.balanceMs == stored.balanceMs && upgraded.learnedCount == stored.learnedCount
                        && upgraded.totalAnswered == stored.totalAnswered && upgraded.todayRounds == stored.todayRounds,
                "v1 balance, learned words, answers and completed rounds survive upgrade");
    }

    private void correctionRecoveryAndReward() {
        fresh(); repo.setPin("2468"); Session s = repo.ensureSession();
        Task first = repo.currentTask(s.id); String taskId = first.id;
        expectFailure(() -> repo.completeAndGrant(s.id), "unfinished session cannot award");
        String[] order = first.options.clone();
        List<VocabularyCatalog.Item> pending = repo.pendingIntroductions(s.id);
        check(pending.size() == 2 && !pending.get(0).id.equals(pending.get(1).id), "two distinct words precede the main tasks");
        int correct = first.correct;
        expectFailure(() -> repo.submitAnswer(s.id, taskId, correct), "questions wait for the whole introduction group");
        expectFailure(() -> repo.confirmIntroduction(s.id, pending.get(1).id), "a stale action cannot skip the first card");
        repo.confirmIntroduction(s.id, pending.get(0).id);
        repo.confirmIntroduction(s.id, pending.get(0).id);
        check(repo.history().get(0).newCount == 1 && repo.snapshot().learnedCount == 0
                && repo.snapshot().totalAnswered == 0, "confirmation uses one slot and records no answer");
        repo.closeForTests(); repo = new LearningRepository(context, fixture(), clock, dbName, prefsName);
        check(repo.ensureSession().id.equals(s.id), "unfinished session recovered");
        first = repo.currentTask(s.id);
        check(Arrays.equals(order, first.options) && repo.pendingIntroductions(s.id).size() == 1
                && repo.pendingIntroductions(s.id).get(0).id.equals(pending.get(1).id),
                "question order and remaining card recover together");
        confirmIntroductions(repo, s.id);
        repo.submitAnswer(s.id, first.id, (first.correct + 1) % first.options.length);
        int total = repo.snapshot().totalAnswered;
        repo.submitAnswer(s.id, first.id, first.correct);
        check(repo.snapshot().totalAnswered == total, "duplicate main answer is idempotent");
        Task t;
        while ((t = repo.currentTask(s.id)) != null && !t.correction) {
            repo.submitAnswer(s.id, t.id, t.correct);
        }
        check(t != null && t.id.equals(taskId) && t.correction, "corrections follow all main tasks");
        expectFailure(() -> repo.completeAndGrant(s.id), "uncorrected error cannot award");
        for (int i = 0; i < 2; i++) {
            t = repo.currentTask(s.id);
            repo.submitAnswer(s.id, t.id, (t.correct + 1) % t.options.length);
        }
        t = repo.currentTask(s.id); repo.confirmGuidedCorrection(s.id, t.id);
        check(repo.snapshot().totalAnswered == 5 && repo.snapshot().firstCorrect == 4, "guidance preserves first-attempt accuracy");
        check(repo.completeAndGrant(s.id) == 600000, "one corrected round earns ten minutes");
        repo.consumeViewing(1000);
        check(repo.completeAndGrant(s.id) == 600000 && repo.snapshot().balanceMs == 599000, "repeated award does not refill wallet");
        Session practice = finishRound();
        check(repo.completeAndGrant(practice.id) == 0 && repo.snapshot().balanceMs == 599000, "voluntary learning cannot stack balance");
        repo.closeForTests(); repo = new LearningRepository(context, fixture(), clock, dbName, prefsName);
        check(repo.snapshot().balanceMs == 599000 && repo.snapshot().todayUsedMs == 1000, "consumption persists across repository restart");
    }

    private void dailyLimitsAndRollover() {
        fresh(); repo.setPin("2468");
        Session s = finishRound(); repo.completeAndGrant(s.id); repo.consumeViewing(60000);
        ParentSettings settings = repo.settings(); settings.dailyLimitMinutes = 3; repo.saveSettings(settings);
        check(repo.snapshot().balanceMs == 120000, "lower limit immediately clips balance");
        repo.consumeViewing(Long.MAX_VALUE);
        check(repo.snapshot().balanceMs == 0 && repo.snapshot().todayUsedMs == 180000, "consumption clamps to balance and daily cap");
        s = finishRound(); check(repo.completeAndGrant(s.id) == 0, "daily cap blocks rewards but not learning");
        clock.date = "2030-01-02"; clock.time += 86400000;
        check(repo.snapshot().todayUsedMs == 0 && repo.snapshot().balanceMs == 0, "new day resets consumption and old balance");
        s = finishRound(); check(repo.completeAndGrant(s.id) == 180000, "short remaining daily quota caps reward");
        String awarded = s.id;
        clock.date = "2030-01-03"; clock.time += 86400000;
        repo.snapshot(); repo.completeAndGrant(awarded);
        check(repo.snapshot().balanceMs == 0, "old completed session never restores expired balance");
    }

    private void sessionConfiguration() {
        fresh(); repo.setPin("2468"); Session before = repo.ensureSession();
        ParentSettings s = repo.settings(); s.taskCount = 3; s.rewardMinutes = 2; s.stage = "PET"; repo.saveSettings(s);
        check(repo.ensureSession().taskCount == 5 && repo.ensureSession().rewardMs == 600000, "active round retains task and reward snapshot");
        finishRound(); check(repo.completeAndGrant(before.id) == 600000, "active round retains original reward");
        Session next = repo.ensureSession();
        check(next.taskCount == 3 && next.rewardMs == 120000 && next.stage.equals("PET"), "next round uses updated settings");
    }

    private void transactionRollback() {
        fresh(); repo.setPin("2468"); Session s = finishRound();
        SQLiteDatabase db = context.openOrCreateDatabase(dbName, 0, null);
        db.execSQL("CREATE TRIGGER qa_refuse_reward BEFORE UPDATE OF balance ON wallet WHEN NEW.balance>OLD.balance BEGIN SELECT RAISE(ABORT,'qa simulated storage failure'); END");
        expectFailure(() -> repo.completeAndGrant(s.id), "award transaction reports storage failure");
        check(repo.snapshot().balanceMs == 0 && repo.snapshot().todayRounds == 0, "failed award rolls back completion and counters");
        db.execSQL("DROP TRIGGER qa_refuse_reward"); db.close();
        check(repo.completeAndGrant(s.id) == 600000 && repo.snapshot().todayRounds == 1, "retry after failed transaction grants exactly once");
    }

    private void concurrentAward() throws Exception {
        fresh(); repo.setPin("2468"); final Session s = finishRound();
        final CountDownLatch start = new CountDownLatch(1); final Throwable[] failures = new Throwable[2];
        Thread[] threads = new Thread[2];
        for (int i = 0; i < 2; i++) {
            final int index = i;
            threads[i] = new Thread(() -> {
                try { start.await(); repo.completeAndGrant(s.id); } catch (Throwable e) { failures[index] = e; }
            }); threads[i].start();
        }
        start.countDown(); for (Thread thread : threads) thread.join();
        check(failures[0] == null && failures[1] == null, "concurrent callers complete successfully");
        check(repo.snapshot().balanceMs == 600000 && repo.snapshot().todayRounds == 1, "concurrent award has one ledger effect");
    }

    private void newWordLimit() {
        fresh(); repo.setPin("2468");
        for (int i = 0; i < 6; i++) { Session s = finishRound(); repo.completeAndGrant(s.id); }
        check(repo.history().get(0).newCount == 5, "daily new-word limit respected across rounds");
        int learned = 0; for (ItemProgress p : repo.progress("KET")) if (p.learned) learned++;
        check(learned == 5, "at most two new items per round and five per day");
    }

    private ItemProgress itemProgress(String itemId) {
        for (ItemProgress p : repo.progress("KET")) if (p.itemId.equals(itemId)) return p;
        throw new AssertionError("missing progress " + itemId);
    }

    private void earlyReviewKeepsDueDate() {
        fresh(); repo.setPin("2468");
        ParentSettings settings = repo.settings(); settings.taskCount = 1; settings.dailyNewLimit = 30;
        repo.saveSettings(settings);
        // Introduce every fixture item, so day-three practice cannot select an unseen word instead.
        for (int i = 0; i < 6; i++) { Session s = finishRound(); repo.completeAndGrant(s.id); }
        check(repo.snapshot().learnedCount == 6, "review fixture has six learned items");
        clock.date = "2030-01-02"; clock.time += 86400000;
        for (int i = 0; i < 6; i++) { Session s = finishRound(); repo.completeAndGrant(s.id); }
        for (ItemProgress p : repo.progress("KET"))
            check(p.reviewStep == 1 && p.dueDay.equals("2030-01-05"), "due independent recall advances to three-day interval");
        clock.date = "2030-01-03"; clock.time += 86400000;
        Session early = repo.ensureSession(); Task task = repo.currentTask(early.id);
        String itemId = task.itemId;
        repo.submitAnswer(early.id, task, task.correct); repo.completeAndGrant(early.id);
        ItemProgress after = itemProgress(itemId);
        check(after.reviewStep == 1 && after.dueDay.equals("2030-01-05"), "early practice does not postpone scheduled review");
    }

    private void completionTimeEligibility() {
        fresh(); repo.setPin("2468");
        Session first = finishRound(); repo.completeAndGrant(first.id);
        Session beganAsPractice = repo.ensureSession();
        check(!beganAsPractice.rewardEligible, "a round begun with a balance is initially practice");
        repo.consumeViewing(600000);
        check(repo.currentSession().rewardEligible, "round eligibility follows balance at completion");
        Session finished = finishRound();
        check(finished.id.equals(beganAsPractice.id), "learning round is preserved when old balance runs out");
        check(repo.completeAndGrant(finished.id) == 600000 && repo.snapshot().balanceMs == 600000,
                "round completed after balance exhaustion earns one new allowance");
        Session stillHasBalance = finishRound();
        check(repo.completeAndGrant(stillHasBalance.id) == 0 && repo.snapshot().balanceMs == 600000,
                "round completed with remaining balance does not stack time");
        repo.consumeViewing(600000); repo.completeAndGrant(stillHasBalance.id);
        check(repo.snapshot().balanceMs == 0, "completed practice never earns a delayed reward");
    }

    private void staleAnswerSnapshots() {
        fresh(); repo.setPin("2468");
        ParentSettings settings = repo.settings(); settings.taskCount = 1; repo.saveSettings(settings);
        Session session = repo.ensureSession(); Task main = repo.currentTask(session.id);
        confirmIntroductions(repo, session.id);
        int wrong = (main.correct + 1) % main.options.length;
        repo.submitAnswer(session.id, main, wrong);
        repo.submitAnswer(session.id, main, wrong);
        Task correction = repo.currentTask(session.id);
        check(correction.correction && correction.correctionAttempts == 0,
                "stale last-main click cannot become a correction attempt");
        repo.submitAnswer(session.id, correction, wrong);
        repo.submitAnswer(session.id, correction, wrong);
        check(repo.currentTask(session.id).correctionAttempts == 1,
                "duplicate correction snapshot cannot increase attempt count twice");
        Task second = repo.currentTask(session.id); repo.submitAnswer(session.id, second, wrong);
        Task guided = repo.currentTask(session.id); repo.confirmGuidedCorrection(session.id, guided.id);
        check(repo.completeAndGrant(session.id) == 600000 && repo.snapshot().totalAnswered == 1
                        && repo.snapshot().firstCorrect == 0,
                "guided completion preserves the original first-attempt record");
    }

    private void previewScreen(String kind) throws Exception {
        if (!Arrays.asList("home", "lesson", "introduction", "map", "progress", "parent-settings", "pin").contains(kind))
            throw new IllegalArgumentException("Unknown screenshot screen: " + kind);
        if (PlaybackAccessService.instance != null)
            throw new IllegalStateException("Disable the debug monitor before screenshot previews");
        Field singleton = LearningRepository.class.getDeclaredField("singleton"); singleton.setAccessible(true);
        Object previous = singleton.get(null);
        Activity activity = null;
        try {
            cleanup();
            VocabularyCatalog course;
            try (InputStreamReader reader = new InputStreamReader(context.getAssets().open("curriculum.tsv"), StandardCharsets.UTF_8)) {
                course = VocabularyCatalog.load(reader);
            }
            LocalDate today = LocalDate.now();
            clock.date = today.minusDays(6).toString(); clock.time = System.currentTimeMillis() - 6 * 86400000L;
            repo = new LearningRepository(context, course, clock, dbName, prefsName);
            ParentSettings appearance = repo.settings();
            appearance.themeMode = ThemeMode.fromStored(arguments.getString("theme", "auto"));
            repo.saveSettings(appearance);
            repo.setPin("2468");
            for (int day = 0; day < 7; day++) {
                clock.date = today.minusDays(6 - day).toString(); clock.time += 86400000L;
                for (int round = 0; round <= day % 3; round++) {
                    if (day % 2 == 0) {
                        Session session = repo.ensureSession(); Task task = repo.currentTask(session.id);
                        confirmIntroductions(repo, session.id);
                        repo.submitAnswer(session.id, task.id, (task.correct + 1) % task.options.length);
                    }
                    Session completed = finishRound(); repo.completeAndGrant(completed.id);
                    repo.consumeViewing((3 + day % 4) * 60000L);
                }
            }
            synchronized (LearningRepository.class) { singleton.set(null, repo); }
            activity = startActivitySync(new Intent(context, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            final Activity preview = activity;
            if ("lesson".equals(kind)) confirmIntroductions(repo, repo.ensureSession().id);
            final String page = "lesson".equals(kind) || "introduction".equals(kind) ? "study" : "progress".equals(kind) ? "records"
                    : "parent-settings".equals(kind) ? "parent" : kind;
            runOnMainSync(() -> {
                try {
                    Field authenticated = MainActivity.class.getDeclaredField("parentAuthenticated"); authenticated.setAccessible(true); authenticated.set(preview, true);
                    Method go = MainActivity.class.getDeclaredMethod("go", ScreenHistory.Screen.class); go.setAccessible(true);
                    go.invoke(preview, "introduction".equals(kind)
                            ? new ScreenHistory.Screen("study", "demo") : new ScreenHistory.Screen(page));
                } catch (Exception error) { throw new IllegalStateException(error); }
            });
            waitForIdleSync();
            final View[] shown = new View[2];
            runOnMainSync(() -> {
                ViewGroup container = preview.findViewById(android.R.id.content);
                shown[0] = container.getChildAt(0);
                if (preview.getCurrentFocus() == null) shown[0].requestFocus(View.FOCUS_DOWN);
                shown[1] = preview.getCurrentFocus();
            });
            Snapshot before = repo.snapshot();
            probeStatus("PREVIEW_READY", "Isolated " + kind + " screen; demonstration records only.");
            Thread.sleep(12000);
            final boolean[] stable = new boolean[1];
            runOnMainSync(() -> stable[0] = !preview.isDestroyed()
                    && ((ViewGroup) preview.findViewById(android.R.id.content)).getChildAt(0) == shown[0]
                    && preview.getCurrentFocus() == shown[1]);
            check(stable[0], "preview keeps its activity, content and focus during system theme changes");
            Snapshot after = repo.snapshot();
            check(before.totalAnswered == after.totalAnswered && before.firstCorrect == after.firstCorrect
                    && before.balanceMs == after.balanceMs, "preview preserves learning and rewards during system theme changes");
        } finally {
            if (activity != null) { final Activity preview = activity; runOnMainSync(preview::finish); waitForIdleSync(); }
            synchronized (LearningRepository.class) { singleton.set(null, previous); }
        }
    }

    /**
     * An opt-in test-only bridge for adb verification of the actual service/overlay.
     * No UiAutomation is used: the shell owner enables and restores accessibility itself.
     * Never reads or writes the child's preferences or wallet.
     */
    private void gateProbe() throws Exception {
        final Field singleton = LearningRepository.class.getDeclaredField("singleton");
        final Field serviceRepository = PlaybackAccessService.class.getDeclaredField("repository");
        final Field serviceGate = PlaybackAccessService.class.getDeclaredField("gate");
        final Method shutdown = PlaybackAccessService.class.getDeclaredMethod("shutdown");
        singleton.setAccessible(true); serviceRepository.setAccessible(true);
        serviceGate.setAccessible(true); shutdown.setAccessible(true);
        final AtomicBoolean finishRequested = new AtomicBoolean();
        final Object[] previousSingleton = new Object[1];
        final RuntimeException[] startupError = new RuntimeException[1];
        final String finishAction = context.getPackageName() + ".test.GATE_FINISH";
        BroadcastReceiver receiver = new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent intent) {
                if (finishAction.equals(intent.getAction())) finishRequested.set(true);
            }
        };
        boolean registered = false, installed = false;
        try {
            runOnMainSync(() -> {
                if (PlaybackAccessService.instance != null)
                    startupError[0] = new IllegalStateException("Disable this app's accessibility service before the isolated gate probe");
            });
            if (startupError[0] != null) throw startupError[0];
            cleanup();
            VocabularyCatalog realCourse;
            try (InputStreamReader reader = new InputStreamReader(context.getAssets().open("curriculum.tsv"), StandardCharsets.UTF_8)) {
                realCourse = VocabularyCatalog.load(reader);
            }
            repo = new LearningRepository(context, realCourse, new LearningRepository.Clock() {
                public String day() { return LocalDate.now().toString(); }
                public long now() { return System.currentTimeMillis(); }
            }, dbName, prefsName);
            repo.setPin("2468");
            synchronized (LearningRepository.class) {
                previousSingleton[0] = singleton.get(null); singleton.set(null, repo); installed = true;
            }
            if (Build.VERSION.SDK_INT >= 33)
                context.registerReceiver(receiver, new IntentFilter(finishAction), Context.RECEIVER_EXPORTED);
            else context.registerReceiver(receiver, new IntentFilter(finishAction));
            registered = true;
            probeStatus("READY_GATE", "Isolated repository ready. Enable service and open target playback. "
                    + "After capture remove this service, broadcast " + finishAction + ", then restore original accessibility settings after test completion.");
            long started = SystemClock.elapsedRealtime(), gateSeenAt = -1;
            boolean rewarded = false, reported = false;
            while (!finishRequested.get() && SystemClock.elapsedRealtime() - started < 75000) {
                final boolean[] visible = new boolean[1];
                runOnMainSync(() -> {
                    PlaybackAccessService service = PlaybackAccessService.instance;
                    try { visible[0] = service != null && serviceGate.get(service) != null && serviceRepository.get(service) == repo; }
                    catch (IllegalAccessException e) { throw new IllegalStateException(e); }
                });
                long now = SystemClock.elapsedRealtime();
                if (visible[0] && gateSeenAt < 0) { gateSeenAt = now; probeStatus("GATE_VISIBLE", "Actual service gate is attached to the isolated repository."); }
                if (!rewarded && gateSeenAt >= 0 && now - gateSeenAt >= 20000) {
                    Session session = finishRound(); long grant = repo.completeAndGrant(session.id);
                    runOnMainSync(() -> {
                        PlaybackAccessService service = PlaybackAccessService.instance;
                        if (service != null) service.settingsChanged();
                    });
                    rewarded = true; probeStatus("GATE_REWARDED", "Granted isolated rewardMs=" + grant + "; observe overlay removal and resumed playback.");
                }
                if (!reported && now - started >= 40000) {
                    Snapshot state = repo.snapshot();
                    probeStatus("GATE_SNAPSHOT", "gateSeen=" + (gateSeenAt >= 0) + " rewarded=" + rewarded
                            + " balanceMs=" + state.balanceMs + " usedMs=" + state.todayUsedMs
                            + "; remove temporary service and send GATE_FINISH now.");
                    reported = true;
                }
                Thread.sleep(250);
            }
            Snapshot state = repo.snapshot();
            probeStatus("GATE_DONE", "balanceMs=" + state.balanceMs + " usedMs=" + state.todayUsedMs
                    + " rounds=" + state.todayRounds + " gateSeen=" + (gateSeenAt >= 0));
            if (gateSeenAt < 0 || !rewarded || state.todayUsedMs <= 0 || state.todayRounds != 1)
                throw new AssertionError("Gate probe requires real playback, a visible gate, one reward and observed viewing consumption");
        } finally {
            if (registered) context.unregisterReceiver(receiver);
            if (installed) {
                // Timeout safety: never close a DB while this service still has a polling callback.
                try {
                    runOnMainSync(() -> {
                        PlaybackAccessService service = PlaybackAccessService.instance;
                        try {
                            if (service != null && serviceRepository.get(service) == repo) {
                                shutdown.invoke(service); serviceRepository.set(service, null);
                            }
                        } catch (Exception e) { throw new IllegalStateException("Could not stop isolated gate probe", e); }
                    });
                } finally {
                    synchronized (LearningRepository.class) { singleton.set(null, previousSingleton[0]); }
                }
            }
            // onStart's finally closes and deletes only the isolated fixture files.
        }
    }

    private void probeStatus(String event, String description) {
        Bundle status = new Bundle(); status.putString("event", event);
        status.putString("stream", event + ": " + description + "\n"); sendStatus(1, status);
    }
}
