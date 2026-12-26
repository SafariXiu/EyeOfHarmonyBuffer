package com.EyeOfHarmonyBuffer.sim.atmos;

import com.EyeOfHarmonyBuffer.sim.world.WorldContract;

/**
 * 大气柱单柱求解器（P1-2 地基，2026-12-04）。
 *
 * <p>按纬带解**大气柱温度锚 `T_sa`**（近地面空气温度）的稳态收支：
 * <pre>  (ASR_planet - ASR_surface) + lwNet + SH + LH - OLR(T_sa) + C*div(D*grad T_sa) = 0 </pre>
 *
 * <p>★ 语义（2026-12-04 裁决，见 待裁决/435）：`T_sa` 是**整根柱的温度锚** ——
 * {@code VerticalColumn.init(T_sa, ...)} 用它建 {@code t[k] = T_sa - GAMMA*z} 的廓线，
 * 因此 OLR 与下行长波都由**大气自己的温度**给出；海表温度 `ts` 只作地表边界
 * （σTs⁴ 的发射面与湍流通量的下边界）。本类不改这套语义。
 *
 * <p>输送幅度 (b2)：Hadley 质量流 {@code M = 热带盈余/(cp*dTvert)}，胞内
 * {@code v = M/(2*pi*R*cos(phi)*MASS)}；胞外涡动 {@code D = |eddyV| * L_eddy}。
 * 全部量来自本世界，**无新常数、无兜底下限**：
 * <ul>
 *   <li>层结差 {@code dTvert} 直接取廓线自己的（表面 - 200 hPa）—— 曾有一个 10 K 下限，
 *       它会替物理给 Hadley 质量流设上限，已按 2026-12-04 裁决删除；</li>
 *   <li>{@code cos(phi)} 直接取几何值 —— 曾有一个 0.05 下限；Hadley 支只在
 *       {@code |phi| <= phiH}（≈20.6°，cos ≥ 0.93）内求值，那里没有 1/cos 奇点；极区走涡动支。</li>
 * </ul>
 *
 * <p>★ 2026-12-04：输送项改成**球面通量形式**（面通量 = cosφ·D·dT/dφ，div = 面通量差 /(R²cosφ·Δφ²)）。
 * 原式缺球面度规，全球积分不为零（`REP_COLBOOK` 实测 Σ columnNet = **+41.2 W/m²**）；改后全球精确抵消。
 *
 * <p>★ 2026-12-05（A 方案，用户裁决）：本类**已接线**（`AnnualNewton.mapYear` 与 `AirSeaCoupling.buildTatmField`），
 * 且生产改用 {@link #solveCellMean} —— 柱解看见的是**逐格 chv + 含冰反照率**，与海表强迫同一口径。
 */
public final class FtorColumn {

    private FtorColumn() {}

    /** 输入：逐纬 SST、纬度(rad)、chv、albedo。返回逐纬 T_sa（K）。 */
    public static double[] solve(double[] ts, double[] latRad, double[] chv, double[] alb) {
        return solve(ts, latRad, chv, alb, 0.0);
    }

    /** 同上；dec = 太阳赤纬（rad），按季节扫。 */
    public static double[] solve(double[] ts, double[] latRad, double[] chv, double[] alb, double dec) {
        int ny = ts.length;
        double cp = Radiation.CP;
        double R = WorldContract.R_EFF;
        double dphi = Math.PI / ny;
        double phiH = Math.toRadians(HadleyCell.phiHDeg());
        double C = VerticalColumn.MASS_TOTAL * cp;

        // 热带盈余（年平 dec=0） -> Hadley 质量流
        double surplus = 0.0;
        for (int j = 0; j < ny; j++) {
            if (Math.abs(latRad[j]) >= phiH) continue;
            double n = Radiation.asrPlanet(latRad[j], dec, alb[j])
                    - ClimlabEBM.vcolOlr(ts[j], Math.toDegrees(latRad[j]));
            surplus += n * 2.0 * Math.PI * R * R * Math.cos(latRad[j]) * dphi;
        }
        VerticalColumn vc = new VerticalColumn();
        int jt = ny / 2;
        vc.init(ts[jt], PrecipField.qAir(ts[jt]), 1.0, 0.0);
        double tSfcCol = 0.0;
        int kTrop = 0;
        double bestDp = 1e300;
        for (int k = 0; k < VerticalColumn.N; k++) {
            tSfcCol = Math.max(tSfcCol, vc.t[k]);
            double d = Math.abs(VerticalColumn.PC[k] - 200.0);
            if (d < bestDp) { bestDp = d; kTrop = k; }
        }
        // 层结差：直接取廓线自己的表面-200hPa 温差（无下限，A0-①）。
        double dTvert = tSfcCol - vc.t[kTrop];
        double M = surplus / (cp * dTvert);

        double[] D = new double[ny];
        double LEddy = R * (Math.PI / 2.0 - phiH);
        for (int j = 0; j < ny; j++) {
            if (Math.abs(latRad[j]) <= phiH) {
                // 几何 cos：Hadley 支只在 |phi| <= phiH 内，cos >= 0.93，无 1/cos 奇点。
                double v = M / (2.0 * Math.PI * R * Math.cos(latRad[j])
                        * VerticalColumn.MASS_TOTAL);
                D[j] = Math.abs(v) * (R * phiH);
            } else {
                D[j] = Math.abs(Atmosphere.eddyWindSpeed10m(latRad[j], 0.0)) * LEddy;
            }
        }

        // ★ 2026-12-04（REP_COLBOOK 实测）：输送必须写成**球面通量形式**，否则全球不守恒
        //   （原式 Σ columnNet = +41.2 W/m²）。面通量 = cos(phi_face)*D_face*dT/dphi，
        //   div = 面通量差 / (R^2 cos(phi) dphi^2)；极点的面余弦 = 0 ⟹ 全球积分精确抵消。
        double[] cosF = new double[ny + 1];
        for (int m = 0; m <= ny; m++) cosF[m] = Math.cos(-Math.PI / 2.0 + m * dphi);
        double[] wDiv = new double[ny];
        for (int j = 0; j < ny; j++) wDiv[j] = C / (R * R * Math.cos(latRad[j]) * dphi * dphi);

        // 隐式三对角 Newton
        double[] tSa = new double[ny];
        for (int j = 0; j < ny; j++) tSa[j] = ts[j] - 8.0;   // 初值（收敛后无关）
        double lastMaxR = -1.0;
        double[] F = new double[ny], dF = new double[ny], b = new double[ny];
        double[] a = new double[ny], c = new double[ny], d = new double[ny];
        for (int iter = 0; iter < 200; iter++) {
            double maxR = 0.0;
            for (int j = 0; j < ny; j++) {
                F[j] = net(j, ts, latRad, chv, alb, tSa, D, cosF, wDiv, tSa[j], dec);
                dF[j] = net(j, ts, latRad, chv, alb, tSa, D, cosF, wDiv, tSa[j] + 0.5, dec)
                        - net(j, ts, latRad, chv, alb, tSa, D, cosF, wDiv, tSa[j] - 0.5, dec);
                maxR = Math.max(maxR, Math.abs(F[j]));
            }
            for (int j = 0; j < ny; j++) {
                double dR = (j < ny - 1) ? D[j + 1] : D[j];
                double dL = (j > 0) ? D[j - 1] : D[j];
                double df1 = cosF[j + 1] * 0.5 * (D[j] + dR) * wDiv[j];
                double df0 = cosF[j] * 0.5 * (D[j] + dL) * wDiv[j];
                b[j] = dF[j] - df1 - df0;
                a[j] = df0;
                c[j] = df1;
                d[j] = -F[j];
            }
            double[] cpx = new double[ny], dpx = new double[ny];
            cpx[0] = c[0] / b[0];
            dpx[0] = d[0] / b[0];
            for (int j = 1; j < ny; j++) {
                double m = b[j] - a[j] * cpx[j - 1];
                cpx[j] = (j < ny - 1) ? c[j] / m : 0.0;
                dpx[j] = (d[j] - a[j] * dpx[j - 1]) / m;
            }
            double[] dx = new double[ny];
            dx[ny - 1] = dpx[ny - 1];
            for (int j = ny - 2; j >= 0; j--) dx[j] = dpx[j] - cpx[j] * dx[j + 1];
            for (int j = 0; j < ny; j++) tSa[j] += dx[j];
            lastMaxR = maxR;
            if (maxR < 1e-3) break;
        }
        LAST_MAXR = lastMaxR;
        return tSa;
    }

    /**
     * ★ 2026-12-05（A 方案，用户裁决）：**逐格表面通量的纬向柱解**。
     *
     * <p>问题（`工作目录/中期/能量账-修账-2026-12-05.md`）：旧的 {@link #solve} 用
     * 「纬向平均 chv + ALB_SEA」解 T_sa，而海表强迫用「逐格 chv + 混合冰反照率」，
     * 代入实际状态后柱净不再为零，全球求和 = ATM（+18.9/−5.7/−30.8 W/m²）。
     *
     * <p>本方法让柱解**看见真实的逐格表面**：每个纬度上解
     * <pre>
     *   F_j(T) = mean_i[ASR_planet - ASR_surface]_ij + lwNet_j(T)
     *          + mean_i[SH_ij(T) + LH_ij(T)] - OLR_j(T) + transport_j(T) = 0
     * </pre>
     * 辐射项（lwNet / OLR）在纬向 T 下只依赖纬度（逐格做的辐射完全相同），所以每步开销与旧解同量级；
     * 逐格部分只有代数（ASR、qSat(ts)、SH/LH）。输送幅度（Hadley/涡动）仍按纬向平均的世界量算。
     *
     * @param ts  逐格地表温度（湿格有效），长度 nx*ny，索引 j*nx+i
     * @param chv 逐格交换系数
     * @param alb 逐格反照率（含冰，与海表强迫同一口径）
     * @param wet 湿格掩膜
     */
    public static double[] solveCellMean(double[] ts, double[] chv, double[] alb, boolean[] wet,
                                         int nx, int ny, double[] latRad, double dec) {
        return solveCellMean(ts, chv, alb, wet, null, nx, ny, latRad, dec);
    }

    /**
     * ★ 2026-12-05（陆面进柱解，用户裁决「物理正确」）：把**陆面**也算进纬向柱收支。
     *
     * <pre>  F_j = [ Σ_海((asrP−asrS)+lwNet+SH+LH) + Σ_陆 asrP_陆 ] / nx − OLR_j + transport_j = 0 </pre>
     *
     * <p>陆面柱净为何就是 `asrP_陆`：陆面**无热容**（皮温是诊断解）⟹ 地表瞬时平衡 `asrS = lwNet+SH+LH`
     * ⟹ 柱净只剩 `asrP − OLR`；OLR 与海面同一根柱（裁决 435，锚 T_sa）。
     * 陆面反照率的皮温由 {@link #landColumnAsrPlanet} 解（含 β，用稳态互补桶）。
     *
     * @param asrPLand 逐格陆面柱净（W/m²，干格有效；湿格填 0）；null ⟹ 纯海洋口径（逐位不变）
     */
    public static double LAST_MAXR = -1.0;

    public static double[] solveCellMean(double[] ts, double[] chv, double[] alb, boolean[] wet, double[] asrPLand,
                                         int nx, int ny, double[] latRad, double dec) {
        double cp = Radiation.CP;
        double R = WorldContract.R_EFF;
        double dphi = Math.PI / ny;
        double phiH = Math.toRadians(HadleyCell.phiHDeg());
        double C = VerticalColumn.MASS_TOTAL * cp;

        int[] nW = new int[ny];
        double[] tsBar = new double[ny], albBar = new double[ny], chvBar = new double[ny];
        double[] sumAsrP = new double[ny], sumAsrS = new double[ny], sumTs4 = new double[ny];
        double[] sumLand = new double[ny];
        double[] qsTs = new double[nx * ny];
        for (int j = 0; j < ny; j++) {
            double sT = 0, sC = 0, sA = 0, sP = 0, sS = 0, s4 = 0, sL = 0;
            int n = 0;
            for (int i = 0; i < nx; i++) {
                int js = j * nx + i;
                if (!wet[js]) {
                    if (asrPLand != null) sL += asrPLand[js];
                    continue;
                }
                double t = ts[js];
                sT += t; sC += chv[js]; sA += alb[js];
                sP += Radiation.asrPlanet(latRad[j], dec, alb[js]);
                sS += Radiation.absSolarSurface(latRad[j], dec, alb[js]);
                s4 += Radiation.SIGMA * t * t * t * t;
                qsTs[js] = PrecipField.qSat(t);
                n++;
            }
            nW[j] = n;
            tsBar[j] = n > 0 ? sT / n : 288.0;
            chvBar[j] = n > 0 ? sC / n : 0.0;
            albBar[j] = n > 0 ? sA / n : Radiation.ALB_SEA;
            sumAsrP[j] = sP; sumAsrS[j] = sS; sumTs4[j] = s4; sumLand[j] = sL;
        }

        // 热带盈余 -> Hadley 质量流。有陆面时按**整带平均**（/nx），否则按湿格平均（旧口径逐位不变）。
        double surplus = 0.0;
        for (int j = 0; j < ny; j++) {
            if (Math.abs(latRad[j]) >= phiH) continue;
            double bandAsrP;
            if (asrPLand == null) {
                if (nW[j] == 0) continue;
                bandAsrP = sumAsrP[j] / nW[j];
            } else {
                bandAsrP = (sumAsrP[j] + sumLand[j]) / nx;
            }
            double nn = bandAsrP - ClimlabEBM.vcolOlr(tsBar[j], Math.toDegrees(latRad[j]));
            surplus += nn * 2.0 * Math.PI * R * R * Math.cos(latRad[j]) * dphi;
        }
        VerticalColumn vc = new VerticalColumn();
        int jt = ny / 2;
        vc.init(tsBar[jt], PrecipField.qAir(tsBar[jt]), 1.0, 0.0);
        double tSfcCol = 0.0;
        int kTrop = 0;
        double bestDp = 1e300;
        for (int k = 0; k < VerticalColumn.N; k++) {
            tSfcCol = Math.max(tSfcCol, vc.t[k]);
            double d = Math.abs(VerticalColumn.PC[k] - 200.0);
            if (d < bestDp) { bestDp = d; kTrop = k; }
        }
        double dTvert = tSfcCol - vc.t[kTrop];
        double M = surplus / (cp * dTvert);
        double[] D = new double[ny];
        double LEddy = R * (Math.PI / 2.0 - phiH);
        for (int j = 0; j < ny; j++) {
            if (Math.abs(latRad[j]) <= phiH) {
                double v = M / (2.0 * Math.PI * R * Math.cos(latRad[j]) * VerticalColumn.MASS_TOTAL);
                D[j] = Math.abs(v) * (R * phiH);
            } else {
                D[j] = Math.abs(Atmosphere.eddyWindSpeed10m(latRad[j], 0.0)) * LEddy;
            }
        }
        double[] cosF = new double[ny + 1];
        for (int m = 0; m <= ny; m++) cosF[m] = Math.cos(-Math.PI / 2.0 + m * dphi);
        double[] wDiv = new double[ny];
        for (int j = 0; j < ny; j++) wDiv[j] = C / (R * R * Math.cos(latRad[j]) * dphi * dphi);

        double[] tSa = new double[ny];
        for (int j = 0; j < ny; j++) tSa[j] = tsBar[j] - 8.0;
        double lastMaxR = -1.0;
        double[] F = new double[ny], dF = new double[ny], b = new double[ny];
        double[] a = new double[ny], c = new double[ny], d = new double[ny];
        for (int iter = 0; iter < 200; iter++) {
            double maxR = 0.0;
            for (int j = 0; j < ny; j++) {
                if (nW[j] == 0 && asrPLand == null) { F[j] = 0.0; dF[j] = 1.0; continue; }
                F[j] = netCell(j, tSa[j], tSa, latRad, D, cosF, wDiv, nx, ny, ts, chv, wet,
                        tsBar, sumAsrP, sumAsrS, sumTs4, sumLand, qsTs, nW);
                dF[j] = netCell(j, tSa[j] + 0.5, tSa, latRad, D, cosF, wDiv, nx, ny, ts, chv, wet,
                        tsBar, sumAsrP, sumAsrS, sumTs4, sumLand, qsTs, nW)
                        - netCell(j, tSa[j] - 0.5, tSa, latRad, D, cosF, wDiv, nx, ny, ts, chv, wet,
                        tsBar, sumAsrP, sumAsrS, sumTs4, sumLand, qsTs, nW);
                maxR = Math.max(maxR, Math.abs(F[j]));
            }
            for (int j = 0; j < ny; j++) {
                double dR = (j < ny - 1) ? D[j + 1] : D[j];
                double dL = (j > 0) ? D[j - 1] : D[j];
                double df1 = cosF[j + 1] * 0.5 * (D[j] + dR) * wDiv[j];
                double df0 = cosF[j] * 0.5 * (D[j] + dL) * wDiv[j];
                b[j] = dF[j] - df1 - df0;
                a[j] = df0;
                c[j] = df1;
                d[j] = -F[j];
            }
            double[] cpx = new double[ny], dpx = new double[ny];
            cpx[0] = c[0] / b[0];
            dpx[0] = d[0] / b[0];
            for (int j = 1; j < ny; j++) {
                double m = b[j] - a[j] * cpx[j - 1];
                cpx[j] = (j < ny - 1) ? c[j] / m : 0.0;
                dpx[j] = (d[j] - a[j] * dpx[j - 1]) / m;
            }
            double[] dx = new double[ny];
            dx[ny - 1] = dpx[ny - 1];
            for (int j = ny - 2; j >= 0; j--) dx[j] = dpx[j] - cpx[j] * dx[j + 1];
            // 2026-12-05：有陆面时 F 的常数项很大，首步 Newton 可能过冲 ⟹ 步长夹到 ±25 K（只影响非收敛初段）。
            for (int j = 0; j < ny; j++) {
                double s = dx[j];
                if (s > 25.0) s = 25.0; else if (s < -25.0) s = -25.0;
                tSa[j] += s;
            }
            lastMaxR = maxR;
            if (maxR < 1e-3) break;
        }
        LAST_MAXR = lastMaxR;
        return tSa;
    }

    /**
     * 陆面柱净 **asrP_陆**（W/m²）：陆面无热容 ⟹ 柱净 = asrPlanet(α_陆(皮温))。
     *
     * <p>皮温由地表能量平衡解（{@link Radiation#skinTempLand(double,double,double,double,double,double)}），
     * β 用**稳态互补桶** {@link Radiation#bucketBeta}（P/E_p，O(1)；不用 SoilMoisture 的 4.4 ms/点自旋）；
     * α 走 {@link Vegetation#landAlbedo} 单一入口（含植被暗化），与 netColumnHeating 同一处。
     *
     * <p>⚠ 已知近似（v1）：解皮温时的空气温度由调用方给（耦合里 = 世界气候 surfaceTemp），
     * 尚未与解出的 T_sa 做不动点迭代；影响只经雪线，量级待测。
     */
    public static double landColumnAsrPlanet(double latRad, double dec, double ta, double qa, double chv,
                                             int x, int z, long seed, int cell, double pMmDay) {
        double ts = ta;
        double beta = 1.0;
        for (int it = 0; it < 2; it++) {
            double alpha = Vegetation.landAlbedo(x, z, seed, cell, ts, latRad, pMmDay);
            double asrS = Radiation.absSolarSurface(latRad, dec, alpha);
            double ep = Radiation.potentialEvapMmDay(ts, qa, chv);
            if (it == 0) beta = Radiation.bucketBeta(pMmDay, ep);
            ts = Radiation.skinTempLand(asrS, ta, qa, chv, beta, Math.toDegrees(latRad));
        }
        double alpha = Vegetation.landAlbedo(x, z, seed, cell, ts, latRad, pMmDay);
        return Radiation.asrPlanet(latRad, dec, alpha);
    }

    /** solveCellMean 的单纬带残差：逐格表面项的超前平均 + 纬向辐射柱 + 输送。 */
    private static double netCell(int j, double ta, double[] tSa,
                                  double[] latRad, double[] D, double[] cosF, double[] wDiv,
                                  int nx, int ny, double[] ts, double[] chv, boolean[] wet,
                                  double[] tsBar, double[] sumAsrP, double[] sumAsrS,
                                  double[] sumTs4, double[] sumLand, double[] qsTs, int[] nW) {
        int n = nW[j];
        double qa = PrecipField.qAir(ta);
        double latDeg = Math.toDegrees(latRad[j]);
        // L↓ 与皮温无关（生产口径）⟹ 用 componentsCore 只算一次代数，不必重建辐射柱
        double lwDown = Radiation.lwDownAt(ta, qa, 1.0, latDeg);
        double sh = 0.0, lh = 0.0;
        for (int i = 0; i < nx; i++) {
            int js = j * nx + i;
            if (!wet[js]) continue;
            double c = chv[js];
            sh += c * Radiation.CP * (ts[js] - ta);
            double dq = qsTs[js] - qa;
            if (dq > 0.0) lh += c * Radiation.LV * dq;
        }
        double olr = ClimlabEBM.vcolOlr(ta, latDeg);
        double f;
        if (sumLand == null) {
            // 纯海洋口径（旧行为，逐位不变）
            double lwNetMean = (n > 0) ? sumTs4[j] / n - lwDown : 0.0;
            f = (sumAsrP[j] - sumAsrS[j]) / n + lwNetMean + sh / n + lh / n - olr;
        } else {
            // 整带口径（海+陆都除以 nx）：陆面柱净 = asrP_陆（地表瞬时平衡）
            double nf = (double) n / nx;
            double lwTerm = (n > 0) ? (sumTs4[j] / n - lwDown) * nf : 0.0;
            f = (sumAsrP[j] - sumAsrS[j]) / nx + lwTerm + sh / nx + lh / nx + sumLand[j] / nx - olr;
        }
        double tR = (j < ny - 1) ? tSa[j + 1] : tSa[j];
        double tL = (j > 0) ? tSa[j - 1] : tSa[j];
        double dR = (j < ny - 1) ? D[j + 1] : D[j];
        double dL = (j > 0) ? D[j - 1] : D[j];
        f += wDiv[j] * (cosF[j + 1] * 0.5 * (D[j] + dR) * (tR - tSa[j])
                      - cosF[j] * 0.5 * (D[j] + dL) * (tSa[j] - tL));
        return f;
    }
    /**
     * ★ 2026-12-04（435）：**单列大气收支（不含输送）** —— 生产与探针的唯一实现。
     *
     * <pre>  (ASR_planet - ASR_surface) + lwNet + SH + LH - OLR(T_sa) </pre>
     *
     * <p>同一根柱：`lwNet`（经 `Radiation.components` 的下行长波）与 `OLR` 都以 `T_sa` 为锚；
     * 海表温度 `sstK` 只作地表边界。Newton 的残差核就是它（加输送项）；探针不得另行重实现（铁律 28）。
     */
    public static double columnNet(double sstK, double taK, double latRad, double chv, double alb, double dec) {
        double asrP = Radiation.asrPlanet(latRad, dec, alb);
        double asrS = Radiation.absSolarSurface(latRad, dec, alb);
        double qa = PrecipField.qAir(taK);
        double[] comp = Radiation.components(sstK, asrS, taK, qa, chv, 1.0, Math.toDegrees(latRad));
        double olr = ClimlabEBM.vcolOlr(taK, Math.toDegrees(latRad));
        return (asrP - asrS) + comp[1] + comp[2] + comp[3] - olr;
    }

    private static double net(int j, double[] ts, double[] latRad, double[] chv, double[] alb,
                              double[] tSa, double[] D, double[] cosF, double[] wDiv, double ta, double dec) {
        double f = columnNet(ts[j], ta, latRad[j], chv[j], alb[j], dec);
        int ny = ts.length;
        double tR = (j < ny - 1) ? tSa[j + 1] : tSa[j];
        double tL = (j > 0) ? tSa[j - 1] : tSa[j];
        double dR = (j < ny - 1) ? D[j + 1] : D[j];
        double dL = (j > 0) ? D[j - 1] : D[j];
        f += wDiv[j] * (cosF[j + 1] * 0.5 * (D[j] + dR) * (tR - tSa[j])
                      - cosF[j] * 0.5 * (D[j] + dL) * (tSa[j] - tL));
        return f;
    }
}