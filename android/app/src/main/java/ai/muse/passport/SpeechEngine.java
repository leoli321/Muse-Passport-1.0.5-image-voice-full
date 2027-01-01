package ai.muse.passport;
import android.content.Context;
import android.media.*;
import android.os.Bundle;
import android.speech.tts.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import okhttp3.*;
import org.json.JSONObject;

/** Synthesis and bounded, device-credit-driven IMA ADPCM delivery. */
final class SpeechEngine {
    static volatile String status="";
    enum SystemVoice { CHECKING, READY, MISSING, UNAVAILABLE }
    static volatile SystemVoice systemVoice=SystemVoice.CHECKING;
    private static SpeechEngine instance;
    static synchronized SpeechEngine get(Context c){if(instance==null)instance=new SpeechEngine(c.getApplicationContext());return instance;}
    interface Sender {boolean send(byte[] body);}
    private final Context context;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private CompletableFuture<Integer> initialized;
    private volatile TextToSpeech tts;
    private final OkHttpClient http=new OkHttpClient.Builder().connectTimeout(15,TimeUnit.SECONDS).readTimeout(20,TimeUnit.SECONDS).build();
    private volatile Run current;
    private volatile Capture capture;
    private volatile Call call;
    private volatile boolean previewing;
    private volatile boolean previewCancelled;
    private volatile AudioTrack preview;
    private static final class Run {
        final long id;final Sender sender;long frame,limit,origin;int state;boolean follow;volatile boolean cancelled;
        Run(long id,long limit,Sender sender){this.id=id;this.limit=Math.min(8,limit);this.sender=sender;}
        synchronized void check() throws InterruptedException {if(cancelled || state==3 || state==5)throw new InterruptedException();}
        synchronized void feedback(long limit,int state){
            if(state==1 && this.state==1 && limit<this.limit)return;
            this.limit=limit;this.state=state;notifyAll();}
    }
    private static final class Capture {
        final String id=UUID.randomUUID().toString();final CompletableFuture<short[]> result=new CompletableFuture<>();
        final ByteArrayOutputStream bytes=new ByteArrayOutputStream();int rate,channels,encoding;
    }
    private SpeechEngine(Context context) {
        this.context=context;initializeSystemVoice();
    }
    private void initializeSystemVoice() {
        if(tts!=null)tts.shutdown();
        CompletableFuture<Integer> ready=new CompletableFuture<>();initialized=ready;
        tts=new TextToSpeech(context,ready::complete);
        tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
            private Capture find(String id){Capture c=capture;return c!=null && c.id.equals(id)?c:null;}
            @Override public void onStart(String id) {}
            @Override public void onBeginSynthesis(String id,int rate,int format,int channels){Capture c=find(id);if(c!=null){c.rate=rate;c.encoding=format;c.channels=channels;}}
            @Override public void onAudioAvailable(String id,byte[] bytes) {
                Capture c=find(id);if(c==null || c.result.isDone())return;
                synchronized(c){if(c.bytes.size()+bytes.length>2_000_000){c.result.completeExceptionally(new IOException("PCM limit"));return;}c.bytes.write(bytes,0,bytes.length);}
            }
            @Override public void onDone(String id) {
                Capture c=find(id);if(c==null)return;
                try{synchronized(c){c.result.complete(SpeechWire.pcm(c.bytes.toByteArray(),c.rate,c.channels,c.encoding));}}
                catch(Exception e){c.result.completeExceptionally(new IOException("Chinese voice output unavailable"));}
            }
            @Override public void onError(String id){Capture c=find(id);if(c!=null)c.result.completeExceptionally(new IOException("System TTS failed"));}
            @Override public void onError(String id,int code){onError(id);}
            @Override public void onStop(String id,boolean interrupted){Capture c=find(id);if(c!=null)c.result.completeExceptionally(new InterruptedException());}
        });
    }
    void checkSystemVoice() {
        systemVoice=SystemVoice.CHECKING;
        worker.execute(()->{
            try{localVoice();}catch(Exception e){systemVoice=SystemVoice.UNAVAILABLE;}
        });
    }
    String systemEngine(){return tts.getDefaultEngine();}
    private Voice localVoice() throws Exception {
        Set<Voice> voices=null;
        try{if(initialized.get(10,TimeUnit.SECONDS)==TextToSpeech.SUCCESS)voices=tts.getVoices();}
        catch(ExecutionException | TimeoutException ignored){/* Retry the connection once below. */}
        // A successful onInit is historical: the engine can die or restart later.
        // A null voice list is a lost connection, not proof of missing voice data.
        if(voices==null){
            initializeSystemVoice();
            if(initialized.get(10,TimeUnit.SECONDS)==TextToSpeech.SUCCESS)voices=tts.getVoices();
        }
        if(voices==null){systemVoice=SystemVoice.UNAVAILABLE;throw new IOException("System voice connection unavailable");}
        Voice voice=voices.stream().filter(v->"zh".equals(v.getLocale().getLanguage())
                && Arrays.asList("CN","TW","SG","").contains(v.getLocale().getCountry()) && offline(v))
                .sorted(Comparator.comparing(v->!"CN".equals(v.getLocale().getCountry()))).findFirst().orElse(null);
        // Some engines label their Chinese voice differently (cmn, zho). Let the
        // engine choose, but never a network voice: that would upload the reply.
        if(voice==null && tts.setLanguage(Locale.SIMPLIFIED_CHINESE)>=TextToSpeech.LANG_AVAILABLE){
            Voice chosen=tts.getVoice();if(chosen!=null && offline(chosen))voice=chosen;
        }
        systemVoice=voice==null?SystemVoice.MISSING:SystemVoice.READY;
        return voice;
    }
    private static boolean offline(Voice v) {
        return !v.isNetworkConnectionRequired() && !v.getFeatures().contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED);
    }
    void request(long id,String text,long limit,Sender sender) {request(id,text,limit,sender,false);}
    void request(long id,String text,long limit,Sender sender,boolean follow) {request(id,text,limit,sender,follow,null);}
    void request(long id,String text,long limit,Sender sender,boolean follow,ReplyAudio.Source audio) {
        Run active=current;
        if(active!=null && active.id==id && !active.cancelled)return;
        stop();Run run=new Run(id,limit,sender);run.follow=follow;current=run;
        worker.execute(()->{
            if(audio!=null && playAudio(run,audio))return;
            speak(run,text,new SpeechSettings(context));
            if(audio!=null)status="音频"+ReplyAudio.result;   // say why, not that the fallback text was read
        });
    }
    void feedback(byte[] bytes) {
        if(bytes.length!=9 || (bytes[8]&255)>5)return;
        Run run=current;if(run==null || run.id!=SpeechWire.u32(bytes,0))return;
        int state=bytes[8]&255;run.feedback(SpeechWire.u32(bytes,4),state);
        if(state==3 || state==5){run.cancelled=true;cancelSynthesis();}
    }
    private void cancelSynthesis() {
        Capture c=capture;if(c!=null)c.result.completeExceptionally(new InterruptedException());
        Call pending=call;if(pending!=null)pending.cancel();tts.stop();
    }
    void stop() {
        Run run=current;current=null;
        if(run!=null){run.cancelled=true;synchronized(run){run.notifyAll();}}
        previewCancelled=true;cancelSynthesis();AudioTrack track=preview;
        if(track!=null){try{track.stop();}catch(IllegalStateException ignored){/* Static PCM may not have been written yet. */}}
    }
    private void send(Run run,int kind,byte[] opus) throws Exception {
        run.check();if(current!=run || !run.sender.send(SpeechWire.packet(run.id,run.frame,kind,opus)))throw new ReplyAudio.Failure("蓝牙发送失败或已断开");
    }
    private void packet(Run run,byte[] opus,long origin) throws Exception {
        synchronized(run){long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(15);
            while(run.frame>=run.limit){run.check();if(System.nanoTime()>deadline)throw new ReplyAudio.Failure("Passport 15 秒没有继续接收音频");run.wait(100);}}
        if(run.follow){
            byte[] located=new byte[4+opus.length];for(int i=0;i<4;i++)located[i]=(byte)(origin>>(8*i));
            System.arraycopy(opus,0,located,4,opus.length);send(run,5,located);
        }else send(run,0,opus);
        run.frame++;
    }
    private final class Encoder implements AutoCloseable {
        final AdpcmEncoder adpcm=new AdpcmEncoder();final Run run;final short[] pending=new short[AdpcmEncoder.SAMPLES];
        int count;long pendingOrigin;boolean hasPrev16;int prev16;
        Encoder(Run run){this.run=run;}
        /** All speech/audio sources are 16 kHz mono; average pairs to 8 kHz. */
        void feed(short[] samples) throws Exception {
            for(short s:samples){
                if(!hasPrev16){prev16=s;hasPrev16=true;continue;}
                accept((short)((prev16+(int)s)/2));prev16=0;hasPrev16=false;
            }
        }
        private void accept(short sample) throws Exception {
            if(count==0)pendingOrigin=run.origin;
            pending[count++]=sample;
            if(count==AdpcmEncoder.SAMPLES){packet(run,adpcm.packet(pending),pendingOrigin);count=0;}
        }
        void finish() throws Exception {
            if(hasPrev16){accept((short)prev16);prev16=0;hasPrev16=false;}
            if(count>0){Arrays.fill(pending,count,AdpcmEncoder.SAMPLES,(short)0);packet(run,adpcm.packet(pending),pendingOrigin);count=0;}
            Arrays.fill(pending,(short)0);
        }
        public void close(){}
    }
    private static String sent(Run run){return "（已发送约 "+run.frame*50/1000+" 秒）";}
    private static String stopped(Run run) {
        return (run.state==5?"播放失败：Passport 报告播放出错":run.state==3?"播放已停止：Passport 上按键、关闭扬声器或 Muse 连接中断"
                :"播放已停止：手机收到新的朗读请求或蓝牙断开")+sent(run);
    }
    /** False if nothing was sent, so the reply text can still be read aloud. */
    private boolean playAudio(Run run,ReplyAudio.Source audio) {
        Encoder encoder=null;
        try {
            run.check();encoder=new Encoder(run);status="正在播放音频";ReplyAudio.result="正在下载或播放";
            int radio=XiaoRadio.parse(audio.url);
            if(radio>=0){
                status="接收直播 · "+XiaoRadio.NAMES[radio];
                XiaoRadio.play(radio,context.getCacheDir(),encoder::feed,run::check,c->{call=c;if(c!=null && run.cancelled)c.cancel();});
            } else ReplyAudio.play(audio,context.getCacheDir(),encoder::feed,run::check,c->{call=c;if(c!=null && run.cancelled)c.cancel();});
            encoder.finish();send(run,1,new byte[0]);finished(run);
            status=run.state==2?"Muse 语音播放完成":run.state==5?"音频播放失败":"播放已停止";
            ReplyAudio.record(run.state==2?status:stopped(run));
        }catch(Exception e){
            if(run.cancelled || run.state==3 || run.state==5){status=run.state==5?"音频播放失败":"播放已停止";ReplyAudio.record(stopped(run));}
            else {
                ReplyAudio.record("播放失败："+ReplyAudio.reason(e)+(run.frame==0?"":sent(run)));
                if(run.frame==0)return false;
                status="音频中断："+ReplyAudio.result;
                if(current==run)run.sender.send(SpeechWire.packet(run.id,run.frame,4,new byte[0]));
            }
        }finally{if(encoder!=null)encoder.close();}
        if(current==run)current=null;
        return true;
    }
    private void finished(Run run) throws Exception {
        synchronized(run){long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(15);
            while(run.state<2){run.check();if(System.nanoTime()>deadline)throw new ReplyAudio.Failure("Passport 没有确认播放完成");run.wait(100);}}
    }
    private void speak(Run run,String text,SpeechSettings settings) {
        try {
            if(text.isEmpty())throw new IOException("Missing completed reply");
            boolean cloud=settings.useCloud();List<SpeechWire.Segment> sentences=SpeechWire.speechSegments(text);int index=0;
            if(!sentences.isEmpty()) {
                Encoder encoder=new Encoder(run);
                try {
                    while(index<sentences.size()) {
                        run.check();
                        try {
                            run.origin=sentences.get(index).origin;
                            if(cloud)cloudPCM(sentences.get(index).text,settings,encoder::feed);else encoder.feed(systemPCM(sentences.get(index).text));
                            index++;
                        }catch(Exception e){
                            run.check();if(!cloud)throw e;
                            run.feedback(0,0);send(run,2,new byte[0]);
                            synchronized(run){long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
                                while(run.state!=4){run.check();if(System.nanoTime()>deadline)throw new TimeoutException();run.wait(100);}}
                            encoder.close();run.frame=0;run.feedback(0,0);send(run,3,new byte[0]);
                            encoder=new Encoder(run);cloud=false;index=0;status="云端未开播，已切换手机内置语音";
                        }
                    }
                    encoder.finish();
                }finally{encoder.close();}
            }
            send(run,1,new byte[0]);finished(run);
            status=run.state==2?(sentences.isEmpty()?"无可朗读内容，文字仍可阅读":"朗读完成"):
                run.state==5?"朗读失败，文字仍可阅读":"朗读已停止";
        }catch(Exception e){
            status=run.state==5?"朗读失败，文字仍可阅读":run.cancelled?"朗读已停止":"朗读失败，文字仍可阅读";
            if(current==run && !run.cancelled && run.state<2)run.sender.send(SpeechWire.packet(run.id,run.frame,4,new byte[0]));
        }finally{if(current==run)current=null;}
    }
    private short[] systemPCM(String text) throws Exception {
        Voice voice=localVoice();
        if(voice==null || tts.setVoice(voice)!=TextToSpeech.SUCCESS)throw new IOException("Install Chinese offline voice");
        Capture c=new Capture();capture=c;File file=File.createTempFile("speech-",".wav",context.getCacheDir());
        try {
            if(tts.synthesizeToFile(text,new Bundle(),file,c.id)!=TextToSpeech.SUCCESS)throw new IOException("System voice synthesis");
            short[] samples=c.result.get(25,TimeUnit.SECONDS);if(samples.length==0)throw new IOException("Empty system voice");return samples;
        }finally{if(capture==c)capture=null;tts.stop();if(!file.delete())file.deleteOnExit();}
    }
    private interface PCMConsumer {void accept(short[] samples) throws Exception;}
    private void cloudPCM(String text,SpeechSettings settings,PCMConsumer consume) throws Exception {
        String secret=settings.secret();
        if(secret.isEmpty() || settings.resource.isBlank() || settings.voice.isBlank() || (settings.legacy && settings.appId.isBlank()))throw new CloudSpeechFailure("请检查密钥、模型资源 ID 和音色 ID");
        JSONObject params=new JSONObject().put("text",text).put("speaker",settings.voice).put("audio_params",new JSONObject().put("format","pcm").put("sample_rate",16000));
        String body=new JSONObject().put("user",new JSONObject().put("uid","muse-passport")).put("req_params",params).toString();
        Request.Builder request=new Request.Builder().url("https://openspeech.bytedance.com/api/v3/tts/unidirectional")
                .header("X-Api-Resource-Id",settings.resource).header("X-Api-Request-Id",UUID.randomUUID().toString())
                .post(RequestBody.create(body,MediaType.get("application/json; charset=utf-8")));
        if(settings.legacy)request.header("X-Api-App-Id",settings.appId).header("X-Api-Access-Key",secret);else request.header("X-Api-Key",secret);
        Call requestCall=http.newCall(request.build());call=requestCall;
        try(Response response=requestCall.execute()) {
            if(response.code()!=200)throw CloudSpeechFailure.http(response.code());
            if(response.body()==null)throw new CloudSpeechFailure("云端音频响应不完整，请重试");
            SpeechWire.JsonObjects parser=new SpeechWire.JsonObjects();boolean completed=false;int total=0,carry=-1;
            Reader reader=new InputStreamReader(response.body().byteStream(),StandardCharsets.UTF_8);int next;
            while((next=reader.read())!=-1){
                if(current!=null)current.check();
                if(completed && !Character.isWhitespace((char)next))throw new CloudSpeechFailure("云端音频格式异常，请重试");
                String record=parser.feed((char)next);if(record==null)continue;
                JSONObject object=new JSONObject(record);int code=object.getInt("code");
                if(code==20000000)completed=true;else if(code!=0)throw CloudSpeechFailure.service(code);
                String encoded=object.optString("data","");if(encoded.isEmpty() || "null".equals(encoded))continue;
                byte[] data=android.util.Base64.decode(encoded,android.util.Base64.DEFAULT);total+=data.length;
                if(total>2_000_000)throw new CloudSpeechFailure("云端音频超过大小限制");
                byte[] bytes;if(carry>=0){bytes=new byte[data.length+1];bytes[0]=(byte)carry;System.arraycopy(data,0,bytes,1,data.length);}else bytes=data;
                int pairs=bytes.length/2;short[] samples=new short[pairs];for(int i=0;i<pairs;i++)samples[i]=(short)((bytes[i*2]&255)|((bytes[i*2+1]&255)<<8));
                carry=bytes.length%2==0?-1:bytes[bytes.length-1]&255;consume.accept(samples);
            }
            parser.finish();if(!completed || carry>=0 || total==0)throw new CloudSpeechFailure("云端音频响应不完整，请重试");
        }finally{if(call==requestCall)call=null;}
    }
    void preview(boolean cloud) {
        if(current!=null || previewing){status="请先停止设备朗读";return;}previewing=true;previewCancelled=false;
        worker.execute(()->{
            AudioTrack track=null;
            try {
                if(previewCancelled)throw new InterruptedException();
                String phrase="你好，我是 Muse。这是一段语音试听。";SpeechSettings settings=new SpeechSettings(context);ByteArrayOutputStream output=new ByteArrayOutputStream();
                PCMConsumer collect=samples->{for(short v:samples){output.write(v&255);output.write((v>>8)&255);}};
                if(cloud)cloudPCM(phrase,settings,collect);else collect.accept(systemPCM(phrase));byte[] pcm=output.toByteArray();
                if(previewCancelled)throw new InterruptedException();
                track=new AudioTrack.Builder().setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                        .setAudioFormat(new AudioFormat.Builder().setSampleRate(16000).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                        .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(pcm.length).build();
                preview=track;track.write(pcm,0,pcm.length);
                if(previewCancelled)throw new InterruptedException();
                track.play();status="正在手机上试听";
                long deadline=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(pcm.length*1000L/32000);
                while(!previewCancelled && System.nanoTime()<deadline)Thread.sleep(50);
                status=previewCancelled?"试听已停止":"试听完成";
            }catch(Exception e){status=previewCancelled?"试听已停止":cloud?"云端试听失败："+CloudSpeechFailure.description(e):"本机试听失败，请检查中文声包或手机音频设置";}
            finally{preview=null;if(track!=null)track.release();previewing=false;}
        });
    }
}
