package ai.muse.passport;

import android.content.Context;
import android.graphics.*;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;

/** Small, bounded JPEG sequence. Never upload the source video. */
final class ClipFrames {
    static byte[][] read(Context context,Uri uri){
        MediaMetadataRetriever input=new MediaMetadataRetriever();
        try {
            input.setDataSource(context,uri);
            long ms=Math.min(6000,Long.parseLong(input.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)));
            ArrayList<byte[]> frames=new ArrayList<>();
            Paint brush=new Paint(Paint.FILTER_BITMAP_FLAG);
            for(long t=0;t<ms;t+=500){
                Bitmap src=input.getScaledFrameAtTime(t*1000,MediaMetadataRetriever.OPTION_CLOSEST,192,128);
                if(src==null)continue;
                Bitmap output=Bitmap.createBitmap(192,128,Bitmap.Config.ARGB_8888);
                Canvas canvas=new Canvas(output);canvas.drawColor(Color.BLACK);
                float scale=Math.min(192f/src.getWidth(),128f/src.getHeight());
                int w=Math.round(src.getWidth()*scale),h=Math.round(src.getHeight()*scale);
                int x=(192-w)/2,y=(128-h)/2;
                canvas.drawBitmap(src,null,new Rect(x,y,x+w,y+h),brush);
                ByteArrayOutputStream out=new ByteArrayOutputStream();
                boolean ok=output.compress(Bitmap.CompressFormat.JPEG,52,out);
                output.recycle();src.recycle();
                if(ok&&out.size()<=32768)frames.add(out.toByteArray());
            }
            return frames.isEmpty()?null:frames.toArray(new byte[0][]);
        }catch(Exception e){return null;}
        finally{try{input.release();}catch(Exception ignored){}}
    }
}
