package com.EyeOfHarmonyBuffer.sim.ocean.staticcore;

/**
 * 冰内卤水盐的物理分子扩散（N 层，守恒）；不含相变/重力排水/卤水对流。
 *
 * <p>用同一冰内状态：卤水质量分数 φ=S_bulk/S_brine(T)，卤水体积分数
 * φ_v=φ·ρ_ice/ρ_brine；层间盐通量 = D_s·φ_v·d(S_brine/1000)/dx·area。
 * D_s 是 Royal Society 1923 表 NaCl 0°C 测量值；不是拟合/调参。
 * 目前只做层间扩散（总盐严格守恒），不做边界/卤水对流/重力 drainage。
 */
public final class BulkIceSaltTransport {

    private BulkIceSaltTransport() {}

    /** 就地扩散盐；返回总盐变化量 kg/m²（应≈0）。 */
    public static double diffuse(BulkIceState state, double dt) {
        int n = state.nIceLayers;
        if (state == null || n < 2 || !(dt > 0.0) || !(state.areaFraction > 0.0)) return 0.0;
        for (int k = 0; k < n; k++) {
            if (!(state.layerVolumeM[k] > 0.0)) return 0.0;
        }
        double area = state.areaFraction;
        double[] h = new double[n], phi = new double[n], cBrine = new double[n];
        double[] delta = new double[n];
        for (int k = 0; k < n; k++) {
            h[k] = state.layerVolumeM[k] / area;
            double s = state.layerSalinityPsu(k);
            double t = state.layerTemperatureK(k);
            phi[k] = BulkIceThermo.brineFraction(s, t);
            if (phi[k] > 1.0e-12) cBrine[k] = (s / 1000.0) / phi[k];
        }
        for (int k = 0; k < n - 1; k++) {
            if (phi[k] <= 1.0e-12 || phi[k + 1] <= 1.0e-12) continue;
            double dist = 0.5 * (h[k] + h[k + 1]);
            if (!(dist > 0.0)) continue;
            double phiV = 0.5 * (phi[k] + phi[k + 1]) * OceanConstants.RHO_ICE / OceanConstants.RHO_REF;
            double flux = -OceanConstants.D_SALT_BRINE * phiV
                    * (cBrine[k + 1] - cBrine[k]) / dist * area;
            delta[k] -= flux * dt;
            delta[k + 1] += flux * dt;
        }
        double before = state.totalIceSaltKgM2();
        for (int k = 0; k < n; k++) {
            state.layerSaltKgM2[k] = Math.max(0.0, state.layerSaltKgM2[k] + delta[k]);
        }
        return state.totalIceSaltKgM2() - before;
    }
}
