package ai.muse.passport;

import android.app.*;
import android.bluetooth.*;
import android.bluetooth.le.*;
import android.content.*;
import android.os.*;
import com.chaquo.python.*;
import java.util.*;
import java.util.concurrent.*;
import java.nio.charset.StandardCharsets;
import org.json.JSONObject;

@SuppressWarnings("MissingPermission")
public final class BridgeService extends Service {
    public static final String ACTION_SDK_SETTINGS="ai.muse.passport.SDK_SETTINGS";
    public static volatile boolean sdkSettingsSupported, sdkTokenConfigured, sdkSettingsPending;
    public static volatile String sdkSettingsStatus="连接 Passport 后可设置 SDK token";
    private int settingsRequest;
    public static final String ACTION_STOP="ai.muse.passport.STOP";
    private static final UUID SERVICE=UUID.fromString("4d757365-0010-4000-8000-6a6f6c6c7900");
    private static final UUID RX=UUID.fromString("4d757365-0011-4000-8000-6a6f6c6c7900");
    private static final UUID TX=UUID.fromString("4d757365-0012-4000-8000-6a6f6c6c7900");
    private static final UUID CCC=UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");
    public static volatile String status="尚未连接";
    public static volatile String xiaoState="等待连接";
    public static volatile String xiaoSources="";
    public static volatile String xiaoReply="";
    public static volatile boolean passportLinked;
    public static final java.util.concurrent.atomic.AtomicInteger xiaoReload =
            new java.util.concurrent.atomic.AtomicInteger();
    public static volatile boolean running;
    private HandlerThread thread;
    private Handler handler;
    private final ExecutorService python=Executors.newSingleThreadExecutor();
    private BluetoothAdapter adapter;
    private BluetoothGatt gatt;
    private BluetoothGattCharacteristic rx;
    private BluetoothLeScanner scanner;
    private PyObject backend;
    private Network network;
    private SpeechEngine speech;
    private volatile boolean speechSupported, speechFollowSupported;
    private final BridgeProtocol protocol=new BridgeProtocol();
    private final ArrayDeque<Write> writes=new ArrayDeque<>();
    private final XiaoUpload upload=new XiaoUpload();
    private boolean busy, refused, scanning, stopping, subscribed;
    private int mtu=23, sequence=1, failures, refusedWrites;
    private volatile long epoch;
    private record Write(byte[] packet, CountDownLatch complete, java.util.concurrent.atomic.AtomicBoolean ok, boolean audio, boolean volume, boolean cast) {
        Write(byte[] packet,CountDownLatch complete,java.util.concurrent.atomic.AtomicBoolean ok,boolean audio){this(packet,complete,ok,audio,false,false);}
    }
    private static volatile BridgeService instance;
    static volatile String volumeInfo="板子音量  ·  0 至 100";
    static boolean setBoardVolume(int value){
        BridgeService service=instance;
        return service!=null && service.xiaoVolume(value);
    }
    /** Direct cast: asks a 1.0.44+ Passport to start a silent turn and pull the queued item. */
    static boolean castXiaoNow(){
        BridgeService service=instance;
        return service!=null && service.xiaoCast();
    }
    public boolean xiaoCast(){
        if(!passportLinked || !xiaoEnabled() || stopping)return false;
        long saved=epoch;
        return handler.post(()->{
            if(saved!=epoch || !subscribed || gatt==null || !xiaoEnabled() || writes.size()>256)return;
            writes.addLast(new Write("cast=1".getBytes(java.nio.charset.StandardCharsets.US_ASCII),null,null,false,false,true));
            pump();
        });
    }
    public boolean xiaoVolume(int value){
        if(value<0 || value>100 || !passportLinked || !xiaoEnabled() || stopping)return false;
        long saved=epoch;
        return handler.post(()->{
            if(saved!=epoch || !subscribed || gatt==null || !xiaoEnabled() || writes.size()>256){
                volumeInfo="调音未发送，请检查连接";return;
            }
            volumeInfo="正在调整音量…";
            writes.addLast(new Write(("volume="+value).getBytes(java.nio.charset.StandardCharsets.US_ASCII),null,null,false,true,false));
            pump();
        });
    }
    private static final UUID CONFIG_SERVICE=UUID.fromString("4d757365-0001-4000-8000-6a6f6c6c7900");
    private static final UUID CONFIG_CMD=UUID.fromString("4d757365-0002-4000-8000-6a6f6c6c7900");
    @Override public void onCreate() {
        super.onCreate();
        speech=SpeechEngine.get(this);
        thread=new HandlerThread("PassportBLE"); thread.start(); handler=new Handler(thread.getLooper()); instance=this;
        adapter=((BluetoothManager)getSystemService(BLUETOOTH_SERVICE)).getAdapter();
        registerBondReceiver();
        NotificationManager nm=getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("bridge","Passport 连接",NotificationManager.IMPORTANCE_LOW));
    }
    private Notification notification() {
        PendingIntent open=PendingIntent.getActivity(this,0,new Intent(this,MainActivity.class),PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
        PendingIntent stop=PendingIntent.getService(this,1,new Intent(this,BridgeService.class).setAction(ACTION_STOP),PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this,"bridge").setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(getString(R.string.app_name)).setContentText(status).setContentIntent(open)
                .addAction(new Notification.Action.Builder(null,"断开",stop).build()).setOngoing(true).build();
    }
    public void setStatus(String text) {
        status=text;
        if (running) getSystemService(NotificationManager.class).notify(1,notification());
    }
    @Override public int onStartCommand(Intent intent,int flags,int startId) {
        if (intent!=null && ACTION_STOP.equals(intent.getAction())) { stopSelf(); return START_NOT_STICKY; }
        if (intent!=null && ACTION_SDK_SETTINGS.equals(intent.getAction())) {
            String action=intent.getStringExtra("sdk_action");
            String token=intent.getStringExtra("sdk_token");
            intent.removeExtra("sdk_token");
            handler.post(() -> updateSdkSettings(action,token));
            return START_NOT_STICKY;
        }
        if (!running) {
            running=true; stopping=false; status="正在查找 Passport…";
            startForeground(1,notification()); handler.post(this::scan);
        }
        return START_NOT_STICKY;
    }
    private final ScanCallback scanCallback=new ScanCallback() {
        @Override public void onScanResult(int type,ScanResult result) { handler.post(() -> {
            if (!scanning || gatt!=null) return;
            BluetoothDevice d=result.getDevice();
            String preferred=getSharedPreferences("bridge",0).getString("device","");
            if (!preferred.isEmpty() && !preferred.equals(d.getAddress())) return;
            getSharedPreferences("bridge",0).edit().putString("device",d.getAddress()).apply();
            stopScan(); connect(d);
        }); }
        @Override public void onScanFailed(int error) { handler.post(() -> retry("蓝牙扫描失败 ("+error+")")); }
    };
    private void scan() {
        if (stopping || gatt!=null) return;
        if (getSharedPreferences("bridge",0).getString("device","").isEmpty()) {
            setStatus("请在应用中选择 Passport"); stopSelf(); return;
        }
        if (adapter==null || !adapter.isEnabled()) { retry("请打开手机蓝牙"); return; }
        scanner=adapter.getBluetoothLeScanner();
        if (scanner==null) { retry("蓝牙暂不可用"); return; }
        setStatus("正在查找 Passport；请保持设备开机"); scanning=true;
        // Name filter: the bridge service is discovered after connection because
        // firmware advertising already contains the Muse setup service UUID.
        String preferred=getSharedPreferences("bridge",0).getString("device","");
        ScanFilter.Builder filter=new ScanFilter.Builder();
        if (!preferred.isEmpty()) filter.setDeviceAddress(preferred);
        else filter.setDeviceName(getSharedPreferences("bridge",0).getString("name",""));
        scanner.startScan(Collections.singletonList(filter.build()),new ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(),scanCallback);
        handler.postDelayed(() -> { if (scanning) { stopScan(); retry("还没找到 Passport，继续查找…"); } },15000);
    }
    private void stopScan() { if (scanning && scanner!=null) scanner.stopScan(scanCallback); scanning=false; }
    private void connect(BluetoothDevice device) {
        epoch++; mtu=23; rx=null; subscribed=false; protocol.reset();
        setStatus("正在连接 Passport 蓝牙…");
        gatt=device.connectGatt(this,false,gattCallback,BluetoothDevice.TRANSPORT_LE);
        long generation=epoch;
        handler.postDelayed(() -> { if (epoch==generation && !subscribed) retry("蓝牙配对超时，请确认手机配对弹窗"); },60000);
    }
    private final BluetoothGattCallback gattCallback=new BluetoothGattCallback() {
        @Override public void onConnectionStateChange(BluetoothGatt g,int code,int state) { handler.post(() -> {
            if (g!=gatt || stopping) return;
            if (code!=0 || state==BluetoothProfile.STATE_DISCONNECTED) { retry("Passport 已断开，正在重连…"); return; }
            if (state==BluetoothProfile.STATE_CONNECTED) {
                g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH);
                if (!g.requestMtu(247)) g.discoverServices();
            }
        }); }
        @Override public void onMtuChanged(BluetoothGatt g,int value,int code) { handler.post(() -> {
            if (g!=gatt) return; if (code==0) mtu=value; g.discoverServices();
        }); }
        @Override public void onServicesDiscovered(BluetoothGatt g,int code) { handler.post(() -> {
            if (g!=gatt) return;
            BluetoothGattService s=g.getService(SERVICE);
            if (code!=0 || s==null) { retry("Passport 需要刷入蓝牙桥接固件"); return; }
            rx=s.getCharacteristic(RX);
            if (rx==null || s.getCharacteristic(TX)==null) { retry("Passport 蓝牙协议不完整"); return; }
            if (g.getDevice().getBondState()!=BluetoothDevice.BOND_BONDED) {
                setStatus("请在手机上配对，并输入 Passport 屏幕上的六位数字");
                if (!g.getDevice().createBond()) retry("无法开始蓝牙配对");
            } else subscribe();
        }); }
        @Override public void onDescriptorWrite(BluetoothGatt g,BluetoothGattDescriptor d,int code) { handler.post(() -> {
            if (g!=gatt) return;
            if (code!=0) { retry("蓝牙认证失败，请重新配对"); return; }
            subscribed=true; failures=0;
            setStatus("蓝牙已连接，正在获取 Muse 配对信息…");
            Network newNetwork=new Network(); network=newNetwork;
            long generation=epoch;
            python.execute(() -> {
                try {
                    PyObject b=Python.getInstance().getModule("xiao_bridge").callAttr("Bridge",BridgeService.this,newNetwork,generation);
                    handler.post(() -> {
                        if (generation!=epoch || stopping) { python.execute(() -> b.callAttr("stop")); newNetwork.close(); return; }
                        backend=b; enqueue(BridgeProtocol.HELLO,0,new byte[0],null,null);
                    });
                } catch (Exception e) { handler.post(() -> retry("Muse 运行模块启动失败")); }
            });
        }); }
        @Override public void onCharacteristicChanged(BluetoothGatt g,BluetoothGattCharacteristic c,byte[] value) { onPacket(g,value.clone()); }
        @Override public void onCharacteristicChanged(BluetoothGatt g,BluetoothGattCharacteristic c) {
            if (Build.VERSION.SDK_INT<33) onPacket(g,c.getValue().clone());
        }
        @Override public void onCharacteristicWrite(BluetoothGatt g,BluetoothGattCharacteristic c,int code) { handler.post(() -> {
            if (g!=gatt || writes.isEmpty()) return;
            Write w=writes.removeFirst(); busy=false;
            if(w.volume){
                volumeInfo=code==0?"已发送板子音量 "+new String(w.packet,java.nio.charset.StandardCharsets.US_ASCII).substring(7)+"%":"音量写入失败，请使用板子菜单";
                pump();return;
            }
            if(w.cast){ pump(); return; }
            if (code!=0) { if (w.complete!=null) { w.ok.set(false); w.complete.countDown(); } retry("蓝牙发送失败"); return; }
            if (w.complete!=null) w.complete.countDown(); pump();
        }); }
    };
    private void onPacket(BluetoothGatt g,byte[] packet) { handler.post(() -> {
        if (g!=gatt || !subscribed) return;
        try {
            BridgeProtocol.Message m=protocol.feed(packet);
            if (m==null) return;
            acknowledge(m);
            if (m.type()==BridgeProtocol.CREDENTIALS) {
                JSONObject info=new JSONObject(new String(m.body(),StandardCharsets.UTF_8));
                passportLinked=true;
                sdkTokenConfigured=info.optBoolean("sdk_token_configured",false);
                sdkSettingsSupported=info.optBoolean("sdk_settings",false);
                speechSupported="opus-16000-60-v1".equals(info.optString("reply_speech")) && mtu>=140;
                speechFollowSupported=speechSupported && "source-v1".equals(info.optString("speech_follow")) && mtu>=144;
                if (!sdkSettingsPending) sdkSettingsStatus=sdkSettingsSupported
                        ? (sdkTokenConfigured?"SDK token 已设置":"尚未设置 SDK token")
                        : "请升级 Passport 固件以设置 SDK token";
            }
            if (m.type()==BridgeProtocol.SDK_SETTINGS) {
                if (m.id()!=settingsRequest || !sdkSettingsPending) return;
                JSONObject reply=new JSONObject(new String(m.body(),StandardCharsets.UTF_8));
                sdkSettingsPending=false;
                if (!reply.optBoolean("ok")) {
                    sdkSettingsStatus="保存失败，请检查 token 格式并重试";
                } else {
                    sdkTokenConfigured=reply.optBoolean("configured");
                    sdkSettingsStatus=sdkTokenConfigured?"已保存到 Passport，设备正在重启…":"已清除，设备正在重启…";
                }
                return;
            }
            if (m.type()==BridgeProtocol.SPEECH_STATUS) { speech.feedback(m.body()); return; }
            PyObject b=backend;
            if (b!=null) python.execute(() -> b.callAttr("feed",m.type(),m.id(),m.body()));
        } catch (Exception e) { retry("蓝牙数据顺序错误，请重连"); }
    }); }
    private void acknowledge(BridgeProtocol.Message m) {
        boolean start=false;
        if (m.type()==BridgeProtocol.OPEN && xiaoEnabled()) {
            try {
                JSONObject request=new JSONObject(new String(m.body(),StandardCharsets.UTF_8));
                String path=request.optString("path");
                start=("POST".equals(request.optString("verb"))
                        && ("/chat/stream".equals(path) || path.startsWith("/chat/stream?"))
                        && "ima-adpcm-16000-v1".equals(request.optString("audio")));
            } catch (org.json.JSONException ignored) {
                // The regular bridge handles malformed requests.
            }
        }
        if (!upload.priority(m,start)) {
            enqueue(BridgeProtocol.ACK,m.sequence(),new byte[0],null,null);
            return;
        }
        // The board waits for each ACK before sending the next message.
        // Keep one slot available even if the ordinary queue is full.
        int payload=Math.min(mtu-3,244)-BridgeProtocol.HEADER;
        int maxFragments=(BridgeProtocol.MAX_MESSAGE+payload-1)/payload;
        if (rx==null || writes.size()>256+maxFragments) {
            retry("小智录音确认积压，正在重连…");
            return;
        }
        byte[] ack=BridgeProtocol.packets(BridgeProtocol.ACK,m.sequence(),sequence++ & 65535,new byte[0],mtu).get(0);
        XiaoUpload.insertAck(writes,busy,new Write(ack,null,null,false));
        pump();
    }
    private void updateSdkSettings(String action,String token) {
        if (!running || !subscribed || !sdkSettingsSupported || sdkSettingsPending) {
            sdkSettingsStatus="请先连接支持设备设置的 Passport"; return;
        }
        if (!"clear".equals(action) && (!"set".equals(action) || token==null || !token.matches("mgst_[A-Za-z0-9_-]{1,58}"))) {
            sdkSettingsStatus="token 应以 mgst_ 开头，最多 63 个字符"; return;
        }
        try {
            JSONObject request=new JSONObject().put("action",action);
            if ("set".equals(action)) request.put("token",token);
            byte[] body=request.toString().getBytes(StandardCharsets.UTF_8);
            int id=settingsRequest=(settingsRequest+1)&65535;
            long generation=epoch;
            sdkSettingsPending=true; sdkSettingsStatus="正在保存到 Passport…";
            enqueue(BridgeProtocol.SDK_SETTINGS,id,body,null,null);
            Arrays.fill(body,(byte)0);
            handler.postDelayed(() -> {
                if (generation==epoch && id==settingsRequest && sdkSettingsPending) {
                    sdkSettingsPending=false;
                    sdkSettingsStatus="未收到保存确认，请重连后检查设置状态";
                }
            },10000);
        } catch (Exception e) {
            sdkSettingsPending=false; sdkSettingsStatus="无法保存，请重新连接后再试";
        }
    }
    private void subscribe() {
        if (gatt==null || rx==null) return;
        BluetoothGattCharacteristic tx=gatt.getService(SERVICE).getCharacteristic(TX);
        if (!gatt.setCharacteristicNotification(tx,true)) { retry("无法启用蓝牙接收"); return; }
        BluetoothGattDescriptor descriptor=tx.getDescriptor(CCC);
        if (descriptor==null) { retry("蓝牙通知描述符缺失"); return; }
        if (Build.VERSION.SDK_INT>=33) {
            if (gatt.writeDescriptor(descriptor,BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)!=BluetoothStatusCodes.SUCCESS) retry("无法启用蓝牙通知");
        } else {
            descriptor.setValue(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
            if (!gatt.writeDescriptor(descriptor)) retry("无法启用蓝牙通知");
        }
    }
    private final BroadcastReceiver bondReceiver=new BroadcastReceiver() {
        @Override public void onReceive(Context context,Intent intent) { handler.post(() -> {
            BluetoothDevice d=intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
            if (gatt==null || d==null || !d.equals(gatt.getDevice())) return;
            int state=intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE,0);
            if (state==BluetoothDevice.BOND_BONDED) subscribe();
            else if (state==BluetoothDevice.BOND_NONE) retry("配对取消，请在手机上重新配对");
        }); }
    };
    @Override public void onTaskRemoved(Intent root) { /* Keep the user-started connection while screen is locked. */ }
    private void enqueue(int type,int id,byte[] body,CountDownLatch complete,java.util.concurrent.atomic.AtomicBoolean ok) {
        if (gatt==null || rx==null || !subscribed || writes.size()>256) {
            if (complete!=null) { ok.set(false); complete.countDown(); } return;
        }
        List<byte[]> packets=BridgeProtocol.packets(type,id,sequence++ & 65535,body,mtu);
        if (type==BridgeProtocol.SPEECH_DATA && packets.size()!=1) {
            if(complete!=null){ok.set(false);complete.countDown();}return;
        }
        for (int i=0;i<packets.size();i++) writes.addLast(new Write(packets.get(i),i==packets.size()-1?complete:null,ok,type==BridgeProtocol.SPEECH_DATA));
        pump();
    }
    private final Runnable writeAgain=() -> { refused=false; pump(); };
    private void pump() {
        if (busy || refused || writes.isEmpty() || gatt==null) return;
        busy=true; Write write=writes.peekFirst(); byte[] data=write.packet;
        BluetoothGattCharacteristic target=rx;
        if(write.volume || write.cast){
            BluetoothGattService config=gatt.getService(CONFIG_SERVICE);
            target=config==null?null:config.getCharacteristic(CONFIG_CMD);
            if(target==null || !xiaoEnabled()){
                busy=false;writes.removeFirst();if(write.volume)volumeInfo="请用板子菜单调整音量";handler.post(this::pump);return;
            }
        }
        int mode=write.audio?BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE:BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT;
        boolean accepted;
        if (Build.VERSION.SDK_INT>=33) accepted=gatt.writeCharacteristic(target,data,mode)==BluetoothStatusCodes.SUCCESS;
        else { target.setWriteType(mode); target.setValue(data); accepted=gatt.writeCharacteristic(target); }
        if (accepted) { refusedWrites=0; return; }
        busy=false;
        // Android briefly refuses writes while another GATT operation finishes.
        if((write.volume || write.cast) && refusedWrites>=10){
            refusedWrites=0;writes.removeFirst();if(write.volume)volumeInfo="蓝牙忙，请稍后再调";handler.post(this::pump);return;
        }
        if (++refusedWrites<=50) { refused=true; handler.postDelayed(writeAgain,20); }
        else retry("蓝牙发送繁忙，正在重连…");
    }
    public boolean sendMessage(int type,int id,byte[] body) {
        return sendMessage(type,id,body,epoch);
    }
    private boolean sendMessage(int type,int id,byte[] body,long connection) {
        CountDownLatch done=new CountDownLatch(1);
        java.util.concurrent.atomic.AtomicBoolean ok=new java.util.concurrent.atomic.AtomicBoolean(true);
        handler.post(() -> {
            if(connection!=epoch){ok.set(false);done.countDown();return;}
            enqueue(type,id,body,done,ok);
        });
        try { return done.await(30,TimeUnit.SECONDS) && ok.get(); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); return false; }
    }
    public byte[] speechReady() {
        return (speechSupported?(speechFollowSupported?"{\"reply_speech\":\"opus-16000-60-v1\",\"speech_follow\":\"source-v1\"}":"{\"reply_speech\":\"opus-16000-60-v1\"}"):"").getBytes(StandardCharsets.UTF_8);
    }
    public void replySpeech(long session,String text,long limit,long connection) {replySpeech(session,text,limit,connection,false);}
    /** Reply picture for the Passport: download, scale and re-encode as JPEG. */
    public byte[] replyImage(String url) {
        return ReplyImage.fetch(url);
    }
    /** The same for a picture sent inside the message instead of as a link. */
    public byte[] replyImageFile(byte[] file) {
        return ReplyImage.convert(file);
    }
    public void replyImageFailed(long status) {
        ReplyImage.result="图片下载失败："+ReplyAudio.channelFailure((int)status).getMessage();
    }
    private byte[] fetchFromMuse(String url,long timeout,ReplyAudio.Check check) throws Exception {
        PyObject b=backend;if(b==null)throw ReplyAudio.channelFailure(0);
        PyObject pending=null;
        try{
            pending=b.callAttr("fetch",url);
            long deadline=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(timeout);
            while(!pending.callAttr("done").toBoolean()){
                check.run();if(System.nanoTime()>deadline)throw ReplyAudio.channelFailure(0);
                Thread.sleep(50);
            }
            java.util.List<PyObject> answer=pending.callAttr("result").asList();
            int status=answer.get(0).toInt();if(status!=200)throw ReplyAudio.channelFailure(status);
            return answer.get(1).toJava(byte[].class);
        }catch(com.chaquo.python.PyException e){throw ReplyAudio.channelFailure(0);} // the connection ended meanwhile
        finally{if(pending!=null)try{pending.callAttr("cancel");}catch(com.chaquo.python.PyException ignored){/* loop closed */}}
    }
    public void replySpeech(long session,String text,long limit,long connection,boolean follow) {
        if(!speechSupported || connection!=epoch)return;
        speech.request(session,text,limit,body->sendMessage(BridgeProtocol.SPEECH_DATA,0,body,connection),follow && speechFollowSupported);
    }
    /** A reply that brings its own sound: play it, or read `text` aloud if that fails. */
    public void replyAudio(long session,String url,byte[] file,String text,long limit,long connection,boolean follow) {
        if(!speechSupported || connection!=epoch)return;
        speech.request(session,text,limit,body->sendMessage(BridgeProtocol.SPEECH_DATA,0,body,connection),follow && speechFollowSupported,new ReplyAudio.Source(url,file,ReplyAudio.onMuseServer(url)?this::fetchFromMuse:null));
    }
    /** True when the user selected XiaoZhi as the destination of the next recording. */
    public boolean xiaoEnabled() {
        return getSharedPreferences("passport_ai",0).getBoolean("xiaozhi",false);
    }
    /** Stable per-device XiaoZhi client id, kept across app restarts. */
    public String xiaoClient(String device) {
        String key="client."+(device==null?"":device);
        String value=getSharedPreferences("passport_ai",0).getString(key,"");
        if (!value.isEmpty()) return value;
        value=UUID.randomUUID().toString();
        if (!getSharedPreferences("passport_ai",0).edit().putString(key,value).commit()) {
            throw new IllegalStateException("client id");
        }
        return value;
    }
    public boolean xiaoSearch() {
        return getSharedPreferences("passport_ai",0).getBoolean("news",true);
    }
    public int xiaoReloadId() { return xiaoReload.get(); }
    public void xiaoStateFor(String text, long connection) {
        handler.post(() -> { if (connection==epoch && !stopping) xiaoStatus(text); });
    }
    static final class Incoming {
        final String source,url;
        final byte[] data;
        final boolean video;
        final ReplyAudio.Channel fetch;
        Incoming(String source,String url,byte[] data,boolean video,ReplyAudio.Channel fetch){
            this.source=source;this.url=url;this.data=data;this.video=video;this.fetch=fetch;
        }
        byte[] load() throws Exception{
            return data!=null?data:fetch.fetch(url,16000,()->{if(incoming!=this)throw new java.util.concurrent.CancellationException("stale");});
        }
    }
    static volatile Incoming incoming;
    public void inbox(String from,String sent,String reply,String url,byte[] data,boolean video,long connection){
        handler.post(()->{
            if(connection!=epoch||stopping)return;
            sentText=sent;xiaoReply=reply;
            ReplyAudio.Channel fetch;
            if("小智".equals(from)&&url.startsWith("local-track:"))
                fetch=(link,t,check)->LocalTracks.read(this,link.substring(12),check);
            else if("Muse".equals(from)&&ReplyAudio.onMuseServer(url))fetch=this::fetchFromMuse;
            else fetch=(link,t,check)->XiaoMedia.download(link,false,t,check,video);
            incoming=new Incoming(from,url,data,video,fetch);
        });
    }
    static volatile String sentText="";
    public void sentText(String text,long connection){
        handler.post(()->{
            if(connection==epoch&&!stopping){sentText=text==null?"":text;xiaoReply="";incoming=null;}
        });
    }
    public void xiaoReplyText(String text, long connection) {
        handler.post(() -> {
            if (connection==epoch && !stopping) xiaoReply=text==null?"":text;
        });
    }
    public void xiaoStatus(String text) {
        xiaoState=text==null?"":text;
    }
    /** Local diagnostics for adb logcat; callers must never include secrets. */
    public void bridgeLog(String text) {
        android.util.Log.i("MusePassport", text==null?"":text);
    }
    public void xiaoSources(String text) {
        xiaoSources=text==null?"":text;
    }
    /** Open an independent XiaoZhi WebSocket; it shares only the phone network with Muse. */
    public XiaoChannel xiaoOpen(String url,String headers) throws Exception {
        return new XiaoChannel(url,headers);
    }
    static final java.util.concurrent.atomic.AtomicReference<byte[]> nextPicture =
            new java.util.concurrent.atomic.AtomicReference<>();

    static final java.util.concurrent.atomic.AtomicReference<String> nextTrack =
            new java.util.concurrent.atomic.AtomicReference<>();
    static volatile byte[] lastPicture;
    public void previewPicture(byte[] jpeg,long connection){
        handler.post(()->{if(connection==epoch && !stopping)lastPicture=jpeg;});
    }
    public String takeXiaoTrack(){return nextTrack.getAndSet(null);}
    public String trackTitle(String id){return LocalTracks.title(this,id);}
    private static final class Cast {
        final long token;
        long activity=android.os.SystemClock.elapsedRealtime();
        final byte[][] frames;
        final boolean reef;
        volatile byte[] live;
        final String label;
        Cast(long id,byte[][] data,boolean fish,byte[] stream,int bytes){
            token=id;frames=data;reef=fish;live=stream;
            label=stream!=null?"视频 · 192×128":(fish?"鱼缸 · 240×152":"视频 · 192×128")
                    +" · "+data.length+" 帧 · "+((bytes+1023)/1024)+" KB";
        }
    }
    private static long serial;
    private static volatile Cast cast;
    private static String castInfo="";
    private static long castFinished;
    static synchronized String queueCast(byte[][] frames,boolean reef){
        if(frames==null||frames.length!=(reef?72:ClipFrames.COUNT))return "视频压缩失败，请换一个视频";
        int bytes=0;
        for(byte[] frame:frames){
            if(frame==null||frame.length==0||frame.length>(reef?6144:ClipFrames.LIMIT))return "压缩帧异常";
            bytes+=frame.length;
        }
        nextPicture.set(null);nextTrack.set(null);lastPicture=frames[0];
        cast=new Cast(++serial,frames,reef,null,bytes);
        return castInfo=cast.label+(passportLinked?" · 等待板子自动取帧":" · 请在两分钟内连接板子");
    }
    static synchronized long beginLive(byte[] frame){
        nextPicture.set(null);nextTrack.set(null);
        cast=new Cast(++serial,new byte[0][],false,frame,0);
        castInfo=cast.label+" · 等待板子自动取帧";
        return serial;
    }
    static synchronized boolean isLive(long id){return cast!=null&&cast.token==id&&cast.live!=null;}
    static synchronized boolean setLive(long id,byte[] frame){
        if(!isLive(id))return false;
        cast.live=frame;return true;
    }
    static synchronized void stopLive(long id){if(isLive(id))cancelCast();}
    static synchronized void cancelCast(){cast=null;castInfo="";}
    static synchronized String castStatus(){
        long now=android.os.SystemClock.elapsedRealtime();
        if(cast!=null && now-cast.activity>120000){
            castFinished=now;cast=null;castInfo="投送超时，请检查蓝牙与固件后重试";
        }
        if(cast==null&&now-castFinished>10000)castInfo="";
        return castInfo;
    }
    public long boardToken(){castStatus();Cast c=cast;return c==null?0:c.token;}
    public boolean boardLive(long id){return isLive(id);}
    public boolean boardReef(long id){Cast c=cast;return c!=null&&c.token==id&&c.reef;}
    public byte[][] boardFrames(long id){
        Cast c=cast;if(c==null||c.token!=id)return null;
        byte[][] result=new byte[12][];
        for(int i=0;i<12;i++)result[i]=c.live!=null?c.live:c.frames[i*c.frames.length/12];
        return result;
    }
    public byte[] boardMotion(long id,int frame){
        Cast c=cast;
        if(c==null||c.token!=id||frame<0)return null;
        if(c.live!=null)return c.live;
        if(!c.reef&&frame>=c.frames.length)return null;
        return c.frames[frame%c.frames.length];
    }
    public void boardProgress(long id,int done,int round,boolean legacy){
        synchronized(BridgeService.class){
            if(cast!=null&&cast.token==id){
                cast.activity=android.os.SystemClock.elapsedRealtime();
                String size=cast.live==null?"":" · "+cast.live.length+" B";
                castInfo=cast.label+size+(legacy?" · 逐图模式":" · 连续模式")+" · 已响应 "+done+" 帧";
            }
        }
    }
    public void boardEnd(long id,String result){
        synchronized(BridgeService.class){
            if(cast!=null&&cast.token==id){
                castFinished=android.os.SystemClock.elapsedRealtime();
                castInfo=cast.label+" · "+result;
                cast=null;
            }
        }
    }
    public byte[] takeXiaoPicture() { return nextPicture.getAndSet(null); }

    public boolean xiaoMusePictures() {
        return getSharedPreferences("passport_ai",0).getBoolean("musePictures",true);
    }

    public boolean xiaoPictureSearch() {
        return getSharedPreferences("passport_ai",0).getBoolean("findPictures",true);
    }

    public byte[] xiaoBingImage(String url) throws Exception {
        return ReplyImage.convert(XiaoBing.fetch(url));
    }
    public byte[] xiaoImage(String url) throws Exception {
        return ReplyImage.convert(XiaoMedia.download(url,true,10000,()->{}));
    }

    public String xiaoLocalTrack(String query){return LocalTracks.find(this,query);}
    public String xiaoStudyNext(){return StudyDeck.nextCard(this);}
    /** Arm a tool selected on the Passport or by a pre-tool voice request. */
    public boolean armXiaoTool(String id){
        if(id==null || !passportLinked || !xiaoEnabled() || stopping)return false;
        String value=null;
        if(XiaoRadio.parse(id)>=0)value=id;
        else if("study-next".equals(id))value=xiaoStudyNext();
        if(value==null)return false;
        nextPicture.set(null);cancelCast();nextTrack.set(value);
        return true;
    }
    private static final okhttp3.OkHttpClient TV_HTTP=new okhttp3.OkHttpClient.Builder()
            .followRedirects(true).followSslRedirects(true)
            .connectTimeout(6,TimeUnit.SECONDS).readTimeout(8,TimeUnit.SECONDS).build();
    private static String tvText(String url,String ua) throws Exception {
        okhttp3.Request req=new okhttp3.Request.Builder().url(url)
                .header("User-Agent",ua).header("Accept","*/*").build();
        try(okhttp3.Response r=TV_HTTP.newCall(req).execute()){
            if(!r.isSuccessful()||r.body()==null)throw new java.io.IOException("HTTP "+r.code());
            return r.body().string();
        }
    }
    private static byte[] tvBytes(String url,String ua) throws Exception {
        okhttp3.Request req=new okhttp3.Request.Builder().url(url)
                .header("User-Agent",ua).header("Accept","*/*").build();
        try(okhttp3.Response r=TV_HTTP.newCall(req).execute()){
            okhttp3.ResponseBody body=r.body();
            if(!r.isSuccessful()||body==null||body.contentLength()>16*1024*1024)throw new java.io.IOException("HTTP "+r.code());
            return body.bytes();
        }
    }
    private byte[] tvFrameFromSegment(String playlistUrl,String ua){
        java.io.File file=null;
        try{
            String text=tvText(playlistUrl,ua);
            if(text==null||text.indexOf("#EXTM3U")<0)return null;
            for(int depth=0;depth<2 && text.indexOf("#EXT-X-STREAM-INF")>=0;depth++){
                String variant=null;
                for(String line:text.split("\\r?\\n")){String s=line.trim();if(!s.isEmpty()&&!s.startsWith("#")){variant=s;break;}}
                if(variant==null)return null;
                playlistUrl=java.net.URI.create(playlistUrl).resolve(variant).toString();
                text=tvText(playlistUrl,ua);
                if(text==null)return null;
            }
            String segment=null;
            for(String line:text.split("\\r?\\n")){String s=line.trim();if(!s.isEmpty()&&!s.startsWith("#")){segment=s;break;}}
            if(segment==null)return null;
            byte[] data=tvBytes(java.net.URI.create(playlistUrl).resolve(segment).toString(),ua);
            if(data==null||data.length<1024)return null;
            file=java.io.File.createTempFile("tvframe-",".ts",getCacheDir());
            try(java.io.FileOutputStream out=new java.io.FileOutputStream(file)){out.write(data);}
            android.media.MediaMetadataRetriever retriever=new android.media.MediaMetadataRetriever();
            try{
                retriever.setDataSource(file.getAbsolutePath());
                android.graphics.Bitmap bmp=retriever.getFrameAtTime(600000,
                        android.media.MediaMetadataRetriever.OPTION_CLOSEST);
                if(bmp==null)bmp=retriever.getFrameAtTime(0);
                return bmp==null?null:ReplyImage.fromBitmap(bmp);
            }finally{try{retriever.release();}catch(Exception ignored){}}
        }catch(Exception e){return null;}
        finally{if(file!=null)file.delete();}
    }
    public byte[] xiaoTvFrame(int channel){
        if(channel<0 || channel>=TvLive.COUNT)return null;
        String ua=TvLive.NEEDS_UA[channel]?TvLive.UA:"Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Mobile Safari/537.36";
        Map<String,String> headers=new HashMap<>();headers.put("User-Agent",ua);
        for(String url:TvLive.URLS[channel]){
            android.media.MediaMetadataRetriever retriever=new android.media.MediaMetadataRetriever();
            try{
                retriever.setDataSource(url,headers);
                android.graphics.Bitmap bmp=retriever.getFrameAtTime(-1,
                        android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
                if(bmp==null)bmp=retriever.getFrameAtTime(0,
                        android.media.MediaMetadataRetriever.OPTION_CLOSEST);
                byte[] jpeg=bmp==null?null:ReplyImage.fromBitmap(bmp);
                if(jpeg!=null)return jpeg;
            }catch(Exception ignored){
            }finally{try{retriever.release();}catch(Exception ignored){}}
            byte[] jpeg=tvFrameFromSegment(url,ua);
            if(jpeg!=null)return jpeg;
        }
        return null;
    }
    /** Download a short model-provided video and turn it into board-safe JPEG frames. */
    public byte[][] xiaoVideoClip(String url){
        java.io.File file=null;
        try{
            byte[] data=XiaoMedia.download(url,false,15000,()->{},true);
            if(data==null || data.length==0 || data.length>16*1024*1024)return null;
            file=java.io.File.createTempFile("xz-video-", ".mp4", getCacheDir());
            try(java.io.FileOutputStream out=new java.io.FileOutputStream(file)){out.write(data);}
            return ClipFrames.read(this, android.net.Uri.fromFile(file));
        }catch(Exception e){return null;}
        finally{if(file!=null)file.delete();}
    }

    public void replyXiaoAudio(long session,String text,long limit,long connection,boolean follow,String url) {
        if(!speechSupported || connection!=epoch)return;
        if(XiaoRadio.parse(url)>=0){
            speech.request(session,text,limit,body->sendMessage(BridgeProtocol.SPEECH_DATA,0,body,connection),false,
                new ReplyAudio.Source(url,null,null));
            return;
        }
        ReplyAudio.Source source=new ReplyAudio.Source(null,null,
                (ignored,timeout,check)->url.startsWith("local-track:")
                    ?LocalTracks.read(this,url.substring(12),check)
                    :XiaoMedia.download(url,false,timeout,check));
        speech.request(session,text,limit,body->sendMessage(BridgeProtocol.SPEECH_DATA,0,body,connection),
                follow && speechFollowSupported,source);
    }

    /** Speak a XiaoZhi reply through Passport's existing speech channel. */
    public void replyXiao(long session,String text,long limit,long connection,boolean follow) {
        if(!speechSupported || connection!=epoch || text==null || text.isEmpty())return;
        speech.request(session,text,limit,body->sendMessage(BridgeProtocol.SPEECH_DATA,0,body,connection),follow && speechFollowSupported);
    }
    private void clearConnection() {
        speechSupported=false; speechFollowSupported=false; speech.stop();
        passportLinked=false; xiaoReply="";sentText="";lastPicture=null;incoming=null;
        xiaoState="蓝牙已断开，等待重连"; xiaoSources="";
        epoch++; stopScan(); subscribed=false; rx=null; protocol.reset();
        sdkSettingsSupported=false;
        if (sdkSettingsPending) sdkSettingsStatus="连接已中断，请重连后检查设置状态";
        sdkSettingsPending=false;
        if (gatt!=null) { gatt.disconnect(); gatt.close(); gatt=null; }
        for (Write w:writes) if (w.complete!=null) { w.ok.set(false); w.complete.countDown(); }
        writes.clear(); upload.reset(); busy=false; refusedWrites=0; refused=false; handler.removeCallbacks(writeAgain);
        PyObject b=backend; backend=null;
        if (b!=null) python.execute(() -> b.callAttr("stop"));
        if (network!=null) { network.close(); network=null; }
    }
    private void retry(String text) {
        clearConnection(); setStatus(text);
        if (!stopping) {
            long generation=epoch;
            handler.postDelayed(() -> { if (!stopping && epoch==generation) scan(); },Math.min(30000,2000L<<Math.min(failures++,4)));
        }
    }
    @Override public void onDestroy() {
        if(instance==this)instance=null;
        stopping=true; running=false;
        handler.post(() -> { clearConnection(); python.shutdown(); thread.quitSafely(); });
        unregisterReceiver(bondReceiver);
        status="已断开"; stopForeground(STOP_FOREGROUND_REMOVE); super.onDestroy();
    }
    @Override public IBinder onBind(Intent intent) { return null; }
    @Override public void onStart(Intent intent,int startId) { super.onStart(intent,startId); }
    private void registerBondReceiver() {
        IntentFilter f=new IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED);
        if (Build.VERSION.SDK_INT>=33) registerReceiver(bondReceiver,f,Context.RECEIVER_EXPORTED);
        else registerReceiver(bondReceiver,f);
    }
}
