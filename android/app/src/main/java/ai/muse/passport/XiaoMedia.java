package ai.muse.passport;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.Proxy;
import java.net.UnknownHostException;
import java.util.List;
import java.util.concurrent.TimeUnit;
import okhttp3.*;

/** Public media only. No Muse session, cookies or credentials on model-provided URLs. */
final class XiaoMedia {
    private XiaoMedia() {}
    private static final OkHttpClient HTTP = new OkHttpClient.Builder()
            .proxy(Proxy.NO_PROXY).dns(XiaoMedia::publicAddresses)
            .followRedirects(false).followSslRedirects(false)
            .connectTimeout(6,TimeUnit.SECONDS).readTimeout(10,TimeUnit.SECONDS).build();

    static List<InetAddress> publicAddresses(String host) throws UnknownHostException {
        List<InetAddress> addresses = Dns.SYSTEM.lookup(host);
        for (InetAddress a : addresses) {
            byte[] b = a.getAddress();
            int x = b[0] & 255, y = b[1] & 255;
            if (a.isAnyLocalAddress() || a.isLoopbackAddress() || a.isLinkLocalAddress()
                    || a.isSiteLocalAddress() || a.isMulticastAddress()
                    || (b.length == 16 && ((x & 0xe0) != 0x20 || (x == 32 && y == 2)))
                    || (b.length == 4 && (x == 0 || x >= 224 || (x == 100 && y >= 64 && y <= 127)
                        || (x == 198 && (y == 18 || y == 19)))))
                throw new UnknownHostException("Non-public media address");
        }
        return addresses;
    }

    static byte[] download(String url, boolean image, long millis, ReplyAudio.Check check) throws Exception {
        return download(url,image,millis,check,false);
    }
    static byte[] download(String url, boolean image, long millis, ReplyAudio.Check check,boolean video) throws Exception {
        int limit = (image ? 6 : 16) * 1024 * 1024;
        long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(Math.min(millis, image ? 10000 : 18000));
        HttpUrl target = HttpUrl.parse(url);
        for (int i = 0; i <= 3; i++) {
            check.run();
            if (target == null || !target.isHttps() || target.port() != 443
                    || !target.username().isEmpty() || !target.password().isEmpty()
                    || target.host().endsWith(".metaaivm.com") || !target.host().contains("."))
                throw new IOException("Invalid media link");
            Call call = HTTP.newCall(new Request.Builder().url(target).build());
            call.timeout().deadlineNanoTime(end);
            try (Response response = call.execute()) {
                if (response.isRedirect()) {
                    String to = response.header("Location");
                    target = to == null ? null : target.resolve(to);
                    continue;
                }
                ResponseBody body = response.body();
                if (!response.isSuccessful() || body == null || body.contentLength() > limit)
                    throw new IOException("Media unavailable or too large");
                MediaType type = body.contentType();
                if (type != null && !type.type().equals(image ? "image" : video ? "video" : "audio")
                        && !type.subtype().equals("octet-stream") && !( !image && type.subtype().equals("ogg")))
                    throw new IOException("Unexpected media type");
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                InputStream stream = body.byteStream();
                byte[] buf = new byte[16384];
                for (int n; (n = stream.read(buf)) != -1;) {
                    check.run();
                    if (bytes.size() + n > limit) throw new IOException("Media too large");
                    bytes.write(buf, 0, n);
                }
                if (bytes.size() == 0) throw new IOException("Empty media");
                return bytes.toByteArray();
            }
        }
        throw new IOException("Too many redirects");
    }
}
