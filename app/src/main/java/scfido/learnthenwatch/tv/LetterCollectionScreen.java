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
import java.text.DateFormat;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import scfido.learnthenwatch.tv.LetterSampleStore.Take;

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
    private final LetterCollectionPanel ui;
    private final Button record, replay;
    private final TextView prompt, status;
    private LetterSampleStore.Session session = new LetterSampleStore.Session(1);
    private LetterSampleStore.Library library = new LetterSampleStore.Library();
    private SpellingPlan task = library.progress.first(1, SpellingPlan.Type.LIGHT); // null for A–Z
    private SpellingRound round;
    private boolean loaded, multipleRequested, singleRequested, legacy;
    private final StringBuilder missed = new StringBuilder();
    private String sequence = "", missingNext = "", previousResult = "";
    private int firstLetter, position, version;
    private long deadline;
    private boolean busy, closed, paused, covered, assistantReturn, finished;
    private boolean micReady, preparing, quickSingle, permissionPending, permissionAnswered;
    private LetterRecording recording;
    private LetterRecording.Clip quickPending;
    private AudioTrack player;
    private int playbackGeneration;
    private boolean loadingAudio, playlist;
    private XiaomiVoiceAssistant watching;
    private AlertDialog dialog;

    LetterCollectionScreen(Activity activity, TvUiTheme theme, LinearLayout content, LetterSampleStore store) {
        this.activity = activity;
        this.store = store;
        hasXiaomiAssistant = XiaomiVoiceAssistant.isEnabled(activity);
        ui = new LetterCollectionPanel(activity, theme, content, this::action, this::selectRow);
        record = ui.record;
        replay = ui.replay;
        prompt = ui.prompt;
        status = ui.status;
        status.setText("正在读取录音…");
        refresh();
        loadLibrary();
    }

    private boolean light() { return task != null && task.type == SpellingPlan.Type.LIGHT; }
    private boolean reviewing() { return recording == null && (round != null || quickPending != null); }
    private boolean playing() { return player != null || loadingAudio; }
    private int child() { return legacy ? 0 : session.speaker; }
    private String owner() { return legacy ? "旧版录音" : "孩子 " + session.speaker; }
    private SpellingPlan.Type type() { return task == null ? null : task.type; }
    private int index() { return task == null ? firstLetter : task.number; }
    private int limit() { return task == null ? ALPHABET.length() : library.progress.limit(child(), type()); }
    private List<Take> takes(int number) { return library.takes(child(), type(), number); }

    private Take saved() {
        List<Take> slot = takes(index());
        return version < slot.size() ? slot.get(version) : null;
    }

    private LetterRecording.Clip pending() { return round != null ? round.current().clip : quickPending; }

    private String recordingGuide() {
        if (legacy) return "这些录音没有孩子编号。选择孩子后可以录制新样本。";
        if (task != null && saved() != null) return "按确认播放或停止。在右侧操作栏可以重录或删除。";
        if (hasXiaomiAssistant && !PlaybackAccessService.isConnected()) return serviceUnavailable();
        if (light()) return "开始后按住语音键，看到「请读」再读。换组时不用松开。";
        if (task != null && task.type == SpellingPlan.Type.NOISE) return "按住语音键，按提示录制环境声，请勿说话。";
        return task == null ? "按住语音键，每 3 秒读一个字母。连录时自动保存。" :
                "开始后按住语音键，看到「请读」后逐个读字母。";
    }

    private String serviceUnavailable() {
        String version = BuildConfig.DEBUG ? "调试版" : "当前版本";
        return version + "的无障碍服务未连接，无法收起小爱。请为本版本启用「观看管控」。";
    }

    private char letter() {
        if (quickSingle) return ALPHABET.charAt(firstLetter);
        if (!sequence.isEmpty()) return sequence.charAt(position);
        return missingNext.isEmpty() ? ALPHABET.charAt(firstLetter) : missingNext.charAt(0);
    }

    private void loadLibrary() {
        STORAGE.execute(() -> {
            try {
                LetterSampleStore.Library snapshot = store.library();
                main.post(() -> {
                    if (closed) return;
                    library = snapshot;
                    if (!loaded) {
                        task = library.progress.first(child(), SpellingPlan.Type.LIGHT);
                        loaded = true;
                        status.setText(recordingGuide());
                    }
                    refresh();
                });
            } catch (IOException error) {
                main.post(() -> { if (!closed) status.setText("读取录音失败，请重新进入采集页。"); });
            }
        });
    }

    private void refresh() {
        boolean active = recording != null, review = reviewing();
        boolean idle = loaded && !active && !review && !permissionPending && !busy;
        boolean editable = idle || (review && !busy && !permissionPending);
        ui.mode.setText((task == null ? "A–Z 连录" : type().title) + "  ▾");
        ui.speaker.setText(owner() + "  ▾");
        ui.export.setText("导出全部 · " + library.size());
        ui.export.setVisibility(library.size() == 0 ? View.GONE : View.VISIBLE);
        record.setEnabled(active || (!busy && !permissionPending));
        boolean batch = round != null && round.size() > 1;
        int number = round != null ? round.current().prompt.number :
                task == null && active ? ALPHABET.indexOf(letter()) : index();
        int page = number / SpellingPlan.GROUPS;
        int start = page * SpellingPlan.GROUPS;
        int count = batch ? round.size() : Math.min(SpellingPlan.GROUPS, limit() - start);
        int current = batch ? round.index() : number - start;
        ui.page.setText(round != null ? (review ? "本次核对" : "本次录制") : pageName(page));
        for (int i = 0; i < count; i++) {
            SpellingRound.Group group = batch ? round.group(i) :
                    round != null && i == current ? round.current() : null;
            int n = group == null ? start + i : group.prompt.number;
            List<Take> slot = takes(n);
            String label = task == null ? String.valueOf(ALPHABET.charAt(n))
                    : compact(group == null ? cue(n) : group.prompt);
            boolean selected = i == current;
            String state;
            boolean done;
            if (active && selected) {
                state = preparing ? "准备" : "录音中";
                done = true;
            } else if (group != null || (selected && quickPending != null)) {
                LetterRecording.Clip clip = group == null ? quickPending : group.clip;
                done = clip != null;
                state = done ? "待存  " + duration(clip) : active && i > current ? "待录" : "待补录";
            } else {
                done = !slot.isEmpty();
                state = !done ? (legacy ? "无录音" : "待录") : slot.size() > 1 ? slot.size() + " 条录音" :
                        "已存  " + slot.get(0).duration();
            }
            if (playing() && selected) state = "回听中";
            ui.row(i, n + 1, label, state, done);
        }
        String guide;
        if (active) guide = "返回键结束本次录音";
        else if (review && !batch) guide = "确认 保存　　↓ 回听、重录或舍弃";
        else if (review) guide = "← 选组　　↑ ↓ 切换　　确认 回听或补录　　→ 保存";
        else if (legacy) guide = "← 选字母　　↑ ↓ 切换　　确认 回听　　→ 更多操作";
        else guide = "← 选内容　　↑ ↓ 切换　　确认 回听或单录　　→ 更多操作";
        ui.update(current, count, idle, editable && (!review || batch), page > 0,
                start + count < limit(), guide);
        boolean canRecordOne = true;
        if (task == null) refreshQuick(active);
        else canRecordOne = refreshTask(active, review);
        if (!active && !playing()) ui.meter(-1);
        if (!loaded) record.setText("正在读取…");
        else if (busy && !active) record.setText("处理中…");
        else if (permissionPending) record.setText("等待麦克风权限…");
        boolean audio = review ? pending() != null : saved() != null;
        boolean primaryReplay = !review && (task != null || legacy) && audio;
        String play = playing() ? "停止回听" : "回听";
        if (primaryReplay && idle) record.setText(playing() ? play : "回听本组");
        show(replay, editable && audio && !primaryReplay, play);
        show(ui.versions, idle && takes(index()).size() > 1, "第 " + (version + 1) + " 条 ▾");
        show(ui.skip, editable && audio, review ? "舍弃" : "删除");
        show(ui.redo, !legacy && editable && (audio || review || canRecordOne),
                audio ? "重录" : review ? "补录" : task == null ? "只录这个字母" : "只录这一组");
        if (playing()) ui.phase.setText(loadingAudio ? "正在读取…" : "正在回听");
    }

    private String pageName(int p) {
        int pages = (limit() + SpellingPlan.GROUPS - 1) / SpellingPlan.GROUPS;
        return "第 " + (p + 1) + " / " + pages + (light() ? " 轮" : " 页");
    }

    private SpellingPlan cue(int number) {
        List<Take> list = takes(number);
        return list.isEmpty() ? new SpellingPlan(type(), number) :
                new SpellingPlan(type(), number, list.get(0).label);
    }

    private static String compact(SpellingPlan item) {
        return item.label.isEmpty() ? item.display() : item.label;
    }

    private boolean refreshTask(boolean active, boolean review) {
        SpellingPlan item = round == null ? task : round.current().prompt;
        boolean noise = item.type == SpellingPlan.Type.NOISE;
        int count = library.progress.count(child(), type());
        String details = "已保存 " + count + "/" + limit();
        if (round != null) details = round.size() == 1 ? "第 " + (item.number + 1) + " 组" :
                "第 " + (round.index() + 1) + "/" + round.size() + " 组" +
                (review ? " · 可保存 " + round.accepted() + " 组" : "");
        ui.progress.setText(owner() + " · " + type().title + " · " + details);
        prompt.setText(item.display());
        ui.phase.setText(active ? preparing ? "准备" : noise ? "请录" : "请读" :
                review ? pending() == null ? "待补录" : "核对  ·  " + duration(pending()) :
                        saved() == null ? "待录  ·  第 " + (index() + 1) + " 组" : "已保存  ·  " + saved().duration());
        boolean batch = !active && !review && saved() == null && !light() && !noise;
        List<SpellingPlan> next = batch || (light() && round == null && saved() == null)
                ? library.progress.groups(child(), task, true) : Collections.emptyList();
        int first = !active && (review || saved() != null) ? playable(0) : -1;
        if (first >= 0 && playable(first + 1) >= 0)
            show(ui.multiple, true, playlist ? "停止连听" : review ? "连听本轮" : "连听本页");
        else show(ui.multiple, batch && next.size() > 1, "连读 " + estimate(next));
        if (active) record.setText(round.continuous() ? "提前结束 · 舍弃当前组" :
                preparing ? "取消本条" : "结束本条，核对录音");
        else if (review) {
            if (saved() != null) record.setText("确认替换原录音");
            else record.setText(round.size() > 1 ? "确认保存这 " + round.accepted() + " 组" : "确认保存，下一条");
        } else if (light() && saved() == null) {
            String action = next.size() == SpellingPlan.GROUPS ? "开始连读 " :
                    library.progress.first(child(), type()).number == index() ? "补录 " : "从这里录 ";
            record.setText(action + estimate(next));
        } else record.setText("录这一组");
        return light() && next.size() > 1;
    }

    private void refreshQuick(boolean active) {
        int total = 0, covered = 0;
        for (int i = 0; i < ALPHABET.length(); i++) {
            int n = takes(i).size();
            total += n;
            if (n > 0) covered++;
        }
        prompt.setText(String.valueOf(active ? letter() : ALPHABET.charAt(firstLetter)));
        ui.phase.setText(active ? preparing ? "准备读" : "请读" : quickPending != null ?
                "核对  ·  " + duration(quickPending) : saved() != null ? "已保存  ·  " + saved().duration() : "待录");
        String overall = owner() + " · A–Z 连录 · " + covered + "/26 个字母，共 " + total + " 条";
        ui.progress.setText(active && !quickSingle ? "第 " + (position + 1) + "/" + sequence.length() + " 个　·　" +
                (!previousResult.isEmpty() ? previousResult : owner()) : overall);
        show(ui.multiple, false, "");
        if (active) record.setText(quickSingle ? "取消本条" : "暂停录音");
        else if (quickPending != null) record.setText(saved() == null ? "确认保存" : "确认替换原录音");
        else if (legacy) record.setText("选择孩子");
        else if (!sequence.isEmpty()) record.setText("继续录音 · " + letter());
        else if (!missingNext.isEmpty()) record.setText("补录漏掉的 " + missingNext.length() + " 个字母");
        else record.setText(finished ? "再录一轮" : "从 " + letter() + " 开始连录");
    }

    private void show(Button button, boolean visible, String label) {
        button.setVisibility(visible ? View.VISIBLE : View.GONE);
        button.setEnabled(visible && !busy && !permissionPending);
        button.setText(label);
    }

    private static String estimate(List<SpellingPlan> prompts) {
        int seconds = PREPARE_SECONDS;
        for (SpellingPlan item : prompts) seconds += SpellingRound.groupSeconds(item);
        return prompts.size() + " 组 · 约 " + seconds + " 秒";
    }

    private void action(String name) {
        if (closed || paused || !loaded || permissionPending) return;
        if ("record".equals(name)) { toggleRecording(); return; }
        if (busy || recording != null) return;
        switch (name) {
            case "mode": chooseTask(); break;
            case "speaker": chooseSpeaker(); break;
            case "export": exportSamples(); break;
            case "more": manage(); break;
            case "prev": changePage(index() / SpellingPlan.GROUPS - 1); break;
            case "next": changePage(index() / SpellingPlan.GROUPS + 1); break;
            case "page": choosePage(); break;
            case "versions": chooseVersion(); break;
            case "row":
                if (reviewing() ? pending() != null : saved() != null) togglePlayback();
                else if (legacy) chooseSpeaker();
                else requestStart(true, false);
                break;
            case "multiple":
                if (reviewing() || saved() != null) togglePlaylist();
                else requestStart(false, true);
                break;
            case "replay": togglePlayback(); break;
            case "redo": requestStart(true, false); break;
            case "skip":
                if (reviewing()) discard();
                else confirmDelete();
                break;
        }
    }

    private void selectRow(int slot) {
        if (busy || closed || recording != null || permissionPending || quickPending != null
                || (round != null && round.size() == 1)) return;
        if (playlist) stopPlayback();
        if (round != null) {
            if (round.index() == slot) return;
            stopPlayback();
            round.select(slot);
            status.setText(pending() == null ? "这组没有录音，按确认补录。" : "按确认回听，按右键选择保存。");
        } else {
            int n = index() / SpellingPlan.GROUPS * SpellingPlan.GROUPS + slot;
            if (n == index()) return;
            browse(n);
        }
        refresh();
    }

    private void browse(int number) {
        stopPlayback();
        version = 0;
        if (task == null) {
            firstLetter = number;
            finished = false;
        } else task = cue(number);
        status.setText(recordingGuide());
    }

    private void changePage(int page) {
        int start = page * SpellingPlan.GROUPS;
        if (start < 0 || start >= limit()) return;
        int end = Math.min(limit(), start + SpellingPlan.GROUPS);
        int first = start;
        while (first < end && !takes(first).isEmpty()) first++;
        browse(first == end ? start : first);
        refresh();
        if (activity.getCurrentFocus() == null || !activity.getCurrentFocus().isEnabled()) ui.page.requestFocus();
    }

    private void choosePage() {
        int pages = (limit() + SpellingPlan.GROUPS - 1) / SpellingPlan.GROUPS;
        String[] options = new String[pages];
        for (int i = 0; i < pages; i++) {
            int start = i * SpellingPlan.GROUPS;
            int end = Math.min(limit(), start + SpellingPlan.GROUPS);
            int done = 0;
            StringBuilder preview = new StringBuilder();
            for (int n = start; n < end; n++) {
                if (!takes(n).isEmpty()) done++;
                if (n > start) preview.append("  ");
                preview.append(task == null ? ALPHABET.substring(n, n + 1) : compact(cue(n)));
            }
            options[i] = "第 " + (i + 1) + (light() ? " 轮" : " 页") + "　" + preview + "　已存 " + done + "/" + (end - start);
        }
        select(light() ? "选择轮次" : "选择内容", options, index() / SpellingPlan.GROUPS, this::changePage);
    }

    private void chooseVersion() {
        List<Take> slot = takes(index());
        String[] choices = new String[slot.size()];
        DateFormat format = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM);
        for (int i = 0; i < choices.length; i++) {
            Take item = slot.get(i);
            choices[i] = "第 " + (i + 1) + " 条　" + format.format(new Date(item.modified)) + "　" + item.duration();
        }
        select("选择录音 · 最新的在前", choices, version, which -> {
            version = which;
            if (task != null) task = new SpellingPlan(type(), index(), saved().label);
            status.setText("已选第 " + (which + 1) + " 条，按确认回听。");
        }, task == null && !legacy ? replay : record);
    }

    private void chooseTask() {
        SpellingPlan.Type[] types = SpellingPlan.Type.values();
        String[] options = new String[types.length + 1];
        options[0] = "A–Z 连录 · 每 3 秒自动保存";
        for (int i = 0; i < types.length; i++) {
            SpellingPlan.Type type = types[i];
            int count = library.progress.count(session.speaker, type);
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
        legacy = child == 0;
        if (!legacy && child != session.speaker) session = new LetterSampleStore.Session(child);
        task = type == null ? null : library.progress.first(child, type);
        firstLetter = legacy ? 0 : library.startLetter(child);
        sequence = missingNext = "";
        version = 0;
        finished = false;
        status.setText(recordingGuide());
    }

    private void manage() {
        stopPlayback();
        dialog = new AlertDialog.Builder(activity).setTitle("管理录音")
                .setItems(new String[]{"查看未编号的旧版 A–Z 录音", "清除全部采集录音…"}, (choice, which) -> {
                    if (which == 0) {
                        switchTo(null, 0);
                        for (int n = 0; n < ALPHABET.length(); n++)
                            if (!takes(n).isEmpty()) { firstLetter = n; break; }
                        refresh();
                        record.requestFocus();
                    } else confirmClear();
                }).setNegativeButton("取消", null).show();
    }

    private void select(String title, String[] options, int selected, IntConsumer onSelect) {
        select(title, options, selected, onSelect, record);
    }

    private void select(String title, String[] options, int selected, IntConsumer onSelect, Button target) {
        stopPlayback();
        dialog = new AlertDialog.Builder(activity).setTitle(title)
                .setSingleChoiceItems(options, selected, (choice, which) -> {
                    choice.dismiss();
                    onSelect.accept(which);
                    refresh();
                    target.requestFocus();
                }).setNegativeButton("取消", null).show();
        dialog.getListView().requestFocus();
        dialog.getListView().setSelection(selected);
    }

    private void confirmDelete() {
        stopPlayback();
        Take item = saved();
        if (item == null) return;
        String name = task == null ? item.label : "第 " + (index() + 1) + " 组  " + task.display();
        dialog = new AlertDialog.Builder(activity).setTitle("删除这条录音？")
                .setMessage(owner() + " · " + name + " · " + item.duration() +
                        (takes(index()).size() > 1 ? " · 第 " + (version + 1) + " 条" : "") +
                        "\n删除后无法恢复。已导出的 ZIP 不会自动更新。")
                .setNegativeButton("取消", null)
                .setPositiveButton("删除", (choice, which) -> write(() -> {
                    store.delete(item);
                    return store.library();
                }, snapshot -> {
                    library = snapshot;
                    // Removing the final take of a later cycle can shrink the page range.
                    browse(item.index < limit() ? item.index : library.progress.first(child(), type()).number);
                    status.setText("已删除这条录音。");
                })).show();
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).requestFocus();
    }

    private void discard() {
        stopPlayback();
        if (round != null) {
            round.discard();
            if (round.accepted() == 0) round = null;
        }
        quickPending = null;
        status.setText(reviewing() ? "已舍弃这一组，其他组仍可保存。" :
                saved() == null ? "已舍弃，可以重新录制。" : "已舍弃新录音，原录音已保留。");
        refresh();
        record.requestFocus();
    }

    boolean handleBack() {
        if (playing()) { stopPlayback(); return true; }
        if (recording != null) { toggleRecording(); return true; }
        if (busy || permissionPending) return true;
        if (!reviewing()) return false;
        dialog = new AlertDialog.Builder(activity).setTitle("舍弃本次未保存的录音？")
                .setMessage("已经保存的录音不会受影响。")
                .setNegativeButton("继续核对", null)
                .setPositiveButton("舍弃", (choice, which) -> {
                    round = null;
                    discard();
                }).show();
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).requestFocus();
        return true;
    }

    private void toggleRecording() {
        if (recording != null) {
            if (round != null) {
                if (round.continuous()) finishRound("已提前结束，当前组未保存。");
                else if (preparing) failed("已取消，当前任务未保存。");
                else finishTask();
            } else {
                stopMicrophone();
                quickSingle = false;
                if (!sequence.isEmpty()) firstLetter = ALPHABET.indexOf(letter());
                version = 0;
                status.setText(busy ? "已暂停，正在保存刚读完的字母。" : "录音已停止。已保存的录音不变。");
                refresh();
            }
        } else if (!busy) {
            if (reviewing()) saveTask();
            else if (saved() != null && (task != null || legacy)) togglePlayback();
            else if (legacy) chooseSpeaker();
            else requestStart(false, false);
        }
    }

    private void requestStart(boolean single, boolean multipleGroups) {
        stopPlayback();
        if (hasXiaomiAssistant && !PlaybackAccessService.isConnected()) {
            status.setText(serviceUnavailable());
            return;
        }
        singleRequested = single;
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
            singleRequested = multipleRequested = false;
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
        if (closed || paused || busy || recording != null || legacy) return;
        stopPlayback();
        quickSingle = task == null && singleRequested;
        if (task != null) {
            if (round == null) {
                boolean single = singleRequested || saved() != null;
                List<SpellingPlan> prompts = single ? Collections.singletonList(task) :
                        library.progress.groups(child(), task, multipleRequested);
                round = new SpellingRound(prompts, single);
            }
        } else if (!quickSingle && sequence.isEmpty()) {
            sequence = missingNext.isEmpty() ? ALPHABET.substring(firstLetter) + ALPHABET.substring(0, firstLetter) : missingNext;
            missingNext = "";
            position = 0;
            missed.setLength(0);
            previousResult = "";
            finished = false;
        }
        singleRequested = multipleRequested = false;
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
        int window = preparing ? PREPARE_SECONDS : task == null ? LetterRecording.LETTER_SECONDS : round.seconds();
        ui.meter(1f - remaining / (window * 1000f));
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
            String next = !quickSingle && position + 1 < sequence.length()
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
        Take original = saved();
        if (original != null || quickPending != null) {
            LetterRecording.Clip clip = pending();
            write(() -> {
                if (original == null) store.saveQuick(owner, clip.label.charAt(0), clip);
                else store.replace(owner, original, clip);
                return store.library();
            }, snapshot -> {
                library = snapshot;
                round = null;
                quickPending = null;
                version = 0;
                status.setText(original == null ? "已保存这条录音。" : "已替换这条录音，其他录音不变。");
            });
            return;
        }
        SpellingRound pending = round;
        SpellingPlan previous = task;
        write(() -> pending.save(store, owner), written -> {
            pending.committed(written, library);
            if (pending.accepted() > 0) {
                task = pending.current().prompt;
                status.setText("已保存 " + written.size() + " 组，剩余录音请检查空间后重试。");
                return;
            }
            round = null;
            task = pending.size() > 0 ? pending.group(0).prompt : library.progress.next(owner.speaker, previous);
            if (task.number / type().target > previous.number / type().target)
                status.setText(light() ? "6 轮全部完成！可以导出录音了。" : "本轮全部保存。可继续下一轮或切换任务。");
            else status.setText("已保存 " + written.size() + " 组。按确认继续录制。");
        });
    }

    private void finishLetter() {
        LetterRecording.Clip take = recording.endWindow();
        char label = take.label.charAt(0);
        if (quickSingle) {
            stopMicrophone();
            quickSingle = false;
            record.setPressed(false);
            String problem = take.reviewProblem();
            if (problem == null) quickPending = take;
            status.setText(problem == null ? "请松开语音键，确认后保存。" : problem + "已有录音不变。");
            refresh();
            record.requestFocus();
        } else if (!take.hasSound()) {
            advance(label, false);
        } else {
            LetterSampleStore.Session owner = session;
            write(() -> store.saveQuick(owner, label, take), item -> {
                library.add(item);
                version = 0;
                firstLetter = item.index;
                advance(label, true);
            });
        }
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
        } else if (recording == null) {
            status.setText("已暂停。继续时从 " + letter() + " 开始。");
        }
        refresh();
        continueTiming();
    }

    @Override public void failed(String message) {
        if (round != null) {
            finishRound(message);
            return;
        }
        stopMicrophone();
        quickSingle = singleRequested = multipleRequested = false;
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
                        library = new LetterSampleStore.Library();
                        session = new LetterSampleStore.Session(1);
                        switchTo(SpellingPlan.Type.LIGHT, 1);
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
                    loadLibrary();
                });
            }
        });
    }

    private int playable(int from) {
        int start = index() / SpellingPlan.GROUPS * SpellingPlan.GROUPS;
        int count = round == null ? Math.min(SpellingPlan.GROUPS, limit() - start) : round.size();
        for (int i = from; i < count; i++)
            if (round != null ? round.group(i).clip != null : !takes(start + i).isEmpty()) return i;
        return -1;
    }

    private void togglePlaylist() {
        boolean stop = playlist;
        stopPlayback();
        if (!stop) playNext(0);
    }

    private void playNext(int from) {
        int slot = playable(from);
        if (slot < 0) return;
        if (round == null) browse(index() / SpellingPlan.GROUPS * SpellingPlan.GROUPS + slot);
        else round.select(slot);
        playlist = true;
        togglePlayback();
    }

    private void togglePlayback() {
        if (playing()) { stopPlayback(); return; }
        if (busy || recording != null) return;
        if (reviewing()) {
            if (pending() != null) play(pending());
            return;
        }
        Take item = saved();
        if (item == null) return;
        int generation = ++playbackGeneration;
        loadingAudio = true;
        refresh();
        STORAGE.execute(() -> {
            try {
                LetterRecording.Clip clip = store.read(item);
                main.post(() -> {
                    if (generation != playbackGeneration) return;
                    loadingAudio = false;
                    play(clip);
                });
            } catch (IOException error) {
                main.post(() -> {
                    if (generation != playbackGeneration) return;
                    stopPlayback();
                    status.setText("无法读取这条录音，请检查文件是否完整。");
                });
            }
        });
    }

    private void play(LetterRecording.Clip clip) {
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
                @Override public void onMarkerReached(AudioTrack source) {
                    if (source != player) return;
                    boolean advance = playlist;
                    int next = (round == null ? index() % SpellingPlan.GROUPS : round.index()) + 1;
                    stopPlayback();
                    if (advance) playNext(next);
                }
                @Override public void onPeriodicNotification(AudioTrack source) {
                    if (source == player) ui.meter(source.getPlaybackHeadPosition() / (float) clip.size);
                }
            });
            track.setPositionNotificationPeriod(LetterRecording.RATE / 10);
            ui.meter(0);
            track.play();
            refresh();
        } catch (RuntimeException error) {
            stopPlayback();
            status.setText("回放失败，请检查电视音量。");
        }
    }

    private void stopPlayback() {
        playlist = false;
        if (!playing()) return;
        playbackGeneration++;
        loadingAudio = false;
        if (player != null) {
            player.release();
            player = null;
        }
        if (!closed) refresh();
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
        quickPending = null;
    }
}
