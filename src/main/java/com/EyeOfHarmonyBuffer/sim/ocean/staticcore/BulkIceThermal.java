package com.EyeOfHarmonyBuffer.sim.ocean.staticcore;

import java.util.function.DoubleUnaryOperator;

/**
 * 1 层冰 + 1 层雪的局部稳态热传导残差（无时间项、无相变）。
 *
 * <p>节点在中点：冰温 T_i、雪温 T_s；表面温度 T_sf 由表面能量平衡
 *   F_atm(T_sf) + G_top·(T_top − T_sf) = 0
 * 解出；F_atm 为正进入表面。稳态节点残差为相邻热流向量的和。
 * 这是新热力学核的局部热力残差，不含热容/相变/质量变化；
 * 后续季节储存与相变活动集将接在它上面。
 */
public final class BulkIceThermal {

    private BulkIceThermal() {}

    /** A failed boundary is not a converged internal conduction solution. */
    public static final class SurfaceFailure extends IllegalStateException {
        public final String reason;
        SurfaceFailure(String reason, double temperature, double balance) {
            super("ICE_SURFACE_" + reason + " T=" + temperature + " balanceWm2=" + balance);
            this.reason = reason;
        }
        private SurfaceFailure(SurfaceFailure cause, String context) {
            super(cause.getMessage() + " " + context, cause);
            reason = cause.reason;
        }
        SurfaceFailure at(String context) { return new SurfaceFailure(this, context); }
    }

    private static double finiteBalance(DoubleUnaryOperator balance, double t) {
        double q = balance.applyAsDouble(t);
        if (!Double.isFinite(q)) throw new SurfaceFailure("NONFINITE", t, q);
        return q;
    }

    // Balance is positive into the skin. A positive upper endpoint is melt,
    // not a missing root. A negative lower endpoint is an unbracketed solve.
    static double[] checkedSurface(DoubleUnaryOperator balance, double melt, double tol,
                                   double conductance) {
        double lo = 180.0, hi = melt;
        if (!Double.isFinite(hi) || hi < lo || !(tol > 0) || !Double.isFinite(tol))
            throw new SurfaceFailure("INVALID_DOMAIN", hi, Double.NaN);
        double qHi = finiteBalance(balance, hi);
        if (qHi >= 0) return new double[]{hi, qHi, 0};
        double qLo = finiteBalance(balance, lo);
        if (qLo < 0) throw new SurfaceFailure("UNBRACKETED", lo, qLo);
        if (qLo == 0) return new double[]{lo, 0, 0};
        while (Math.nextUp(lo) < hi) {
            double mid = lo + (hi - lo) * 0.5;
            double q = finiteBalance(balance, mid);
            if (q == 0) return new double[]{mid, 0, 0};
            if (q > 0) { lo = mid; qLo = q; } else { hi = mid; qHi = q; }
        }
        double t = qLo < -qHi ? lo : hi;
        double signed = finiteBalance(balance, t);
        double error = Math.abs(signed);
        if (error > tol) {
            // Diagnostic only: a one-ULP conductive jump can exceed the requested
            // flux accuracy. Never use this scale to accept a larger residual.
            double step = conductance * (hi - lo);
            double jump = qLo - qHi;
            boolean resolution = Double.isFinite(step) && step > tol && Double.isFinite(jump)
                    && Math.abs(jump - step) <= Math.ulp(qLo) + Math.ulp(qHi) + Math.ulp(step);
            throw new SurfaceFailure(resolution ? "TEMPERATURE_RESOLUTION" : "RESIDUAL", t, signed)
                    .at("lo=" + lo + " hi=" + hi + " qLo=" + qLo + " qHi=" + qHi + " conductiveStep=" + step);
        }
        return new double[]{t, 0, error};
    }

    /**
     * 表面温度与融化活动集：返回 {T_sf, q_melt}；q_melt>0 表示在 T_ICE0 处仍有多余能量
     * 进入融化，调用方必须把它用于雪/冰相变（不能丢弃）。T_sf=T_ICE0 即活动。
     */
    public static double[] surfaceStateKAndMeltWm2(double tTopK, double gTopWm2K,
                                                     DoubleUnaryOperator atmFluxWm2) {
        return surfaceStateKAndMeltWm2(tTopK, gTopWm2K, atmFluxWm2, OceanConstants.T_ICE0);
    }

    /**
     * 表面温度与融化活动集，显式给出表面介质的融化温度 tMeltK：
     * 雪/淡水冰用 0°C，含盐海冰用其 bulk 盐度的液相线 FreezingPoint.kelvin(S_bulk)。
     */
    public static double[] surfaceStateKAndMeltWm2(double tTopK, double gTopWm2K,
                                                     DoubleUnaryOperator atmFluxWm2, double tMeltK) {
        double[] skin = checkedSurface(t -> atmFluxWm2.applyAsDouble(t) + gTopWm2K * (tTopK - t),
                tMeltK, 1e-9, gTopWm2K);
        return new double[]{skin[0], skin[1]};
    }

    /** 稳态表面温度；F_atm 正 = 进入表面；T_top 为紧邻表面的节点温度（有雪为雪中点）。 */
    public static double surfaceTemperatureK(double tTopK, double gTopWm2K,
                                             DoubleUnaryOperator atmFluxWm2) {
        return surfaceStateKAndMeltWm2(tTopK, gTopWm2K, atmFluxWm2)[0];
    }

    /**
     * N 层冰 + 1 层雪的稳态热流残差；返回 [r_ice0..r_iceN-1, r_snow]。
     * 无雪时 r_snow=0。节点在中点，层间热阻用半层相加。
     */
    public static double[] steadyResidualN(double[] hIceM, double[] tIceK,
                                           double hSnowM, double tSnowK, double tfK,
                                           DoubleUnaryOperator atmFluxWm2) {
        return steadyResidualN(hIceM, tIceK, hSnowM, tSnowK, tfK, atmFluxWm2, OceanConstants.T_ICE0);
    }

    /** 带显式表面融化温度（含盐冰表面用其液相线）的稳态热流残差；返回 [r_ice.., r_snow]。 */
    public static double[] steadyResidualN(double[] hIceM, double[] tIceK,
                                           double hSnowM, double tSnowK, double tfK,
                                           DoubleUnaryOperator atmFluxWm2, double surfaceMeltK) {
        int n = hIceM.length;
        if (n < 1) throw new IllegalArgumentException("nIceLayers");
        double gTop = topConductanceWm2K(hIceM, hSnowM);
        boolean hasSnow = hSnowM > 1.0e-12;
        double tTop = hasSnow ? tSnowK : tIceK[0];
        double tsf = surfaceStateKAndMeltWm2(tTop, gTop, atmFluxWm2, surfaceMeltK)[0];
        return conductionResidualN(hIceM, tIceK, hSnowM, tSnowK, tfK, tsf);
    }

    /** 底边界为进入冰的通量 qBaseIntoIceWm2 的稳态热流残差；表面仍由表面能量平衡给出 tSf。 */
    public static double[] steadyResidualNFlux(double[] hIceM, double[] tIceK,
                                               double hSnowM, double tSnowK, double qBaseIntoIceWm2,
                                               DoubleUnaryOperator atmFluxWm2, double surfaceMeltK) {
        int n = hIceM.length;
        if (n < 1) throw new IllegalArgumentException("nIceLayers");
        double gTop = topConductanceWm2K(hIceM, hSnowM);
        boolean hasSnow = hSnowM > 1.0e-12;
        double tTop = hasSnow ? tSnowK : tIceK[0];
        double tsf = surfaceStateKAndMeltWm2(tTop, gTop, atmFluxWm2, surfaceMeltK)[0];
        return conductionResidualNFlux(hIceM, tIceK, hSnowM, tSnowK, tsf, qBaseIntoIceWm2);
    }

    /** 顶层介质（雪或冰）到表面的导热系数 gTop [W/m²/K]。 */
    public static double topConductanceWm2K(double[] hIceM, double hSnowM) {
        int n = hIceM.length;
        if (n < 1) throw new IllegalArgumentException("nIceLayers");
        if (hSnowM > 1.0e-12) return 2.0 * OceanConstants.K_SNOW / hSnowM;
        return 2.0 * OceanConstants.K_ICE / Math.max(1.0e-6, hIceM[0]);
    }

    /**
     * 给定表面温度 tSfK 的 N 层冰 + 1 层雪稳态热流残差（无时间项）。
     * 返回 [r_ice0..r_ice_{N-1}, r_snow]；无雪时 r_snow=0。
     */
    public static double[] conductionResidualN(double[] hIceM, double[] tIceK,
                                               double hSnowM, double tSnowK, double tfK,
                                               double tSfK) {
        int n = hIceM.length;
        if (n < 1) throw new IllegalArgumentException("nIceLayers");
        double[] h = new double[n];
        for (int k = 0; k < n; k++) h[k] = Math.max(1.0e-6, hIceM[k]);
        boolean hasSnow = hSnowM > 1.0e-12;
        double hs = Math.max(0.0, hSnowM);
        double gBase = 2.0 * OceanConstants.K_ICE / h[n - 1];
        return conductionResidualNFlux(hIceM, tIceK, hSnowM, tSnowK, tSfK,
                gBase * (tfK - tIceK[n - 1]));
    }

    /**
     * 给定底部进入冰的导热通量 qBaseIntoIceWm2（W/m²，正=从海洋进入冰）的稳态热流残差。
     * 与 {@link #conductionResidualN} 完全相同，只是底边界由 Dirichlet Tf 改为通量边界
     * （BulkIceSurfaceStep 接入海洋底部热通量用）；tSfK 仍为表面温度。
     */
    public static double[] conductionResidualNFlux(double[] hIceM, double[] tIceK,
                                                   double hSnowM, double tSnowK, double tSfK,
                                                   double qBaseIntoIceWm2) {
        int n = hIceM.length;
        if (n < 1) throw new IllegalArgumentException("nIceLayers");
        double[] h = new double[n];
        for (int k = 0; k < n; k++) h[k] = Math.max(1.0e-6, hIceM[k]);
        boolean hasSnow = hSnowM > 1.0e-12;
        double hs = Math.max(0.0, hSnowM);
        double gTop = hasSnow ? 2.0 * OceanConstants.K_SNOW / hs
                : 2.0 * OceanConstants.K_ICE / h[0];
        double gSI = hasSnow ? 1.0 / (hs / (2.0 * OceanConstants.K_SNOW)
                + h[0] / (2.0 * OceanConstants.K_ICE)) : Double.NaN;
        double tsf = tSfK;
        double[] res = new double[n + 1];
        for (int k = 0; k < n; k++) {
            double gUp, tUp;
            if (k == 0) {
                if (hasSnow) { gUp = gSI; tUp = tSnowK; }
                else { gUp = gTop; tUp = tsf; }
            } else {
                gUp = 2.0 * OceanConstants.K_ICE / (h[k - 1] + h[k]);
                tUp = tIceK[k - 1];
            }
            double gDown, tDown;
            if (k == n - 1) { gDown = 0.0; tDown = 0.0; }
            else {
                gDown = 2.0 * OceanConstants.K_ICE / (h[k] + h[k + 1]);
                tDown = tIceK[k + 1];
            }
            res[k] = gUp * (tUp - tIceK[k]) + gDown * (tDown - tIceK[k]);
            if (k == n - 1) res[k] += qBaseIntoIceWm2;
        }
        res[n] = hasSnow ? gTop * (tsf - tSnowK) + gSI * (tIceK[0] - tSnowK) : 0.0;
        return res;
    }

    /** 1 层接口：返回 {r_ice, r_snow}；无雪时 r_snow=0。 */
    public static double[] steadyResidualWm2(double hIceM, double hSnowM,
                                             double tIceK, double tSnowK, double tfK,
                                             DoubleUnaryOperator atmFluxWm2) {
        double[] r = steadyResidualN(new double[]{hIceM}, new double[]{tIceK},
                hSnowM, tSnowK, tfK, atmFluxWm2);
        return new double[]{r[0], hSnowM > 1.0e-12 ? r[1] : 0.0};
    }

    /** 表面融化活动集通量 W/m²；>0 表示存在尚未交给质量/相变模块的融冰能量。 */
    public static double surfaceMeltWm2(double hIceM, double hSnowM,
                                        double tIceK, double tSnowK,
                                        DoubleUnaryOperator atmFluxWm2) {
        double h = Math.max(1.0e-6, hIceM);
        double gBase = 2.0 * OceanConstants.K_ICE / h;
        if (hSnowM > 1.0e-12) {
            double gTop = 2.0 * OceanConstants.K_SNOW / hSnowM;
            return surfaceStateKAndMeltWm2(tSnowK, gTop, atmFluxWm2)[1];
        }
        return surfaceStateKAndMeltWm2(tIceK, gBase, atmFluxWm2)[1];
    }

    /** 诊断用：表面热流量（正进入雪/冰），以及底部进入冰的导热。 */
    public static double[] fluxesWm2(double hIceM, double hSnowM,
                                     double tIceK, double tSnowK, double tfK,
                                     DoubleUnaryOperator atmFluxWm2) {
        double h = Math.max(1.0e-6, hIceM);
        double gBase = 2.0 * OceanConstants.K_ICE / h;
        double qBaseIn = gBase * (tfK - tIceK);
        boolean hasSnow = hSnowM > 1.0e-12;
        double gTop, tNode;
        if (hasSnow) {
            gTop = 2.0 * OceanConstants.K_SNOW / hSnowM;
            tNode = tSnowK;
        } else {
            gTop = gBase;
            tNode = tIceK;
        }
        double tsf = surfaceTemperatureK(tNode, gTop, atmFluxWm2);
        double qTopIn = gTop * (tsf - tNode);
        return new double[]{qTopIn, qBaseIn, tsf};
    }
}
