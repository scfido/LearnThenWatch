package scfido.learnthenwatch.tv;

import android.app.Activity;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

import static android.view.KeyEvent.*;
import static scfido.learnthenwatch.tv.TvUiTheme.Role.*;

/** A fixed five-row browser beside the cue and its actions. No scrolling during a hold. */
final class LetterCollectionPanel {
    private final Activity activity;
    private final TvUiTheme theme;
    private final LinearLayout[] rows = new LinearLayout[SpellingPlan.GROUPS];
    private final TextView[] numbers = new TextView[rows.length], labels = new TextView[rows.length],
            states = new TextView[rows.length];
    private final IntConsumer select;
    private final Consumer<String> click;
    private final Button[] toolbar, pages, tools;
    private final TextView hint;
    private final View meter;
    private int selected, visible;
    private boolean browsing;
    final Button record, mode, speaker, export, more, page, replay, redo, skip, multiple, versions;
    final TextView prompt, progress, status, phase;

    LetterCollectionPanel(Activity activity, TvUiTheme theme, LinearLayout root,
                          Consumer<String> click, IntConsumer select) {
        this.activity = activity;
        this.theme = theme;
        this.click = click;
        this.select = select;
        theme.backgroundColor(root, BACKGROUND);
        root.setPadding(dp(30), dp(16), dp(30), dp(14));
        LinearLayout header = TvUiTheme.row(activity);
        for (int h : new int[]{10, 22, 32, 16, 24, 10}) {
            View bar = new View(activity);
            theme.background(bar, ACCENT, ACCENT, 0, 2);
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(dp(4), dp(h));
            p.rightMargin = dp(3);
            header.addView(bar, p);
        }
        TextView title = theme.title("字母发音采集", 25);
        title.setPadding(dp(10), 0, 0, 0);
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        mode = button("mode", false);
        speaker = button("speaker", false);
        export = button("export", false);
        more = button("more", false);
        more.setText("更多");
        toolbar = new Button[]{mode, speaker, export, more};
        for (Button b : toolbar) header.addView(b, new LinearLayout.LayoutParams(-2, dp(50)));
        root.addView(header, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout body = TvUiTheme.row(activity);
        LinearLayout.LayoutParams bodyParams = new LinearLayout.LayoutParams(-1, 0, 1);
        bodyParams.topMargin = dp(15);
        root.addView(body, bodyParams);
        LinearLayout list = TvUiTheme.column(activity);
        body.addView(list, new LinearLayout.LayoutParams(0, -1, 41));
        LinearLayout pager = TvUiTheme.row(activity);
        page = button("page", false);
        pages = new Button[]{button("prev", false), page, button("next", false)};
        pages[0].setText("上一页");
        pages[2].setText("下一页");
        for (Button b : pages) pager.addView(b, new LinearLayout.LayoutParams(0, -1, b == page ? 2 : 1));
        list.addView(pager, new LinearLayout.LayoutParams(-1, dp(46)));
        for (int i = 0; i < rows.length; i++) {
            final int slot = i;
            LinearLayout row = rows[i] = TvUiTheme.row(activity);
            row.setTag("voice:row:" + i);
            row.setFocusable(true);
            row.setDefaultFocusHighlightEnabled(false);
            row.setOnClickListener(v -> { select.accept(slot); click.accept("row"); });
            row.setOnFocusChangeListener((v, focused) -> {
                if (focused) select.accept(slot);
                style(slot);
            });
            row.setOnKeyListener(this::navigate);
            row.addView(numbers[i] = theme.text("", 16, MUTED), new LinearLayout.LayoutParams(dp(42), -2));
            labels[i] = theme.title("", 21);
            labels[i].setSingleLine();
            row.addView(labels[i], new LinearLayout.LayoutParams(0, -2, 1));
            row.addView(states[i] = theme.text("", 16, ACCENT), new LinearLayout.LayoutParams(-2, -2));
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, 0, 1);
            params.setMargins(dp(4), dp(7), dp(4), 0);
            list.addView(row, params);
        }

        LinearLayout detail = theme.card(SURFACE);
        detail.setPadding(dp(18), dp(14), dp(18), dp(14));
        LinearLayout.LayoutParams side = new LinearLayout.LayoutParams(0, -1, 59);
        side.leftMargin = dp(18);
        body.addView(detail, side);
        progress = centered("progress", 17, MUTED);
        detail.addView(progress, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout stage = theme.card(ACCENT_SURFACE);
        stage.setPadding(dp(12), dp(8), dp(12), dp(8));
        stage.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams space = new LinearLayout.LayoutParams(-1, 0, 1);
        space.setMargins(dp(4), dp(10), dp(4), dp(6));
        detail.addView(stage, space);
        phase = centered("phase", 19, ACCENT);
        phase.setTypeface(null, Typeface.BOLD);
        stage.addView(phase);
        prompt = centered("prompt", 48, TEXT);
        prompt.setTypeface(null, Typeface.BOLD);
        prompt.setMaxLines(1);
        prompt.setAutoSizeTextTypeUniformWithConfiguration(22, 52, 2, android.util.TypedValue.COMPLEX_UNIT_SP);
        stage.addView(prompt, new LinearLayout.LayoutParams(-1, dp(78)));
        LinearLayout track = TvUiTheme.row(activity);
        theme.background(track, LINE, LINE, 0, 3);
        meter = new View(activity);
        theme.background(meter, ACCENT, ACCENT, 0, 3);
        track.setWeightSum(1);
        track.addView(meter, new LinearLayout.LayoutParams(0, -1, 0));
        LinearLayout.LayoutParams barParams = new LinearLayout.LayoutParams(-1, dp(5));
        barParams.setMargins(dp(22), dp(6), dp(22), 0);
        stage.addView(track, barParams);
        status = centered("status", 17, TEXT);
        status.setMinLines(2);
        status.setMaxLines(3);
        detail.addView(status, new LinearLayout.LayoutParams(-1, -2));
        record = button("record", true);
        record.setTextSize(21);
        record.setTypeface(null, Typeface.BOLD);
        TvUiTheme.add(detail, record, 4);
        LinearLayout actions = TvUiTheme.row(activity);
        replay = button("replay", false);
        redo = button("redo", false);
        skip = button("skip", false);
        multiple = button("multiple", false);
        versions = button("versions", false);
        tools = new Button[]{replay, redo, multiple, versions, skip};
        for (Button b : tools) actions.addView(b, new LinearLayout.LayoutParams(0, dp(50), 1));
        TvUiTheme.add(detail, actions, 0);
        hint = centered("hint", 16, MUTED);
        TvUiTheme.add(root, hint, 12);
    }

    private int dp(int value) { return TvUiTheme.dp(activity, value); }

    private TextView centered(String tag, int size, TvUiTheme.Role color) {
        TextView text = theme.text("", size, color);
        text.setGravity(Gravity.CENTER);
        text.setTag("voice:" + tag);
        return text;
    }

    private Button button(String name, boolean primary) {
        Button b = theme.button("", primary, () -> click.accept(name));
        b.setTag("voice:" + name);
        b.setTextSize(17);
        b.setSingleLine();
        b.setPadding(dp(15), 0, dp(15), 0);
        b.setOnKeyListener(this::navigate);
        return b;
    }

    void meter(float fraction) {
        ((View) meter.getParent()).setVisibility(fraction < 0 ? View.INVISIBLE : View.VISIBLE);
        LinearLayout.LayoutParams params = (LinearLayout.LayoutParams) meter.getLayoutParams();
        params.weight = Math.max(0, Math.min(1, fraction));
        meter.setLayoutParams(params);
    }

    void row(int i, int number, String label, String state, boolean done) {
        numbers[i].setText(number < 10 ? "0" + number : String.valueOf(number));
        labels[i].setText(label);
        labels[i].setTextSize(label.length() > 8 ? 18 : 21);
        states[i].setText(state);
        theme.textColor(states[i], done ? ACCENT : MUTED);
    }

    private void style(int i) {
        LinearLayout row = rows[i];
        boolean current = selected == i;
        theme.background(row, current ? ACCENT_SURFACE : SURFACE, row.hasFocus() ? GOLD : current ? ACCENT : LINE,
                row.hasFocus() ? 3 : 1, 15);
        row.setPadding(dp(16), 0, dp(16), 0);
        theme.textColor(numbers[i], current ? ACCENT : MUTED);
    }

    void update(int index, int count, boolean idle, boolean canSelect, boolean prev, boolean next, String guide) {
        selected = index;
        visible = count;
        browsing = idle;
        for (int i = 0; i < rows.length; i++) {
            rows[i].setVisibility(i < count ? View.VISIBLE : View.INVISIBLE);
            rows[i].setFocusable(canSelect && i < count);
            rows[i].setEnabled(canSelect && i < count);
            style(i);
        }
        for (Button b : toolbar) {
            b.setEnabled(idle && (b != export || export.getVisibility() == View.VISIBLE));
            b.setAlpha(idle ? 1f : .6f);
        }
        for (int i = 0; i < pages.length; i++) {
            boolean enabled = idle && (i == 1 || (i == 0 ? prev : next));
            pages[i].setEnabled(enabled);
            pages[i].setAlpha(enabled || i == 1 ? 1f : .4f);
        }
        hint.setText(guide);
    }

    private static boolean move(View target) {
        if (target.isShown() && target.isEnabled() && target.isFocusable()) target.requestFocus();
        return true;
    }

    private boolean navigate(View from, int key, KeyEvent event) {
        if (event.getAction() != ACTION_DOWN || key < KEYCODE_DPAD_UP || key > KEYCODE_DPAD_RIGHT) return false;
        boolean up = key == KEYCODE_DPAD_UP, down = key == KEYCODE_DPAD_DOWN, left = key == KEYCODE_DPAD_LEFT;
        if (from == record) {
            if (left) return move(rows[selected]);
            if (up && browsing) return move(mode);
            if (down) for (Button b : tools) if (b.isShown() && b.isEnabled()) return move(b);
            return true;
        }
        if (from == rows[selected]) {
            if (up) return move(selected == 0 ? page : rows[selected - 1]);
            if (down) return move(rows[Math.min(visible - 1, selected + 1)]);
            return move(left ? page : record);
        }
        for (Button[] strip : new Button[][]{toolbar, pages, tools}) {
            for (int i = 0; i < strip.length; i++) {
                if (strip[i] != from) continue;
                if (up) return move(strip == tools ? record : strip == pages ? mode : from);
                if (down && strip != tools) return move(strip == pages ? rows[selected] : record);
                if (down) return true;
                int step = left ? -1 : 1;
                for (int j = i + step; j >= 0 && j < strip.length; j += step)
                    if (strip[j].isShown() && strip[j].isEnabled()) return move(strip[j]);
                if (left && strip == tools) return move(rows[selected]);
                if (!left && strip == pages) return move(record);
                return true;
            }
        }
        return true;
    }
}
