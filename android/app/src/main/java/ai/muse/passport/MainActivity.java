package ai.muse.passport;

import android.Manifest;
import android.app.*;
import android.bluetooth.*;
import android.bluetooth.le.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.*;
import android.view.*;
import android.widget.*;
import com.chaquo.python.PyObject;
import com.chaquo.python.Python;
import java.util.*;

/** A device companion: select Passport, connect, then talk on the device. */
@SuppressWarnings("MissingPermission")
public final class MainActivity extends Activity {
    private static final int INK=0xff251d35, MUTED=0xff786c87, PURPLE=0xff7551bf;
    private final Handler tick=new Handler(Looper.getMainLooper());
    private TextView state,deviceName,stateHint,settingsState;
    private TextView xiaoStateText,xiaoSourcesText,xiaoReplyText;
    private LinearLayout xiaoPanel;
    private Button reloadXiao;
    private Button targetMuse,targetXiao;
    private CheckBox xiaoNews;
    private Button settings;
    private Button connect,disconnect,choose;
    private TextView speechState,speechSource,localVoiceState;
    private Button downloadVoice,localPreview;
    private BluetoothLeScanner scanner;
    private AlertDialog picker;
    private ArrayAdapter<String> devicesAdapter;
    private TextView scanHint;
    private final LinkedHashMap<String,BluetoothDevice> devices=new LinkedHashMap<>();
    private boolean scanning,connectAfterSelection;
    private final Runnable refresh=new Runnable() { public void run() {
        if (state==null) return;
        state.setText(BridgeService.status);
        stateHint.setText(BridgeService.running ? "保持蓝牙和手机网络开启，锁屏后仍可使用。" : "连接后，在 Passport 上按住 OK 说话。");
        connect.setVisibility(BridgeService.running ? View.GONE : View.VISIBLE);
        disconnect.setVisibility(BridgeService.running ? View.VISIBLE : View.GONE);
        choose.setEnabled(!BridgeService.running);
        settingsState.setText(BridgeService.sdkSettingsStatus);
        settings.setEnabled(BridgeService.sdkSettingsSupported && !BridgeService.sdkSettingsPending);
        boolean xiao=getSharedPreferences("passport_ai",0).getBoolean("xiaozhi",false);
        xiaoStateText.setText(BridgeService.nextPicture.get()!=null && xiao
                ? "图片已准备，按住板子 OK 一秒再松开" : BridgeService.xiaoState);
        xiaoPanel.setVisibility(xiao?View.VISIBLE:View.GONE);
        reloadXiao.setEnabled(BridgeService.passportLinked);
        String last=BridgeService.xiaoReply;
        xiaoReplyText.setVisibility(last.isEmpty()?View.GONE:View.VISIBLE);
        if (!last.contentEquals(xiaoReplyText.getText())) xiaoReplyText.setText(last);
        if(xiao) {
            state.setText(BridgeService.passportLinked?"Passport 蓝牙已连接":BridgeService.status);
            stateHint.setText(BridgeService.passportLinked?"当前使用小智，按住 OK 说话。":"请先连接 Passport。");
        }
        xiaoSourcesText.setText(BridgeService.xiaoSources.isEmpty()?"联网搜索可在下方关闭。搜索时会向必应发送关键词。":BridgeService.xiaoSources);
        paintTarget(targetMuse,!xiao);paintTarget(targetXiao,xiao);
        boolean news=getSharedPreferences("passport_ai",0).getBoolean("news",true);
        if(xiaoNews.isChecked()!=news)xiaoNews.setChecked(news);
        speechState.setText(SpeechEngine.status);
        speechState.setVisibility(SpeechEngine.status.isEmpty()?View.GONE:View.VISIBLE);
        speechSource.setText("当前朗读来源："+new SpeechSettings(MainActivity.this).sourceDescription());
        SpeechEngine.SystemVoice available=SpeechEngine.systemVoice;
        localVoiceState.setText(available==SpeechEngine.SystemVoice.READY?"本机中文语音可用，无需下载":
                available==SpeechEngine.SystemVoice.CHECKING?"正在检查本机中文语音…":
                available==SpeechEngine.SystemVoice.MISSING?"缺少中文离线声包，下载后可使用本机 TTS":"系统语音引擎不可用，请检查系统文字转语音设置");
        downloadVoice.setVisibility(available==SpeechEngine.SystemVoice.MISSING || available==SpeechEngine.SystemVoice.UNAVAILABLE?View.VISIBLE:View.GONE);
        localPreview.setEnabled(available==SpeechEngine.SystemVoice.READY);
        String selected=getSharedPreferences("bridge",0).getString("name","");
        deviceName.setText(selected.isEmpty() ? "尚未选择设备" : selected);
        tick.postDelayed(this,500);
    }};
    private int dp(int n) { return Math.round(n*getResources().getDisplayMetrics().density); }
    private TextView text(String value,int size,int color,boolean bold) {
        TextView t=new TextView(this);t.setText(value);t.setTextSize(size);t.setTextColor(color);
        t.setLineSpacing(dp(4),1);if(bold)t.setTypeface(null,Typeface.BOLD);return t;
    }
    private GradientDrawable background(int color,int radius) {
        GradientDrawable d=new GradientDrawable();d.setColor(color);d.setCornerRadius(dp(radius));return d;
    }
    private void add(LinearLayout box,View view,int top) {
        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,-2);p.topMargin=dp(top);box.addView(view,p);
    }
    private LinearLayout card(LinearLayout box,int top) {
        LinearLayout c=new LinearLayout(this);c.setOrientation(LinearLayout.VERTICAL);c.setPadding(dp(20),dp(20),dp(20),dp(20));
        c.setBackground(background(Color.WHITE,24));add(box,c,top);return c;
    }
    private void paintTarget(Button b,boolean active) {
        b.setTextColor(active?Color.WHITE:PURPLE);
        b.setBackgroundTintList(android.content.res.ColorStateList.valueOf(active?PURPLE:0xffeee7f8));
    }
    private void chooseTarget(boolean xiao) {
        getSharedPreferences("passport_ai",0).edit().putBoolean("xiaozhi",xiao).apply();
        paintTarget(targetMuse,!xiao);paintTarget(targetXiao,xiao);
        xiaoPanel.setVisibility(xiao?View.VISIBLE:View.GONE);
    }
    private void openXiaoConsole() {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://xiaozhi.me/console/")));
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this,"请用浏览器打开 xiaozhi.me 控制台",Toast.LENGTH_LONG).show();
        }
    }
    private Button button(String value,boolean primary) {
        Button b=new Button(this);b.setText(value);b.setAllCaps(false);b.setTextSize(16);
        b.setTextColor(primary?Color.WHITE:PURPLE);b.setMinHeight(dp(52));
        b.setBackgroundTintList(android.content.res.ColorStateList.valueOf(primary?PURPLE:0xffeee7f8));return b;
    }
    @Override public void onCreate(Bundle bundle) {
        super.onCreate(bundle);
        if(bundle!=null)connectAfterSelection=bundle.getBoolean("connect_after_selection");
        // Remove obsolete options from earlier versions; the system owns routing.
        getSharedPreferences("bridge",0).edit().remove("socks").remove("port").apply();
        ScrollView scroll=new ScrollView(this);scroll.setFillViewport(true);scroll.setBackgroundColor(0xfff5f2fa);
        LinearLayout box=new LinearLayout(this);box.setOrientation(LinearLayout.VERTICAL);box.setPadding(dp(24),dp(32),dp(24),dp(28));scroll.addView(box);
        scroll.setOnApplyWindowInsetsListener((v,insets)->{
            int top,bottom;
            if(Build.VERSION.SDK_INT>=30){android.graphics.Insets bars=insets.getInsets(WindowInsets.Type.systemBars());top=bars.top;bottom=bars.bottom;}
            else{top=insets.getSystemWindowInsetTop();bottom=insets.getSystemWindowInsetBottom();}
            box.setPadding(dp(24),top+dp(24),dp(24),bottom+dp(24));return insets;
        });
        LinearLayout hero=new LinearLayout(this);hero.setGravity(Gravity.CENTER_VERTICAL);
        ImageView icon=new ImageView(this);icon.setImageResource(R.drawable.ic_passport_mark);icon.setContentDescription(getString(R.string.app_name));
        icon.setPadding(dp(10),dp(10),dp(10),dp(10));icon.setBackground(background(0xff241837,18));hero.addView(icon,new LinearLayout.LayoutParams(dp(60),dp(60)));
        LinearLayout title=new LinearLayout(this);title.setOrientation(LinearLayout.VERTICAL);title.setPadding(dp(16),0,0,0);
        title.addView(text(getString(R.string.app_name),25,INK,true));title.addView(text("Muse 与小智 · 1.0.40",14,MUTED,false));hero.addView(title);add(box,hero,0);
        add(box,text("选择对话服务，在 Passport 上按住 OK 说话。",16,MUTED,false),24);
        LinearLayout connection=card(box,24);
        add(connection,text("连接状态",13,MUTED,true),0);
        state=text(BridgeService.status,20,INK,true);add(connection,state,12);
        stateHint=text("",14,MUTED,false);add(connection,stateHint,8);
        connect=button("连接 Passport",true);connect.setOnClickListener(v->prepare(true));add(connection,connect,20);
        disconnect=button("断开连接",false);disconnect.setOnClickListener(v->stopService(new Intent(this,BridgeService.class)));add(connection,disconnect,20);
        LinearLayout xiaoCard=card(box,16);
        add(xiaoCard,text("对话服务",18,INK,true),0);
        add(xiaoCard,text("切换从下一次录音生效。小智找图失败时可将本轮录音转给 Muse，开关见下方。",14,MUTED,false),10);
        add(xiaoCard,text("按住 OK 时使用",13,MUTED,true),14);
        LinearLayout targets=new LinearLayout(this);targets.setOrientation(LinearLayout.HORIZONTAL);
        targetMuse=button("Muse",false);targetMuse.setOnClickListener(v->chooseTarget(false));targets.addView(targetMuse,new LinearLayout.LayoutParams(0,dp(52),1));
        targetXiao=button("小智官方",false);targetXiao.setOnClickListener(v->chooseTarget(true));
        LinearLayout.LayoutParams xp=new LinearLayout.LayoutParams(0,dp(52),1);xp.leftMargin=dp(10);targets.addView(targetXiao,xp);
        add(xiaoCard,targets,10);
        xiaoStateText=text("小智状态：等待连接",14,INK,true);add(xiaoCard,xiaoStateText,14);
        xiaoPanel=new LinearLayout(this);
        xiaoPanel.setOrientation(LinearLayout.VERTICAL);add(xiaoCard,xiaoPanel,10);
        xiaoReplyText=text("",16,INK,false);
        xiaoReplyText.setTextIsSelectable(true);
        xiaoReplyText.setPadding(dp(14),dp(12),dp(14),dp(12));
        xiaoReplyText.setBackground(background(0xfff6f3fc,14));
        add(xiaoPanel,xiaoReplyText,6);
        add(xiaoPanel,text("图片传输",16,INK,true),14);
        CheckBox findPictures=new CheckBox(this);
        findPictures.setText("小智没给图片时，用必应搜索图片");
        findPictures.setChecked(getSharedPreferences("passport_ai",0).getBoolean("findPictures",true));
        findPictures.setOnCheckedChangeListener((btn,on)->{
            getSharedPreferences("passport_ai",0).edit().putBoolean("findPictures",on).apply();
            BridgeService.xiaoReload.incrementAndGet();
        });
        add(xiaoPanel,findPictures,6);
        CheckBox musePictures=new CheckBox(this);
        musePictures.setText("图片获取失败时，将这次录音转给 Muse");
        musePictures.setChecked(getSharedPreferences("passport_ai",0).getBoolean("musePictures",true));
        musePictures.setOnCheckedChangeListener((btn,on)->getSharedPreferences("passport_ai",0)
                .edit().putBoolean("musePictures",on).apply());
        add(xiaoPanel,musePictures,6);
        add(xiaoPanel,text("只转发明确的图片请求，需 Muse 在线。下一轮仍由小智回答。手机选图和测试图不会转发。",13,MUTED,false),5);
        add(xiaoPanel,text("默认开启。说“找一张熊猫图片”，手机会把图片关键词发给必应。也可选本地照片或测试图，连接后按住板子 OK 一秒再松开。该次录音和照片不上传。请等朗读结束再看图。",13,MUTED,false),6);
        Button test=button("准备测试图",false);
        test.setOnClickListener(v->queuePicture(ReplyImage.testCard()));
        add(xiaoPanel,test,8);
        Button pick=button("从手机选择图片",false);
        pick.setOnClickListener(v->{
            try { startActivityForResult(new Intent(Intent.ACTION_GET_CONTENT)
                    .addCategory(Intent.CATEGORY_OPENABLE).setType("image/*"),38); }
            catch(ActivityNotFoundException e){ Toast.makeText(this,"无法打开图片选择器",Toast.LENGTH_SHORT).show(); }
        });
        add(xiaoPanel,pick,6);
        Button cancelPicture=button("取消待发图片",false);
        cancelPicture.setOnClickListener(v->{
            BridgeService.nextPicture.set(null);
            Toast.makeText(this,"已取消",Toast.LENGTH_SHORT).show();
        });
        add(xiaoPanel,cancelPicture,6);
        add(xiaoPanel,text("DeepSeek / 千问",16,INK,true),16);
        add(xiaoPanel,text("小智回复带有公开 HTTPS 图片或音频直链时，手机会下载并转给板子。只有文字时仍会朗读。\n在小智控制台选择这台 Passport 绑定的智能体，切换可用模型并保存。回到此页重新连接小智，下一次对话使用控制台配置。",14,MUTED,false),6);
        Button console=button("打开小智控制台",false);
        console.setOnClickListener(v->openXiaoConsole());add(xiaoPanel,console,12);
        reloadXiao=button("重新连接小智",true);
        reloadXiao.setOnClickListener(v->{
            BridgeService.xiaoReload.incrementAndGet();
            Toast.makeText(this,"已请求刷新小智配置，对话中会等到本轮结束",Toast.LENGTH_SHORT).show();
        });add(xiaoPanel,reloadXiao,8);
        xiaoSourcesText=text("",13,MUTED,false);add(xiaoPanel,xiaoSourcesText,12);
        xiaoNews=new CheckBox(this);xiaoNews.setText("允许小智联网搜索（回复可能引用网络结果）");xiaoNews.setTextSize(14);xiaoNews.setTextColor(INK);
        xiaoNews.setChecked(getSharedPreferences("passport_ai",0).getBoolean("news",true));
        xiaoNews.setOnCheckedChangeListener((b,checked)->{
            getSharedPreferences("passport_ai",0).edit().putBoolean("news",checked).apply();
            // The server queries the available tools when a session starts.
            BridgeService.xiaoReload.incrementAndGet();
        });
        add(xiaoPanel,xiaoNews,10);
        add(xiaoPanel,text("首次使用时，如上方出现绑定码，请在小智控制台添加设备。实际模型以控制台为准。",13,MUTED,false),8);
        LinearLayout device=card(box,16);
        add(device,text("你的 Passport",13,MUTED,true),0);deviceName=text("",17,INK,true);add(device,deviceName,10);
        choose=button("选择设备",false);choose.setOnClickListener(v->prepare(false));add(device,choose,14);
        settingsState=text("",14,MUTED,false);add(device,settingsState,14);
        settings=button("设备设置",false);settings.setOnClickListener(v->deviceSettings());add(device,settings,8);
        LinearLayout speech=card(box,16);
        add(speech,text("语音回复",18,INK,true),0);
        add(speech,text("默认使用本机 TTS，将 Muse 的文字回复朗读到 Passport，无需云端账号，也不会为语音合成上传回复文字。Muse 直接发来的语音和音频会播放原声。",14,MUTED,false),10);
        speechSource=text("",16,INK,true);add(speech,speechSource,12);
        localVoiceState=text("正在检查本机中文语音…",14,MUTED,false);add(speech,localVoiceState,10);
        downloadVoice=button("下载中文声包",false);downloadVoice.setVisibility(View.GONE);downloadVoice.setOnClickListener(v->downloadSystemVoice());add(speech,downloadVoice,8);
        localPreview=button("试听本机语音",false);localPreview.setOnClickListener(v->SpeechEngine.get(this).preview(false));add(speech,localPreview,8);
        Button voice=button("云端模型配置  ›",false);voice.setOnClickListener(v->startActivity(new Intent(this,CloudSpeechActivity.class)));add(speech,voice,16);
        add(speech,text("云端提供更多音色和更丰富的语气表现；需要联网，可能产生服务费用，回复文字会发送给火山引擎。",14,MUTED,false),10);
        add(speech,text("云端未配置或未开启时使用本机 TTS；开播前失败也会回退本机。已开播后失败只停止本条，文字仍可阅读。",14,MUTED,false),10);
        speechState=text(SpeechEngine.status,14,MUTED,false);add(speech,speechState,10);
        add(speech,text("朗读开关和音量在 Passport 菜单中设置。播放中短按 OK 停止，按住 OK 开始新录音。",14,MUTED,false),10);
        LinearLayout audio=card(box,16);
        add(audio,text("图片和语音诊断",18,INK,true),0);
        add(audio,text("如果图片没显示或语音没播放：点“清空记录”，让 Muse 再发一条，然后点“复制结果”发给开发者。结果包含最近一条语音的完整地址，拿到的人可能可以收听，请只发给信任的人；不含聊天文字和登录密钥。",14,MUTED,false),10);
        Button clear=button("清空记录",false);clear.setOnClickListener(v->diagnostic("clear"));add(audio,clear,12);
        Button copy=button("复制结果",false);copy.setOnClickListener(v->diagnostic("report"));add(audio,copy,8);
        LinearLayout guide=card(box,16);
        add(guide,text("开始对话",18,INK,true),0);
        add(guide,text("01  按住 OK 说话，松开发送\n02  短按上下键，阅读转录与回复\n03  长按下键，打开设备设置",15,INK,false),14);
        add(guide,text("首次使用先刷入配套固件，在本应用设备设置中保存 SDK token，再到 Muse App 完成账号与 Wi-Fi 初始化。日常对话使用手机网络。蓝牙配对请输入设备显示的六位数字。",14,MUTED,false),14);
        String appVersion="";try{appVersion=getPackageManager().getPackageInfo(getPackageName(),0).versionName;}catch(PackageManager.NameNotFoundException ignored){}if(appVersion==null)appVersion="";
        TextView about=text("社区项目 · "+appVersion+"\n使用手机当前网络。网络受限时，请确保本应用可以连接 Muse。",12,MUTED,false);about.setGravity(Gravity.CENTER);add(box,about,24);
        setContentView(scroll);
    }
    private void diagnostic(String action) {
        if(!Python.isStarted()){Toast.makeText(this,"请先连接 Passport",Toast.LENGTH_LONG).show();return;}
        new Thread(()->{
            PyObject result=Python.getInstance().getModule("message_shape").callAttr(action);
            String shapes=result==null?"":result.toString();
            String report=shapes.isEmpty()?"":"最近一次图片："+ReplyImage.result+"\n最近一次音频："+ReplyAudio.result+(ReplyAudio.link.isEmpty()?"":"\n最近一次语音地址："+ReplyAudio.link)+"\n音频记录：\n"+ReplyAudio.history()+"\n\n"+shapes;
            runOnUiThread(()->{
                if(action.equals("clear")){ReplyAudio.clear();Toast.makeText(this,"已清空，请让 Muse 重新发送",Toast.LENGTH_LONG).show();return;}
                if(report.isEmpty()){Toast.makeText(this,"还没有收到 Muse 消息",Toast.LENGTH_LONG).show();return;}
                ((ClipboardManager)getSystemService(CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText("Muse 诊断",report));
                new AlertDialog.Builder(this).setTitle("已复制，可直接粘贴发送").setMessage(report).setPositiveButton("关闭",null).show();
            });
        },"AudioDiagnostic").start();
    }
    private void deviceSettings() {
        new AlertDialog.Builder(this).setTitle("设备设置")
                .setMessage((BridgeService.sdkTokenConfigured?"SDK token 已设置。":"尚未设置 SDK token。")
                        +"\n\nSDK token 用于 Muse 开发者设备授权，可在 gadgets.muse.ai 的账号设置中创建。保存或清除后 Passport 会重启，并保留已有账号配对。")
                .setPositiveButton("设置 SDK token",(d,w)->editSdkToken())
                .setNeutralButton("清除 token",(d,w)->new AlertDialog.Builder(this).setTitle("清除 SDK token？")
                        .setMessage("这会移除 Passport 上的 SDK token。后续账号配对或授权续期可能需要重新设置；已有 Muse 账号配对信息会保留。")
                        .setPositiveButton("清除",(dialog,which)->sendSdkSettings("clear",null)).setNegativeButton("取消",null).show())
                .setNegativeButton("关闭",null).show();
    }
    private void downloadSystemVoice() {
        String engine=SpeechEngine.get(this).systemEngine();
        Intent install=new Intent(android.speech.tts.TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA);
        if(engine!=null && !engine.isEmpty())install.setPackage(engine);
        try{startActivity(install);}
        catch(ActivityNotFoundException e){new AlertDialog.Builder(this).setTitle("下载中文声包")
                .setMessage("请在系统设置中搜索“文字转语音”，为当前语音引擎下载中文离线声包。安装完成后返回本应用，会重新检查可用状态。")
                .setPositiveButton("打开系统设置",(d,w)->startActivity(new Intent(android.provider.Settings.ACTION_SETTINGS)))
                .setNegativeButton("关闭",null).show();}
    }
    private void editSdkToken() {
        EditText input=new EditText(this);input.setSingleLine(true);input.setHint("mgst_…");
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        input.setSaveEnabled(false);
        input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        LinearLayout box=new LinearLayout(this);box.setOrientation(LinearLayout.VERTICAL);box.setPadding(dp(24),dp(8),dp(24),dp(8));
        box.addView(text("通过已配对的加密蓝牙连接保存到 Passport。本应用不持久保存或回显 token。",14,MUTED,false));add(box,input,14);
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle("设置 SDK token").setView(box)
                .setPositiveButton("保存到设备",null).setNegativeButton("取消",null).create();
        dialog.setOnDismissListener(d->input.getText().clear());
        dialog.show();dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            String token=input.getText().toString().trim();
            if(!token.matches("mgst_[A-Za-z0-9_-]{1,58}")){input.setError("请输入以 mgst_ 开头、最多 63 个字符的 SDK token");return;}
            sendSdkSettings("set",token);input.getText().clear();dialog.dismiss();
        });
    }
    private void sendSdkSettings(String action,String token) {
        if(!BridgeService.sdkSettingsSupported || BridgeService.sdkSettingsPending){Toast.makeText(this,"请先连接 Passport",Toast.LENGTH_SHORT).show();return;}
        Intent request=new Intent(this,BridgeService.class).setAction(BridgeService.ACTION_SDK_SETTINGS).putExtra("sdk_action",action);
        if(token!=null)request.putExtra("sdk_token",token);
        startService(request);
    }
    private void prepare(boolean connectAfter) {
        connectAfterSelection=connectAfter;
        List<String> required=new ArrayList<>();
        if(Build.VERSION.SDK_INT>=31){required.add(Manifest.permission.BLUETOOTH_SCAN);required.add(Manifest.permission.BLUETOOTH_CONNECT);}
        else required.add(Manifest.permission.ACCESS_FINE_LOCATION);
        if(connectAfter && Build.VERSION.SDK_INT>=33)required.add(Manifest.permission.POST_NOTIFICATIONS);
        List<String> missing=new ArrayList<>();for(String p:required)if(checkSelfPermission(p)!=PackageManager.PERMISSION_GRANTED)missing.add(p);
        if(!missing.isEmpty()){requestPermissions(missing.toArray(new String[0]),1);return;}
        continueAction();
    }
    private void continueAction() {
        BluetoothAdapter adapter=((BluetoothManager)getSystemService(BLUETOOTH_SERVICE)).getAdapter();
        if(adapter==null){Toast.makeText(this,"这台手机不支持蓝牙",Toast.LENGTH_LONG).show();return;}
        if(!adapter.isEnabled()){startActivityForResult(new Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE),2);return;}
        if(connectAfterSelection && !getSharedPreferences("bridge",0).getString("device","").isEmpty())startBridge();
        else selectDevice(adapter);
    }
    private void startBridge() {
        Intent service=new Intent(this,BridgeService.class);
        if(Build.VERSION.SDK_INT>=26)startForegroundService(service);else startService(service);
    }
    private void selectDevice(BluetoothAdapter adapter) {
        if(BridgeService.running)return;
        stopScan();devices.clear();
        LinearLayout list=new LinearLayout(this);list.setOrientation(LinearLayout.VERTICAL);list.setPadding(dp(24),dp(8),dp(24),dp(8));
        scanHint=text("正在查找，请保持 Passport 开机…",14,MUTED,false);list.addView(scanHint);
        ListView found=new ListView(this);devicesAdapter=new ArrayAdapter<>(this,android.R.layout.simple_list_item_1,new ArrayList<>());
        found.setAdapter(devicesAdapter);list.addView(found,new LinearLayout.LayoutParams(-1,dp(260)));
        picker=new AlertDialog.Builder(this).setTitle("选择 Passport").setView(list).setNegativeButton("取消",null).create();
        picker.setOnDismissListener(d->{stopScan();picker=null;});
        found.setOnItemClickListener((parent,view,index,id)->{
            BluetoothDevice selected=new ArrayList<>(devices.values()).get(index);
            String label=devicesAdapter.getItem(index);
            getSharedPreferences("bridge",0).edit().putString("device",selected.getAddress()).putString("name",label).apply();
            picker.dismiss();if(connectAfterSelection)startBridge();
        });
        picker.show();scanner=adapter.getBluetoothLeScanner();
        if(scanner==null){scanHint.setText("蓝牙暂不可用，请稍后重试");return;}
        scanning=true;
        scanner.startScan(null,new ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(),scanCallback);
        tick.postDelayed(()->{if(scanning){stopScan();scanHint.setText(devices.isEmpty()?"未发现设备，请确认已刷入配套固件，再重新搜索。":"选择与 Passport 屏幕同名的设备。");}},15000);
    }
    private final ScanCallback scanCallback=new ScanCallback(){
        @Override public void onScanResult(int type,ScanResult result){runOnUiThread(()->{
            if(!scanning || result.getScanRecord()==null)return;
            String name=result.getScanRecord().getDeviceName();if(name==null || !name.startsWith("MuseGadget-"))return;
            String address=result.getDevice().getAddress();
            if(!devices.containsKey(address)){devices.put(address,result.getDevice());devicesAdapter.add(name);scanHint.setText("选择与 Passport 屏幕同名的设备。");}
        });}
        @Override public void onScanFailed(int code){runOnUiThread(()->{if(scanHint!=null)scanHint.setText("搜索暂不可用，请稍后重试");stopScan();});}
    };
    private void stopScan(){if(scanning && scanner!=null)scanner.stopScan(scanCallback);scanning=false;}
    @Override public void onRequestPermissionsResult(int r,String[] p,int[] results){
        super.onRequestPermissionsResult(r,p,results);if(r!=1)return;
        for(int i=0;i<p.length;i++)if(!p[i].equals(Manifest.permission.POST_NOTIFICATIONS) && results[i]!=PackageManager.PERMISSION_GRANTED){Toast.makeText(this,"需要蓝牙权限才能选择和连接 Passport",Toast.LENGTH_LONG).show();return;}
        continueAction(); // Notification refusal does not block the foreground service.
    }
    private void queuePicture(byte[] jpeg) {
        BridgeService.nextPicture.set(jpeg);
        Toast.makeText(this,jpeg==null?"图片读取失败，请选择 8 MB 以内的图片":"已准备好，请在小智模式按住 OK 一秒再松开",Toast.LENGTH_LONG).show();
    }
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if(request==2 && result==RESULT_OK)continueAction();
        if(request==38 && result==RESULT_OK && data!=null && data.getData()!=null) {
            android.net.Uri uri=data.getData();
            if(!"content".equals(uri.getScheme())) {queuePicture(null);return;}
            new Thread(()->{
                try(java.io.InputStream in=getContentResolver().openInputStream(uri)){
                    byte[] jpeg=ReplyImage.selected(in);
                    runOnUiThread(()->queuePicture(jpeg));
                }catch(Exception e){runOnUiThread(()->queuePicture(null));}
            },"PassportPicture").start();
        }
    }
    @Override protected void onSaveInstanceState(Bundle out){out.putBoolean("connect_after_selection",connectAfterSelection);super.onSaveInstanceState(out);}
    @Override public void onResume(){super.onResume();SpeechEngine.get(this).checkSystemVoice();tick.post(refresh);}
    @Override public void onPause(){tick.removeCallbacks(refresh);if(picker!=null)picker.dismiss();stopScan();super.onPause();}
}
