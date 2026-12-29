package ai.muse.passport;
import java.util.Arrays;

/** Streaming mono resampler to 16 kHz. The low-pass keeps treble from folding into speech. */
public final class MonoResampler {
    private static final int OUT=16000,PHASES=128,LOBES=8;
    private final double step;
    private final int half;
    private final float[][] taps;
    private float[] held;
    private double position;   // of the next output sample, within held
    private long in,out;

    public MonoResampler(int rate) {
        if(rate<4000 || rate>384000)throw new IllegalArgumentException("sample rate");
        step=(double)rate/OUT;half=(int)Math.ceil(LOBES*Math.max(1,step));
        held=new float[half];position=half;   // silence before the first sample
        taps=new float[PHASES+1][2*half];
        double cutoff=Math.min(1,1/step)*.94;
        for(int phase=0;phase<=PHASES;phase++) {
            double sum=0;
            for(int i=0;i<2*half;i++) {
                double x=i-half+1-(double)phase/PHASES,angle=Math.PI*x*cutoff;
                double window=Math.abs(x)>=half?0:.5+.5*Math.cos(Math.PI*x/half);
                sum+=taps[phase][i]=(float)((x==0?1:Math.sin(angle)/angle)*window);
            }
            for(int i=0;i<2*half;i++)taps[phase][i]/=(float)sum;
        }
    }
    public short[] feed(float[] samples) {in+=samples.length;return convert(samples,Long.MAX_VALUE);}
    public short[] finish() {return convert(new float[half+1],(long)Math.ceil(in/step));}
    private short[] convert(float[] samples,long total) {
        float[] all=Arrays.copyOf(held,held.length+samples.length);System.arraycopy(samples,0,all,held.length,samples.length);
        short[] result=new short[(int)(all.length/step)+2];int count=0;
        while((int)position+half<all.length && out<total) {
            int at=(int)position;float[] tap=taps[(int)Math.round((position-at)*PHASES)];float sum=0;
            for(int i=0;i<tap.length;i++)sum+=all[at-half+1+i]*tap[i];
            result[count++]=(short)Math.max(-32768,Math.min(32767,Math.round(sum*32768)));
            position+=step;out++;
        }
        int drop=Math.max(0,Math.min(all.length,(int)position-half+1));
        held=Arrays.copyOfRange(all,drop,all.length);position-=drop;
        return Arrays.copyOf(result,count);
    }
}
