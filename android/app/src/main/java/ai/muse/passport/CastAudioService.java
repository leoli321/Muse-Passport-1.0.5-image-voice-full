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

import java.util.Arrays;
import java.util.function.Consumer;

/** Foreground recorder for app-only playback capture; it never uses the microphone source. */
public final class CastAudioService extends Service {
    static final String ACTION_STOP = "ai.muse.passport.CAST_AUDIO_STOP";
    private static final String ACTION_PLAYING = "ai.muse.passport.CAST_AUDIO_PLAYING";
    static final String EXTRA_SESSION = "cast_audio_session";
    static final String EXTRA_RESULT = "cast_audio_result";
    static final String EXTRA_DATA = "cast_audio_data";
    private static final int NOTIFICATION_ID = 7;
    private static final Object LOCK = new Object();
    private static final Ring RING = new Ring();
    private static long activeSession;
    private static Consumer<String> statusSink;

    private volatile boolean running;
    private volatile boolean playing = true;
    private long session;
    private AudioRecord record;
    private MediaProjection projection;
    private Thread reader;

    static void registerStatus(long token, Consumer<String> sink) {
        synchronized (LOCK) {
            if (token >= activeSession) {
                activeSession = token;
                statusSink = sink;
                RING.clear();
            }
        }
    }

    static void unregisterStatus(long token) {
        synchronized (LOCK) {
            if (activeSession == token) statusSink = null;
        }
    }

    static byte[] pull(long token) {
        synchronized (LOCK) {
            if (token != activeSession) return new byte[0];
            return RING.take();
        }
    }

    static void setPlaying(long token, boolean value) {
        synchronized (LOCK) {
            if (token != activeSession) return;
            if (!value) RING.clear();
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
                RING.clear();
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
            fail("音频投送启动失败，继续手机播放");
        }
        return START_NOT_STICKY;
    }

    private void startCapture() {
        stopRecorderOnly();
        AudioPlaybackCaptureConfigurationCompat config = new AudioPlaybackCaptureConfigurationCompat(projection);
        int min = AudioRecord.getMinBufferSize(8000, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT);
        if (min <= 0) min = 4096;
        record = new AudioRecord.Builder().setAudioFormat(new AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(8000)
                        .setChannelMask(AudioFormat.CHANNEL_IN_MONO).build())
                .setBufferSizeInBytes(Math.max(min, 4096))
                .setAudioPlaybackCaptureConfig(config.value).build();
        if (record.getState() != AudioRecord.STATE_INITIALIZED) throw new IllegalStateException("recorder unavailable");
        final long generation = session;
        projection.registerCallback(new MediaProjection.Callback() {
            @Override public void onStop() { if (generation == session) fail("投送已停止，继续手机播放"); }
        }, null);
        record.startRecording();
        if (record.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) throw new IllegalStateException("recording unavailable");
        running = true;
        reader = new Thread(() -> readLoop(generation), "CastAudio");
        reader.start();
    }

    private void readLoop(long generation) {
        short[] pcm = new short[512];
        while (running && generation == session) {
            int count = record.read(pcm, 0, pcm.length);
            if (count <= 0) continue;
            if (!playing || generation != activeSession) continue;
            int peak = 0;
            for (int i = 0; i < count; i++) peak = Math.max(peak, Math.abs((int) pcm[i]));
            if (peak <= 8) continue; // Do not expose pure silence.
            byte[] encoded = new byte[count];
            for (int i = 0; i < count; i++) encoded[i] = linearToMulaw(pcm[i]);
            synchronized (LOCK) { if (generation == activeSession && playing) RING.add(encoded); }
        }
    }

    private void fail(String message) {
        notifyStatus(message);
        stopCapture();
    }

    private void notifyStatus(String message) {
        Consumer<String> sink;
        synchronized (LOCK) { sink = session == activeSession ? statusSink : null; }
        if (sink != null) sink.accept(message);
    }

    private void stopRecorderOnly() {
        running = false;
        Thread old = reader;
        if (old != null && old != Thread.currentThread()) {
            try { old.join(200); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
        }
        reader = null;
        if (record != null) { record.stop(); record.release(); record = null; }
        if (projection != null) { projection.stop(); projection = null; }
    }

    private void stopCapture() {
        stopRecorderOnly();
        synchronized (LOCK) {
            if (activeSession == session) { RING.clear(); statusSink = null; activeSession = 0; }
        }
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    @Override public void onDestroy() { stopRecorderOnly(); if (current == this) current = null; super.onDestroy(); }
    @Override public IBinder onBind(Intent intent) { return null; }

    static byte linearToMulaw(short sample) {
        int value = sample;
        int sign = value < 0 ? 0x80 : 0;
        if (value < 0) value = -value;
        if (value > 32635) value = 32635;
        value += 132;
        int exponent = 7;
        for (int mask = 0x4000; exponent > 0 && (value & mask) == 0; exponent--, mask >>= 1) { }
        int mantissa = (value >> (exponent + 3)) & 0x0f;
        return (byte) ~(sign | (exponent << 4) | mantissa);
    }

    private static final class Ring {
        private final byte[] data = new byte[2000];
        private int start, size;
        void clear() { start = size = 0; }
        void add(byte[] bytes) {
            int from = Math.max(0, bytes.length - data.length);
            for (int i = from; i < bytes.length; i++) {
                if (size == data.length) { start = (start + 1) % data.length; size--; }
                data[(start + size) % data.length] = bytes[i]; size++;
            }
        }
        byte[] take() {
            if (size == 0) return new byte[0];
            int count = Math.min(size, 2000);
            byte[] out = new byte[count];
            int from = size > 1000 ? size - 1000 : 0; // First pull is about 125 ms, not stale backlog.
            count = size - from;
            for (int i = 0; i < count; i++) out[i] = data[(start + from + i) % data.length];
            start = (start + size) % data.length; size = 0;
            return out;
        }
    }

    /** Keeps the API reference in one place while retaining an API 26 class file. */
    private static final class AudioPlaybackCaptureConfigurationCompat {
        final android.media.AudioPlaybackCaptureConfiguration value;
        AudioPlaybackCaptureConfigurationCompat(MediaProjection projection) {
            value = new android.media.AudioPlaybackCaptureConfiguration.Builder(projection)
                    .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                    .addMatchingUid(Process.myUid()).build();
        }
    }
}
