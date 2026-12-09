package com.local.absvolume;

/** Варианты шкалы ползунка для сравнения. */
final class Curves {
    private Curves() { }

    /** Логарифмическая: больше хода в тихой части, плавно сжимает громкую. */
    static ThickSlider.Curve log(final float k) {
        final double b = Math.pow(10, k) - 1;
        return new ThickSlider.Curve() {
            public float toLevel(float x) { return (float) ((Math.pow(10, k * x) - 1) / b); }
            public float toPos(float p) { return (float) (Math.log10(1 + p * b) / k); }
        };
    }

    /** Кусочно-линейная по опорным точкам (pos, level). */
    static ThickSlider.Curve piecewise(final float[] pos, final float[] lvl) {
        return new ThickSlider.Curve() {
            public float toLevel(float x) { return interp(x, pos, lvl); }
            public float toPos(float p) { return interp(p, lvl, pos); }
        };
    }

    /**
     * «Лупа»: плавно растянутый участок вокруг center. Плотность хода
     * 1 + gain·exp(−((p−center)/width)²) — без изломов, как у кусочной.
     */
    static ThickSlider.Curve lens(float center, float width, float gain) {
        final int n = 1000;
        final float[] lv = new float[n + 1];
        final float[] ps = new float[n + 1];
        double acc = 0;
        for (int i = 0; i <= n; i++) {
            float p = (float) i / n;
            lv[i] = p;
            if (i > 0) {
                double pm = (i - 0.5) / n;
                double z = (pm - center) / width;
                acc += (1 + gain * Math.exp(-z * z)) / n;
            }
            ps[i] = (float) acc;
        }
        for (int i = 0; i <= n; i++) ps[i] /= (float) acc;
        return piecewise(ps, lv);
    }

    static float interp(float x, float[] xs, float[] ys) {
        if (x <= xs[0]) return ys[0];
        int last = xs.length - 1;
        if (x >= xs[last]) return ys[last];
        int lo = 0, hi = last;
        while (hi - lo > 1) {
            int mid = (lo + hi) >>> 1;
            if (xs[mid] <= x) lo = mid; else hi = mid;
        }
        float t = (x - xs[lo]) / (xs[hi] - xs[lo]);
        return ys[lo] + t * (ys[hi] - ys[lo]);
    }
}
