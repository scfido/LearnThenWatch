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
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

import static scfido.learnthenwatch.tv.TvUiTheme.Role.*;
import static scfido.learnthenwatch.tv.LetterSampleStore.ALPHABET;

/** Timed, foreground-only letter prompts with one microphone stream per round. */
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
    private final Button record, choose, replay, redo, export, clear;
    private final TextView prompt, progress, status;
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
        choose = theme.button("选择起始字母", false, this::chooseFirst);
        replay = theme.button("回听上一条", false, this::togglePlayback);
        redo = theme.button("", false, () -> requestStart(true));
        export = theme.button("导出全部样本（ZIP）", false, this::exportSamples);
        clear = theme.button("清除采集录音", false, this::confirmClear);
        Button[] buttons = {record, choose, replay, redo, export, clear};
        String[] keys = {"record", "choose", "replay", "redo", "export", "clear"};
        for (int i = 0; i < buttons.length; i++) {
            TvUiTheme.add(content, buttons[i], 6);
            register.accept(buttons[i], "voice:" + keys[i]);
        }
        refresh();
        loadCounts();
    }

    private String recordingGuide() {
        if (!hasXiaomiAssistant) return "使用遥控器麦克风时，全程按住语音键。";
        return PlaybackAccessService.isConnected() ? "开始后按住语音键，等小爱收起再跟读。"
                : serviceUnavailable();
    }

    private String serviceUnavailable() {
        String version = BuildConfig.DEBUG ? "调试版" : "当前版本";
        return version + "的无障碍服务未连接，无法收起小爱。请为本版本启用「观看管控」。";
    }

    private char letter() {
        if (retrying) return lastTake.label;
        if (!sequence.isEmpty()) return sequence.charAt(position);
        return missingNext.isEmpty() ? ALPHABET.charAt(firstLetter) : missingNext.charAt(0);
    }

    private void loadCounts() {
        STORAGE.execute(() -> {
            try {
                int[] saved = store.counts();
                main.post(() -> {
                    if (closed) return;
                    counts = saved;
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
        char label = letter();
        if (active) prompt.setText((preparing ? "准备读　" : "请读　") + label);
        else if (finished && !retrying) prompt.setText("本轮结束");
        else prompt.setText((sequence.isEmpty() ? "起始字母　" : "接下来　") + label);
        String step = retrying ? "重录 " + label + "　·　" : sequence.isEmpty() ? "" :
                "第 " + (position + 1) + "/" + sequence.length() + " 个　·　";
        String overall = "已采集 " + covered + "/26 个字母，共 " + total + " 条";
        progress.setText(step + (active && !retrying && !previousResult.isEmpty() ? previousResult : overall));
        if (active) record.setText("暂停录音");
        else if (!sequence.isEmpty()) record.setText("继续录音 · " + label);
        else if (!missingNext.isEmpty()) record.setText("补录漏掉的 " + missingNext.length() + " 个字母");
        else record.setText(finished ? "再录一轮" : "开始连续录音");
        record.setEnabled(active || (idle && !busy));
        show(choose, idle);
        show(replay, idle && lastTake != null);
        show(redo, idle && lastTake != null);
        if (lastTake != null) {
            if (player == null) replay.setText("回听上一条 · " + lastTake.label);
            redo.setText("重录上一条 · " + lastTake.label);
        }
        show(export, idle && total > 0);
        show(clear, idle && total > 0);
    }

    private void show(Button button, boolean visible) {
        button.setVisibility(visible ? View.VISIBLE : View.GONE);
        button.setEnabled(visible && !busy);
        button.setFocusable(visible && !busy);
    }

    private void chooseFirst() {
        if (closed || busy || recording != null) return;
        stopPlayback();
        String[] letters = new String[ALPHABET.length()];
        for (int i = 0; i < letters.length; i++) letters[i] = String.valueOf(ALPHABET.charAt(i));
        dialog = new AlertDialog.Builder(activity).setTitle("选择起始字母")
                .setSingleChoiceItems(letters, ALPHABET.indexOf(letter()), (choice, which) -> {
                    interacted = true;
                    firstLetter = which;
                    sequence = missingNext = "";
                    finished = false;
                    choice.dismiss();
                    status.setText(recordingGuide());
                    refresh();
                    record.requestFocus();
                }).setNegativeButton("取消", null).show();
        dialog.getListView().requestFocus();
        dialog.getListView().setSelection(ALPHABET.indexOf(letter()));
    }

    private void toggleRecording() {
        if (recording == null) { requestStart(false); return; }
        boolean wasRedo = retrying;
        stopMicrophone();
        retrying = false;
        if (busy) status.setText("已暂停。正在保存刚读完的字母。");
        else status.setText(wasRedo ? "重录已暂停，原录音已保留。" : "已暂停。继续时会重新提示当前字母。");
        refresh();
    }

    private void requestStart(boolean redoLast) {
        if (closed || paused || busy || permissionPending || recording != null || (redoLast && lastTake == null)) return;
        interacted = true;
        stopPlayback();
        if (hasXiaomiAssistant && !PlaybackAccessService.isConnected()) {
            status.setText(serviceUnavailable());
            return;
        }
        retrying = redoLast;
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
        if (!retrying && sequence.isEmpty()) {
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
        else openLetter();
    }

    private void openLetter() {
        preparing = false;
        recording.beginWindow(letter());
        refresh();
        startTimer(LetterRecording.LETTER_SECONDS);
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
            if (preparing) openLetter();
            else finishLetter();
            return;
        }
        long seconds = (remaining + 999) / 1000;
        if (preparing) status.setText(seconds + " 秒后开始，请等「请读」出现再发音。");
        else {
            String next = !retrying && position + 1 < sequence.length()
                    ? "下一个 " + sequence.charAt(position + 1) : "读完自动结束";
            status.setText("剩余 " + seconds + " 秒　·　" + next);
        }
        main.postAtTime(timer, deadline - (seconds - 1) * 1000);
    }

    private void finishLetter() {
        LetterRecording.Clip take = recording.endWindow();
        boolean replacement = retrying;
        if (!take.hasSound()) {
            if (replacement) finishRedo("没有收到清晰的声音，已保留原录音。");
            else advance(take.label, false);
            return;
        }
        Path original = replacement ? lastSample : null;
        write(() -> replacement ? store.replace(take.label, take.samples, take.size, original)
                        : store.save(take.label, take.samples, take.size), path -> {
            lastTake = take;
            lastSample = path;
            if (replacement) finishRedo("已更新 " + take.label + " 的录音。");
            else {
                counts[ALPHABET.indexOf(take.label)]++;
                advance(take.label, true);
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
        status.setText("正在导出已保存的样本…");
        write(() -> {
            Path destination = archive();
            return "已导出 " + store.export(destination) + " 条到 " + destination;
        }, status::setText);
    }

    private void confirmClear() {
        dialog = new AlertDialog.Builder(activity).setTitle("清除全部发音样本？")
                .setMessage("将删除电视上已保存的字母录音和导出的 ZIP。")
                .setNegativeButton("取消", null)
                .setPositiveButton("清除样本", (choice, which) -> {
                    stopPlayback();
                    write(() -> {
                        Path destination;
                        try { destination = archive(); }
                        catch (IOException unavailable) { destination = null; }
                        store.clear(destination);
                        return destination != null;
                    }, clearedExport -> {
                        counts = new int[ALPHABET.length()];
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
                    if (!paused && activity.getCurrentFocus() == null) record.requestFocus();
                });
            } catch (Exception error) {
                main.post(() -> {
                    if (closed) return;
                    busy = false;
                    failed("保存或导出失败，请检查电视剩余空间后重试。");
                    loadCounts();
                });
            }
        });
    }

    private void togglePlayback() {
        if (player != null) { stopPlayback(); return; }
        if (lastTake == null || busy || recording != null) return;
        try {
            AudioTrack track = new AudioTrack.Builder()
                    .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                    .setAudioFormat(new AudioFormat.Builder().setSampleRate(LetterRecording.RATE)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .setBufferSizeInBytes(lastTake.size * 2).build();
            player = track;
            if (track.write(lastTake.samples, 0, lastTake.size) != lastTake.size
                    || track.setNotificationMarkerPosition(lastTake.size) != AudioTrack.SUCCESS)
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
            if (lastTake != null) replay.setText("回听上一条 · " + lastTake.label);
        }
    }

    private void interruptCue() {
        main.removeCallbacks(timer);
        recording.endWindow();
        preparing = true;
    }

    void windowFocusChanged(boolean hasFocus) {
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
        lastTake = null;
        lastSample = null;
    }
}
