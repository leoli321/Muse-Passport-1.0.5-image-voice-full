package ai.muse.passport;

import java.io.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import okhttp3.*;

/** Curated public radio streams for phone playback and Passport casting. */
final class XiaoRadio {
    static final String[] NAMES={"新闻广播 · 中国之声","财经广播 · 经济之声","音乐广播 · 音乐之声","经典音乐广播","文艺之声", "中国乡村之声", "湾区之声", "香港之声", "民族之声", "中国交通广播", "中华之声", "神州之声"};
    static final String[] SHORT={"中国之声","经济之声","音乐之声","经典音乐广播","文艺之声", "中国乡村之声", "湾区之声", "香港之声", "民族之声", "中国交通广播", "中华之声", "神州之声"};
    static final String[] LIVE={
        "https://ngcdn001.cnr.cn/live/zgzs/index.m3u8",
        "https://ngcdn002.cnr.cn/live/jjzs/index.m3u8",
        "https://ngcdn001.cnr.cn/live/yyzs/index.m3u8",
        "https://ngcdn001.cnr.cn/live/dszs/index.m3u8",
        "https://ngcdn010.cnr.cn/live/wyzs/index.m3u8",
        "https://ngcdn017.cnr.cn/live/xczs/index.m3u8",
        "https://ngcdn007.cnr.cn/live/hxzs/index.m3u8",
        "https://ngcdn008.cnr.cn/live/xgzs/index.m3u8",
        "https://ngcdn009.cnr.cn/live/mzzs/index.m3u8",
        "https://ngcdn016.cnr.cn/live/gsgljtgb/index.m3u8",
        "https://ngcdn005.cnr.cn/live/zhzs/index.m3u8",
        "https://ngcdn006.cnr.cn/live/szzs/index.m3u8"
    };
    static final int COUNT=LIVE.length;
    static final String[] ALIASES={"中国之声","新闻广播","经济之声","财经广播","音乐之声","音乐广播","经典音乐广播","经典音乐","文艺之声", "中国乡村之声", "湾区之声", "香港之声", "民族之声", "中国交通广播", "中华之声", "神州之声"};
    static int parse(String url){
        if(url==null || !url.startsWith("radio:"))return -1;
        try{
            int at=Integer.parseInt(url.substring(6));
            return at>=0 && at<COUNT?at:-1;
        }catch(NumberFormatException e){return -1;}
    }
    static int match(String text){
        if(text==null)return -1;
        for(int i=4;i<COUNT;i++)if(text.contains(SHORT[i]))return i;
        if(text.contains("经典音乐") || text.contains("经典广播"))return 3;
        if(text.contains("音乐之声") || text.contains("音乐广播"))return 2;
        if(text.contains("经济之声") || text.contains("财经广播"))return 1;
        if(text.contains("中国之声") || text.contains("新闻广播"))return 0;
        return -1;
    }
    private static final OkHttpClient HTTP=new OkHttpClient.Builder()
        .followRedirects(false).followSslRedirects(false).callTimeout(8,TimeUnit.SECONDS).build();
    private static byte[] get(HttpUrl url,int max,ReplyAudio.Check check,ReplyAudio.CallHolder calls)throws Exception{
        check.run();
        Call call=HTTP.newCall(new Request.Builder().url(url).build());
        calls.set(call);
        try(Response res=call.execute()){
            if(res.code()!=200 || res.body()==null || res.body().contentLength()>max)throw new IOException("radio HTTP "+res.code());
            ByteArrayOutputStream out=new ByteArrayOutputStream();
            InputStream in=res.body().byteStream();
            byte[] block=new byte[8192];
            for(int n;(n=in.read(block))!=-1;){
                check.run();
                if(out.size()+n>max)throw new IOException("radio size");
                out.write(block,0,n);
            }
            return out.toByteArray();
        }finally{calls.set(null);}
    }
    static List<HttpUrl> segments(HttpUrl base,String m3u){
        ArrayList<HttpUrl> result=new ArrayList<>();
        if(!m3u.startsWith("#EXTM3U")||m3u.contains("#EXT-X-KEY:"))return result;
        for(String line:m3u.split("\n")){
            line=line.trim();
            if(line.isEmpty()||line.startsWith("#"))continue;
            HttpUrl url=base.resolve(line);
            if(url!=null && url.isHttps() && url.port()==443 && url.host().equals(base.host())
                && url.username().isEmpty() && url.password().isEmpty() && url.encodedPath().endsWith(".ts")
                && url.encodedPath().startsWith(base.encodedPath().replace("index.m3u8","")))result.add(url);
        }
        return result;
    }
    static void play(int index,File cache,ReplyAudio.Sink sink,ReplyAudio.Check check,ReplyAudio.CallHolder calls)throws Exception{
        HttpUrl base=HttpUrl.get(LIVE[index]);
        String prior="";
        long last=System.nanoTime();
        int waits=0;
        while(true){
            check.run();
            List<HttpUrl> list=segments(base,new String(get(base,65536,check,calls),java.nio.charset.StandardCharsets.UTF_8));
            if(list.isEmpty())throw new ReplyAudio.Failure("电台暂不可用，请换台");
            int at=-1;
            for(int i=0;i<list.size();i++)if(prior.equals(list.get(i).encodedPath()))at=i;
            int start=at<0?Math.max(0,list.size()-2):at+1;
            if(start==list.size()){
                if(++waits>16 || System.nanoTime()-last>TimeUnit.SECONDS.toNanos(22))throw new ReplyAudio.Failure("电台直播已中断");
                for(int n=0;n<9;n++){check.run();Thread.sleep(100);}
                continue;
            }
            for(int i=start;i<list.size();i++){
                HttpUrl segment=list.get(i);
                byte[] data=get(segment,3*1024*1024,check,calls);
                File part=File.createTempFile("xz-radio-",".ts",cache);
                try {
                    try(FileOutputStream out=new FileOutputStream(part)){out.write(data);}
                    ReplyAudio.decode(part,sink,check);
                }finally{part.delete();}
                prior=segment.encodedPath();last=System.nanoTime();waits=0;
            }
        }
    }
}
