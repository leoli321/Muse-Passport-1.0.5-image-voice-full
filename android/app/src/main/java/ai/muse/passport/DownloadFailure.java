package ai.muse.passport;
import java.net.*;
import java.security.cert.CertificateException;
import javax.net.ssl.*;

/** Why a file could not be fetched, without the full link or the raw exception text. */
final class DownloadFailure {
    private DownloadFailure(){}
    static String describe(Throwable error) {
        boolean tls=false;
        for(Throwable cause=error;cause!=null;cause=cause.getCause()) {
            if(cause instanceof CertificateException || cause instanceof SSLPeerUnverifiedException)return "网站证书不受信任，可能被 VPN、代理或网络拦截，请检查手机时间和 VPN";
            if(cause instanceof UnknownHostException)return "域名解析失败，请检查网络和 VPN 规则";
            if(cause instanceof SocketTimeoutException)return "连接超时，请检查网络和 VPN 规则";
            if(cause instanceof ConnectException)return "无法连接网站，请检查网络和 VPN 规则";
            tls|=cause instanceof SSLException;
        }
        return tls?"加密连接被中断"+detail(error)+"，请检查网络和 VPN 规则":error.getClass().getSimpleName();
    }
    /** Fixed words only: exception messages can contain addresses. */
    private static String detail(Throwable error) {
        for(Throwable cause=error;cause!=null;cause=cause.getCause()) {
            String text=String.valueOf(cause.getMessage()).toLowerCase(java.util.Locale.ROOT);
            if(text.contains("reset"))return "（连接被重置）";
            if(text.contains("closed") || cause instanceof java.io.EOFException)return "（对方关闭了连接）";
            if(text.contains("unrecognized_name") || text.contains("unrecognized name"))return "（服务器不认识这个域名）";
            if(text.contains("handshake_failure") || text.contains("protocol_version"))return "（服务器拒绝了加密方式）";
            if(text.contains("alert"))return "（服务器返回加密错误）";
            if(text.contains("wrong_version") || text.contains("wrong version") || text.contains("plaintext"))return "（对方返回的不是加密数据）";
        }
        return "";
    }
    /** The host alone, which is what a VPN rule needs; never the path or query of the link. */
    static String site(String host,java.net.InetSocketAddress peer) {
        if(peer==null)return "（网站 "+host+"）";
        InetAddress address=peer.getAddress();
        return "（网站 "+host+(peer.getHostString().equals(host)?"":"，连接 "+peer.getHostString())+(address==null?"":"，IP "+address.getHostAddress())+"）";
    }
}
