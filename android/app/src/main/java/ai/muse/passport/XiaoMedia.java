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
    /** Public online-music hosts only; uses the phone's normal VPN/network route. */
    private static final OkHttpClient MUSIC = new OkHttpClient.Builder()
            .followRedirects(true).followSslRedirects(true)
            .connectTimeout(6,TimeUnit.SECONDS).readTimeout(12,TimeUnit.SECONDS).build();

    static boolean musicHost(String host){
        return "music.163.com".equals(host) || "audio-ssl.itunes.apple.com".equals(host)
                || "audio.itunes.apple.com".equals(host) || (host!=null && host.endsWith(".music.126.net")
                && host.length()>".music.126.net".length() && !host.startsWith("."));
    }
    static boolean musicUrl(String url){
        HttpUrl u=url==null?null:HttpUrl.parse(url);
        return u!=null && u.isHttps() && u.port()==443 && u.username().isEmpty()
                && u.password().isEmpty() && musicHost(u.host());
    }
    private static byte[] downloadMusic(String url,long millis,ReplyAudio.Check check)throws Exception {
        long end=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(Math.min(millis,30000));
        // music.163.com rejects the default OkHttp User-Agent with HTTP 200 + a
        // tiny JSON body ({"code":-460,...}) instead of redirecting to the MP3.
        // Use an ordinary browser request with the NetEase referer; without this
        // both the phone preview and the board speech stream report IOException.
        Request request=new Request.Builder().url(url)
                .header("User-Agent","Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36")
                .header("Accept","audio/mpeg,audio/*;q=0.9,*/*;q=0.8")
                .header("Accept-Language","zh-CN,zh;q=0.9")
                .header("Accept-Encoding","identity")
                .header("Referer","https://music.163.com/").build();
        Call call=MUSIC.newCall(request);
        call.timeout().deadlineNanoTime(end);
        try(Response response=call.execute()){
            ResponseBody body=response.body();
            HttpUrl last=response.request().url();
            if(!response.isSuccessful() || body==null)throw new ReplyAudio.Failure("音乐下载失败 HTTP "+response.code());
            if(body.contentLength()>16*1024*1024)throw new ReplyAudio.Failure("音乐超过 16 MB");
            if(!musicHost(last.host()) || last.host().endsWith(".music.126.net") && !last.isHttps()
                    && !last.encodedPath().endsWith(".mp3"))
                throw new ReplyAudio.Failure("音乐跳转到了不支持的地址");
            MediaType type=body.contentType();
            if(type!=null && (type.type().equals("application") || type.type().equals("text"))
                    && !type.subtype().equals("octet-stream"))
                throw new ReplyAudio.Failure("音乐服务没有返回音频（可能无版权或需要会员）");
            ByteArrayOutputStream bytes=new ByteArrayOutputStream();
            InputStream stream=body.byteStream();
            byte[] buf=new byte[16384];
            for(int n;(n=stream.read(buf))!=-1;){
                check.run();
                if(bytes.size()+n>16*1024*1024)throw new ReplyAudio.Failure("音乐超过 16 MB");
                bytes.write(buf,0,n);
            }
            if(bytes.size()<1024)throw new ReplyAudio.Failure("没有取到可播放的音乐（可能无版权或需要会员）");
            return bytes.toByteArray();
        }catch(java.io.IOException e){
            if(e instanceof ReplyAudio.Failure)throw e;
            throw new ReplyAudio.Failure("音乐下载中断："+DownloadFailure.describe(e)+DownloadFailure.site("music.163.com",null));
        }
    }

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
        if(!image && !video && musicUrl(url))return downloadMusic(url,millis,check);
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
