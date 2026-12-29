"""Run the real attachment download against a server that keeps dropping the connection."""
from pathlib import Path
import os
import subprocess
import tempfile
import unittest

from test_empty_speech import JAVAC, ROOT

CACHE = Path.home() / '.gradle/caches/modules-2/files-2.1'
JARS = [next((p for p in sorted(CACHE.glob(pattern)) if 'sources' not in p.name), None) for pattern in (
    'com.squareup.okhttp3/okhttp/4.12.0/*/*.jar', 'com.squareup.okio/okio-jvm/*/*/*.jar',
    'org.jetbrains.kotlin/kotlin-stdlib/1.9*/*/*.jar')]

HARNESS = r'''
package ai.muse.passport;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.TimeUnit;
import okhttp3.*;
class ResumeHarness {
    static final long MAX_BYTES=50L*1024*1024;
    static final OkHttpClient CLIENT=new OkHttpClient();
    static final OkHttpClient PLAIN=CLIENT.newBuilder().protocols(List.of(Protocol.HTTP_1_1)).dns(ResumeHarness::ipv4).build();
    static int tries;
    static InetSocketAddress peer;
    interface Check extends Retry.Check {}
    interface CallHolder {void set(Call call);}
    static class Failure extends IOException {Failure(String m){super(m);}}
    static class TooLarge extends Failure {TooLarge(){super("");}}
    static class RateLimited extends Failure {RateLimited(){super("");}}
    static byte[] audio=new byte[200_000];
    static List<String> ranges=Collections.synchronizedList(new ArrayList<>());
    static volatile boolean supportsRange,wrongRange,shortRange;
    static volatile String encoding;
    static void serve(ServerSocket server) {
        while(true)try(Socket s=server.accept()) {
            var in=new BufferedReader(new InputStreamReader(s.getInputStream()));String range="",line;
            while((line=in.readLine())!=null && !line.isEmpty())if(line.toLowerCase().startsWith("range: bytes="))range=line.substring(13);
                else if(line.toLowerCase().startsWith("accept-encoding:"))encoding=line.substring(16).trim();
            ranges.add(range);
            int from=supportsRange && !range.isEmpty()?Integer.parseInt(range.replace("-","")):0;
            boolean partial=from>0;int shown=wrongRange?0:from,end=partial && shortRange?Math.min(audio.length,from+50_000):audio.length;
            var out=s.getOutputStream();
            out.write(("HTTP/1.1 "+(partial?"206 Partial":"200 OK")+"\r\nContent-Type: audio/mpeg\r\nContent-Length: "+(end-from)
                +(partial?"\r\nContent-Range: bytes "+shown+"-"+(end-1)+"/"+audio.length:"")+"\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            // Without ranges only the third connection survives.
            int size=supportsRange?80_000:ranges.size()<3?80_000:audio.length;
            out.write(audio,from,Math.min(size,end-from));out.flush();
        }catch(IOException ignored){}
    }
''' + '%s' + r'''
    static void require(boolean ok){if(!ok)throw new AssertionError(ranges.toString());}
    static void fetch(String url,File file) throws Exception {
        ranges.clear();new FileOutputStream(file).close();
        Retry.run(20_000,new long[]{10,10,10},()->{},left->download(tries++%2==0?CLIENT:PLAIN,url,file,left,()->{},c->{}));
        require(Arrays.equals(Files.readAllBytes(file.toPath()),audio));
    }
    public static void main(String[] args) throws Exception {
        new Random(1).nextBytes(audio);
        var server=new ServerSocket(0,50,InetAddress.getLoopbackAddress());
        var thread=new Thread(()->serve(server));thread.setDaemon(true);thread.start();
        String url="http://127.0.0.1:"+server.getLocalPort()+"/a.mp3";
        File file=File.createTempFile("resume",".audio");file.deleteOnExit();
        supportsRange=true;fetch(url,file);
        require(ranges.size()==3 && ranges.get(0).isEmpty() && ranges.get(1).equals("80000-") && ranges.get(2).equals("160000-"));
        require("identity".equals(encoding)); // a gzip range cannot continue decoded bytes
        // A complete response for a shorter range is not the end of the file.
        shortRange=true;fetch(url,file);shortRange=false;
        require(ranges.equals(List.of("","80000-","130000-","180000-")));
        supportsRange=false;fetch(url,file);
        require(ranges.size()==3);
        // A reply for another range must not be glued on.
        supportsRange=true;wrongRange=true;ranges.clear();new FileOutputStream(file).close();
        try{download(CLIENT,url,file,5000,()->{},c->{});throw new AssertionError();}
        catch(Failure e){require(e.getMessage().contains("下载到 78 KB 时中断") && e.getMessage().contains("（网站 127.0.0.1）") && !e.getMessage().contains("a.mp3"));}
        try{download(CLIENT,url,file,5000,()->{},c->{});throw new AssertionError();}
        catch(Failure e){require(e.getMessage().contains("续传被拒绝") && file.length()==0);}
        System.exit(0);
    }
}
'''


@unittest.skipUnless(JAVAC and all(JARS), 'Java toolchain or OkHttp unavailable')
class DownloadResumeTest(unittest.TestCase):
    def test_continues_an_interrupted_download(self):
        sources = ROOT / 'android/app/src/main/java/ai/muse/passport'
        text = (sources / 'ReplyAudio.java').read_text(encoding='utf-8')
        methods = text[text.index('    private static void download('):text.index('    static void decode(')]
        upgrade = 'if(url.regionMatches(true,0,"http://",0,7))url="https://"+url.substring(7);'
        self.assertIn(upgrade, methods)
        with tempfile.TemporaryDirectory() as directory:
            java = Path(directory) / 'ResumeHarness.java'
            java.write_text(HARNESS.replace('%s', methods.replace(upgrade, '')), encoding='utf-8')
            classpath = os.pathsep.join([directory, *map(str, JARS)])
            subprocess.run([JAVAC, '-encoding', 'UTF-8', '-cp', classpath, '-d', directory, str(java),
                            str(sources / 'Retry.java'), str(sources / 'DownloadFailure.java')], check=True)
            subprocess.run([str(Path(JAVAC).with_name('java')), '-cp', classpath, 'ai.muse.passport.ResumeHarness'], check=True, timeout=60)
