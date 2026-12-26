package com.EyeOfHarmonyBuffer.sim.ocean.staticcore;

/** Minimal numerical floe-size distribution: area weights only, no Earth floe diameter. */
public final class FloeSizeDistribution {
    public static final int N = 8;
    public final double[] diameter = new double[N];
    public final double[][] area;
    public boolean initialized = false;

    public FloeSizeDistribution(OceanGrid g) {
        double cell = Math.sqrt(Math.max(1.0, g.dx * g.dy));
        for (int k = 0; k < N; k++) diameter[k] = cell * Math.pow(0.5, k);
        area = new double[N][g.nx * g.ny];
    }

    public void initFromState(OceanState st) {
        clear();
        // Maximum-entropy numerical initial condition: equal area across size bins.
        for (int js = 0; js < area[0].length; js++) {
            double a = Math.max(0.0, st.iceFraction[js]);
            for (int k = 0; k < N; k++) area[k][js] = a / N;
        }
        initialized = true;
    }

    public void clear() {
        for (int k = 0; k < N; k++) java.util.Arrays.fill(area[k], 0.0);
        initialized = false;
    }

    public double total(int js) {
        double s = 0.0;
        for (int k = 0; k < N; k++) s += area[k][js];
        return s;
    }

    /** Scale the distribution to the bulk area (new ice/area changes). */
    public void reconcile(OceanState st, int js) {
        double a = Math.max(0.0, st.iceFraction[js]);
        double s = total(js);
        if (a <= 1.0e-12 || s <= 1.0e-12) {
            for (int k = 0; k < N; k++) area[k][js] = 0.0;
            // ★ 2026-12-07（A0-① 物理修复）：新冰（frazil / 初生冰）是**最小的**浮冰，
            //   必须进最小档 N-1。原来写进 area[0]（diameter[0] = cell，**最大**的一档），
            //   等于"新冰一出生就是最大浮冰"，物理方向反了；而且本世界从无冰起步，
            //   initFromState 播的全是 0 ⟹ 全部冰永远滞留在最大档，尺寸分布形同虚设。
            if (a > 0.0) area[N - 1][js] = a;
            return;
        }
        double f = a / s;
        for (int k = 0; k < N; k++) area[k][js] *= f;
    }

    /** Breakup: move a fraction of each bin to the next smaller bin; no area change. */
    public void breakup(int js, double lostArea) {
        double a = total(js);
        if (a <= 1.0e-12 || !(lostArea > 0.0)) return;
        double f = Math.min(1.0, lostArea / a);
        for (int k = 0; k < N - 1; k++) {
            double move = area[k][js] * f;
            area[k][js] -= move;
            area[k + 1][js] += move;
        }
    }

    /** Lateral melt: return the bulk area fraction removed; updates the distribution. */
    public double lateralMelt(int js, double qOpen, double dt) {
        return lateralMelt(js, qOpen, dt, Double.POSITIVE_INFINITY);
    }

    /** Limit the requested retreat before committing any bin changes. */
    double lateralMelt(int js, double qOpen, double dt, double maxLoss) {
        if (!(qOpen > 0.0) || !(dt > 0.0) || !(maxLoss > 0.0)) return 0.0;
        double w = qOpen / (OceanConstants.RHO_ICE * OceanConstants.L_FUSION);
        double scale = 1.0;
        if (Double.isFinite(maxLoss)) {
            double demand = 0.0;
            for (int k = 0; k < N; k++) demand += retreat(js, k, w, dt);
            if (demand > maxLoss) scale = maxLoss / demand;
        }
        double loss = 0.0;
        for (int k = 0; k < N; k++) {
            double d = retreat(js, k, w, dt) * scale;
            if (d == 0.0) continue;
            area[k][js] -= d;
            loss += d;
        }
        return Math.min(loss, maxLoss);
    }

    private double retreat(int js, int k, double w, double dt) {
        double a = area[k][js];
        return a <= 1.0e-12 ? 0.0 : a * Math.min(1.0, (4.0 / diameter[k]) * w * dt);
    }
}
