package scfido.learnthenwatch.tv;

/** Immutable, read-only control status shared by the launcher and parent checks. */
public final class PlaybackAccessStatus {
    public enum Kind { NEEDS_PIN, DISABLED, NEEDS_PERMISSION, CONNECTING, WAITING, WATCHING, LEARNING, ERROR }
    public final Kind kind;
    public final String message;

    public PlaybackAccessStatus(Kind kind, String message) { this.kind = kind; this.message = message; }

    static PlaybackAccessStatus paused() {
        return new PlaybackAccessStatus(Kind.DISABLED, "管控已暂停 · 下次凌晨 3 点自动恢复");
    }

    public static PlaybackAccessStatus resolve(boolean hasPin, boolean enabled, boolean authorized,
            boolean connected, PlaybackAccessStatus live) {
        if (!hasPin) return new PlaybackAccessStatus(Kind.NEEDS_PIN, "未生效 · 请家长先设置 PIN");
        if (!enabled) return paused();
        if (!authorized) return new PlaybackAccessStatus(Kind.NEEDS_PERMISSION, "未生效 · 请开启「电视英语 · 观看管控」");
        if (!connected || live.kind == Kind.DISABLED)
            return new PlaybackAccessStatus(Kind.CONNECTING, "无障碍已开启 · 正在检查管控");
        return live;
    }
}
