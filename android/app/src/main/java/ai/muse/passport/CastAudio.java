package ai.muse.passport;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.projection.MediaProjectionManager;
import android.os.Build;

import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/** Starts one user-authorized, app-only media playback capture session. */
public final class CastAudio implements AutoCloseable {
    private static final int FIRST_REQUEST = 5000;
    private static final AtomicLong NEXT_SESSION = new AtomicLong(1);

    private final Activity activity;
    private final Consumer<String> status;
    private final long session = NEXT_SESSION.getAndIncrement();
    private final int permissionRequest = FIRST_REQUEST + (int) ((session * 2) % 1000000);
    private final int projectionRequest = permissionRequest + 1;
    private boolean closed;
    private boolean waitingProjection;

    public CastAudio(Activity a, Consumer<String> status) {
        if (a == null) throw new NullPointerException("activity");
        this.activity = a;
        Consumer<String> sink = status == null ? ignored -> {} : status;
        this.status = message -> a.runOnUiThread(() -> sink.accept(message));
    }

    /** Requests RECORD_AUDIO (required by playback capture) and the projection consent dialog. */
    public void start() {
        if (closed) return;
        if (Build.VERSION.SDK_INT < 29) {
            status.accept("连续投送需要 Android 10 或更高版本");
            return;
        }
        CastAudioService.registerStatus(session, status);
        if (activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            status.accept("需要音频捕获权限（仅媒体播放，不录麦克风）");
            activity.requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, permissionRequest);
            return;
        }
        requestProjection();
    }

    private void requestProjection() {
        if (closed || waitingProjection) return;
        waitingProjection = true;
        status.accept("请确认系统投送授权；只捕获本应用媒体播放");
        MediaProjectionManager manager = activity.getSystemService(MediaProjectionManager.class);
        activity.startActivityForResult(manager.createScreenCaptureIntent(), projectionRequest);
    }

    public boolean onActivityResult(int request, int result, Intent data) {
        if (request != projectionRequest) return false;
        waitingProjection = false;
        if (closed) return true;
        if (result != Activity.RESULT_OK || data == null) {
            status.accept("未授权投送，继续手机播放");
            return true;
        }
        try {
            Intent service = new Intent(activity, CastAudioService.class)
                    .putExtra(CastAudioService.EXTRA_SESSION, session)
                    .putExtra(CastAudioService.EXTRA_RESULT, result)
                    .putExtra(CastAudioService.EXTRA_DATA, data);
            if (Build.VERSION.SDK_INT >= 26) activity.startForegroundService(service);
            else activity.startService(service);
            status.accept("正在捕获本应用媒体播放");
        } catch (RuntimeException e) {
            CastAudioService.unregisterStatus(session);
            status.accept("无法启动投送，继续手机播放");
        }
        return true;
    }

    public boolean onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        if (request != permissionRequest) return false;
        if (closed || results == null || results.length == 0
                || results[0] != PackageManager.PERMISSION_GRANTED) {
            status.accept("未授予音频捕获权限，继续手机播放");
            return true;
        }
        requestProjection();
        return true;
    }

    public void setPlaying(boolean playing) {
        if (closed) return;
        CastAudioService.setPlaying(session, playing);
    }

    /** Newly encoded IMA ADPCM frames (8 kHz mono, 50 ms, 200 bytes each) since the last call. */
    public java.util.List<byte[]> drain() {
        return closed ? java.util.Collections.emptyList() : CastAudioService.drain(session);
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        waitingProjection = false;
        CastAudioService.unregisterStatus(session);
        // Plain stopService: the service cleans up in onDestroy(). Never startForegroundService()
        // for teardown - a foreground-started service that does not call startForeground() is killed.
        try {
            activity.stopService(new Intent(activity, CastAudioService.class));
        } catch (RuntimeException ignored) {
            // The service may already have been reclaimed; the session token still prevents reuse.
        }
    }
}
