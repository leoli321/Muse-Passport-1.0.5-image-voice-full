package ai.muse.passport;

import java.io.IOException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import okio.ByteString;
import org.json.JSONObject;

/**
 * Small OkHttp WebSocket transport for the official XiaoZhi service.
 *
 * <p>Only text protocol events are handed to Python. The service also sends
 * Opus audio frames; Passport plays speech through its own speech channel, so
 * those binary frames are intentionally ignored. Audio recorded by Passport is
 * encoded here as 60 ms (960 sample) Opus frames and streamed to the service.</p>
 */
public final class XiaoChannel implements AutoCloseable {
    private static final int OPUS_FRAME_SAMPLES = 960;

    private final OkHttpClient client;
    private final BlockingQueue<String> events = new LinkedBlockingQueue<>(96);
    private final CountDownLatch opened = new CountDownLatch(1);
    private final AtomicBoolean closed = new AtomicBoolean();
    private volatile WebSocket socket;
    private volatile String failure;
    private volatile long lastVoice;
    public boolean isLive(){return !closed.get() && socket!=null;}
    public boolean receivingVoice(){return lastVoice!=0 && System.nanoTime()-lastVoice<2_000_000_000L;}

    public XiaoChannel(String url, String headersJson) throws Exception {
        if (url == null || !url.startsWith("wss://")) throw new IOException("PASSPORT_XZ_TLS");
        String host;
        try {
            host = new URI(url).getHost();
        } catch (Exception error) {
            throw new IOException("PASSPORT_XZ_URL");
        }
        if (host == null || !(host.equals("tenclass.net") || host.endsWith(".tenclass.net")
                || host.equals("xiaozhi.me") || host.endsWith(".xiaozhi.me"))) {
            throw new IOException("PASSPORT_XZ_HOST");
        }
        Request.Builder builder = new Request.Builder().url(url);
        JSONObject headers = new JSONObject(headersJson == null ? "{}" : headersJson);
        for (java.util.Iterator<String> keys = headers.keys(); keys.hasNext(); ) {
            String key = keys.next();
            builder.header(key, headers.getString(key));
        }
        client = new OkHttpClient.Builder()
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(0, TimeUnit.SECONDS)
                .writeTimeout(20, TimeUnit.SECONDS)
                .pingInterval(10, TimeUnit.SECONDS)
                .build();
        socket = client.newWebSocket(builder.build(), new WebSocketListener() {
            @Override public void onOpen(WebSocket webSocket, Response response) {
                opened.countDown();
            }
            @Override public void onMessage(WebSocket webSocket, String text) {
                if (text == null) return;
                if (!events.offer(text)) close();
            }
            @Override public void onMessage(WebSocket webSocket, ByteString bytes) {
                lastVoice=System.nanoTime();
                // TTS audio from XiaoZhi is not played directly; the reply text
                // is spoken by Passport's own speech pipeline instead.
            }
            @Override public void onFailure(WebSocket webSocket, Throwable error, Response response) {
                failure = response == null ? "PASSPORT_XZ_NET" : "PASSPORT_XZ_HTTP_" + response.code();
                signalClosed();
            }
            @Override public void onClosed(WebSocket webSocket, int code, String reason) {
                signalClosed();
            }
            @Override public void onClosing(WebSocket webSocket, int code, String reason) {
                try { webSocket.close(code, null); } catch (Exception ignored) { }
                signalClosed();
            }
        });
        if (!opened.await(20, TimeUnit.SECONDS)) {
            close();
            throw new IOException("PASSPORT_XZ_TIMEOUT");
        }
        if (failure != null) {
            close();
            throw new IOException(failure);
        }
    }

    private void signalClosed() {
        closed.set(true);
        opened.countDown();
        events.offer("{\"type\":\"__closed__\"}");
    }

    /** Send one JSON text protocol event. */
    public boolean sendText(String text) {
        WebSocket current = socket;
        return text != null && !closed.get() && current != null && current.send(text);
    }

    /** Encode 16 kHz mono PCM s16le and send it as 60 ms Opus frames. */
    public boolean sendPcm(byte[] pcm) {
        if (pcm == null || pcm.length < 2 || closed.get()) return false;
        try (OpusEncoder encoder = new OpusEncoder()) {
            ByteBuffer input = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN);
            short[] frame = new short[OPUS_FRAME_SAMPLES];
            int count = 0;
            int samples = pcm.length / 2;
            for (int i = 0; i < samples; i++) {
                frame[count++] = input.getShort();
                if (count == OPUS_FRAME_SAMPLES) {
                    if (!sendFrame(encoder, frame)) return false;
                    count = 0;
                    // Manual recordings have already finished. Pace only between
                    // frames and back off if OkHttp has pending writes.
                    if (i + 1 == samples) break;
                    WebSocket live = socket;
                    if (live == null || closed.get()) return false;
                    int delay=XiaoPacing.delayMs(live.queueSize());
                    // Tiny initial burst; retain the existing queue backpressure.
                    if(delay==6 && i<OPUS_FRAME_SAMPLES*4)continue;
                    try { Thread.sleep(delay); }
                    catch (InterruptedException error) {
                        Thread.currentThread().interrupt();
                        return false;
                    }
                }
            }
            if (count > 0) {
                Arrays.fill(frame, count, OPUS_FRAME_SAMPLES, (short) 0);
                if (!sendFrame(encoder, frame)) return false;
            }
            return true;
        } catch (Exception error) {
            return false;
        }
    }

    private boolean sendFrame(OpusEncoder encoder, short[] frame) {
        byte[] packet = encoder.packet(frame);
        WebSocket current = socket;
        return packet != null && !closed.get() && current != null && current.send(ByteString.of(packet));
    }

    /** Next text event, null on timeout, or a synthetic __closed__ event. */
    public String receive(long timeoutMs) {
        try {
            String event = events.poll(Math.max(0, timeoutMs), TimeUnit.MILLISECONDS);
            if (event != null) return event;
            return closed.get() ? "{\"type\":\"__closed__\"}" : null;
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            return "{\"type\":\"__closed__\"}";
        }
    }

    @Override public void close() {
        closed.set(true);
        WebSocket current = socket;
        socket = null;
        if (current != null) {
            try { current.close(1000, "bye"); } catch (Exception ignored) { }
            try { current.cancel(); } catch (Exception ignored) { }
        }
        opened.countDown();
        client.dispatcher().executorService().shutdown();
        client.connectionPool().evictAll();
    }
}
