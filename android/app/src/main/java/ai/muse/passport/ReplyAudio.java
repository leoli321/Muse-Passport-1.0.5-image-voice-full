package ai.muse.passport;
import android.media.*;
import java.io.*;
import java.nio.*;
import java.util.concurrent.TimeUnit;
import okhttp3.*;

/** Fetches and decodes the voice or audio file of a reply, as 16 kHz mono PCM. */
final class ReplyAudio {
    static final String NONE="Passport 还没有请求播放音频";
    static volatile String result=NONE;
    private static final java.util.ArrayDeque<String> HISTORY=new java.util.ArrayDeque<>();
    private static final long MAX_BYTES=50L*1024*1024;
    static volatile String link=""; // only for the report the user copies
    private static volatile java.net.InetSocketAddress peer; // of the latest attempt, also after a redirect
    private static final OkHttpClient CLIENT=new OkHttpClient.Builder().connectTimeout(15,TimeUnit.SECONDS)
            .readTimeout(20,TimeUnit.SECONDS)
            .eventListener(new EventListener(){
                @Override public void dnsStart(Call call,String host){peer=java.net.InetSocketAddress.createUnresolved(host,443);}
                @Override public void connectStart(Call call,java.net.InetSocketAddress address,java.net.Proxy proxy){peer=address;}
            }).build();
    // Some VPNs break IPv6 or HTTP/2 for one site only, so every second attempt avoids both.
    private static final OkHttpClient PLAIN=CLIENT.newBuilder().protocols(java.util.List.of(Protocol.HTTP_1_1))
            .connectionPool(new ConnectionPool()).dns(ReplyAudio::ipv4).build();
    private static final long BUDGET=50_000; // the device waits 60 s
    private static final long[] DELAYS={1000,2000,4000,5000,5000,5000,5000};
    private static final long[] CHANNEL_DELAYS={2000,5000}; // few: these requests reach Muse, which limits them
    static final class Source {
        final String url;final byte[] file;final Channel channel;
        Source(String url,byte[] file,Channel channel){this.url=url;this.file=file;this.channel=channel;}
    }
    /** The encrypted Muse connection, for files on the account's own server. */
    interface Channel {byte[] fetch(String url,long timeoutMillis,Check check) throws Exception;}
    interface Sink {void accept(short[] samples) throws Exception;}
    interface Check extends Retry.Check {}
    interface CallHolder {void set(Call call);}
    static class Failure extends IOException {Failure(String message){super(message);}}
    private static final class TooLarge extends Failure implements Retry.Permanent {TooLarge(){super("音频超过 50 MB");}}
    private static final class RateLimited extends Failure implements Retry.Permanent {RateLimited(){super("下载失败 HTTP 429，Muse 限流，请稍后再试");}}
    private static final class Refused extends Failure implements Retry.Permanent {Refused(String message){super(message);}}
    private ReplyAudio(){}

    /** That server has no public address: only the Muse connection reaches it. */
    static boolean onMuseServer(String url) {
        HttpUrl link=url==null?null:HttpUrl.parse(url);
        return link!=null && link.host().endsWith(".metaaivm.com") && link.encodedPath().startsWith("/media/");
    }
    static Failure channelFailure(int status) {
        if(status==429)return new RateLimited();
        if(status==401 || status==403)return new Refused("Muse 不允许 Passport 下载这个文件（Muse 通道 HTTP "+status+"）");
        if(status==413)return new Refused("文件超过 16 MB（Muse 通道）");
        if(status==-1)return new Refused("Muse 返回的是网页，不是文件（Muse 通道）");
        if(status==404)return new Failure("Muse 服务器上找不到这个文件（Muse 通道 HTTP 404）");
        return new Failure(status==0?"Muse 连接中断或超时（Muse 通道）":"下载失败（Muse 通道 HTTP "+status+"）");
    }

    static void record(String outcome) {
        result=outcome;
        synchronized(HISTORY){
            HISTORY.addLast(new java.text.SimpleDateFormat("HH:mm:ss",java.util.Locale.ROOT).format(new java.util.Date())+" "+outcome);
            if(HISTORY.size()>10)HISTORY.removeFirst();
        }
    }
    static String history(){synchronized(HISTORY){return String.join("\n",HISTORY);}}
    static void clear(){synchronized(HISTORY){HISTORY.clear();}result=NONE;link="";}
    /** Names the host at most; the report shows the full link on its own line. */
    static String reason(Exception e){return e instanceof Failure?e.getMessage():DownloadFailure.describe(e);}

    static void play(Source source,File directory,Sink sink,Check check,CallHolder calls) throws Exception {
        link=source.url==null?"（音频直接随消息发送，没有地址）":source.url;
        File file=File.createTempFile("reply-",".audio",directory);
        try {
            if(source.file!=null)try(OutputStream out=new FileOutputStream(file)){out.write(source.file);}
            else if(source.channel!=null){
                byte[][] body={null};
                Retry.run(BUDGET,CHANNEL_DELAYS,check,left->body[0]=source.channel.fetch(source.url,left,check));
                if(body[0].length==0)throw new Failure("音频文件为空（Muse 通道）");
                try(OutputStream out=new FileOutputStream(file)){out.write(body[0]);}
            }else { // Muse may announce a file before it can be fetched
                int[] tries={0};
                try{Retry.run(BUDGET,DELAYS,check,left->download(tries[0]++%2==0?CLIENT:PLAIN,source.url,file,left,check,calls));}
                catch(Failure e){throw new Failure(e.getMessage()+"（试了 "+tries[0]+" 次）");}
            }
            decode(file,sink,check);
        }finally{if(!file.delete())file.deleteOnExit();}
    }
    private static void download(OkHttpClient client,String url,File file,long timeout,Check check,CallHolder calls) throws Exception {
        // The app allows no cleartext traffic.
        if(url.regionMatches(true,0,"http://",0,7))url="https://"+url.substring(7);
        // Muse's links name one fixed file, so an interrupted download can continue.
        long have=file.length();
        Request.Builder request=new Request.Builder().url(url);
        if(have>0)request.header("Range","bytes="+have+"-");
        Call call=client.newCall(request.header("User-Agent","Mozilla/5.0 (Linux; Android 14) MusePassport/1.0.28")
                .header("Accept","audio/*,*/*;q=0.8").header("Accept-Encoding","identity").build()); // ranges count raw bytes
        call.timeout().timeout(timeout,TimeUnit.MILLISECONDS);calls.set(call);peer=null;
        try(Response response=execute(call)) {
            if(response.code()==429)throw new RateLimited();
            long size=resumedSize(have,response.code(),response.header("Content-Range"));boolean resumed=size>0;
            if(!resumed && (response.code()==206 || response.code()==416)){
                new FileOutputStream(file).close();throw new Failure("续传被拒绝 HTTP "+response.code());
            }
            if(!response.isSuccessful() || response.body()==null)throw new Failure("下载失败 HTTP "+response.code()+DownloadFailure.site(call.request().url().host(),null));
            MediaType type=response.body().contentType();
            if(type!=null && type.type().equals("text"))throw new Failure("链接是网页，不是音频文件");
            try(InputStream in=response.body().byteStream();OutputStream out=new FileOutputStream(file,resumed)) {
                byte[] buffer=new byte[16384];long total=resumed?have:0;
                for(int n;(n=read(in,buffer,call,total))>0;){
                    check.run();total+=n;if(total>MAX_BYTES)throw new TooLarge();
                    out.write(buffer,0,n);
                }
                if(total==0)throw new Failure("音频文件为空");
                if(resumed && total<size)throw new Failure("只下载了 "+total/1024+" KB，文件不完整"); // the server may send less than asked
            }
        }catch(IOException e){
            client.connectionPool().evictAll(); // never reuse the broken connection
            throw e;
        }finally{calls.set(null);}
    }
    static java.util.List<java.net.InetAddress> ipv4(String host) throws java.net.UnknownHostException {
        java.util.List<java.net.InetAddress> all=Dns.SYSTEM.lookup(host),v4=new java.util.ArrayList<>();
        for(java.net.InetAddress address:all)if(address instanceof java.net.Inet4Address)v4.add(address);
        return v4.isEmpty()?all:v4;
    }
    /** Full file size if the response continues at byte {@code have}, otherwise 0. */
    static long resumedSize(long have,int code,String range) {
        if(have<=0 || code!=206 || range==null || !range.startsWith("bytes "+have+"-"))return 0;
        try{return Long.parseLong(range.substring(range.indexOf('/')+1).trim());}catch(NumberFormatException e){return 0;}
    }
    private static int read(InputStream in,byte[] buffer,Call call,long total) throws IOException {
        try{return in.read(buffer);}
        catch(IOException e){
            if(call.isCanceled())throw e;
            throw new Failure("下载到 "+total/1024+" KB 时中断："+DownloadFailure.describe(e)+DownloadFailure.site(call.request().url().host(),peer));
        }
    }
    private static Response execute(Call call) throws IOException {
        try{return call.execute();}
        catch(IOException e){if(call.isCanceled())throw e;throw new Failure(DownloadFailure.describe(e)+DownloadFailure.site(call.request().url().host(),peer));}
    }
    static void decode(File file,Sink sink,Check check) throws Exception {
        MediaExtractor extractor=new MediaExtractor();MediaCodec codec=null;
        try(FileInputStream input=new FileInputStream(file)) {
            MediaFormat format=null;
            try{extractor.setDataSource(input.getFD());}catch(IOException e){throw new Failure("手机无法识别音频格式");}
            for(int i=0;i<extractor.getTrackCount() && format==null;i++) {
                MediaFormat track=extractor.getTrackFormat(i);String mime=track.getString(MediaFormat.KEY_MIME);
                if(mime!=null && mime.startsWith("audio/")){extractor.selectTrack(i);format=track;}
            }
            if(format==null)throw new Failure("文件里没有音频");
            codec=MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME));
            codec.configure(format,null,null,0);codec.start();
            MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();MonoResampler resampler=null;
            int rate=format.getInteger(MediaFormat.KEY_SAMPLE_RATE),channels=format.getInteger(MediaFormat.KEY_CHANNEL_COUNT),encoding=AudioFormat.ENCODING_PCM_16BIT;
            boolean sent=false,any=false;long progress=System.nanoTime();
            while(true) {
                check.run();
                if(!sent) {
                    int at=codec.dequeueInputBuffer(5000);
                    if(at>=0) {
                        int size=extractor.readSampleData(codec.getInputBuffer(at),0);
                        sent=size<0;
                        codec.queueInputBuffer(at,0,Math.max(0,size),sent?0:extractor.getSampleTime(),sent?MediaCodec.BUFFER_FLAG_END_OF_STREAM:0);
                        if(!sent)extractor.advance();
                    }
                }
                int at=codec.dequeueOutputBuffer(info,5000);
                if(at==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat output=codec.getOutputFormat();
                    rate=output.getInteger(MediaFormat.KEY_SAMPLE_RATE);channels=output.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                    if(output.containsKey(MediaFormat.KEY_PCM_ENCODING))encoding=output.getInteger(MediaFormat.KEY_PCM_ENCODING);
                    if(resampler!=null)sink.accept(resampler.finish());
                    resampler=null;
                } else if(at>=0) {
                    ByteBuffer buffer=codec.getOutputBuffer(at);float[] mono=new float[0];
                    if(buffer!=null && info.size>0) {
                        buffer.position(info.offset);buffer.limit(info.offset+info.size);
                        mono=mono(buffer.order(ByteOrder.nativeOrder()),channels,encoding);
                    }
                    codec.releaseOutputBuffer(at,false);
                    if(mono.length>0) {
                        if(resampler==null)resampler=new MonoResampler(rate);
                        any=true;sink.accept(resampler.feed(mono)); // blocks at playback speed
                    }
                    progress=System.nanoTime();
                    if((info.flags&MediaCodec.BUFFER_FLAG_END_OF_STREAM)!=0)break;
                } else if(System.nanoTime()-progress>TimeUnit.SECONDS.toNanos(10))throw new Failure("音频解码没有响应");
            }
            if(!any)throw new Failure("音频没有声音数据");
            sink.accept(resampler.finish());
        }catch(IllegalArgumentException | IllegalStateException e){throw new Failure("手机无法解码这个音频");}
        finally{if(codec!=null)codec.release();extractor.release();}
    }
    private static float[] mono(ByteBuffer buffer,int channels,int encoding) throws IOException {
        int width=encoding==AudioFormat.ENCODING_PCM_FLOAT?4:encoding==AudioFormat.ENCODING_PCM_16BIT?2:0;
        if(width==0 || channels<1)throw new Failure("不支持的音频采样格式");
        float[] mono=new float[buffer.remaining()/(width*channels)];
        for(int i=0;i<mono.length;i++) {
            float sum=0;for(int c=0;c<channels;c++)sum+=width==4?buffer.getFloat():buffer.getShort()/32768f;
            mono[i]=sum/channels;
        }
        return mono;
    }
}
