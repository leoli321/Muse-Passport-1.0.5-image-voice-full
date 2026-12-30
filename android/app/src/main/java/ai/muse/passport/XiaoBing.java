package ai.muse.passport;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/** Only the fixed Bing search thumbnail service uses Android's normal DNS/proxy route.
 * Model-supplied URLs must stay on XiaoMedia's public-address-only client. */
final class XiaoBing {
    private XiaoBing() {}
    private static final int LIMIT = 6 * 1024 * 1024;
    private static final Pattern ALLOWED = Pattern.compile(
            "https://(?:tse?[1-4]\\.mm\\.bing\\.net|th\\.bing\\.com)/th\\?id=OIP\\." +
            "[A-Za-z0-9_-]{1,160}&w=480&h=320&c=6&pid=Api");
    private static final OkHttpClient CLIENT = new OkHttpClient.Builder()
            .followRedirects(false).followSslRedirects(false)
            .connectTimeout(3, TimeUnit.SECONDS).callTimeout(4, TimeUnit.SECONDS)
            .build();

    static boolean accepts(String url) {
        return url != null && ALLOWED.matcher(url).matches();
    }

    static byte[] fetch(String url) throws IOException {
        if (!accepts(url)) throw new IOException("Invalid Bing thumbnail");
        Request request = new Request.Builder().url(url).header("Accept","image/*").build();
        try (Response response = CLIENT.newCall(request).execute()) {
            ResponseBody body = response.body();
            if (response.code() != 200 || body == null || body.contentLength() > LIMIT)
                throw new IOException("Thumbnail unavailable");
            MediaType type = body.contentType();
            if (type == null || !"image".equals(type.type())) throw new IOException("Expected image");
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            InputStream in = body.byteStream();
            byte[] buf = new byte[16384];
            for (int n; (n = in.read(buf)) != -1;) {
                if (bytes.size() + n > LIMIT) throw new IOException("Oversize thumbnail");
                bytes.write(buf, 0, n);
            }
            if (bytes.size() == 0) throw new IOException("Empty thumbnail");
            return bytes.toByteArray();
        }
    }
}
