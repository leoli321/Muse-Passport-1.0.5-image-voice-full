package ai.muse.passport;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.IBinder;
import android.os.Process;
import android.util.Log;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;

/**
 * Foreground recorder for app-only playback capture; it never uses the
 * microphone source. Captured PCM is resampled to 8 kHz mono, encoded as
 * 50 ms (400-sample) IMA ADPCM frames (200 bytes each) and sent as one raw
 * BLE write per frame. The tiny codec state keeps the board heap free for
 * live video JPEG frames, unlike the 18 KB Opus decoder.
 */
public final class CastAudioService extends Service {
    static final String ACTION_STOP = "ai.muse.passport.CAST_AUDIO_STOP";
    private static final String ACTION_PLAYING = "ai.muse.passport.CAST_AUDIO_PLAYING";
    static final String EXTRA_SESSION = "cast_audio_session";
    static final String EXTRA_RESULT = "cast_audio_result";
    static final String EXTRA_DATA = "cast_audio_data";
    private static final String TAG = "CastAudio";
    private static final int NOTIFICATION_ID = 7;
    private static final int FRAME_SAMPLES = 400;      // 50 ms at 8 kHz, one 200-byte ADPCM frame
    private static final int MAX_PACKETS = 24;         // 1.2 s of audio
    private static final int[] RATES = {48000, 44100, 16000};
    private static final Object LOCK = new Object();
    private static final ArrayDeque<byte[]> PACKETS = new ArrayDeque<>();
    private static long activeSession;
    private static Consumer<String> statusSink;

    private volatile boolean running;
    private volatile boolean playing = true;
    private long session;
    private AudioRecord record;
    private MediaProjection projection;
    private Thread reader;

    static void log(String message) { Log.i(TAG, message); }

    static void registerStatus(long token, Consumer<String> sink) {
        synchronized (LOCK) {
            if (token >= activeSession) {
                activeSession = token;
                statusSink = sink;
                PACKETS.clear();
            }
        }
    }

    static void unregisterStatus(long token) {
        synchronized (LOCK) {
            if (activeSession == token) statusSink = null;
        }
        log("close session=" + token);
    }

    /** Newly encoded IMA ADPCM frames for this session, oldest first; empties the queue. */
    static List<byte[]> drain(long token) {
        synchronized (LOCK) {
            if (token != activeSession || PACKETS.isEmpty()) return Collections.emptyList();
            List<byte[]> out = new ArrayList<>(PACKETS);
            PACKETS.clear();
            return out;
        }
    }

    private static void offer(long token, byte[] packet) {
        synchronized (LOCK) {
            if (token != activeSession) return;
            while (PACKETS.size() >= MAX_PACKETS) PACKETS.pollFirst();
            PACKETS.addLast(packet);
        }
    }

    static void setPlaying(long token, boolean value) {
        synchronized (LOCK) {
            if (token != activeSession) return;
            if (!value) PACKETS.clear();
        }
        // The recorder keeps draining while paused, so old playback cannot surface later.
        CastAudioService service = current;
        if (service != null && service.session == token) service.playing = value;
    }

    private static volatile CastAudioService current;

    @Override public void onCreate() {
        super.onCreate();
        current = this;
        NotificationManager manager = getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(
                "cast_audio", "媒体投送", NotificationManager.IMPORTANCE_LOW));
    }

    private Notification notification() {
        return new Notification.Builder(this, "cast_audio")
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(getString(R.string.app_name))
                .setContentText("正在投送本应用媒体音频")
                .setOngoing(true).build();
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) return START_NOT_STICKY;
        long token = intent.getLongExtra(EXTRA_SESSION, 0);
        if (ACTION_STOP.equals(intent.getAction())) {
            if (token == session) stopCapture();
            return START_NOT_STICKY;
        }
        if (ACTION_PLAYING.equals(intent.getAction())) {
            setPlaying(token, intent.getBooleanExtra("playing", true));
            return START_NOT_STICKY;
        }
        if (token == 0 || token < activeSession) return START_NOT_STICKY;
        if (token != activeSession) {
            synchronized (LOCK) {
                activeSession = token;
                PACKETS.clear();
            }
        }
        session = token;
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
            } else {
                startForeground(NOTIFICATION_ID, notification());
            }
            MediaProjectionManager manager = getSystemService(MediaProjectionManager.class);
            projection = manager.getMediaProjection(intent.getIntExtra(EXTRA_RESULT, -1),
                    intent.getParcelableExtra(EXTRA_DATA));
            if (projection == null) throw new IllegalStateException("projection unavailable");
            startCapture();
        } catch (RuntimeException e) {
            Log.w(TAG, "cast audio start failed session=" + token, e);
            fail("音频投送启动失败，继续手机播放");
        }
        return START_NOT_STICKY;
    }

    private void startCapture() {
        stopReaderOnly();
        AudioPlaybackCaptureConfigurationCompat config = new AudioPlaybackCaptureConfigurationCompat(projection);
        final long generation = session;
        projection.registerCallback(new MediaProjection.Callback() {
            @Override public void onStop() { if (generation == session) fail("投送已停止，继续手机播放"); }
        }, null);
        RuntimeException last = null;
        int rate = 0;
        AudioRecord rec = null;
        for (int candidate : RATES) {
            AudioRecord attempt = null;
            try {
                int min = AudioRecord.getMinBufferSize(candidate, AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT);
                attempt = new AudioRecord.Builder().setAudioFormat(new AudioFormat.Builder()
                                .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(candidate)
                                .setChannelMask(AudioFormat.CHANNEL_IN_MONO).build())
                        .setBufferSizeInBytes(Math.max(min > 0 ? min : 4096, 4096))
                        .setAudioPlaybackCaptureConfig(config.value).build();
                if (attempt.getState() != AudioRecord.STATE_INITIALIZED) {
                    throw new IllegalStateException("recorder state " + attempt.getState());
                }
                attempt.startRecording();
                if (attempt.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
                    throw new IllegalStateException("recording state " + attempt.getRecordingState());
                }
                rec = attempt;
                rate = candidate;
                break;
            } catch (RuntimeException e) {
                last = e;
                Log.w(TAG, "playback capture unavailable at " + candidate + " Hz: " + e);
                if (attempt != null) { try { attempt.release(); } catch (RuntimeException ignored) { } }
            }
        }
        if (rec == null) {
            throw new IllegalStateException("no capture rate available", last);
        }
        record = rec;
        running = true;
        final AudioRecord captureRecord = rec;
        final int captureRate = rate;
        log("capture started session=" + generation + " rate=" + rate + " buffer=" + rec.getBufferSizeInFrames());
        reader = new Thread(() -> readLoop(generation, captureRecord, captureRate), "CastAudio");
        reader.start();
    }

    /** Feeds captured PCM into 400-sample frames and queues one ADPCM packet per frame. */
    private void readLoop(long generation, AudioRecord rec, int rate) {
        final AdpcmEncoder encoder = new AdpcmEncoder();
        final short[] in = new short[960];
        final short[] frame = new short[FRAME_SAMPLES];
        final double step = rate / 8000.0;
        int fill = 0;
        double pos = 0;
        double prev = 0;
        boolean first = true;
        long reads = 0, frames = 0, bytes = 0, dropped = 0, peak = 0, lastLog = System.currentTimeMillis();
        try {
            while (running && generation == session) {
                int count = rec.read(in, 0, in.length);
                if (count <= 0) {
                    if (count < 0) { log("read error " + count); try { Thread.sleep(20); } catch (InterruptedException e) { break; } }
                    continue;
                }
                reads++;
                if (!playing || generation != activeSession) { fill = 0; pos = 0; first = true; continue; }
                if (first) { prev = in[0]; pos = 0; first = false; }
                for (int i = 0; i < count; i++) {
                    int v = Math.abs((int) in[i]); if (v > peak) peak = v;
                }
                // Virtual buffer [prev, in[0..count-1]]: output samples sit at fractional positions.
                while (pos < count) {
                    int i = (int) pos;
                    double f = pos - i;
                    double a = (i == 0) ? prev : in[i - 1];
                    double b = in[i];
                    frame[fill++] = (short) Math.round(a + (b - a) * f);
                    if (fill == FRAME_SAMPLES) {
                        fill = 0;
                        byte[] packet = encoder.packet(frame);
                        frames++;
                        bytes += packet.length;
                        if (playing && generation == activeSession) offer(generation, packet);
                        else dropped++;
                    }
                    pos += step;
                }
                prev = in[count - 1];
                pos -= count;
                long now = System.currentTimeMillis();
                if (now - lastLog >= 5000) {
                    lastLog = now;
                    log("session=" + generation + " rate=" + rate + " reads=" + reads + " frames=" + frames
                            + " bytes=" + bytes + " peak=" + peak + " dropped=" + dropped);
                }
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "capture read failed", e);
        }
        log("read loop ended session=" + generation + " frames=" + frames + " bytes=" + bytes + " peak=" + peak);
    }

    /** IMA ADPCM, 4 bits per sample, matching esp32/components/muse/muse_adpcm.c. */
    private static final class AdpcmEncoder {
        private static final int[] STEPS = {
                7, 8, 9, 10, 11, 12, 13, 14, 16, 17, 19, 21, 23, 25, 28, 31, 34, 37, 41, 45, 50, 55, 60, 66,
                73, 80, 88, 97, 107, 118, 130, 143, 157, 173, 190, 209, 230, 253, 279, 307, 337, 371, 408,
                449, 494, 544, 598, 658, 724, 796, 876, 963, 1060, 1166, 1282, 1411, 1552, 1707, 1878, 2066,
                2272, 2499, 2749, 3024, 3327, 3660, 4026, 4428, 4871, 5358, 5894, 6484, 7132, 7845, 8630,
                9493, 10442, 11487, 12635, 13899, 15289, 16818, 18500, 20350, 22385, 24623, 27086, 29794,
                32767
        };
        private static final int[] INDEX_STEP = { -1, -1, -1, -1, 2, 4, 6, 8 };
        private int pred, index;

        byte[] packet(short[] pcm) {
            byte[] out = new byte[pcm.length / 2];
            for (int i = 0; i < pcm.length; i += 2) {
                int lo = encode(pcm[i]);
                int hi = encode(pcm[i + 1]);
                out[i / 2] = (byte) (lo | (hi << 4));
            }
            return out;
        }

        private int encode(short sample) {
            int diff = (int) sample - pred;
            int code = 0;
            if (diff < 0) { code = 8; diff = -diff; }
            int st = STEPS[index];
            if (diff >= st) { code |= 4; diff -= st; }
            if (diff >= (st >> 1)) { code |= 2; diff -= st >> 1; }
            if (diff >= (st >> 2)) code |= 1;
            int d = st >> 3;
            if ((code & 4) != 0) d += st;
            if ((code & 2) != 0) d += st >> 1;
            if ((code & 1) != 0) d += st >> 2;
            int next = pred + (((code & 8) != 0) ? -d : d);
            pred = Math.max(-32768, Math.min(32767, next));
            int idx = index + INDEX_STEP[code & 7];
            index = Math.max(0, Math.min(88, idx));
            return code;
        }
    }

    private void fail(String message) {
        log("fail: " + message);
        notifyStatus(message);
        stopCapture();
    }

    private void notifyStatus(String message) {
        Consumer<String> sink;
        synchronized (LOCK) { sink = session == activeSession ? statusSink : null; }
        if (sink != null) sink.accept(message);
    }

    private void stopReaderOnly() {
        running = false;
        AudioRecord old = record;
        record = null;
        if (old != null) { try { old.stop(); } catch (RuntimeException ignored) { } }
        Thread t = reader;
        reader = null;
        if (t != null && t != Thread.currentThread()) {
            try { t.join(500); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }
        if (old != null) { try { old.release(); } catch (RuntimeException ignored) { } }
    }

    private void stopRecorderOnly() {
        stopReaderOnly();
        MediaProjection p = projection;
        projection = null;
        if (p != null) { try { p.stop(); } catch (RuntimeException ignored) { } }
    }

    private void stopCapture() {
        stopRecorderOnly();
        synchronized (LOCK) {
            PACKETS.clear();
            if (activeSession == session) { statusSink = null; activeSession = 0; }
        }
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    @Override public void onDestroy() {
        log("service destroyed session=" + session);
        stopRecorderOnly();
        synchronized (LOCK) {
            PACKETS.clear();
            if (activeSession == session) { activeSession = 0; statusSink = null; }
        }
        stopForeground(STOP_FOREGROUND_REMOVE);
        if (current == this) current = null;
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    /** Keeps the API reference in one place while retaining an API 26 class file. */
    private static final class AudioPlaybackCaptureConfigurationCompat {
        final android.media.AudioPlaybackCaptureConfiguration value;
        AudioPlaybackCaptureConfigurationCompat(MediaProjection projection) {
            value = new android.media.AudioPlaybackCaptureConfiguration.Builder(projection)
                    // Match this app's own players regardless of whether their usage is
                    // reported as MEDIA, GAME or UNKNOWN; the platform still limits capture
                    // to those non-sensitive usages. Adding a USAGE_MEDIA filter here can
                    // miss VideoView/MediaPlayer tracks that report USAGE_UNKNOWN.
                    .addMatchingUid(Process.myUid()).build();
        }
    }
}
