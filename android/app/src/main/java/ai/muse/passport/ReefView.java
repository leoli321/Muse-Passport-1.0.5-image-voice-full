package ai.muse.passport;

import android.content.Context;
import android.graphics.*;
import android.view.View;
import java.util.*;

/** Reef fish with a flexible spine, projected curved flanks and a transparent texture atlas. */
final class ReefView extends View {
    private final Scene scene;
    private static volatile Bitmap texture,pair;
    private static synchronized Bitmap atlas(Context context){
        if(texture==null)texture=BitmapFactory.decodeResource(context.getResources(),R.drawable.reef_atlas);
        if(pair==null)pair=BitmapFactory.decodeResource(context.getResources(),R.drawable.reef_pair);
        return texture;
    }
    private long start=android.os.SystemClock.uptimeMillis(),paused;
    private boolean running=true;
    ReefView(Context c){super(c);scene=new Scene(atlas(c),pair);setContentDescription("小丑鱼与灯笼鱼，轻触暂停或继续");setOnClickListener(v->toggle());}
    private double seconds(){return ((running?android.os.SystemClock.uptimeMillis():paused)-start)*.001;}
    void toggle(){long now=android.os.SystemClock.uptimeMillis();if(running)paused=now;else start+=now-paused;running=!running;invalidate();}
    @Override protected void onMeasure(int w,int h){
        int width=MeasureSpec.getSize(w);
        setMeasuredDimension(width,resolveSize(Math.round(width*152f/240f),h));
    }
    @Override protected void onDraw(Canvas c){
        super.onDraw(c);scene.render(c,getWidth(),getHeight(),seconds());
        if(running&&isShown())postInvalidateDelayed(40);
    }
    static byte[][] clip(Context context){return clip(atlas(context),pair);}
    static byte[][] clip(Bitmap atlas,Bitmap views){
        Scene r=new Scene(atlas,views);
        Bitmap b=Bitmap.createBitmap(240,152,Bitmap.Config.ARGB_8888);
        Canvas c=new Canvas(b);
        byte[][] frames=new byte[72][];
        try{
            for(int i=0;i<frames.length;i++){
                r.render(c,240,152,i*12.0/frames.length);
                frames[i]=ClipFrames.reef(b);
                if(frames[i]==null)throw new IllegalStateException("JPEG exceeds frame budget");
            }
            return frames;
        }finally{b.recycle();}
    }
    static final class Scene {
        static final int U=24,V=12;
        final float[] mesh=new float[(U+1)*(V+1)*2];
        final Bitmap[] skins=new Bitmap[4];
        final Paint skin=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);
        final Bitmap[] front=new Bitmap[2];
        Scene(Bitmap atlas,Bitmap views){
            int w=atlas.getWidth()/2,h=atlas.getHeight()/2;
            for(int k=2;k<4;k++)skins[k]=Bitmap.createBitmap(atlas,(k%2)*w,(k/2)*h,w,h);
            // Transparent gutters separate the four views in the 1254 px atlas.
            for(int k=0;k<2;k++){
                skins[k]=Bitmap.createBitmap(views,0,k*605,680,605);
                front[k]=Bitmap.createBitmap(views,680,k*605,574,605);
            }
        }
        final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
        final Path path=new Path();
        final Shader water=new LinearGradient(0,0,0,152,new int[]{0xff40a6b0,0xff096a83,0xff033854,0xff031d30},null,Shader.TileMode.CLAMP);
        final double[][] school=new double[7][6];
        final Random seed=new Random();
        static double sin(double v){return Math.sin(v);}
        static double cos(double v){return Math.cos(v);}
        void oval(Canvas c,double x,double y,double a,double b,int col){
            p.setColor(col);c.drawOval((float)(x-a),(float)(y-b),(float)(x+a),(float)(y+b),p);
        }
        void poly(Canvas c,int color,double... v){
            path.rewind();path.moveTo((float)v[0],(float)v[1]);
            for(int i=2;i<v.length;i+=2)path.lineTo((float)v[i],(float)v[i+1]);
            path.close();p.setColor(color);c.drawPath(path,p);
        }
        void render(Canvas c,int width,int height,double t){
            c.save();c.scale(width/240f,height/152f);p.setShader(water);c.drawRect(0,0,240,152,p);p.setShader(null);
            seed.setSeed(3785);
            double tide=Math.PI*t/6;
            for(int i=-2;i<10;i++){
                double x=26*i+4*sin(tide+i);
                poly(c,0x0df1ffff,x,0,x+6,0,x-33,135,x-60,135);
            }
            for(int i=0;i<64;i++){
                double x=seed.nextDouble()*240,y=seed.nextDouble()*11+sin(tide+i);
                oval(c,x,y,seed.nextDouble()*13+2,.38,0x449affe9);
            }
            for(int i=0;i<10;i++)oval(c,26*i,149+10*sin(i*2.5),36,22,0xff073a4a);
            for(int i=0;i<43;i++){
                double x=(seed.nextDouble()*240+3*sin(tide+i)+240)%240;
                double y=145-((t*(145./12)+i*17)%145);
                double r=i%5==0?1.55:.52;
                oval(c,x,y,r,r,0x5582ebfe);oval(c,x-.35*r,y-.45*r,r*.28,r*.22,0xaaefffff);
            }
            for(int i=0;i<school.length;i++){
                // Phase modulation makes each stroke accelerate, then glide.
                double phase=i<4?i*1.24:2.2+(i-4)*.35;
                double a=tide+.18*sin(tide*2+phase)+.045*sin(tide*4+phase)+phase;
                double rx=i<2?32:43+4*(i%2),rz=36+6*(i%3);
                double[] f=school[i];
                f[0]=(i%2==0?-46:46)+rx*sin(a);
                f[1]=(i<2?-17:31)+5*sin(2*a+i)+3*sin(a);
                f[2]=rz*cos(a)+i*4;
                f[3]=Math.atan2(rz*sin(a),rx*cos(a));
                f[4]=i;f[5]=i==0?96:i==1?87:48;
                if(i>=4){
                    f[0]=85*sin(a);
                    f[1]=-7+(i-5)*14+8*sin(2*a+i*.24);
                    f[2]=89+38*cos(a)+6*(i-4);
                    f[3]=Math.atan2(38*sin(a),85*cos(a));
                    f[5]=36-(i-4)*3;
                }
            }
            Arrays.sort(school,(a,b)->Double.compare(b[2],a[2]));
            for(double[] fish:school)drawFish(c,fish,t);
            for(int i=0;i<89;i++){
                int x=seed.nextInt(252)-6,y=136+seed.nextInt(23);
                oval(c,x,y,seed.nextInt(11)+2,seed.nextInt(5)+2,i%3==0?0xff255666:0xff103644);
            }
            for(int i=0;i<32;i++){
                double x=i<16?seed.nextInt(49):190+seed.nextInt(58),h=14+seed.nextInt(51);
                double sway=6*sin(tide+i)+7*cos(i);
                path.rewind();path.moveTo((float)x,154);
                path.cubicTo((float)(x-8),135,(float)(x+sway-6),(float)(160-h),(float)(x+sway),(float)(150-h));
                path.cubicTo((float)(x+sway-2),(float)(164-h),(float)(x+8),139,(float)(x+1),154);
                p.setColor(new int[]{0xff167879,0xff159388,0xff0a5455,0xff389778}[i%4]);c.drawPath(path,p);
            }
            c.restore();
        }
        void drawFish(Canvas c,double[] f,double t){
            int id=(int)f[4];
            double heading=f[3],dir=cos(heading),toward=sin(heading);
            // A body has width even when the fish turns toward the camera.
            // Project its elliptical cross-section instead of collapsing to a line.
            // Crossfade the two projected flanks at head-on turns.
            double blend=Math.min(1,Math.abs(dir)/.29);
            blend=blend*blend*(3-2*blend);
            double width=Math.hypot(dir,.275*toward);
            int alpha=(int)Math.min(255,246-f[2]*.65);
            if(id<2 && toward>0 && Math.abs(dir)<.55){
                double mix=Math.abs(dir)/.55;
                mix=mix*mix*(3-2*mix);
                if(mix>0)flank(c,f,t,id,Math.copySign(width,dir),toward,(int)(alpha*mix));
                face(c,f,t,id,dir,(int)(alpha*(1-mix)));
                return;
            }
            flank(c,f,t,id,Math.copySign(width,dir),toward,(int)(alpha*(.5+.5*blend)));
            if(blend<1)flank(c,f,t,id,-Math.copySign(width,dir),toward,(int)(alpha*(.5-.5*blend)));
        }
        // The head projects in front of the gills. Each fin sweeps around its own joint.
        void face(Canvas c,double[] f,double t,int id,double dir,int opacity){
            double phase=t*Math.PI/6*(id==0?15:10);
            double size=f[5]*(id==0?.66:.81);
            int at=0;
            for(int j=0;j<=V;j++){
                double y=(double)j/V-.5;
                for(int i=0;i<=U;i++){
                    double x=(double)i/U-.5;
                    double fin=Math.max(0,Math.abs(x)-.19);
                    double swing=sin(phase+Math.signum(x)*.36);
                    double z=-.24*Math.sqrt(Math.max(0,1-10*x*x-4*y*y))+fin*(.5+.35*swing);
                    double k=310/(310+f[2]+size*z);
                    double lateral=x-Math.signum(x)*fin*(.19+.18*swing)-z*dir;
                    mesh[at++]=(float)(120+k*(f[0]+size*lateral));
                    mesh[at++]=(float)(74+k*(f[1]+size*(y+fin*.11*cos(phase))));
                }
            }
            skin.setAlpha(opacity);
            c.drawBitmapMesh(front[id],U,V,mesh,0,null,0,skin);
        }
        void flank(Canvas c,double[] f,double t,int id,double dir,double toward,int opacity){
            int at=0;
            double cycle=Math.PI*t/6;
            double effort=.5+.5*cos(2*cycle+id*1.24);
            double size=f[5],beat=cycle*(12+id)+id*1.7+.8*sin(2*cycle+id*1.24);
            double pitch=.095*cos(t*Math.PI/3+id);
            // A travelling bend grows toward the tail. Project the visible
            // surface of an elliptical cross section at each spine station.
            for(int j=0;j<=V;j++){
                double v=(double)j/V-.5;
                for(int i=0;i<=U;i++){
                    double u=(double)i/U,along=u-.5;
                    double flex=Math.max(0,.78-u);
                    double spine=(.11+.14*effort)*flex*flex*sin(beat+u*5);
                    double curve=Math.sqrt(Math.max(0,1-4*along*along-4*v*v));
                    double side=spine-Math.copySign(.075*curve,dir);
                    double wx=f[0]+size*(along*dir+side*toward);
                    double wz=f[2]+size*(side*dir-along*toward);
                    double wy=f[1]+size*(v*(id<2?.89:1)+along*pitch+.036*flex*flex*sin(beat+u*5+.8));
                    double k=310/(310+wz);
                    mesh[at++]=(float)(120+k*wx);
                    mesh[at++]=(float)(74+k*wy);
                }
            }
            skin.setAlpha(opacity);
            c.drawBitmapMesh(skins[id<4?id:2+id%2],U,V,mesh,0,null,0,skin);
        }
    }
}
