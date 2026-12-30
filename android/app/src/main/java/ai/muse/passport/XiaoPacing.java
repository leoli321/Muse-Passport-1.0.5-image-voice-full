package ai.muse.passport;

/** WebSocket queue size in bytes, measured after a 60 ms Opus frame. */
final class XiaoPacing {
    private XiaoPacing() {}
    static int delayMs(long pendingBytes) {
        if (pendingBytes >= 8192) return 60;
        if (pendingBytes >= 2048) return 18;
        return 6;
    }
}
