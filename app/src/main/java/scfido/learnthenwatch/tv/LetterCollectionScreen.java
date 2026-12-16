package scfido.learnthenwatch.tv;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.pm.PackageManager;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

import static scfido.learnthenwatch.tv.TvUiTheme.Role.*;
import static scfido.learnthenwatch.tv.LetterSampleStore.ALPHABET;

/** A–Z quick rounds and reviewed spelling groups share one foreground microphone per hold. */
final class LetterCollectionScreen implements LetterRecording.Listener {
    static final int MICROPHONE_PERMISSION = 610;
    private static final int PREPARE_SECONDS = 3;
    private static final ExecutorService STORAGE = Executors.newSingleThreadExecutor();
    private final Activity activity;
    private final LetterSampleStore store;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable timer = this::tick;
    private final Runnable overlayTimeout = this::overlayTimeout;
    private final boolean hasXiaomiAssistant;
    private final Button record, choose, replay, redo, export, clear, mode, speaker, skip, inspect, multiple;
    private final TextView prompt, progress, status;
    private LetterSampleStore.Session session = new LetterSampleStore.Session(1);
    private SpellingPlan.Progress training = new SpellingPlan.Progress();
    private SpellingPlan task = training.first(1, SpellingPlan.Type.LIGHT); // null for A–Z
    private SpellingRound round;
    private boolean loaded, multipleRequested;
    private int[] counts = new int[ALPHABET.length()];
    private final StringBuilder missed = new StringBuilder();
    private String sequence = "", missingNext = "", previousResult = "";
    private int firstLetter, position;
    private long deadline;
    private boolean interacted, busy, closed, paused, covered, assistantReturn, finished;
    private boolean micReady, preparing, retrying, permissionPending, permissionAnswered;
    private LetterRecording recording;
    private LetterRecording.Clip lastTake;
    private Path lastSample;
    private AudioTrack player;
    private XiaomiVoiceAssistant watching;
    private AlertDialog dialog;

    LetterCollectionScreen(Activity activity, TvUiTheme theme, LinearLayout content, BiConsumer<View, String> register,
                           LetterSampleStore store) {
        this.activity = activity;
        this.store = store;
        hasXiaomiAssistant = XiaomiVoiceAssistant.isEnabled(activity);
        LinearLayout card = theme.card(ACCENT_SURFACE);
        prompt = theme.title("", 48);
        prompt.setTag("voice:prompt");
        card.addView(prompt);
        progress = theme.text("", 17, MUTED);
        progress.setTag("voice:progress");
        TvUiTheme.add(card, progress, 3);
        status = theme.text(recordingGuide(), 19, TEXT);
        status.setTag("voice:status");
        TvUiTheme.add(card, status, 5);
        TvUiTheme.add(content, card, 10);
        record = theme.button("", true, this::toggleRecording);
        multiple = theme.button("一次连读多组", false, () -> requestStart(false, true));
        inspect = theme.button("选择要核对的组", false, this::chooseGroup);
        choose = theme.button("选择起始字母", false, this::chooseFirst);
        replay = theme.button("回听上一条", false, this::togglePlayback);
        redo = theme.button("", false, () -> requestStart(task == null));
        skip = theme.button("", false, this::skipTask);
        mode = theme.button("", false, this::chooseTask);
        speaker = theme.button("", false, this::chooseSpeaker);
        export = theme.button("导出全部样本（ZIP）", false, this::exportSamples);
        clear = theme.button("清除采集录音", false, this::confirmClear);
        Button[] buttons = {record, multiple, inspect, replay, redo, skip, mode, choose, speaker, export, clear};
        String[] keys = {"record", "multiple", "inspect", "replay", "redo", "skip", "mode", "choose", "speaker", "export", "clear"};
        for (int i = 0; i < buttons.length; i++) {
            TvUiTheme.add(content, buttons[i], 6);
            register.accept(buttons[i], "voice:" + keys[i]);
        }
        refresh();
        loadCounts();
    }

    private String recordingGuide() {
        if (hasXiaomiAssistant && !PlaybackAccessService.isConnected()) return serviceUnavailable();
        if (light()) return "开始后按住语音键，看到「请读」就读。自动换组，提示结束再松开。";
        if (task != null && task.type == SpellingPlan.Type.NOISE) return "按住语音键，按提示录制环境声，请勿说话。";
        String start = hasXiaomiAssistant ? "开始后按住语音键，等小爱收起。" : "开始后按住遥控器语音键。";
        return start + (task == null ? "每 3 秒读一个字母。" : "看到「请读」后逐个读字母。");
    }

    private boolean light() { return task != null && task.type == SpellingPlan.Type.LIGHT; }

    private String serviceUnavailable() {
        String version = BuildConfig.DEBUG ? "调试版" : "当前版本";
        return version + "的无障碍服务未连接，无法收起小爱。请为本版本启用「观看管控」。";
    }

    private char letter() {
        if (retrying) return lastTake.label.charAt(0);
        if (!sequence.isEmpty()) return sequence.charAt(position);
        return missingNext.isEmpty() ? ALPHABET.charAt(firstLetter) : missingNext.charAt(0);
    }

    private void loadCounts() {
        STORAGE.execute(() -> {
            try {
                int[] saved = store.counts();
                SpellingPlan.Progress savedTasks = store.progress();
                main.post(() -> {
                    if (closed) return;
                    counts = saved;
                    training = savedTasks;
                    if (!loaded && light()) task = training.first(session.speaker, task.type);
                    loaded = true;
                    if (!interacted) {
                        for (int i = 0; i < counts.length; i++) if (counts[i] < counts[firstLetter]) firstLetter = i;
                    }
                    refresh();
                });
            } catch (IOException error) {
                main.post(() -> { if (!closed) status.setText("读取样本数失败，请重新进入采集页。"); });
            }
        });
    }

    private void refresh() {
        boolean active = recording != null;
        boolean idle = !active && !permissionPending;
        int total = 0, covered = 0;
        for (int count : counts) {
            total += count;
            if (count > 0) covered++;
        }
        record.setEnabled(active || (idle && !busy));
        boolean settings = idle && round == null;
        mode.setText("切换任务 · " + (task == null ? "A–Z 连录" : task.type.title));
        speaker.setText("切换录音人 · 孩子 " + session.speaker);
        show(mode, settings && loaded);
        show(speaker, settings && loaded);
        show(choose, settings && task == null);
        int all = total + training.total();
        export.setText("导出全部样本（ZIP） · " + all + " 条");
        show(export, settings && all > 0);
        show(clear, settings && all > 0);
        boolean canHold = settings && task != null && !light() && task.type != SpellingPlan.Type.NOISE;
        if (canHold) {
            List<SpellingPlan> next = training.groups(session.speaker, task, true);
            canHold = next.size() > 1;
            multiple.setText("一次连读 " + estimate(next));
        }
        show(multiple, canHold);
        show(inspect, idle && round != null && round.size() > 1);
        show(skip, idle && task != null && (round == null ? !light() : round.current().clip != null));
        if (task != null) {
            refreshTask(active, idle);
            return;
        }
        prompt.setTextSize(48);
        char label = letter();
        if (active) prompt.setText((preparing ? "准备读　" : "请读　") + label);
        else if (finished && !retrying) prompt.setText("本轮结束");
        else prompt.setText((sequence.isEmpty() ? "起始字母　" : "接下来　") + label);
        String step = retrying ? "重录 " + label + "　·　" : sequence.isEmpty() ? "" :
                "第 " + (position + 1) + "/" + sequence.length() + " 个　·　";
        String overall = "孩子 " + session.speaker + "　·　全家连录 " + covered + "/26 个字母，共 " + total + " 条";
        progress.setText(step + (active && !retrying && !previousResult.isEmpty() ? previousResult : overall));
        if (active) record.setText("暂停录音");
        else if (!sequence.isEmpty()) record.setText("继续录音 · " + label);
        else if (!missingNext.isEmpty()) record.setText("补录漏掉的 " + missingNext.length() + " 个字母");
        else record.setText(finished ? "再录一轮" : "开始连续录音");
        show(replay, idle && lastTake != null);
        show(redo, idle && lastTake != null);
        if (lastTake != null) {
            if (player == null) replay.setText("回听上一条 · " + lastTake.label);
            redo.setText("重录上一条 · " + lastTake.label);
        }
    }

    private void refreshTask(boolean active, boolean idle) {
        SpellingPlan cue = round == null ? task : round.current().prompt;
        boolean reviewing = !active && round != null;
        boolean batch = round != null && round.size() > 1;
        boolean continuous = active && round.continuous();
        boolean noise = cue.type == SpellingPlan.Type.NOISE;
        int target = task.type.target;
        int count = training.count(session.speaker, task.type);
        boolean complete = light() && round == null && count > 0 && count % target == 0;
        String prefix;
        if (!active) prefix = reviewing ? "核对" : "待录";
        else if (preparing) prefix = "准备";
        else prefix = noise ? "请录" : "请读";
        prompt.setTextSize(cue.label.length() > 7 ? 31 : 40);
        prompt.setText(complete ? "轻量连读完成" : prefix + "　" + cue.display());
        String step = light() ? "第 " + (task.number % target / SpellingPlan.GROUPS + 1) + "/" +
                target / SpellingPlan.GROUPS + " 轮" : "第 " + (task.number / target + 1) + " 轮";
        String details = step + " · 已保存 " + count % target + "/" + target;
        if (complete) details = "6/6 轮 · 已保存 " + count + " 组";
        if (batch) {
            details = "第 " + (round.index() + 1) + "/" + round.size() + " 组 · " +
                    (reviewing ? "可保存 " + round.accepted() + " 组" : step);
        }
        progress.setText("孩子 " + session.speaker + " · " + task.type.title + " · " + details);
        if (active) {
            if (continuous) record.setText("提前结束 · 舍弃当前组");
            else record.setText(preparing ? "取消本条" : "结束本条，核对录音");
        } else if (reviewing) {
            String save = batch ? "确认保存这 " + round.accepted() + " 组" : "确认保存，下一条";
            record.setText(busy ? "正在保存…" : save);
        } else if (light()) {
            List<SpellingPlan> next = training.groups(session.speaker, task, true);
            String action = complete ? "再连读 " : next.size() < SpellingPlan.GROUPS ? "补录 " : "开始连读 ";
            record.setText(loaded ? action + estimate(next) : "正在读取任务…");
        } else record.setText("开始录这一条");
        show(replay, idle && reviewing && round.current().clip != null);
        show(redo, idle && reviewing);
        if (player == null) replay.setText(batch ? "回听第 " + (round.index() + 1) + " 组" : "回听本条");
        redo.setText(batch ? "重录第 " + (round.index() + 1) + " 组" : "重新录这一条");
        skip.setText(!reviewing ? "跳过，稍后补录" : batch ? "舍弃当前组" : "放弃本条，稍后补录");
    }

    private static String estimate(List<SpellingPlan> prompts) {
        int seconds = PREPARE_SECONDS;
        for (SpellingPlan item : prompts) seconds += SpellingRound.groupSeconds(item);
        return prompts.size() + " 组 · 约 " + seconds + " 秒";
    }

    private void show(Button button, boolean visible) {
        button.setVisibility(visible ? View.VISIBLE : View.GONE);
        button.setEnabled(visible && !busy);
        button.setFocusable(visible && !busy);
    }

    private void chooseTask() {
        SpellingPlan.Type[] types = SpellingPlan.Type.values();
        String[] options = new String[types.length + 1];
        options[0] = "A–Z 连录 · 每 3 秒自动保存";
        for (int i = 0; i < types.length; i++) {
            SpellingPlan.Type type = types[i];
            int count = training.count(session.speaker, type);
            if (type == SpellingPlan.Type.LIGHT) {
                options[i + 1] = type.title + "　每轮 5 组 · 已保存 " + count + " 组";
                continue;
            }
            String rounds = count < type.target ? "" : "已完成 " + count / type.target + " 轮　";
            options[i + 1] = type.title + "　" + rounds + count % type.target + " / " + type.target;
        }
        select("孩子 " + session.speaker + " · 选择任务", options, task == null ? 0 : task.type.ordinal() + 1,
                which -> switchTo(which == 0 ? null : types[which - 1], session.speaker));
    }

    private void chooseSpeaker() {
        String[] options = new String[99];
        for (int i = 0; i < options.length; i++) options[i] = "孩子 " + (i + 1);
        select("同一个孩子请沿用相同编号", options, session.speaker - 1,
                which -> switchTo(task == null ? null : task.type, which + 1));
    }

    private void switchTo(SpellingPlan.Type type, int child) {
        if (child != session.speaker) session = new LetterSampleStore.Session(child);
        task = type == null ? null : training.first(child, type);
        sequence = missingNext = "";
        finished = false;
        lastTake = null;
        lastSample = null;
        status.setText(recordingGuide());
    }

    private void chooseGroup() {
        String[] options = new String[round.size()];
        for (int i = 0; i < options.length; i++) {
            SpellingRound.Group group = round.group(i);
            options[i] = (i + 1) + "　" + group.prompt.display() + "　" +
                    (group.clip == null ? "待补录" : duration(group.clip));
        }
        select("核对录音 · 选择一组", options, round.index(), which -> {
            round.select(which);
            status.setText(round.current().clip == null ? "这组没有录音，可重录或保存其他组。" : "可回听、重录或舍弃当前组。");
        });
    }

    private void skipTask() {
        stopPlayback();
        if (round != null) {
            round.discard();
            if (round.accepted() > 0) {
                status.setText("已舍弃这一组，其他录音仍可保存。");
                refresh();
                record.requestFocus();
                return;
            }
            round = null;
        }
        if (light()) {
            status.setText("没有保存录音。按确认重新开始。");
            refresh();
            record.requestFocus();
            return;
        }
        SpellingPlan next = training.next(session.speaker, task);
        status.setText(task.number == next.number ? "本轮只剩这一条，可以切换任务稍后再录。" : "已跳过，稍后会再提示。");
        task = next;
        refresh();
        record.requestFocus();
    }

    private void chooseFirst() {
        String[] letters = new String[ALPHABET.length()];
        for (int i = 0; i < letters.length; i++) letters[i] = String.valueOf(ALPHABET.charAt(i));
        select("选择起始字母", letters, ALPHABET.indexOf(letter()), which -> {
            firstLetter = which;
            sequence = missingNext = "";
            finished = false;
            status.setText(recordingGuide());
        });
    }

    private void select(String title, String[] options, int selected, IntConsumer onSelect) {
        if (closed || paused || busy || recording != null || permissionPending) return;
        stopPlayback();
        dialog = new AlertDialog.Builder(activity).setTitle(title)
                .setSingleChoiceItems(options, selected, (choice, which) -> {
                    interacted = true;
                    onSelect.accept(which);
                    choice.dismiss();
                    refresh();
                    if (round == null) record.requestFocus();
                    else if (round.current().clip != null) replay.requestFocus();
                    else redo.requestFocus();
                }).setNegativeButton("取消", null).show();
        dialog.getListView().requestFocus();
        dialog.getListView().setSelection(selected);
    }

    private void toggleRecording() {
        if (closed || paused || permissionPending) return;
        if (task != null) {
            if (busy || !loaded) return;
            if (recording != null) {
                if (round.continuous()) finishRound("已提前结束，当前组未保存。");
                else if (preparing) failed("已取消，当前任务未保存。");
                else finishTask();
            } else if (round != null) saveTask();
            else requestStart(false);
            return;
        }
        if (recording == null) { requestStart(false); return; }
        boolean wasRedo = retrying;
        stopMicrophone();
        retrying = false;
        if (busy) status.setText("已暂停。正在保存刚读完的字母。");
        else status.setText(wasRedo ? "重录已暂停，原录音已保留。" : "已暂停。继续时会重新提示当前字母。");
        refresh();
    }

    private void requestStart(boolean redoLast) {
        requestStart(redoLast, false);
    }

    private void requestStart(boolean redoLast, boolean multipleGroups) {
        if (closed || paused || busy || permissionPending || recording != null || (redoLast && lastTake == null)) return;
        interacted = true;
        stopPlayback();
        if (hasXiaomiAssistant && !PlaybackAccessService.isConnected()) {
            status.setText(serviceUnavailable());
            return;
        }
        retrying = redoLast;
        multipleRequested = multipleGroups;
        if (activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            startMicrophone();
            return;
        }
        permissionPending = true;
        permissionAnswered = false;
        status.setText("允许使用麦克风后会自动开始倒计时。");
        refresh();
        activity.requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, MICROPHONE_PERMISSION);
    }

    void permissionResult() {
        if (closed || !permissionPending) return;
        permissionAnswered = true;
        if (!paused) finishPermissionRequest();
    }

    private void finishPermissionRequest() {
        permissionPending = permissionAnswered = false;
        if (activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            startMicrophone();
        } else {
            retrying = false;
            status.setText("请在电视的应用权限设置中允许使用麦克风，再开始采集。");
            refresh();
            record.requestFocus();
        }
    }

    private void startMicrophone() {
        PlaybackAccessService service = PlaybackAccessService.instance;
        if (hasXiaomiAssistant && service == null) {
            failed(serviceUnavailable());
            return;
        }
        beginSession(new LetterRecording(this), hasXiaomiAssistant ? service.voiceAssistant() : null);
    }

    void beginSession(LetterRecording input, XiaomiVoiceAssistant assistant) {
        if (closed || paused || busy || recording != null) return;
        interacted = true;
        if (task != null) {
            if (round == null)
                round = new SpellingRound(training.groups(session.speaker, task, multipleRequested));
            multipleRequested = false;
        } else if (!retrying && sequence.isEmpty()) {
            sequence = missingNext.isEmpty() ? ALPHABET.substring(firstLetter) + ALPHABET.substring(0, firstLetter) : missingNext;
            missingNext = "";
            position = 0;
            missed.setLength(0);
            previousResult = "";
            finished = false;
        }
        recording = input;
        preparing = true;
        micReady = false;
        watching = assistant;
        if (watching != null) watching.watch(recording, this::assistantResult);
        prompt.setKeepScreenOn(true);
        status.setText("正在打开麦克风…");
        refresh();
        record.requestFocus();
        recording.start();
    }

    private void assistantResult(boolean accepted) {
        if (!accepted) {
            failed(PlaybackAccessService.isConnected()
                    ? "未能收起小爱，请关闭弹窗后继续录音。" : serviceUnavailable());
        } else if (covered) {
            assistantReturn = true;
        } else {
            // An accessibility event alone can identify an overlay on some firmware.
            interruptCue();
            refresh();
            continueTiming();
        }
    }

    @Override public void ready() {
        micReady = true;
        continueTiming();
    }

    private void continueTiming() {
        if (closed || paused || covered || recording == null || !micReady || busy) return;
        if (preparing) startTimer(PREPARE_SECONDS);
        else openPrompt();
    }

    private void openPrompt() {
        preparing = false;
        int seconds = task == null ? LetterRecording.LETTER_SECONDS : round.seconds();
        recording.beginWindow(task == null ? String.valueOf(letter()) : round.current().prompt.label, seconds);
        refresh();
        startTimer(seconds);
    }

    private void startTimer(int seconds) {
        main.removeCallbacks(timer);
        deadline = SystemClock.uptimeMillis() + seconds * 1000L;
        tick();
    }

    private void tick() {
        if (closed || paused || covered || recording == null || busy) return;
        long remaining = deadline - SystemClock.uptimeMillis();
        if (remaining <= 0) {
            if (preparing) openPrompt();
            else if (task != null) finishTask();
            else finishLetter();
            return;
        }
        long seconds = (remaining + 999) / 1000;
        if (preparing) status.setText(seconds + " 秒后开始，请按住语音键等待提示。");
        else if (task != null) {
            int received = recording.receivedSamples();
            String guide;
            if (seconds < round.seconds() && received == 0) guide = "未收到音频，请按住语音键。";
            else if (round.continuous()) guide = round.index() + 1 < round.size()
                    ? "继续按住，到时自动换组。" : "最后一组，到时松开语音键。";
            else guide = (task.type == SpellingPlan.Type.NOISE ? "勿说话，录完" : "读完") + "松开语音键，按确认结束。";
            status.setText(String.format(Locale.ROOT, "剩余 %d 秒 · 已收音 %.1f 秒 · %s",
                    seconds, received / (double) LetterRecording.RATE, guide));
        } else {
            String next = !retrying && position + 1 < sequence.length()
                    ? "下一个 " + sequence.charAt(position + 1) : "读完自动结束";
            status.setText("剩余 " + seconds + " 秒　·　" + next);
        }
        main.postAtTime(timer, deadline - (seconds - 1) * 1000);
    }

    private static String duration(LetterRecording.Clip clip) {
        return String.format(Locale.ROOT, "%.1f 秒", clip.size / (double) LetterRecording.RATE);
    }

    private void finishTask() {
        LetterRecording.Clip take = recording.endWindow();
        String problem = round.capture(take);
        if (take.size > 0 && round.advance()) {
            openPrompt();
            return;
        }
        if (round.continuous() && round.accepted() > 0) {
            int missing = round.size() - round.accepted();
            String summary = missing == 0 ? "可逐组回听，再一起保存。" : "有 " + missing + " 组待补录，可先保存其他组。";
            finishRound("请松开语音键。" + summary);
        } else if (problem != null) {
            finishRound((round.continuous() ? "请松开语音键。" : "") + problem +
                    (round.current().clip == null ? "" : "原录音已保留。"));
        } else {
            String check = task.type == SpellingPlan.Type.NOISE ? "请确认没有说话声。" : "请核对有无读错、漏读或截断。";
            finishRound("录到 " + duration(take) + "，尚未保存。" + check);
        }
    }

    private void finishRound(String message) {
        stopMicrophone();
        // If the timer expires with OK held down, releasing it must not approve the take.
        record.setPressed(false);
        if (round.accepted() == 0) round = null;
        else round.review();
        status.setText(message);
        refresh();
        record.requestFocus();
    }

    private void saveTask() {
        stopPlayback();
        LetterSampleStore.Session owner = session;
        SpellingRound pending = round;
        boolean multi = light() || pending.size() > 1;
        write(() -> pending.save(store, owner), written -> {
            pending.committed(written, training, owner.speaker);
            if (pending.accepted() > 0) {
                task = training.first(owner.speaker, task.type);
                status.setText("已保存 " + written.size() + " 组，剩余录音请检查空间后重试。");
                return;
            }
            round = null;
            SpellingPlan previous = task;
            task = multi ? training.first(owner.speaker, previous.type) : training.next(owner.speaker, previous);
            if (task.number / task.type.target > previous.number / previous.type.target)
                status.setText(light() ? "6 轮全部完成！可以导出录音了。" : "本轮全部保存。可继续下一轮或切换任务。");
            else if (multi) status.setText("已保存 " + written.size() + " 组。可以休息了，下次会从未录的组继续。");
            else status.setText("已保存 " + previous.display() + "。按确认开始下一条。");
        });
    }

    private void finishLetter() {
        LetterRecording.Clip take = recording.endWindow();
        char label = take.label.charAt(0);
        boolean replacement = retrying;
        if (!take.hasSound()) {
            if (replacement) finishRedo("没有收到清晰的声音，已保留原录音。");
            else advance(label, false);
            return;
        }
        Path original = replacement ? lastSample : null;
        LetterSampleStore.Session owner = session;
        write(() -> replacement ? store.replace(label, take.samples, take.size, original)
                        : store.save(owner, label, take.samples, take.size), path -> {
            lastTake = take;
            lastSample = path;
            if (replacement) finishRedo("已更新 " + take.label + " 的录音。");
            else {
                counts[ALPHABET.indexOf(label)]++;
                advance(label, true);
            }
        });
    }

    private void advance(char label, boolean saved) {
        previousResult = label + (saved ? " 已保存" : " 未收到声音");
        if (!saved) missed.append(label);
        position++;
        if (position == sequence.length()) {
            stopMicrophone();
            missingNext = missed.toString();
            String summary = "已保存 " + (sequence.length() - missed.length()) + "/" + sequence.length() + " 条。";
            if (!missingNext.isEmpty()) summary += " 未收到声音：" + missingNext + "。";
            sequence = "";
            finished = true;
            status.setText(summary);
        } else if (recording == null) status.setText("已暂停。继续时从 " + letter() + " 开始。");
        refresh();
        continueTiming();
    }

    private void finishRedo(String message) {
        stopMicrophone();
        retrying = false;
        status.setText(message);
        refresh();
    }

    @Override public void failed(String message) {
        if (round != null) {
            finishRound(message);
            return;
        }
        stopMicrophone();
        retrying = false;
        status.setText(message);
        refresh();
    }

    private void stopMicrophone() {
        main.removeCallbacks(timer);
        main.removeCallbacks(overlayTimeout);
        covered = assistantReturn = false;
        prompt.setKeepScreenOn(false);
        if (watching != null) { watching.stop(recording); watching = null; }
        if (recording != null) { recording.cancel(); recording = null; }
        micReady = false;
    }

    static Path exportDirectory(Context context) throws IOException {
        for (File dir : context.getExternalMediaDirs()) {
            if (dir != null && dir.isDirectory() && dir.canWrite()) return dir.toPath();
        }
        throw new IOException("External media storage unavailable");
    }

    private Path archive() throws IOException { return exportDirectory(activity).resolve(LetterSampleStore.ARCHIVE); }

    private void exportSamples() {
        stopPlayback();
        status.setText("正在导出已保存的样本…");
        write(() -> {
            Path destination = archive();
            return "已导出 " + store.export(destination) + " 条到 " + destination;
        }, status::setText);
    }

    private void confirmClear() {
        stopPlayback();
        dialog = new AlertDialog.Builder(activity).setTitle("清除全部发音样本？")
                .setMessage("将删除所有孩子的连录和训练录音、采集进度及导出的 ZIP。")
                .setNegativeButton("取消", null)
                .setPositiveButton("清除样本", (choice, which) -> {
                    write(() -> {
                        Path destination;
                        try { destination = archive(); }
                        catch (IOException unavailable) { destination = null; }
                        store.clear(destination);
                        return destination != null;
                    }, clearedExport -> {
                        counts = new int[ALPHABET.length()];
                        training = new SpellingPlan.Progress();
                        session = new LetterSampleStore.Session(1);
                        task = training.first(session.speaker, SpellingPlan.Type.LIGHT);
                        firstLetter = 0;
                        sequence = missingNext = "";
                        finished = false;
                        lastTake = null;
                        lastSample = null;
                        status.setText(clearedExport ? "已清除全部发音样本。" : "已清除本机样本。导出存储不可用，请另行删除其中的 ZIP。");
                    });
                }).show();
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).requestFocus();
    }

    private <T> void write(Callable<T> operation, Consumer<T> success) {
        if (busy || closed) return;
        boolean restoreFocus = recording == null;
        busy = true;
        refresh();
        STORAGE.execute(() -> {
            try {
                T value = operation.call();
                main.post(() -> {
                    if (closed) return;
                    busy = false;
                    success.accept(value);
                    refresh();
                    if (!paused && (restoreFocus || activity.getCurrentFocus() == null)) record.requestFocus();
                });
            } catch (Exception error) {
                main.post(() -> {
                    if (closed) return;
                    busy = false;
                    failed("操作失败，请检查电视剩余空间后重试。");
                    if (!paused) record.requestFocus();
                    loadCounts();
                });
            }
        });
    }

    private void togglePlayback() {
        if (player != null) { stopPlayback(); return; }
        LetterRecording.Clip clip = round == null ? lastTake : round.current().clip;
        if (clip == null || busy || recording != null) return;
        try {
            AudioTrack track = new AudioTrack.Builder()
                    .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                    .setAudioFormat(new AudioFormat.Builder().setSampleRate(LetterRecording.RATE)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .setBufferSizeInBytes(clip.size * 2).build();
            player = track;
            if (track.write(clip.samples, 0, clip.size) != clip.size
                    || track.setNotificationMarkerPosition(clip.size) != AudioTrack.SUCCESS)
                throw new IllegalStateException("Could not load the recording for playback");
            track.setPlaybackPositionUpdateListener(new AudioTrack.OnPlaybackPositionUpdateListener() {
                @Override public void onMarkerReached(AudioTrack source) { if (source == player) stopPlayback(); }
                @Override public void onPeriodicNotification(AudioTrack source) {}
            });
            replay.setText("停止回放");
            track.play();
        } catch (RuntimeException error) {
            stopPlayback();
            status.setText("回放失败，请检查电视音量。");
        }
    }

    private void stopPlayback() {
        if (player != null) {
            player.release();
            player = null;
            if (round != null) replay.setText(round.size() > 1 ? "回听第 " + (round.index() + 1) + " 组" : "回听本条");
            else if (lastTake != null) replay.setText("回听上一条 · " + lastTake.label);
        }
    }

    private void interruptCue() {
        main.removeCallbacks(timer);
        recording.endWindow();
        preparing = true;
    }

    void windowFocusChanged(boolean hasFocus) {
        if (!hasFocus && task != null && watching == null && recording != null)
            failed("录音已中断，请重新录制本条。");
        if (closed || watching == null) return;
        if (!hasFocus) {
            if (covered) return;
            covered = true;
            interruptCue();
            status.setText("等待返回采集页…");
            watching.focusLost();
            main.postDelayed(overlayTimeout, 2500);
        } else if (covered && !paused) {
            main.removeCallbacks(overlayTimeout);
            watching.focusRestored();
            covered = assistantReturn = false;
            refresh();
            continueTiming();
        }
    }

    private void overlayTimeout() {
        if (paused) close();
        else failed("录音已暂停，请关闭遮挡采集页的窗口后继续。");
    }

    void pause() {
        paused = true;
        stopPlayback();
        if (permissionPending) return;
        if (watching == null) { close(); return; }
        windowFocusChanged(false);
    }

    boolean resumeSystemDialog() {
        if (closed || !paused) return false;
        paused = false;
        if (permissionPending) {
            if (permissionAnswered) finishPermissionRequest();
            return true;
        }
        if (!assistantReturn) return false;
        if (activity.hasWindowFocus()) windowFocusChanged(true);
        return true;
    }

    void close() {
        closed = true;
        if (dialog != null) { dialog.dismiss(); dialog = null; }
        permissionPending = permissionAnswered = false;
        stopMicrophone();
        stopPlayback();
        round = null;
        lastTake = null;
        lastSample = null;
    }
}
