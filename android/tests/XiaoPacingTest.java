package ai.muse.passport;

public final class XiaoPacingTest {
    public static void main(String[] args) {
        long[] bytes = {0,120,2047,2048,8191,8192,60000};
        int[] delays = {6,6,6,18,18,60,60};
        for (int i=0; i<bytes.length; ++i)
            if (XiaoPacing.delayMs(bytes[i]) != delays[i]) throw new AssertionError(bytes[i]);
        for (int seconds : new int[]{1,4,10,15,30}) {
            int n = seconds * 16000;
            int oldMs = n / 960 * 18;
            int newMs = (n - 1) / 960 * XiaoPacing.delayMs(120);
            if (newMs >= oldMs) throw new AssertionError(seconds);
            System.out.println(seconds + "s fixed waits: " + oldMs + " -> " + newMs + " ms");
        }
    }
}
