package ai.muse.passport;

import android.content.Context;
import android.graphics.*;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import java.io.ByteArrayOutputStream;

/** Silent JPEG strip for the C3. At most two 1536-byte reads per frame. */
final class ClipFrames {
    static final int COUNT=36, WIDTH=192, HEIGHT=128, LIMIT=3071;
    /**
     * Live-cast clarity stops, from smooth to crisp: output width, height, JPEG
     * byte budget (one 1536-byte board read each step) and the quality ladder.
     * The board stages at most 6144 bytes per motion frame, so level 3 stops at 6000.
     */
    private static final int[][] LEVELS={
        {160,106,1535, 58,44,32,22,12,5},
        {192,128,3070, 64,50,38,26,15,7},
        {240,152,4606, 68,54,42,30,20,10},
        {240,152,6000, 86,72,60,48,38,28,18,10},
    };
    static final String[] CLARITY={"流畅","标准","清晰","超清"};
    private static final int[] LADDER={64,48,34,22,12,5};

    static byte[] reef(Bitmap bitmap){
        return compress(bitmap,4607,LADDER);
    }

    // Stay under the BLE chunk boundary, including for detailed/noisy scenes.
    private static byte[] compress(Bitmap frame,int budget,int[] ladder){
        ByteArrayOutputStream out=new ByteArrayOutputStream(budget);
        for(int quality:ladder){
            out.reset();
            if(frame.compress(Bitmap.CompressFormat.JPEG,quality,out)&&out.size()<=budget)
                return out.toByteArray();
        }
        return null;
    }

    static byte[] smooth(Bitmap src){
        return render(src,WIDTH,HEIGHT,1535,LADDER);
    }
    static byte[] encode(Bitmap src){
        return render(src,WIDTH,HEIGHT,LIMIT,LADDER);
    }
    private static int clamp(int level){return Math.max(0,Math.min(LEVELS.length-1,level));}
    static int clarityWidth(int level){return LEVELS[clamp(level)][0];}
    static int clarityHeight(int level){return LEVELS[clamp(level)][1];}
    /** One live-cast frame at clarity level 0..3, always a JPEG within the board's 6144-byte motion cap. */
    static byte[] live(Bitmap src,int level){
        int[] l=LEVELS[clamp(level)];
        return render(src,l[0],l[1],l[2],java.util.Arrays.copyOfRange(l,3,l.length));
    }
    private static byte[] render(Bitmap src,int width,int height,int budget,int[] ladder) {
        Bitmap output=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888);
        try {
            Canvas canvas=new Canvas(output);
            Paint brush=new Paint(Paint.FILTER_BITMAP_FLAG);
            float scale=Math.min((float)width/src.getWidth(),(float)height/src.getHeight());
            int w=Math.max(1,Math.round(src.getWidth()*scale)),h=Math.max(1,Math.round(src.getHeight()*scale));
            int x=(width-w)/2,y=(height-h)/2;
            Rect target=new Rect(x,y,x+w,y+h);
            canvas.drawColor(Color.BLACK);
            canvas.drawBitmap(src,null,target,brush);
            byte[] jpeg=compress(output,budget,ladder);
            if(jpeg!=null)return jpeg;
            // Low-pass fallback keeps the original field of view.
            Bitmap filtered=Bitmap.createScaledBitmap(output,96,64,true);
            try{
                canvas.drawBitmap(filtered,null,new Rect(0,0,width,height),brush);
                jpeg=compress(output,budget,ladder);
                // A busy scene may need a second read. Never interrupt the stream for it.
                return jpeg!=null?jpeg:compress(output,6142,LADDER);
            }finally{filtered.recycle();}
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