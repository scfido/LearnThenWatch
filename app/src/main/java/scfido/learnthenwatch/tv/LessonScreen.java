package scfido.learnthenwatch.tv;

import static scfido.learnthenwatch.tv.TvUiTheme.Role.*;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.Handler;
import android.os.Looper;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.RelativeSizeSpan;
import android.text.style.StyleSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** A bounded TV canvas: confirm to answer, left to replay, right to continue, no scrolling. */
public final class LessonScreen {
    private enum Playback { WORD, LISTENING, WORD_AND_SENTENCE }

    private final Context context;
    private final LearningRepository repository;
    private final TvUiTheme theme;
    private final Runnable onFinished, onExit, onHome;
    private boolean preparing;
    private final boolean demo;
    private final VocabularyCatalog.Item review;
    private final FrameLayout root;
    private final PronunciationPlayer audio;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final List<Button> answers = new ArrayList<>();
    private LearningState.Session session;
    private LearningState.Task active;
    private VocabularyCatalog.Item introItem;
    private LinearLayout page, body, left, choices, footer;
    private TextView status;
    private Button secondary, replayButton;
    private Button introAdvance;
    private boolean autoAdvance;
    private final Runnable autoNext = this::transitionNext;
    private final Runnable prepareReady = this::readyPreparation;
    private Runnable replayAction, nextAction;
    private boolean transitioning;
    private LearningMascotView companion;
    private boolean closed, paused, submitting, heard, audioFailed;
    private long generation, keyGeneration = -1;
    private int demoIndex, demoIntroduced;
    private final List<VocabularyCatalog.Item> demoWords = new ArrayList<>();

    public LessonScreen(Context context, LearningRepository repository, Runnable onFinished, Runnable onExit, boolean demo) {
        this(context, repository, onFinished, onExit, demo, null);
    }
    LessonScreen(Context context, LearningRepository repository, Runnable onFinished, Runnable onExit, boolean demo, VocabularyCatalog.Item review) {
        this(context, repository, onFinished, onExit, onExit, demo, review, false);
    }
    LessonScreen(Context context, LearningRepository repository, Runnable onFinished, Runnable onExit,
            Runnable onHome, boolean demo, VocabularyCatalog.Item review, boolean preparing) {
        this.context = context; this.repository = repository; this.onFinished = onFinished; this.onExit = onExit; this.onHome = onHome; this.demo = demo;
        theme = new TvUiTheme(context, repository.settings().themeMode);
        this.preparing = preparing;
        this.review = review;
        root = new FrameLayout(context) {
            @Override public boolean dispatchKeyEvent(KeyEvent event) {
                if (SystemVolumeKeys.dispatch(context, event)) return true;
                int key = event.getKeyCode();
                if (LessonScreen.this.preparing && key != KeyEvent.KEYCODE_BACK) return true;
                if (key == KeyEvent.KEYCODE_DPAD_RIGHT && review == null && (active != null || introItem != null)) {
                    if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0 && !transitioning) {
                        if (nextAction != null) nextAction.run();
                        else if (!submitting) answer(active, (active.correct + 1) % active.options.length, true);
                    }
                    return true;
                }
                if (key == KeyEvent.KEYCODE_BACK) {
                    if (event.getAction() == KeyEvent.ACTION_UP) { pauseAudio(); onExit.run(); }
                    return true;
                }
                if (transitioning) return true;
                if (key == KeyEvent.KEYCODE_DPAD_LEFT && replayAction != null) {
                    if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                        replayAction.run();
                    }
                    return true;
                }
                if (review != null && (key == KeyEvent.KEYCODE_DPAD_CENTER || key == KeyEvent.KEYCODE_ENTER)) {
                    if (event.getAction() == KeyEvent.ACTION_UP && replayAction != null) replayAction.run();
                    return true;
                }
                if (key == KeyEvent.KEYCODE_DPAD_CENTER || key == KeyEvent.KEYCODE_ENTER || key == KeyEvent.KEYCODE_NUMPAD_ENTER) {
                    if (event.getAction() == KeyEvent.ACTION_DOWN) {
                        if (event.getRepeatCount() > 0) return true;
                        keyGeneration = generation;
                    } else if (event.getAction() == KeyEvent.ACTION_UP && keyGeneration != generation) return true;
                }
                return super.dispatchKeyEvent(event);
            }
            @Override protected void onDetachedFromWindow() { pauseAudio(); super.onDetachedFromWindow(); }
        };
        root.setTag("study:root"); theme.backgroundColor(root, BACKGROUND);
        root.setFocusable(true); root.setFocusableInTouchMode(true);
        // Overlay attachment requests focus again. Prefer an enabled answer/action;
        // the root is only a fallback while listening or showing a buttonless page.
        root.setDescendantFocusability(android.view.ViewGroup.FOCUS_AFTER_DESCENDANTS);
        root.setClipChildren(false); root.setClipToPadding(false);
        audio = new PronunciationPlayer(context); render();
    }
    public View view() { return root; }
    public void refreshTheme() { theme.refresh(repository.settings().themeMode, root); }
    public void pauseAudio() { paused = true; generation++; handler.removeCallbacksAndMessages(null); audio.stop(); }
    public void resume() { paused = false; render(); }
    public void close() { closed = true; pauseAudio(); }

    /** Called only after the gate window is visible and its entrance animation has ended. */
    void beginPreparation() {
        if (!preparing || closed || paused) return;
        handler.removeCallbacks(prepareReady);
        handler.postDelayed(prepareReady, 2000);
    }
    boolean isPreparing() { return preparing; }
    private void readyPreparation() {
        if (closed || paused || !preparing) return;
        try { finishPreparation(); } catch (RuntimeException error) { failure(error); }
    }
    private void finishPreparation() {
        preparing = false;
        for (int n = 0; n < footer.getChildCount(); n++)
            if (footer.getChildAt(n) instanceof Button) footer.getChildAt(n).setEnabled(true);
        if (introItem != null) {
            introAdvance.requestFocus();
            if (repository.settings().autoSpeak) play(introItem, Playback.WORD_AND_SENTENCE);
            return;
        }
        if (active == null || answers.isEmpty()) { root.requestFocus(View.FOCUS_DOWN); return; }
        boolean listening = "LISTEN".equals(active.type);
        for (Button answer : answers) answer.setEnabled(!listening);
        if (secondary != null) secondary.setEnabled(!listening);
        if (!listening) answers.get(0).requestFocus(); else root.requestFocus();
        playQuestionAutomatically(active, item(active));
    }

    private int dp(float value) { return TvUiTheme.dp(context, value); }
    private TextView fit(CharSequence value, int max, int min) {
        TextView text = theme.text("", max, TEXT);
        text.setText(value); text.setGravity(Gravity.CENTER_VERTICAL);
        text.setAutoSizeTextTypeUniformWithConfiguration(min, max, 1, TypedValue.COMPLEX_UNIT_SP);
        text.setLineSpacing(0, 1.06f); return text;
    }
    private void fixedText(LinearLayout parent, CharSequence text, int max, int min, int height) {
        parent.addView(fit(text, max, min), new LinearLayout.LayoutParams(-1, dp(height)));
    }
    private void reset(String label, int done, int total) {
        generation++; handler.removeCallbacksAndMessages(null); audio.stop();
        replayAction = null; nextAction = null; transitioning = false; autoAdvance = false; secondary = null; replayButton = null;
        root.removeAllViews(); answers.clear(); active = null; submitting = false; heard = false; audioFailed = false;
        introItem = null; introAdvance = null;
        page = TvUiTheme.column(context); page.setPadding(dp(30), dp(18), dp(30), dp(18));
        root.addView(page, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout header = TvUiTheme.row(context);
        TextView stage = fit(label, 18, 15); theme.textColor(stage, ACCENT);
        LinearLayout.LayoutParams badge = new LinearLayout.LayoutParams(dp(124), -1);
        header.addView(stage, badge);
        View trail = new Trail(context, theme, done, Math.max(1, total)); trail.setTag("study:progress");
        trail.setContentDescription("已完成 " + done + " / " + total);
        header.addView(trail, new LinearLayout.LayoutParams(0, -1, 1));
        companion = new LearningMascotView(context, theme); header.addView(companion, new LinearLayout.LayoutParams(dp(64), -1));
        page.addView(header, new LinearLayout.LayoutParams(-1, dp(48)));
        body = TvUiTheme.row(context); body.setBaselineAligned(false); body.setGravity(Gravity.TOP);
        body.setTag("study:body");
        LinearLayout.LayoutParams main = new LinearLayout.LayoutParams(-1, 0, 1); main.topMargin = dp(14);
        page.addView(body, main);
        left = TvUiTheme.column(context); left.setPadding(dp(22), dp(14), dp(22), dp(14));
        theme.background(left, SURFACE, LINE, 1, 24);
        body.addView(left, new LinearLayout.LayoutParams(0, -1, 1.2f));
        choices = TvUiTheme.column(context);
        LinearLayout.LayoutParams right = new LinearLayout.LayoutParams(0, -1, 1); right.leftMargin = dp(22);
        body.addView(choices, right);
        footer = TvUiTheme.row(context);
        LinearLayout.LayoutParams bottom = new LinearLayout.LayoutParams(-1, dp(54)); bottom.topMargin = dp(12);
        page.addView(footer, bottom);
        status = fit("", 18, 15); status.setTag("study:audio-status"); theme.textColor(status, MUTED);
        status.setVisibility(View.INVISIBLE);
        footer.addView(status, new LinearLayout.LayoutParams(0, -1, 1));
        TvUiTheme.enter(body);
    }
    private void render() {
        if (closed || paused) return;
        try {
            if (review != null) { showReview(); return; }
            if (demo) { renderDemo(); return; }
            if (session == null) session = repository.ensureSession();
            List<VocabularyCatalog.Item> pending = repository.pendingIntroductions(session.id);
            if (!pending.isEmpty()) {
                showIntroduction(pending.get(0), pending.size() == 1);
                return;
            }
            LearningState.Task task = repository.currentTask(session.id);
            if (task == null) { finishRound(); return; }
            session = repository.currentSession();
            if (session == null || task == null) throw new IllegalStateException("任务已更新，请重试");
            showQuestion(task);
        } catch (RuntimeException error) { failure(error); }
    }

    private void showIntroduction(VocabularyCatalog.Item value, boolean last) {
        reset("认识新词", demo ? 0 : session.completedTasks, demo ? 3 : session.taskCount);
        introItem = value;
        detail(value);
        addCardArtwork(value);
        addReplay(value, Playback.WORD_AND_SENTENCE);
        nextAction = () -> {
            if (preparing || transitioning || submitting || paused || closed) return;
            submitting = true;
            try {
                if (demo) demoIntroduced++;
                else repository.confirmIntroduction(session.id, value.id);
                transitionNext();
            } catch (RuntimeException error) { failure(error); }
        };
        introAdvance = footerButton(last ? "开始答题  →" : "下一个词  →", true, () -> nextAction.run(), 170);
        introAdvance.setTag("study:intro-next");
        if (preparing) lockPreparation();
        else {
            introAdvance.requestFocus();
            if (repository.settings().autoSpeak) play(value, Playback.WORD_AND_SENTENCE);
        }
    }

    private VocabularyCatalog.Item item(LearningState.Task task) {
        VocabularyCatalog.Item value = repository.curriculum().get(task.itemId);
        if (value == null) throw new IllegalStateException("课程内容缺失，请家长检查");
        return value;
    }
    private void showQuestion(LearningState.Task task) {
        String label = demo ? "体验" : (task.correction ? "错题再练" : session.stage);
        reset(label, demo ? demoIndex : session.completedTasks, demo ? 3 : session.taskCount);
        active = task; VocabularyCatalog.Item value = item(task);
        if (task.correction && task.correctionAttempts >= 2) {
            showGuided(task); if (preparing) lockPreparation(); return;
        }
        boolean listening = "LISTEN".equals(task.type);
        if (listening) {
            fixedText(left, "听一听", 32, 26, 60);
            left.addView(new LearningMascotView(context, theme), new LinearLayout.LayoutParams(-1, 0, 1));
            fixedText(left, "♪  ♪  ♪", 32, 26, 58);
        } else if ("SENTENCE".equals(task.type)) {
            fixedText(left, "补全句子", 24, 20, 38);
            String blank = value.example.replaceFirst("(?i)(?<![a-z])" + Pattern.quote(value.word) + "(?![a-z])", "____");
            TextView sentence = fit(blank, 28, 19); sentence.setTag("study:example");
            left.addView(sentence, new LinearLayout.LayoutParams(-1, 0, 1));
            fixedText(left, "填入表示「" + value.meaning + "」的词", 22, 17, 74);
        } else if ("CONTEXT".equals(task.type)) {
            addWord(value, 35, 24, 56);
            TextView sentence = fit(highlight(value.example, value.word), 28, 19); sentence.setTag("study:example");
            left.addView(sentence, new LinearLayout.LayoutParams(-1, 0, 1));
            fixedText(left, "这里的意思是？", 22, 19, 44);
        } else {
            addWord(value, 50, 26, 78);
            left.addView(new LearningMascotView(context, theme), new LinearLayout.LayoutParams(-1, 0, 1.1f));
            fixedText(left, "选出词义", 22, 19, 40);
        }
        for (int n = 0; n < task.options.length; n++) {
            final int index = n;
            Button option = theme.button(optionText(task, n, (char) ('A' + n) + "   "), false, () -> answer(task, index, false));
            option.setTag("study:option:" + n); option.setGravity(Gravity.CENTER_VERTICAL | Gravity.LEFT);
            option.setId(View.generateViewId());
            option.setAutoSizeTextTypeUniformWithConfiguration(18, 27, 1, TypedValue.COMPLEX_UNIT_SP);
            LinearLayout.LayoutParams slot = new LinearLayout.LayoutParams(-1, 0, 1); if (n > 0) slot.topMargin = dp(10);
            choices.addView(option, slot); answers.add(option); option.setEnabled(!listening);
        }
        if (!"SENTENCE".equals(task.type)) addReplay(value, questionPlayback(task));
        secondary = footerButton(task.correction ? "看提示 →" : "不认识 →", false, () -> answer(task, (task.correct + 1) % task.options.length, true), 150);
        secondary.setTag("study:unknown"); secondary.setEnabled(!listening);
        verticalChoices();
        status.setText("← 重听 · → 不认识");
        if (!listening) answers.get(0).requestFocus(); else root.requestFocus();
        if (preparing) lockPreparation();
        else playQuestionAutomatically(task, value);
    }
    private Playback questionPlayback(LearningState.Task task) {
        if ("LISTEN".equals(task.type)) return Playback.LISTENING;
        return "CONTEXT".equals(task.type) ? Playback.WORD_AND_SENTENCE : Playback.WORD;
    }
    private void playQuestionAutomatically(LearningState.Task task, VocabularyCatalog.Item value) {
        if ("SENTENCE".equals(task.type)) return;
        Playback playback = questionPlayback(task);
        if (playback == Playback.LISTENING || repository.settings().autoSpeak) play(value, playback);
    }
    private CharSequence optionText(LearningState.Task task, int option, String prefix) {
        String label = prefix + task.options[option];
        if (!"LISTEN".equals(task.type) && !"SENTENCE".equals(task.type)) return label;
        VocabularyCatalog.Item word = repository.curriculum().findWord(item(task).stage, task.options[option]);
        if (word == null || word.ipa.isEmpty()) return label;
        SpannableString text = new SpannableString(label + "\n" + word.ipa);
        text.setSpan(new RelativeSizeSpan(.84f), label.length() + 1, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return text;
    }

    private void lockPreparation() {
        for (Button answer : answers) answer.setEnabled(false);
        for (int n = 0; n < footer.getChildCount(); n++)
            if (footer.getChildAt(n) instanceof Button) footer.getChildAt(n).setEnabled(false);
        root.requestFocus();
    }
    private CharSequence highlight(String sentence, String word) {
        SpannableString text = new SpannableString(sentence);
        Matcher matcher = Pattern.compile(Pattern.quote(word), Pattern.CASE_INSENSITIVE).matcher(sentence);
        if (matcher.find()) {
            text.setSpan(theme.accentSpan(), matcher.start(), matcher.end(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            text.setSpan(new StyleSpan(android.graphics.Typeface.BOLD), matcher.start(), matcher.end(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        return text;
    }
    private Button footerButton(String title, boolean primary, Runnable action, int width) {
        Button button = theme.button(title, primary, () -> { if (!preparing) action.run(); }); button.setTextSize(18);
        button.setId(View.generateViewId());
        button.setNextFocusUpId(button.getId()); button.setNextFocusDownId(button.getId());
        button.setNextFocusLeftId(button.getId()); button.setNextFocusRightId(button.getId());
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(dp(width), -1); size.leftMargin = dp(10);
        footer.addView(button, size); return button;
    }
    private void addReplay(VocabularyCatalog.Item value, Playback playback) {
        replayAction = () -> play(value, playback);
        replayButton = footerButton("← 重听", false, () -> replayAction.run(), 150);
        replayButton.setTag("study:replay");
        // The left key invokes this shortcut directly; keep answer navigation on the right-hand action.
        replayButton.setFocusable(false);
    }
    private void verticalChoices() {
        for (int n = 0; n < answers.size(); n++) {
            Button answer = answers.get(n);
            answer.setNextFocusUpId(answers.get(Math.max(0, n - 1)).getId());
            answer.setNextFocusDownId(n + 1 < answers.size() ? answers.get(n + 1).getId() : secondary.getId());
            answer.setNextFocusLeftId(answer.getId()); answer.setNextFocusRightId(answer.getId());
        }
        secondary.setNextFocusUpId(answers.get(answers.size() - 1).getId());
    }
    private void play(VocabularyCatalog.Item value, Playback playback) {
        if (closed || paused || preparing || transitioning) return;
        final long token = generation;
        boolean required = playback == Playback.LISTENING;
        ParentSettings settings = repository.settings();
        PronunciationCatalog clips = PronunciationCatalog.get(context);
        String word = clips.word(value, settings.pronunciationAccent);
        String sentence = playback == Playback.WORD_AND_SENTENCE ? clips.sentence(value, settings.pronunciationAccent) : null;
        if (autoAdvance) handler.removeCallbacks(autoNext);
        if (replayButton != null) replayButton.setText("← 播放中");
        status.setText("♪ … · ← 重听");
        audio.play(word, sentence, settings.volume, success -> {
            if (closed || paused || token != generation) return;
            if (replayButton != null) replayButton.setText(success ? "← 重听" : "← 重试");
            status.setText(success ? (review != null ? "← / 确认 重听" : nextAction != null ? "← 重听 · → 下一个" : "← 重听 · → 不认识") : "发音不可用 · ← 重试");
            if (success && required && !submitting) {
                heard = true; audioFailed = false;
                for (Button answer : answers) answer.setEnabled(true);
                if (secondary != null) { secondary.setEnabled(true); secondary.setText(active.correction ? "看提示 →" : "不认识 →"); }
                if (root.findFocus() == root || root.findFocus() == null) answers.get(0).requestFocus();
            } else if (!success && required && !submitting && !heard) {
                audioFailed = true; secondary.setEnabled(true); secondary.setText("换文字题 →"); secondary.requestFocus();
            }
            if (autoAdvance) handler.postDelayed(autoNext, 400);
        });
    }
    private void answer(LearningState.Task task, int choice, boolean unknown) {
        if (closed || paused || preparing || submitting) return;
        if (audioFailed && unknown) {
            try {
                if (demo) {
                    LessonPlanner.Question text = LessonPlanner.question(item(task), repository.curriculum().stage(item(task).stage), 0, new Random(43));
                    task.type = text.type; task.options = text.options; task.correct = text.correct; showQuestion(task);
                } else { repository.useTextFallback(session.id, task.id); render(); }
            } catch (RuntimeException e) { failure(e); }
            return;
        }
        if ("LISTEN".equals(task.type) && !heard) return;
        submitting = true; audio.stop();
        for (Button answer : answers) answer.setEnabled(false);
        if (secondary != null) secondary.setEnabled(false);
        try {
            VocabularyCatalog.Item value = item(task);
            boolean correct = !unknown && choice == task.correct;
            if (demo) demoIndex++;
            else correct = repository.submitAnswer(session.id, task, choice).correct;
            if (correct) {
                Button selected = answers.get(choice);
                theme.correctAnswer(selected);
                selected.setText(optionText(task, choice, "✓  ")); selected.setAlpha(.6f); selected.animate().alpha(1).setDuration(180).start();
                status.setText("答对啦！"); theme.textColor(status, ACCENT); companion.happy();
                status.setText("答对啦！ · → 下一个");
                nextAction = this::transitionNext;
                secondary.setText("下一个 →"); secondary.setEnabled(true);
                secondary.setOnClickListener(v -> transitionNext());
                autoAdvance = true;
                if ("SENTENCE".equals(task.type)) {
                    TextView sentence = left.findViewWithTag("study:example");
                    sentence.setText(highlight(value.example, value.word));
                    addReplay(value, Playback.WORD_AND_SENTENCE);
                    secondary.bringToFront();
                } else {
                    replayAction = () -> play(value, Playback.WORD_AND_SENTENCE);
                }
            } else {
                detail(value);
                for (int n = 0; n < answers.size(); n++) {
                    Button option = answers.get(n);
                    if (n == task.correct) { theme.correctAnswer(option); option.setText(optionText(task, n, "✓  ")); }
                    else option.setAlpha(.32f);
                }
                clearFooter(unknown ? "← 重听 · 一起记住它" : "← 重听 · 再记一下");
                addReplay(value, Playback.WORD_AND_SENTENCE);
                boolean guided = !demo && task.correction && repository.currentTask(session.id).correctionAttempts >= 2;
                nextAction = () -> {
                    if (guided) try { repository.confirmGuidedCorrection(session.id, task.id); } catch (RuntimeException e) { failure(e); return; }
                    transitionNext();
                };
                status.setText("← 重听 · → 下一个");
                Button next = footerButton(guided || !task.correction ? "记住了  →" : "再试一次  →", true, () -> nextAction.run(), 162); next.setTag("study:advance"); next.requestFocus();
                left.setTranslationX(-dp(5)); left.animate().translationX(0).setDuration(170).start();
            }
            // Successful answers advance after the word and its example have finished.
            play(value, Playback.WORD_AND_SENTENCE);
        } catch (RuntimeException error) { failure(error); }
    }
    private void clearFooter(String text) {
        footer.removeAllViews(); status = fit(text, 18, 15); status.setTag("study:audio-status"); theme.textColor(status, MUTED);
        status.setVisibility(View.INVISIBLE);
        footer.addView(status, new LinearLayout.LayoutParams(0, -1, 1));
    }
    private void transitionNext() {
        if (transitioning || closed || paused) return;
        transitioning = true; autoAdvance = false; handler.removeCallbacks(autoNext); audio.stop();
        body.animate().cancel();
        body.animate().alpha(0).translationX(-dp(26)).setDuration(140).start();
        later(this::render, 150);
    }
    private void addWord(VocabularyCatalog.Item value, int max, int min, int height) {
        TextView word = fit(value.word, max, min);
        word.setTypeface(null, android.graphics.Typeface.BOLD); word.setTag("study:word");
        left.addView(word, new LinearLayout.LayoutParams(-1, dp(height)));
        if (value.ipa.isEmpty()) return;
        TextView ipa = fit(value.ipa, 23, 16);
        ipa.setTag("study:ipa"); theme.textColor(ipa, MUTED);
        left.addView(ipa, new LinearLayout.LayoutParams(-1, dp(40)));
    }

    private void detail(VocabularyCatalog.Item value) {
        left.removeAllViews(); theme.background(left, SURFACE, LINE, 1, 24);
        addWord(value, 35, 24, 58);
        TextView meaning = fit(value.meaning, 25, 18); theme.textColor(meaning, ACCENT);
        left.addView(meaning, new LinearLayout.LayoutParams(-1, dp(64)));
        if (value.naturalExample()) {
            TextView example = fit(highlight(value.example, value.word), 23, 17); example.setTag("study:example");
            left.addView(example, new LinearLayout.LayoutParams(-1, 0, 1));
            if (repository.settings().chineseHints) {
                TextView translation = fit(value.translation, 19, 16); theme.textColor(translation, MUTED);
                left.addView(translation, new LinearLayout.LayoutParams(-1, dp(64)));
            }
        }
    }

    private void addCardArtwork(VocabularyCatalog.Item value) {
        Bitmap bitmap = null;
        if (!value.illustration.isEmpty()) {
            try (InputStream image = context.getAssets().open(value.illustration)) {
                bitmap = BitmapFactory.decodeStream(image);
            } catch (IOException ignored) { /* The word card can be read without the picture. */ }
        }
        if (bitmap == null) {
            choices.addView(new LearningMascotView(context, theme), new LinearLayout.LayoutParams(-1, 0, 1));
            return;
        }
        ImageView artwork = new ImageView(context);
        artwork.setTag("study:illustration");
        artwork.setImageBitmap(bitmap);
        artwork.setScaleType(ImageView.ScaleType.FIT_CENTER);
        artwork.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        choices.addView(artwork, new LinearLayout.LayoutParams(-1, 0, 1));
    }
    private void showGuided(LearningState.Task task) {
        detail(item(task));
        LearningMascotView partner = new LearningMascotView(context, theme); partner.happy(); choices.addView(partner, new LinearLayout.LayoutParams(-1, 0, 1));
        fixedText(choices, "一起记住它", 26, 22, 64);
        clearFooter(""); addReplay(item(task), Playback.WORD_AND_SENTENCE);
        nextAction = () -> {
            if (submitting) return; submitting = true;
            try { repository.confirmGuidedCorrection(session.id, task.id); transitionNext(); } catch (RuntimeException e) { failure(e); }
        };
        status.setText("← 重听 · → 下一个");
        Button confirm = footerButton("我记住了  →", true, () -> nextAction.run(), 170); confirm.setTag("study:advance"); confirm.requestFocus();
    }
    private void later(Runnable action, int delay) {
        final long token = generation;
        handler.postDelayed(() -> { if (!closed && !paused && token == generation) action.run(); }, delay);
    }
    private void finishRound() {
        long granted = repository.completeAndGrant(session.id);
        LearningState.Snapshot state = repository.snapshot();
        result(granted > 0 ? "+ " + TvUiTheme.minutes(granted) : "本轮完成", state);
    }
    private void showReview() {
        reset(review.stage + " 词卡", 0, 1); detail(review);
        addCardArtwork(review);
        fixedText(choices, review.topic, 23, 18, 54);
        clearFooter(""); addReplay(review, Playback.WORD_AND_SENTENCE);
        status.setText("← / 确认 重听"); root.requestFocus();
        if (repository.settings().autoSpeak) play(review, Playback.WORD_AND_SENTENCE);
    }
    private void result(String title, LearningState.Snapshot state) {
        preparing = false;
        int total = demo ? 3 : session.taskCount;
        reset(demo ? "体验完成" : "本轮完成", total, total); companion.happy();
        LearningMascotView partner = new LearningMascotView(context, theme); partner.happy(); left.addView(partner, new LinearLayout.LayoutParams(-1, -1));
        TextView headline = fit(title, 40, 28); theme.textColor(headline, ACCENT); headline.setTypeface(null, android.graphics.Typeface.BOLD);
        choices.addView(headline, new LinearLayout.LayoutParams(-1, 0, 1));
        String summary = demo ? "" : "本轮可看 " + TvUiTheme.duration(state.balanceMs) + "\n今日还可看 " + TvUiTheme.minutes(state.dailyRemainingMs);
        choices.addView(fit(summary, 23, 19), new LinearLayout.LayoutParams(-1, 0, 1));
        String reason = demo ? "" : (state.dailyRemainingMs == 0 ? "今天的观看时间用完啦" : (!repository.hasPin() ? "请家长先设置 PIN" : ""));
        fixedText(choices, reason, 18, 15, 44);
        clearFooter("");
        if (demo) { status.setText("体验完成 · 按返回键退出"); root.requestFocus(); LearningMascotView.celebrate(root); return; }
        Button home = footerButton("回到学习首页", false, () -> {
            if (submitting) return; submitting = true; pauseAudio(); onHome.run();
        }, 210); home.setTag("study:home");
        boolean canWatch = state.balanceMs > 0 && state.dailyRemainingMs > 0 && repository.hasPin();
        Button done = footerButton("继续观看  →", true, () -> {
            if (submitting) return; submitting = true;
            try {
                LearningState.Snapshot current = repository.snapshot();
                if (current.balanceMs > 0 && current.dailyRemainingMs > 0 && repository.hasPin()) { pauseAudio(); onFinished.run(); }
                else { submitting = false; result(title, current); }
            } catch (RuntimeException error) { failure(error); }
        }, 210); done.setTag("study:finish"); done.setEnabled(canWatch);
        home.setNextFocusRightId(done.getId()); done.setNextFocusLeftId(home.getId());
        home.setNextFocusDownId(done.getId()); done.setNextFocusUpId(home.getId());
        (canWatch ? done : home).requestFocus(); LearningMascotView.celebrate(root);
    }
    private void renderDemo() {
        if (demoIndex >= 3) { result("体验完成！", null); return; }
        List<VocabularyCatalog.Item> items = repository.curriculum().stage(repository.settings().stage);
        if (items.size() < 3) throw new IllegalStateException("课程尚未准备好");
        if (demoWords.isEmpty()) {
            for (String spelling : new String[]{"book", "classroom"}) {
                VocabularyCatalog.Item sample = repository.curriculum().findWord(items.get(0).stage, spelling);
                if (sample != null) demoWords.add(sample);
            }
            for (VocabularyCatalog.Item candidate : items) {
                if (demoWords.size() == 2) break;
                if (!demoWords.contains(candidate)) demoWords.add(candidate);
            }
        }
        if (demoIntroduced < demoWords.size()) {
            showIntroduction(demoWords.get(demoIntroduced), demoIntroduced + 1 == demoWords.size());
            return;
        }
        VocabularyCatalog.Item value = demoWords.get(demoIndex % demoWords.size());
        LessonPlanner.Question q = LessonPlanner.question(value, items, demoIndex, new Random(43 + demoIndex));
        LearningState.Task task = new LearningState.Task(); task.id = "demo_" + demoIndex; task.itemId = value.id;
        task.type = q.type; task.prompt = q.prompt; task.options = q.options; task.correct = q.correct; task.explanation = q.explanation;
        showQuestion(task);
    }
    private void failure(RuntimeException error) {
        if (closed) return;
        preparing = false;
        reset("需要一点帮助", 0, 1);
        fixedText(left, "暂时无法继续", 30, 24, 76);
        String message = error.getMessage() == null ? "请家长检查课程或存储" : error.getMessage();
        left.addView(fit(message, 23, 18), new LinearLayout.LayoutParams(-1, 0, 1));
        choices.addView(new LearningMascotView(context, theme), new LinearLayout.LayoutParams(-1, -1));
        clearFooter("进度已保留"); Button retry = footerButton("重试", true, this::render, 170); retry.requestFocus();
    }
    private static final class Trail extends View {
        final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        final int done, total;
        final TvUiTheme theme;
        Trail(Context c, TvUiTheme theme, int done, int total) { super(c); this.theme = theme; this.done = done; this.total = total; setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO); }
        @Override protected void onDraw(Canvas c) {
            float inset = TvUiTheme.dp(getContext(), 16), width = getWidth() - inset * 2, y = getHeight() / 2f;
            paint.setStrokeWidth(TvUiTheme.dp(getContext(), 3)); paint.setColor(theme.color(LINE));
            c.drawLine(inset, y, getWidth() - inset, y, paint);
            int count = Math.min(total, 10);
            for (int n = 0; n < count; n++) {
                float x = inset + (count == 1 ? width / 2 : n * width / (count - 1));
                paint.setColor(theme.color(n < Math.ceil(done * count / (float) total) ? ACCENT : LINE));
                c.drawCircle(x, y, TvUiTheme.dp(getContext(), n == Math.min(done, count - 1) ? 7 : 5), paint);
            }
        }
    }
}
