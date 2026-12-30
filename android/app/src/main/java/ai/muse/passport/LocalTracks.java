package ai.muse.passport;

import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;
import java.io.*;
import java.util.*;
import org.json.*;

final class LocalTracks {
    private static final int MAX=16*1024*1024;
    static JSONArray tracks(Context c){
        try{return new JSONArray(c.getSharedPreferences("passport_music",0).getString("tracks","[]"));}
        catch(Exception e){return new JSONArray();}
    }
    static synchronized int save(Context c,Intent data){
        ContentResolver resolver=c.getContentResolver();
        JSONArray old=tracks(c), list=new JSONArray();
        Set<String> keep=new HashSet<>();
        if(data!=null){
            ClipData clip=data.getClipData();
            for(int i=0;i<Math.min(20,clip==null?1:clip.getItemCount());i++){
                try{
                    Uri u=clip==null?data.getData():clip.getItemAt(i).getUri();
                    if(u==null||!"content".equals(u.getScheme())||keep.contains(u.toString()))continue;
                    String mime=resolver.getType(u);
                    if(mime==null||!mime.startsWith("audio/"))continue;
                    try(Cursor q=resolver.query(u,new String[]{OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE},null,null,null)){
                        if(q==null||!q.moveToFirst()||q.getLong(1)>MAX||q.getString(0)==null)continue;
                        String name=q.getString(0);
                        int dot=name.lastIndexOf('.');
                        if(dot>0)name=name.substring(0,dot);
                        resolver.takePersistableUriPermission(u,Intent.FLAG_GRANT_READ_URI_PERMISSION);
                        keep.add(u.toString());
                        list.put(new JSONObject().put("name",name).put("uri",u.toString()).put("id",UUID.randomUUID().toString()));
                    }
                }catch(Exception ignored){}
            }
            if(list.length()==0)return 0;
        }
        c.getSharedPreferences("passport_music",0).edit().putString("tracks",list.toString()).apply();
        for(int i=0;i<old.length();i++)try{
            String uri=old.getJSONObject(i).getString("uri");
            if(!keep.contains(uri))resolver.releasePersistableUriPermission(Uri.parse(uri),Intent.FLAG_GRANT_READ_URI_PERMISSION);
        }catch(Exception ignored){}
        return list.length();
    }
    private static String norm(String s){return s.toLowerCase(Locale.ROOT).replace(" ","").replace("《","").replace("》","");}
    static String title(Context c,String id){
        JSONArray rows=tracks(c);
        for(int i=0;i<rows.length();i++){
            JSONObject row=rows.optJSONObject(i);
            if(row!=null && id.equals(row.optString("id")))return row.optString("name");
        }
        return "";
    }
    static String find(Context c,String query){
        JSONArray list=tracks(c);
        String key=norm(query), match="";
        for(int i=0;i<list.length();i++){
            JSONObject row=list.optJSONObject(i);
            if(row==null)continue;
            String title=norm(row.optString("name"));
            if(key.isEmpty()||title.equals(key))return row.optString("id");
            if(match.isEmpty()&&title.contains(key))match=row.optString("id");
        }
        return match;
    }
    static byte[] read(Context c,String id,ReplyAudio.Check check)throws Exception{
        JSONArray list=tracks(c);
        for(int i=0;i<list.length();i++){
            JSONObject track=list.getJSONObject(i);
            if(!track.getString("id").equals(id))continue;
            try(InputStream in=c.getContentResolver().openInputStream(Uri.parse(track.getString("uri")));
                ByteArrayOutputStream out=new ByteArrayOutputStream()){
                if(in==null)break;
                byte[] buf=new byte[16384];int n;
                while((n=in.read(buf))!=-1){
                    check.run();
                    if(out.size()+n>MAX)throw new IOException("音乐超过 16 MB");
                    out.write(buf,0,n);
                }
                return out.toByteArray();
            }
        }
        throw new IOException("请重新选择本地音乐");
    }
}
