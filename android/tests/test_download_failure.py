"""Run the real download failure descriptions."""
from pathlib import Path
import subprocess
import tempfile
import unittest

from test_empty_speech import JAVAC, ROOT

HARNESS = r'''
package ai.muse.passport;
import java.io.*;
import java.net.*;
import java.security.cert.*;
import javax.net.ssl.*;
class FailureHarness {
    static Exception tls(Throwable cause){Exception e=new SSLHandshakeException("https://secret/?token=x");if(cause!=null)e.initCause(cause);return e;}
    static void check(Exception e,String part){
        String text=DownloadFailure.describe(e);
        if(!text.contains(part) || text.contains("secret"))throw new AssertionError(text);
    }
    static void same(String a,String b){if(!a.equals(b))throw new AssertionError(a);}
    public static void main(String[] args) throws Exception {
        check(tls(null),"加密连接被中断");
        check(tls(new SocketException("Connection reset")),"加密连接被中断（连接被重置）");
        check(tls(new EOFException("secret")),"对方关闭了连接");
        check(tls(new SSLProtocolException("SSLV3_ALERT_HANDSHAKE_FAILURE secret")),"服务器拒绝了加密方式");
        check(tls(new SSLProtocolException("TLSV1_ALERT_INTERNAL_ERROR secret")),"服务器返回加密错误");
        check(tls(new CertificateException("secret")),"证书不受信任");
        check(new UnknownHostException("secret"),"域名解析失败");
        check(new SocketTimeoutException("secret"),"超时");
        check(new ConnectException("secret"),"无法连接");
        check(new IOException("secret"),"IOException");
        InetAddress ip=InetAddress.getByAddress("cdn.example",new byte[]{(byte)198,18,0,1});
        same(DownloadFailure.site("muse.ai",InetSocketAddress.createUnresolved("cdn.example",443)),"（网站 muse.ai，连接 cdn.example）");
        same(DownloadFailure.site("cdn.example",null),"（网站 cdn.example）");
        same(DownloadFailure.site("cdn.example",new InetSocketAddress(ip,443)),"（网站 cdn.example，IP 198.18.0.1）");
        same(DownloadFailure.site("muse.ai",new InetSocketAddress(ip,443)),"（网站 muse.ai，连接 cdn.example，IP 198.18.0.1）");
    }
}
'''


@unittest.skipUnless(JAVAC, 'Java toolchain unavailable')
class DownloadFailureTest(unittest.TestCase):
    def test_describes_the_cause_without_the_link(self):
        with tempfile.TemporaryDirectory() as directory:
            java = Path(directory) / 'FailureHarness.java'
            java.write_text(HARNESS, encoding='utf-8')
            subprocess.run([JAVAC, '-encoding', 'UTF-8', '-d', directory, str(java), str(ROOT / 'android/app/src/main/java/ai/muse/passport/DownloadFailure.java')], check=True)
            subprocess.run([str(Path(JAVAC).with_name('java')), '-cp', directory, 'ai.muse.passport.FailureHarness'], check=True)
