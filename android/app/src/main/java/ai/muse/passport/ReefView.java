package ai.muse.passport;

import android.content.Context;
import android.graphics.*;
import android.view.View;
import java.util.*;

/** A small perspective scene. The fish are animated ellipsoid meshes with articulated fins. */
final class ReefView extends View {
    private final Scene scene=new Scene();
    private long start=android.os.SystemClock.uptimeMillis(),paused;
    private boolean running=true;
    ReefView(Context c){super(c);setContentDescription("珊瑚礁水族箱，轻触暂停或继续");setOnClickListener(v->toggle());}
    private double seconds(){return ((running?android.os.SystemClock.uptimeMillis():paused)-start)*.001;}
    void toggle(){long now=android.os.SystemClock.uptimeMillis();if(running)paused=now;else start+=now-paused;running=!running;invalidate();}
    @Override protected void onDraw(Canvas c){
        super.onDraw(c);scene.render(c,getWidth(),getHeight(),seconds());
        if(running&&isShown())postInvalidateDelayed(40);
    }
    static byte[][] clip(){
        Scene r=new Scene();r.loop=true;
        Bitmap b=Bitmap.createBitmap(240,152,Bitmap.Config.ARGB_8888);
        Canvas c=new Canvas(b);
        byte[][] frames=new byte[ClipFrames.COUNT][];
        try{
            for(int i=0;i<frames.length;i++){
                r.render(c,240,152,i*6.0/frames.length);
                frames[i]=ClipFrames.encode(b);
                if(frames[i]==null)throw new IllegalStateException("JPEG exceeds frame budget");
            }
            return frames;
        }finally{b.recycle();}
    }
    static final class Scene {
        boolean loop;
        final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
        final Path path=new Path();
        final Shader water=new LinearGradient(0,0,0,152,new int[]{0xff139ba6,0xff006787,0xff042d50,0xff061b33},null,Shader.TileMode.CLAMP);
        final int[] colors={0xffff9835,0xff59e8df,0xffffd75a,0xfffc7769,0xff86b7ff,0xffffb528,0xff66e4dd,0xffff8fb3,0xff9be86e};
        final double[][] school=new double[9][6];
        final double[][] vertices=new double[99][3];
        final double[][] faces=new double[80][6];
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
            double tide=loop?Math.PI*t/3:t;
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
                double y=145-((t*(loop?145./6:5+i%7)+i*17)%145);
                double r=i%5==0?1.55:.52;
                oval(c,x,y,r,r,0x5582ebfe);oval(c,x-.35*r,y-.45*r,r*.28,r*.22,0xaaefffff);
            }
            for(int i=0;i<9;i++){
                // Differentiate the same orbit used for position. The head
                // follows the bend as each fish slows to turn and accelerates.
                double beat=loop?tide:t*(.22+.034*(i%4));
                double a=beat+i*1.31+.13*sin(2*beat+i);
                double rx=loop?42+i%3*6:74+(i*13)%40,rz=32+(i*17)%30;
                double x=(loop?57:17)*sin(i*2.1)+rx*sin(a);
                double z=cos(i*1.7)*16+rz*cos(a);
                double y=-30+i*7.6+5*sin(2*a+i)+2*sin(a);
                double dx=rx*cos(a),dz=-rz*sin(a);
                double[] f=school[i];f[0]=x;f[1]=y;f[2]=z;
                f[3]=Math.atan2(-dz,dx);f[4]=i;f[5]=i%3==0?1.32:.87;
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
        double x,y,z,yaw,scale,phase,pitch;
        void point(double[] out,double l,double h,double w){
            double bend=Math.max(0,-l)/19;
            w+=5.8*bend*bend*sin(phase-2.2*bend);
            h+=l*pitch;
            double wx=x+scale*(l*cos(yaw)+w*sin(yaw));
            double wz=z+scale*(w*cos(yaw)-l*sin(yaw));
            double k=305/(305+wz);
            out[0]=120+k*wx;out[1]=74+k*(y+scale*h);out[2]=wz;
        }
        int tint(int col,double factor){
            return Color.rgb((int)Math.min(255,Color.red(col)*factor),(int)Math.min(255,Color.green(col)*factor),(int)Math.min(255,Color.blue(col)*factor));
        }
        void drawFish(Canvas c,double[] f,double t){
            x=f[0];y=f[1];z=f[2];yaw=f[3];scale=f[5];phase=(loop?Math.PI*t/3*(3+f[4]%2):t*(5.5+(f[4]%3)*1.6))+f[4];
            pitch=.105*sin((loop?Math.PI*t/3:1.2*t)+f[4])+.03*sin(phase);
            int col=colors[(int)f[4]];
            double[] a=vertices[90],b=vertices[91],d=vertices[92],e=vertices[93];
            point(a,-9,0,0);point(b,-20,-7,0);point(d,-15,0,0);point(e,-20,7,0);
            poly(c,tint(col,.87),a[0],a[1],b[0],b[1],d[0],d[1],e[0],e[1]);
            point(a,2,-5,0);point(b,-5,-10,0);point(d,-8,-2,0);
            poly(c,tint(col,.78),a[0],a[1],b[0],b[1],d[0],d[1]);
            for(int i=0;i<=8;i++){
                double v=Math.PI*(i/8.-.5),r=cos(v);
                for(int j=0;j<10;j++){
                    double u=Math.PI*j/5;
                    point(vertices[i*10+j],12*sin(v),6*r*cos(u)*(1+.20*sin(v)),3.6*r*sin(u));
                }
            }
            for(int i=0;i<80;i++){
                int j=i%10, k=i/10;
                double[] face=faces[i];int next=i+(j==9?-9:1);
                face[0]=i;face[1]=next;face[2]=next+10;face[3]=i+10;
                face[4]=vertices[i][2]+vertices[next][2]+vertices[next+10][2]+vertices[i+10][2];
                int pigment=((int)f[4]%3==0&&(k==2||k==5))?0xfffef1cd:col;
                if((int)f[4]%3==1 && (j==2||j==7))pigment=0xff096b95;
                if((int)f[4]%3==2 && k==2) pigment=0xff29466c;
                face[5]=tint(pigment,(.85-.24*cos((j+.5)*Math.PI/5))*(1-.0017*z));
            }
            Arrays.sort(faces,(l,r)->Double.compare(r[4],l[4]));
            for(double[] face:faces){
                path.rewind();
                for(int n=0;n<4;n++){double[] v=vertices[(int)face[n]];if(n==0)path.moveTo((float)v[0],(float)v[1]);else path.lineTo((float)v[0],(float)v[1]);}
                path.close();p.setColor((int)face[5]);p.setStyle(Paint.Style.FILL_AND_STROKE);p.setStrokeWidth(.32f);c.drawPath(path,p);p.setStyle(Paint.Style.FILL);
            }
            double side=cos(yaw)>0?-1:1;
            if(Math.abs(cos(yaw))>.32){
                // The near pectoral fin folds back independently of the tail.
                point(a,3,0,side*3.7);
                point(b,-4,3+1.8*sin(phase+.6),side*(5+1.7*cos(phase)));
                point(d,-1,1,side*3.8);
                poly(c,0xb0ffffff,a[0],a[1],b[0],b[1],d[0],d[1]);
                point(e,4,-3.4,side*2.9);
                oval(c,e[0],e[1],2.4*scale*Math.abs(cos(yaw)),.42*scale,0x9cffffff);
            }
            if(Math.abs(cos(yaw))>.28||sin(yaw)>0){
                point(a,8,-1.3,side*2.8);double q=scale*305/(305+a[2]);
                oval(c,a[0],a[1],1.5*q,1.5*q,0xfffff4cd);oval(c,a[0],a[1],q,q,0xff081a28);oval(c,a[0]+.2*q,a[1]-.35*q,.34*q,.34*q,Color.WHITE);
            }
        }
    }
}