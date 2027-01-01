package ai.muse.passport;

import android.Manifest;
import android.app.*;
import android.bluetooth.*;
import android.bluetooth.le.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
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
    private static final String PREF_CAST_SOUND="cast_sound_on", PREF_CAST_QUALITY="cast_quality_v2";
    private final Handler tick=new Handler(Looper.getMainLooper());
    private TextView state,deviceName,stateHint,settingsState;
    private TextView xiaoStateText,xiaoSourcesText,xiaoReplyText;
    private LinearLayout xiaoPanel;
    private ImageView photo;
    private LinearLayout photoBox;
    private byte[] shown;
    private int clipVersion;
    private TextView sentBubble,sourceLabel;
    private Button incomingPlay;
    private void playReceived(){
        BridgeService.Incoming item=BridgeService.incoming;
        if(item==null)return;
        stopPhone("正在读取"+item.source+"文件");
        int gen=playbackGeneration;
        new Thread(()->{
            java.io.File file=null;
            try{
                byte[] bytes=item.load();
                if(bytes==null||bytes.length==0||bytes.length>16*1024*1024)throw new java.io.IOException();
                file=java.io.File.createTempFile("inbox-",item.video?".mp4":".audio",getCacheDir());
                try(java.io.FileOutputStream out=new java.io.FileOutputStream(file)){out.write(bytes);}
                java.io.File local=file;
                runOnUiThread(()->{
                    if(gen!=playbackGeneration||isDestroyed()||item!=BridgeService.incoming){local.delete();return;}
                    if(item.video){videoDialog(android.net.Uri.fromFile(local));return;}
                    android.media.MediaPlayer p=new android.media.MediaPlayer();
                    player=p;
                    p.setOnCompletionListener(mp->{if(player==mp)stopPhone("播放完成");});
                    p.setOnErrorListener((mp,what,extra)->{if(player==mp)stopPhone("无法解码此音频");return true;});
                    p.setOnPreparedListener(mp->{if(player==mp){mp.start();phoneStatus.setText("手机播放中 · "+item.source);}});
                    try(java.io.FileInputStream in=new java.io.FileInputStream(local)){
                        p.setDataSource(in.getFD());p.prepareAsync();
                    }catch(Exception e){stopPhone("无法打开音频");}
                    finally{local.delete();}
                });
            }catch(Exception failure){
                if(file!=null)file.delete();
                tick.post(()->{if(gen==playbackGeneration)stopPhone("无法读取文件，请检查连接或 16 MB 限制");});
            }
        },"IncomingPreview").start();
    }
    private TextView trackLabel,phoneStatus,boardStatus;
    private Button preview,sendTrack;
    private String chosen="";
    private android.media.MediaPlayer player;
    private android.speech.tts.TextToSpeech reader;
    private int playbackGeneration;

private TextView boardVolume;
    private void notice(String value){Toast.makeText(this,value,Toast.LENGTH_LONG).show();}
    private void openApprovals(){
        Intent open=getPackageManager().getLaunchIntentForPackage("com.facebook.aura");
        try{
            if(open==null)open=new Intent(Intent.ACTION_VIEW,android.net.Uri.parse("https://muse.ai/"));
            startActivity(open);
        }catch(Exception e){notice("请在官方 Muse 中查看待审批请求");}
    }
    private void queueFeature(String data){
        if(!getSharedPreferences("passport_ai",0).getBoolean("xiaozhi",false)){notice("请先选择小智官方");return;}
        clipVersion++;
        BridgeService.nextPicture.set(null);BridgeService.cancelCast();
        BridgeService.nextTrack.set(data);
        boolean sent=BridgeService.castXiaoNow();
        notice(sent?"已直接投送到板子，无需再按板子按键。":"已准备好；请先连接板子，新版会自动投送。");
    }
    private String queuedLabel(String id){
        if(id.startsWith("study:"))return "学习卡片";
        if(id.startsWith("radio:"))return "网络广播";
        return LocalTracks.title(this,id);
    }
    private LinearLayout group(){
        LinearLayout l=new LinearLayout(this);l.setOrientation(LinearLayout.VERTICAL);l.setPadding(dp(18),dp(4),dp(18),dp(12));return l;
    }
    private AlertDialog sheet(String title,LinearLayout box){
        ScrollView v=new ScrollView(this);v.addView(box);
        return new AlertDialog.Builder(this).setTitle(title).setView(v).setNegativeButton("关闭",null).show();
    }
    private void playRadio(int station,TextView label){
        stopPhone("正在连接"+XiaoRadio.NAMES[station]);
        label.setText("连接中 · "+XiaoRadio.NAMES[station]);
        android.media.MediaPlayer mp=new android.media.MediaPlayer();player=mp;
        try{
            mp.setAudioAttributes(new android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH).build());
            mp.setOnErrorListener((m,w,e)->{
                if(player==m){stopPhone("电台暂不可用，请换台");label.setText("连接失败，请换台或检查网络");}return true;});
            mp.setOnCompletionListener(m->{if(player==m){stopPhone("已结束");label.setText("直播结束");}});
            mp.setOnPreparedListener(m->{if(player==m){m.start();label.setText("手机直播 · "+XiaoRadio.NAMES[station]);phoneStatus.setText(label.getText());}});
            mp.setDataSource(XiaoRadio.LIVE[station]);mp.prepareAsync();
            tick.postDelayed(()->{if(player==mp&&!mp.isPlaying()){stopPhone("电台连接超时");label.setText("连接超时，请换台");}},18000);
        }catch(Exception e){stopPhone("手机无法打开电台");label.setText("播放失败");}
    }
    private void radioDialog(){
        LinearLayout box=group();
        TextView status=text("选择电台后，可手机直播或直接投送到板子收听",15,INK,true);add(box,status,8);
        RadioGroup stations=new RadioGroup(this);
        SharedPreferences prefs=getSharedPreferences("passport_radio",0);
        for(String name:XiaoRadio.NAMES){
            RadioButton b=new RadioButton(this);b.setId(View.generateViewId());b.setText(name);b.setTextColor(INK);b.setMinHeight(dp(44));stations.addView(b);
        }
        int[] selected={Math.max(0,Math.min(XiaoRadio.COUNT-1,prefs.getInt("station",0)))};
        stations.check(stations.getChildAt(selected[0]).getId());
        stations.setOnCheckedChangeListener((g,id)->{
            selected[0]=g.indexOfChild(g.findViewById(id));prefs.edit().putInt("station",selected[0]).apply();
            if(player!=null && phoneStatus.getText().toString().startsWith("手机直播"))playRadio(selected[0],status);
            else status.setText("已选 · "+XiaoRadio.NAMES[selected[0]]);
        });add(box,stations,6);
        Button listen=button("手机直播",true);listen.setOnClickListener(v->playRadio(selected[0],status));add(box,listen,8);
        Button stop=button("停止手机直播",false);stop.setOnClickListener(v->{stopPhone("已停止");status.setText("手机直播已停止");});add(box,stop,6);
        Button board=button("投送到板子收听",false);
        board.setOnClickListener(v->{stopPhone("已停止");queueFeature("radio:"+selected[0]);status.setText("已投送 · "+XiaoRadio.SHORT[selected[0]]);});add(box,board,8);
        add(box,text("新闻、财经、音乐广播都在这里。语音可直接说“播放广播”“播放音乐广播”“换台”。手机直播使用流量；投送板子后短按 OK 停止。",14,MUTED,false),10);
        sheet("网络直播 · 广播",box);
    }
    private void tvMenu(){
        String[] names={"央视","卫视与卡通","凤凰卫视、CNA 与 NHK","HBO 频道"};
        String[] groups=new String[names.length];
        for(int i=0;i<groups.length;i++)groups[i]=names[i]+"（"+TvLive.ofGroup(i).length+"）";
        new AlertDialog.Builder(this).setTitle("电视直播 · 选择分组").setItems(groups,(d,g)->{
            int[] ids=TvLive.ofGroup(g);
            String[] labels=new String[ids.length];
            for(int i=0;i<ids.length;i++)labels[i]=TvLive.NAMES[ids[i]];
            new AlertDialog.Builder(this).setTitle("电视直播 · "+names[g])
                    .setItems(labels,(dd,i)->tvDialog(ids[i],false)).setNegativeButton("返回",null).show();
        }).setNegativeButton("关闭",null).show();
    }
    private Dialog tvPlayer;
    private boolean tvFullscreen;
    private final class TvSource implements Runnable {
        final int channel;final VideoView video;final Dialog dialog;final TextView title,fullTitle;int index;
        TvSource(int channel,VideoView video,Dialog dialog,TextView title,TextView fullTitle){
            this.channel=channel;this.video=video;this.dialog=dialog;this.title=title;this.fullTitle=fullTitle;
        }
        void start(){
            Map<String,String> headers=new HashMap<>();
            headers.put("User-Agent",TvLive.NEEDS_UA[channel]?TvLive.UA:"Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Mobile Safari/537.36");
            String label="手机电视 · "+TvLive.NAMES[channel]+(index>0?" · 备用源":"");
            title.setText(label);fullTitle.setText(label);
            try{video.setVideoURI(android.net.Uri.parse(TvLive.URLS[channel][index]),headers);}
            catch(Exception e){next();return;}
            tick.removeCallbacks(this);
            tick.postDelayed(this,12000);
        }
        void next(){
            tick.removeCallbacks(this);
            if(++index<TvLive.URLS[channel].length)start();
            else if(dialog.isShowing()){dialog.dismiss();notice("该频道暂时无法播放，请换一个频道");}
        }
        @Override public void run(){if(dialog.isShowing()&&!video.isPlaying())next();}
    }
    private Button overlayButton(String value){
        Button b=new Button(this);b.setText(value);b.setAllCaps(false);b.setTextSize(14);b.setTextColor(Color.WHITE);
        b.setMinWidth(0);b.setMinimumWidth(0);b.setMinHeight(0);b.setMinimumHeight(dp(40));
        b.setPadding(dp(14),0,dp(14),0);b.setBackground(background(0x55ffffff,18));
        return b;
    }
    private void tvDialog(int channel,boolean autoCast){
        if(tvPlayer!=null)tvPlayer.dismiss();
        stopPhone("电视直播");
        final boolean[] fullscreen={false};
        FitVideoView video=new FitVideoView(this);
        android.media.AudioAttributes.Builder tvAudio=new android.media.AudioAttributes.Builder()
                .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MOVIE);
        if(Build.VERSION.SDK_INT>=29)tvAudio.setAllowedCapturePolicy(android.media.AudioAttributes.ALLOW_CAPTURE_BY_ALL);
        video.setAudioAttributes(tvAudio.build());
        FrameLayout videoBox=new FrameLayout(this);
        videoBox.setBackgroundColor(Color.BLACK);
        videoBox.addView(video,new FrameLayout.LayoutParams(-2,-2,Gravity.CENTER));
        MediaController controls=new MediaController(this);
        video.setMediaController(controls);
        controls.setAnchorView(video);

        FrameLayout wrapper=new FrameLayout(this);
        wrapper.setBackgroundColor(Color.TRANSPARENT);
        wrapper.setPadding(dp(8),dp(8),dp(8),dp(8));

        LinearLayout content=new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setBackground(background(Color.WHITE,20));
        content.setPadding(dp(18),dp(12),dp(18),dp(12));
        wrapper.addView(content,new FrameLayout.LayoutParams(-1,-2));

        LinearLayout head=new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView title=text("手机电视 · "+TvLive.NAMES[channel],18,INK,true);
        head.addView(title,new LinearLayout.LayoutParams(0,-2,1f));
        Button full=button("全屏",false);
        full.setTextSize(14);full.setMinWidth(0);full.setMinimumWidth(0);full.setPadding(dp(14),0,dp(14),0);
        head.addView(full,new LinearLayout.LayoutParams(-2,dp(44)));
        content.addView(head,new LinearLayout.LayoutParams(-1,-2));

        content.addView(videoBox,new LinearLayout.LayoutParams(-1,dp(200)));
        View clarity=clarityRow();content.addView(clarity);
        CheckBox sound=new CheckBox(this);
        sound.setText("声音也投到板子（首次会弹出系统音频授权）");
        sound.setTextColor(INK);sound.setTextSize(14);
        sound.setChecked(getSharedPreferences("passport_ai",0).getBoolean(PREF_CAST_SOUND,true));
        content.addView(sound,new LinearLayout.LayoutParams(-1,-2));

        LinearLayout footer=new LinearLayout(this);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        Button close=button("关闭",false);
        Button cast=button("投送到板子",false);
        footer.addView(close,new LinearLayout.LayoutParams(0,dp(48),1f));
        LinearLayout.LayoutParams castLp=new LinearLayout.LayoutParams(0,dp(48),1f);castLp.leftMargin=dp(8);
        footer.addView(cast,castLp);
        content.addView(footer,new LinearLayout.LayoutParams(-1,-2));

        LinearLayout fullBar=new LinearLayout(this);
        fullBar.setOrientation(LinearLayout.HORIZONTAL);
        fullBar.setGravity(Gravity.CENTER_VERTICAL);
        fullBar.setBackgroundColor(0x99000000);
        fullBar.setPadding(dp(12),dp(8),dp(12),dp(8));
        fullBar.setVisibility(View.GONE);
        TextView fullTitle=text("手机电视 · "+TvLive.NAMES[channel],16,Color.WHITE,true);
        fullBar.addView(fullTitle,new LinearLayout.LayoutParams(0,-2,1f));
        Button fullSound=overlayButton(sound.isChecked()?"声音：开":"声音：关");
        LinearLayout.LayoutParams soundLp=new LinearLayout.LayoutParams(-2,dp(40));soundLp.rightMargin=dp(8);
        fullBar.addView(fullSound,soundLp);
        Button fullCast=overlayButton("投送");
        fullBar.addView(fullCast,new LinearLayout.LayoutParams(-2,dp(40)));
        LinearLayout.LayoutParams exitLp=new LinearLayout.LayoutParams(-2,dp(40));exitLp.leftMargin=dp(8);
        Button exitFull=overlayButton("退出全屏");
        fullBar.addView(exitFull,exitLp);
        wrapper.addView(fullBar,new FrameLayout.LayoutParams(-1,-2,Gravity.TOP));

        Dialog dialog=new Dialog(this);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setContentView(wrapper);
        tvPlayer=dialog;
        TvSource source=new TvSource(channel,video,dialog,title,fullTitle);
        LiveCast[] live={null};
        Runnable toggleCast=()->{
            if(live[0]!=null&&!live[0].closed){live[0].close();return;}
            startTvCast(video,live,cast,fullCast);
        };
        cast.setOnClickListener(v->toggleCast.run());
        fullCast.setOnClickListener(v->toggleCast.run());
        fullSound.setOnClickListener(v->sound.setChecked(!sound.isChecked()));
        close.setOnClickListener(v->dialog.dismiss());

        Runnable exitFullscreen=()->{
            if(!fullscreen[0])return;
            fullscreen[0]=false;
            tvFullscreen=false;
            fullBar.setVisibility(View.GONE);
            head.setVisibility(View.VISIBLE);
            footer.setVisibility(View.VISIBLE);
            clarity.setVisibility(View.VISIBLE);
            sound.setVisibility(View.VISIBLE);
            wrapper.setPadding(dp(8),dp(8),dp(8),dp(8));
            wrapper.setLayoutParams(new FrameLayout.LayoutParams(-1,-2));
            content.setPadding(dp(18),dp(12),dp(18),dp(12));
            content.setBackground(background(Color.WHITE,20));
            content.setLayoutParams(new FrameLayout.LayoutParams(-1,-2));
            videoBox.setLayoutParams(new LinearLayout.LayoutParams(-1,dp(200)));
            setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
            Window window=dialog.getWindow();
            if(window!=null){
                window.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
                window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
                window.setLayout(-1,-2);
                if(Build.VERSION.SDK_INT>=28){
                    WindowManager.LayoutParams wl=window.getAttributes();
                    wl.layoutInDisplayCutoutMode=WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT;
                    window.setAttributes(wl);
                }
                if(Build.VERSION.SDK_INT>=30){
                    window.setDecorFitsSystemWindows(true);
                    WindowInsetsController wic=window.getInsetsController();
                    if(wic!=null)wic.show(WindowInsets.Type.systemBars());
                }else{
                    window.getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_VISIBLE);
                }
            }
            videoBox.requestLayout();video.requestLayout();
        };
        full.setOnClickListener(v->{
            if(fullscreen[0])return;
            fullscreen[0]=true;
            tvFullscreen=true;
            fullBar.setVisibility(View.VISIBLE);
            head.setVisibility(View.GONE);
            footer.setVisibility(View.GONE);
            clarity.setVisibility(View.GONE);
            sound.setVisibility(View.GONE);
            wrapper.setPadding(0,0,0,0);
            wrapper.setLayoutParams(new FrameLayout.LayoutParams(-1,-1));
            content.setPadding(0,0,0,0);
            content.setBackgroundColor(Color.BLACK);
            content.setLayoutParams(new FrameLayout.LayoutParams(-1,-1));
            videoBox.setLayoutParams(new LinearLayout.LayoutParams(-1,0,1f));
            fullBar.setPadding(dp(28),dp(8),dp(28),dp(8));
            // A phone held in portrait still gets a wide full-screen video: rotate the dialog to landscape.
            setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
            Window window=dialog.getWindow();
            if(window!=null){
                window.setBackgroundDrawable(new ColorDrawable(Color.BLACK));
                window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
                window.setLayout(-1,-1);
                if(Build.VERSION.SDK_INT>=28){
                    WindowManager.LayoutParams wl=window.getAttributes();
                    wl.layoutInDisplayCutoutMode=WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
                    window.setAttributes(wl);
                }
                if(Build.VERSION.SDK_INT>=30){
                    window.setDecorFitsSystemWindows(false);
                    WindowInsetsController wic=window.getInsetsController();
                    if(wic!=null){
                        wic.hide(WindowInsets.Type.systemBars());
                        wic.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                    }
                }else{
                    window.getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN|View.SYSTEM_UI_FLAG_HIDE_NAVIGATION|
                            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY|View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN|
                            View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION|View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
                }
            }
            videoBox.requestLayout();video.requestLayout();
        });
        exitFull.setOnClickListener(v->exitFullscreen.run());
        dialog.setOnKeyListener((d,keyCode,event)->{
            if(keyCode==KeyEvent.KEYCODE_BACK&&fullscreen[0]){
                if(event.getAction()==KeyEvent.ACTION_UP)exitFullscreen.run();
                return true;
            }
            return false;
        });

        sound.setOnCheckedChangeListener((v,on)->{
            getSharedPreferences("passport_ai",0).edit().putBoolean(PREF_CAST_SOUND,on).apply();
            fullSound.setText(on?"声音：开":"声音：关");
            if(on && live[0]!=null && !live[0].closed)startCastAudio();
            else if(!on)stopCastAudio();
        });
        dialog.setOnDismissListener(d->{
            if(tvPlayer==dialog)tvPlayer=null;
            tvFullscreen=false;
            setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
            if(live[0]!=null)live[0].close();
            tick.removeCallbacks(source);controls.hide();video.stopPlayback();
        });
        dialog.show();
        Window dialogWindow=dialog.getWindow();
        if(dialogWindow!=null){
            dialogWindow.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            dialogWindow.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            dialogWindow.setLayout(-1,-2);
        }
        boolean[] requested={autoCast};
        video.setOnPreparedListener(mp->{
            if(!dialog.isShowing())return;
            video.setVideoSize(mp.getVideoWidth(),mp.getVideoHeight());
            video.start();
            if(requested[0]){
                requested[0]=false;
                startTvCast(video,live,cast,fullCast);
            }
        });
        video.setOnCompletionListener(mp->{if(dialog.isShowing())source.next();});
        video.setOnErrorListener((mp,what,extra)->{if(dialog.isShowing())source.next();return true;});
        source.start();
    }
    private static String qualityText(int level){
        int n=Math.max(0,Math.min(ClipFrames.CLARITY.length-1,level));
        return "清晰度 · "+ClipFrames.CLARITY[n]+"（"+ClipFrames.clarityWidth(n)+"×"+ClipFrames.clarityHeight(n)+"，往右更清晰、帧率略降）";
    }
    /** Horizontal clarity slider shared by the TV and local-video cast dialogs; live casts read the saved stop. */
    private View clarityRow(){
        LinearLayout box=new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(24),dp(8),dp(24),0);
        final int[] quality={Math.max(0,Math.min(ClipFrames.CLARITY.length-1,
                getSharedPreferences("passport_ai",0).getInt(PREF_CAST_QUALITY,ClipFrames.CLARITY.length-1)))};
        TextView label=text(qualityText(quality[0]),14,INK,false);
        box.addView(label,new LinearLayout.LayoutParams(-1,-2));
        SeekBar clarity=new SeekBar(this);
        clarity.setMax(ClipFrames.CLARITY.length-1);
        clarity.setProgress(quality[0]);
        clarity.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onProgressChanged(SeekBar b,int n,boolean user){
                quality[0]=n;
                label.setText(qualityText(n));
                if(user)getSharedPreferences("passport_ai",0).edit().putInt(PREF_CAST_QUALITY,n).apply();
            }
            public void onStartTrackingTouch(SeekBar b){}
            public void onStopTrackingTouch(SeekBar b){getSharedPreferences("passport_ai",0).edit().putInt(PREF_CAST_QUALITY,quality[0]).apply();}
        });
        box.addView(clarity);
        return box;
    }
    private LiveCast[] castButton(AlertDialog dialog, VideoView video){
        LiveCast[] live={null};
        dialog.setOnShowListener(d->dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v->{
            if(live[0]!=null&&!live[0].closed){live[0].close();return;}
            startCast(dialog,video,live);
        }));
        return live;
    }
    private void startCast(AlertDialog dialog,VideoView video,LiveCast[] live){
        if(!BridgeService.passportLinked){notice("请先连接 Passport");return;}
        if(!getSharedPreferences("passport_ai",0).getBoolean("xiaozhi",false)){notice("请先切换到小智模式");return;}
        live[0]=new LiveCast(video,dialog.getButton(AlertDialog.BUTTON_NEUTRAL));
        live[0].run();
        if(getSharedPreferences("passport_ai",0).getBoolean(PREF_CAST_SOUND,true))startCastAudio();
    }
    private void startTvCast(VideoView video,LiveCast[] live,Button... buttons){
        if(!BridgeService.passportLinked){notice("请先连接 Passport");return;}
        if(!getSharedPreferences("passport_ai",0).getBoolean("xiaozhi",false)){notice("请先切换到小智模式");return;}
        live[0]=new LiveCast(video,buttons);
        live[0].run();
        if(getSharedPreferences("passport_ai",0).getBoolean(PREF_CAST_SOUND,true))startCastAudio();
    }
    private CastAudio castAudio;
    private volatile boolean audioPump;
    /** Phone-captured media audio follows the video cast to the board speaker. */
    private void startCastAudio(){
        if(castAudio!=null)return;
        if(!BridgeService.castAudioSupported){notice("当前固件不支持声音投送，声音继续在手机播放");return;}
        CastAudio session=new CastAudio(this,this::notice);
        castAudio=session;
        session.start();
        audioPump=true;
        new Thread(()->{
            while(audioPump && castAudio==session){
                java.util.List<byte[]> packets=session.drain();
                for(byte[] packet:packets){
                    // CAST_AUDIO kind 0: one IMA ADPCM frame (8 kHz mono, 50 ms, 200 bytes).
                    byte[] body=new byte[1+packet.length];body[0]=0;
                    System.arraycopy(packet,0,body,1,packet.length);
                    BridgeService.sendCastAudio(body); // BLE busy: drop this packet, keep latency low
                }
                try{Thread.sleep(packets.isEmpty()?20:12);}catch(InterruptedException e){break;}
            }
        },"CastAudioPump").start();
    }
    private void stopCastAudio(){
        if(castAudio==null)return;
        audioPump=false;
        castAudio.close();
        castAudio=null;
        BridgeService.sendCastAudio(new byte[]{1});
    }
    /** A single capture/encode is in flight. Replacing the last complete JPEG
     * drops stale frames instead of building latency on slow BLE links. */
    private final class LiveCast implements Runnable {
        final VideoView video;
        final Button[] buttons;
        final int version;
        final java.util.concurrent.ExecutorService worker=java.util.concurrent.Executors.newSingleThreadExecutor();
        boolean closed;
        long token;
        int misses;
        LiveCast(VideoView v,Button... b){
            video=v;buttons=b;version=++clipVersion;
            for(Button x:buttons)if(x!=null)x.setText("停止投送");
        }
        void close(){
            if(closed)return;
            closed=true;
            tick.removeCallbacks(this);
            worker.shutdown();
            if(token!=0)BridgeService.stopLive(token);
            stopCastAudio();
            for(Button x:buttons)if(x!=null)x.setText("投送到板子");
        }
        void next(boolean ok){
            if(closed)return;
            if(ok)misses=0;
            else if(++misses>=15){notice("无法获取播放画面，已停止投送");close();return;}
            tick.postDelayed(this,ok?95:350);
        }
        @Override public void run(){
            if(closed)return;
            boolean attached=false;
            for(Button x:buttons)if(x!=null&&x.isAttachedToWindow())attached=true;
            if(!BridgeService.passportLinked||version!=clipVersion||!attached||
                    !getSharedPreferences("passport_ai",0).getBoolean("xiaozhi",false)||
                    (token!=0&&!BridgeService.isLive(token))){close();return;}
            int w=video.getWidth(),h=video.getHeight();
            if(!video.isPlaying()){tick.postDelayed(this,300);return;}
            if(w<1||h<1){next(false);return;}
            final int quality=Math.max(0,Math.min(ClipFrames.CLARITY.length-1,
                    getSharedPreferences("passport_ai",0).getInt(PREF_CAST_QUALITY,ClipFrames.CLARITY.length-1)));
            int qw=ClipFrames.clarityWidth(quality),qh=ClipFrames.clarityHeight(quality);
            float fit=Math.min((float)qw/w,(float)qh/h);
            int tw=Math.max(1,Math.round(w*fit)),th=Math.max(1,Math.round(h*fit));
            // Capture at up to 2x the tiny board frame, then let ClipFrames do a
            // filtered two-step downscale; this keeps channel logos and subtitles readable.
            float hi=Math.min(2f,Math.min(480f/tw,320f/th));
            if(hi<1.2f)hi=1f;
            android.graphics.Bitmap bmp=android.graphics.Bitmap.createBitmap(
                    Math.max(1,Math.round(tw*hi)),Math.max(1,Math.round(th*hi)),android.graphics.Bitmap.Config.ARGB_8888);
            try{
                android.view.PixelCopy.request(video,bmp,result->{
                    if(closed||result!=android.view.PixelCopy.SUCCESS){bmp.recycle();next(false);return;}
                    worker.execute(()->{
                        byte[] jpeg=null;
                        try{jpeg=ClipFrames.live(bmp,quality);}catch(RuntimeException ignored){}finally{bmp.recycle();}
                        byte[] frame=jpeg;
                        tick.post(()->{
                            if(closed||version!=clipVersion){close();return;}
                            if(frame==null){next(false);return;}
                            if(token==0)token=BridgeService.beginLive(frame,"视频 · "+ClipFrames.CLARITY[quality]);
                            else if(!BridgeService.setLive(token,frame)){close();return;}
                            next(true);
                        });
                    });
                },tick);
            }catch(IllegalArgumentException badSurface){bmp.recycle();next(false);}
        }
    }
    private void changeBoardVolume(){
        LinearLayout box=group();TextView val=text("目标音量 30%",17,INK,true);add(box,val,12);
        SeekBar level=new SeekBar(this);level.setMax(100);level.setProgress(30);
        level.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onProgressChanged(SeekBar b,int n,boolean user){val.setText("目标音量 "+n+"%");}
            public void onStartTrackingTouch(SeekBar b){}
            public void onStopTrackingTouch(SeekBar b){}
        });add(box,level,18);add(box,text("仅修改板子扬声器。手机播放请用手机音量键。",14,MUTED,false),14);
        new AlertDialog.Builder(this).setTitle("设置板子音量").setView(box).setNegativeButton("取消",null)
                .setPositiveButton("发送设置",(d,n)->{if(!BridgeService.setBoardVolume(level.getProgress()))notice("请先连接 Passport");}).show();
    }
    private void studyMenu(){
        String[] labels=StudyDeck.SUBJECTS.clone();
        labels[5]="政治 · 道德与法治";
        new AlertDialog.Builder(this).setTitle("初中复习与软考高级").setItems(labels,(d,n)->study(n)).setNegativeButton("返回",null).show();
    }
    private void readCard(String content,boolean english){
        stopPhone("准备朗读学习卡");
        int gen=playbackGeneration;
        reader=new android.speech.tts.TextToSpeech(getApplicationContext(),result->tick.post(()->{
            if(gen!=playbackGeneration||reader==null)return;
            Locale loc=english?Locale.US:Locale.SIMPLIFIED_CHINESE;
            if(result!=0||reader.setLanguage(loc)<0||reader.getVoice()==null||reader.getVoice().isNetworkConnectionRequired()){
                stopPhone("缺少本地语音");notice("请安装"+(english?"英文":"中文")+"离线语音包");return;
            }
            reader.setSpeechRate(english?.83f:1f);
            reader.speak(content,0,null,"card");
        }));
    }
    private static long speechEstimateMs(String content,boolean english){
        if(content==null)return 0;
        long units=0;
        for(int i=0;i<content.length();i++)units+=content.charAt(i)>127?2:1;
        return english?units*90:units*120;
    }
    private void study(int subject){
        java.util.List<String[]> deck=StudyDeck.cards(subject);
        SharedPreferences prefs=getSharedPreferences("xz_cards",0);
        SharedPreferences appPrefs=getSharedPreferences("passport_ai",0);
        int[] at={Math.floorMod(prefs.getInt("page"+subject,0),deck.size())};
        final boolean[] auto={appPrefs.getBoolean("study_auto",false)};
        final int[] gap={Math.max(3,Math.min(60,appPrefs.getInt("study_auto_gap",8)))};
        final int[] autoToken={0};
        final AlertDialog[] dialogRef={null};
        final Runnable[] autoNext={null},autoPlay={null};
        LinearLayout box=group();
        TextView meta=text("",14,PURPLE,true),q=text("",20,INK,true),a=text("",16,INK,false);
        add(box,meta,12);add(box,q,14);add(box,a,15);
        Button answer=button("查看解析",true),speak=button(subject==1?"读英文":"朗读本卡",false);
        Button autoButton=button("自动播放："+(auto[0]?"开":"关"),false);
        Button gapButton=button("间隔："+gap[0]+"秒",false);
        Button next=button("下一张",false),send=button("发到板子",false),star=button("加入复习",false),review=button("复习标记题",false);
        for(Button b:new Button[]{answer,speak,autoButton,gapButton,send,next,star,review})add(box,b,6);
        Runnable repaint=()->{
            String[] row=deck.get(at[0]);
            boolean word=subject==1&&(row[3]==null||row[3].isEmpty());
            meta.setText((at[0]+1)+" / "+deck.size()+"     "+row[1]);
            q.setText(row[2]);q.setTextSize(word?30:20);
            a.setText(row[3]==null?"":row[3]);a.setVisibility(View.GONE);
            answer.setVisibility(word?View.GONE:View.VISIBLE);answer.setText("查看解析");
            star.setText(prefs.getBoolean(subject+"_"+at[0],false)?"移出复习":"加入复习");
            prefs.edit().putInt("page"+subject,at[0]).apply();
        };
        repaint.run();
        autoPlay[0]=()->{
            if(!auto[0]||dialogRef[0]==null||!dialogRef[0].isShowing())return;
            final int my=++autoToken[0];
            String[] row=deck.get(at[0]);
            if(subject!=1){a.setVisibility(View.VISIBLE);answer.setText("隐藏解析");}
            String content=row[2]+(subject!=1&&row[3]!=null&&!row[3].isEmpty()?"。"+row[3]:"");
            readCard(content,subject==1);
            long delay=Math.max(gap[0]*1000L,speechEstimateMs(content,subject==1)+1200);
            tick.postDelayed(()->{
                if(auto[0]&&my==autoToken[0]&&dialogRef[0]!=null&&dialogRef[0].isShowing())autoNext[0].run();
            },delay);
        };
        autoNext[0]=()->{
            if(!auto[0]||dialogRef[0]==null||!dialogRef[0].isShowing())return;
            at[0]=(at[0]+1)%deck.size();
            repaint.run();
            autoPlay[0].run();
        };
        answer.setOnClickListener(v->{boolean show=a.getVisibility()!=View.VISIBLE;a.setVisibility(show?View.VISIBLE:View.GONE);answer.setText(show?"隐藏解析":"查看解析");});
        speak.setOnClickListener(v->{if(auto[0])autoPlay[0].run();else readCard(q.getText().toString()+(subject!=1&&a.getVisibility()==View.VISIBLE?"。"+a.getText():""),subject==1);});
        autoButton.setOnClickListener(v->{
            auto[0]=!auto[0];
            appPrefs.edit().putBoolean("study_auto",auto[0]).apply();
            autoButton.setText("自动播放："+(auto[0]?"开":"关"));
            autoToken[0]++;
            if(auto[0])autoPlay[0].run();
            else if(reader!=null)stopPhone("已停止");
        });
        gapButton.setOnClickListener(v->{
            final int[] choices={3,5,8,12,20,30};
            String[] labels=new String[choices.length];
            for(int i=0;i<choices.length;i++)labels[i]=choices[i]+" 秒";
            new AlertDialog.Builder(this).setTitle("自动播放：两张卡之间停顿").setItems(labels,(d,i)->{
                gap[0]=choices[i];
                appPrefs.edit().putInt("study_auto_gap",gap[0]).apply();
                gapButton.setText("间隔："+gap[0]+"秒");
            }).setNegativeButton("取消",null).show();
        });
        send.setOnClickListener(v->queueFeature("study:"+StudyDeck.SUBJECTS[subject]+" · "+q.getText()+(a.getVisibility()==View.VISIBLE?"\n"+a.getText():"")));
        star.setOnClickListener(v->{String key=subject+"_"+at[0];boolean mark=!prefs.getBoolean(key,false);prefs.edit().putBoolean(key,mark).apply();star.setText(mark?"移出复习":"加入复习");});
        next.setOnClickListener(v->{autoToken[0]++;if(reader!=null)stopPhone("已停止");at[0]=(at[0]+1)%deck.size();repaint.run();if(auto[0])autoPlay[0].run();});
        review.setOnClickListener(v->{for(int i=1;i<=deck.size();i++){int n=(at[0]+i)%deck.size();if(prefs.getBoolean(subject+"_"+n,false)){autoToken[0]++;if(reader!=null)stopPhone("已停止");at[0]=n;repaint.run();if(auto[0])autoPlay[0].run();return;}}notice("本科目还没有标记题");});
        AlertDialog dialog=sheet(StudyDeck.SUBJECTS[subject],box);dialogRef[0]=dialog;
        dialog.setOnDismissListener(d->{autoToken[0]++;if(reader!=null)stopPhone("已停止");});
        if(auto[0])tick.postDelayed(()->{if(auto[0]&&dialogRef[0]!=null&&dialogRef[0].isShowing())autoPlay[0].run();},600);
    }
    private void aquarium(){
        LinearLayout box=group();
        ReefView reef=new ReefView(this);box.addView(reef,new LinearLayout.LayoutParams(-1,-2));
        add(box,text("轻触画面暂停或继续。小丑鱼与深海鮟鱇鱼（灯笼鱼）同游的幻想水族箱。",14,MUTED,false),10);
        String[] facts={"鱼鳃通过水流进行气体交换，吸收水里的溶解氧。","鱼通过身体和尾部摆动前进，鱼鳍帮助转向和平衡。","水草在有光时可以进行光合作用，昼夜都会进行呼吸作用。","离观察者越远的鱼看起来越小，这是透视效果。"};
        int[] page={0};TextView fact=text(facts[0],16,INK,true);add(box,fact,12);
        Button more=button("换一条小知识",false);more.setOnClickListener(v->fact.setText(facts[++page[0]%facts.length]));add(box,more,6);
        Button send=button("重新投送 · 写实鱼缸",true);
        send.setOnClickListener(v->{
            int version=++clipVersion;send.setEnabled(false);
            new Thread(()->{
                byte[][] frames;
                try{frames=ReefView.clip(MainActivity.this);}catch(Exception e){runOnUiThread(()->{send.setEnabled(true);notice("鱼缸预览生成失败");});return;}
                runOnUiThread(()->{
                    if(isDestroyed()||isFinishing())return;
                    send.setEnabled(true);
                    if(version!=clipVersion||!getSharedPreferences("passport_ai",0).getBoolean("xiaozhi",false))return;
                    notice(BridgeService.queueCast(frames,true));
                });
            },"ReefPreview").start();
        });add(box,send,8);
        add(box,text("打开后自动投送。新固件全宽循环播放，旧固件逐图显示。",13,MUTED,false),10);
        Button stop=button("停止板子鱼缸",false);
        stop.setOnClickListener(v->{clipVersion++;BridgeService.cancelCast();notice("已停止投送");});
        add(box,stop,6);
        sheet("小丑鱼与灯笼鱼",box);
        send.performClick();
    }
    private void fireworks(){
        LinearLayout box=group();
        FireworksView show=new FireworksView(this);box.addView(show,new LinearLayout.LayoutParams(-1,-2));
        add(box,text("轻触画面暂停或继续。夜空水面上的 3D 烟花：每朵都是真实三维弹道，近大远小，水里还有倒影。",14,MUTED,false),10);
        add(box,text("牡丹、菊花、三维烟花环、双色同心与垂柳五种花型；板子上按 240×152 循环播放约 12 秒的焰火秀。",13,MUTED,false),8);
        Button send=button("重新投送 · 3D 烟花",true);
        send.setOnClickListener(v->{
            int version=++clipVersion;send.setEnabled(false);
            new Thread(()->{
                byte[][] frames;
                try{frames=FireworksView.clip();}catch(Exception e){runOnUiThread(()->{send.setEnabled(true);notice("烟花场景生成失败");});return;}
                runOnUiThread(()->{
                    if(isDestroyed()||isFinishing())return;
                    send.setEnabled(true);
                    if(version!=clipVersion||!getSharedPreferences("passport_ai",0).getBoolean("xiaozhi",false))return;
                    notice(BridgeService.queueCast(frames,true,"3D 烟花 · 240×152"));
                });
            },"FireworksPreview").start();
        });add(box,send,8);
        add(box,text("打开后自动投送。新固件全宽循环播放，旧固件逐图显示。",13,MUTED,false),10);
        Button stop=button("停止板子烟花",false);
        stop.setOnClickListener(v->{clipVersion++;BridgeService.cancelCast();notice("已停止投送");});
        add(box,stop,6);
        sheet("3D 烟花",box);
        send.performClick();
    }
    private void refreshMedia(boolean xiao){
        if(boardVolume!=null && !boardVolume.getText().toString().equals(BridgeService.volumeInfo))boardVolume.setText(BridgeService.volumeInfo);

        byte[] bytes=BridgeService.lastPicture;
        if(bytes!=shown){
            shown=bytes;
            android.graphics.Bitmap bitmap=bytes==null?null:android.graphics.BitmapFactory.decodeByteArray(bytes,0,bytes.length);
            photo.setImageBitmap(bitmap);
            photoBox.setVisibility(bitmap==null?View.GONE:View.VISIBLE);
        }
        String id=BridgeService.nextTrack.get();
        String msg=id==null?SpeechEngine.status:"已准备 · "+queuedLabel(id);
        boardStatus.setText("板子 · "+(msg.isEmpty()?"等待播放":msg));
        sendTrack.setEnabled(xiao && !chosen.isEmpty());
        preview.setEnabled(!chosen.isEmpty());
    }
    private void chooseTrack(){
        org.json.JSONArray rows=LocalTracks.tracks(this);
        if(rows.length()==0){trackLabel.setText("请先选择本地音乐");return;}
        String[] titles=new String[rows.length()];
        for(int i=0;i<titles.length;i++)titles[i]=rows.optJSONObject(i).optString("name");
        new AlertDialog.Builder(this).setTitle("选择要播放的曲目").setItems(titles,(dialog,i)->{
            stopPhone("已选曲目");
            chosen=rows.optJSONObject(i).optString("id");
            trackLabel.setText(titles[i]);
            preview.setEnabled(true);
            sendTrack.setEnabled(true);
        }).show();
    }
    private void stopPhone(String message){
        playbackGeneration++;
        if(player!=null){player.release();player=null;}
        if(reader!=null){reader.stop();reader.shutdown();reader=null;}
        phoneStatus.setText("手机 · "+message);
    }
    private void playPhone(){
        stopPhone("准备播放");
        org.json.JSONArray rows=LocalTracks.tracks(this);
        for(int i=0;i<rows.length();i++){
            org.json.JSONObject row=rows.optJSONObject(i);
            if(!chosen.equals(row.optString("id")))continue;
            String name=row.optString("name");
            android.media.MediaPlayer p=new android.media.MediaPlayer();
            player=p;
            p.setOnCompletionListener(mp->{if(player==mp)stopPhone("播放完成");});
            p.setOnErrorListener((mp,what,extra)->{if(player==mp)stopPhone("播放失败，请检查音频格式");return true;});
            p.setOnPreparedListener(mp->{if(player==mp){mp.start();phoneStatus.setText("手机播放中 · "+name);}});
            try{p.setDataSource(this,android.net.Uri.parse(row.optString("uri")));p.prepareAsync();}
            catch(Exception e){stopPhone("请重新选择文件");}
            return;
        }
        stopPhone("请先选曲");
    }
    private void readReply(){
        String reply=BridgeService.xiaoReply;
        stopPhone("准备朗读");
        if(reply.isEmpty()){stopPhone("还没有回复");return;}
        int gen=playbackGeneration;
        reader=new android.speech.tts.TextToSpeech(getApplicationContext(),status->tick.post(()->{
            if(gen!=playbackGeneration||reader==null)return;
            if(status!=0||reader.setLanguage(Locale.SIMPLIFIED_CHINESE)<0||reader.getVoice()==null||reader.getVoice().isNetworkConnectionRequired()){stopPhone("请安装中文语音包");return;}
            reader.setOnUtteranceProgressListener(new android.speech.tts.UtteranceProgressListener(){
                public void onStart(String id){}
                public void onDone(String id){if(!"last".equals(id))return;tick.post(()->{if(gen==playbackGeneration)stopPhone("朗读完成");});}
                public void onError(String id){tick.post(()->{if(gen==playbackGeneration)stopPhone("朗读失败");});}
            });
            phoneStatus.setText("手机 · 正在朗读");
            int max=android.speech.tts.TextToSpeech.getMaxSpeechInputLength();
            for(int i=0;i<reply.length();i+=max){
                int end=Math.min(i+max,reply.length());
                if(reader.speak(reply.substring(i,end),1,null,end==reply.length()?"last":"part")<0){
                    stopPhone("朗读失败");return;
                }
            }
        }));
    }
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
        int channel=BridgeService.takeTv();
        if(channel>=0&&!isFinishing()&&!isDestroyed()&&getSharedPreferences("passport_ai",0).getBoolean("xiaozhi",false))
            tvDialog(channel,true);
        state.setText(BridgeService.status);
        stateHint.setText(BridgeService.running ? "保持蓝牙和手机网络开启，锁屏后仍可使用。" : "连接后，在 Passport 上按住 OK 说话。");
        connect.setVisibility(BridgeService.running ? View.GONE : View.VISIBLE);
        disconnect.setVisibility(BridgeService.running ? View.VISIBLE : View.GONE);
        choose.setEnabled(!BridgeService.running);
        settingsState.setText(BridgeService.sdkSettingsStatus);
        settings.setEnabled(BridgeService.sdkSettingsSupported && !BridgeService.sdkSettingsPending);
        boolean xiao=getSharedPreferences("passport_ai",0).getBoolean("xiaozhi",false);
        String cast=BridgeService.castStatus();
        xiaoStateText.setText(xiao && !cast.isEmpty()?cast:
                xiao && BridgeService.nextPicture.get()!=null?"图片已准备":BridgeService.xiaoState);
        xiaoPanel.setVisibility(xiao?View.VISIBLE:View.GONE);
        reloadXiao.setEnabled(BridgeService.passportLinked);
        refreshMedia(xiao);
        BridgeService.Incoming item=BridgeService.incoming;
        sourceLabel.setText(item!=null?item.source+" · 最近对话":xiao?"小智 · 最近对话":"Muse · 最近对话");
        boolean playable=item!=null && (item.data!=null||!item.url.isEmpty());
        incomingPlay.setVisibility(playable?View.VISIBLE:View.GONE);
        if(playable)incomingPlay.setText(item.video?"播放收到的视频":"播放收到的音频");
        String sent=BridgeService.sentText;
        sentBubble.setVisibility(sent.isEmpty()?View.GONE:View.VISIBLE);
        if(!sent.isEmpty() && !("我  ·  "+sent).contentEquals(sentBubble.getText()))sentBubble.setText("我  ·  "+sent);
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
        if(!xiao){BridgeService.cancelCast();clipVersion++;BridgeService.nextTrack.set(null);stopPhone("已停止");}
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
        title.addView(text(getString(R.string.app_name),25,INK,true));title.addView(text("Muse 与小智 · 1.0.69",14,MUTED,false));hero.addView(title);add(box,hero,0);
        add(box,text("选择对话服务，在 Passport 上按住 OK 说话。",16,MUTED,false),24);
        LinearLayout connection=card(box,24);
        add(connection,text("连接状态",13,MUTED,true),0);
        state=text(BridgeService.status,20,INK,true);add(connection,state,12);
        stateHint=text("",14,MUTED,false);add(connection,stateHint,8);
        connect=button("连接 Passport",true);connect.setOnClickListener(v->prepare(true));add(connection,connect,20);
        disconnect=button("断开连接",false);disconnect.setOnClickListener(v->stopService(new Intent(this,BridgeService.class)));add(connection,disconnect,20);
        photoBox=card(box,16);
        add(photoBox,text("最近图片",18,INK,true),0);
        photo=new ImageView(this);photo.setAdjustViewBounds(true);
        photo.setScaleType(ImageView.ScaleType.FIT_CENTER);
        photo.setContentDescription("最近收到或选定的图片，点击放大");
        photo.setOnClickListener(v->{
            ImageView large=new ImageView(this);
            large.setImageDrawable(photo.getDrawable());
            large.setScaleType(ImageView.ScaleType.FIT_CENTER);
            new AlertDialog.Builder(this).setView(large).setPositiveButton("关闭",null).show();
        });
        add(photoBox,photo,10);
        Button hide=button("清除手机预览",false);
        hide.setOnClickListener(v->{BridgeService.lastPicture=null;photo.setImageDrawable(null);shown=null;photoBox.setVisibility(View.GONE);});
        add(photoBox,hide,6);photoBox.setVisibility(View.GONE);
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
        LinearLayout inbox=card(box,16);
        box.removeView(inbox);box.addView(inbox,box.indexOfChild(xiaoCard));
        sourceLabel=text("最近对话",18,INK,true);add(inbox,sourceLabel,0);
        incomingPlay=button("播放收到的音频",true);
        incomingPlay.setOnClickListener(v->playReceived());
        sentBubble=text("",16,INK,false);sentBubble.setTextIsSelectable(true);
        sentBubble.setGravity(Gravity.END);sentBubble.setBackground(background(0xffe3f5ee,14));
        sentBubble.setPadding(dp(14),dp(12),dp(14),dp(12));add(inbox,sentBubble,6);
        xiaoReplyText=text("",16,INK,false);
        xiaoReplyText.setTextIsSelectable(true);
        xiaoReplyText.setPadding(dp(14),dp(12),dp(14),dp(12));
        xiaoReplyText.setBackground(background(0xfff6f3fc,14));
        add(inbox,xiaoReplyText,6);add(inbox,incomingPlay,6);
        Button read=button("在手机朗读回复",false);read.setOnClickListener(v->readReply());add(inbox,read,6);
        phoneStatus=text("手机 · 等待播放",14,MUTED,false);add(inbox,phoneStatus,10);
        boardStatus=text("板子 · 等待播放",14,MUTED,false);add(inbox,boardStatus,4);
        Button approve=button("去批准 · 打开官方 Muse",false);
        approve.setOnClickListener(v->openApprovals());add(inbox,approve,8);
        add(inbox,text("在官方 Muse 核对待审批事项，确认或拒绝。",13,MUTED,false),4);
        add(xiaoPanel,text("小智工具",17,INK,true),14);
        Button studyButton=button("学习卡 · 初中六科与软考高级",true);
        studyButton.setOnClickListener(v->studyMenu());add(xiaoPanel,studyButton,8);
        Button fish=button("3D 鱼缸 · 小丑鱼和灯笼鱼",false);
        fish.setOnClickListener(v->aquarium());add(xiaoPanel,fish,6);
        Button fireworks=button("3D 烟花 · 夜空焰火秀",false);
        fireworks.setOnClickListener(v->fireworks());add(xiaoPanel,fireworks,6);
        Button radio=button("网络直播 · 广播 / 电视",false);
        radio.setOnClickListener(v->radioDialog());add(xiaoPanel,radio,6);
        Button tv=button("电视直播 · 央视、卫视与境外",false);
        tv.setOnClickListener(v->tvMenu());add(xiaoPanel,tv,6);
        Button speaker=button("设置板子音量",false);
        speaker.setOnClickListener(v->changeBoardVolume());add(xiaoPanel,speaker,6);
        boardVolume=text(BridgeService.volumeInfo,13,MUTED,false);add(xiaoPanel,boardVolume,5);
        add(xiaoPanel,text("本地音乐",16,INK,true),14);
        trackLabel=text("尚未选曲",16,PURPLE,true);add(xiaoPanel,trackLabel,6);
        Button list=button("查看曲目并选歌",false);list.setOnClickListener(v->chooseTrack());add(xiaoPanel,list,6);
        preview=button("手机试听",true);preview.setOnClickListener(v->playPhone());add(xiaoPanel,preview,6);
        Button stop=button("停止手机播放",false);stop.setOnClickListener(v->stopPhone("已停止"));add(inbox,stop,6);
        sendTrack=button("直接投送板子播放",false);
        sendTrack.setOnClickListener(v->{clipVersion++;
            if(chosen.isEmpty())return;
            stopPhone("已停止");
            BridgeService.nextPicture.set(null);
            BridgeService.cancelCast();
            BridgeService.nextTrack.set(chosen);
            boolean sent=BridgeService.castXiaoNow();
            boardStatus.setText(sent?"已直接投送，无需按板子按键":"已准备，连接板子后自动投送");
        });add(xiaoPanel,sendTrack,6);
        Button cancelSong=button("取消待发曲目、广播或学习卡",false);
        cancelSong.setOnClickListener(v->BridgeService.nextTrack.set(null));add(xiaoPanel,cancelSong,6);
        Button music=button("选择本地音乐（可多选）",false);
        music.setOnClickListener(v->{
            try {startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType("audio/*")
                .putExtra(Intent.EXTRA_ALLOW_MULTIPLE,true)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION),41);}
            catch(Exception e){Toast.makeText(this,"无法打开文件选择器",Toast.LENGTH_LONG).show();}
        });
        add(xiaoPanel,music,10);
        add(xiaoPanel,text("选择后说“播放音乐”或“播放＋文件名”。最多选 20 首，每首不超过 16 MB。重新选择会替换列表。",14,MUTED,false),6);
        Button forget=button("清除本地音乐列表",false);
        forget.setOnClickListener(v->{stopPhone("已停止");chosen="";trackLabel.setText("尚未选曲");BridgeService.nextTrack.set(null);LocalTracks.save(this,null);Toast.makeText(this,"已清除列表，原文件保留",Toast.LENGTH_SHORT).show();});
        add(xiaoPanel,forget,6);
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
        add(xiaoPanel,text("默认开启。说“找一张熊猫图片”，手机会把图片关键词发给必应并自动显示。也可选本地照片或测试图，点选后直接投送板子，无需再按板子按键。该次录音和照片不上传。",13,MUTED,false),6);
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
        cancelPicture.setOnClickListener(v->{clipVersion++;
            BridgeService.cancelCast();
            BridgeService.nextPicture.set(null);
            Toast.makeText(this,"已取消",Toast.LENGTH_SHORT).show();
        });
        Button clip=button("选择视频 · 预览与压缩投送",false);
        clip.setOnClickListener(v->{
            try{startActivityForResult(new Intent(Intent.ACTION_GET_CONTENT).setType("video/*").addCategory(Intent.CATEGORY_OPENABLE),42);}
            catch(Exception e){Toast.makeText(this,"无法打开视频选择器",Toast.LENGTH_LONG).show();}
        });
        add(xiaoPanel,clip,6);
        add(xiaoPanel,text("视频和电视可连续投送，清晰度用投送弹窗里的滑块调整（往右更清晰：流畅/标准/清晰/超清，帧率略降）。勾选「声音也投到板子」可把声音一起送过去（需 1.0.60 及以上固件，电视和本地视频均支持）。请保持播放器开启。旧固件仅逐图显示。",13,MUTED,false),6);
        cancelPicture.setText("停止投送 · 取消图片或视频");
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
        super.onRequestPermissionsResult(r,p,results);
        if(castAudio!=null && castAudio.onRequestPermissionsResult(r,p,results))return;
        if(r!=1)return;
        for(int i=0;i<p.length;i++)if(!p[i].equals(Manifest.permission.POST_NOTIFICATIONS) && results[i]!=PackageManager.PERMISSION_GRANTED){Toast.makeText(this,"需要蓝牙权限才能选择和连接 Passport",Toast.LENGTH_LONG).show();return;}
        continueAction(); // Notification refusal does not block the foreground service.
    }
    private void queuePicture(byte[] jpeg) {
        clipVersion++;
        if(jpeg!=null){BridgeService.cancelCast();BridgeService.nextTrack.set(null);BridgeService.lastPicture=jpeg;}
        BridgeService.nextPicture.set(jpeg);
        boolean sent=jpeg==null?false:BridgeService.castXiaoNow();
        Toast.makeText(this,jpeg==null?"图片读取失败，请选择 8 MB 以内的图片":(sent?"已直接投送图片，板子会自动显示":"已准备好，连接板子后自动投送"),Toast.LENGTH_LONG).show();
    }
    private boolean clipReading;
    private void videoDialog(android.net.Uri uri){
        clipReading=false;
        stopPhone("视频预览");
        FitVideoView video=new FitVideoView(this);
        android.media.AudioAttributes.Builder localAudio=new android.media.AudioAttributes.Builder()
                .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MOVIE);
        if(Build.VERSION.SDK_INT>=29)localAudio.setAllowedCapturePolicy(android.media.AudioAttributes.ALLOW_CAPTURE_BY_ALL);
        video.setAudioAttributes(localAudio.build());
        FrameLayout frame=new FrameLayout(this);
        frame.setBackgroundColor(Color.BLACK);
        frame.addView(video,new FrameLayout.LayoutParams(-2,-2,Gravity.CENTER));
        MediaController controls=new MediaController(this);
        video.setMediaController(controls);
        controls.setAnchorView(video);
        LinearLayout videoPanel=new LinearLayout(this);
        videoPanel.setOrientation(LinearLayout.VERTICAL);
        videoPanel.addView(frame,new LinearLayout.LayoutParams(-1,dp(200)));
        videoPanel.addView(clarityRow());
        CheckBox sound=new CheckBox(this);
        sound.setText("声音也投到板子（首次会弹出系统音频授权）");
        sound.setChecked(getSharedPreferences("passport_ai",0).getBoolean(PREF_CAST_SOUND,true));
        videoPanel.addView(sound);
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle("手机预览 · 原视频")
                .setView(videoPanel).setNegativeButton("关闭",null)
                .setNeutralButton("连续投送",null)
                .setPositiveButton("前6秒短片",(d,w)->prepareClip(uri)).create();
        LiveCast[] live=castButton(dialog,video);
        sound.setOnCheckedChangeListener((v,on)->{
            getSharedPreferences("passport_ai",0).edit().putBoolean(PREF_CAST_SOUND,on).apply();
            if(on && live[0]!=null && !live[0].closed)startCastAudio();
            else if(!on)stopCastAudio();
        });
        video.setOnCompletionListener(mp->{if(live[0]!=null)live[0].close();});
        dialog.setOnDismissListener(d->{if(live[0]!=null)live[0].close();controls.hide();video.stopPlayback();
            if("file".equals(uri.getScheme())&&!clipReading)new java.io.File(uri.getPath()).delete();
        });
        dialog.show();
        video.setOnPreparedListener(mp->{
            if(dialog.isShowing()){
                video.setVideoSize(mp.getVideoWidth(),mp.getVideoHeight());
                video.start();
            }
        });
        video.setOnErrorListener((mp,what,extra)->{
            if(dialog.isShowing()){
                Toast.makeText(this,"无法播放，请选择手机支持的视频格式",Toast.LENGTH_LONG).show();
                dialog.dismiss();
            }
            return true;
        });
        video.setVideoURI(uri);
    }
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if(castAudio!=null && castAudio.onActivityResult(request,result,data))return;
        if(request==42 && result==RESULT_OK && data!=null && data.getData()!=null){
            android.net.Uri uri=data.getData();
            if(!"content".equals(uri.getScheme()))return;
            videoDialog(uri);
            return;
        }
        handleSelection(request,result,data);
    }
    private void prepareClip(android.net.Uri uri){
            Toast.makeText(this,"正在压缩视频，请稍候",Toast.LENGTH_SHORT).show();
            clipReading=true;
            int batch=++clipVersion;
            new Thread(()->{
                byte[][] clip=ClipFrames.read(this,uri);
                if("file".equals(uri.getScheme()))new java.io.File(uri.getPath()).delete();
                runOnUiThread(()->{
                    if(isDestroyed()||isFinishing()||batch!=clipVersion)return;
                    if(getSharedPreferences("passport_ai",0).getBoolean("xiaozhi",false))
                        notice(BridgeService.queueCast(clip,false));
                });
            },"ClipFrames").start();
    }
    private void handleSelection(int request,int result,Intent data){
        if(request==41 && result==RESULT_OK && data!=null){
            new Thread(()->{
                int count=LocalTracks.save(this,data);
                runOnUiThread(()->{if(count>0&&!isFinishing()&&!isDestroyed()){
                    stopPhone("已更新曲目");BridgeService.nextTrack.set(null);chosen="";trackLabel.setText("尚未选曲");chooseTrack();
                }});
                runOnUiThread(()->Toast.makeText(this,count>0?"已选择 "+count+" 首音乐":"没有可用音频，原列表保留",Toast.LENGTH_LONG).show());
            },"MusicPicker").start();
            return;
        }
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
    @Override public void onDestroy(){if(tvPlayer!=null)tvPlayer.dismiss();stopPhone("已停止");super.onDestroy();}
    @Override public void onPause(){tick.removeCallbacks(refresh);if(picker!=null)picker.dismiss();stopScan();super.onPause();}
    @Override public void onConfigurationChanged(android.content.res.Configuration config){
        super.onConfigurationChanged(config);
        // Rotating into landscape can re-show system bars on some ROMs; put the TV dialog back to full screen.
        if(tvPlayer!=null&&tvPlayer.isShowing()&&tvFullscreen){
            Window window=tvPlayer.getWindow();
            if(window!=null){
                window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
                if(Build.VERSION.SDK_INT>=30){
                    window.setDecorFitsSystemWindows(false);
                    WindowInsetsController wic=window.getInsetsController();
                    if(wic!=null){
                        wic.hide(WindowInsets.Type.systemBars());
                        wic.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                    }
                }else{
                    window.getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN|View.SYSTEM_UI_FLAG_HIDE_NAVIGATION|
                            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY|View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN|
                            View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION|View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
                }
            }
        }
    }
    /** VideoView that measures itself to the decoded video's aspect ratio inside its box. */
    private static final class FitVideoView extends VideoView {
        private int videoW,videoH;
        FitVideoView(Context context){super(context);}
        void setVideoSize(int w,int h){
            if(w>0&&h>0&&(w!=videoW||h!=videoH)){videoW=w;videoH=h;requestLayout();}
        }
        @Override protected void onMeasure(int wSpec,int hSpec){
            if(videoW<=0||videoH<=0){setMeasuredDimension(1,1);return;}
            int maxW=MeasureSpec.getSize(wSpec),maxH=MeasureSpec.getSize(hSpec);
            int mw=MeasureSpec.getMode(wSpec),mh=MeasureSpec.getMode(hSpec);
            float aspect=(float)videoW/videoH;
            int w,h;
            if(mw==MeasureSpec.UNSPECIFIED&&mh==MeasureSpec.UNSPECIFIED){w=videoW;h=videoH;}
            else if(mw==MeasureSpec.UNSPECIFIED){h=maxH;w=Math.round(h*aspect);}
            else if(mh==MeasureSpec.UNSPECIFIED){w=maxW;h=Math.round(w/aspect);}
            else if(maxW/(float)maxH>aspect){h=maxH;w=Math.round(h*aspect);}
            else{w=maxW;h=Math.round(w/aspect);}
            w=Math.max(1,maxW>0?Math.min(w,maxW):w);
            h=Math.max(1,maxH>0?Math.min(h,maxH):h);
            setMeasuredDimension(w,h);
        }
    }
}


