package ai.muse.passport;

import android.content.Context;
import android.graphics.*;
import android.view.View;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Random;

/**
 * 3D firework show over a night waterfront. Every shell lives in world space:
 * sparks are integrated in three dimensions (x right, y up, z away from the
 * camera), bursts are 3D spheres, tilted 3D rings or two-colour shells, and
 * everything is projected through a pinhole camera, so near bursts are larger,
 * brighter and faster across the screen than far ones. The water mirrors them.
 * The board plays a 72-frame 240x152 clip produced by the same engine.
 */
final class FireworksView extends View {
    private final Show show;
    private long last=android.os.SystemClock.uptimeMillis();
    private boolean running=true;

    FireworksView(Context c){
        super(c);
        show=new Show((int)(System.nanoTime()^0x9E3779B9L),false);
        setContentDescription("3D 烟花秀，轻触暂停或继续");
        setOnClickListener(v->toggle());
    }
    void toggle(){
        long now=android.os.SystemClock.uptimeMillis();
        if(!running)last=now;
        running=!running;invalidate();
    }
    @Override protected void onMeasure(int w,int h){
        int width=MeasureSpec.getSize(w);
        setMeasuredDimension(width,resolveSize(Math.round(width*152f/240f),h));
    }
    @Override protected void onDraw(Canvas c){
        super.onDraw(c);
        long now=android.os.SystemClock.uptimeMillis();
        double dt=running?Math.min(.05,(now-last)*.001):0;
        last=now;
        if(running)show.advance(dt);
        c.save();c.scale(getWidth()/240f,getHeight()/152f);
        show.render(c);
        c.restore();
        if(running&&isShown())postInvalidateDelayed(33);
    }
    /** 12 second loop; the simulation starts slightly before zero so frame 0 already has a shell in the air. */
    static byte[][] clip(){
        Show s=new Show(51,true);
        Bitmap b=Bitmap.createBitmap(240,152,Bitmap.Config.ARGB_8888);
        Canvas c=new Canvas(b);
        byte[][] frames=new byte[72][];
        try{
            for(int i=0;i<frames.length;i++){
                double target=i*12.0/frames.length;
                while(s.time+1e-9<target)s.advance(1.0/60);
                s.render(c);
                frames[i]=ClipFrames.reef(b);
                if(frames[i]==null)throw new IllegalStateException("JPEG exceeds frame budget");
            }
            return frames;
        }finally{b.recycle();}
    }

    static final class Show {
        static final float HORIZON=127f, SCALE=88f, CAM=3.1f;
        static final int GOLD=0xFFC24D, AMBER=0xFFA22E, CRIMSON=0xFF5C5C, CYAN=0x66F2FF, MINT=0x86FFB0,
                ROSE=0xFF7FD8, VIOLET=0xC39BFF, IVORY=0xFFF0CC, BLUE=0x7FB8FF;
        static final int[] PALETTE={GOLD,CRIMSON,CYAN,MINT,ROSE,VIOLET,IVORY,AMBER,BLUE};
        static final int[][] PAIRS={{CYAN,ROSE},{GOLD,VIOLET},{MINT,CRIMSON},{BLUE,GOLD}};

        static final class Spark { float x,y,z,vx,vy,vz,age,life,size,drag,grav,twinkle,seed; int rgb; }
        static final class Rocket { float x,y,z,vy,target,trail; int type,rgb,alt; }
        static final class Launch { double at; float x,z,target,vy; int type,rgb,alt; }
        static final Comparator<Spark> FAR_FIRST=(a,b)->Float.compare(b.z,a.z);

        final Random rnd;
        final boolean finite;
        final ArrayList<Spark> sparks=new ArrayList<>();
        final ArrayList<Rocket> rockets=new ArrayList<>();
        final ArrayList<Launch> script=new ArrayList<>();
        int cursor;
        double time,spawnAt;
        final float[][] stars,buildings,windows;
        final Paint brush=new Paint(Paint.ANTI_ALIAS_FLAG);
        final LinearGradient sky,water;

        Show(int seed,boolean finite){
            this.finite=finite;rnd=new Random(seed);
            Random bp=new Random(7);
            stars=new float[58][5];
            for(float[] s:stars){
                s[0]=bp.nextFloat()*240f;
                s[1]=(float)Math.pow(bp.nextFloat(),1.35)*100f;
                s[2]=.35f+bp.nextFloat()*.65f;
                s[3]=.5f+bp.nextFloat()*2.2f;
                s[4]=bp.nextFloat()*(float)(Math.PI*2);
            }
            ArrayList<float[]> bs=new ArrayList<>();
            for(int layer=0;layer<2;layer++){
                int x=-7;
                while(x<246){
                    int w=6+bp.nextInt(layer==0?17:13);
                    int h=layer==0?12+bp.nextInt(22):4+bp.nextInt(12);
                    bs.add(new float[]{x,w,h,layer});
                    x+=w+(bp.nextInt(3)==0?1+bp.nextInt(4):0);
                }
            }
            buildings=bs.toArray(new float[0][]);
            ArrayList<float[]> ws=new ArrayList<>();
            for(float[] b:buildings){
                if(b[3]!=0)continue;
                int n=bp.nextInt(4);
                for(int k=0;k<n;k++)
                    ws.add(new float[]{b[0]+2+bp.nextFloat()*(b[1]-4),
                            HORIZON-b[2]+2+bp.nextFloat()*Math.max(1,b[2]-4)});
            }
            windows=ws.toArray(new float[0][]);
            sky=new LinearGradient(0,0,0,HORIZON,new int[]{0xff02040c,0xff071226,0xff10203c,0xff1b2d4d},
                    new float[]{0f,.42f,.8f,1f},Shader.TileMode.CLAMP);
            water=new LinearGradient(0,HORIZON,0,152,new int[]{0xff0d1b33,0xff06101f,0xff02060e},
                    null,Shader.TileMode.CLAMP);
            // 18 shells through the loop, then a four-colour finale.
            int[] types={0,1,2,3,0,4,2,0,1,3,0,4,2,1,0,3,4,0};
            double t0=finite?-.55:.10,t=t0;
            for(int i=0;i<18;i++){
                Launch l=new Launch();
                l.at=t;
                l.x=(rnd.nextFloat()*2-1)*.82f;
                l.z=(rnd.nextFloat()*2-1)*.5f;
                l.target=.60f+rnd.nextFloat()*.42f;
                l.vy=1.26f+rnd.nextFloat()*.22f;
                l.type=types[i%types.length];
                l.rgb=PALETTE[rnd.nextInt(PALETTE.length)];
                l.alt=contrast(l.rgb);
                script.add(l);
                t+=.46+rnd.nextDouble()*.30;
            }
            double finale=t-.05;
            float[] fx={-.78f,-.28f,.32f,.80f},fz={-.30f,.20f,-.12f,.34f},fy={.96f,1.04f,.92f,1.0f};
            for(int i=0;i<4;i++){
                Launch l=new Launch();
                l.at=finale+i*.05;
                l.x=fx[i];l.z=fz[i];l.target=fy[i];l.vy=1.48f;
                l.type=i==0?3:i==1?4:i==2?2:0;
                l.rgb=PALETTE[(i*2+1)%PALETTE.length];
                l.alt=contrast(l.rgb);
                script.add(l);
            }
            time=t0;
            spawnAt=t+.25;
        }
        private int contrast(int c){
            int alt=PALETTE[rnd.nextInt(PALETTE.length)];
            while(alt==c)alt=PALETTE[rnd.nextInt(PALETTE.length)];
            return alt;
        }
        private Launch randomLaunch(){
            Launch l=new Launch();
            l.at=time;
            l.x=(rnd.nextFloat()*2-1)*.82f;
            l.z=(rnd.nextFloat()*2-1)*.5f;
            l.target=.60f+rnd.nextFloat()*.42f;
            l.vy=1.26f+rnd.nextFloat()*.24f;
            l.type=rnd.nextInt(5);
            l.rgb=PALETTE[rnd.nextInt(PALETTE.length)];
            l.alt=contrast(l.rgb);
            return l;
        }
        private void emit(Launch l){
            Rocket r=new Rocket();
            r.x=l.x;r.z=l.z;r.y=.02f;r.vy=l.vy;r.target=l.target;r.type=l.type;r.rgb=l.rgb;r.alt=l.alt;
            rockets.add(r);
        }
        private void sphere(float[] d){
            float z=rnd.nextFloat()*2-1f;
            float a=rnd.nextFloat()*(float)(Math.PI*2);
            float q=(float)Math.sqrt(Math.max(0,1-z*z));
            d[0]=q*(float)Math.cos(a);d[1]=z;d[2]=q*(float)Math.sin(a);
        }
        private void addSpark(float x,float y,float z,float vx,float vy,float vz,float life,float drag,
                              float grav,float size,int rgb){
            Spark s=new Spark();
            s.x=x;s.y=y;s.z=z;s.vx=vx;s.vy=vy;s.vz=vz;
            s.life=Math.max(.15f,life);s.drag=drag;s.grav=grav;s.size=size;s.rgb=rgb;
            s.twinkle=18f+rnd.nextFloat()*46f;s.seed=rnd.nextFloat();
            sparks.add(s);
        }
        private void burstSpark(Rocket r,float[] d,float v,float drag,float grav,float life,float size,int rgb,float limit){
            addSpark(r.x,r.y,r.z,d[0]*v,d[1]*v,d[2]*v,Math.min(life,limit),drag,grav,size,rgb);
        }
        void advance(double dt){
            time+=dt;
            while(cursor<script.size()&&time>=script.get(cursor).at)emit(script.get(cursor++));
            if(cursor>=script.size()&&!finite&&time>=spawnAt){
                emit(randomLaunch());
                spawnAt=time+.28+rnd.nextDouble()*.55;
            }
            float fdt=(float)dt;
            for(int i=rockets.size()-1;i>=0;i--){
                Rocket r=rockets.get(i);
                r.y+=r.vy*fdt;r.trail+=fdt;
                while(r.trail>=.022f){
                    r.trail-=.022f;
                    addSpark(r.x+(rnd.nextFloat()-.5f)*.02f,r.y-.01f+(rnd.nextFloat()-.5f)*.02f,
                            r.z+(rnd.nextFloat()-.5f)*.02f,
                            (rnd.nextFloat()-.5f)*.10f,-.05f-rnd.nextFloat()*.08f,(rnd.nextFloat()-.5f)*.10f,
                            .22f+rnd.nextFloat()*.16f,2.2f,.05f,.75f+rnd.nextFloat()*.45f,
                            rnd.nextFloat()<.5f?AMBER:0xFFD27A);
                }
                if(r.y>=r.target){rockets.remove(i);explode(r);}
            }
            for(int i=sparks.size()-1;i>=0;i--){
                Spark s=sparks.get(i);
                s.age+=fdt;
                if(s.age>=s.life){sparks.remove(i);continue;}
                float damp=(float)Math.exp(-s.drag*fdt);
                s.vx*=damp;s.vy=(s.vy-s.grav*fdt)*damp;s.vz*=damp;
                s.x+=s.vx*fdt;s.y+=s.vy*fdt;s.z+=s.vz*fdt;
            }
        }
        void explode(Rocket r){
            float limit=finite?(float)(11.82-time):99f;
            float[] d=new float[3];
            switch(r.type){
            case 0:{ // peony: one colour sphere with ivory sparkles
                int n=70+rnd.nextInt(24);
                for(int i=0;i<n;i++){
                    sphere(d);
                    burstSpark(r,d,.34f+rnd.nextFloat()*.16f,1.25f,.17f,1.25f+rnd.nextFloat()*.55f,
                            1.05f+rnd.nextFloat()*.5f,(i%8==0)?IVORY:r.rgb,limit);
                }
                break;
            }
            case 1:{ // chrysanthemum: longer golden trails
                int n=56+rnd.nextInt(16);
                for(int i=0;i<n;i++){
                    sphere(d);
                    burstSpark(r,d,.30f+rnd.nextFloat()*.13f,1.10f,.30f,1.65f+rnd.nextFloat()*.5f,
                            1.0f+rnd.nextFloat()*.4f,(i%3==0)?AMBER:GOLD,limit);
                }
                break;
            }
            case 2:{ // 3D ring: disc with a random orientation in world space
                double nx=rnd.nextGaussian(),ny=rnd.nextGaussian()*.85+.22,nz=rnd.nextGaussian()*.6;
                double nn=Math.sqrt(nx*nx+ny*ny+nz*nz);if(nn<1e-6)nn=1;nx/=nn;ny/=nn;nz/=nn;
                double ux,uy,uz;
                if(Math.hypot(nx,ny)>.2){double l=Math.hypot(nx,ny);ux=ny/l;uy=-nx/l;uz=0;}
                else{double l=Math.hypot(nz,nx);ux=-nz/l;uy=0;uz=nx/l;}
                double vx=ny*uz-nz*uy,vy=nz*ux-nx*uz,vz=nx*uy-ny*ux;
                int n=54+rnd.nextInt(10);
                double a0=rnd.nextDouble()*Math.PI*2;
                for(int k=0;k<n;k++){
                    double a=a0+Math.PI*2*k/n;
                    d[0]=(float)(Math.cos(a)*ux+Math.sin(a)*vx+rnd.nextGaussian()*.035);
                    d[1]=(float)(Math.cos(a)*uy+Math.sin(a)*vy+rnd.nextGaussian()*.035);
                    d[2]=(float)(Math.cos(a)*uz+Math.sin(a)*vz+rnd.nextGaussian()*.035);
                    burstSpark(r,d,.42f+rnd.nextFloat()*.06f,1.32f,.12f,1.22f+rnd.nextFloat()*.35f,
                            1.05f+rnd.nextFloat()*.35f,(k%4==0)?IVORY:r.rgb,limit);
                }
                break;
            }
            case 3:{ // double shell: two concentric colours
                int ni=32+rnd.nextInt(8);
                for(int i=0;i<ni;i++){
                    sphere(d);
                    burstSpark(r,d,.16f+rnd.nextFloat()*.08f,1.25f,.16f,1.0f+rnd.nextFloat()*.35f,
                            1.15f+rnd.nextFloat()*.4f,r.alt,limit);
                }
                int no=46+rnd.nextInt(14);
                for(int i=0;i<no;i++){
                    sphere(d);
                    burstSpark(r,d,.30f+rnd.nextFloat()*.14f,1.2f,.18f,1.3f+rnd.nextFloat()*.5f,
                            1.05f+rnd.nextFloat()*.45f,r.rgb,limit);
                }
                break;
            }
            default:{ // willow: drooping gold curtain
                int n=52+rnd.nextInt(16);
                for(int i=0;i<n;i++){
                    sphere(d);
                    d[1]=d[1]*.9f-.16f;
                    burstSpark(r,d,.26f+rnd.nextFloat()*.09f,1.18f,.38f,1.75f+rnd.nextFloat()*.45f,
                            .95f+rnd.nextFloat()*.4f,(i%3==0)?AMBER:(i%3==1?GOLD:0xFFE2A8),limit);
                }
                break;
            }
            }
        }
        void render(Canvas c){
            float t=(float)time;
            brush.setStyle(Paint.Style.FILL);brush.setShader(sky);
            c.drawRect(0,0,240,HORIZON,brush);brush.setShader(null);
            for(float[] s:stars){
                int a=(int)((.45f+.55f*(float)Math.abs(Math.sin(t*s[3]+s[4])))*s[2]*210);
                brush.setColor((a<<24)|0xFFF4E0);
                c.drawCircle(s[0],s[1],.45f+s[2]*.55f,brush);
            }
            brush.setColor(0xFF0B1B33);
            for(float[] b:buildings)if(b[3]==0)c.drawRect(b[0],HORIZON-b[2],b[0]+b[1],HORIZON,brush);
            brush.setColor(0xFFD9A45E);
            for(float[] w:windows)c.drawRect(w[0],w[1],w[0]+1f,w[1]+1.2f,brush);
            brush.setColor(0xFF040A14);
            for(float[] b:buildings)if(b[3]==1)c.drawRect(b[0],HORIZON-b[2],b[0]+b[1],HORIZON,brush);
            brush.setShader(water);
            c.drawRect(0,HORIZON,240,152,brush);brush.setShader(null);
            brush.setColor(0x16A9C8FF);
            for(int i=0;i<16;i++){
                float y=HORIZON+2+i*1.45f,x=(i*67)%230,w=6+((i*13)%12)+2*(float)Math.sin(t*1.3f+i);
                c.drawRect(x,y,x+w,y+.7f,brush);
            }
            for(Spark s:sparks)reflect(c,s,t);
            sparks.sort(FAR_FIRST);
            for(Spark s:sparks)draw(c,s,t);
            for(Rocket r:rockets){
                float p=CAM/(CAM+r.z),sx=120f+r.x*SCALE*p,sy=HORIZON-r.y*SCALE*p;
                brush.setColor(0x40FFD9A0);c.drawCircle(sx,sy,3.4f*p,brush);
                brush.setColor(0x80FFE3B8);c.drawCircle(sx,sy,1.9f*p,brush);
                brush.setColor(0xFFFFF1D6);c.drawCircle(sx,sy,1.1f*p,brush);
            }
        }
        private void reflect(Canvas c,Spark s,float t){
            float p=CAM/(CAM+s.z),sy=HORIZON-s.y*SCALE*p;
            if(sy>=HORIZON-.5f)return;
            float ry=HORIZON+(HORIZON-sy)*.22f;
            if(ry>151)return;
            float k=s.age/s.life,fade=k<.10f?k/.10f:(float)Math.pow(1-(k-.10f)/.90f,1.6f);
            int al=(int)(255*fade*.20f*(.42f+.58f*Math.min(1f,p*p)));
            if(al<3)return;
            float wob=(float)Math.sin(t*2.6f+sy*.23f)*1.1f;
            brush.setColor((al<<24)|s.rgb);
            c.drawCircle(120f+s.x*SCALE*p+wob,ry,Math.max(.5f,s.size*p*.95f),brush);
        }
        private void draw(Canvas c,Spark s,float t){
            float p=CAM/(CAM+s.z),sx=120f+s.x*SCALE*p,sy=HORIZON-s.y*SCALE*p;
            if(sx<-6||sx>246||sy<-6||sy>HORIZON+2)return;
            float k=s.age/s.life,fade=k<.10f?k/.10f:(float)Math.pow(1-(k-.10f)/.90f,1.45f);
            boolean crackle=s.seed>.84f;
            float tw=crackle?.30f+.70f*(float)Math.abs(Math.sin(t*s.twinkle+s.seed*19.7f))
                    :.74f+.26f*(float)Math.sin(t*s.twinkle+s.seed*19.7f);
            float dim=.42f+.58f*Math.min(1f,p*p);
            int al=(int)(255*fade*tw*dim);
            if(al<3)return;
            float r=s.size*p*(.62f+.38f*(1-k));
            if(r<.35f)r=.35f;
            brush.setColor((Math.min(255,(int)(al*.14f))<<24)|s.rgb);c.drawCircle(sx,sy,r*2.7f,brush);
            brush.setColor((Math.min(255,(int)(al*.34f))<<24)|s.rgb);c.drawCircle(sx,sy,r*1.55f,brush);
            brush.setColor((al<<24)|s.rgb);c.drawCircle(sx,sy,r,brush);
            if(r>1.05f){brush.setColor(((int)(al*.72f)<<24)|0xFFF3DC);c.drawCircle(sx,sy,r*.45f,brush);}
        }
    }
}
