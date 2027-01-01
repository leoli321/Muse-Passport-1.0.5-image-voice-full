package ai.muse.passport;

/** IMA ADPCM, 4 bits per sample, matching esp32/components/muse/muse_adpcm.c. */
final class AdpcmEncoder {
    static final int SAMPLES = 400; /* 50 ms at 8 kHz */
    static final int BYTES = SAMPLES / 2;
    private static final int[] STEPS = {
            7, 8, 9, 10, 11, 12, 13, 14, 16, 17, 19, 21, 23, 25, 28, 31, 34, 37, 41, 45, 50, 55, 60, 66,
            73, 80, 88, 97, 107, 118, 130, 143, 157, 173, 190, 209, 230, 253, 279, 307, 337, 371, 408,
            449, 494, 544, 598, 658, 724, 796, 876, 963, 1060, 1166, 1282, 1411, 1552, 1707, 1878, 2066,
            2272, 2499, 2749, 3024, 3327, 3660, 4026, 4428, 4871, 5358, 5894, 6484, 7132, 7845, 8630,
            9493, 10442, 11487, 12635, 13899, 15289, 16818, 18500, 20350, 22385, 24623, 27086, 29794,
            32767
    };
    private static final int[] INDEX_STEP = { -1, -1, -1, -1, 2, 4, 6, 8 };
    private int pred, index;

    byte[] packet(short[] pcm) {
        if (pcm.length != SAMPLES) throw new IllegalArgumentException("ADPCM frame length");
        byte[] out = new byte[BYTES];
        for (int i = 0; i < pcm.length; i += 2) {
            int lo = encode(pcm[i]);
            int hi = encode(pcm[i + 1]);
            out[i / 2] = (byte) (lo | (hi << 4));
        }
        return out;
    }

    private int encode(short sample) {
        int diff = (int) sample - pred;
        int code = 0;
        if (diff < 0) { code = 8; diff = -diff; }
        int st = STEPS[index];
        if (diff >= st) { code |= 4; diff -= st; }
        if (diff >= (st >> 1)) { code |= 2; diff -= st >> 1; }
        if (diff >= (st >> 2)) { code |= 1; }
        int d = st >> 3;
        if ((code & 4) != 0) d += st;
        if ((code & 2) != 0) d += st >> 1;
        if ((code & 1) != 0) d += st >> 2;
        int next = pred + (((code & 8) != 0) ? -d : d);
        pred = Math.max(-32768, Math.min(32767, next));
        int idx = index + INDEX_STEP[code & 7];
        index = Math.max(0, Math.min(88, idx));
        return code;
    }
}
