package ai.muse.passport;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/**
 * Fetches a picture link from the conversation for the Passport and turns it
 * into a small baseline JPEG (<= 240x161, the reply image area on the ST7789).
 * The phone handles PNG / WebP / GIF / BMP and alpha, so the device only ever
 * sees a plain JPEG streamed over the BLE request channel.
 */
final class ReplyImage {
    private static final String TAG = "MuseReplyImage";
    static final int MAX_W = 240;
    static final int MAX_H = 161;
    private static final int MAX_BYTES = 8 * 1024 * 1024;
    private static final int QUALITY = 78;

    private static final OkHttpClient CLIENT = new OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .callTimeout(40, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build();

    /** For the diagnostic report: never contains the link. */
    static volatile String result = "Passport 还没有请求过图片";

    private ReplyImage() {}

    static byte[] selected(InputStream in) throws IOException {
        byte[] data = readLimited(in);
        return data == null ? null : convert(data);
    }

    static byte[] testCard() {
        Bitmap bmp = Bitmap.createBitmap(240, 152, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bmp);
        canvas.drawColor(0xff17233d);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        int[] colors = {0xffef5350,0xffffc857,0xff26c692,0xff47b7fe,0xffbe92fc};
        for (int i=0; i<colors.length; i++) {
            paint.setColor(colors[i]);
            canvas.drawRoundRect(14+i*43,14,53+i*43,89,6,6,paint);
        }
        paint.setColor(Color.WHITE);
        paint.setTextSize(22);
        paint.setTextAlign(Paint.Align.CENTER);
        canvas.drawText("Passport   1.0.49",120,127,paint);
        ByteArrayOutputStream buffer=new ByteArrayOutputStream();
        bmp.compress(Bitmap.CompressFormat.JPEG,QUALITY,buffer);
        bmp.recycle();
        return buffer.toByteArray();
    }

    static byte[] convert(byte[] raw) {
        byte[] jpeg;
        try {
            jpeg = toJpeg(raw, "inline");
        } catch (RuntimeException e) {
            Log.w(TAG, "inline picture failed: " + e);
            jpeg = null;
        }
        result = jpeg == null ? "图片格式无法解码（" + raw.length + " 字节）" : "已转换为 " + jpeg.length + " 字节，等待 Passport 显示";
        return jpeg;
    }

    /** Encodes a captured video frame into the same board-safe JPEG. */
    static byte[] fromBitmap(Bitmap bmp) {
        if (bmp == null) return null;
        try {
            ByteArrayOutputStream raw = new ByteArrayOutputStream();
            bmp.compress(Bitmap.CompressFormat.JPEG, 90, raw);
            return toJpeg(raw.toByteArray(), "inline");
        } catch (RuntimeException e) {
            Log.w(TAG, "frame encode failed: " + e);
            return null;
        }
    }

    /** Blocking; called from a background thread by passport_bridge.py. */
    static byte[] fetch(String url) {
        if (url == null) return null;
        String u = url.trim();
        if (!(u.startsWith("http://") || u.startsWith("https://"))) {
            Log.w(TAG, "unsupported url scheme");
            return null;
        }
        // The app allows no cleartext traffic, and picture hosts all serve HTTPS.
        if (u.startsWith("http://")) u = "https://" + u.substring(7);
        String site = "";
        try {
            Request req = new Request.Builder()
                    .url(u)
                    .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) MusePassport/1.0.28")
                    .header("Accept", "image/*,*/*;q=0.8")
                    .build();
            site = DownloadFailure.site(req.url().host(), null);
            try (Response resp = CLIENT.newCall(req).execute()) {
                if (!resp.isSuccessful() || resp.body() == null) {
                    Log.w(TAG, "picture HTTP " + resp.code());
                    result = "图片下载失败 HTTP " + resp.code() + site;
                    return null;
                }
                byte[] raw = readLimited(resp.body().byteStream());
                if (raw == null || raw.length == 0) {
                    Log.w(TAG, "picture empty or over " + MAX_BYTES + " bytes");
                    result = "图片为空或超过 8 MB" + site;
                    return null;
                }
                byte[] jpeg = convert(raw);
                result += site;
                if (jpeg != null) {
                    Log.i(TAG, "picture ready: " + raw.length + "B -> " + jpeg.length + "B JPEG");
                }
                return jpeg;
            }
        } catch (Exception e) {
            Log.w(TAG, "picture fetch failed: " + e);
            result = "图片下载失败 " + DownloadFailure.describe(e) + site;
            return null;
        }
    }

    private static byte[] readLimited(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(32768);
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) {
            if (out.size() + n > MAX_BYTES) return null;
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    private static byte[] toJpeg(byte[] raw, String url) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(raw, 0, raw.length, bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            Log.w(TAG, "not a decodable image (" + bounds.outMimeType + ") " + url);
            return null;
        }
        int sample = 1;
        while ((bounds.outWidth / (sample * 2)) >= MAX_W
                || (bounds.outHeight / (sample * 2)) >= MAX_H) {
            sample *= 2;
        }
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = sample;
        opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
        Bitmap src = BitmapFactory.decodeByteArray(raw, 0, raw.length, opts);
        if (src == null) {
            Log.w(TAG, "decode failed (" + bounds.outMimeType + ")");
            return null;
        }
        int sw = src.getWidth(), sh = src.getHeight();
        float scale = Math.min((float) MAX_W / sw, (float) MAX_H / sh);
        if (scale > 1f && sw >= 8 && sh >= 8) scale = 1f; // keep small pictures as they are
        int w = Math.max(1, Math.round(sw * scale));
        int h = Math.max(1, Math.round(sh * scale));
        if (w < 8 || h < 8) { // the firmware refuses pictures under 8px
            float up = Math.max(8f / w, 8f / h);
            w = Math.min(MAX_W, Math.max(8, Math.round(w * up)));
            h = Math.min(MAX_H, Math.max(8, Math.round(h * up)));
        }
        Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        c.drawColor(Color.WHITE); // transparent PNG/WebP becomes white, not black
        Paint p = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
        c.drawBitmap(src, new Rect(0, 0, sw, sh), new Rect(0, 0, w, h), p);
        ByteArrayOutputStream jpg = new ByteArrayOutputStream(16384);
        boolean ok = out.compress(Bitmap.CompressFormat.JPEG, QUALITY, jpg);
        for(int q=65;ok && jpg.size()>12288 && q>=39;q-=13){
            jpg.reset();
            ok=out.compress(Bitmap.CompressFormat.JPEG,q,jpg);
        }
        src.recycle();
        out.recycle();
        if (!ok) return null;
        Log.i(TAG, "converted " + bounds.outWidth + "x" + bounds.outHeight + " " + bounds.outMimeType
                + " -> " + w + "x" + h + " JPEG (sample " + sample + ")");
        return jpg.toByteArray();
    }
}


