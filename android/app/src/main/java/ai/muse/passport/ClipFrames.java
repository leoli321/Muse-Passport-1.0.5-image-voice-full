package ai.muse.passport;

import android.content.Context;
import android.graphics.*;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import java.io.ByteArrayOutputStream;

/** Silent JPEG strip for the C3. At most three 1536-byte reads per frame. */
final class ClipFrames {
    static final int COUNT=36, WIDTH=192, HEIGHT=128, LIMIT=4608;

    static byte[] reef(Bitmap bitmap){
        ByteArrayOutputStream out=new ByteArrayOutputStream(6144);
        for(int q:new int[]{87,79,70,60,50,40,30}){
            out.reset();
            if(bitmap.compress(Bitmap.CompressFormat.JPEG,q,out)&&out.size()<=6144)return out.toByteArray();
        }
        return null;
    }

    static byte[] encode(Bitmap src) {
        Bitmap output=Bitmap.createBitmap(WIDTH,HEIGHT,Bitmap.Config.ARGB_8888);
        try {
            Canvas canvas=new Canvas(output);
            Paint brush=new Paint(Paint.FILTER_BITMAP_FLAG);
            ByteArrayOutputStream out=new ByteArrayOutputStream(LIMIT);
            for(int edge:new int[]{WIDTH,160,128,96}){
                canvas.drawColor(Color.BLACK);
                float scale=Math.min((float)WIDTH/src.getWidth(),(float)HEIGHT/src.getHeight())*edge/WIDTH;
                int w=Math.max(1,Math.round(src.getWidth()*scale)),h=Math.max(1,Math.round(src.getHeight()*scale));
                int x=(WIDTH-w)/2,y=(HEIGHT-h)/2;
                canvas.drawBitmap(src,null,new Rect(x,y,x+w,y+h),brush);
                for(int quality:new int[]{62,50,40,30}){
                    out.reset();
                    if(output.compress(Bitmap.CompressFormat.JPEG,quality,out)&&out.size()<=LIMIT)
                        return out.toByteArray();
                }
            }
            return null;
        } finally {output.recycle();}
    }

    /** Some Android media providers hand off a descriptor that the system
     * extractor cannot reopen. Serve bounded, seekable reads in this process. */
    private static final class VideoSource extends android.media.MediaDataSource {
        private final java.io.FileInputStream stream;
        private final long start, size;
        VideoSource(java.io.FileInputStream in,long offset,long length){
            stream=in;start=offset;size=length;
        }
        @Override public long getSize(){return size;}
        @Override public int readAt(long pos,byte[] dest,int off,int count) throws java.io.IOException {
            if(count==0)return 0;
            if(pos<0||pos>=size)return -1;
            int n=(int)Math.min(size-pos,count);
            return stream.getChannel().read(java.nio.ByteBuffer.wrap(dest,off,n),start+pos);
        }
        @Override public void close() throws java.io.IOException {stream.close();}
    }

    static byte[][] read(Context context,Uri uri){
        boolean file="file".equals(uri.getScheme());
        try(android.content.res.AssetFileDescriptor fd=file?null:context.getContentResolver().openAssetFileDescriptor(uri,"r");
            java.io.FileInputStream stream=file?new java.io.FileInputStream(uri.getPath()):fd.createInputStream()){
            long offset=file?0:fd.getStartOffset();
            long size=file?stream.getChannel().size():fd.getLength();
            if(size<0)size=stream.getChannel().size()-offset;
            if(size>0){
                byte[][] frames=decode(context,uri,new VideoSource(stream,offset,size));
                if(frames!=null)return frames;
            }
        }catch(Exception ignored){ /* try the platform URI handler */ }
        return decode(context,uri,null);
    }

    private static byte[][] decode(Context context,Uri uri,VideoSource source){
        MediaMetadataRetriever input=new MediaMetadataRetriever();
        try {
            if(source!=null)input.setDataSource(source);
            else if("file".equals(uri.getScheme()))input.setDataSource(uri.getPath());
            else input.setDataSource(context,uri);
            long ms=Math.min(6000,Long.parseLong(input.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)));
            if(ms<=0)return null;
            byte[][] frames=new byte[COUNT][];
            int count=0;
            for(int i=0;i<COUNT;i++){
                long us=ms*1000L*i/COUNT;
                Bitmap src=input.getScaledFrameAtTime(us,MediaMetadataRetriever.OPTION_CLOSEST,WIDTH,HEIGHT);
                if(src==null)continue;
                try {
                    byte[] data=encode(src);
                    if(data!=null)frames[count++]=data;
                } finally {src.recycle();}
            }
            if(count<2)return null;
            // Resample missing decoder timestamps without leaving holes.
            for(int i=COUNT-1;i>=0;i--)frames[i]=frames[i*count/COUNT];
            return frames;
        }catch(Exception e){return null;}
        finally{try{input.release();}catch(Exception ignored){}}
    }
}