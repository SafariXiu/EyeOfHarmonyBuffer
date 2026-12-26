package com.EyeOfHarmonyBuffer.sim.ocean.staticcore;

import com.EyeOfHarmonyBuffer.sim.ocean.SeaSurfaceForcing;

/**
 * 新冰/雪/融水状态的守恒水平平流输运（ITD 各档位独立，一阶迎风有限体积）。
 *
 * <p>与 {@code AdvectionDiffusionSolver.transportIce} 同一速度场口径（surface uF/vF，
 * 网格速度面上取平均、y 墙/干格无通量、x 周期用 OceanGrid.eastOf/westOf），
 * 同一 CFL 子步数规则（maxCfl/0.5，上限 MAX_ICE_SUBSTEPS，不做调参）。
 * 输运的广延量：areaFraction、各冰层体积/内能/盐、雪体积/内能、融水体积/内能；
 * 同一步长内所有场用同一迎风通量，故层温度/盐度在均匀初值下被保持，且总量守恒。
 *
 * <p>不在此处做脊化/面积闭合/岸线清理（由 ITD/transportIce 的几何规则负责）；
 * 本类是给新状态接入输运的可复用算子，先于 P28 切换独立验证。
 */
public final class BulkIceTransport {

    private BulkIceTransport() {}

    /**
     * 对 st.itd 的全部档位新状态做一次 dt 的水平平流（就地更新）。
     * 未启用新状态或 dt<=0 时直接返回；返回本次使用的子步数。
     */
    public static int transportThermo(OceanState st, double dt) {
        return transportThermo(st, null, 0.0, dt);
    }

    /** 与旧 transportIce 同一速度场（uF/vF + 冰漂移/EVP 增量；x 周期、y 墙/干格无通量）的同口径版本。 */
    public static int transportThermo(OceanState st, SeaSurfaceForcing f, double theta, double dt) {
        if (st == null || st.itd == null || !st.itd.hasThermoState() || !(dt > 0.0)) return 0;
        OceanGrid g = st.grid;
        int nx = g.nx, ny = g.ny, n2 = nx * ny;
        if (nx < 1 || ny < 3) return 0;
        if (AdvectionDiffusionSolver.ICE_OPEN_X || AdvectionDiffusionSolver.ICE_TRANSPORT_REMAP_ON) {
            throw new IllegalStateException("BulkIceTransport: open-x/remap 旧输运口径尚未接入新状态");
        }
        double[] du = new double[n2];
        double[] dv = new double[n2];
        double maxCfl = 0.0;
        for (int j = 1; j < ny - 1; j++) {
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int js = j * nx + i;
                int q = st.idx(i, j, 0);
                if (AdvectionDiffusionSolver.ICE_EVP_ON) {
                    if (st.iceFraction[js] > 1.0e-3) {
                        du[js] = st.iceU[js] - st.uF[q];
                        dv[js] = st.iceV[js] - st.vF[q];
                    }
                } else if (AdvectionDiffusionSolver.ICE_WIND_DRIFT_ON && f != null) {
                    double wu = f.windU((int) Math.round(g.xOf(i)),
                            (int) Math.round(g.zOf(j)), theta);
                    double wv = f.windV((int) Math.round(g.xOf(i)),
                            (int) Math.round(g.zOf(j)), theta);
                    double turn = Math.toRadians(AdvectionDiffusionSolver.ICE_WIND_TURN_DEG)
                            * -Math.signum(g.latAt(j));
                    double c = Math.cos(turn), s = Math.sin(turn);
                    du[js] = AdvectionDiffusionSolver.ICE_WIND_DRIFT_FACTOR * (c * wu - s * wv);
                    dv[js] = AdvectionDiffusionSolver.ICE_WIND_DRIFT_FACTOR * (s * wu + c * wv);
                }
                maxCfl = Math.max(maxCfl, Math.abs(st.uF[q] + du[js]) * dt / g.dx);
                maxCfl = Math.max(maxCfl, Math.abs(st.vF[q] + dv[js]) * dt / g.dy);
            }
        }
        double nSubD = Math.ceil(maxCfl / 0.5);
        if (!(nSubD <= AdvectionDiffusionSolver.MAX_ICE_SUBSTEPS)) {
            throw new IllegalStateException("BulkIceTransport: ICE_CFL_TOO_LARGE maxCfl=" + maxCfl);
        }
        int nSub = Math.max(1, (int) nSubD);
        double dts = dt / nSub;
        for (int c = 0; c < IceThicknessDistribution.NCAT; c++) {
            transportCategory(st, c, dts, nSub, du, dv);
        }
        return nSub;
    }


    private static void transportCategory(OceanState st, int c, double dts, int nSub,
                                          double[] du, double[] dv) {
        OceanGrid g = st.grid;
        int nx = g.nx, ny = g.ny, n2 = nx * ny;
        IceThicknessDistribution itd = st.itd;
        int nIce = itd.thermoState(c, 0).nIceLayers;
        int nF = 5 + 3 * nIce; // area,snowV,snowE,mwV,mwE + per-layer V,E,S
        double[][] f = new double[nF][n2];
        for (int js = 0; js < n2; js++) {
            BulkIceState s = itd.thermoState(c, js);
            f[0][js] = s.areaFraction;
            f[1][js] = s.snowVolumeM;
            f[2][js] = s.snowEnergyJm2;
            f[3][js] = s.meltWaterVolumeM;
            f[4][js] = s.meltWaterEnergyJm2;
            for (int k = 0; k < nIce; k++) {
                f[5 + 3 * k][js] = s.layerVolumeM[k];
                f[5 + 3 * k + 1][js] = s.layerEnergyJm2[k];
                f[5 + 3 * k + 2][js] = s.layerSaltKgM2[k];
            }
        }
        for (int sub = 0; sub < nSub; sub++) {
            double[][] nxt = new double[nF][n2];
            for (int j = 1; j < ny - 1; j++) {
                for (int i = 0; i < nx; i++) {
                    if (!g.isWet(i, j)) continue;
                    int iE = g.eastOf(i), iW = g.westOf(i);
                    int js = j * nx + i;
                    int jsE = j * nx + iE, jsW = j * nx + iW;
                    int jsN = (j + 1 < ny) ? (j + 1) * nx + i : js;
                    int jsS = (j - 1 >= 0) ? (j - 1) * nx + i : js;
                    int q = st.idx(i, j, 0);
                    double uE = st.uF[q] + 0.5 * (du[js] + du[jsE]);
                    double uW = st.uF[st.idx(iW, j, 0)] + 0.5 * (du[jsW] + du[js]);
                    double vN = (j + 1 < ny - 1) ? st.vF[q] + 0.5 * (dv[js] + dv[jsN]) : 0.0;
                    double vS = (j - 1 > 0) ? st.vF[st.idx(i, j - 1, 0)] + 0.5 * (dv[jsS] + dv[js]) : 0.0;
                    if (!g.isWet(iE, j)) uE = 0.0;
                    if (!g.isWet(iW, j)) uW = 0.0;
                    if (!g.isWet(i, j + 1)) vN = 0.0;
                    if (!g.isWet(i, j - 1)) vS = 0.0;
                    for (int m = 0; m < nF; m++) {
                        double[] a = f[m];
                        double FC = a[js];
                        double Fe = uE > 0 ? FC * uE : a[jsE] * uE;
                        double Fw = uW > 0 ? a[jsW] * uW : FC * uW;
                        double Fn = vN > 0 ? FC * vN : a[jsN] * vN;
                        double Fs = vS > 0 ? a[jsS] * vS : FC * vS;
                        double val = FC - dts / g.dx * (Fe - Fw) - dts / g.dy * (Fn - Fs);
                        // Snow, surface liquid and ice enthalpy are signed relative to 0 C water.
                        boolean energy = m == 2 || m == 4 || (m >= 6 && (m - 6) % 3 == 0);
                        if (!energy && val < 0.0 && val > -1.0e-12) val = 0.0;
                        nxt[m][js] = val;
                    }
                }
            }
            f = nxt;
        }
        for (int js = 0; js < n2; js++) {
            BulkIceState s = itd.thermoState(c, js);
            s.areaFraction = Math.max(0.0, f[0][js]);
            s.snowVolumeM = Math.max(0.0, f[1][js]);
            s.snowEnergyJm2 = f[2][js];
            s.meltWaterVolumeM = Math.max(0.0, f[3][js]);
            s.meltWaterEnergyJm2 = f[4][js];
            for (int k = 0; k < nIce; k++) {
                s.layerVolumeM[k] = Math.max(0.0, f[5 + 3 * k][js]);
                s.layerEnergyJm2[k] = f[5 + 3 * k + 1][js];
                s.layerSaltKgM2[k] = Math.max(0.0, f[5 + 3 * k + 2][js]);
            }
        }
    }
}
