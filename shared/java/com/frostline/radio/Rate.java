package com.frostline.radio;

/** Changes the sample rate by a whole number, without letting high sounds fold back as whistles. */
final class Rate {
    private final int step;
    private final boolean up;
    private final float[] taps, line;
    private int at;

    private Rate(int step, boolean up) {
        this.step = step;
        this.up = up;
        int n = step * 16 + 1;
        taps = new float[n];
        double sum = 0;
        for (int i = 0; i < n; i++) {
            double m = i - (n - 1) / 2.0, fc = 0.46 / step;
            double v = (m == 0 ? 2 * fc : Math.sin(2 * Math.PI * fc * m) / (Math.PI * m)) * (0.54 - 0.46 * Math.cos(2 * Math.PI * i / (n - 1)));
            taps[i] = (float) v;
            sum += v;
        }
        for (int i = 0; i < n; i++) taps[i] *= (up ? step : 1) / sum;
        line = new float[n];
    }
    static Rate down(int step) { return new Rate(step, false); }
    static Rate up(int step) { return new Rate(step, true); }

    /** @return samples written to out, from index o */
    int run(short[] in, int off, int n, short[] out, int o) {
        int from = o;
        for (int i = 0; i < n; i++) {
            if (up) {
                for (int k = 0; k < step; k++) { push(k == 0 ? in[off + i] : 0); out[o++] = sum(); }
            } else {
                push(in[off + i]);
                if (i % step == step - 1) out[o++] = sum();
            }
        }
        return o - from;
    }
    private void push(float v) { line[at] = v; if (++at == line.length) at = 0; }
    private short sum() {
        float y = 0;
        int j = at;
        for (float t : taps) { y += t * line[j]; if (++j == line.length) j = 0; }
        return (short) Math.max(-32768, Math.min(32767, Math.round(y)));
    }
}
