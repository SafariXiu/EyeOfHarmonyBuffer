package com.EyeOfHarmonyBuffer.sim.ocean.staticcore;

import com.EyeOfHarmonyBuffer.sim.ocean.SeaSurfaceForcing;
import com.EyeOfHarmonyBuffer.sim.atmos.Atmosphere;
import com.EyeOfHarmonyBuffer.sim.ocean.Thermohaline;
import com.EyeOfHarmonyBuffer.sim.ocean.FreezingPoint;
import com.EyeOfHarmonyBuffer.sim.world.WorldContract;

/**
 * F5 稳态平流-扩散 T/S 组件。
 *
 * <p>u*dT/dx + v*dT/dy = KH*del2_h(T) + KV*d2T/dz2；
 * 表面 Dirichlet；底部/陆地零通量；x 周期；上风格式。
 * u/v 来自 BarotropicSolver（w=0）。
 */
public final class AdvectionDiffusionSolver {

    public static final double KH = 1000.0;

    /**
     * ★ 2026-11-03：KH 的 Bryan & Lewis (1979) 剖面（OceanConstants.blKh：1000 + 4000 exp(-z/500)）。
     * 常数 KH=1000 是论文的深层值；表层应为 5000。默认关，A/B 用 NKHBL=1。
     */
    public static boolean KH_BL_ON = false;
    public static double khAt(OceanGrid g, int k) {
        return KH_BL_ON ? OceanConstants.blKh(g.zCenter[k]) : KH;
    }

    /**
     * 混合层有效垂向扩散：H^2/tau，H=50m, tau=30d ⟹ 9.65e-4 m²/s。
     *
     * <p>★★ 2026-11-02 判定性实验（已完成，结论：原先是 KV 误用）：
     * 把混合层值 9.65e-4 用在**所有层**时，温跃层被抹平（hDiag=968.6 m、60% 格点 &gt;500 m、
     * 亚冰点 274、冰盖 835）。改成【分层】——混合层内 {@link #KV}、层下 {@link #KV_DEEP}
     * ——之后：hDiag=390.8 m、&gt;500 m 降到 19.9%、亚冰点 67、冰盖 220、OHT 峰值 0.406→1.231 PW。
     * 全局替换 1e-4（连表层也用）会崩（T 217–2452 K、99.7% 冰盖），所以必须分层。
     */
    public static final double KV = 50.0 * 50.0 / (30.0 * 86400.0);   // 9.65e-4（混合层值；全局替换已实测失败）

    /**
     * 深层垂向扩散：Munk (1966), "Abyssal recipes", Deep-Sea Research 13:707–730，
     * 由深层热收支反演得 K ≈ 1e-4 m²/s。用于【混合层以下】；混合层内仍用 {@link #KV}。
     */
    public static final double KV_DEEP = 1.0e-4;

    /**
     * 分层垂向扩散率：格心在混合层内 → {@link #KV}；以下 → {@link #KV_DEEP}。
     * <p>★ 2026-11-02 判定性实验：混合层用 H²/τ（9.65e-4），深层用 Munk 的 1e-4。
     * 若弱层结是本世界的值，这一刀不应改变 hDiag/亚冰点；若改变，则原先是 KV 误用。
     */
    public static double kvAt(OceanGrid g, OceanState st, int i, int j, int k) {
        return g.zCenter[k] < st.mixedLayerDepth[j * g.nx + i] ? KV : KV_DEEP;
    }

    /**
     * ★ 2026-12-10（S-a，盐守恒）：**通量形式**的垂向扩散散度。
     *
     * <p>旧写法 {@code kv(i,j,k) * (sup + sdn - 2s) / dz^2} 是「格心系数 × 拉普拉斯」；
     * 当 {@code kv} 随 (i,j) 变化时（它经 MLD 变化），它**不守恒**：实测一次年映射
     * 在 2-D 系统上凭空造盐 +8.9（CellBudget 的 S_DIFF 通道）。
     *
     * <p>通量形式把面扩散率取两侧格心的算术平均，面通量只算一次、两侧格点共用
     * ⟹ 逐层望远镜求和，海底/海面零通量，总盐严格守恒，与 kv 如何随 (i,j) 变化无关。
     *
     * <p>水平方向不必改：{@code khAt(g,k)} 只随层变化，格心拉普拉斯在同层内本就守恒。
     */
    /**
     * ★ 2026-12-10（S-a，续）：**通量形式**的水平扩散散度（含 cos-lat 面积权）。
     *
     * <p>旧写法 {@code kh*[(se+sw-2s)/dx^2 + (sn+ss-2s)/dy^2]} 漏了经向面的 cos 因子：
     * 面积权是 {@code cosLat(j)}，格心拉普拉斯按 {\cos} 加权求和不为零 ⟹ 一次年映射残余
     * S_DIFF=+1.07（把垂向改成通量形式后剩下的那一块）。
     *
     * <p>经向面用两侧 cosLat 的算术平均，与 {@code divFlux} 的 cn/cs 口径一致。
     */
    public static double horizontalDiffusionLapFlux(OceanGrid g, OceanState st, int i, int j, int k, double s) {
        return horizontalDiffusionLapFlux(g, st, st.s, i, j, k, s);
    }

    /** ★ 2026-12-14（P28 稳态 S）：邻点值从给定场读取（Krylov 的 x），其余与上面逐字相同。 */
    public static double horizontalDiffusionLapFlux(OceanGrid g, OceanState st, double[] fld,
                                                   int i, int j, int k, double s) {
        double dx = g.dx, dy = g.dy;
        double kh = khAt(g, k);
        double cj = Math.max(1.0e-6, g.cosLat(j));
        double cn = 0.5 * (g.cosLat(j) + g.cosLat(Math.min(g.ny - 1, j + 1)));
        double cs = 0.5 * (g.cosLat(j) + g.cosLat(Math.max(0, j - 1)));
        double sw = g.isWet(g.westOf(i), j, k) ? fld[st.idx(g.westOf(i), j, k)] : s;
        double se = g.isWet(g.eastOf(i), j, k) ? fld[st.idx(g.eastOf(i), j, k)] : s;
        double ss = (j > 0 && g.isWet(i, j - 1, k)) ? fld[st.idx(i, j - 1, k)] : s;
        double sn = (j + 1 < g.ny && g.isWet(i, j + 1, k)) ? fld[st.idx(i, j + 1, k)] : s;
        return kh * ((se - 2.0 * s + sw) / (dx * dx)
                + (cn * (sn - s) - cs * (s - ss)) / (dy * dy * cj));
    }
    public static double verticalDiffusionLapFlux(OceanGrid g, OceanState st, int i, int j, int k, double s) {
        return verticalDiffusionLapFlux(g, st, st.s, i, j, k, s);
    }

    /** ★ 2026-12-14（P28 稳态 S）：邻点值从给定场读取（Krylov 的 x）。 */
    public static double verticalDiffusionLapFlux(OceanGrid g, OceanState st, double[] fld,
                                                 int i, int j, int k, double s) {
        int wl = g.wetLayers[g.idx(i, j)];
        double sup = (k > 0) ? fld[st.idx(i, j, k - 1)] : s;
        double sdn = (k + 1 < wl) ? fld[st.idx(i, j, k + 1)] : s;
        double kvC = kvAt(g, st, i, j, k);
        double fT = 0.0;
        if (k > 0) {
            double dzF = 0.5 * (g.dz[k - 1] + g.dz[k]);
            fT = 0.5 * (kvC + kvAt(g, st, i, j, k - 1)) * (sup - s) / dzF;
        }
        double fB = 0.0;
        if (k + 1 < wl) {
            double dzF = 0.5 * (g.dz[k] + g.dz[k + 1]);
            fB = 0.5 * (kvC + kvAt(g, st, i, j, k + 1)) * (s - sdn) / dzF;
        }
        return (fT - fB) / g.dz[k];
    }
    public static final double SW_R = 0.58, SW_Z1 = 0.35, SW_Z2 = 23.0;
    public static double qswLayer(double qsw0, double[] dz, int k) {
        double zt = 0.0;
        for (int i = 0; i < k; i++) zt += dz[i];
        double zb = zt + dz[k];
        double ft = SW_R * Math.exp(-zt / SW_Z1) + (1 - SW_R) * Math.exp(-zt / SW_Z2);
        double fb = SW_R * Math.exp(-zb / SW_Z1) + (1 - SW_R) * Math.exp(-zb / SW_Z2);
        return qsw0 * (ft - fb);
    }
    /**
     * 穿透短波的稳态源项 [K/s]：k&gt;=1 的每层吸收 qswLayer/(rho*Cp*dz)。
     * k=0 的那一份留在表面通量里（Q_net - qsw0 + qswLayer(0)），不重复计入。
     * <p>★ 2026-11-02：季节循环下必须用源项而不是"每季 += dt*Qsw"——后者每季只加不减，
     * 12 个月会把次表层热成 367 K（实测）。
     */
    public static double[] shortwaveSource(OceanGrid g, OceanState st, SeaSurfaceForcing f, double theta) {
        int nx = g.nx, ny = g.ny, nz = g.nz;
        double[] src = new double[nx * ny * nz];
        for (int j = 1; j < ny - 1; j++)
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                double qsw0 = f.shortwaveWm2((int) Math.round(g.xOf(i)),
                        (int) Math.round(g.zOf(j)), theta, st.t[st.idx(i, j, 0)]);
                int js = j * nx + i;
                // Ice/snow absorption is evaluated separately. Only the open-water beam
                // enters this attenuation law; radiation below the seabed is not a water source.
                double swOpen = openWaterFraction(st, js);
                for (int k = 1; k < g.wetLayers[js]; k++)
                    src[st.idx(i, j, k)] = swOpen * qswLayer(qsw0, g.dz, k)
                            / (RHO0 * CP_SEA * g.dz[k]);
            }
        return src;
    }

    public static double probeIceSurfaceFlux(java.util.function.DoubleUnaryOperator air, double tf, double h) {
        SeaSurfaceForcing forcing = new SeaSurfaceForcing() {
            public double windStressX(int x, int z, double a) { return 0; }
            public double windStressZ(int x, int z, double a) { return 0; }
            public double freshwaterFluxKgM2S(int x, int z, double a, double t) { return 0; }
            public double netHeatFluxWm2(int x, int z, double a, double t) { return air.applyAsDouble(t); }
        };
        return iceSurfaceFlux(forcing, 0, 0, 0, tf, h, 1, 0, 0);
    }

    /**
     * Semtner (1976) 零层冰面：F_atm(Ts) + (Tf - Ts) / R = q_melt。
     * 返回网格平均通量：正值用于增冰，负值用于融冰。
     * <p>★ 2026-11-02：静态核心此前**没有这一项**——把大气净通量直接当结冰能量，
     * 冰厚不提供绝热 ⟹ 单季可结 100+ m 冰 ⟹ 盐析反馈 ⟹ 雪球。
     * 常数：K_ICE=2.0 W/m/K、rho_i=917、L_f=3.34e5（Semtner 1976，ClimberOcean 已登记）。
     */
    static double iceSurfaceFlux(SeaSurfaceForcing f, double theta, int x, int z,
                                 double tf, double hIce, double aice, double hSnow,
                                 double pondFraction) {
        LAST_ICE_SURFACE_TEMP = Double.NaN;
        LAST_ICE_SURFACE_NET_FLUX = Double.NaN;
        double pond = MELT_POND_CESM_ON
                ? Math.max(0.0, Math.min(1.0, pondFraction)) : 0.0;
        // Snapshot the atmosphere once for the whole scalar solve.
        Object atmSnap = f.atmSnapshot(x, z, theta);
        LAST_ICE_BASE_FLUX = Double.NaN;
        double h = Math.max(0.05, hIce), hs = Math.max(0, hSnow);
        double resistance = h / OceanConstants.K_ICE + hs / OceanConstants.K_SNOW;
        LAST_TSAT_CALLS++;
        double[] skin;
        try {
            skin = BulkIceThermal.checkedSurface(t ->
                    f.netHeatFluxWm2Snap(atmSnap, x, z, theta, t, aice, h, hs, pond)
                    + (tf - t) / resistance, OceanConstants.T_ICE0, 1e-9, 1 / resistance);
        } catch (BulkIceThermal.SurfaceFailure ex) {
            if ("UNBRACKETED".equals(ex.reason)) LAST_TSAT_CLAMP++;
            throw ex.at("zero-layer x=" + x + " z=" + z + " theta=" + theta + " h=" + h + " hs=" + hs);
        }
        double cover = Math.max(0, Math.min(1, aice));
        LAST_ICE_SURFACE_TEMP = skin[0];
        LAST_ICE_BASE_FLUX = (tf - skin[0]) / resistance * cover;
        LAST_ICE_SURFACE_NET_FLUX = skin[1] - (tf - skin[0]) / resistance;
        return skin[1] > 0 ? -skin[1] * cover : LAST_ICE_BASE_FLUX;
    }

    /**
     * ★ 2026-11-09（阶段 2 配套）：平流形式开关。
     *
     * <p>false = 散度形式 {@code div(u f)}；true = 平流形式 {@code div(u f) - f div(u)}。
     * 当投影后仍有散度残差时，散度形式会注入 {@code -f div(u)} 的虚假源。实测（2.5°、
     * 去掉全柱重置后、一季）散度形式把 T 推到 632 K、S 撞 50；平流形式给出
     * T 271-306 K、S 33.6-35.7、深层 4 km 271-272 K。**默认 true**。
     *
     * <p>这不是参数化，而是同一方程在离散层面的另一种写法：速度场不是严格无散时，
     * 平流形式对该残差免疫。等 3D 投影把 max|div| 压到 <1e-9 后，可再 A/B 是否恢复
     * 散度形式以取得严格守恒。
     */
    public static boolean ADVECTIVE_FORM = true;

    // ★ 2026-11-17（海冰 Stage A）：新冰物理开关。默认 false = 旧路径逐位不变。
    /**
     * true 时 iceFraction 是预报面积、iceThickness 是格点体积，h_i=vice/aice。
     *
     * <p>★ <b>2026-11-18（用户裁决）：默认翻为 true</b>，与 {@link #ICE_TRANSPORT_ON} 成对。
     * 证据（`NICEBUDGET`，平底 10/20 年）：无输出项时 `YEAR_ICE` 从 651 涨到 **2073**（10 年 ×3.2，
     * 第 10 年年增仍 +99，**无平衡态**）；打开输运后第 2 年起稳定在 **159–177**（±8 年际数值振荡），
     * 极区 `T_ML` 由 +16.18 降到 **+9.62 W/m²**。
     * ⚠ 这会改全部高纬气候 ⟹ 旧验收基线（本就未重钉）不再可比；回滚 = 两行改回 false。
     */
    public static boolean ICE_STATE_V2 = true;

    /**
     * A-1 (2026-12-02): minimum thickness of NEW FRAZIL ice [m].
     * Source: CICE/Icepack ice_therm_itd.F90: hfrazilmin = 0.05_dbl_kind
     * ("min thickness of new frazil ice (m)"), used as hi0new = max(V/open, hfrazilmin)
     * and ai0new = min(open, V/hfrazilmin). This is NOT the ITD category bound.
     */
    public static final double H_FRAZIL_MIN = 0.05;

    /** A-1: continuous area from grid-mean ice volume; 0 when there is no ice. */
    static double iceAreaFromVolume(double v) {
        if (!(v > 0.0)) return 0.0;
        return Math.min(1.0, v / H_FRAZIL_MIN);
    }
    /** 雪热力/雪源/雪融（Stage B）。 */
    // ★ 2026-12-07（世界定义 v1）：雪的开关现在是**世界设定**（World.ICE_SNOW），不再是"默认关"。
    public static boolean SNOW_ON = com.EyeOfHarmonyBuffer.sim.world.World.ICE_SNOW;
    /** 侧向融化（Stage C，CICE/Icepack 公式）。 */
    public static boolean LATERAL_MELT_ON = false;
    /**
     * 冰面积/体积/雪量输运（Stage D）。
     *
     * <p>★ <b>2026-11-18（用户裁决）：默认翻为 true</b>。这是海冰**唯一的热量/体积输出项**
     * （默认没有侧向融化、没有漂移），关掉它冰只能进不能出 ⟹ 无界增长（见 {@link #ICE_STATE_V2}）。
     * 物理上"有源必有汇"比"默认关"更根本，按 A0-① 采纳。
     * ⚠ 需要 {@code ICE_STATE_V2 = true} 才有面积预报量（`transportIce` 的前提）。
     */
    public static boolean ICE_TRANSPORT_ON = true;
    /**
     * 开发开关（默认 true；可用 -Deoh.bulkIceThermoStep=false 关闭）：
     * P28/生产冰步改用新 BulkIceSurfaceStep 新状态算子。
     * 必须与 P28AnnualMap.BULK_ICE_THERMO_STATE 同开。
     */
    public static boolean BULK_ICE_THERMO_STEP_ON =
            Boolean.parseBoolean(System.getProperty("eoh.bulkIceThermoStep", "true"));
    /**
     * ★ 2026-11-21（#4 步骤③）：水平输运用 1D conservative remap（x/y operator split）。
     * 默认 false ⟹ 旧 upwind donor-cell 逐位不变；ICE_OPEN_X 时暂不启用。
     */
    public static boolean ICE_TRANSPORT_REMAP_ON = false;
    /**
     * ★ 2026-11-21（#4 步骤①）：parameter-free open-water/ridging 面积闭合。
     * 默认 false ⟹ 旧 aNew>1 -> a=1 逐位不变。
     */
    // 2026-11-28：`ICE_OPEN_WATER_ON` 已删除 —— 面积开阖（脊化/辐散）是无参数几何闭合，是唯一路径。
    /** 2026-11-22（#4 步骤②）：CESM 融池 tracer + 混合反照率。默认 false ⟹ 逐位不变。 */
    // ★ 2026-12-07（世界定义 v1）：融池同理（World.ICE_MELT_POND）。
    public static boolean MELT_POND_CESM_ON = com.EyeOfHarmonyBuffer.sim.world.World.ICE_MELT_POND;

    /**
     * ★ 2026-12-07（A0-③⑤）：融池的**唯一更新入口**。
     *
     * <p>为什么要有这个入口：融池在 {@code IceThicknessDistribution.thermoStep} 里被**读取**
     * （算冰面通量时传 pondFraction），但原来唯一的**更新**点在 {@code !PHASE2} 的死分支里
     * ⟹ PHASE2 打开后池子永不演化。按"更新必须放在被读取的地方"的纪律，两处都走这一个方法。
     *
     * @param meltRateMperS      冰的融化速率 [m/s]（按冰面积计）；不融传 0
     * @param snowMeltRateMperS  雪的融化速率 [m/s]（按冰面积计）；不融传 0
     */
    public static void updateMeltPond(OceanState st, int js, double aP, double vP,
                                      double tsfcK, double meltRateMperS,
                                      double snowMeltRateMperS, double dt) {
        if (!MELT_POND_CESM_ON) {
            st.meltPondArea[js] = 0.0;
            st.meltPondDepth[js] = 0.0;
            return;
        }
        if (aP > 1.0e-9 && vP > 0.0 && dt > 0.0) {
            double[] pond = MeltPondCesm.update(dt, aP, vP, tsfcK,
                    Math.max(0.0, meltRateMperS), Math.max(0.0, snowMeltRateMperS),
                    0.0, st.meltPondArea[js], st.meltPondDepth[js]);
            st.meltPondArea[js] = pond[0];
            st.meltPondDepth[js] = pond[1];
        } else {
            st.meltPondArea[js] = 0.0;
            st.meltPondDepth[js] = 0.0;
        }
    }

    /**
     * 面积 >1 时：把超出量 e=aRaw-1 变成 open water，冰面积取 1-e。
     * 体积/雪由调用方保留；这不是完整 CICE ψ，只是无新常数的几何闭合。
     */
    public static double areaAfterRidging(double aRaw) {
        if (!(aRaw > 1.0)) return aRaw;
        double open = Math.min(aRaw - 1.0, 1.0);
        return Math.max(1.0e-9, 1.0 - open);
    }

    /**
     * 收敛应变产生的 open water：dA = max(0, -div(u)*dt)，面积上限 1-dA。
     * 这是无新常数的运动学闭合；体积/雪由调用方保留。
     */
    public static double areaAfterConvergence(double aRaw, double div, double dt) {
        double a = Math.max(0.0, Math.min(1.0, aRaw));
        if (!(div < 0.0)) return a;
        double dA = Math.min(1.0, -div * dt);
        return Math.max(1.0e-9, Math.min(a, 1.0 - dA));
    }

    /** 体积辐聚产生的 open water：dA = max(0, -divV*dt)/h。 */
    public static double areaAfterVolumeConvergence(double aRaw, double h, double divV, double dt) {
        double a = Math.max(0.0, Math.min(1.0, aRaw));
        if (!(divV < 0.0)) return a;
        double dV = -divV * dt;
        double dA = dV / Math.max(1.0e-9, h);
        return Math.max(1.0e-9, Math.min(a, 1.0 - dA));
    }
    /**
     * ★★★ <b>2026-11-20（P3）：冰输运的 x 开边界。</b>默认 <b>false</b> ⟹ 逐位不变。
     *
     * <p>旧行为把 x 方向卷成周期（`iE=(i+1)%nx`）：从东边流出的冰从西边回来，
     * 24×24 的 patch 因此是**闭合冰盒**，冰只能靠融化离开 ⟹ 极点格 3 年长到 5 m
     * （P1/P2 实测），全球冰也被压在少数辐聚格。
     *
     * <p>打开后，patch 最西/最东面的法向速度与入流冰量取 {@link VelocityProjection#OPEN_PARENT}
     * （{@link OceanParent#uMs}、{@link OceanParent#iceFraction}、{@link OceanParent#iceThicknessM}）；
     * 出流仍用本格冰（迎风捐输），于是冰可以真正**离开** patch。
     * 父为 null（全球解）时本开关不生效。
     */
    public static boolean ICE_OPEN_X = false;
    /**
     * ★ 2026-11-20（D2 诊断，**不是物理**）：把冰厚钳到既有常数 {@code OceanConstants.ICE_MAX=3 m}。
     * <p>默认 false ⟹ 逐位不变。用途：量「若按模型自己的一条旧路径那样给冰厚设上限」，D2 的取舍得多少。
     */
    public static boolean ICE_CAP_ON = false;
    /** D2c：EVP 完整冰动力；默认关。 */
    public static boolean ICE_EVP_ON = false;
    /**
     * ★ 2026-11-21（#4 first-principles）：输运每个子步先用当前 h/a 重解 EVP 速度，
     * 让冰强度随厚度反馈。默认 false ⟹ 逐位不变。
     */
    public static boolean ICE_DYN_TRANSPORT_SUBCYCLE = false;
    /** EVP 外层步长（s）；数值参数，不是物理常数。 */
    public static double ICE_DYN_DT = 3600.0;   // CICE 小时级耦合步；86400 会爆
    /**
     * 侧向融化在 SST 被冰钉死时没有正 SST-Tf；用开放水面在 Tf 的净热通量
     * 作为 melt potential 的 fallback（qOpen/(rho_i L) -> w_lat）。只在 LATERAL_MELT_ON 时生效。
     */
    public static boolean LATERAL_MELT_OPEN_WATER = true;
    /** Stage D2：冰随风漂移（Nansen 2% 风 + 20 度偏转；参数化，不是完整 VP）。 */
    public static boolean ICE_WIND_DRIFT_ON = false;
    public static double ICE_WIND_DRIFT_FACTOR = 0.02;
    public static double ICE_WIND_TURN_DEG = 20.0;

    /*
     * ★ 2026-11-17（F1 取证与修正）：表面通量步的**热容口径**。
     *
     * 表面通量写进【顶层格】（厚度 dz0），随后混合层把这一格按厚度摊进 h
     * ⟹ 顶层格必须再乘 h/dz0，混合层平均后才恰好等于 ΔT_ML = dtS·qEff/(ρc_p·h·denom)。
     * 旧式漏了这个因子：列积分只拿到 (dz0/h) 的热量（h=390 m 时 7.8×；h≈dz0 时约 1.5%）。
     *
     * ⚠ IN/DELIVERED 的比**不是 1，也不该是 1**：denom 是 91 天一步的隐式因子，
     *   交付/初始通量 ≈ 1/denom ≈ 0.71 是隐式步的固有性质（通量随升温而减小），不是泄漏。
     *   真正的闭合判据是 delivered/expected。A/B 与裁决见 Talos2
     *   `工作目录/中期/海冰KPP-代码通读与取证-2026-11-17.md` §F1/§6。
     *
     * 2026-11-17 的 A/B 同时否掉了"把分母整体换成 dz0"这条速修（h≈dz0 时两臂几乎等价，
     * 而 y4 残差 2.32→2.90 反而更差）⟹ 该开关已删除，不再占位（A0-①/A0-④）。
     */
    /*
     * ★ 2026-11-17（F1 L1 闭合）：**全局和不可用**——热带加热与高纬失热正负相消，
     * 实测 del/expect 只有 0.028（纯属相消假象）。必须用 L1：Σ|·|。
     *
     * 冰面融化那一支把热量转成潜热 ⟹ 那些格点的 delivered 天然小于 expect，
     * 所以闭合判据只统计【未被相变改动】的格点（EXPECT_CLEAN + ERR）。
     */
    /** 诊断（F1-L1）：Σ|qEff·dtS| [J/m²·格点]。 */
    public static double LAST_SURF_HEAT_IN_J = 0.0;
    /** 诊断（F1-L1）：Σ|应交付|（混合层方程给出的）[J/m²·格点]。 */
    public static double LAST_SURF_HEAT_EXPECT_J = 0.0;
    /** 诊断（F1-L1）：Σ|实际交付|（ρc_p·dz0·ΔT_top）[J/m²·格点]。 */
    public static double LAST_SURF_HEAT_DELIVERED_J = 0.0;
    /** 诊断（F1-L1）：仅【无相变】格点的 Σ|应交付|。 */
    public static double LAST_SURF_HEAT_EXPECT_CLEAN_J = 0.0;
    /** 诊断（F1-L1）：仅【无相变】格点的 Σ|delivered − expect|（闭合残差）。 */
    public static double LAST_SURF_HEAT_ERR_J = 0.0;
    /**
     * ★ 2026-12-06（P0.4，**诊断臂，默认关**）：逐格表面净热累积 [J/m²]（可正可负）。
     * <p>为什么要它：稳态判据要的是「逐格年时间平均残差 mean_t(q)」，
     * 而 `q(年平均态)` 与 `mean_t(q)` 差 1–2 个数量级（AUDIT8 实测 median 74 vs 全球 +8.7）。
     * <p>用法：探针置 `QCELL_J = new double[nx*ny]`、`QCELL_DIAG = true`，跑满一年后
     * `q̄ = QCELL_J[js] / 年秒数`。**不参与任何状态运算** ⟹ 默认关时逐位不变、不进 configStamp。
     */
    public static boolean QCELL_DIAG = false;
    /** 逐格累积器（长度 nx*ny；由探针分配与本线程使用，求解器只做 +=）。 */
    public static double[] QCELL_J = null;
    /**
     * ★ 2026-12-08（SFC 口径修复）：`qsw0 − 第 0 层吸收` 的那部分短波**进入更深层**，
     * 它是海洋真实收到的热，但 {@link #QCELL_J} 只记了第 0 层的切片 ⟹ 单独累加这里。
     * 只在 `QCELL_DIAG` 打开且数组非 null 时累加（诊断臂，默认关 ⟹ 逐位不变）。
     */
    public static double[] QCELL_SW_DEEP = null;

    /**
     * ★ 2026-12-06（A3 诊断臂，**默认关**）：逐次 solveFluxBoundary 记录进入/离开时的 T 全局和。
     * <p>用途：定位"同一输入两次年映射结果不同"发生在哪一次季节求解。
     * <p>关掉时只多一次布尔判断，逐位不变、不进 configStamp。
     */
    public static boolean ICE_ENTRY_TRACE = false;
    public static double[] ICE_ENTRY_ARR = null;   // 冰厚
    public static double[] ICE_ENTRY_A = null;     // 冰分数
    public static double[] ICE_ENTRY_S = null;     // 雪厚
    /** 季序号（每次 solveFluxBoundary +1）；诊断臂只在第 0 季记录。 */
    public static int ICE_CALL_N = 0;
    public static boolean STATE_TRACE = false;
    public static final double[] ST_IN = new double[512];
    public static final double[] ST_OUT = new double[512];
    public static int ST_N = 0;

    private static double sumT(OceanState st) {
        double s = 0.0;
        for (int i = 0; i < st.t.length; i++) s += st.t[i];
        return s;
    }

    public static final double[] ST_ICE = new double[512];

    private static void stateTrace(double tag, OceanState st) {
        double s = 0.0;
        for (int i = 0; i < st.t.length; i++) s += st.t[i];
        double ice = 0.0;
        for (int i = 0; i < st.iceThickness.length; i++) ice += st.iceThickness[i];
        if (ST_N < ST_IN.length) { ST_IN[ST_N] = tag; ST_OUT[ST_N] = s; ST_ICE[ST_N] = ice; }
        ST_N++;
    }

    // Stage B 诊断累计（kg/m2，全球格点求和）；探针在 solve 前置零。
    public static double LAST_SNOWFALL_KG = 0.0;
    public static double LAST_SNOW_ICE_KG = 0.0;
    public static double LAST_SNOW_MELT_KG = 0.0;
    /** 阈值清理时从冰舱搬进淡水的质量（累计）；用于核对“没有被静默丢掉”。 */
    public static double LAST_ICE_CLEANUP_KG = 0.0;
    public static double LAST_LATERAL_MELT_KG = 0.0;
    /** F-3 临时仪器：已打印的 NaN 混合层条数（上限 6，避免刷屏）。 */
    private static int F3_N = 0;

    /** F-3 临时仪器：打印 max|u| 与 max|uF|。 */
    static void f3MaxU(String tag, OceanState st, OceanGrid g) {
        double mu = 0.0, mf = 0.0;
        int qf = -1;
        for (int q = 0; q < st.uF.length; q++) {
            if (Math.abs(st.u[q]) > mu) mu = Math.abs(st.u[q]);
            if (Math.abs(st.uF[q]) > mf) { mf = Math.abs(st.uF[q]); qf = q; }
        }
        System.out.println(String.format(java.util.Locale.ROOT,
                "F3MU %-14s max|u|=%.4e max|uF|=%.4e qF=%d | proj conv=%b it=%d res=%.3e divAfter=%.3e",
                tag, mu, mf, qf, VelocityProjection.LAST_CONVERGED, VelocityProjection.LAST_CG_ITER,
                VelocityProjection.LAST_RES, VelocityProjection.LAST_DIV_AFTER));
    }
    private static int F3_SCAN_N = 0;

    /** F-3 临时仪器：扫描 T/S 的第一个非有限格点，只在 -Df3.trace 下工作。 */
    static void f3Scan(String tag, OceanState st, int nx, int ny) {
        if (F3_SCAN_N >= 20) return;
        int badIn = -1, badLo = -1, badHi = -1;
        for (int j = 1; j < ny - 1 && badIn < 0; j++)
            for (int i = 0; i < nx; i++) {
                int q = st.idx(i, j, 0);
                if (!Double.isFinite(st.t[q]) || !Double.isFinite(st.s[q])) { badIn = j * nx + i; break; }
            }
        for (int i = 0; i < nx; i++) {
            int q0 = st.idx(i, 0, 0), q1 = st.idx(i, ny - 1, 0);
            if (badLo < 0 && !Double.isFinite(st.t[q0])) badLo = i;
            if (badHi < 0 && !Double.isFinite(st.t[q1])) badHi = i;
        }
        if (badIn < 0 && badLo < 0 && badHi < 0) return;
        F3_SCAN_N++;
        System.out.println(String.format(java.util.Locale.ROOT,
                "F3SCAN %s interior=%s row0=%s row%d=%s",
                tag,
                badIn < 0 ? "ok" : ("i=" + (badIn % nx) + " j=" + (badIn / nx)),
                badLo < 0 ? "ok" : ("i=" + badLo), ny - 1,
                badHi < 0 ? "ok" : ("i=" + badHi)));
    }
    /**
     * ★ 2026-12-11（P24 冰量收支）：ITD 零层热力步的**表面融化**与**底部导热增长**
     * [m，格平均体积，累加]。二者原来只在 `thermoStep` 内部算完就丢，生产（PHASE2）路径上
     * 没有任何累加器 ⟹ 没人能把"冰为什么在长"拆成项。只写不读，不改任何数值。
     */
    public static double LAST_ITD_SURFMELT_M = 0.0;
    public static double LAST_ITD_CONDGROW_M = 0.0;
    public static double LAST_LATERAL_AREA = 0.0;
    public static double LAST_LATERAL_DT_MAX = 0.0;
    public static double LAST_ICE_TRANSPORT_CFL = 0.0;
    public static int LAST_ICE_TRANSPORT_SUBSTEPS = 0;
    /**
     * ★ 2026-12-08：冰输运子步数的**硬上限**（数值护栏，不是物理常数）。
     *
     * <p>正常值：CFL &lt; 0.5 ⟹ 子步是个位数（u~0.03 m/s、dt=30 d、dx≈278 km ⟹ CFL≈0.3）。
     * 1e4 已是正常值的 200 倍以上 ⟹ 撞到它一定是数值坏了，必须**立刻报错**而不是静默循环。
     *
     * <p>为什么要它：旧式 `(int) Math.ceil(6.6e20)` 会**饱和**到 `Integer.MAX_VALUE`
     * （Java 窄化转换的定义），于是冰输运去跑 21 亿个子步 —— 实测生产窗口第 1 年
     * 40 分钟跑不完，而且**只有一行 WARN，没有任何报错**。
     */
    public static final int MAX_ICE_SUBSTEPS = 10_000;

    /**
     * ★ 2026-12-08（诊断臂，默认 0 = 关）：把冰输运的子步数**钉死**成这个值。
     * 用途：冰 nSub 由 maxCfl 决定，是一个**全局离散决定**；若它随 1e-8 的输入抖动翻档，
     * M 就会全局跳变（实测 43% 的格子变化 >1e-6）。钉死它可以判定这一条是不是主因。
     */
    public static int ICE_NSUB_FIXED = 0;
    public static double LAST_ICE_TRANSPORT_MOVED_KG = 0.0;
    public static double LAST_ICE_TRANSPORT_REL_ERR = 0.0;
    /** 本 JVM 内 |输运体积相对误差| 的最坏值（2026-12-07，守恒护栏）。 */
    public static double LAST_ICE_TRANSPORT_REL_ERR_MAX = 0.0;
    /**
     * ★ 2026-12-11（P21-b）：本季「记账的冰-海体积交换 [m，格平均]」与「真实的冰体积变化 [m]」。
     *
     * <p>定义：`DV_REC = −Σ iceSaltFlux·dt/ρ_ice`（淡水源口径推出的体积交换），
     * `DV_TRUE = Σ(季末冰厚 − 季初冰厚)`（同一季，含输运与清理之后）。
     * 两者必须相等；不等就是「有体积变化没进这条账」——正是 P21 要消掉的那类漂移。
     * <p>只写不读 ⟹ 不改变任何数值；累计量用于整年对账（探针读差值）。
     */
    public static double LAST_ICE_DV_REC = 0.0;
    public static double LAST_ICE_DV_TRUE = 0.0;
    public static double ICE_DV_REC_ALL = 0.0;
    public static double ICE_DV_TRUE_ALL = 0.0;
    /** 本 JVM：被 transportIce 的「无冰/无面积」分支整体倒进淡水通道的冰体积 [m，格平均求和]。 */
    public static double ICE_DV_CLEANUP = 0.0;
    /** 门内调试（-Deoh.iceledger=true）：逐季打印「记账 vs 真实」的冰量交换。默认关、不进 configStamp。 */
    private static final boolean ICE_LEDGER_DBG = Boolean.getBoolean("eoh.iceledger");
    /** 同上，按 4 psu 折成盐 [psu·kg/m² 求和]：这就是海洋「被少还」的那笔盐。 */
    public static double ICE_SALT_CLEANUP_KG = 0.0;
    public static double LAST_ICE_WIND_DRIFT_MAX = 0.0;

    /** ★ 2026-12-10（P19 雪/冰核对）：默认关，仅探针打开；关时零副作用。 */
    public static boolean FW_TRACE = false;
    public static double FW_TRACE_RAW = 0, FW_TRACE_SNOW = 0, FW_TRACE_MELT = 0;
    public static long FW_TRACE_N = 0;

    // P28: snapshot once before the freshwater projection. Replay the very same
    // per-bin snowfall in Stage B, even if frazil has since expanded the ice cover.
    private static final class SnowPartition {
        final double[][] rate; // kg per grid m² per second
        final double[] temp, openHeat; // K and grid-mean W/m² relative to liquid at 0 C
        SnowPartition(int n) {
            rate = new double[IceThicknessDistribution.NCAT][n];
            temp = new double[n];
            openHeat = new double[n];
        }
        double sample(SeaSurfaceForcing f, OceanState st, int i, int j, double theta) {
            OceanGrid g = st.grid;
            int js = g.idx(i, j);
            int x = (int)Math.round(g.xOf(i)), z = (int)Math.round(g.zOf(j));
            double p = f.snowfallMperS(x, z, theta) * OceanConstants.RHO_FRESH;
            if (!(p > 0) || !Double.isFinite(p)) return 0;
            double[] air = f.airState(x, z, theta);
            temp[js] = air != null && Double.isFinite(air[0])
                    ? Math.min(BulkIceThermo.T_ZERO_C, air[0]) : BulkIceThermo.T_ZERO_C;
            double sum = 0;
            for (int c = 0; c < rate.length; c++) {
                if (!(st.itd.thermoState(c, js).totalIceVolumeM() > 0)) continue;
                rate[c][js] = p * st.itd.area[c][js];
                sum += rate[c][js];
            }
            openHeat[js] = Math.max(0.0, p - sum) * BulkIceThermo.snowSpecificEnthalpyJkg(temp[js]);
            return sum;
        }
        void deposit(OceanState st, int js, double dt) {
            for (int c = 0; c < rate.length; c++) {
                double mass = rate[c][js] * dt;
                if (!(mass > 0)) continue;
                st.itd.addSnowfallToCategory(js, c, mass / OceanConstants.RHO_SNOW, temp[js]);
                SurfaceAudit audit = surfaceAudit();
                if (audit != null) {
                    double kg = mass * st.grid.cellAreaM2(js / st.grid.nx);
                    audit.snowMass += kg;
                    audit.snowHeat += kg * BulkIceThermo.snowSpecificEnthalpyJkg(temp[js]);
                }
                LAST_SNOWFALL_KG += mass;
            }
        }
    }

    /** Isolated open-water precipitation test, including the diagnosed bottom boundary. */
    public static void probeSnowSurface(OceanState st, SeaSurfaceForcing forcing, int i, int j, double dt) {
        OceanGrid g = st.grid;
        int js = g.idx(i, j);
        SnowPartition snow = new SnowPartition(g.nx * g.ny);
        snow.sample(forcing, st, i, j, 0);
        snow.deposit(st, js, dt);
        st.itd.resetActualOceanFlux(g.nx * g.ny);
        phase2SurfaceStepImpl(g, st, forcing, 0, i, j, js, st.mixedLayerDepth[js], dt, true, false, snow);
    }

    public static double probeSnowDelivery(OceanState st, SeaSurfaceForcing f, int i, int j, double dt) {
        SnowPartition snow = new SnowPartition(st.iceFraction.length);
        double sea = effectiveFreshwaterKgM2S(f, st, i, j, 0, snow);
        snow.deposit(st, st.grid.idx(i, j), dt);
        return sea;
    }

    /**
     * 有效淡水通量 kg/(m2 s)：P-E+runoff；SNOW_ON 时扣除落在冰上的雪、加上雪融水。
     * 雪融通量消费后清零（与 iceSaltFlux 同一模式）。
     */
    public static double effectiveFreshwaterKgM2S(SeaSurfaceForcing f, OceanState st,
                                                  int i, int j, double theta) {
        return effectiveFreshwaterKgM2S(f, st, i, j, theta, null);
    }

    private static double effectiveFreshwaterKgM2S(SeaSurfaceForcing f, OceanState st,
                                                   int i, int j, double theta, SnowPartition snow) {
        int js = j * st.grid.nx + i;
        double v;
        if (AtmosWater.hasFlux()) {
            // ★ 2026-12-10（W-1）：P−E 由预报的 W 给出（AtmosWater 每季推进一次），
            //   不再每格重算旧参数化 —— 这是「一处实现」的那一处。
            v = AtmosWater.flux(i, j, st.grid.nx);
        } else {
            v = f.freshwaterFluxKgM2S((int) Math.round(st.grid.xOf(i)),
                    (int) Math.round(st.grid.zOf(j)), theta, st.t[st.idx(i, j, 0)]);
        }
        if (Double.isNaN(v)) v = 0.0;
        double vRawTrace = v;
        double vSnowTrace = 0.0;
        if (SNOW_ON) {
            if (snow != null) {
                vSnowTrace = -snow.sample(f, st, i, j, theta);
                v += vSnowTrace;
            } else if (st.iceFraction[js] > 1.0e-6) {
                double pSnow = f.snowfallMperS((int) Math.round(st.grid.xOf(i)),
                        (int) Math.round(st.grid.zOf(j)), theta);
                if (pSnow > 0.0 && Double.isFinite(pSnow)) {
                    v -= pSnow * OceanConstants.RHO_FRESH;
                vSnowTrace -= pSnow * OceanConstants.RHO_FRESH;
                }
            }
            v += st.snowMeltFlux[js];
            if (FW_TRACE) { FW_TRACE_MELT += st.snowMeltFlux[js]; }
            st.snowMeltFlux[js] = 0.0;
        }
        if (FW_TRACE) { FW_TRACE_RAW += vRawTrace; FW_TRACE_SNOW += vSnowTrace; FW_TRACE_N++; }
        return v;
    }

    /** 面速度的散度 div(u)（与 {@link #divFlux} 同一套面/迎风口径）。 */
    public static double divU(OceanGrid g, OceanState st, int i, int j, int k) {
        int q = st.idx(i, j, k);
        double dx = g.dx, dy = g.dy, dz = g.dz[k];
        if (VelocityProjection.FACES_READY) {
            double uE = st.uF[q], uW = st.westFace(i,j,k);
            double vN = st.vF[q], vS = st.vF[st.idx(i, j - 1, k)];
            // 2026-11-11 (ruling 甲): the surface face must carry the free-surface velocity,
            // exactly as VelocityProjection.faceDiv does. Otherwise the advection scheme sees a
            // divergence that the projection has already removed (measured: divFlux reported
            // 1.16e-06 while faceDiv reported 5.5e-23 for the same state).
            double wT = (k > 0)
                    ? st.wF[st.idx(i, j, k - 1)] + st.wEF[st.idx(i, j, k - 1)]
                    : VelocityProjection.surfW(st, i, j);
            double wB = st.wF[q] + st.wEF[q];
            // 2026-12-02 (S7 / B): divU must use the SAME metric weights as divFlux, otherwise
            // the ADVECTIVE_FORM correction (-T*divU) is not the divergence of the advective flux
            // and the scheme stops conserving heat (+300 W/m2 in a zero-flux run).
            double cjU = Math.max(1.0e-6, g.cosLat(j));
            double cnU = 0.5 * (g.cosLat(j) + g.cosLat(Math.min(g.ny - 1, j + 1)));
            double csU = 0.5 * (g.cosLat(j) + g.cosLat(Math.max(0, j - 1)));
            return (uE - uW) / (dx * cjU) + (cnU * vN - csU * vS) / (dy * cjU) + (wT - wB) / dz;
        }
        double u = st.u[q], v = st.v[q], w = st.w[q];
        double fe = g.isWet(g.eastOf(i), j, k) ? u : 0.0;
        double fw = g.isWet(g.westOf(i), j, k) ? st.u[st.idx(g.westOf(i), j, k)] : 0.0;
        double fn = g.isWet(i, j + 1, k) ? v : 0.0;
        double fs = g.isWet(i, j - 1, k) ? st.v[st.idx(i, j - 1, k)] : 0.0;
        double ft = (k > 0) ? w : 0.0;
        double fb = (k + 1 < g.nz && g.isWet(i, j, k + 1)) ? st.w[st.idx(i, j, k + 1)] : 0.0;
        return (fe - fw) / dx + (fn - fs) / dy + (ft - fb) / dz;
    }

    /**
     * ★ 2026-11-02（守恒 flux-form，面速度=本格速度）：div(u T)。
     * <p>东/上界面用【本格】u/w，西/下界面用【邻格】u/w ⟹ 相邻两格对同一面算出同一通量，
     * Σ divFlux·dV 严格等于边界通量（墙/底为 0 ⟹ 0）。
     * <p>为什么不用"两侧平均面速度"：平均速度会让面速度大于格心速度，而 SOR 的对角
     * 仍按格心速度构造，实测对角被低估 ⟹ 盐 SOR 发散（salt -12.6%、clamp 1.4e5）。
     * 本格速度的面通量则与 |u|/dx 对角严格匹配。
     */
    public static double divFlux(OceanGrid g, OceanState st, double[] fld, int i, int j, int k) {
        return divFlux(g,st,fld,i,j,k,null);
    }

    // Nonhomogeneous boundary data belong to time stepping, never to a Krylov vector.
    public static double divTemperature(OceanGrid g, OceanState st, int i, int j, int k) {
        return divFlux(g,st,st.t,i,j,k,st.inflowTemperature);
    }
    public static double divSalinity(OceanGrid g, OceanState st, int i, int j, int k) {
        return divFlux(g,st,st.s,i,j,k,st.inflowSalinity);
    }
    private static double divFlux(OceanGrid g, OceanState st, double[] fld, int i, int j, int k, double[] inflow) {
        int q = st.idx(i, j, k);
        double dx = g.dx, dy = g.dy, dz = g.dz[k];
        if (VelocityProjection.FACES_READY) {
            // C 网格面速度分支（投影后）；迎风取面两侧的供体格
            // ★ 2026-12-09（T1 · 斜通量）：示踪通量的面速度 = 动量面速度 + GM 面速度。
            //   GM 只在这里出现 ⟹ 投影永远看不到它（旧的 uF += GM 会被第二次投影抹掉）。
            boolean tile = st.westBoundary != null;
            boolean westEdge = tile && i==0, eastEdge = tile && i==g.nx-1;
            double uE = st.uF[q] + (eastEdge ? 0 : st.uEF[q]);
            double fe = uE * (uE >= 0 ? fld[q] : !eastEdge ? fld[st.idx(g.eastOf(i),j,k)]
                    : inflow == null ? fld[q] : inflow[(g.ny+j)*g.nz+k]);
            int qw = g.westOf(i) + q - i;
            double uW = st.westFace(i,j,k) + (westEdge ? 0 : st.uEF[qw]);
            double fw = uW * (uW <= 0 ? fld[q] : !westEdge ? fld[qw]
                    : inflow == null ? fld[q] : inflow[j*g.nz+k]);
            double vN = st.vF[q] + st.vEF[q];
            double fn = vN * (vN >= 0.0 ? fld[q] : fld[st.idx(i, j + 1, k)]);
            int qs = st.idx(i, j - 1, k);
            double vS = st.vF[qs] + st.vEF[qs];
            double fs = vS * (vS >= 0.0 ? fld[qs] : fld[q]);
            double wT = (k > 0)
                    ? st.wF[st.idx(i, j, k - 1)] + st.wEF[st.idx(i, j, k - 1)]
                    : VelocityProjection.surfW(st, i, j);
            // At k = 0 there is no cell above: a DOWNWARD surface flow (wT < 0) must not read
            // fld[k-1] (index -1 -> AIOOBE). Zero-gradient is the consistent choice.
            double ft = (k > 0) ? wT * (wT >= 0.0 ? fld[q] : fld[st.idx(i, j, k - 1)]) : wT * fld[q];
            double fb = 0.0;
            if (k + 1 < g.nz) {
                double wB = st.wF[q] + st.wEF[q];
                fb = wB * (wB >= 0.0 ? fld[st.idx(i, j, k + 1)] : fld[q]);
            }
            // 2026-12-02 (S7 / B): pole faces are ghost boundaries -> zero tracer flux.
            if (!g.zSeam) {
                // 半周期窗口：行 1 / ny-2 是**极点**，经向通量必须为零（墙）。
                // guard-row 全周期：行 1 / ny-2 是**赤道**，通量必须通过（折叠在内部极点）。
                if (j == 1) fs = 0.0;
                if (j == g.ny - 2) fn = 0.0;
            }
            // 2026-12-02 (S7 / B): spherical metric in the tracer divergence.
            double cjF = Math.max(1.0e-6, g.cosLat(j));
            double cnF = 0.5 * (g.cosLat(j) + g.cosLat(Math.min(g.ny - 1, j + 1)));
            double csF = 0.5 * (g.cosLat(j) + g.cosLat(Math.max(0, j - 1)));
            return (fe - fw) / (dx * cjF) + (fn * cnF - fs * csF) / (dy * cjF) + (ft - fb) / dz;
        }
        double u = st.u[q], v = st.v[q], w = st.w[q];
        double fe, fw, fn, fs, ft, fb;
        if (g.isWet(g.eastOf(i), j, k)) {
            fe = u >= 0.0 ? u * fld[q] : u * fld[st.idx(g.eastOf(i), j, k)];
        } else fe = 0.0;
        if (g.isWet(g.westOf(i), j, k)) {
            int qw = st.idx(g.westOf(i), j, k);
            double uw = st.u[qw];
            fw = uw >= 0.0 ? uw * fld[qw] : uw * fld[q];
        } else fw = 0.0;
        if (g.isWet(i, j + 1, k)) {
            fn = v >= 0.0 ? v * fld[q] : v * fld[st.idx(i, j + 1, k)];
        } else fn = 0.0;
        if (g.isWet(i, j - 1, k)) {
            int qs = st.idx(i, j - 1, k);
            double vs = st.v[qs];
            fs = vs >= 0.0 ? vs * fld[qs] : vs * fld[q];
        } else fs = 0.0;
        if (k > 0) {
            ft = w >= 0.0 ? w * fld[q] : w * fld[st.idx(i, j, k - 1)];
        } else ft = 0.0;
        if (k + 1 < g.nz) {
            int qb = st.idx(i, j, k + 1);
            double wb = st.w[qb];
            fb = wb >= 0.0 ? wb * fld[qb] : wb * fld[q];
        } else fb = 0.0;
        // 2026-12-02 (S7 / B): meridional faces carry cos(phi); x length stays dx here
        // (matches VelocityProjection.v2HDiv; the C-grid branch keeps dx*cos for both).
        double cjN = Math.max(1.0e-6, g.cosLat(j));
        double cnN = 0.5 * (g.cosLat(j) + g.cosLat(Math.min(g.ny - 1, j + 1)));
        double csN = 0.5 * (g.cosLat(j) + g.cosLat(Math.max(0, j - 1)));
        return (fe - fw) / dx + (fn * cnN - fs * csN) / (dy * cjN) + (ft - fb) / dz;
    }

    /**
     * ★ 2026-11-11（深层收支仪器）：{@link #divFlux} 里【只有垂直】的那一部分，
     * 含 ADVECTIVE_FORM 的 {@code -f·divU} 修正项（与 {@link #divFlux} 同口径、同符号）。
     *
     * <p>只给 {@link DeepBudget} 读，用于把"垂直平流"从三维平流里拆出来。
     * 默认路径不调用 ⟹ 与改动前逐位相同。
     */
    public static double advVerticalPart(OceanGrid g, OceanState st, double[] fld, int i, int j, int k) {
        int q = st.idx(i, j, k);
        double dz = g.dz[k];
        double ft, fb, divV;
        if (VelocityProjection.FACES_READY) {
            double wT = (k > 0)
                    ? st.wF[st.idx(i, j, k - 1)] + st.wEF[st.idx(i, j, k - 1)]
                    : VelocityProjection.surfW(st, i, j);
            ft = (k > 0) ? wT * (wT >= 0.0 ? fld[q] : fld[st.idx(i, j, k - 1)]) : wT * fld[q];
            fb = 0.0;
            double wB = st.wF[q] + st.wEF[q];
            if (k + 1 < g.nz) fb = wB * (wB >= 0.0 ? fld[st.idx(i, j, k + 1)] : fld[q]);
            divV = (wT - wB) / dz;
        } else {
            double w = st.w[k];
            ft = (k > 0) ? (w >= 0.0 ? w * fld[q] : w * fld[st.idx(i, j, k - 1)]) : 0.0;
            fb = 0.0;
            double wb = 0.0;
            if (k + 1 < g.nz) {
                int qb = st.idx(i, j, k + 1);
                wb = st.w[qb];
                fb = wb >= 0.0 ? wb * fld[qb] : wb * fld[q];
            }
            divV = ((k > 0 ? w : 0.0) - wb) / dz;
        }
        double out = (ft - fb) / dz;
        if (ADVECTIVE_FORM) out -= fld[q] * divV;
        return out;
    }

    /**
     * flux-form 的对角线：本格/邻格面速度的"流出"系数之和（与 {@link #divFlux} 严格对应）。
     */
    public static double diagAdv(OceanGrid g, OceanState st, int i, int j, int k) {
        int q = st.idx(i, j, k);
        if (VelocityProjection.FACES_READY) {
            double uE = st.uF[q], uW = st.westFace(i,j,k);
            double vN = st.vF[q], vS = st.vF[st.idx(i, j - 1, k)];
            double wT = (k > 0) ? st.wF[st.idx(i, j, k - 1)] : VelocityProjection.surfW(st, i, j);
            double wB = st.wF[q];
            double d = 0.0;
            d += (uE > 0.0 ? uE : 0.0) / g.dx + (uW < 0.0 ? -uW : 0.0) / g.dx;
            d += (vN > 0.0 ? vN : 0.0) / g.dy + (vS < 0.0 ? -vS : 0.0) / g.dy;
            d += (wT > 0.0 ? wT : 0.0) / g.dz[k] + (wB < 0.0 ? -wB : 0.0) / g.dz[k];
            return d;
        }
        double u = st.u[q], v = st.v[q], w = st.w[q];
        double d = 0.0;
        d += (u >= 0.0 ? u : 0.0) / g.dx;
        if (g.isWet(g.westOf(i), j, k)) { double uw = st.u[st.idx(g.westOf(i), j, k)]; d += (uw < 0.0 ? -uw : 0.0) / g.dx; }
        d += (v >= 0.0 ? v : 0.0) / g.dy;
        if (g.isWet(i, j - 1, k)) { double vs = st.v[st.idx(i, j - 1, k)]; d += (vs < 0.0 ? -vs : 0.0) / g.dy; }
        if (k > 0) d += (w >= 0.0 ? w : 0.0) / g.dz[k];
        if (k + 1 < g.nz) { double wb = st.w[st.idx(i, j, k + 1)]; d += (wb < 0.0 ? -wb : 0.0) / g.dz[k]; }
        return d;
    }

    public static final double SOR = 0.3;
    public static final double RHO0 = OceanConstants.RHO_REF;
    /** 盐收支诊断（每次 solveSalinity 刷新）。 */
    public static double LAST_SALT0 = 0.0, LAST_SALT1 = 0.0, LAST_CORR = 0.0, LAST_ICE = 0.0;
    public static int LAST_CLAMP = 0;
    /** 内部冰点约束累计生成的冰厚 [m]（诊断）。 */
    public static final double CP_SEA = OceanConstants.C_OCEAN;

    /**
     * ★ 2026-11-02 修复：T/S 平流原来**只有 u、v 两项**，{@code OceanState.w} 被
     * {@link BaroclinicFlow#apply} 写入后全仓无人读取（全仓 grep：只有写入点）。
     * 后果：翻转环流的垂直支路缺失，而 {@code ∂v/∂y + ∂w/∂z = 0} 要求两者成对出现；
     * 只平流 v 会把「上升/下沉携带的热量」整项漏掉，热收支因此无法闭合。
     * <p>关闭本开关 = 回到 2026-11-02 之前的行为（逐位相同），仅用于 A/B 与回溯。
     */
    public static boolean VERTICAL_ADVECTION_ON = true;

    /**
     * ★ 2026-11-07：局地埃克曼输送/抽吸 → 混合层卷吸（默认关）。
     * <p>w_E = ∂M_E/∂x + ∂M_N/∂y，M=(τ_N,−τ_E)/(ρf)；陆面法向通量=0；f→0 用 {@link #EKMAN_F_MIN} 线性衰减。
     * <p>关闭时整段跳过，不新增任何数组/调用 ⇒ 与改动前逐位相同；开关条件进 solveFlagsHash。
     */
    public static boolean EKMAN_UPWELL_ON = false;
    /** f 的数值正则化下限（s^-1；锚点 |lat|=3.93°）。不是物理常数。 */
    public static final double EKMAN_F_MIN = 1.0e-5;
    public static double LAST_W_EK_MAX = 0.0;
    public static double LAST_W_EK_MEAN = 0.0;
    public static int LAST_W_EK_UPWELL_CELLS = 0;
    public static int LAST_W_EK_CELLS = 0;
    /** A 方案诊断：投影后的总 wF 在 ML 底的最大/平均（斜压+埃克曼）。 */
    public static double LAST_W_TOTAL_MAX = 0.0;
    public static double LAST_W_TOTAL_MEAN = 0.0;
    /** A 方案诊断：ML 水平平流项 |uML∇T| 的最大值 [K/s]、wBase 最大值 [m/s]。 */
    /**
     * ★ 2026-11-18（D1 收支取证）：**混合层重写是否守恒**。
     *
     * <p>★ <b>2026-11-19：默认已翻为 true</b>（N6「查到了就修复」+ A0-① 守恒优先；回滚 = 本行改回 false）。
     * 依据：`NBUDGETCLOSE` 12 年 —— 关掉时年际残差 p99 在 0.71–0.75 处**停滞**（收敛被卡住），
     * 打开后 p99 逐年下降 1.27→0.68→0.51→**0.46 且仍在降**；全局账本 6.06→5.47 W/m²；
     * 停滞格点定位在 47.5°N / 80 m / 混合层 60 m —— 正是"层底落在格中间"的那一格。
     *
     * <p>（历史）打开后只改一件事：当混合层底 `hNew` 落在
     * 某一格中间时，该格不再被**整格**写成 `tbar`，而是按厚度加权：
     * <pre>
     *   frac  = w / dz            （w = min(dz, hNew − 已累计厚度)）
     *   t_new = t + frac * (tbar − t)
     * </pre>
     * 这与台账里的记录量 `(tbar − t) * w` **逐字一致** ⟹ 重写与记账同时守恒。
     *
     * <p><b>为什么需要</b>：`NBUDGETTERM` 实测（平底 3 年，DeepBudget 账本）残差集中在
     * **60–90° 的 0–200 m 一档，其中 `T_ML`（混合层重写）一项就占 +119 W/m²**，而且
     * 3 年与 10 年**完全一样**（+119.04 → +119.55）⟹ 不是 spin-up 瞬变，是**稳定的漏能**。
     * 其余项都小：SRC +7.1、DIFF_V −3.1、ADV +0.2。
     * 代码根据：计算 `tbar` 的循环（:977）用**部分厚度** `w` 加权，
     * 而写回的循环（:1225）用**整格** `dz` 并把该格整格置为 `tbar` ⟹ hNew 落在格内时凭空产生能量。
     */
    public static boolean ML_REWRITE_CONSERVATIVE = true;   // ★ 2026-11-19：守恒修复，默认打开（回滚改回 false）
    // 诊断累加器（K·m·cos 单位，与 DeepBudget 同口径）：把混合层重写的正/负两瓣与"冰分支改 tbar"的部分分开
    public static double lastMlPosK = 0.0, lastMlNegK = 0.0, lastMlTfK = 0.0;
    public static long lastMlN = 0, lastMlTfN = 0;
    /**
     * ★ 2026-11-18（D1 取证，第 8 轮）：**过冷分支的冻结是否与冰量对称记账**。
     *
     * <p>默认 **false**（= 历史行为，逐位不变）。
     *
     * <p><b>为什么要它</b>：混合层在**有冰且 tbar &lt; tf** 时执行 `tbar = tf`（:1185），
     * 但**没有让冰增长**——水被"免费"加热到冰点。上方 `tbar &gt; tf` 的分支是**对称**的
     * （底融 把多余热量折成融冰量 `capM`），只有过冷这一侧没有对手项。
     *
     * <p><b>实测（NMLCHURN / NBUDGETTERM）**：极区 `T_ML` 净 +82 W/m²，而 `sumAbs` = 336 W/m²（4 倍churn）
     * ⟹ 不是小残差，是**单向偏置**；把重写改成守恒（`ML_REWRITE_CONSERVATIVE`）后
     * band0/band1 的 `T_ML` 变成 **−0.00 / +1.17**，**band2 仍是 +85.6** ⟹ 极区残差就在这条过冷分支上。
     *
     * <p>打开后：`deficit = ρ·cp·h·(tf − tbar)/(ρ_ice·L)` 加进冰厚，再 `tbar = tf`
     * （全部用既有常数，无新参数）。
     */
    // 2026-12-02（A3-④，用户裁决）：守恒分支是唯一路径，开关已删除。
    // 旧 false 分支（水被加热到冰点但不结冰）会凭空造 +42 W/m²，已删。
    /**
     * ★ 2026-11-18（第 11 轮）：**冰长大时，水必须失掉同额潜热**。
     *
     * <p>默认 **false**（历史行为）。打开的改动只有一句：冰厚增加 dH 时
     * `tbar -= dH·ρ_ice·L/(ρ·cp·h)`。
     *
     * <p><b>为什么会漏</b>：结冰潜热在 `tbar = tf` 那里**记进了水里**（实测极区 `T_ML` +82 W/m²，
     * 其中 tf 覆盖项 +7.85），但**冰是哪来的**（水失热）没有任何一处扣回去；
     * 冰底导热也只出现在冰面能量平衡里，从未施加到水温。
     * 这条改动就是补那个"只进不出"。
     */
    // 2026-12-02（A3-④）：开关已删除；冰增长扣水潜热是无条件物理（见 :1660）。
    // ★★ 2026-11-28（标准物理重构，A3-④）：原来的两个开关
    //   `ICE_BASE_CONDUCTION_TO_WATER` 与 `ICE_SURFACE_MELT_ON` **已删除**。
    //   原因：它们是「修 bug 的回退位」——正确行为就是物理本身，不该留开关（A3-④）。
    //   现在：①`iceSurfaceFlux` 内部按 T0=273.15 判融化并返回负增量、同时始终给出
    //        `LAST_ICE_BASE_FLUX`（冰-海导热）；②下面 :1626 的海洋记账**无条件执行**。
    /**
     * ★ 2026-11-21（#4 步骤④ D3）：冰面温度回灌大气 forcing。
     * 默认 false ⟹ 逐位不变；只有 AirSeaCoupling 安装 ICE_PROVIDER 时才生效。
     */
    public static boolean D3_ICE_ATMOS_ON = false;
    /** 最近一次 iceSurfaceFlux 解出的冰面温度 [K]（诊断/回灌）。 */
    public static double LAST_ICE_SURFACE_TEMP = Double.NaN;
    /** 表面净大气热通量 [W/m²]，正进入表面。 */
    public static double LAST_ICE_SURFACE_NET_FLUX = Double.NaN;
    /** 仅诊断：零层未括根失败数及总调用数；合法下端点不是失败。 */
    public static long LAST_TSAT_CLAMP = 0L;
    public static long LAST_TSAT_CALLS = 0L;
    /**
     * ★ 2026-11-19（冰缘不稳的根因修复）：**表面通量把表层冷到冰点以下时，超出部分当场结冰**。
     *
     * <p>默认 **false**（历史行为）。上方 warm 侧（`t0f > tf` 先融冰）早已有对称实现，冷侧一直缺。
     *
     * <p><b>实测证据</b>（`ICE_TRACE`，−67.5°，3 年）：季初 `tbar0 = 267.2 K`，而 `tf = 271.3 K`
     * ⟹ **过冷 4 K**；一个季度里冰从 0.5 m 长到 1.7 m，下一季又化光 ⟹ 冰厚在 0↔1.7 m 摆动，
     * 年际残差 max 停在 1.8 K/yr（p99 已降到 0.36）。
     * 机理：`PROGNOSTIC_T_ON=true` 走 `PrognosticT.run`，**冻结 active-set 的那条
     * `solveWithFreezing` 在 `else if` 分支里根本不执行**；表面通量按季度一次性把表层冷下去，
     * 直到季末混合层才钳回冰点并"补冻"。
     */
    // 2026-12-02（A3-④）：开关已删除；冷侧过冷结冰是无条件物理（见 :1272）。
    /** 诊断：冷侧冻结累计冰厚 [m]。 */
    public static double LAST_SURF_FREEZE_M = 0.0;
    /** P0-7 D（2026-12-02，只读诊断）：冰收支里此前没有计数器的三项 [m, 逐格累加]。 */
    public static double LAST_CONDUCTION_GROW_M = 0.0;
    /** ★ 2026-12-10（冰厚归因）：各加冰支路的累计贡献 [m 冰，全场合计]。三者相加应 ≈ Δ(Σ iceThickness)。 */
    public static double DIAG_H_BRANCH_COND = 0.0;   // qAtTf>0 支（表面融化/不结冰）
    public static double DIAG_H_BRANCH_SURF = 0.0;   // iceSurfaceFlux 支（导热结冰/融化）
    public static double DIAG_H_SNOW2ICE = 0.0;      // 雪→冰转换
    /** ★ 2026-12-10：**全年累计**（LAST_* 是每次调用的值、会被重置，不能用来闭合年账）。 */
    public static double YEAR_DEFICIT_M = 0.0;   // 过冷结冰（1968）
    public static double YEAR_NUCLEAT_M = 0.0;   // 开放水面核化（1984）
    public static double YEAR_SURFFREEZE_M = 0.0;// 表面步过冷结冰（1540）
    public static double YEAR_SURFMELT_M = 0.0;  // 表面步融化
    public static double LAST_CLAMP_MELT_M = 0.0;
    public static double LAST_DEFICIT_GROW_M = 0.0;
    public static double LAST_NUCLEATION_M = 0.0;
    /**
     * ★★★★★ <b>2026-11-20（P2）：水柱-冰能量闭合的耦合表面步。</b>默认 <b>false</b> ⟹ 逐位不变。
     *
     * <p>问题（P1 仪器实测，`ICEBUD`）：默认路径把【开水面在 tf 的通量】整季一次加到 50 m 混合层上，
     * 水柱被冷到冰点下 9–18 K，再由 `tbar = tf` 免费补回；每季补入的热量是该季结冰潜热的 **6.5×**
     * （首季 3.62e9 vs 5.56e8 J/m²）。冰的增长另由冰面导热 `qs` 独立决定，与水里的热量无关。
     *
     * <p>打开后：表面通量按【日】子步，水柱只看到 {@code (1-a)·q_open(T) + a·q_cond}；
     * 到冰点即冻结（潜热从水里扣）、高于冰点且有冰即融化；冰的增减与盐通量由同一次冻结给出。
     * 冰块的 `tbar = tf` / 核化 / 底部融化三支在开启时不再执行（避免双计）。
     *
     * <p>判据（P2 验收）：{@code |tf - tbar| < 0.05 K}、{@code resetJ/latentJ ∈ [0.95,1.05]}、
     * `LAST_DIV` 仍 1e-9 量级、冰量不出现 10×。
     */
    /**
     * ★★★ 2026-11-28 晚（**更正：坐标 bug 修复被撤回**）——请勿再把世界 z 传进 {@link SeaSurfaceForcing}。
     *
     * <p>契约（实测钉死，2026-11-28 晚）：本类给 {@code f} 传的是<b>网格 z</b>
     * （球面：0…2·MAX_D 线性纬度轴，+90°→−90°），换算成世界 z 由
     * 海面强迫负责 —— 生产入口 {@code StaticOceanProduction}（整周网格下网格 z 就是世界 z，无需映射）
     * 在 {@code PROD_BATHY_ON} 时正是这么装饰的，其余消费者（IceDynamicsEVP /
     * IceThicknessDistribution / SurfaceTemperatureSolver / MixedLayerSolver /
     * KppBoundaryLayer）也一律传 {@code g.zOf(j)}。
     *
     * <p>若本类先转成世界 z 再交给装饰器 ⟹ <b>二次换算</b> ⟹ 强迫关于 45° 镜像：
     * 88.75°N 拿到 1.25°N 的气温（294 K），南半球更被映射到 −91°/−114° 这种越界纬度。
     * 实测证据（2026-11-28 晚，seed 0、1 年解）：两极（±75°…±85°）<b>无冰</b>，
     * 冰全部出现在 25°–55°N；而 {@code ta(fsp,zGrid)} 与 {@code ta(raw,zWorld)} 逐位相同。
     * 详见 {@code 工作目录/中期/极区过冷-坐标镜像-2026-11-28.md} 的「撤回」段。
     */

    public static boolean SURFACE_FLUX_COUPLED = false;

    /**
     * ★★ 2026-11-28（**海冰符号 bug 修复**）：生产冰路径按【融点通量的符号】分方向。
     *
     * <p><b>bug</b>：{@code iceSurfaceFlux} 两支同号（融化返回 qf、传导返回 (tf-ts)/R），
     * 旧写法 {@code dIce = qs*dt/(rho L)} 一律当增长 ⟹ 在"大气比冰面暖"的格上**本该融冰却长冰**。
     * 实测：73.75°N、冰浓度 1.0、q(ts=tf)=+268…+303 W/m²，20 年长到 **32.843 m**。
     * 本类 :2832-2837 的注释早已记录同一现象（gt4.log：3 年 28.8 m），修复只落在耦合支。
     *
     * <p><b>修法</b>：先问 {@code netHeatFluxWm2(ts=tf)}；≥0 ⟹ 大气供热 ⟹ **融冰**（dIce<0），
     * 否则才走 {@code iceSurfaceFlux} 的传导支（>0 ⟹ 增长）。与耦合支 :2838 同构。
     *
     * <p>默认 <b>false</b> ⟹ 走旧写法、**逐位不变**（A3-④）；零新参数。
     */
    // ★ 2026-11-28：本开关已删除——它是 BUG 修复，不是新物理。
    //   两支同号被当成同一含义使用，是错误的代码，不该留一条"关掉错误"的路（用户裁决）。
    //   修复已无条件落地；实测在本世界逐位不变（qf 四季恒负，融冰支不触发）。
    /** P2 诊断：耦合表面步当季冻结/融化累计冰厚 [m]（只增诊断量，不参与物理）。 */
    public static double lastCplFreezeM = 0.0, lastCplMeltM = 0.0;
    /**
     * ★ 2026-11-20（P3 取证，**纯诊断**）：按 10° 纬度带累计【模型实际施加的】表面净热通量。
     *
     * <p>为什么不事后用 forcing 重算：求解时 `Atmosphere.SST_PROVIDER` 为空（用固定气候态），
     * 解完之后 provider 被装上（气温跟着 SST 走）⟹ 事后重算得到的是【另一个】通量，符号都能反。
     * 因此必须在 `solveFluxBoundary` 内按当季实参累计。{@link #LAST_BAND_Q} 单位 W·m² 的积分，
     * 除以 {@link #LAST_BAND_AREA} 才是 W/m²。默认全零、不参与任何物理量。
     */
    public static final double[] LAST_BAND_Q = new double[18];
    /** 同上，但只累计【短波】那一段（用来把表面通量拆成 SW / 非 SW）。 */
    public static final double[] LAST_BAND_SW = new double[18];
    /** 分项：净长波损失 / 感热 / 潜热（W·m² 的积分；除以 AREA 得 W/m²）。 */
    public static final double[] LAST_BAND_LW = new double[18];
    public static final double[] LAST_BAND_SH = new double[18];
    public static final double[] LAST_BAND_LH = new double[18];
    /** 空气状态 [ta, qa, chv] 的按带积分（用 AREA 归一）。 */
    public static final double[] LAST_BAND_TA = new double[18];
    public static final double[] LAST_BAND_QA = new double[18];
    public static final double[] LAST_BAND_CHV = new double[18];
    public static final double[] LAST_BAND_AREA = new double[18];
    public static void resetBandFlux() {
        java.util.Arrays.fill(LAST_BAND_Q, 0.0);
        java.util.Arrays.fill(LAST_BAND_SW, 0.0);
        java.util.Arrays.fill(LAST_BAND_LW, 0.0);
        java.util.Arrays.fill(LAST_BAND_SH, 0.0);
        java.util.Arrays.fill(LAST_BAND_LH, 0.0);
        java.util.Arrays.fill(LAST_BAND_TA, 0.0);
        java.util.Arrays.fill(LAST_BAND_QA, 0.0);
        java.util.Arrays.fill(LAST_BAND_CHV, 0.0);
        java.util.Arrays.fill(LAST_BAND_AREA, 0.0);
    }
    static void addBandAir(OceanGrid g, int j, double[] s) {
        if (s == null || s.length < 3) return;
        int b = (int) ((Math.toDegrees(g.latAt(j)) + 90.0) / 10.0);
        if (b < 0) b = 0;
        if (b > 17) b = 17;
        double a = g.cellAreaM2(j);
        LAST_BAND_TA[b] += s[0] * a;
        LAST_BAND_QA[b] += s[1] * a;
        LAST_BAND_CHV[b] += s[2] * a;
    }
    static void addBandComp(OceanGrid g, int j, double[] c) {
        if (c == null || c.length < 4) return;
        int b = (int) ((Math.toDegrees(g.latAt(j)) + 90.0) / 10.0);
        if (b < 0) b = 0;
        if (b > 17) b = 17;
        double a = g.cellAreaM2(j);
        LAST_BAND_LW[b] += c[1] * a;
        LAST_BAND_SH[b] += c[2] * a;
        LAST_BAND_LH[b] += c[3] * a;
    }
    static void addBandSw(OceanGrid g, int j, double swWm2) {
        if (!Double.isFinite(swWm2)) return;
        int b = (int) ((Math.toDegrees(g.latAt(j)) + 90.0) / 10.0);
        if (b < 0) b = 0;
        if (b > 17) b = 17;
        LAST_BAND_SW[b] += swWm2 * g.cellAreaM2(j);
    }
    static void addBandFlux(OceanGrid g, int j, double qWm2) {
        if (!Double.isFinite(qWm2)) return;
        int b = (int) ((Math.toDegrees(g.latAt(j)) + 90.0) / 10.0);
        if (b < 0) b = 0;
        if (b > 17) b = 17;
        double a = g.cellAreaM2(j);
        LAST_BAND_Q[b] += qWm2 * a;
        LAST_BAND_AREA[b] += a;
    }
    /** 最近一次 `iceSurfaceFlux` 给出的冰底导热 [W/m²]（正 = 海洋失热）。诊断用。 */
    public static double LAST_ICE_BASE_FLUX = 0.0;
    /** A2 诊断：冰底导热累计施加到水里的降温量（K·cos）；0 = 那条路径一次都没执行。 */
    public static double lastIceBaseSinkK = 0.0;
    public static double LAST_ML_ADV_MAX = 0.0;
    public static double LAST_ML_WBASE_MAX = 0.0;
    /** A-ekman：解析埃克曼 w / 输送；ML 只用埃克曼分量，不混入正压/斜压。 */
    public static double[] EK_W = null;
    public static double[] EK_MX = null, EK_MY = null;

    /**
     * ★ 2026-11-03（stage 1）：表面混合层盐收支，替换 dz0 的 a0 扩散平衡。
     * 方程 rho h dS/dt = -S Fw - rho h adv + rho KV (Sb-S)/delta（设计稿 §3.1）。
     * 默认关；A/B 用 NMLS=1。总盐仍由 solveSalinity 的 corr 收口。
     */
    public static boolean ML_SALT_ON = true;

    /**
     * ★ 2026-11-03（stage 3）：T 求解内冰点 active-set（T≥Tf(S)，全水柱）。
     * 默认关；A/B 用 NFREEZE=1。潜热/盐析记账暂未并入（先验证约束本身）。
     */
    public static boolean FREEZE_ACTIVE_ON = true;

    /**
     * ★ 2026-11-04（A6 质量档评估）：两个"迭代深度"旋钮。
     *
     * <p>架构 §8 的 FAST 档写的是 "outer 1、substeps 15"，对应这里的两个数。
     * <b>默认保持现行值（3 / 30）⟹ 逐位不变</b>；把它们调小是**换解**，不是优化，
     * 所以必须先实测影响面（`NQUALITY`）再谈是否用于生产。
     *
     * <ul>
     *   <li>{@link #OUTER_MAX}：每季内"表面 bulk 根 ↔ 内部 T"的外层次数。A1 实测残差
     *       outer=1 → 4.4e-3、outer=2 → 1.0e-4、最后一遍 → 4.0e-6（K）。</li>
     *   <li>{@link #SUBSTEPS}：prognostic T/S 每季的显式子步数（30 ⟹ Δt=1 天；15 ⟹ Δt=2 天）。</li>
     * </ul>
     */
    /**
     * ★ 2026-11-04（A6 实测）：**3 → 1**。`NQUALITY` 两步测量：
     * <ul>
     *   <li>单次求解：(3,30) 63 s / (2,30) 44 s / (1,30) 44 s，三者**逐位相同**；</li>
     *   <li>生产耦合路径（3 次求解）：(3,30) 151 s vs (1,30) 134 s，同样**逐位相同**
     *       （max|dT|=0、max|dSST|=0、max|dh|=0、dMOC=0）。</li>
     * </ul>
     * ⟹ 第 2/3 遍外层是**冗余工作**（从收敛态再解一次得到同一个解），去掉它不改变任何数值。
     * 这是"实现层面优化、数值逐位不变"（2026-10-24 用户裁决）允许的那一类。
     */
    public static int OUTER_MAX = 1;
    /**
     * 每季 prognostic 子步数。**保持 30**：实测 30 → 15 会改解
     * （max|dT| 1.204 K、max|dSST| 0.403 K、max|dh| 170 m），不是优化，是换模型。
     * 架构 §8 的 "FAST 档（substeps 15）" 因此**不能用于生产**。
     */
    public static int SUBSTEPS = 30;

    /**
     * ★ 2026-11-09（阶段 3 / A5）：一季的物理秒数。由 {@link StaticOceanSolver} 按
     * {@code DAYS_PER_YEAR*86400/nseas} 设置。
     *
     * <p>旧版把每季硬编码成 30 天 ⟹ 4 季“一年”只有 120 天，热/盐/冰的年积分少 3.04×。
     * 这是时间轴口径错误，不是调参。
     */
    public static double SEASON_SECONDS = 30.0 * 86400.0;

    /**
     * ★ 2026-11-11：**一季对应的子步数**（纯函数，不再依赖可变字段 {@link #SUBSTEPS}）。
     *
     * <p>为什么必须有：{@code SUBSTEPS} 是在 {@code StaticOceanSolver.solve()} 里按季长改写的
     * （默认 30 ⟶ 4 季时变成 92）。而 {@code StaticOceanProduction.solveFlagsHash()} 读的是这个字段
     * ⟹ **求解前与求解后算出的指纹不同** ⟹ 第二次调用必然重建，磁盘缓存永远命不中
     * （实测 NCACHEDISK：PASS2 仍走 compute，274 s vs 266 s，加速 1.0×）。
     * <p>这不是缓存本身的错，是"指纹读了一个会被求解改写的量"——A6 的"缓存键漏了输入"同类。
     */
    public static int substepsFor(int nseas) {
        double sec = WorldContract.DAYS_PER_YEAR * 86400.0 / Math.max(1, nseas);
        return Math.max(30, (int) Math.ceil(sec / 86400.0));
    }

    /** ★ 2026-11-07（R3）：显式通量平流允许的最大库朗数。 */
    public static double CFL_MAX = 0.5;
    /**
     * ★★ 2026-12-11（F-3，A0-①/②）：**这不是"上限"，是"失败阈值"**。
     *
     * <p>旧写法 `steps = min(need, CFL_MAX_STEPS)` 会在需要更多子步时**静默截断**，
     * 于是仍然 CFL 违规、结果照样指数放大 —— 与 `if (W<0) W=0` 同一类"用钳位掩盖非法状态"。
     * A0-② 写得很清楚：判据（这里是 dt 的稳定限）推导出来的界过不去，结论只能是
     * **"当前分辨率/积分格式不足以定解"**，不许放宽容差。
     *
     * <p>⟹ 超过这个数就**抛异常**（与冰输运的 `ICE_CFL_TOO_LARGE` 同构）：
     * 需要 800 个子步意味着一季的 dt < 1e4 s，那是**状态非法**，不是"算得慢"。
     */
    public static int CFL_MAX_STEPS = 800;

    /**
     * ★ 2026-11-07（R3）：显式通量平流的 CFL 速率 [1/s]：
     * max(|uF|/dx + |vF|/dy + |wF|/dz)；要求 dt &lt;= CFL_MAX/rate。
     *
     * <p>为什么需要：SUBSTEPS=30 对应 dt=1 天。v1 的 w 被 W_MAX(1e-4) 限幅，CFL_z ~ 0.17；
     * R3 的 w 来自连续方程（耦合实测 6e-3 m/s），CFL_z = 6e-3*86400/50 ~ 10
     * ⟹ 显式垂直平流直接不稳定。这是**数值稳定性**要求，不是调参。
     */
    public static double cflRate(OceanGrid g, OceanState st) {
        int nx = g.nx, ny = g.ny;
        double rate = 0.0;
        CFL_IJ = "-"; CFL_VAL = Double.NaN; CFL_KIND = "-";
        for (int j = 1; j < ny - 1; j++)
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int wl = g.wetLayers[g.idx(i, j)];
                for (int k = 0; k < wl; k++) {
                    int q = st.idx(i, j, k);
                    double dz = g.dz[k];
                    double adv = Math.abs(st.uF[q]) / g.dx
                               + Math.abs(st.vF[q]) / g.dy
                               + Math.abs(st.wF[q]) / dz;
                    // ★★ 2026-12-11（F-3）：**扩散也必须进 CFL**。旧 cflRate 只算平流，
                    //   而显式扩散的稳定限是 dt <= dx²/(2·kh) ⟹ rate 要加 2·kh/dx² + 2·kv/dz²。
                    //   实测（NANTRACE）：只修平流仍炸，扩散项是漏掉的那一半。
                    double kh = khAt(g, k);
                    double kv = kvAt(g, st, i, j, k);
                    double diff = 2.0 * (kh / (g.dx * g.dx) + kv / (dz * dz));
                    double rr = adv + (Double.isFinite(diff) ? diff : Double.POSITIVE_INFINITY);
                    if (rr > rate) {
                        rate = rr;
                        CFL_IJ = i + "," + j + ",k=" + k;
                        CFL_VAL = rr;
                        CFL_KIND = (Double.isFinite(adv) && Double.isFinite(diff) && adv >= diff) ? "adv" : "diff";
                    }
                }
            }
        return rate;
    }

    /** 按 CFL 把子步数抬到够用（不降低调用方给的下限）。 */
    /** ★ 2026-12-08（诊断臂，默认 false）：打印每季的 CFL 需求与峰值速度。 */
    public static boolean STIFF_DIAG = Boolean.getBoolean("eoh.stiff_diag");
    /** ATMOPURE 探针计数（-Deoh.atmopure）。 */
    static int ATMOPURE_N = 0;
    /** 冰 CFL 峰值出现的位置（诊断）。 */
    public static String CFL_IJ = "-";
    public static double CFL_VAL = Double.NaN;
    public static String CFL_KIND = "-";

    private static double maxAbs(double[] a) {
        if (a == null) return Double.NaN;
        double m = 0;
        for (double v : a) if (Double.isFinite(v)) m = Math.max(m, Math.abs(v));
        return m;
    }

    public static int cflSteps(OceanGrid g, OceanState st, double seconds, int minSteps) {
        double rate = cflRate(g, st);
        int steps = Math.max(1, minSteps);
        if (rate > 0.0) {
            int need = (int) Math.ceil(seconds * rate / CFL_MAX);
            if (need > steps) {
                // ★★ 2026-12-11（F-3）：**不截断**。需要超过失败阈值 ⟹ 状态非法，抛异常。
                if (need > CFL_MAX_STEPS) {
                    throw new IllegalStateException(String.format(java.util.Locale.ROOT,
                        "CFL_STEPS_TOO_LARGE need=%d threshold=%d rate=%.4e 1/s dt=%.4e s at=%s kind=%s "
                        + "(dt_needed=%.4e s; 这意味着状态非法，不是算得慢 -- A0-2)",
                        need, CFL_MAX_STEPS, rate, seconds, CFL_IJ, CFL_KIND,
                        seconds / Math.max(1, need)));
                }
                steps = need;
            }
        }
        if (STIFF_DIAG) {
            double mu = 0, mv = 0;
            for (int j = 0; j < g.ny; j++)
                for (int i = 0; i < g.nx; i++) {
                    if (!g.isWet(i, j)) continue;
                    int wl = Math.min(g.nz, g.wetLayers[g.idx(i, j)]);
                    for (int k = 0; k < wl; k++) {
                        int q = st.idx(i, j, k);
                        mu = Math.max(mu, Math.abs(st.u[q]));
                        mv = Math.max(mv, Math.abs(st.v[q]));
                    }
                }
            System.out.println("STIFF ny=" + g.ny + " zSeam=" + g.zSeam + " rate=" + rate
                    + " seconds=" + (long) seconds + " steps=" + steps
                    + " maxU=" + mu + " maxV=" + mv);
            System.out.flush();
        }
        return steps;
    }

    /**
     * ★ 2026-11-03（stage 4）：T 用季节内 prognostic flux-form，替代稳态 BiCGSTAB。
     * 默认关；A/B 用 NPROGT=1。
     */
    public static boolean PROGNOSTIC_T_ON = true;

    /**
     * ★ 2026-12-08（诊断臂，默认关）：冻结混合层深度（不再由 ML 重写 / MLD 判据改写）。
     *
     * <p>用途：判定 M 不可微的主因是不是 ML 参数化（实测 mld 是残差敏感度的最大贡献块，
     * 且它的年变化高达 1700 m）。打开后 MLD 保持输入值，只用于 A/B，绝不能作生产配置。
     */
    public static boolean ML_FREEZE = false;

    /**
     * ★ 2026-12-09（诊断臂，默认 0 = 关）：给混合层深度设上限（米），0 表示不设。
     *
     * <p>用途（P1-7b）：判定「平衡态上层 2 km 无层结」是 (a) h 深 ⟹ ML 混合抹平 ⟹ h 更深 的正反馈，
     * 还是 (b) 外部强迫太弱。把 hNew 钳在 e.g. 200 m 跑几年：若层结重建 ⟹ (a)；若仍弱 ⟹ (b)。
     * <p>**不是**物理常数、**不是**可调参数：只在探针里用，绝不进生产配置。
     */
    public static double ML_H_CAP_M = 0.0;

    /**
     * 混合层底判据：密度跳变 0.03 kg/m³（de Boyer Montégut et al. 2004, JGR 109 C12003；
     * Holte &amp; Talley 2009）。
     * <p>★ 2026-11-02：h 改为 Kraus–Turner 卷吸方程的**时间积分**（见 updateMixedLayer），
     * 不再用"B&lt;0 就 h=hLimit"的瞬时整柱对流。多年循环由 StaticOceanSolver 负责。
     */
    public static final double MLD_JUMP_KGM3 = 0.03;

    /**
     * 垂直平流的迎风离散（k 向下增大；w>0 = 上升，上游在下方 k+1）。
     * <p>与水平两项同口径：{@code w * dT/dz} 的迎风形式，不是通量形式。
     */
    public static double advZ(OceanState st, int i, int j, int k, double t, double dz) {
        if (!VERTICAL_ADVECTION_ON || k <= 0) return 0.0;
        double w = st.w[st.idx(i, j, k)];
        if (w == 0.0) return 0.0;
        double tUp = st.t[st.idx(i, j, k - 1)];                       // 上方（k-1）
        // ★ 2026-11-04：海底以下（k+1 ≥ wetLayers）是干格，数组里是 0；
        //   旧式只看 k+1 < nz ⟹ 在海底读 0 ⟹ 稳态/时间步都会把 T/S 抽干（实测 S→0.84）。
        double tDn = (k + 1 < st.grid.nz && k + 1 < st.grid.wetLayers[st.grid.idx(i, j)])
                   ? st.t[st.idx(i, j, k + 1)] : t;  // 下方（k+1；海底以下零梯度）
        return w >= 0.0 ? w * (t - tDn) / dz : w * (tUp - t) / dz;
    }

    /** 对角线里对应 |w|/dz 的那一项（与 {@link #advZ} 成对使用）。 */
    public static double advZDiag(OceanState st, int i, int j, int k, double dz) {
        if (!VERTICAL_ADVECTION_ON || k <= 0) return 0.0;
        return Math.abs(st.w[st.idx(i, j, k)]) / dz;
    }

    private AdvectionDiffusionSolver() {}

    public static final class Result {
        public final int iterations;
        public final double residual;
        Result(int iterations, double residual) {
            this.iterations = iterations; this.residual = residual;
        }
    }

    /**
     * ★ 2026-11-09（阶段 2）：只做冷启动的 S 兜底，**不再把整列 T 重置成表层温度**。
     *
     * <p>旧版对 {@code k=0..nz-1} 执行 {@code st.t[q]=ts}——这是 P0-1/P0-3 的“全柱重置”
     * 语义，任何调用方都会把深层结构抹掉。T 的初值由 {@link StaticOceanSolver} 的冷启动
     * 剖面给出；表层 Dirichlet 只作用在 k=0（见 {@link #solve(OceanGrid,OceanState,double[],int)}）。
     */
    public static void init(OceanGrid g, OceanState st, double[] surfaceT) {
        int nx = g.nx, ny = g.ny;
        for (int j = 0; j < ny; j++)
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                for (int k = 0; k < g.nz; k++) {
                    int q = st.idx(i, j, k);
                    if (st.s[q] == 0.0) st.s[q] = 35.0;
                }
            }
    }

    /**
     * 局地埃克曼抽吸/沿岸辐散 w_E [m/s]；正=上升。只读风应力与网格，纯函数（除诊断静态）。
     * <p>M_E=taper*τ_N/(ρ f_eff)，M_N=−taper*τ_E/(ρ f_eff)；到陆的面取 0（法向无通量）。
     * <p>方向：windStressZ 是 world +z；northSign=sign(latOf(zW+dz)−latOf(zW−dz)) 转北向。
     */
    static double[] ekmanUpwelling(OceanGrid g, SeaSurfaceForcing f, double theta) {
        int nx = g.nx, ny = g.ny, n2 = nx * ny;
        double[] tx = new double[n2], tz = new double[n2];
        for (int j = 1; j < ny - 1; j++)
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int q = j * nx + i;
                tx[q] = f.windStressX((int) Math.round(g.xOf(i)), (int) Math.round(g.zOf(j)), theta);
                tz[q] = f.windStressZ((int) Math.round(g.xOf(i)), (int) Math.round(g.zOf(j)), theta);
            }
        double[] mx = new double[n2], my = new double[n2];
        for (int j = 1; j < ny - 1; j++)
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int q = j * nx + i;
                double lat = g.latAt(j);
                double f0 = WorldContract.coriolis(lat);
                double af = Math.abs(f0);
                double taper = af < EKMAN_F_MIN ? af / EKMAN_F_MIN : 1.0;
                double fs = af < EKMAN_F_MIN ? (f0 < 0.0 ? -EKMAN_F_MIN : EKMAN_F_MIN) : f0;
                // ★ 2026-12-07（世界定义 v1 · 4→2）：用【该行自己的 z】，不再把纬度映射回生产支。
                //   整周网格的下行支（MAX_D < z < 3·MAX_D）真实 northSign = -1，旧写法恒给 +1。
                int zW = (int) Math.round(g.zOf(j));
                double latP = Math.toDegrees(WorldContract.latOf(zW + 1000));
                double latM = Math.toDegrees(WorldContract.latOf(zW - 1000));
                double northSign = Math.signum(latP - latM);
                if (northSign == 0.0) northSign = 1.0;
                double tauN = northSign * tz[q];
                double tauE = tx[q];
                mx[q] = taper * tauN / (RHO0 * fs);
                my[q] = -taper * tauE / (RHO0 * fs);
            }
        double[] w = new double[n2];
        double max = 0.0, sum = 0.0;
        int up = 0, cnt = 0;
        for (int j = 1; j < ny - 1; j++)
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int q = j * nx + i;
                double mxE = g.isWet(g.eastOf(i), j) ? 0.5 * (mx[q] + mx[g.idx(g.eastOf(i), j)]) : 0.0;
                double mxW = g.isWet(g.westOf(i), j) ? 0.5 * (mx[q] + mx[g.idx(g.westOf(i), j)]) : 0.0;
                double myN = g.isWet(i, j - 1) ? 0.5 * (my[q] + my[g.idx(i, j - 1)]) : 0.0;
                double myS = g.isWet(i, j + 1) ? 0.5 * (my[q] + my[g.idx(i, j + 1)]) : 0.0;
                double we = (mxE - mxW) / g.dx + (myN - myS) / g.dy;
                w[q] = we;
                if (Math.abs(we) > max) max = Math.abs(we);
                sum += we; cnt++;
                if (we > 0.0) up++;
            }
        LAST_W_EK_MAX = max;
        LAST_W_EK_MEAN = cnt > 0 ? sum / cnt : 0.0;
        LAST_W_EK_UPWELL_CELLS = up;
        LAST_W_EK_CELLS = cnt;
        return w;
    }

    /** 局地埃克曼输送 M_E/M_N [m²/s]（A 方案用；与 v1 的 ekmanUpwelling 同一公式，只是返回输送而不是 w）。 */
    static double[][] ekmanTransport(OceanGrid g, SeaSurfaceForcing f, double theta) {
        int nx = g.nx, ny = g.ny, n2 = nx * ny;
        double[] tx = new double[n2], tz = new double[n2];
        for (int j = 1; j < ny - 1; j++)
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int q = j * nx + i;
                tx[q] = f.windStressX((int) Math.round(g.xOf(i)), (int) Math.round(g.zOf(j)), theta);
                tz[q] = f.windStressZ((int) Math.round(g.xOf(i)), (int) Math.round(g.zOf(j)), theta);
            }
        double[] mx = new double[n2], my = new double[n2];
        for (int j = 1; j < ny - 1; j++)
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int q = j * nx + i;
                double lat = g.latAt(j);
                double f0 = WorldContract.coriolis(lat);
                double af = Math.abs(f0);
                double taper = af < EKMAN_F_MIN ? af / EKMAN_F_MIN : 1.0;
                double fs = af < EKMAN_F_MIN ? (f0 < 0.0 ? -EKMAN_F_MIN : EKMAN_F_MIN) : f0;
                // ★ 2026-12-07（世界定义 v1 · 4→2）：用【该行自己的 z】，不再把纬度映射回生产支。
                //   整周网格的下行支（MAX_D < z < 3·MAX_D）真实 northSign = -1，旧写法恒给 +1。
                int zW = (int) Math.round(g.zOf(j));
                double latP = Math.toDegrees(WorldContract.latOf(zW + 1000));
                double latM = Math.toDegrees(WorldContract.latOf(zW - 1000));
                double northSign = Math.signum(latP - latM);
                if (northSign == 0.0) northSign = 1.0;
                double tauN = northSign * tz[q];
                double tauE = tx[q];
                mx[q] = taper * tauN / (RHO0 * fs);
                my[q] = -taper * tauE / (RHO0 * fs);
            }
        return new double[][]{mx, my};
    }

    /**
     * A 方案：把埃克曼输送作为三维速度加到 u/v（ML 深度 h 内 M/h，h 以下回流 -M/(H-h)），
     * 再做无散投影；ML 底的 wF 就是埃克曼抽吸/沿岸上升流。无源项、无调参、无 NH/SH。
     */
    static void applyEkmanFlow(OceanGrid g, OceanState st, SeaSurfaceForcing f, double theta) {
        // 诊断：先算解析埃克曼 w（v1 的 LAST_W_EK_*），再算投影后的总 wF（LAST_W_TOTAL_*）。
        EK_W = ekmanUpwelling(g, f, theta);
        double[][] m = ekmanTransport(g, f, theta);
        double[] mx = m[0], my = m[1];
        EK_MX = mx;
        EK_MY = my;
        int nx = g.nx, ny = g.ny;
        for (int j = 1; j < ny - 1; j++)
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int js = j * nx + i;
                double H = g.columnDepthM(i, j);
                double h = Math.max(g.dz[0], Math.min(st.mixedLayerDepth[js], H));
                double below = Math.max(0.0, H - h);
                // 几何边界：内部薄于埃克曼层（H−h<h）时，-M/(H−h) 会快于表层 M/h（非物理）；
                // 浅水/ML 触底不做埃克曼层+回流。这是模型边界，不是可调参数。
                if (below < h) continue;
                double uE = mx[js] / h, vE = my[js] / h;
                double uR = below > 0.0 ? -mx[js] / below : 0.0;
                double vR = below > 0.0 ? -my[js] / below : 0.0;
                int wl = g.wetLayers[g.idx(i, j)];
                for (int k = 0; k < wl; k++) {
                    int q = st.idx(i, j, k);
                    if (g.zCenter[k] < h) { st.u[q] += uE; st.v[q] += vE; }
                    else { st.u[q] += uR; st.v[q] += vR; }
                }
            }
        VelocityProjection.project(g, st, 3000);
        double max = 0.0, sum = 0.0;
        int up = 0, cnt = 0;
        for (int j = 1; j < ny - 1; j++)
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                double H = g.columnDepthM(i, j);
                double h = Math.max(g.dz[0], Math.min(st.mixedLayerDepth[j * nx + i], H));
                int wl = g.wetLayers[g.idx(i, j)];
                int kb = 0;
                double zc = 0.0;
                while (kb < wl - 1 && zc + 0.5 * g.dz[kb] <= h) { zc += g.dz[kb]; kb++; }
                if (kb <= 0) continue;
                double wb = st.wF[st.idx(i, j, kb - 1)];
                if (Math.abs(wb) > max) max = Math.abs(wb);
                sum += wb; cnt++;
                if (wb > 0.0) up++;
            }
        LAST_W_TOTAL_MAX = max;
        LAST_W_TOTAL_MEAN = cnt > 0 ? sum / cnt : 0.0;
    }

    /**
     * 通量边界：表面不再固定 T，而由 Qnet(Ts) = -Kv dT/dz 决定。
     * 外层固定点：解一次 Dirichlet T -> 用 T1 与 Qnet 更新 Ts -> 再解。
     */
    /**
     * ★ P4 标准路线（2026-12-15）：每季一次的 **FW_WATER** 淡水场，扣全球均值，供速度投影施加表面体积通量。
     * 内容：P−E+runoff − 落在冰上的雪（有效淡水）+ 上一季雪/冰清理水（snowMeltFlux）
     * + 上一季雪冰热力融水（iceFreshFlux）。海水冰 4 psu 交换（iceSaltFlux）不在这里，仍留在 S 源项。
     * 本数组同时是 PrognosticSalinity 诊断/表面淡水账的共享副本（P4 §10.1 的 shared preparation）。
     * 消费后 snowMeltFlux / iceFreshFlux 清零，避免下一季再次记账。
     */
    public static double[] FW_SURF_SEASON = null;

    static void prepareSeasonFreshwater(OceanGrid g, OceanState st, SeaSurfaceForcing f, double theta) {
        prepareSeasonFreshwater(g, st, f, theta, null);
    }

    private static void prepareSeasonFreshwater(OceanGrid g, OceanState st, SeaSurfaceForcing f,
                                                 double theta, SnowPartition snow) {
        int nx = g.nx, ny = g.ny;
        if (FW_SURF_SEASON == null || FW_SURF_SEASON.length != nx * ny) FW_SURF_SEASON = new double[nx * ny];
        java.util.Arrays.fill(FW_SURF_SEASON, 0.0);
        IceObserver observer = iceObserver();
        if (observer != null) observer.beforeFreshwater(st);
        double sum = 0.0, wsum = 0.0;
        for (int j = 1; j < ny - 1; j++)
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int js = j * nx + i;
                // 基础淡水：P−E+runoff，SNOW_ON 时扣除落在冰上的雪（effectiveFreshwater 已含）。
                double v = effectiveFreshwaterKgM2S(f, st, i, j, theta, snow);
                // SNOW_ON=false 时 effectiveFreshwater 不消费清理淡水；标准 FW_WATER 仍需把这部分带走。
                if (!SNOW_ON) {
                    v += st.snowMeltFlux[js];
                    st.snowMeltFlux[js] = 0.0;
                }
                // 雪冰热力融水（0 psu）由独立雪冰状态给出，走淡水投影而不是 S 的盐源。
                v += st.iceFreshFlux[js];
                st.iceFreshFlux[js] = 0.0;
                FW_SURF_SEASON[js] = v;
                double w = Math.max(0.05, g.cosLat(j));
                sum += v * w;
                wsum += w;
            }
        double mean = wsum > 0.0 ? sum / wsum : 0.0;
        SurfaceAudit audit = surfaceAudit();
        if (audit != null) audit.removed += sum * g.dx * g.dy * SEASON_SECONDS;
        if (observer != null) observer.freshwater(st, FW_SURF_SEASON, snow == null ? null : snow.rate, mean);
        for (int j = 1; j < ny - 1; j++)
            for (int i = 0; i < nx; i++)
                if (g.isWet(i, j)) FW_SURF_SEASON[j * nx + i] -= mean;
        VelocityProjection.FW_SURF = FW_SURF_SEASON;
    }

    public static Result solveFluxBoundary(OceanGrid g, OceanState st, SeaSurfaceForcing f, double theta,
                                           int maxIter, int outerMax) {
        if (Boolean.getBoolean("f3.utrace")) f3MaxU("entry", st, g);
        StaticOceanSolver.profStart(4);
        boolean partition = PHASE2 && SNOW_ON && BULK_ICE_THERMO_STEP_ON && !SURFACE_FLUX_COUPLED;
        SnowPartition snowfall = partition ? new SnowPartition(g.nx * g.ny) : null;
        if (partition && !st.itd.hasThermoState()) {
            if (!st.itd.initialized) st.itd.initFromState(st);
            st.itd.initializeThermoState(BulkIceThermo.brineFreezingKelvin(OceanConstants.S_ICE_BULK),
                    BulkIceThermo.T_ZERO_C);
        }
        prepareSeasonFreshwater(g, st, f, theta, snowfall);
        java.util.Arrays.fill(st.bulkIceWaterFlux, 0.0);
        java.util.Arrays.fill(st.bulkIceSaltFlux, 0.0);
        java.util.Arrays.fill(st.bulkIceEnthalpyFlux, 0.0);
        if (BULK_ICE_THERMO_STEP_ON && !st.itd.hasThermoState()) {
            if (!st.itd.initialized) st.itd.initFromState(st);
            st.itd.initializeThermoState(
                    BulkIceThermo.brineFreezingKelvin(OceanConstants.S_ICE_BULK),
                    BulkIceThermo.T_ZERO_C);
        }
        StaticOceanSolver.profStop(4);
        if (Boolean.getBoolean("f3.utrace")) f3MaxU("afterFW", st, g);
        int nx = g.nx, ny = g.ny;
        double _traceIn = STATE_TRACE ? sumT(st) : 0.0;   // A3 诊断臂（默认关）
        int _seasonIdx = ICE_CALL_N++;
        // ★★ 2026-12-06（M 纯函数化，A3-④ 直接修，不设开关）：
        //   冰面温度 / 冰底热通量是**逐格暂存量**，原实现跨季、跨调用一直保留 ⟹
        //   年映射不是 x 的纯函数（实测两次调用差 1.3e4、T 差 3.4 K、冰厚差 15.7 m）。
        //   每季入口归位后，两次调用逐位相同（PURE_RESET 实测 0.000e+00）。
        LAST_ICE_SURFACE_TEMP = Double.NaN;
        LAST_ICE_BASE_FLUX = 0.0;
        // ★ 2026-12-11（P21-b 账本）：季初冰体积快照 —— 用来把「记账的冰量交换」与「真实的冰体积变化」对账。
        //   为什么必须在这一层对账：`iceSaltFlux` 是**逐格季净热力变化**，而冰还会被输运/清理搬走；
        //   两者只要有一处没同源，海盐的源项就与真实的冰量变化脱钩（P21 的 net/abs=0.80 就是这么来的）。
        double[] iceVolSeasonStart = st.iceThickness.clone();
        java.util.Arrays.fill(st.snowToIceSeason, 0.0);   // 本季雪冰形成计数（与 P28 Stage B 同口径）
        double _clnAtEntry = ICE_DV_CLEANUP;
        if (ICE_LEDGER_DBG) {
            double bulk = 0.0, cat = 0.0;
            for (int js = 0; js < st.iceThickness.length; js++) {
                bulk += st.iceThickness[js];
                for (int c = 0; c < st.itd.volume.length; c++) cat += st.itd.volume[c][js];
            }
            System.out.println(String.format(java.util.Locale.ROOT,
                    "ICELEDGER entry initialized=%b sumBulk=%.6e sumCat=%.6e", st.itd.initialized, bulk, cat));
        }
        // ★ 2026-11-17（F1 取证）：每次调用重新累计（纯诊断，不影响数值）。
        //   ⚠ 2026-11-17 修：原来只重置 IN/DELIVERED，EXPECT/EXPECT_CLEAN/ERR 跨调用累加，
        //   使 del/expect 出现 46× 的假象（比 3.8e-15 仍有效，因为分子分母同一集合）。
        LAST_SURF_HEAT_IN_J = 0.0;
        LAST_SURF_HEAT_EXPECT_J = 0.0;
        LAST_SURF_HEAT_DELIVERED_J = 0.0;
        LAST_SURF_HEAT_EXPECT_CLEAN_J = 0.0;
        LAST_SURF_HEAT_ERR_J = 0.0;
        // ★ 2026-11-02（甲）：surfaceT 从【当前海温】续起，而不是每次从大气气候值重置。
        // 否则季节循环没有海洋热记忆：每季都从同一个 oceanBaseK 冷启动。
        double[] surfaceT = new double[nx * ny];
        for (int j = 0; j < ny; j++)
            for (int i = 0; i < nx; i++)
                surfaceT[j * nx + i] = g.isWet(i, j)
                        ? st.t[st.idx(i, j, 0)]
                        : Atmosphere.oceanBaseK(g.latAt(j));
        // ★ 2026-11-03（stage 2）：冰覆盖的单一来源 = state.iceFraction。
        // 从当前表层 T 初始化（仍是 OceanConstants.iceFraction 解析式，Petoukhov 2000）；
        // 下游净热/反照率/诊断统一读这个状态，不再各自重算。
        for (int j = 1; j < ny - 1; j++)
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                // ★ 2026-11-09（阶段 3）：冰分数按冰厚连续化，而不是 0/1 二值。
                //   二值在冰缘造成反照率跳变 ⟹ 年际翻转（实测 58.8°N 表层年际 ΔT=5.28 K）。
                //   参考厚度用 Radiation.H_ICE_REF（UCAR 484 的 0.5 m，不是新常数）。
                if (!ICE_STATE_V2) {
                    st.iceFraction[j * nx + i] = 1.0;   // 2026-11-28：有体积即铺满（去掉 H_ICE_REF 面积闭合，A0-①）
                } else if (st.iceThickness[j * nx + i] > 0.0
                        && st.iceFraction[j * nx + i] <= 0.0) {
                    // V2 面积是预报量；只有“有体积但面积为 0”的旧状态/新冰才补初值。
                    // A-1: 补初值也必须连续（不能一次铺满）。
                    st.iceFraction[j * nx + i] = iceAreaFromVolume(st.iceThickness[j * nx + i]);
                }
            }
        double res = 0.0;
        int outer = 0;
        for (; outer < outerMax; outer++) {
            // ★ 2026-11-07（R3）：动量来源二选一（R3 = 稳态 3D 动量平衡；关 = v1 热成风）。
            StaticOceanSolver.profStart(5);
            if (R3Momentum.ON) R3Momentum.applyToState(g, st);
            else BaroclinicFlow.apply(g, st);
            StaticOceanSolver.profStop(5);
            if (Boolean.getBoolean("f3.utrace")) f3MaxU("afterMomentum", st, g);
            // ★ 2026-11-07 A 方案：三维埃克曼速度 + 投影（只在 on 时；off 逐位不变）。
            if (EKMAN_UPWELL_ON) applyEkmanFlow(g, st, f, theta);
            // G1: buoyancy-driven overturning from the seasonal WMT streamfunction.
            WaterMassTransformation.applyG1(g, st, f, theta, 40);
            // ★ 2026-11-02：不再 init(g, st, surfaceT)！那会把整列 T 重置成表层值，
            // 每季把深层结构抹掉一次——3D 解不能用"均匀表层温度"当初始猜测。
            // BiCGSTAB 直接以当前 T 为初值。
            // ★ 2026-11-02：穿透短波作为【稳态源项】进入 T 方程（不再是每季 += dt 的阶梯）。
            double[] src = shortwaveSource(g, st, f, theta);
            SurfaceAudit observation = surfaceAudit();
            if (observation != null) observation.deepSource(g, st, src, SEASON_SECONDS);
            // ★ 2026-11-17（P3 第 5c）：KPP 的面系数必须在有 f 的地方准备。
            //   只在 ON 时调用 ⟹ 默认 OFF 时生产路径完全不变（连一次额外求值都没有）。
            if (KppBoundaryLayer.ON) KppBoundaryLayer.prepareColumnKt(g, st, f, theta);
            boolean syncTS = P2_SYNC_T_SURFACE && PHASE2 && PROGNOSTIC_T_ON && !SURFACE_FLUX_COUPLED;
            double br = 0.0;
            if (!syncTS) {
                if (PROGNOSTIC_T_ON) {
                    if (Boolean.getBoolean("f3.trace")) f3Scan("beforeT", st, nx, ny);
                    StaticOceanSolver.profStart(6);
                    br = PrognosticT.run(g, st, surfaceT, src, SEASON_SECONDS, SUBSTEPS);
                    StaticOceanSolver.profStop(6);
                    if (Boolean.getBoolean("f3.trace")) f3Scan("afterT", st, nx, ny);
                    if (STATE_TRACE) stateTrace(-1.0, st);   // 标记：T 步刚结束（默认关）
                } else if (FREEZE_ACTIVE_ON) {
                    br = BiCGSTABT.solveWithFreezing(g, st, surfaceT, src, Math.min(maxIter, 2000), 1.0e-6);
                } else {
                    br = BiCGSTABT.solve(g, st, surfaceT, src, Math.min(maxIter, 2000), 1.0e-6);
                }
                // ★ 2026-11-09（阶段 2）：删掉"全柱重置"兜底。br>1 K 在冻结钳制下是正常量级，
                //   不能当数值失败；非有限才记 WARN，绝不重置状态。
                if (!Double.isFinite(br)) {
                    System.out.println("WARN PROGNOSTIC_T_NONFINITE br=" + br);
                }
            }
            double dt = SEASON_SECONDS;
            res = 0.0;   // ★ 2026-11-02：原来这一行在表面更新【之后】，且循环里从未再赋值。
            // Apply the exact seasonal partition once, not once per chunk or outer iteration.
            if (partition && outer == 0) {
                for (int j = 1; j < ny - 1; j++)
                    for (int i = 0; i < nx; i++)
                        if (g.isWet(i, j)) snowfall.deposit(st, j * nx + i, dt);
            }
            if (syncTS) {
                // ★ 2026-12-15（⑥/B）：T 输运与 phase2 表面步按季内时间块交替；
                //   nChunk=SUBSTEPS（4 季时 92 块 ≈ 每天一块），避免“整季输运完才加表面热”。
                int nChunk = Math.max(1, Integer.getInteger("eoh.p2chunks", Math.max(1, SUBSTEPS)));
                double dtChunk = dt / nChunk;
                boolean snowOnce = Boolean.getBoolean("eoh.p2snowonce");
                if (snowOnce && !partition) {
                    for (int j = 1; j < ny - 1; j++)
                        for (int i = 0; i < nx; i++) {
                            if (!g.isWet(i, j)) continue;
                            int js = j * nx + i;
                            if (!st.itd.initialized) st.itd.initFromState(st);
                            if (!st.fsd.initialized) st.fsd.initFromState(st);
                            st.fsd.reconcile(st, js);
                            addPhase2SeasonSnow(g, st, f, theta, i, j, js, dt);
                        }
                }
                for (int ck = 0; ck < nChunk; ck++) {
                    if (KppBoundaryLayer.ON) KppBoundaryLayer.prepareColumnKt(g, st, f, theta);
                    for (int j = 0; j < ny; j++)
                        for (int i = 0; i < nx; i++)
                            if (g.isWet(i, j)) surfaceT[j * nx + i] = st.t[st.idx(i, j, 0)];
                    StaticOceanSolver.profStart(6);
                    // ★ 同步方案：T 不再在输运步里钳到 Tf（否则会凭空加热、把冻结潜热漏掉）；
                    //   由紧随其后的 phase2 表面步形成/融化冰并处理潜热。
                    br = PrognosticT.runSkipFreezeClamp(g, st, surfaceT, src, dtChunk, 1);
                    StaticOceanSolver.profStop(6);
                    if (!Double.isFinite(br)) {
                        System.out.println("WARN PROGNOSTIC_T_NONFINITE br=" + br);
                    }
                    for (int j = 1; j < ny - 1; j++)
                        for (int i = 0; i < nx; i++) {
                            if (!g.isWet(i, j)) continue;
                            int js = j * nx + i;
                            StaticOceanSolver.profStart(7);
                            if (snowOnce || partition) {
                                phase2SurfaceStepImpl(g, st, f, theta, i, j, js,
                                        Math.max(1.0, st.mixedLayerDepth[js]), dtChunk, ck == 0, false,
                                        outer == 0 ? snowfall : null);
                            } else {
                                phase2SurfaceStepChunk(g, st, f, theta, i, j, js,
                                        Math.max(1.0, st.mixedLayerDepth[js]), dtChunk, ck == 0);
                            }
                            StaticOceanSolver.profStop(7);
                        }
                }
                if (STATE_TRACE) stateTrace(-1.0, st);
            } else {
            for (int j = 1; j < ny - 1; j++)
                for (int i = 0; i < nx; i++) {
                    if (!g.isWet(i, j)) continue;
                    if (SURFACE_FLUX_COUPLED) continue;   // P2: 表面通量改到混合层块内的耦合步
                    int q0 = st.idx(i, j, 0), js = j * nx + i;
                    StaticOceanSolver.profStart(7);
                    boolean hand2 = phase2SurfaceStepImpl(g, st, f, theta, i, j, js,
                            Math.max(1.0, st.mixedLayerDepth[js]), SEASON_SECONDS, true, !partition,
                            outer == 0 ? snowfall : null);
                    StaticOceanSolver.profStop(7);
                    if (hand2) continue;
                    StaticOceanSolver.profStart(8);
                    boolean hand1 = phase1SurfaceStep(g, st, f, theta, i, j, js, Math.max(1.0, st.mixedLayerDepth[js]), SEASON_SECONDS);
                    StaticOceanSolver.profStop(8);
                    if (hand1) continue;
                    double h = Math.max(1.0, st.mixedLayerDepth[js]);
                    double ts = st.t[q0];
                    double ice = Math.max(0.0, Math.min(1.0, st.iceFraction[js]));
                    double open = 1.0 - ice;
                    // ★★ 2026-12-02（P0-7，CICE/MITgcm 两面架构）：**海洋只与开阔水做 bulk 交换**。
                    //   冰覆盖部分的热交换由冰内传导负责（iceSurfaceFlux → LAST_ICE_BASE_FLUX → dSink）。
                    //   旧式把 (sst, 混合反照率) 的 bulk 通量加到【整个格子】⟹ 97% 冰覆盖、h=72 m 仍按裸水
                    //   失热 −208 W/m²（REP_ICECELL 实测）。按 (1−a) 拆分后，冰下海洋只收传导通量。
                    double q = open * f.netHeatFluxWm2((int) Math.round(g.xOf(i)),
                            (int) Math.round(g.zOf(j)), theta, ts, 0.0);
                    double qsw0 = open * f.shortwaveWm2((int) Math.round(g.xOf(i)),
                            (int) Math.round(g.zOf(j)), theta, ts);
                    q = q - qsw0 + qswLayer(qsw0, g.dz, 0);
                    addBandFlux(g, j, q);
                    addBandSw(g, j, qsw0);
                    addBandComp(g, j, f.surfaceFluxComponents((int) Math.round(g.xOf(i)),
                            (int) Math.round(g.zOf(j)), theta, ts, ice));
                    addBandAir(g, j, f.airState((int) Math.round(g.xOf(i)),
                            (int) Math.round(g.zOf(j)), theta));
                    // 半隐式表面通量：Q(T+1)-Q(T) 给 dQ/dT，避免一季 Q*dt/(rho cp h) 过冲。
                    double qT1 = open * f.netHeatFluxWm2((int) Math.round(g.xOf(i)),
                            (int) Math.round(g.zOf(j)), theta, ts + 1.0, 0.0);
                    double qsw1 = open * f.shortwaveWm2((int) Math.round(g.xOf(i)),
                            (int) Math.round(g.zOf(j)), theta, ts + 1.0);
                    double q1 = qT1 - qsw1 + qswLayer(qsw1, g.dz, 0);
                    double dQdT = q1 - q;
                    // ★ 2026-11-02：表层更新加入【稳态通量残差】的内部扩散项。
                    // 旧式只加 Q，没有任何回拉 ⟹ 不是收缩映射（把外层开 3 次会爆）。
                    // 这里用混合层底以下第一个格心 (T_b, delta) 计算 KV 通量；
                    // 步长按扩散稳定限 0.5*h*delta/KV 收紧，避免 h 很小时过冲。
                    double zc = 0.0;
                    int kb = g.nz - 1;
                    for (int k = 0; k < g.nz; k++) {
                        double zk = zc + 0.5 * g.dz[k];
                        if (zk > h) { kb = k; break; }
                        zc += g.dz[k];
                    }
                    double zb = zc + 0.5 * g.dz[kb];
                    double delta = Math.max(0.5 * g.dz[kb], zb - h);
                    double tb = st.t[st.idx(i, j, kb)];
                    // 2026-12-01（用户裁决：删 qEff、不留开关）：深层扩散已在内部算子做，
                    // 这里再减一次就是重复扣（2026-11-30 诊断的结论）；表面更新直接用 q。
                    double qEff = q;
                    double dtS = Math.min(dt, 0.5 * h * delta / KV_DEEP);
                    // ★ 2026-11-09（阶段 3 / A2）/ ★ 2026-11-17（F1 修正）：表面通量加到【顶层格】，再由混合层平均。
                    //   capH = ρc_p·h 是**混合层**的热容面密度（隐式因子 denom 必须用它）；
                    //   但顶层格只有 dz0 厚 ⟹ 顶层增温必须再乘 h/dz0，混合层平均后才等于
                    //   ΔT_ML = dtS·qEff/(capH·denom)，列积分恰好 = dtS·qEff/denom。
                    //   旧式漏乘 h/dz0 ⟹ 列积分只有 (dz0/h)·dtS·qEff/denom。
                    double capH = RHO0 * CP_SEA * Math.max(1.0, h);
                    double denom = 1.0 - dtS * dQdT / capH;
                    double mlToTop = Math.max(1.0, h) / Math.max(1.0, g.dz[0]);
                    st.hTOld[js] = h * ts;
                    double t0f;
                    if (Double.isFinite(denom) && denom > 0.1) {
                        t0f = ts + dtS * qEff * mlToTop / (capH * denom);
                    } else {
                        t0f = ts + dtS * qEff / (RHO0 * CP_SEA * Math.max(1.0, g.dz[0]));
                    }
                    if (!Double.isFinite(t0f)) t0f = ts;
                    // ★ 2026-11-17（F1 L1）：应交付热量；以及"相变前"的顶层温度（冰融格点不参与闭合）。
                    double expectJ = (Double.isFinite(denom) && denom > 0.1)
                            ? dtS * qEff / denom : dtS * qEff;
                    if (QAPP_DIAG) {
                        double ar = g.cellAreaM2(j);
                        QAPP_SUM_J += expectJ * ar;
                        QRAW_SUM_J += q * dtS * ar;
                        QSW_SUM_J += qsw0 * dtS * ar;
                        QSWTOP_SUM_J += qswLayer(qsw0, g.dz, 0) * dtS * ar;
                    }
                    double t0fRaw = t0f;
                    // ★★ 2026-11-12（#2 残余的根因）：这一支**在 ML 冰步之后**又按净通量加热表层，
                    //   而它完全不看冰 —— 于是季末快照里出现「冰 1.6 m、表层 275.2 K」（NICEDYN 实测）。
                            if (t0f > 0.0) {
                        double tfHere = FreezingPoint.kelvin(st.s[q0]);
                        double hi = st.iceThickness[js];
                        double dzEff = Math.max(1.0, g.dz[0]);
                        // ★ 2026-11-19（冰缘不稳）：**冷侧对称**——表层被表面通量冷到冰点以下时，
                        //   超出部分必须结冰把潜热还回来，而不是留到季末再一次性钳制（那会造成
                        //   4–6 K 的过冷、冰厚在 0↔1.7 m 之间摆动）。上方 warm 侧已有对称实现。
                        if (hi > 1.0e-6 && t0f < tfHere) {   // A3-④：冷侧过冷必须结冰，无条件
                            double grow = RHO0 * CP_SEA * dzEff * (tfHere - t0f)
                                    / (OceanConstants.RHO_ICE * OceanConstants.L_FUSION);
                            st.iceThickness[js] = hi + grow;
                            if (ICE_STATE_V2) {
                                // A-1: area grows with the NEW volume only (CICE: ai0new = dV/hfrazilmin).
                                // Thickening existing ice does not spread it.
                                st.iceFraction[js] = Math.min(1.0, st.iceFraction[js]
                                        + Math.max(0.0, grow) / H_FRAZIL_MIN);
                            }
                            LAST_SURF_FREEZE_M += grow;
                            YEAR_SURFFREEZE_M += grow;
                            t0f = tfHere;
                        }
                        if (hi > 1.0e-6 && t0f > tfHere) {
                            double capM = RHO0 * CP_SEA * dzEff * (t0f - tfHere)
                                    / (OceanConstants.RHO_ICE * OceanConstants.L_FUSION);
                            double melted = Math.min(hi, capM);
                            st.iceThickness[js] = hi - melted;
                            t0f -= melted * (OceanConstants.RHO_ICE * OceanConstants.L_FUSION)
                                    / (RHO0 * CP_SEA * dzEff);
                            LAST_BASAL_MELT_M += melted;
                        }
                    }
                    // 注意：这里**不能**简单钳到冰点。2026-11-02 实测：把 200.0 换成 T_FREEZE 后，
                    // 混合层把被钳住的表层温度再平均回整柱，热无法排出 ⟹ T 跑到 334..468 K。
                    // 冰点约束必须与海冰的潜热/盐通量一起做，不能只钳温度。
                    t0f = Math.max(200.0, Math.min(400.0, t0f));
                    // ★ 2026-11-17（F1 L1）：纯诊断，`+=` 不参与任何状态运算 ⟹ 不影响数值。
                    double delJ = RHO0 * CP_SEA * Math.max(1.0, g.dz[0]) * (t0f - ts);
                    if (QCELL_DIAG && QCELL_J != null) {   // P0.4 诊断臂（默认关）
                        // 顶层那一份已含在 qEff 里；**穿透到次层的短波**必须补上，否则 q̄ 系统性偏小
                        QCELL_J[js] += qEff * dtS + Math.max(0.0, qsw0 - qswLayer(qsw0, g.dz, 0)) * dtS;

                    }
                    LAST_SURF_HEAT_IN_J += Math.abs(qEff * dtS);
                    LAST_SURF_HEAT_EXPECT_J += Math.abs(expectJ);
                    LAST_SURF_HEAT_DELIVERED_J += Math.abs(delJ);
                    if (t0f == t0fRaw) {   // 无相变：闭合必须逐格成立
                        LAST_SURF_HEAT_EXPECT_CLEAN_J += Math.abs(expectJ);
                        LAST_SURF_HEAT_ERR_J += Math.abs(delJ - expectJ);
                    }
                    surfaceT[js] = t0f;
                    // ★ 2026-11-18（A3 仪器修复）：这一句**改表层温度但从不记账** ——
                    //   delJ 只是诊断，DeepBudget 里没有对应的 add ⟹ 账本漏掉整笔表面热收支。
                    //   实测（20 年平底）：账本 +14.32 vs 独立漂移 +4.70/+4.81，
                    //   而"账本 − T_ML(+9.22) = +5.10"正好对上漂移 ⟹ ML 的正偏置就是这笔漏记的镜子。
                    //   只在 DeepBudget.ON 时累加，不改任何物理量。
                    if (DeepBudget.ON) {
                        DeepBudget.add(DeepBudget.band(g, j), DeepBudget.T_ML, 0,
                                (t0f - ts) * Math.max(1.0, g.dz[0]) * Math.max(0.05, g.cosLat(j)));
                                CellBudget.addT(CellBudget.T_ML, q0, t0f - ts);
                    }
                    st.t[q0] = t0f;
                }
            }
            for (int j = 1; j < ny - 1; j++)
                for (int i = 0; i < nx; i++) {
                    if (!g.isWet(i, j)) continue;
                    int q0 = st.idx(i, j, 0), q1 = st.idx(i, j, 1);
                    double ts = st.t[q0];
                    int js = j * nx + i;
                    double ice = st.iceFraction[js];
                    double q = f.netHeatFluxWm2((int) Math.round(g.xOf(i)),
                            (int) Math.round(g.zOf(j)), theta, ts, ice);
                    double h = Math.max(1.0, st.mixedLayerDepth[js]);
                    int im = g.westOf(i), ip = g.eastOf(i);
                    int jm = Math.max(1, j - 1), jp = Math.min(ny - 2, j + 1);
                    double hW = st.mixedLayerDepth[j * nx + im], hE = st.mixedLayerDepth[j * nx + ip];
                    double hS = st.mixedLayerDepth[jm * nx + i], hN = st.mixedLayerDepth[jp * nx + i];
                    double du = (st.u[st.idx(ip, j, 0)] - st.u[st.idx(im, j, 0)]) / (2 * g.dx);
                    double dv = (st.v[st.idx(i, jp, 0)] - st.v[st.idx(i, jm, 0)]) / (2 * g.dy);
                    double dhdx = (hE - hW) / (2 * g.dx), dhdy = (hN - hS) / (2 * g.dy);
                    double divHu = h * (du + dv) + st.u[q0] * dhdx + st.v[q0] * dhdy;
                    double tx = f.windStressX((int) Math.round(g.xOf(i)), (int) Math.round(g.zOf(j)), theta);
                    double tz = f.windStressZ((int) Math.round(g.xOf(i)), (int) Math.round(g.zOf(j)), theta);
                    double ustar = Math.sqrt(Math.hypot(tx, tz) / 1025.0);
                    // 混合层底以下第一个格心：KT 的 ΔT 与表层通量都用它（不是 k=1——
                    // h 深时 k=1 还在混合层内部，ΔT=0 会给出虚假的巨大卷吸）。
                    double zc = 0.0;
                    int kb = g.nz - 1;
                    for (int k = 0; k < g.nz; k++) {
                        double zk = zc + 0.5 * g.dz[k];
                        if (zk > h) { kb = k; break; }
                        zc += g.dz[k];
                    }
                    // ★ 2026-11-09（阶段 3 / P0-2+A3）：KT 的分母改用【浮力跳变】，
                    //   而不是温差 + 0.05 K 下限。冰区 ts≈tb=tf 时 dTml 被 0.05 兜住会
                    //   把 K 放大 ~20×、h 一步跳到 hLimit（实测 MLD p99=3,650 m）。
                    //   浮力跳变在无层结/不稳定时 ≤0 ⟹ K=0，不再虚增卷吸。
                    //
                    // ★ 2026-11-23（CJ 报告）：这里**曾是**机制二的候选修法（在 z=h 处插值取 T/S），
                    //   但实测对 RMS 平台**无改善**（y=35：0.0678 vs 0.0684）⟹ 已回退。
                    //   结论：机制二不是"kb 离散选层"。
                    double tbMl = st.t[st.idx(i, j, kb)];
                    double sbMl = st.s[st.idx(i, j, kb)];
                    double ssMl = st.s[q0];
                    double db = WorldContract.GRAVITY
                            * (Thermohaline.ALPHA * (ts - tbMl)
                             - Thermohaline.BETA * (ssMl - sbMl));
                    double rho0 = 1027.8 * (1.0 - Thermohaline.ALPHA * (st.t[q0] - 285.0)
                            + Thermohaline.BETA * (st.s[q0] - 35.0));
                    double hLimit;
                    if (KppBoundaryLayer.ON) {
                        hLimit = Math.max(1.0, KppBoundaryLayer.oblDepth(g, st, i, j));
                    } else {
                        // ★★★★★ 2026-11-23（CI 报告）：**层内线性插值**定位临界密度差所在的深度。
                        //
                        //   旧写法是"扫到某一层超过阈值就把该层的顶取作 hLimit"⟹ hLimit 是
                        //   密度剖面的**阶梯函数**：表面密度缓慢漂移时，它会一次跨过好几层
                        //   （实测 50 → 130 → 210 m），配合 (1 - h/hLimit) 的卷吸限制，
                        //   h 会在贴近旧 hLimit 后被"弹"到新的 hLimit，整层重写成 tbar ⟹
                        //   表层 T 一次掉 0.8–1.3 K（这就是 30 年窗口里 0.11 K RMS 的全部来源）。
                        //
                        //   插值后的 hLimit 是剖面变量的**连续函数**，不引入任何新常数
                        //   （只是在已有阈值 MLD_JUMP_KGM3 上做线性定位）。
                        // ★ 2026-12-09（P1-4 #3）：改用唯一实现 jumpDepthM（先判后加 + 层内插值）。
                        hLimit = Math.max(1.0, jumpDepthM(g, st, i, j, rho0, g.wetLayers[g.idx(i, j)]));
                    }
                    double qsw0h = f.shortwaveWm2((int) Math.round(g.xOf(i)), (int) Math.round(g.zOf(j)), theta, ts);
                    double qeff = q - qsw0h + qswLayer(qsw0h, g.dz, 0);
                    double B = WorldContract.GRAVITY * Thermohaline.ALPHA * qeff / (RHO0 * CP_SEA);
                    // ★ 2026-11-02（KT）：h dh/dt = 2.5u*^3 - 0.5 B h  ⟹  dh/dt = K/h，
                    //   K = (2.5u*^3 - 0.5Bh) / (g α ΔT)。
                    //   K>0 卷吸（受层结因子 1-h/hLimit 限制）；K<0 去卷吸（不受该因子限制）。
                    //   不再有"B<0 ⟹ h=hLimit"的瞬时整柱对流。
                    // ★ 2026-12-09（P1-4 #1）：**db ≤ 0 不是「不卷吸」，而是「卷吸不受能量限制」**。
                    //   混合层底没有稳定层结 ⟹ 搅动这层水不需要克服浮力，混合层只能被
                    //   「第一条稳定界面」限制（= hLimit）。旧写法 K=0 让 h 冻结在 dz0，
                    //   而同一列的 T/S 早已被对流抹平到几百米 ⟹ h 与剖面解耦（实测 62% 贴底、
                    //   其中 74% 的列 Δρ=−0.19、判据深度 ~880 m）。
                    //   注意与 2026-11-02 否决的写法不同：那条是「B<0（表面失热）⇒ h=hLimit」，
                    //   会整柱瞬时对流；这里只在**基底层结已消失**时放开 hLimit，仍受密度判据约束。
                    double K;
                    double hEnt;
                    if (db <= 1.0e-9) {
                        K = 0.0;
                        hEnt = Math.max(h, hLimit);
                    } else {
                        K = (2.5 * ustar * ustar * ustar - 0.5 * B * h) / db;
                        if (K > 0.0) K *= Math.max(0.0, 1.0 - h / hLimit);
                        double h2 = h * h + 2.0 * K * dt;
                        hEnt = Math.sqrt(Math.max(g.dz[0] * g.dz[0], h2));
                    }
                    double hNew = Math.max(g.dz[0], Math.min(hEnt, hLimit));
                    if (ML_H_CAP_M > 0.0 && hNew > ML_H_CAP_M) hNew = ML_H_CAP_M;   // 诊断臂（默认关）
                    // 阶段 3：混合层深度不能超过该列洋底深度（浅海/陆架）
                    double colDepth = g.columnDepthM(i, j);
                    if (hNew > colDepth) hNew = colDepth;
                    if (Boolean.getBoolean("f3.trace") && !Double.isFinite(hNew) && F3_N < 6) {
                        // ★ F-3 临时仪器：混合层深度第一次出 NaN 时，把**全部输入**打出来。
                        F3_N++;
                        System.out.println(String.format(java.util.Locale.ROOT,
                            "F3H i=%d j=%d hNew=%.4e h=%.4e hLimit=%.4e hEnt=%.4e db=%.4e ustar=%.4e B=%.4e colDepth=%.4e wl=%d dz0=%.4e t0=%.4e s0=%.4e",
                            i, j, hNew, h, hLimit, hEnt, db, ustar, B, colDepth,
                            g.wetLayers[g.idx(i, j)], g.dz[0], st.t[q0], st.s[q0]));
                    }
                    // ★ 2026-11-02：res 仍不累计——实测把外层从 1 次改成 3 次会让 v 爆到 2e3 m/s
                    // （表面时间步不是收缩映射）。见交接：这里需要重写表面通量边界，而不是简单开迭代。
                    double dep = 0.0, tsum = 0.0, ssum = 0.0, wsum = 0.0;
                    for (int k = 0; k < g.nz && dep < hNew; k++) {
                        double w = Math.min(g.dz[k], hNew - dep);
                        int qk = st.idx(i, j, k);
                        tsum += st.t[qk] * w; ssum += st.s[qk] * w; wsum += w; dep += g.dz[k];
                    }
                    double tbar = wsum > 0 ? tsum / wsum : st.t[q0];
                    double sbar = wsum > 0 ? ssum / wsum : st.s[q0];
                    if (Boolean.getBoolean("eoh.debugq") && i == 72 && j == 34) {
                        System.out.println("QML theta=" + theta + " h=" + h + " hLimit=" + hLimit
                                + " hNew=" + hNew + " tbar=" + tbar + " ts=" + ts
                                + " q=" + q + " kb=" + kb);
                    }
                    // ★ 2026-11-07 A 方案：三维埃克曼速度 + ML 底卷吸 + 表层水平平流（默认关）。
                    //   体积/热量/盐由 3D 平流闭合；不是源项；无 NH/SH、无调参。
                    if (EKMAN_UPWELL_ON) {
                        int wl = g.wetLayers[g.idx(i, j)];
                        int kb2 = 0;
                        double zc2 = 0.0;
                        while (kb2 < wl - 1 && zc2 + 0.5 * g.dz[kb2] <= hNew) {
                            zc2 += g.dz[kb2];
                            kb2++;
                        }
                        if (kb2 > 0) {
                            double wBase = EK_W != null ? EK_W[js] : 0.0;
                            if (wBase > LAST_ML_WBASE_MAX) LAST_ML_WBASE_MAX = wBase;
                            if (wBase > 0.0) {
                                double tbUp = st.t[st.idx(i, j, kb2)];
                                double sbUp = st.s[st.idx(i, j, kb2)];
                                double frac = Math.min(1.0, wBase * dt / Math.max(1.0, hNew));
                                tbar += frac * (tbUp - tbar);
                                sbar += frac * (sbUp - sbar);
                            }
                        }
                        double tW = g.isWet(im, j) ? st.t[st.idx(im, j, 0)] : tbar;
                        double tE = g.isWet(ip, j) ? st.t[st.idx(ip, j, 0)] : tbar;
                        double tS = g.isWet(i, jm) ? st.t[st.idx(i, jm, 0)] : tbar;
                        double tN = g.isWet(i, jp) ? st.t[st.idx(i, jp, 0)] : tbar;
                        double sW = g.isWet(im, j) ? st.s[st.idx(im, j, 0)] : sbar;
                        double sE = g.isWet(ip, j) ? st.s[st.idx(ip, j, 0)] : sbar;
                        double sS = g.isWet(i, jm) ? st.s[st.idx(i, jm, 0)] : sbar;
                        double sN = g.isWet(i, jp) ? st.s[st.idx(i, jp, 0)] : sbar;
                        // ML 平均速度用【投影后的面速度】（与 3D divFlux 同一套 uF/vF；预算才闭合）。
                        double uML = 0.0, vML = 0.0, dzSum = 0.0;
                        for (int k = 0; k < kb2; k++) {
                            int qml = st.idx(i, j, k);
                            int qmlW = st.idx(g.westOf(i), j, k);
                            int qmlS = st.idx(i, Math.max(1, j - 1), k);
                            double uC = 0.5 * (st.uF[qml] + st.uF[qmlW]);
                            double vC = 0.5 * (st.vF[qml] + st.vF[qmlS]);
                            double dz = g.dz[k];
                            uML += uC * dz;
                            vML += vC * dz;
                            dzSum += dz;
                        }
                        uML /= Math.max(1.0, dzSum);
                        vML /= Math.max(1.0, dzSum);
                        double advT = uML * (tE - tW) / (2.0 * g.dx) + vML * (tN - tS) / (2.0 * g.dy);
                        double advS = uML * (sE - sW) / (2.0 * g.dx) + vML * (sN - sS) / (2.0 * g.dy);
                        if (Math.abs(advT) > LAST_ML_ADV_MAX) LAST_ML_ADV_MAX = Math.abs(advT);
                        tbar -= dt * advT;
                        sbar -= dt * advS;
                    }
                    // ★ 2026-11-02（冰点/海冰耦合）：0 层热力冰（Semtner 1976 的热力部分）。
                    // 混合层热量低于冰点 ⟹ 差额【转为结冰潜热】并从海洋移除，tbar 钉在冰点；
                    // 高于冰点且有冰 ⟹ 先融冰，剩下的才加热海水。
                    // ⚠ 上一版只把温度钳到 T_FREEZE、没有把热量转成冰 ⟹ 每步"凭空加热"⟹ 热失控。
                    // 冰/盐调整必须放在【写回混合层之前】，否则只有 k=0 被改、层内其余格点仍是旧值。
                    double iceSeasonStart = Math.max(0.0, st.iceThickness[js]);
                    if (SURFACE_FLUX_COUPLED) {
                        lastCplFreezeM = 0.0; lastCplMeltM = 0.0;
                        tbar = coupledSurfaceT(g, st, f, theta, i, j, js, hNew, tbar, sbar, dt);
                    }
                    double tf = FreezingPoint.kelvin(sbar);
                    double tbarBeforeIce = tbar;
                    double iceStart = SURFACE_FLUX_COUPLED
                            ? iceSeasonStart : Math.max(0.0, st.iceThickness[js]);
                    double freshStartCell = st.iceFreshThickness[js];
                    double snowStartCell = st.snowToIceSeason[js];
                    final boolean ib = ICE_BUDGET
                            && Math.abs(Math.toDegrees(g.latAt(j)) - ICE_BUDGET_LAT) < 1.0;
                    final double aStart = st.iceFraction[js];
                    double ibGrow = 0.0, ibMelt = 0.0, ibBasal = 0.0, ibQatTf = 0.0, ibQs = 0.0;
                    // ★★ 2026-11-12（交接 §11.3 项 2）：冰-海热交换（底部融化）。
                    // Conservative arm settles once after the mixed-layer rewrite and convection.
                    if (!basalBudget(st) && !SURFACE_FLUX_COUPLED && st.iceThickness[js] > 1.0e-6 && tbar > tf) {
                        double capM = RHO0 * CP_SEA * hNew * (tbar - tf)
                                / (OceanConstants.RHO_ICE * OceanConstants.L_FUSION);
                        double h0 = st.iceThickness[js];
                        double melted = Math.min(h0, capM);
                        st.iceThickness[js] = h0 - melted;
                        if (h0 > 0.0) st.iceFreshThickness[js] *= Math.max(0.0, (h0 - melted) / h0);
                        if (ICE_STATE_V2 && st.iceThickness[js] <= 1.0e-9) {
                            st.iceFraction[js] = 0.0;
                            if (SNOW_ON && st.snowThickness[js] > 0.0) {
                                st.snowMeltFlux[js] += st.snowThickness[js]
                                        * OceanConstants.RHO_SNOW / dt;
                                        CellBudget.addW(CellBudget.W_ICE, js, st.snowThickness[js] * OceanConstants.RHO_SNOW);
                                st.snowThickness[js] = 0.0;
                            }
                        }
                        tbar -= melted * OceanConstants.RHO_ICE * OceanConstants.L_FUSION
                                / (RHO0 * CP_SEA * hNew);
                        if (QCELL_DIAG && QCELL_J != null) QCELL_J[js] -= melted * OceanConstants.RHO_ICE * OceanConstants.L_FUSION;   // P0.4：底部融冰潜热
                        LAST_BASAL_MELT_M += melted;
                        if (ib) ibBasal += melted;
                    }
                    if (ICE_ENTRY_TRACE && _seasonIdx == 0) {   // A3 诊断臂（默认关）：第 0 季、进入冰步之前
                        if (ICE_ENTRY_ARR == null || ICE_ENTRY_ARR.length != nx * ny) {
                            ICE_ENTRY_ARR = new double[nx * ny];
                            ICE_ENTRY_A = new double[nx * ny];
                            ICE_ENTRY_S = new double[nx * ny];
                        }
                        ICE_ENTRY_ARR[js] = st.iceThickness[js];
                        ICE_ENTRY_A[js] = st.iceFraction[js];
                        ICE_ENTRY_S[js] = st.snowThickness[js];
                    }
                    // ★ 2026-11-09（阶段 3）：冰热力学按【日】子步。
                    //   旧式一个 91 天季一步：核化用无冰开放水面通量，−500 W/m² 一步造 ~13 m 冰；
                    //   子步后第一步只核化 ~0.14 m，之后由冰热阻的 Stefan 生长主导。
                    int iceSteps = Math.min(30, Math.max(1, (int) Math.round(dt / 86400.0)));
                    double dtSub = dt / iceSteps;
                    // Stage B： snowfall 是季节尺度源，放在 substep 外只算一次（避免 30x PrecipField）。
                    // ★ 2026-12-15：PHASE2 已在 phase2SurfaceStep/ITD.thermoStep 中施加降雪与雪→冰；
                    //   这个 legacy 第二循环块不能再做一次（否则雪和雪冰双重源，fresh 状态会严重偏高）。
                    if (!PHASE2 && SNOW_ON && st.iceThickness[js] > 1.0e-6) {
                        double pSnow = f.snowfallMperS((int) Math.round(g.xOf(i)),
                                (int) Math.round(g.zOf(j)), theta);
                        if (pSnow > 0.0 && Double.isFinite(pSnow)) {
                            st.snowThickness[js] += pSnow * dt
                                    * OceanConstants.RHO_FRESH / OceanConstants.RHO_SNOW;
                            LAST_SNOWFALL_KG += pSnow * dt * OceanConstants.RHO_FRESH;
                        }
                        // 雪-冰形成：雪载超过冰的自由board时，海水淹没雪层并冻成雪冰。
                        // 这是质量守恒的雪->冰转换，不是“雪厚 cap”。
                        double aV2 = ICE_STATE_V2 ? Math.max(0.0, st.iceFraction[js]) : 1.0;
                        double hIce0 = aV2 > 1.0e-6 ? st.iceThickness[js] / aV2 : st.iceThickness[js];
                        double freeboard = Math.max(0.0,
                                hIce0 * (OceanConstants.RHO_REF - OceanConstants.RHO_ICE)
                                        / OceanConstants.RHO_REF);
                        double hs = aV2 > 1.0e-6 ? st.snowThickness[js] / aV2 : 0.0;
                        if (hs > freeboard) {
                            double excess = hs - freeboard;
                            st.snowThickness[js] -= excess * aV2;
                            double dVsnow = excess * aV2
                                    * OceanConstants.RHO_SNOW / OceanConstants.RHO_ICE;
                            st.iceThickness[js] += dVsnow;
                            st.iceFreshThickness[js] += dVsnow;
                            st.snowToIceSeason[js] += dVsnow;
                            if (st.itd.initialized) st.itd.addSnowIceVolume(js, dVsnow);
                            DIAG_H_SNOW2ICE += dVsnow;
                            LAST_SNOW_ICE_KG += excess * aV2 * OceanConstants.RHO_SNOW;
                        }
                    }
                    for (int sub = 0; sub < (SURFACE_FLUX_COUPLED ? 0 : iceSteps); sub++) {   // P2: 耦合时冰的热力由表面步负责
                        double iceNow = Math.max(0.0, st.iceThickness[js]);
                        double aice = ICE_STATE_V2 ? Math.max(0.0, st.iceFraction[js]) : 1.0;
                        double hSnow = SNOW_ON ? st.snowDepth(i, j) : 0.0;
                        double snowMeltM = 0.0;
                        if (!PHASE2 && iceNow > 1.0e-6) {
                            // V2：iceThickness 是格点体积，热传导必须用 h_i=vice/aice。
                            double hIce = ICE_STATE_V2
                                    ? iceNow / Math.max(aice, 1.0e-6) : iceNow;
                            // Tf 处净表面通量 >0 ⟹ 融冰；<0 ⟹ 结冰（受冰热阻限制）
                            double qAtTf = f.netHeatFluxWm2((int) Math.round(g.xOf(i)),
                                    (int) Math.round(g.zOf(j)), theta, tf, PHASE2 ? 1.0 : aice, hIce);
                            // Stage B：雪在 0 C 融；用 T_SNOW 处净通量，而不是把冰点通量硬套到雪面。
                            if (SNOW_ON && hSnow > 0.0) {
                                double qSnow = f.netHeatFluxWm2((int) Math.round(g.xOf(i)),
                                        (int) Math.round(g.zOf(j)), theta,
                                        OceanConstants.T_SNOW, PHASE2 ? 1.0 : aice, hIce);
                                if (qSnow > 0.0) {
                                    double vs = Math.max(0.0, st.snowThickness[js]);
                                    double melt = Math.min(vs,
                                            qSnow * dtSub / (OceanConstants.RHO_SNOW * OceanConstants.L_FUSION)); if (PHASE2) melt *= Math.max(0.0, Math.min(1.0, aice));
                                    snowMeltM = melt;
                                    st.snowThickness[js] = vs - melt;
                                    st.snowMeltFlux[js] += melt * OceanConstants.RHO_SNOW / dt;
                                    CellBudget.addW(CellBudget.W_ICE, js, melt * OceanConstants.RHO_SNOW);
                                    LAST_SNOW_MELT_KG += melt * OceanConstants.RHO_SNOW;
                                    double used = melt * OceanConstants.RHO_SNOW
                                            * OceanConstants.L_FUSION / dtSub;
                                    if (st.snowThickness[js] > 0.0) {
                                        qAtTf = 0.0;   // 雪未融完，冰不融
                                    } else {
                                        qAtTf = qSnow - used;
                                    }
                                    hSnow = st.snowDepth(i, j);
                                }
                            }
                            double pond = MELT_POND_CESM_ON
                                    ? st.meltPondArea[js] / Math.max(aice, 1.0e-9) : 0.0;
                            final int xx = (int) Math.round(g.xOf(i));
                            final int zz = (int) Math.round(g.zOf(j));
                            double qs = iceSurfaceFlux(f, theta, xx, zz, tf, hIce, aice, hSnow, pond);
                            if (D3_ICE_ATMOS_ON) st.iceSurfaceTemp[js] = LAST_ICE_SURFACE_TEMP;
                            if (ib) ibQs = qs;
                            double dIce = qs * dtSub / (OceanConstants.RHO_ICE * OceanConstants.L_FUSION);
                            if (qAtTf > 0.0) DIAG_H_BRANCH_COND += dIce; else DIAG_H_BRANCH_SURF += dIce;
                            if (dIce < 0.0) LAST_SURFACE_MELT_M += -dIce;   // #4 B 诊断：表面/底部融化累计 [m]
                            else LAST_CONDUCTION_GROW_M += dIce;             // P0-7 D：冰内导热增长 [m]
                            if (ib) {
                                ibQatTf = qAtTf;
                                if (dIce < 0.0) ibMelt += -dIce; else ibGrow += dIce;
                            }
                            double hBeforeClamp = iceNow + dIce;
                            if (hBeforeClamp < 0.0) LAST_CLAMP_MELT_M += -hBeforeClamp;   // P0-7 D：被 0 钳掉的质量
                            st.iceThickness[js] = Math.max(0.0, hBeforeClamp);
                            double tsABL = Double.isFinite(st.iceSurfaceTemp[js])
                                    ? st.iceSurfaceTemp[js]
                                    : (Double.isFinite(LAST_ICE_SURFACE_TEMP) ? LAST_ICE_SURFACE_TEMP : tf);
                            f.advanceBoundaryLayer((int) Math.round(g.xOf(i)),
                                    (int) Math.round(g.zOf(j)), theta, dtSub, tsABL,
                                    com.EyeOfHarmonyBuffer.sim.atmos.PrecipField.qSat(tsABL));
                            {
                                double aP = ICE_STATE_V2 ? Math.max(0.0, st.iceFraction[js]) : 1.0;
                                double vP = st.iceThickness[js];
                                double tsfc = Double.isFinite(LAST_ICE_SURFACE_TEMP)
                                        ? LAST_ICE_SURFACE_TEMP : tf;
                                double meltt = (dIce < 0.0 && aP > 1.0e-9)
                                        ? -dIce / aP / dtSub : 0.0;
                                double melts = (aP > 1.0e-9) ? snowMeltM / aP / dtSub : 0.0;
                                updateMeltPond(st, js, aP, vP, tsfc, meltt, melts, dtSub);
                            }
                            if (ICE_STATE_V2 && st.iceThickness[js] <= 1.0e-9) {
                                st.iceFraction[js] = 0.0;
                                if (SNOW_ON && st.snowThickness[js] > 0.0) {
                                    st.snowMeltFlux[js] += st.snowThickness[js]
                                            * OceanConstants.RHO_SNOW / dt;
                                            CellBudget.addW(CellBudget.W_ICE, js, st.snowThickness[js] * OceanConstants.RHO_SNOW);
                                    LAST_SNOW_MELT_KG += st.snowThickness[js]
                                            * OceanConstants.RHO_SNOW;
                                    st.snowThickness[js] = 0.0;
                                }
                            }
                            // ★★ 2026-11-28：**无条件执行**（原为 ICE_BASE_CONDUCTION_TO_WATER 门控）。
                            //   冰-海导热是物理，不是可选修正；融化时它同样存在（qCond0 记账）。
                            if (st.iceThickness[js] > 1.0e-6) {
                                double dSink = LAST_ICE_BASE_FLUX * dtSub
                                        / (RHO0 * CP_SEA * Math.max(g.dz[0], hNew));
                                lastIceBaseSinkK += dSink * Math.max(0.05, g.cosLat(j));
                                tbar -= dSink;
                                if (QCELL_DIAG && QCELL_J != null) QCELL_J[js] += -LAST_ICE_BASE_FLUX * dtSub;   // P0.4：冰底导热（正=海洋失热）
                            }
                            double dH = st.iceThickness[js] - iceNow;   // >0 = 冰长大
                            if (dH > 0.0) {
                                // A3-④：冰是水冻出来的 ⟹ 水里必须失掉同额潜热（无条件）。
                                tbar -= dH * OceanConstants.RHO_ICE * OceanConstants.L_FUSION
                                        / (RHO0 * CP_SEA * Math.max(g.dz[0], hNew));
                                if (QCELL_DIAG && QCELL_J != null) QCELL_J[js] -= dH * OceanConstants.RHO_ICE * OceanConstants.L_FUSION;   // P0.4：结冰潜热
                            }
                            if (SUBCOOL_TRACE) {
                                lastIceCells++;
                                double sc = tf - tbar;
                                if (sc > 0.0) {
                                    lastSubcoolCells++;
                                    if (sc > lastSubcoolMaxK) lastSubcoolMaxK = sc;
                                    int b = Math.min(2, (int) Math.floor(Math.abs(Math.toDegrees(g.latAt(j))) / 30.0));
                                    if (sc > lastSubcoolByBand[b]) lastSubcoolByBand[b] = sc;
                                    int si = ((int) Math.round(theta / (Math.PI / 2.0))) & 3;
                                    if (sc > lastSubcoolBySeason[si]) lastSubcoolBySeason[si] = sc;
                                }
                            }
                            lastMlTfK += (tf - tbar) * hNew * Math.max(0.05, g.cosLat(j));
                            lastMlTfN++;
                            if (tbar < tf) {
                                // A3-④：过冷必须由结冰潜热支付；没有"免费加热"分支。
                                // 过冷：冰必须长出来，潜热才付得起这次升温（与上方的 capM 融冰对称）
                                double deficit = RHO0 * CP_SEA * hNew * (tf - tbar)
                                        / (OceanConstants.RHO_ICE * OceanConstants.L_FUSION);
                                st.iceThickness[js] += deficit;
                                LAST_DEFICIT_GROW_M += deficit;   // P0-7 D：过冷结冰 [m] (per-call)
                            YEAR_DEFICIT_M += deficit;
                                if (ICE_STATE_V2) {
                                    st.iceFraction[js] = Math.min(1.0, st.iceFraction[js]
                                            + Math.max(0.0, deficit) / H_FRAZIL_MIN);
                                }
                            }
                            if (QAPP_DIAG) QTF_SUM_J += RHO0 * CP_SEA * Math.max(1.0, hNew) * (tf - tbar) * g.cellAreaM2(j);
                            tbar = tf;
                        } else if (!PHASE2 && tbar < tf) {
                            // 无冰且过冷：开放水面通量形成初始冰；子步保证只核化薄冰。
                            double qs = f.netHeatFluxWm2((int) Math.round(g.xOf(i)),
                                    (int) Math.round(g.zOf(j)), theta, tf, 0.0);
                            double dIce = Math.max(0.0, -qs) * dtSub
                                    / (OceanConstants.RHO_ICE * OceanConstants.L_FUSION);
                            if (!Double.isFinite(dIce)) dIce = 0.0;
                            st.iceThickness[js] = dIce;
                            LAST_NUCLEATION_M += dIce;   // P0-7 D：开阔水面核化 [m] (per-call)
                            YEAR_NUCLEAT_M += dIce;
                            if (ICE_STATE_V2) {
                                // A-1: 新冰面积 = V / H_FRAZIL_MIN（CICE 面积律）。
                                st.iceFraction[js] = iceAreaFromVolume(dIce);
                            }
                            if (QAPP_DIAG) QTF_SUM_J += RHO0 * CP_SEA * Math.max(1.0, hNew) * (tf - tbar) * g.cellAreaM2(j);
                            tbar = tf;
                        }
                    }
                    // Stage C：CICE/Icepack 侧向融化（面积比例 r_side）。
                    if (LATERAL_MELT_ON && st.iceThickness[js] > 1.0e-6) {
                        double aLat = ICE_STATE_V2 ? Math.max(0.0, st.iceFraction[js]) : 1.0;
                        if (aLat <= 1.0e-9) {
                            aLat = iceAreaFromVolume(st.iceThickness[js]);   // A-1
                        }
                        double dT = Math.max(0.0, tbarBeforeIce - tf);
                        LAST_LATERAL_DT_MAX = Math.max(LAST_LATERAL_DT_MAX, dT);
                        double wLat = OceanConstants.LAT_M1 * Math.pow(dT, OceanConstants.LAT_M2);
                        // 本仓 SST 被冰钉在 tf；用开放水面 melt potential 作 fallback。
                        if (LATERAL_MELT_OPEN_WATER) {
                            double qOpen = f.netHeatFluxWm2((int) Math.round(g.xOf(i)),
                                    (int) Math.round(g.zOf(j)), theta, tf, 0.0, 0.0);
                            if (qOpen > 0.0 && Double.isFinite(qOpen)) {
                                wLat = Math.max(wLat,
                                        qOpen / (OceanConstants.RHO_ICE * OceanConstants.L_FUSION));
                            }
                        }
                        double rSide = wLat * dt * Math.PI
                                / (OceanConstants.FLOE_SHAPE * OceanConstants.FLOE_DIAM);
                        rSide = Math.min(1.0, Math.max(0.0, rSide));
                        if (rSide > 0.0 && Double.isFinite(rSide)) {
                            double vBefore = st.iceThickness[js];
                            double snowBefore = st.snowThickness[js];
                            st.iceFraction[js] = aLat * (1.0 - rSide);
                            st.iceThickness[js] = vBefore * (1.0 - rSide);
                            st.iceFreshThickness[js] *= (1.0 - rSide);
                            st.snowThickness[js] = snowBefore * (1.0 - rSide);
                            LAST_LATERAL_AREA += aLat * rSide;
                            LAST_LATERAL_MELT_KG += (vBefore - st.iceThickness[js])
                                    * OceanConstants.RHO_ICE;
                            if (snowBefore > 0.0) {
                                double snowRemoved = snowBefore * rSide;
                                st.snowMeltFlux[js] += snowRemoved
                                        * OceanConstants.RHO_SNOW / dt;
                                LAST_SNOW_MELT_KG += snowRemoved * OceanConstants.RHO_SNOW;
                            }
                            if (st.iceFraction[js] < 1.0e-9) {
                                st.iceFraction[js] = 0.0;
                                st.iceThickness[js] = 0.0;
                                st.iceFreshThickness[js] = 0.0;
                                st.snowThickness[js] = 0.0;
                            }
                        }
                    }
                    if (ICE_TRACE && (iceStart > 0.0 || st.iceThickness[js] > 0.0)
                            && Math.abs(Math.toDegrees(g.latAt(j)) - ICE_TRACE_LAT) < 1.0) {
                        System.out.println(String.format(java.util.Locale.ROOT,
                            "ICETRACE i=%d j=%d lat=%.2f theta=%.3f tbar0=%.3f tf=%.3f tbar1=%.3f ice0=%.4f ice1=%.4f hML=%.1f",
                            i, j, Math.toDegrees(g.latAt(j)), theta, tbarBeforeIce, tf, tbar,
                            iceStart, st.iceThickness[js], hNew));
                    }
                    // 整季（dt）的海水冰/雪冰交换通量：总冰变化扣除雪冰变化，雪冰变化再扣除本季
                    // 雪→冰形成量。雪冰形成的盐度是 0，不是海水结冰；不能被 4 psu 的 iceSaltFlux 吸收。
                    boolean usePhase2Start = PHASE2 && phase2IceStart.length == nx * ny;
                    double startTotal = usePhase2Start ? phase2IceStart[js] : iceStart;
                    double startFresh = usePhase2Start ? phase2FreshStart[js] : freshStartCell;
                    double startSnow = usePhase2Start ? phase2SnowStart[js] : snowStartCell;
                    double dTotal = st.iceThickness[js] - startTotal;
                    double dFresh = st.iceFreshThickness[js] - startFresh;
                    double dSnow = st.snowToIceSeason[js] - startSnow;
                    if (st.itd.hasThermoState()) {
                        st.iceSaltFlux[js] = 0.0;
                        st.iceFreshFlux[js] = 0.0;
                    } else {
                        st.iceSaltFlux[js] = -OceanConstants.RHO_ICE * (dTotal - dFresh) / dt;
                        st.iceFreshFlux[js] = -OceanConstants.RHO_ICE * (dFresh - dSnow) / dt;
                    }
                    if (ib) {
                        double dNet = st.iceThickness[js] - iceStart;
                        double latentJ = dNet * OceanConstants.RHO_ICE * OceanConstants.L_FUSION;
                        double resetJ = RHO0 * CP_SEA * hNew * (tf - tbarBeforeIce);
                        System.out.println(String.format(java.util.Locale.ROOT,
                                "ICEBUD i=%d j=%d lat=%.2f tbar0=%.3f tf=%.3f tbar1=%.3f deficitK=%.3f hML=%.1f"
                                + " ice0=%.5f ice1=%.5f a0=%.4f a1=%.4f grow=%.5f melt=%.5f basal=%.5f"
                                + " qAtTf=%.2f qs=%.2f dNet=%.5f latentJ=%.4e resetJ=%.4e salt=%.4e cplFrz=%.5f cplMelt=%.5f dt=%.0f",
                                i, j, Math.toDegrees(g.latAt(j)), tbarBeforeIce, tf, tbar,
                                tf - tbarBeforeIce, hNew, iceStart, st.iceThickness[js],
                                aStart, st.iceFraction[js], ibGrow, ibMelt, ibBasal,
                                ibQatTf, ibQs, dNet, latentJ, resetJ, st.iceSaltFlux[js],
                                lastCplFreezeM, lastCplMeltM, dt));
                    }
                    dep = 0.0;
                    // ★ 2026-11-11：把"混合层重写"这一项的净热量也记账（默认关）。
                    final int dBand = DeepBudget.ON ? DeepBudget.band(g, j) : 0;
                    final double dCos = DeepBudget.ON ? Math.max(0.05, g.cosLat(j)) : 1.0;
                    for (int k = 0; k < g.nz && dep < hNew; k++) {
                        int qk = st.idx(i, j, k);
                        double wCell = Math.min(g.dz[k], hNew - dep);
                        if (DeepBudget.ON) {
                            double c = (tbar - st.t[qk]) * g.dz[k] * Math.max(0.05, g.cosLat(j));
                            if (c > 0.0) lastMlPosK += c; else lastMlNegK += c;
                            lastMlN++;
                        }
                        if (ML_REWRITE_CONSERVATIVE) {
                            // 只在【层内那部分厚度】上混合；层外半格保持原值（守恒，与台账同口径）
                            double frac = g.dz[k] > 0 ? wCell / g.dz[k] : 1.0;
                            double tOld = st.t[qk];
                            double tNew = tOld + frac * (tbar - tOld);
                            if (DeepBudget.ON)
                                DeepBudget.add(dBand, DeepBudget.T_ML, k,
                                        (tNew - tOld) * g.dz[k] * dCos);
                                        CellBudget.addT(CellBudget.T_ML, qk, tNew - tOld);
                            if (qk == PrognosticT.TRACE_Q) PrognosticT.TRACE_ML += tNew - tOld;
                            st.t[qk] = tNew;
                            st.s[qk] = st.s[qk] + frac * (sbar - st.s[qk]);
                        } else {
                            if (DeepBudget.ON)
                                DeepBudget.add(dBand, DeepBudget.T_ML, k,
                                        (tbar - st.t[qk]) * g.dz[k] * dCos);
                                        CellBudget.addT(CellBudget.T_ML, qk, tbar - st.t[qk]);
                            if (qk == PrognosticT.TRACE_Q) PrognosticT.TRACE_ML += tbar - st.t[qk];
                            st.t[qk] = tbar; st.s[qk] = sbar;
                        }
                        dep += g.dz[k];
                    }
                    st.t[q0] = tbar; surfaceT[js] = tbar;
                    if (!ML_FREEZE) st.mixedLayerDepth[js] = hNew;
                    st.hTNew[js] = hNew * tbar;
                    // stage 2：旧路径由本步表层 T 更新；V2 面积是预报量，只在体积>0且面积=0时补初值。
                    if (!ICE_STATE_V2) {
                        st.iceFraction[js] = 1.0;   // 2026-11-28：修复即铺满
                    } else if (st.iceThickness[js] > 0.0 && st.iceFraction[js] <= 0.0) {
                        st.iceFraction[js] = iceAreaFromVolume(st.iceThickness[js]);   // A-1
                    }
                    // ★ 2026-11-02 实测否决：全水柱 T 钳到 Tf + 按差额结冰 + 冰盐通量，
                    // 会形成 冰盐→S→密度→T→更多冰 的正反馈：T 冲到 467.9 K、内部冰 3.8e5 m、
                    // 盐 corr 2.26、clamp 3.5e4。已回退；正确做法需要与表面边界/brine 一起设计。
                }
            if (STATE_TRACE) stateTrace(-2.0, st);   // 标记：格点循环（表面步+冰）刚结束
            if (ICE_LEDGER_DBG) {
                double rb = 0.0, tb = 0.0, refSum = 0.0, startSum = 0.0;
                int bad = 0;
                String first = "";
                for (int js = 0; js < st.iceThickness.length; js++) {
                    rb += -st.iceSaltFlux[js] * SEASON_SECONDS / OceanConstants.RHO_ICE;
                    rb -= st.iceReturnWater[js] * SEASON_SECONDS / OceanConstants.RHO_ICE;
                    tb += st.iceThickness[js] - iceVolSeasonStart[js];
                    refSum += phase2IceStart[js];
                    startSum += iceVolSeasonStart[js];
                    if (Math.abs(phase2IceStart[js] - iceVolSeasonStart[js]) > 1.0e-12) {
                        if (bad == 0) first = String.format(java.util.Locale.ROOT,
                                " js=%d ref=%.6e start=%.6e now=%.6e",
                                js, phase2IceStart[js], iceVolSeasonStart[js], st.iceThickness[js]);
                        bad++;
                    }
                }
                System.out.println(String.format(java.util.Locale.ROOT,
                        "ICELEDGER block rec=%.6e true=%.6e gap=%.6e refSum=%.6e startSum=%.6e bad=%d%s",
                        rb, tb, rb - tb, refSum, startSum, bad, first));
            }
            // ★ 2026-11-11：每季混合层/冰步之后做一次对流调整（默认关 ⟹ 空操作）。
            convectiveMix(g, st, AdvectionDiffusionSolver.SEASON_SECONDS);
            if (STATE_TRACE) stateTrace(-2.5, st);   // 标记：对流调整之后、融冰之前
            // ★ 2026-11-12：对流掺上来的热量先融冰（见 meltIceFromSurfaceHeat 的说明）。
            meltIceFromSurfaceHeat(g, st, dt);
            if (ICE_LEDGER_DBG) ledgerStage("afterMelt", st, iceVolSeasonStart);
            if (STATE_TRACE) stateTrace(-3.0, st);   // 标记：对流+表面热融冰之后
            // D2c：EVP 冰动力（默认关；未接输运前只更新 iceU/iceV/sig）。
            if (ICE_EVP_ON) IceDynamicsEVP.step(g, st, f, theta, dt);
            // Stage D：冰面积/体积/雪量的被动输运（需要 V2 的独立 aice）。
            // ★ 2026-12-11（P21-b）：输运前把档位与 bulk 对齐 —— 否则第二个格点循环里的
            //   核化/过冷增长/侧向融化（只写 bulk）会被 transport 结尾的 syncToState 覆盖。
            if (Boolean.getBoolean("f3.trace")) {
                // ★ F-3 临时仪器：冰输运前找速度最大（或非有限）的格点，连同其输入一起打印。
                int worstQ = -1; double worstU = 0.0;
                for (int q = 0; q < st.uF.length; q++) {
                    double m = Math.max(Math.abs(st.uF[q]), Math.abs(st.vF[q]));
                    if (!Double.isFinite(m)) { worstQ = q; worstU = m; break; }
                    if (m > Math.abs(worstU)) { worstU = m; worstQ = q; }
                }
                if (worstQ >= 0) {
                    int i = worstQ % nx, j = (worstQ / nx) % ny, k = worstQ / (nx * ny);
                    int q0 = st.idx(i, j, 0);
                    int jm = Math.max(0, j - 1), jp = Math.min(ny - 1, j + 1);
                    System.out.println(String.format(java.util.Locale.ROOT,
                        "F3TRACE uF=%.4e at=%d,%d k=%d wet=%b T0=%.3f h=%.3f | i0: T=%.3f h=%.3f wet=%b | i142: T=%.3f h=%.3f | j-1 T=%.3f j+1 T=%.3f",
                        st.uF[worstQ], i, j, k, g.isWet(i, j), st.t[q0], st.mixedLayerDepth[j * nx + i],
                        st.t[st.idx(0, j, 0)], st.mixedLayerDepth[j * nx + 0], g.isWet(0, j),
                        st.t[st.idx(nx - 2, j, 0)], st.mixedLayerDepth[j * nx + nx - 2],
                        st.t[st.idx(i, jm, 0)], st.t[st.idx(i, jp, 0)]));
                }
            }
            if (ICE_TRANSPORT_ON && ICE_STATE_V2 && PHASE2) st.itd.reconcileToBulk(st);
            if (ICE_TRANSPORT_ON && ICE_STATE_V2) { if (PHASE2) st.itd.transport(st, f, theta, dt); else transportIce(g, st, f, theta, dt); }
            if (ICE_LEDGER_DBG) ledgerStage("afterTransport", st, iceVolSeasonStart);
            if (EKMAN_UPWELL_ON) {
                // ★ 2026-11-07 A：ML 水平平流按 SUBSTEPS×1 天推进（30 天一步显式 CFL 会爆）。
                //   用 k=0 的投影面速度，避免把 h 以下的回流算进 ML 平均；无调参。
                double[] sSurf = new double[nx * ny];
                for (int j = 1; j < ny - 1; j++)
                    for (int i = 0; i < nx; i++)
                        if (g.isWet(i, j)) sSurf[j * nx + i] = st.s[st.idx(i, j, 0)];
                double[] tA = surfaceT.clone(), sA = sSurf.clone();
                double[] tB = new double[nx * ny], sB = new double[nx * ny];
                double dts = dt / Math.max(1, SUBSTEPS);
                for (int sub = 0; sub < SUBSTEPS; sub++) {
                    for (int j = 1; j < ny - 1; j++)
                        for (int i = 0; i < nx; i++) {
                            if (!g.isWet(i, j)) continue;
                            int js = j * nx + i;
                            int q0 = st.idx(i, j, 0);
                            int im = g.westOf(i), ip = g.eastOf(i);
                            int jm = Math.max(1, j - 1), jp = Math.min(ny - 2, j + 1);
                            double hC = Math.max(g.dz[0], Math.min(st.mixedLayerDepth[js], g.columnDepthM(i, j)));
                            double hE = g.isWet(ip, j) ? Math.max(g.dz[0], Math.min(st.mixedLayerDepth[j * nx + ip], g.columnDepthM(ip, j))) : hC;
                            double hW = g.isWet(im, j) ? Math.max(g.dz[0], Math.min(st.mixedLayerDepth[j * nx + im], g.columnDepthM(im, j))) : hC;
                            double hN = g.isWet(i, jp) ? Math.max(g.dz[0], Math.min(st.mixedLayerDepth[jp * nx + i], g.columnDepthM(i, jp))) : hC;
                            double hS = g.isWet(i, jm) ? Math.max(g.dz[0], Math.min(st.mixedLayerDepth[jm * nx + i], g.columnDepthM(i, jm))) : hC;
                            double uE = 0.5 * (EK_MX[js] / hC + EK_MX[j * nx + ip] / hE);
                            double uW = 0.5 * (EK_MX[j * nx + im] / hW + EK_MX[js] / hC);
                            double vN = 0.5 * (EK_MY[js] / hC + EK_MY[jp * nx + i] / hN);
                            double vS = 0.5 * (EK_MY[jm * nx + i] / hS + EK_MY[js] / hC);
                            double tC = tA[js], sC = sA[js];
                            double tE = g.isWet(ip, j) ? tA[j * nx + ip] : tC;
                            double tW = g.isWet(im, j) ? tA[j * nx + im] : tC;
                            double tN = g.isWet(i, jp) ? tA[jp * nx + i] : tC;
                            double tS = g.isWet(i, jm) ? tA[jm * nx + i] : tC;
                            double sE = g.isWet(ip, j) ? sA[j * nx + ip] : sC;
                            double sW = g.isWet(im, j) ? sA[j * nx + im] : sC;
                            double sN = g.isWet(i, jp) ? sA[jp * nx + i] : sC;
                            double sS = g.isWet(i, jm) ? sA[jm * nx + i] : sC;
                            double fTE = uE * (uE >= 0.0 ? tC : tE);
                            double fTW = uW * (uW >= 0.0 ? tW : tC);
                            double fTN = vN * (vN >= 0.0 ? tC : tN);
                            double fTS = vS * (vS >= 0.0 ? tS : tC);
                            double fSE = uE * (uE >= 0.0 ? sC : sE);
                            double fSW = uW * (uW >= 0.0 ? sW : sC);
                            double fSN = vN * (vN >= 0.0 ? sC : sN);
                            double fSS = vS * (vS >= 0.0 ? sS : sC);
                            double dT = (fTE - fTW) / g.dx + (fTN - fTS) / g.dy;
                            double dS = (fSE - fSW) / g.dx + (fSN - fSS) / g.dy;
                            tB[js] = tC - dts * dT;
                            sB[js] = sC - dts * dS;
                            if (Math.abs(dT) > LAST_ML_ADV_MAX) LAST_ML_ADV_MAX = Math.abs(dT);
                        }
                    double[] sw = tA; tA = tB; tB = sw;
                    sw = sA; sA = sB; sB = sw;
                    java.util.Arrays.fill(tB, 0.0);
                    java.util.Arrays.fill(sB, 0.0);
                }
                for (int j = 1; j < ny - 1; j++)
                    for (int i = 0; i < nx; i++) {
                        if (!g.isWet(i, j)) continue;
                        int js = j * nx + i;
                        int q0 = st.idx(i, j, 0);
                        int wl = g.wetLayers[g.idx(i, j)];
                        surfaceT[js] = tA[js];
                        st.t[q0] = tA[js];
                        st.s[q0] = sA[js];
                        double h = st.mixedLayerDepth[js];
                        for (int k = 1; k < wl; k++) {
                            if (g.zCenter[k] >= h) break;
                            st.t[st.idx(i, j, k)] = tA[js];
                            st.s[st.idx(i, j, k)] = sA[js];
                        }
                        st.iceFraction[js] = 1.0;   // 2026-11-28：全柱重置后铺满
                    }
            }
            if (res < 1.0e-3) break;
        }
        if (STATE_TRACE) stateTrace(_traceIn, st);   // A3 诊断臂（默认关）
        // ★ 2026-12-11（P21-b 账本）：本季「记账的冰量交换」vs「真实的冰体积变化」。
        //   换算：iceSaltFlux 是淡水口径 kg/(m²s) ⟹ Δv = −fw·dt/ρ_ice。
        //   两者都必须等于「冰-海交换量」；不等 ⟹ 有体积变化没进这条账（输运/清理/二次记账）。
        double _dvRec = 0.0, _dvTrue = 0.0;
        for (int js = 0; js < st.iceThickness.length; js++) {
            // ★ 2026-12-15：海水冰/雪冰分账后，冰量账按新的源项与清理通道配平。
            if (st.itd.hasThermoState()) {
                _dvRec += -(st.bulkIceWaterFlux[js] + st.bulkIceSaltFlux[js])
                        * SEASON_SECONDS / OceanConstants.RHO_ICE;
            } else {
                _dvRec += -st.iceSaltFlux[js] * SEASON_SECONDS / OceanConstants.RHO_ICE;
                _dvRec += -st.iceFreshFlux[js] * SEASON_SECONDS / OceanConstants.RHO_ICE;
                _dvRec -= st.iceReturnWater[js] * SEASON_SECONDS / OceanConstants.RHO_ICE;   // P21-b 通道
                _dvRec -= st.iceReturnFreshWater[js] * SEASON_SECONDS / OceanConstants.RHO_ICE;
            }
            _dvRec += st.snowToIceSeason[js];
            _dvTrue += st.iceThickness[js] - iceVolSeasonStart[js];
        }
        LAST_ICE_DV_REC = _dvRec;
        LAST_ICE_DV_TRUE = _dvTrue;
        if (ICE_LEDGER_DBG) {
            System.out.println(String.format(java.util.Locale.ROOT,
                    "ICELEDGER dvRec=%.6e dvTrue=%.6e gap=%.6e dvCleanup=%.6e",
                    _dvRec, _dvTrue, _dvRec - _dvTrue, ICE_DV_CLEANUP - _clnAtEntry));
        }
        ICE_DV_REC_ALL += _dvRec;
        ICE_DV_TRUE_ALL += _dvTrue;
        return new Result(outer, res);
    }

    /**
     * ★★★ 2026-11-11：**对流调整**（静力不稳定 → 混合到中性面）。**默认关**，无参数。
     *
     * <p>为什么必须有它（交接文档 §5-1 的根因）：本类与 {@link PrognosticT} 里，
     * 静力不稳定（上重下轻）时的处理是
     * <ul>
     *   <li>Kraus–Turner 的卷吸率 {@code db <= 1e-9 ⟹ K = 0}（"对流由独立判据处理"）；</li>
     *   <li>而<b>全库grep没有任何"独立判据"</b>：{@code MixedLayerSolver} 是死代码（无调用者）。</li>
     * </ul>
     * 于是"冷而淡的表层压在暖而咸的次表层上"这种真实海洋**必须立刻混合**的状态，
     * 在本模型里被永久冻结住：表层被冰/大气钉在 Tf，深层保留较暖的水，
     * 两者之间的密度差（实测最坏 0.649 kg/m³）永远消不掉。
     *
     * <p>算法：自上而下扫一遍，若上层密度 &gt; 下层则按厚度加权合并（T、S 均守恒），
     * 退一步复查；直到整列单调稳定。**不引入任何常数**（只用 EOS 的 alpha/beta），
     * 因此符合铁律②。标准做法见 Bryan (1969, J. Comput. Phys. 4:347) 的对流调整；
     * ⚠ 具体卷页 **NOT FOUND**（本条只声明方法出处，未查到页码）。
     *
     * <p>★ <b>2026-11-11 用户裁决：翻为 true（默认开）。</b>
     * 理由：静力不稳定在真实海洋里是**立即**混合的；没有它，冰下冷表层压在暖次表层上的
     * 密度差（实测最坏 0.642 kg/m³、4.69% 的深层格点）永远不会消失。
     * 证据：A/B（seed 0、1 年、其余默认）反转 4.69% → <b>0.00%</b>，深层热量收支几乎不动。
     * 代价：改解 ⟹ **整套验收基线必须重钉**。
     * <p>关掉（=false）仍与改动前逐位相同。
     */
    public static boolean CONVECT_ADJUST_ON = Boolean.parseBoolean(
            System.getProperty("eoh.convect", "false"));   // S7: block merge replaced by convectiveMix
    /**
     * ⑥/B：生产 T 输运与 phase2 表面步改为同季节内按块交替（默认 false 保持旧时序）。
     * 计划每季拆成 SUBSTEPS 块（4 季时 92 块 ≈ 每天一块），每块先 T 输运再逐格 phase2，
     * 使表面热不再等整季结束后才加。
     */
    public static boolean P2_SYNC_T_SURFACE = Boolean.getBoolean("eoh.p2sync");
    /** 诊断：上一次调用合并过的格点数 / 温度调整量之和 [K]。 */
    public static int LAST_CONV_CELLS = 0;
    public static double LAST_CONV_DT = 0.0;
    /** Cumulative across every call since JVM start (tells "per-season" from "only the finale"). */
    public static long TOTAL_CONV_CELLS = 0L;
    public static int CONV_CALLS = 0;

    /** 线性 EOS 的局地位密度（与 BaroclinicFlow / 混合层判据同源、同常数）。 */
    static double rhoOf(OceanState st, int q) {
        return 1027.8 * (1.0 - Thermohaline.ALPHA * (st.t[q] - 285.0)
                + Thermohaline.BETA * (st.s[q] - 35.0));
    }

    /**
     * Stage D：冰面积/体积/雪量的被动输运（CICE continuity，upwind donor-cell）。
     * 速度取 k=0 的投影面速度 uF/vF；x 周期、y 墙。需要 V2 的独立 aice。
     */
    /**
     * 2026-11-21（#4 步骤③）：x/y operator-split 的 1D conservative remap。
     * 先 x（周期）、再 y（墙）；只搬 a/v/s，面积 cap 仍保留体积。
     * 不是完整 2D CICE departure-region；默认不调用。
     */
    private static void remapIceStep(OceanGrid g, OceanState st, double[] du, double[] dv, double dt) {
        int nx = g.nx, ny = g.ny;
        double[] qa = new double[nx];
        double[] qv = new double[nx];
        double[] qs = new double[nx];
        double[] uf = new double[nx + 1];
        for (int j = 1; j < ny - 1; j++) {
            for (int i = 0; i < nx; i++) {
                int js = j * nx + i;
                qa[i] = st.iceFraction[js];
                qv[i] = st.iceThickness[js];
                qs[i] = st.snowThickness[js];
            }
            for (int f = 0; f < nx; f++) {
                int iL = (f - 1 + nx) % nx;
                int iR = f;
                int jsL = j * nx + iL, jsR = j * nx + iR;
                if (!g.isWet(iL, j) || !g.isWet(iR, j)) {
                    uf[f] = 0.0;
                } else {
                    uf[f] = st.uF[st.idx(iL, j, 0)] + 0.5 * (du[jsL] + du[jsR]);
                }
            }
            uf[nx] = uf[0];
            IceTransportRemap.remap1D(qa, uf, g.dx, dt, true);
            IceTransportRemap.remap1D(qv, uf, g.dx, dt, true);
            IceTransportRemap.remap1D(qs, uf, g.dx, dt, true);
            for (int i = 0; i < nx; i++) {
                int js = j * nx + i;
                st.iceFraction[js] = qa[i];
                st.iceThickness[js] = qv[i];
                st.snowThickness[js] = qs[i];
            }
        }
        int m = ny - 2;
        double[] ca = new double[m];
        double[] cv = new double[m];
        double[] cs = new double[m];
        double[] vf = new double[m + 1];
        for (int i = 0; i < nx; i++) {
            for (int k = 0; k < m; k++) {
                int js = (k + 1) * nx + i;
                ca[k] = st.iceFraction[js];
                cv[k] = st.iceThickness[js];
                cs[k] = st.snowThickness[js];
            }
            vf[0] = 0.0;
            vf[m] = 0.0;
            for (int f = 1; f < m; f++) {
                int jL = f, jR = f + 1;
                int jsL = jL * nx + i, jsR = jR * nx + i;
                if (!g.isWet(i, jL) || !g.isWet(i, jR)) {
                    vf[f] = 0.0;
                } else {
                    vf[f] = st.vF[st.idx(i, jL, 0)] + 0.5 * (dv[jsL] + dv[jsR]);
                }
            }
            IceTransportRemap.remap1D(ca, vf, g.dy, dt, false);
            IceTransportRemap.remap1D(cv, vf, g.dy, dt, false);
            IceTransportRemap.remap1D(cs, vf, g.dy, dt, false);
            for (int k = 0; k < m; k++) {
                int js = (k + 1) * nx + i;
                double a = ca[k], v = cv[k], s = cs[k];
                if (!Double.isFinite(a) || !Double.isFinite(v) || !Double.isFinite(s)) {
                    a = 0.0; v = 0.0; s = 0.0;
                }
                if (a < 1.0e-9) { a = 0.0; v = 0.0; s = 0.0; }
                if (a > 1.0) {
                    a = areaAfterRidging(a);   // 2026-11-28：无参数几何闭合，唯一路径（原 ICE_OPEN_WATER_ON 门控已删）
                }
                if (v < 0.0) v = 0.0;
                if (s < 0.0) s = 0.0;
                st.iceFraction[js] = a;
                st.iceThickness[js] = v;
                st.snowThickness[js] = s;
            }
        }
    }

    public static void transportIce(OceanGrid g, OceanState st, SeaSurfaceForcing f,
                                    double theta, double dt) {
        int nx = g.nx, ny = g.ny;
        boolean keepIce = st.itd.hasThermoState();
        // ★ 2026-11-17（F6）：原先这个计数器从不清零，且在每个子步都对同一批格子累加
        //   ⟹ 名字（单次输运）与语义（JVM 启动以来的累计）不符。改为每次调用重新计。
        LAST_ICE_TRANSPORT_MOVED_KG = 0.0;
        double[] du = new double[nx * ny];
        double[] dv = new double[nx * ny];
        double maxCfl = 0.0;
        double maxDrift = 0.0;
        for (int j = 1; j < ny - 1; j++) {
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int js = j * nx + i;
                int q = st.idx(i, j, 0);
                if (ICE_EVP_ON) {
                    if (st.iceFraction[js] > 1.0e-3) {
                        du[js] = st.iceU[js] - st.uF[q];
                        dv[js] = st.iceV[js] - st.vF[q];
                    } else {
                        du[js] = 0.0;
                        dv[js] = 0.0;
                    }
                } else if (ICE_WIND_DRIFT_ON) {
                    double wu = f.windU((int) Math.round(g.xOf(i)),
                            (int) Math.round(g.zOf(j)), theta);
                    double wv = f.windV((int) Math.round(g.xOf(i)),
                            (int) Math.round(g.zOf(j)), theta);
                    double turn = Math.toRadians(ICE_WIND_TURN_DEG)
                            * -Math.signum(g.latAt(j));
                    double c = Math.cos(turn), s = Math.sin(turn);
                    du[js] = ICE_WIND_DRIFT_FACTOR * (c * wu - s * wv);
                    dv[js] = ICE_WIND_DRIFT_FACTOR * (s * wu + c * wv);
                    maxDrift = Math.max(maxDrift, Math.hypot(du[js], dv[js]));
                }
                double cfU = Math.abs(st.uF[q] + du[js]) * dt / g.dx;
                double cfV = Math.abs(st.vF[q] + dv[js]) * dt / g.dy;
                // ★ 2026-12-08：argmax 改成**无条件**记录（只在刷新最大值时赋值，热循环代价可忽略），
                //   这样下面的护栏异常能直接指出格点与速度，不必再开 STIFF_DIAG。
                if (cfU > maxCfl) { maxCfl = cfU; CFL_IJ = i + "," + j; CFL_VAL = st.uF[q]; CFL_KIND = "uF"; }
                if (cfV > maxCfl) { maxCfl = cfV; CFL_IJ = i + "," + j; CFL_VAL = st.vF[q]; CFL_KIND = "vF"; }
            }
        }
        LAST_ICE_WIND_DRIFT_MAX = maxDrift;
        // ★ 2026-12-08（护栏，见 MAX_ICE_SUBSTEPS 的 javadoc）：先算 double 再判上限。
        //   旧式 (int) 截断会把 6.6e20 饱和成 Integer.MAX_VALUE ⟹ 21 亿个子步、无报错。
        double nSubD = Math.ceil(maxCfl / 0.5);
        if (!(nSubD <= MAX_ICE_SUBSTEPS)) {   // NaN 也会在这里被抓住
            throw new IllegalStateException("ICE_CFL_TOO_LARGE maxCfl=" + maxCfl
                    + " nSub=" + nSubD + " cap=" + MAX_ICE_SUBSTEPS
                    + " at=" + CFL_IJ + " kind=" + CFL_KIND + " vel=" + CFL_VAL
                    + " dt=" + (long) dt + " dx=" + g.dx + " dy=" + g.dy);
        }
        int nSub = ICE_NSUB_FIXED > 0 ? ICE_NSUB_FIXED : Math.max(1, (int) nSubD);
        LAST_ICE_TRANSPORT_CFL = maxCfl;
        LAST_ICE_TRANSPORT_SUBSTEPS = nSub;
        if (STIFF_DIAG) {
            System.out.println("ICECFL maxCfl=" + maxCfl + " nSub=" + nSub
                    + " maxDrift=" + maxDrift + " dt=" + (long) dt
                    + " at=" + CFL_IJ + " kind=" + CFL_KIND + " val=" + CFL_VAL
                    + " maxPsi=" + maxAbs(st.psi) + " maxU=" + maxAbs(st.u));
            System.out.flush();
        }
        double dts = dt / nSub;
        double vol0 = iceVolumeTotal(st);
        // ★ 2026-12-07（护栏升级）：基线改成**总水量**（冰 + 雪水当量 + 待结算淡水通量）。
        //   只量冰舱的话，阈值清理把冰搬进淡水之后残差永远是负的，那是**合法转移**不是泄漏。
        double water0 = totalWaterEq(st, dt);
        if (ICE_TRANSPORT_REMAP_ON && !ICE_OPEN_X) {
            for (int sub = 0; sub < nSub; sub++) {
                remapIceStep(g, st, du, dv, dts);
            }
            LAST_ICE_TRANSPORT_MOVED_KG = Math.abs(iceVolumeTotal(st) - vol0)
                    * OceanConstants.RHO_ICE;
            return;
        }
        for (int sub = 0; sub < nSub; sub++) {
            if (ICE_DYN_TRANSPORT_SUBCYCLE && ICE_EVP_ON) {
                IceDynamicsEVP.step(g, st, f, theta, dts);
                for (int j = 1; j < ny - 1; j++) {
                    for (int i = 0; i < nx; i++) {
                        if (!g.isWet(i, j)) continue;
                        int js = j * nx + i;
                        int q = st.idx(i, j, 0);
                        if (st.iceFraction[js] > 1.0e-3) {
                            du[js] = st.iceU[js] - st.uF[q];
                            dv[js] = st.iceV[js] - st.vF[q];
                        } else {
                            du[js] = 0.0;
                            dv[js] = 0.0;
                        }
                    }
                }
            }
            double[] a = st.iceFraction.clone();
            double[] v = st.iceThickness.clone();
            double[] s = st.snowThickness.clone();
            double[] fr = st.iceFreshThickness.clone();
            for (int j = 1; j < ny - 1; j++) {
                for (int i = 0; i < nx; i++) {
                    if (!g.isWet(i, j)) continue;
                    int q = st.idx(i, j, 0);
                    int iE = g.eastOf(i), iW = g.westOf(i);
                    int js = j * nx + i;
                    int qE = j * nx + iE;
                    int qW = j * nx + iW;
                    int qN = (j + 1) * nx + i;
                    int qS = (j - 1) * nx + i;
                    double uE = st.uF[q] + 0.5 * (du[js] + du[qE]);
                    double uW = st.uF[st.idx(g.westOf(i), j, 0)] + 0.5 * (du[qW] + du[js]);
                    double vN = j + 1 < ny - 1
                            ? st.vF[q] + 0.5 * (dv[js] + dv[qN]) : 0.0;
                    double vS = j - 1 > 0
                            ? st.vF[st.idx(i, j - 1, 0)] + 0.5 * (dv[qS] + dv[js]) : 0.0;
                    if (!g.isWet(iE, j)) uE = 0.0;
                    if (!g.isWet(iW, j)) uW = 0.0;
                    if (!g.isWet(i, j + 1)) vN = 0.0;
                    if (!g.isWet(i, j - 1)) vS = 0.0;
                    double aC = a[js], aE = a[qE], aW = a[qW];
                    double aN = a[qN], aS = a[qS];
                    double vC = v[js], vE = v[qE], vW = v[qW];
                    double vNv = v[qN], vSv = v[qS];
                    double sC = s[js], sE = s[qE], sW = s[qW];
                    double sN = s[qN], sS = s[qS];
                    double fC = fr[js], fE = fr[qE], fW = fr[qW];
                    double fN = fr[qN], fS = fr[qS];
                    // ★ 2026-11-20（P3）：x 开边界 —— 边界面用【父】的速度与入流冰，不再周期回卷。
                    if (ICE_OPEN_X && VelocityProjection.OPEN_PARENT != null) {
                        OceanParent par = VelocityProjection.OPEN_PARENT;
                        double zc = g.zOf(j);
                        if (i == 0) {
                            double xf = g.xOf(0) - 0.5 * g.dx;
                            double pu = par.uMs(xf, zc, 0);
                            if (Double.isFinite(pu)) {
                                uW = pu;
                                if (uW > 0.0) {   // 入流：父的冰
                                    double pa = par.iceFraction(xf, zc);
                                    double pv = par.iceThicknessM(xf, zc);
                                    aW = Double.isFinite(pa) ? pa : 0.0;
                                    vW = Double.isFinite(pv) ? pv : 0.0;
                                    sW = 0.0;
                                }
                            }
                        }
                        if (i == nx - 1) {
                            double xf = g.xOf(nx - 1) + 0.5 * g.dx;
                            double pu = par.uMs(xf, zc, 0);
                            if (Double.isFinite(pu)) {
                                uE = pu;
                                if (uE < 0.0) {   // 入流：父的冰
                                    double pa = par.iceFraction(xf, zc);
                                    double pv = par.iceThicknessM(xf, zc);
                                    aE = Double.isFinite(pa) ? pa : 0.0;
                                    vE = Double.isFinite(pv) ? pv : 0.0;
                                    sE = 0.0;
                                }
                            }
                        }
                    }
                    double Fe = uE > 0 ? aC * uE : aE * uE;
                    double Fw = uW > 0 ? aW * uW : aC * uW;
                    double Fn = vN > 0 ? aC * vN : aN * vN;
                    double Fs = vS > 0 ? aS * vS : aC * vS;
                    double aNew = aC - dts / g.dx * (Fe - Fw) - dts / g.dy * (Fn - Fs);
                    double FeV = uE > 0 ? vC * uE : vE * uE;
                    double FwV = uW > 0 ? vW * uW : vC * uW;
                    double FnV = vN > 0 ? vC * vN : vNv * vN;
                    double FsV = vS > 0 ? vSv * vS : vC * vS;
                    double vNew = vC - dts / g.dx * (FeV - FwV) - dts / g.dy * (FnV - FsV);
                    double FeS = uE > 0 ? sC * uE : sE * uE;
                    double FwS = uW > 0 ? sW * uW : sC * uW;
                    double FnS = vN > 0 ? sC * vN : sN * vN;
                    double FsS = vS > 0 ? sS * vS : sC * vS;
                    double sNew = sC - dts / g.dx * (FeS - FwS) - dts / g.dy * (FnS - FsS);
                    double FeF = uE > 0 ? fC * uE : fE * uE;
                    double FwF = uW > 0 ? fW * uW : fC * uW;
                    double FnF = vN > 0 ? fC * vN : fN * vN;
                    double FsF = vS > 0 ? fS * vS : fC * vS;
                    double fNew = fC - dts / g.dx * (FeF - FwF) - dts / g.dy * (FnF - FsF);
                    if (!Double.isFinite(aNew) || !Double.isFinite(vNew) || !Double.isFinite(sNew)
                            || !Double.isFinite(fNew)) continue;
                    // ★ 2026-12-07（守恒对称化，A0-①）：面积归零时，体积与雪**不能静默消失**。
                    //   实测这一行才是丢冰的主项（末端阈值清理只占约 0.1%）。
                    //   与雪同构地并入淡水通量，保证全系统水量守恒。
                    if (aNew < 1.0e-9 && !keepIce) {
                        double vCl = Math.max(0.0, vNew);
                        double vFresh = Math.max(0.0, Math.min(vCl, fNew));
                        double vSea = Math.max(0.0, vCl - vFresh);
                        double dmSea = vSea * OceanConstants.RHO_ICE;
                        double dmFresh = vFresh * OceanConstants.RHO_ICE;
                        double dmS = Math.max(0.0, sNew) * OceanConstants.RHO_SNOW;
                        double dmAll = dmSea + dmFresh + dmS;
                        if (dmAll > 0.0 && !st.itd.hasThermoState()) {
                            st.snowMeltFlux[js] += dmAll / dt;
                            CellBudget.addW(CellBudget.W_ICE, js, dmAll);
                            LAST_ICE_CLEANUP_KG += dmAll;
                            // 只有海水冰的淡水通道归还 4 psu 盐；雪冰的淡水通道无盐。
                            st.iceReturnWater[js] += dmSea / dt;
                            st.iceReturnFreshWater[js] += dmFresh / dt;
                            ICE_DV_CLEANUP += (dmSea + dmFresh) / (OceanConstants.RHO_ICE * dt) * dt;
                            ICE_SALT_CLEANUP_KG += OceanConstants.S_ICE_BULK * dmSea;
                        }
                        aNew = 0.0; vNew = 0.0; sNew = 0.0; fNew = 0.0;
                    }
                    if (aNew > 1.0) {
                        aNew = areaAfterRidging(aNew);   // 2026-11-28：无参数几何闭合，唯一路径
                    }
                    if (aNew > 0.0) {
                        double advectedArea = aNew;
                        double div = (uE - uW) / g.dx + (vN - vS) / g.dy;
                        aNew = areaAfterConvergence(aNew, div, dts);
                        double divV = (FeV - FwV) / g.dx + (FnV - FsV) / g.dy;
                        double hh = Math.max(0.0, vNew) / Math.max(1.0e-9, aNew);
                        aNew = areaAfterVolumeConvergence(aNew, hh, divV, dts);
                        if (keepIce) aNew = Math.min(advectedArea, aNew);
                    }
                    if (vNew < 0.0) vNew = 0.0;
                    if (sNew < 0.0) sNew = 0.0;
                    if (fNew < 0.0) fNew = 0.0;
                    if (fNew > vNew) fNew = vNew;
                    LAST_ICE_TRANSPORT_MOVED_KG += Math.abs(vNew - vC)
                            * OceanConstants.RHO_ICE;
                    st.iceFraction[js] = aNew;
                    st.iceThickness[js] = vNew;
                    st.snowThickness[js] = sNew;
                    st.iceFreshThickness[js] = fNew;
                }
            }
        }
        // 输运后一致性：没有冰面积/体积的格点不能留雪；雪作为融水回海洋。
        for (int j = 1; j < ny - 1; j++) {
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int js = j * nx + i;
                if (!keepIce && (st.iceFraction[js] <= 1.0e-9 || st.iceThickness[js] <= 1.0e-9)) {
                    if (st.snowThickness[js] > 0.0 && !st.itd.hasThermoState()) {
                        st.snowMeltFlux[js] += st.snowThickness[js]
                                * OceanConstants.RHO_SNOW / dt;
                                CellBudget.addW(CellBudget.W_ICE, js, st.snowThickness[js] * OceanConstants.RHO_SNOW);
                        LAST_SNOW_MELT_KG += st.snowThickness[js]
                                * OceanConstants.RHO_SNOW;
                    }
                    // ★ 2026-12-07（守恒对称化，A0-①）：雪被还回淡水收支，**冰也必须还**。
                    //   原实现直接 iceThickness = 0 ⟹ 那点冰既不在冰里、也不在海洋里，全系统丢水。
                    //   现在与雪同构地并入淡水通量：总水量守恒。
                    //   注意：这**不会**让 LAST_ICE_TRANSPORT_REL_ERR 变小 —— 那点冰确实离开了冰舱，
                    //   残差仍约 -1e-8，但它现在是**进了海洋**，不是消失。
                    if (st.iceThickness[js] > 0.0 && !st.itd.hasThermoState()) {
                        double vIce = st.iceThickness[js];
                        double vFresh = Math.max(0.0, Math.min(vIce, st.iceFreshThickness[js]));
                        double vSea = Math.max(0.0, vIce - vFresh);
                        double dmIce = vIce * OceanConstants.RHO_ICE;
                        double dmSea = vSea * OceanConstants.RHO_ICE;
                        double dmFresh = vFresh * OceanConstants.RHO_ICE;
                        st.iceReturnFreshWater[js] += dmFresh / dt;
                        st.snowMeltFlux[js] += dmIce / dt;
                        CellBudget.addW(CellBudget.W_ICE, js, dmIce);
                        LAST_ICE_CLEANUP_KG += dmIce;
                        // ★ 2026-12-11（P21-b）：这里把冰整体倒进**淡水**通道（snowMeltFlux），
                        //   但默认**不还它的 4 psu 盐** ⟹ 海洋少收一笔盐。记体积，供对账/还原。
                        // ★ 2026-12-15：只有海水冰部分记 4 psu；雪冰是淡水，不计盐。
                        ICE_DV_CLEANUP += dmIce / OceanConstants.RHO_ICE;
                        ICE_SALT_CLEANUP_KG += OceanConstants.S_ICE_BULK * dmSea;
                    }
                    st.iceFraction[js] = 0.0;
                    st.iceThickness[js] = 0.0;
                    st.snowThickness[js] = 0.0;
                    st.iceFreshThickness[js] = 0.0;
                }
            }
        }
        // 现在是**真的泄漏报警**：总水量（冰 + 雪 + 淡水）在一步输运里必须守恒。
        LAST_ICE_TRANSPORT_REL_ERR = (totalWaterEq(st, dt) - water0) / Math.max(1.0, vol0);
        // ★ 2026-12-07：输运守恒的最坏值（正值=造冰，负值=丢冰）。RIDGING 关闭时应当 ≈ 0。
        if (Math.abs(LAST_ICE_TRANSPORT_REL_ERR) > Math.abs(LAST_ICE_TRANSPORT_REL_ERR_MAX))
            LAST_ICE_TRANSPORT_REL_ERR_MAX = LAST_ICE_TRANSPORT_REL_ERR;
    }

    /** P21-b 调试（-Deoh.iceledger）：打印某一步之后的「记账 vs 真实」冰量。 */
    private static void ledgerStage(String tag, OceanState st, double[] ice0) {
        double rec = 0.0, tru = 0.0;
        for (int js = 0; js < st.iceThickness.length; js++) {
            rec += (-st.iceSaltFlux[js] - st.iceReturnWater[js]) * SEASON_SECONDS / OceanConstants.RHO_ICE;
            tru += st.iceThickness[js] - ice0[js];
        }
        System.out.println(String.format(java.util.Locale.ROOT,
                "ICELEDGER %-14s rec=%.6e true=%.6e gap=%.6e", tag, rec, tru, rec - tru));
    }

    /**
     * 输运守恒护栏用的**总水量**（单位：m，格平均水当量）。
     * 冰厚 + 雪厚（折水当量）+ 本步已结算但尚未消费的淡水通量（× dt / ρ_fresh）。
     */
    static double totalWaterEq(OceanState st, double dt) {
        double v = iceVolumeTotal(st);
        for (int q = 0; q < st.snowThickness.length; q++)
            v += Math.max(0.0, st.snowThickness[q])
                    * OceanConstants.RHO_SNOW / OceanConstants.RHO_FRESH;
        double flux = 0.0;
        for (int q = 0; q < st.snowMeltFlux.length; q++) flux += st.snowMeltFlux[q];
        return v + flux * dt / OceanConstants.RHO_FRESH;
    }

    static double iceVolumeTotal(OceanState st) {
        double v = 0.0;
        for (int q = 0; q < st.iceThickness.length; q++) v += Math.max(0.0, st.iceThickness[q]);
        return v;
    }

    /**
     * ★★ 2026-11-12（#2 残余的第三个缺口）：**对流调整之后**再用混合层多余热量融冰。
     *
     * <p>为什么需要：季内顺序是「ML 冰步（T 钉到 Tf）→ convectiveAdjust」。后者把下面较暖的水
     * 掺上来 ⟹ 季末快照出现「冰 1.6 m、表层 275.2 K」（NICEDYN 的 ICESNAP 实测）。
     * 物理上掺上来的热量应当先融冰，所以这里用一个能量守恒的后处理把它补上：
     * {@code Q = rho0*cp*h*(T0-Tf)}，融冰 {@code Q/(rho_ice*L_f)}，冷却量按混合层厚度摊匀
     * （保持层结形状，不再造新的不稳定）。零新参数。
     */
    public static void meltIceFromSurfaceHeat(OceanGrid g, OceanState st, double dtSeconds) {
        int nx = g.nx, ny = g.ny;
        for (int j = 1; j < ny - 1; j++) {
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int js = j * nx + i;
                double hi = st.iceThickness[js];
                if (hi <= 1.0e-6) continue;
                int q0 = st.idx(i, j, 0);
                double tf = FreezingPoint.kelvin(st.s[q0]);
                if (!(st.t[q0] > tf)) continue;
                if (basalBudget(st)) {
                    LAST_BASAL_MELT_M += meltFromWarmLayers(st, js, dtSeconds);
                    continue;
                }
                double h = Math.max(g.dz[0], Math.min(st.mixedLayerDepth[js], g.columnDepthM(i, j)));
                double capM = RHO0 * CP_SEA * h * (st.t[q0] - tf)
                        / (OceanConstants.RHO_ICE * OceanConstants.L_FUSION);
                double melted = Math.min(hi, capM);
                double freshBeforeMelt = st.iceFreshThickness[js];
                double mSaltBefore = st.itd.hasThermoState()
                        ? st.itd.thermoTotalIceSaltKgM2(js) : 0.0;
                double mVolBefore = st.itd.hasThermoState()
                        ? st.itd.thermoTotalIceVolumeM(js) : 0.0;
                st.iceThickness[js] = hi - melted;
                st.iceFreshThickness[js] *= Math.max(0.0, (hi - melted) / hi);
                // ★ 2026-12-11（P21-b）：本步只改 bulk，而 PHASE2 的真值在 itd.volume[]。
                //   不同步 ⟹ 下一次 itd.transport 的 syncToState 会把这次融化**静默撤销**
                //   （淡水/盐通量却已经记了）⟹ 海洋凭空多一份融水、少一份盐。
                if (PHASE2 && st.itd.initialized) st.itd.scaleVolume(js, melted / Math.max(1.0e-12, hi));
                // A-2 (2026-12-02): volume reaching zero must zero the AREA too.
                // Definition a>0 <=> h>0. This routine runs before transportIce, so transport
                // normally cleans it; but when transport is off (or a probe samples before
                // transport) the a>0,h=0 state is baked into the annual mean (measured 661 cells).
                if (ICE_STATE_V2 && st.iceThickness[js] <= 1.0e-9) {
                    st.iceThickness[js] = 0.0;
                    st.iceFraction[js] = 0.0;
                    st.iceFreshThickness[js] = 0.0;
                }
                // ★ 2026-11-14（C1）：融冰淡水必须回到海洋（旧版只改冰厚、不记淡水 = 质量汇）。
                // ★ 2026-12-15：雪冰独立状态后，融化必须按海水冰/雪冰分开记盐/淡水。
                if (melted > 0.0 && dtSeconds > 0.0) {
                    if (st.itd.hasThermoState()) {
                        double saltOut = mSaltBefore - st.itd.thermoTotalIceSaltKgM2(js);
                        double massOut = OceanConstants.RHO_ICE
                                * (mVolBefore - st.itd.thermoTotalIceVolumeM(js));
                        addBulkIceExchange(st, js, massOut - saltOut, saltOut, dtSeconds);
                    } else {
                        double freshMelted = Math.max(0.0, freshBeforeMelt - st.iceFreshThickness[js]);
                        double seaMelted = Math.max(0.0, melted - freshMelted);
                        if (seaMelted > 0.0) st.iceSaltFlux[js] += OceanConstants.RHO_ICE * seaMelted / dtSeconds;
                        if (freshMelted > 0.0) st.iceFreshFlux[js] += OceanConstants.RHO_ICE * freshMelted / dtSeconds;
                    }
                }
                double dT = melted * (OceanConstants.RHO_ICE * OceanConstants.L_FUSION)
                        / (RHO0 * CP_SEA * h);
                double acc = 0.0;
                // Include melt cooling in the temperature budget.
                final int bandM = DeepBudget.ON ? DeepBudget.band(g, j) : 0;
                final double cosM = DeepBudget.ON ? Math.max(0.05, g.cosLat(j)) : 1.0;
                for (int k = 0; k < g.nz && acc < h; k++) {
                    st.t[st.idx(i, j, k)] -= dT;
                    if (DeepBudget.ON) DeepBudget.add(bandM, DeepBudget.T_ML, k, -dT * g.dz[k] * cosM);
                    acc += g.dz[k];
                }
                LAST_BASAL_MELT_M += melted;
            }
        }
    }

    /**
     * 2026-12-02 (S7 / K1-b): pairwise convective mixing with a finite rate, replacing the
     * instantaneous block merge. Only two adjacent cells exchange, proportional to their density
     * difference, so the map depends continuously on the state. The rate uses TAU_CONV (1 h).
     */
    public static boolean CONVECT_MIX_ON = true;
    public static int CONVECT_MIX_PASSES = 2;
    public static double TAU_CONV = 3600.0;   // s, convective mixing timescale (hours)

    public static void convectiveMix(OceanGrid g, OceanState st, double dtSeconds) {
        if (!CONVECT_MIX_ON) return;
        int nx = g.nx, ny = g.ny;
        double phi = 1.0 - Math.exp(-dtSeconds / Math.max(1.0, TAU_CONV));
        LAST_CONV_CELLS = 0;
        LAST_CONV_DT = 0.0;
        for (int pass = 0; pass < CONVECT_MIX_PASSES; pass++) {
            for (int j = 1; j < ny - 1; j++)
                for (int i = 0; i < nx; i++) {
                    if (!g.isWet(i, j)) continue;
                    int wl = g.wetLayers[g.idx(i, j)];
                    for (int k = 0; k + 1 < wl; k++) {
                        int qa = st.idx(i, j, k), qb = st.idx(i, j, k + 1);
                        double ra = 1027.8 * (1.0 - Thermohaline.ALPHA * (st.t[qa] - 285.0)
                                + Thermohaline.BETA * (st.s[qa] - 35.0));
                        double rb = 1027.8 * (1.0 - Thermohaline.ALPHA * (st.t[qb] - 285.0)
                                + Thermohaline.BETA * (st.s[qb] - 35.0));
                        if (ra <= rb) continue;
                        double da = g.dz[k], db = g.dz[k + 1];
                        double f = phi * db / (da + db);
                        double dT = st.t[qb] - st.t[qa];
                        st.t[qa] += f * dT;
                        st.t[qb] -= phi * da / (da + db) * dT;
                        LAST_CONV_DT += Math.abs(f * dT);
                        LAST_CONV_CELLS++;
                    }
                }
        }
    }

    public static void convectiveAdjust(OceanGrid g, OceanState st) {
        if (!CONVECT_ADJUST_ON) return;
        int nx = g.nx, ny = g.ny, nz = g.nz;
        // ★ 单调栈（块合并）：每次合并让"块数"减 1 ⟹ 每列最多 nz-1 次合并，必然终止。
        //   初版写成"成对混合 + 回退一步"，在等值/近似等值时会在两个 k 之间打转
        //   （实测一次收尾调用合并了 1.02e9 格次，把 1 年跑成 18 min）——这是自造死循环，已废弃。
        double[] bT = new double[nz], bS = new double[nz], bD = new double[nz], bR = new double[nz];
        int[] bN = new int[nz];
        int cells = 0;
        double sumdT = 0.0;
        for (int j = 1; j < ny - 1; j++) {
            int bandB = DeepBudget.ON ? DeepBudget.band(g, j) : 0;
            double cosB = DeepBudget.ON ? Math.max(0.05, g.cosLat(j)) : 1.0;
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int wl = g.wetLayers[g.idx(i, j)];
                if (wl <= 1) continue;
                int top = 0;
                for (int k = 0; k < wl; k++) {
                    int q = st.idx(i, j, k);
                    bT[top] = st.t[q]; bS[top] = st.s[q]; bD[top] = g.dz[k];
                    bR[top] = rhoOf(st, q); bN[top] = 1; top++;
                    while (top >= 2 && bR[top - 2] > bR[top - 1] + 1.0e-12) {
                        int a = top - 2, b = top - 1;
                        double d = bD[a] + bD[b];
                        double T = (bT[a] * bD[a] + bT[b] * bD[b]) / d;
                        double S = (bS[a] * bD[a] + bS[b] * bD[b]) / d;
                        bT[a] = T; bS[a] = S; bD[a] = d; bN[a] = bN[a] + bN[b];
                        bR[a] = 1027.8 * (1.0 - Thermohaline.ALPHA * (T - 285.0)
                                + Thermohaline.BETA * (S - 35.0));
                        top--;
                        cells++;
                    }
                }
                if (top == wl) continue;   // nothing merged: leave the column untouched
                // write back block values (each block is a contiguous run of layers)
                int k = 0;
                for (int t2 = 0; t2 < top; t2++) {
                    for (int n2 = 0; n2 < bN[t2]; n2++, k++) {
                        int q = st.idx(i, j, k);
                        sumdT += Math.abs(bT[t2] - st.t[q]);
                        if (DeepBudget.ON) {
                            DeepBudget.add(bandB, DeepBudget.T_CONV, k,
                                    (bT[t2] - st.t[q]) * g.dz[k] * cosB);
                                    CellBudget.addT(CellBudget.T_CONV, q, bT[t2] - st.t[q]);
                        }
                        st.t[q] = bT[t2];
                        st.s[q] = bS[t2];
                    }
                }
                // ★ 2026-12-09（P1-4 #2）：对流**把 T/S 混到多深，h 就必须跟到多深**。
                //   原实现只改 T/S、不回写 h ⟹ 剖面被抹平到几百米而 h 仍是 dz0；
                //   下一季 db = g·(α(ts−tb) − β(ss−sb)) ≈ 0 ⟹ 走 K=0 分支 ⟹ h 永远卡在 dz0
                //   （实测 62% 的列贴底，其中 74% 的列 Δρ = −0.19、按判据该混到 ~880 m）。
                //   顶层块 bN[0] 的底深就是这次对流实际混合的深度；只增不减（卷吸进来的深度不能因对流丢失）。
                if (!ML_FREEZE) {
                    double dmix = 0.0;
                    for (int k2 = 0; k2 < bN[0]; k2++) dmix += g.dz[k2];
                    dmix = Math.min(dmix, g.columnDepthM(i, j));
                    int js = j * nx + i;
                    if (dmix > st.mixedLayerDepth[js]) {
                        st.mixedLayerDepth[js] = Math.max(g.dz[0], dmix);
                    }
                }
            }
        }
        LAST_CONV_CELLS = cells;
        LAST_CONV_DT = sumdT;
        TOTAL_CONV_CELLS += cells;
        CONV_CALLS++;
    }

    /**
     * ★ 2026-12-09（P1-4 #3）：密度判据的**混合层底深度**，唯一实现。
     * <p>从表层起找第一条 Δρ > {@link #MLD_JUMP_KGM3} 的界面，在层内线性插值定位；找不到就给整柱深度。
     * <p>WHY: 之前有两份口径——`hLimit`（先判后加 + 插值，正确）与 `diagnoseMixedLayer`（先加后判，多算一层，
     * 对 wl≥2 的列最小只能报 dz0+dz1）。同一份物理两套口径 = A0-⑥-5 违规，且报告值比物理真值系统性偏深一层。
     */
    static double jumpDepthM(OceanGrid g, OceanState st, int i, int j, double rho0, int wl) {
        double hAcc = g.dz[0], rPrev = rho0;
        for (int k = 1; k < wl; k++) {
            int qk = st.idx(i, j, k);
            double rk = 1027.8 * (1.0 - Thermohaline.ALPHA * (st.t[qk] - 285.0)
                    + Thermohaline.BETA * (st.s[qk] - 35.0));
            double d0 = rPrev - rho0, d1 = rk - rho0;
            if (d1 > MLD_JUMP_KGM3) {
                double frac = (d1 > d0) ? (MLD_JUMP_KGM3 - d0) / (d1 - d0) : 0.0;
                frac = Math.min(1.0, Math.max(0.0, frac));
                return Math.min(hAcc + frac * g.dz[k], g.columnDepthM(i, j));
            }
            hAcc += g.dz[k];
            rPrev = rk;
        }
        return Math.min(hAcc, g.columnDepthM(i, j));
    }

    /**
     * 从当前 T/S 诊断混合层深度（密度跳变 0.03 kg/m³）。
     * <p>★ 2026-11-02：h 不是状态量。逐季 h 的算术平均与最终 T/S 不自洽
     * （实测 91% 格点差 &gt;100 m）。输出前用最终年平均 T/S 重诊一次，
     * 保证"报出来的 h"与"报出来的 T/S"是同一个状态。
     */
    static void diagnoseMixedLayer(OceanGrid g, OceanState st) {
        int nx = g.nx, ny = g.ny, nz = g.nz;
        for (int j = 1; j < ny - 1; j++)
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int q0 = st.idx(i, j, 0);
                double r0 = 1027.8 * (1.0 - Thermohaline.ALPHA * (st.t[q0] - 285.0)
                        + Thermohaline.BETA * (st.s[q0] - 35.0));
                int wl = g.wetLayers[g.idx(i, j)];
                if (wl <= 0) continue;
                // ★ 2026-12-08 修复：原实现 hAcc 从 0 起、第一次自加的是 dz[1]，
                //   于是 h = dz[1]（**漏掉表层 dz[0]**），再被 Math.max(dz[0], h) 拉回 dz[0] ⟹
                //   实测 97% 的列 MLD 恰好等于 dz[0]（MLD 退化成一个常数）。
                //   正确做法：从表层开始累加，h = dz[0] + … + dz[k]。
                // ★ 2026-12-09（P1-4 #3）：与 hLimit 共用 jumpDepthM（原实现先加层再判，
                //   报的是跳变层的**底**，对 wl≥2 的列最小只能报 dz0+dz1）。
                double h = jumpDepthM(g, st, i, j, r0, wl);
                if (!ML_FREEZE) st.mixedLayerDepth[j * nx + i] = Math.min(Math.max(g.dz[0], h), g.columnDepthM(i, j));
            }
    }

    public static Result solve(OceanGrid g, OceanState st, double[] surfaceT) {
        return solve(g, st, surfaceT, 50000);
    }

    /**
     * ★ 2026-12-07（T2 账本）：在**解上**逐格求温度稳态方程的两项（adv / diff）。
     *
     * <p>温度在本模型里是**每季直接解稳态**（BiCGSTABT / SOR 两条路径解的是同一个方程），
     * 不是时间推进 ⟹ 残差 = {@code adv + diff}（表层为 Dirichlet 边界，不参与）。
     *
     * <p>⚠ 下面的表达式必须与 {@code solve(...)} 迭代循环里那几行保持一致；改了循环要同步改这里。
     */
    public static void evaluateSteadyTerms(OceanGrid g, OceanState st) {
        if (!CellBudget.ON) return;
        int nx = g.nx, ny = g.ny, nz = g.nz;
        double dx = g.dx, dy = g.dy;
        for (int k = 1; k < nz; k++) {
            double dzE = g.dz[k];
            for (int j = 1; j < ny - 1; j++) {
                for (int i = 0; i < nx; i++) {
                    if (!g.isWet(i, j)) continue;
                    int qe = st.idx(i, j, k);
                    double cvE = kvAt(g, st, i, j, k) / (dzE * dzE);
                    double tE = st.t[qe];
                    double twE = g.isWet(g.westOf(i), j, k) ? st.t[st.idx(g.westOf(i), j, k)] : tE;
                    double teE = g.isWet(g.eastOf(i), j, k) ? st.t[st.idx(g.eastOf(i), j, k)] : tE;
                    double tsE = g.isWet(i, j - 1, k) ? st.t[st.idx(i, j - 1, k)] : tE;
                    double tnE = g.isWet(i, j + 1, k) ? st.t[st.idx(i, j + 1, k)] : tE;
                    double tupE = st.t[st.idx(i, j, k - 1)];
                    double tdnE = (k + 1 < g.wetLayers[g.idx(i, j)]) ? st.t[st.idx(i, j, k + 1)] : tE;
                    double uE = st.u[qe], vE = st.v[qe];
                    double advE = (uE >= 0 ? uE * (tE - twE) / dx : uE * (teE - tE) / dx)
                                + (vE >= 0 ? vE * (tE - tsE) / dy : vE * (tnE - tE) / dy)
                                + advZ(st, i, j, k, tE, dzE);
                    double diffE = khAt(g, k) * (twE + teE - 2.0 * tE) / (dx * dx)
                                 + KH * (tsE + tnE - 2.0 * tE) / (dy * dy)
                                 + cvE * (tupE + tdnE - 2.0 * tE);
                    CellBudget.addT(CellBudget.T_ADV, qe, advE);
                    CellBudget.addT(CellBudget.T_DIFF, qe, diffE);
                }
            }
        }
    }
    public static Result solve(OceanGrid g, OceanState st, double[] surfaceT, int maxIter) {
        int nx = g.nx, ny = g.ny, nz = g.nz;
        double dx = g.dx, dy = g.dy;
        // ★ 2026-11-09（阶段 2）：只钉 k=0 的表层 Dirichlet，绝不重置整柱。
        for (int j = 0; j < ny; j++) {
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                st.t[st.idx(i, j, 0)] = surfaceT[j * nx + i];
                for (int k = 0; k < nz; k++) {
                    int q = st.idx(i, j, k);
                    if (st.s[q] == 0.0) st.s[q] = 35.0;
                }
            }
        }
        int iter = 0;
        double res = 0.0;
        for (; iter < maxIter; iter++) {
            res = 0.0;
            for (int k = 1; k < nz; k++) {
                double dz = g.dz[k];
                for (int j = 1; j < ny - 1; j++) {
                    for (int i = 0; i < nx; i++) {
                        if (!g.isWet(i, j)) continue;
                        int q = st.idx(i, j, k);
                        double cv = kvAt(g, st, i, j, k) / (dz * dz);
                        double t = st.t[q];
                        double tw = g.isWet(g.westOf(i), j, k) ? st.t[st.idx(g.westOf(i), j, k)] : t;
                        double te = g.isWet(g.eastOf(i), j, k) ? st.t[st.idx(g.eastOf(i), j, k)] : t;
                        double ts = g.isWet(i, j - 1, k) ? st.t[st.idx(i, j - 1, k)] : t;
                        double tn = g.isWet(i, j + 1, k) ? st.t[st.idx(i, j + 1, k)] : t;
                        double tup = st.t[st.idx(i, j, k - 1)];
                        // A3: below the seabed (k+1 >= wetLayers) is dry -> zero gradient.
                        double tdn = (k + 1 < g.wetLayers[g.idx(i, j)]) ? st.t[st.idx(i, j, k + 1)] : t;

                        double u = st.u[q], v = st.v[q];
                        double advX = u >= 0 ? u * (t - tw) / dx : u * (te - t) / dx;
                        double advY = v >= 0 ? v * (t - ts) / dy : v * (tn - t) / dy;
                        double adv = advX + advY + advZ(st, i, j, k, t, dz);

                        double diff = khAt(g, k) * (tw + te - 2.0 * t) / (dx * dx)
                                    + KH * (ts + tn - 2.0 * t) / (dy * dy)
                                    + cv * (tup + tdn - 2.0 * t);
                        double diag = 4.0 * khAt(g, k) / (dx * dx) + 4.0 * khAt(g, k) / (dy * dy) + 2.0 * cv
                                    + Math.abs(u) / dx + Math.abs(v) / dy
                                    + advZDiag(st, i, j, k, dz);
                        double target = t + (diff - adv) / diag;
                        double nv = t + SOR * (target - t);
                        st.t[q] = nv;
                        double d = Math.abs(nv - t);
                        if (d > res) res = d;
                    }
                }
            }
            if (res < 1.0e-8) break;
        }
        return new Result(iter, res);
    }

    /**
     * ★ 2026-11-04（A1）：带【矩阵级深层 Dirichlet】的稳态 T 求解。
     *
     * <p>与 {@link #solve(OceanGrid,OceanState,double[],int)} 的区别：
     * <ul>
     *   <li><b>不重置</b>列（保留调用方给的初值——通常是扩散-only 的收敛解）；</li>
     *   <li>k ≥ {@code kDeep} 的格点【不参与迭代】，只作已知邻点（真正的 Dirichlet）；</li>
     *   <li>{@code cosLat=true} 时纬向项用 {@code dx*cos(lat)}（球面度量）。</li>
     * </ul>
     * 算子与已验证的稳态 SOR 完全同源，只改了这三处。
     */
    public static Result solveSteady(OceanGrid g, OceanState st, double[] surfaceT,
                                     int kDeep, boolean cosLat, int maxIter) {
        int nx = g.nx, ny = g.ny, nz = g.nz;
        int kMax = Math.max(1, Math.min(kDeep, nz));
        for (int j = 0; j < ny; j++)
            for (int i = 0; i < nx; i++)
                if (g.isWet(i, j)) st.t[st.idx(i, j, 0)] = surfaceT[j * nx + i];
        int iter = 0;
        double res = 0.0;
        for (; iter < maxIter; iter++) {
            res = 0.0;
            for (int k = 1; k < kMax; k++) {
                double dz = g.dz[k];
                for (int j = 1; j < ny - 1; j++) {
                    double dxc = cosLat ? Math.max(1.0, g.dx * g.cosLat(j)) : g.dx;
                    for (int i = 0; i < nx; i++) {
                        if (!g.isWet(i, j)) continue;
                        int wl = g.wetLayers[g.idx(i, j)];
                        int q = st.idx(i, j, k);
                        double cv = kvAt(g, st, i, j, k) / (dz * dz);
                        double t = st.t[q];
                        double tw = g.isWet(g.westOf(i), j, k) ? st.t[st.idx(g.westOf(i), j, k)] : t;
                        double te = g.isWet(g.eastOf(i), j, k) ? st.t[st.idx(g.eastOf(i), j, k)] : t;
                        double ts = g.isWet(i, j - 1, k) ? st.t[st.idx(i, j - 1, k)] : t;
                        double tn = g.isWet(i, j + 1, k) ? st.t[st.idx(i, j + 1, k)] : t;
                        double tup = st.t[st.idx(i, j, k - 1)];
                        // ★ A1：k+1 ≥ wl 才是干格（海底以下），用零梯度；
                        //   k+1 = kMax 是【深层 Dirichlet 格点】——它是湿的、值是固定的，必须读进来，
                        //   否则深层锚点与上层断开（上一版就是这样把 S 抽到 0.84 的）。
                        double tdn = (k + 1 < wl) ? st.t[st.idx(i, j, k + 1)] : t;
                        double u = st.u[q], v = st.v[q];
                        double advX = u >= 0 ? u * (t - tw) / dxc : u * (te - t) / dxc;
                        double advY = v >= 0 ? v * (t - ts) / g.dy : v * (tn - t) / g.dy;
                        double adv = advX + advY + advZ(st, i, j, k, t, dz);
                        double diff = khAt(g, k) * (tw + te - 2.0 * t) / (dxc * dxc)
                                    + KH * (ts + tn - 2.0 * t) / (g.dy * g.dy)
                                    + cv * (tup + tdn - 2.0 * t);
                        double diag = 4.0 * khAt(g, k) / (dxc * dxc) + 4.0 * khAt(g, k) / (g.dy * g.dy) + 2.0 * cv
                                    + Math.abs(u) / dxc + Math.abs(v) / g.dy
                                    + advZDiag(st, i, j, k, dz);
                        double target = t + (diff - adv) / diag;
                        double nv = t + SOR * (target - t);
                        st.t[q] = nv;
                        double dd = Math.abs(nv - t);
                        if (dd > res) res = dd;
                    }
                }
            }
            if (res < 1.0e-8) break;
        }
        return new Result(iter, res);
    }

    /**
     * ⚠ 2026-11-12 更正（约定 4：历史段落必须自证是历史）：下面这句的「默认 false」已过期 —— **当前字段行 = true**。
     * ★ 2026-11-04（A3）：内部冰点 active-set 的【收尾投影】。（历史）默认 false ⟹ 逐位不变。
     *
     * <p>稳态 T 方程里没有相变项，所以冰下 k=1–2 可以稳定地停在 Tf 以下
     * （A1 收口实测：±86.3° 各 2 格，T=271.228 K、Tf=271.279 K，差 0.051 K）。
     * 真实的海洋不会留下过冷水：多出来的冷量由**结冰释放的潜热**补上。
     *
     * <pre>  dm = ρ0 cp (Tf − T) / L_f  [kg/m³]  ⟹  dhi = dm·dz/ρ_ice  [m]（按 1 m²）</pre>
     *
     * <p>常数与边界与 {@link PrognosticT#FREEZE_LEDGER_ON} 完全一致（L_f / ρ_ice 的出处写在那边）；
     * <b>不做盐析</b>（冰视为留住自己的盐），所以 S 不动、总盐不变。
     * <p>投影把格点钉在 Tf(S)，是 active-set 的"固定"一侧；再解一次方程即可让邻点适应。
     *
     * <p>⚠ <b>只能在【解 T】之后调用</b>。`solveSteady` 也被用来解 S（把 S 临时放进 t），
     * 把投影放进 solveSteady 会把"盐度"当温度钉到 Tf ⟹ 实测 S 冲到 271.3 psu。
     * 所以它是**显式调用**（调用方明确知道这是 T），不是求解器的收尾。
     *
     * <p>★ <b>实测否决（2026-11-04，NFREEZE2）</b>：把这份亏损真的记成**表面冰**
     * （{@code INTERIOR_FREEZE_ICE_ON=true}）跑 1 年，会经冰-反照率/冰热阻反馈失控：
     * 冰均值 <b>58.6 m</b>、最大 <b>12,670 m</b>、923/3356 格有冰，T 上限 307.3 K。
     * 与 2026-11-02 的"全柱钳制 + 结冰 + brine"是同一机制（那次数值更差：冰 3.8e5 m）。
     * ⟹ 记账本身留着（有量、可审计），但**默认不落到冰上**；只钉温度并报告那笔热量。
     */
    public static boolean INTERIOR_FREEZE_ON = true;

    /**
     * 诊断（默认关，零影响）：对指定世界坐标 (x,z) 打印**逐季**的混合层/冰收支。
     * <p>为什么需要：P484 的 SEASON 门报出「整年有冰，而四季平均都在冰点之上」的格（12% 湿格），
     * 而 ML 冰块里 {@code tbar} 一有冰就被钉到 Tf —— 两者按代码不该同时成立 ⟹ 必须逐季看，
     * 不能靠读代码推断（A6「用探针检验假设」）。
     */
    /** 累计底部融化量（m，诊断）。 */
    public static double LAST_BASAL_MELT_M = 0.0;
    /**
     * 诊断（默认关）：表面步**实际交付**的热量积分（QAPP_SUM_J，J）与
     * 原始有效通量积分（QRAW_SUM_J = q·dtS·area，J）。用于对 DSF 的 netHeatFlux 与
     * 海洋实际吸热（FDIFF）之间的 ~12 W/m² 差。默认 false ⟹ 逐位不变。
     */
    public static boolean QAPP_DIAG = false;
    public static double QAPP_SUM_J = 0.0, QRAW_SUM_J = 0.0, QSW_SUM_J = 0.0, QSWTOP_SUM_J = 0.0, QCOUP_SUM_J = 0.0, QTF_SUM_J = 0.0;
    /** 累计表面融冰量（m，诊断；#4 B；last* 前缀不进 A7 数值表）。 */
    public static double LAST_SURFACE_MELT_M = 0.0;
    public static boolean ICE_TRACE = false;
    /**
     * ★ 2026-11-19（A-1 **纯诊断**）：记录"季末过冷"（混合层均值低于冰点）的分布。
     * 默认 false ⟹ 零开销（整段在一个 if 里）。不改任何物理量。
     * 过冷发生在 `tbar = tf` 之前：这里在钳制**之前**取 `tf − tbar`。
     */
    public static boolean SUBCOOL_TRACE = false;
    /** 最大过冷 [K]；last* 前缀 ⟹ 不进 A7 的数值表（与既有诊断同惯例）。 */
    public static double lastSubcoolMaxK = 0.0;
    public static final double[] lastSubcoolByBand = new double[3];
    public static final double[] lastSubcoolBySeason = new double[4];
    public static long lastSubcoolCells = 0L;
    public static long lastIceCells = 0L;
    /** 只打印 |lat - ICE_TRACE_LAT| < 1 度**且有冰**的格（每条一行/季）。 */
    public static double ICE_TRACE_LAT = -999.0;
    /**
     * ★ 2026-11-19（P1 仪器，**纯诊断**）：逐季打印一格冰/能量收支（默认关）。
     *
     * <p>只读：不改任何状态、不进 configStamp；关掉时整段被短路。
     * <p>用法：{@code -Deoh.icebudget=true -Deoh.icebudget.lat=-88.7}，或探针调
     * {@link #setIceBudgetTrace(boolean, double)}（同 JVM 内 A/B，不必重启）。
     * <p>打印字段：{@code tbar0} = 冰步前混合层均温、{@code tf} = 冰点、{@code resetJ} =
     * {@code rho0*cp*h*(tf-tbar0)}（`tbar=tf` 这一步凭空补入的热量）、{@code latentJ} =
     * 本季净结冰的潜热、{@code grow/melt/basal} = 分子步累计。
     */
    private static boolean ICE_BUDGET = Boolean.getBoolean("eoh.icebudget");
    private static double ICE_BUDGET_LAT =
            Double.parseDouble(System.getProperty("eoh.icebudget.lat", "999"));

    /** P1 仪器开关（探针用；不是物理开关，不进 A7 表）。 */
    public static void setIceBudgetTrace(boolean on, double latDeg) {
        ICE_BUDGET = on;
        ICE_BUDGET_LAT = latDeg;
    }
    /**
     * ★ A3 实测否决：投影时是否把这笔潜热记成表面冰。默认 false；
     * 打开会失控（见上），只作为证据保留。
     */
    public static boolean INTERIOR_FREEZE_ICE_ON = false;
    /** 投影统计：被钉住的格点数、生成的等效冰厚 [m]、释放的潜热 [J/m²·格点] 与总亏损 [K]。 */
    public static int LAST_IF_CELLS = 0;
    public static double LAST_IF_ICE = 0.0;
    public static double LAST_IF_J = 0.0;
    public static double LAST_IF_DEFICIT = 0.0;

    public static void applyInteriorFreezing(OceanGrid g, OceanState st) {
        LAST_IF_CELLS = 0; LAST_IF_ICE = 0.0; LAST_IF_J = 0.0; LAST_IF_DEFICIT = 0.0;
        int nx = g.nx, ny = g.ny, nz = g.nz;
        for (int j = 1; j < ny - 1; j++)
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int js = j * nx + i;
                int wl = Math.min(nz, g.wetLayers[g.idx(i, j)]);
                for (int k = 1; k < wl; k++) {
                    int q = st.idx(i, j, k);
                    double tf = FreezingPoint.kelvin(st.s[q]);
                    double t = st.t[q];
                    if (!(t < tf)) continue;
                    double deficit = tf - t;
                    // ★ 2026-11-11：冰点投影是"凭空加热"，单独记账（默认关）。
                    if (DeepBudget.ON)
                        DeepBudget.add(DeepBudget.band(g, j), DeepBudget.T_FRZ_FINAL, k,
                                deficit * g.dz[k] * Math.max(0.05, g.cosLat(j)));
                                CellBudget.addT(CellBudget.T_FRZ, q, deficit);
                    st.t[q] = tf;
                    double massIce = RHO0 * CP_SEA * deficit / PrognosticT.L_FUSION;
                    double dhi = massIce * g.dz[k] / PrognosticT.RHO_ICE;
                    if (INTERIOR_FREEZE_ICE_ON) st.iceThickness[js] += dhi;
                    LAST_IF_CELLS++;
                    LAST_IF_ICE += dhi;
                    LAST_IF_J += RHO0 * CP_SEA * deficit * g.dz[k];
                    LAST_IF_DEFICIT += deficit;
                }
            }
    }

    /**
     * 最小盐度输运：与 T 同一 u/v、KH、KV；表面只由 E-P 淡水通量约束。
     *
     * <p>这是 provisional：尚未加入海冰结冰/融冰盐通量，也未把 S 反馈到 EOS。
     * 表面盐通量 rho*KV*(S1-S0)/dz0 = S0*Fw，Fw 正 = 淡水进入海洋。
     */
    public static Result solveSalinity(OceanGrid g, OceanState st, SeaSurfaceForcing f,
                                       double theta, int maxIter) {
        int nx = g.nx, ny = g.ny, nz = g.nz;
        double dx = g.dx, dy = g.dy;
        double dz0 = g.dz[0];
        double a0 = RHO0 * KV / dz0;
        // 盐度不由本方法重设为 35；初值/总盐量由调用方或世界盐库存给定。
        double salt0 = 0.0, vol = 0.0;
        for (int j = 1; j < ny - 1; j++) {
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                for (int k = 0; k < nz; k++) {
                    salt0 += st.s[st.idx(i, j, k)] * g.dz[k];
                    vol += g.dz[k];
                }
            }
        }
        // 固定体积：去掉 E-P 的面积平均；只让空间异常驱动盐度。
        // forcing 只算一次，避免在迭代里反复调用昂贵的 PrecipField/Radiation。
        double[] fwSurf = new double[nx * ny];
        double fwSum = 0.0;
        double iceSum = 0.0;
        int clamp = 0;
        int fwN = 0;
        for (int j = 1; j < ny - 1; j++) {
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                // ★ 2026-12-15（标准 P4）：FLUX_BOUNDARY 路径已有共享 FW_WATER；旧控制臂才退回原地计算。
                boolean usePrepared = StaticOceanSolver.FLUX_BOUNDARY_ON
                        && FW_SURF_SEASON != null && FW_SURF_SEASON.length == nx * ny;
                double v = usePrepared ? FW_SURF_SEASON[g.idx(i, j)]
                        : effectiveFreshwaterKgM2S(f, st, i, j, theta);
                // ★ 2026-11-02：结冰/融冰的盐通量并入 3D 盐度求解器的表层淡水收支。
                iceSum += st.iceSaltFlux[g.idx(i, j)];
                v += st.iceSaltFlux[g.idx(i, j)];
                st.iceSaltFlux[g.idx(i, j)] = 0.0;
                fwSurf[g.idx(i, j)] = v;
                fwSum += v;
                fwN++;
            }
        }
        double fwMean = fwN > 0 ? fwSum / fwN : 0.0;
        for (int j = 1; j < ny - 1; j++) {
            for (int i = 0; i < nx; i++) {
                if (g.isWet(i, j)) fwSurf[g.idx(i, j)] -= fwMean;
            }
        }
        int iter = 0;
        double res = 0.0;
        for (; iter < maxIter; iter++) {
            res = 0.0;
            for (int j = 1; j < ny - 1; j++) {
                for (int i = 0; i < nx; i++) {
                    if (!g.isWet(i, j)) continue;
                    int q0 = st.idx(i, j, 0);
                    double fw = fwSurf[g.idx(i, j)];
                    // ★ 2026-11-02：这里保留【稳定版】表面盐度（dz0 扩散平衡）。
                    // 混合层盐收支 rho h dS0/dt = rho KV (Sb-S0)/delta - S0 Fw - rho h adv
                    // 的公式是对的，但它的平流项是 advective form：实测非守恒
                    // （每季 corr 到 0.064 psu、clamp 1.1e4 次、h 从 631 恶化到 1231 m、
                    //  亚冰点 134 -> 982）。必须先有【守恒的 flux-form 平流】再启用，
                    // 否则是把一个正确的方程用错误的离散在跑。
                    double s0;
                    if (ML_SALT_ON) {
                        // stage 1：混合层盐收支（h 参与，E−P/brine 不再被 a0 吞掉）
                        int js2 = j * nx + i;
                        double hm = Math.max(dz0, st.mixedLayerDepth[js2]);
                        double zc = 0.0;
                        int kb = nz - 1;
                        for (int k = 0; k < nz; k++) {
                            double zk = zc + 0.5 * g.dz[k];
                            if (zk > hm) { kb = k; break; }
                            zc += g.dz[k];
                        }
                        double sb = st.s[st.idx(i, j, kb)];
                        double delta = Math.max(0.5 * g.dz[kb], (zc + 0.5 * g.dz[kb]) - hm);
                        double baseC = KV_DEEP / delta;
                        double fwC = fw / RHO0;
                        double s = st.s[q0];
                        double sw = g.isWet(g.westOf(i), j) ? st.s[st.idx(g.westOf(i), j, 0)] : s;
                        double se = g.isWet(g.eastOf(i), j) ? st.s[st.idx(g.eastOf(i), j, 0)] : s;
                        double ss = g.isWet(i, j - 1) ? st.s[st.idx(i, j - 1, 0)] : s;
                        double sn = g.isWet(i, j + 1) ? st.s[st.idx(i, j + 1, 0)] : s;
                        double u0 = st.u[q0], v0 = st.v[q0];
                        double aS = (u0 >= 0 ? u0 : -u0) / dx + (v0 >= 0 ? v0 : -v0) / dy;
                        double b = (u0 >= 0 ? -u0 * sw / dx : u0 * se / dx)
                                 + (v0 >= 0 ? -v0 * ss / dy : v0 * sn / dy);
                        s0 = (baseC * sb - hm * b) / (fwC + baseC + hm * aS);
                    } else {
                        double den = a0 + fw;
                        s0 = den > 1.0e-12 ? a0 * st.s[st.idx(i, j, 1)] / den : 50.0;
                    }
                    if (s0 > 50.0) { s0 = 50.0; clamp++; }
                    if (s0 < 0.0) { s0 = 0.0; clamp++; }
                    double old = st.s[q0];
                    double nv = old + SOR * (s0 - old);
                    if (nv < 0.0) { nv = 0.0; clamp++; }
                    if (nv > 50.0) { nv = 50.0; clamp++; }
                    st.s[q0] = nv;
                    res = Math.max(res, Math.abs(nv - old));
                }
            }
            for (int k = 1; k < nz; k++) {
                double dz = g.dz[k];
                for (int j = 1; j < ny - 1; j++) {
                    for (int i = 0; i < nx; i++) {
                        if (!g.isWet(i, j)) continue;
                        int q = st.idx(i, j, k);
                        double cv = kvAt(g, st, i, j, k) / (dz * dz);
                        double s = st.s[q];
                        double sw = g.isWet(g.westOf(i), j, k) ? st.s[st.idx(g.westOf(i), j, k)] : s;
                        double se = g.isWet(g.eastOf(i), j, k) ? st.s[st.idx(g.eastOf(i), j, k)] : s;
                        double ss = g.isWet(i, j - 1, k) ? st.s[st.idx(i, j - 1, k)] : s;
                        double sn = g.isWet(i, j + 1, k) ? st.s[st.idx(i, j + 1, k)] : s;
                        double sup = st.s[st.idx(i, j, k - 1)];
                        double sdn = (k + 1 < nz) ? st.s[st.idx(i, j, k + 1)] : s;
                        double u = st.u[q], v = st.v[q];
                        double advX = u >= 0 ? u * (s - sw) / dx : u * (se - s) / dx;
                        double advY = v >= 0 ? v * (s - ss) / dy : v * (sn - s) / dy;
                        double diff = khAt(g, k) * (sw + se - 2.0 * s) / (dx * dx)
                                    + KH * (ss + sn - 2.0 * s) / (dy * dy)
                                    + cv * (sup + sdn - 2.0 * s);
                        double diag = 4.0 * khAt(g, k) / (dx * dx) + 4.0 * khAt(g, k) / (dy * dy) + 2.0 * cv
                                    + Math.abs(u) / dx + Math.abs(v) / dy;
                        double target = s + (diff - advX - advY) / diag;
                        double nv = s + SOR * (target - s);
                        if (nv < 0.0) { nv = 0.0; clamp++; }
                        if (nv > 50.0) { nv = 50.0; clamp++; }
                        st.s[q] = nv;
                        double d = Math.abs(nv - s);
                        if (d > res) res = d;
                    }
                }
            }
            if (res < 1.0e-8) break;
        }
        double salt1 = 0.0;
        for (int j = 1; j < ny - 1; j++) {
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                for (int k = 0; k < nz; k++) salt1 += st.s[st.idx(i, j, k)] * g.dz[k];
            }
        }
        double corrOut = 0.0;
        if (vol > 0.0) {
            corrOut = (salt0 - salt1) / vol;
            if (corrOut != 0.0) {
                for (int j = 1; j < ny - 1; j++) {
                    for (int i = 0; i < nx; i++) {
                        if (!g.isWet(i, j)) continue;
                        for (int k = 0; k < nz; k++) {
                            int q = st.idx(i, j, k);
                            st.s[q] = Math.max(0.0, Math.min(50.0, st.s[q] + corrOut));
                        }
                    }
                }
            }
        }
        LAST_SALT0 = salt0; LAST_SALT1 = salt1; LAST_CORR = corrOut;
        LAST_ICE = iceSum; LAST_CLAMP = clamp;
        System.out.println("SALT salt0=" + salt0 + " salt1=" + salt1
            + " corr=" + corrOut + " ice=" + iceSum + " clamp=" + clamp);
        return new Result(iter, res);
    }

    /**
     * 通量边界版：k=0 不再固定，而由
     *   Q_net(T0) = rho*Cp*KV*(T0-T1)/dz0
     * 解出；正 Q = 进入海洋。若 Q(Tf)<0 则结冰，T0=Tf。
     */
    public static Result solve(OceanGrid g, OceanState st, double[] surfaceT,
                               SeaSurfaceForcing f, double theta, int maxIter) {
        int nx = g.nx, ny = g.ny, nz = g.nz;
        double dx = g.dx, dy = g.dy;
        double dz0 = g.dz[0];
        double rhoCpKv = RHO0 * CP_SEA * KV;
        // ★ 2026-11-09（阶段 2）：只钉 k=0 的表层 Dirichlet，绝不重置整柱。
        for (int j = 0; j < ny; j++) {
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                st.t[st.idx(i, j, 0)] = surfaceT[j * nx + i];
                for (int k = 0; k < nz; k++) {
                    int q = st.idx(i, j, k);
                    if (st.s[q] == 0.0) st.s[q] = 35.0;
                }
            }
        }
        int iter = 0;
        double res = 0.0;
        for (; iter < maxIter; iter++) {
            res = 0.0;
            // surface flux boundary
            for (int j = 1; j < ny - 1; j++) {
                for (int i = 0; i < nx; i++) {
                    if (!g.isWet(i, j)) continue;
                    int q0 = st.idx(i, j, 0);
                    double t1 = st.t[st.idx(i, j, 1)];
                    int x = (int) Math.round(g.xOf(i));
                    int z = (int) Math.round(g.zOf(j));
                    double qf = f.netHeatFluxWm2(x, z, theta, SurfaceTemperatureSolver.T_FREEZE);
                    double t0;
                    if (Double.isNaN(qf)) {
                        t0 = st.t[q0];
                    } else if (qf < 0.0) {
                        t0 = SurfaceTemperatureSolver.T_FREEZE;
                    } else {
                        double lo = SurfaceTemperatureSolver.T_FREEZE, hi = 400.0;
                        double flo = qf;
                        double fhi = f.netHeatFluxWm2(x, z, theta, hi);
                        if (Double.isNaN(fhi) || flo * fhi > 0.0) {
                            t0 = st.t[q0];
                        } else {
                            for (int it = 0; it < 20; it++) {
                                double mid = 0.5 * (lo + hi);
                                double fm = f.netHeatFluxWm2(x, z, theta, mid) - rhoCpKv * (mid - t1) / dz0;
                                double floR = flo - rhoCpKv * (lo - t1) / dz0;
                                if (floR * fm <= 0.0) hi = mid;
                                else { lo = mid; flo = f.netHeatFluxWm2(x, z, theta, mid); }
                            }
                            t0 = 0.5 * (lo + hi);
                        }
                    }
                    double old = st.t[q0];
                    double nv = old + SOR * (t0 - old);
                    st.t[q0] = nv;
                    res = Math.max(res, Math.abs(nv - old));
                }
            }
            for (int k = 1; k < nz; k++) {
                double dz = g.dz[k];
                for (int j = 1; j < ny - 1; j++) {
                    for (int i = 0; i < nx; i++) {
                        if (!g.isWet(i, j)) continue;
                        int q = st.idx(i, j, k);
                        double cv = kvAt(g, st, i, j, k) / (dz * dz);
                        double t = st.t[q];
                        double tw = g.isWet(g.westOf(i), j, k) ? st.t[st.idx(g.westOf(i), j, k)] : t;
                        double te = g.isWet(g.eastOf(i), j, k) ? st.t[st.idx(g.eastOf(i), j, k)] : t;
                        double ts = g.isWet(i, j - 1, k) ? st.t[st.idx(i, j - 1, k)] : t;
                        double tn = g.isWet(i, j + 1, k) ? st.t[st.idx(i, j + 1, k)] : t;
                        double tup = st.t[st.idx(i, j, k - 1)];
                        // A3: below the seabed (k+1 >= wetLayers) is dry -> zero gradient.
                        double tdn = (k + 1 < g.wetLayers[g.idx(i, j)]) ? st.t[st.idx(i, j, k + 1)] : t;

                        double u = st.u[q], v = st.v[q];
                        double advX = u >= 0 ? u * (t - tw) / dx : u * (te - t) / dx;
                        double advY = v >= 0 ? v * (t - ts) / dy : v * (tn - t) / dy;
                        double adv = advX + advY + advZ(st, i, j, k, t, dz);

                        double diff = khAt(g, k) * (tw + te - 2.0 * t) / (dx * dx)
                                    + KH * (ts + tn - 2.0 * t) / (dy * dy)
                                    + cv * (tup + tdn - 2.0 * t);
                        double diag = 4.0 * khAt(g, k) / (dx * dx) + 4.0 * khAt(g, k) / (dy * dy) + 2.0 * cv
                                    + Math.abs(u) / dx + Math.abs(v) / dy
                                    + advZDiag(st, i, j, k, dz);
                        double target = t + (diff - adv) / diag;
                        double nv = t + SOR * (target - t);
                        st.t[q] = nv;
                        double d = Math.abs(nv - t);
                        if (d > res) res = d;
                    }
                }
            }
            if (res < 1.0e-8) break;
        }
        return new Result(iter, res);
    }

    /**
     * ★ 2026-11-20（P2）：耦合表面步 —— 水柱只看到「冰覆盖后的真实通量」，按日子步。
     *
     * <p>{@code qW = (1-a)*q_open(T) + a*q_cond}，其中 {@code q_cond} 是
     * {@link #iceSurfaceFlux} 解出的冰内导热（正 = 海洋失热）。到冰点即冻结、高于冰点且有冰即融化，
     * 潜热全部从同一水柱扣除；不再由 {@code tbar = tf} 事后补热。
     * <p>只被 {@link #SURFACE_FLUX_COUPLED} 调用；默认不执行 ⟹ 逐位不变。
     */
    static double coupledSurfaceT(OceanGrid g, OceanState st, SeaSurfaceForcing f, double theta,
                                  int i, int j, int js, double h, double tbar, double sbar, double dt) {
        int x = (int) Math.round(g.xOf(i));
        int z = (int) Math.round(g.zOf(j));
        int n = Math.min(30, Math.max(1, (int) Math.round(dt / 86400.0)));
        double dtSub = dt / n;
        double capM = RHO0 * CP_SEA * Math.max(1.0, h);
        double V = Math.max(0.0, st.iceThickness[js]);
        double a = Math.max(0.0, Math.min(1.0, st.iceFraction[js]));
        // ★ 2026-11-20（P2/P3 实测）：**面积与体积必须自洽**。运输/年平收尾可能留下 a=0、V>0 的状态；
        //   此时 h_i=V/a 无定义、被当成「无冰」，耦合步就会拿【整个开水面通量】去冻水 ⟹
        //   实测 -53.75° 的格一个季节冻 7.1 m（3 年 28.8 m，且与冰输运开关无关）。
        //   这里按已有的参考厚度 H_ICE_REF 补面积（不新增常数），只在不自洽时才生效。
        if (V > 1.0e-9 && a <= 1.0e-9) {
            a = iceAreaFromVolume(V);   // A-1: 连续补初值
        }
        double T = tbar;
        for (int s = 0; s < n; s++) {
            double tf = FreezingPoint.kelvin(sbar);
            double hIce = a > 1.0e-6 ? V / a : 0.0;
            double qOpen = f.netHeatFluxWm2(x, z, theta, T, 0.0);
            if (!Double.isFinite(qOpen)) qOpen = 0.0;
            double qCond = 0.0;
            if (a > 1.0e-6) {
                // ★★ 2026-11-20（P2 修正）：iceSurfaceFlux 的返回值有两种含义：
                //   · qf >= 0 时它原样返回 qf —— 那是【大气供热、冰面在融化】（正 = 进入冰面），
                //   · qf < 0 时它返回 (tf-ts)/R —— 那才是【海洋经冰失热】。
                //   旧写法把两者都当「海洋失热」减掉 ⟹ 在「大气比冰面暖」的格（-53.75°，qOpen=+276 W/m²）
                //   反而每子步冻 0.24 m，一季 7.1 m、3 年 28.8 m（实测 gt4.log）。
                //   正确做法：融化分支只减冰体积、不动水温；只有传导分支才让水失热。
                double qf = f.netHeatFluxWm2(x, z, theta, tf, 1.0, hIce);
                if (Double.isFinite(qf) && qf >= 0.0) {
                    double dm = Math.min(V, qf * dtSub
                            / (OceanConstants.RHO_ICE * OceanConstants.L_FUSION));
                    V -= dm;
                    lastCplMeltM += dm;
                    a = V <= 1.0e-9 ? 0.0 : a;   // 2026-11-28：融化只减体积，面积不动
                    qCond = 0.0;
                    if (D3_ICE_ATMOS_ON) st.iceSurfaceTemp[js] = OceanConstants.T_ICE0;
                } else {
                    double pond = MELT_POND_CESM_ON
                        ? st.meltPondArea[js] / Math.max(a, 1.0e-9) : 0.0;
                qCond = iceSurfaceFlux(f, theta, x, z, tf, hIce, 1.0, 0.0, pond);
                    if (D3_ICE_ATMOS_ON) st.iceSurfaceTemp[js] = LAST_ICE_SURFACE_TEMP;
                    if (!Double.isFinite(qCond)) qCond = 0.0;
                }
            }
            double qW = (1.0 - a) * qOpen - a * qCond;
            if (QAPP_DIAG) QCOUP_SUM_J += qW * dtSub * g.cellAreaM2(j);
            addBandFlux(g, j, qW);
            addBandSw(g, j, f.shortwaveWm2(x, z, theta, T));
            addBandComp(g, j, f.surfaceFluxComponents(x, z, theta, T, a));
            addBandAir(g, j, f.airState(x, z, theta));
            double Tn = T + qW * dtSub / capM;
            if (!Double.isFinite(Tn)) Tn = T;
            final double Vbefore = V;
            if (s < 6 && ICE_BUDGET && ((i == 11 && j == 21) || (i == 58 && j == 57))) {
                System.out.println(String.format(java.util.Locale.ROOT,
                        "CPLSUB s=%d a=%.4f V=%.4f h=%.3f qOpen=%.1f qCond=%.1f qW=%.1f Tn=%.3f tf=%.3f",
                        s, a, V, hIce, qOpen, qCond, qW, Tn, tf));
            }
            if (Tn < tf) {
                double dm = (tf - Tn) * capM / (OceanConstants.RHO_ICE * OceanConstants.L_FUSION);
                V += dm;
                if (ICE_CAP_ON && V > OceanConstants.ICE_MAX) V = OceanConstants.ICE_MAX;
                a = Math.min(1.0, a + dm / H_FRAZIL_MIN);   // A-1: 只按新增体积增长面积
                lastCplFreezeM += dm;
                T = tf;
            } else if (Tn > tf && V > 1.0e-9) {
                double need = (Tn - tf) * capM / (OceanConstants.RHO_ICE * OceanConstants.L_FUSION);
                double dm = Math.min(V, need);
                V -= dm;
                a = V <= 1.0e-9 ? 0.0 : a;   // 2026-11-28：融化只减体积，面积不动
                lastCplMeltM += dm;
                T = tf + Math.max(0.0, (Tn - tf)
                        - dm * OceanConstants.RHO_ICE * OceanConstants.L_FUSION / capM);
            } else {
                T = Tn;
            }
            if (s < 6 && ICE_BUDGET && ((i == 11 && j == 21) || (i == 58 && j == 57))) {
                System.out.println(String.format(java.util.Locale.ROOT,
                        "CPLSUB_END s=%d dV=%.4f T=%.3f", s, V - Vbefore, T));
            }
        }
        st.iceThickness[js] = Math.max(0.0, V);
        st.iceFraction[js] = Math.max(0.0, Math.min(1.0, a));
        if (st.iceThickness[js] <= 1.0e-9) { st.iceThickness[js] = 0.0; st.iceFraction[js] = 0.0; }
        return T;
    }

    /**
     * Phase 1 diagnostic arm (default OFF, -Deoh.phase1=true): substep the surface
     * heat flux over the existing iceSteps and clamp the ML mean to Tf each substep.
     * It does NOT add ice or salt: the would-be ice is recorded for diagnosis only.
     * This isolates the "one season step" effect; it is not a production fix.
     */
    static boolean phase1SurfaceStep(OceanGrid g, OceanState st, SeaSurfaceForcing f,
                                     double theta, int i, int j, int js,
                                     double h, double dt) {
        if (!PHASE1) return false;
        int steps = Math.min(30, Math.max(1, (int) Math.round(dt / 86400.0)));
        double dtSub = dt / steps;
        double hMl = Math.max(g.dz[0], h);
        int q0 = st.idx(i, j, 0);
        for (int sub = 0; sub < steps; sub++) {
            double ts = st.t[q0];
            double ice = st.iceFraction[js];
            double q = f.netHeatFluxWm2((int) Math.round(g.xOf(i)),
                    (int) Math.round(g.zOf(j)), theta, ts, ice);
            double qsw = f.shortwaveWm2((int) Math.round(g.xOf(i)),
                    (int) Math.round(g.zOf(j)), theta, ts);
            q = q - qsw + qswLayer(qsw, g.dz, 0);
            double dep = 0.0, sum = 0.0, wsum = 0.0;
            for (int k = 0; k < g.nz && dep < hMl; k++) {
                double w = Math.min(g.dz[k], hMl - dep);
                sum += st.t[st.idx(i, j, k)] * w;
                wsum += w;
                dep += g.dz[k];
            }
            double tbar = wsum > 0.0 ? sum / wsum : ts;
            double dT = q * dtSub / (RHO0 * CP_SEA * hMl);
            double tbarNew = tbar + dT;
            double tf = FreezingPoint.kelvin(st.s[q0]);
            if (tbarNew < tf) {
                lastPhase1WouldBeIceM += RHO0 * CP_SEA * hMl * (tf - tbarNew)
                        / (OceanConstants.RHO_ICE * OceanConstants.L_FUSION);
                lastPhase1Events++;
                dT += tf - tbarNew;
            }
            dep = 0.0;
            for (int k = 0; k < g.nz && dep < hMl; k++) {
                st.t[st.idx(i, j, k)] += dT;
                dep += g.dz[k];
            }
        }
        return true;
    }

    /** Phase 1 diagnostics: would-be ice from the substepped ML clamp [m, sum over events]. */
    public static double lastPhase1WouldBeIceM = 0.0;
    public static long lastPhase1Events = 0L;

    /** Diagnostic-only: -Deoh.phase1=true. Default false => bitwise unchanged. */
    private static final boolean PHASE1 = Boolean.getBoolean("eoh.phase1");

    /**
     * Phase 2 candidate (default OFF, -Deoh.phase2=true): substep the open-water
     * surface flux only, and let the ocean form/melt ice at Tf. The ice-covered
     * atmospheric flux stays in the existing ice branch (qAtTf/iceSurfaceFlux),
     * so the two paths do not both cool the water. No new constants.
     */

    // ==================================================================================
    // P28 步骤 4：**稳态核心步**（混合层改诊断量）
    // ==================================================================================
    /**
     * ★★ P28：一步稳态核心 —— 诊断 h → 稳态 T（Robin 通量边界）→ 稳态 S → 重诊断 h。
     *
     * <p>与时间步进路径的区别：
     * <ul>
     *   <li>h 不再"预报 + 逐子步混合"，而是**诊断量**（密度跳变判据 {@link #diagnoseMixedLayer}）；</li>
     *   <li>表面通量以 **Neumann/Robin** 形式进 T 方程（k=0），不再以"ML 温度跳变"施加；</li>
     *   <li>没有时间步 ⟹ 没有 CFL、没有子步。</li>
     * </ul>
     *
     * @param maxIter BiCGSTAB 迭代上限
     * @return {T 的残差, S 的残差}
     */
    /** P28：最近一次稳态核心给出的**总结冰率** [m/s]（逐格求和前的量，诊断用）。 */
    public static double LAST_P28_ICE_RATE = 0.0;
    /** P28 耦合诊断：本季 S 源全球积分非零时，季节稳态 S 无解（季节盐储存项缺失）而跳过。 */
    public static boolean P28_LAST_S_SKIPPED = false;
    public static double P28_LAST_S_SOURCE_NET = 0.0, P28_LAST_S_SOURCE_ABS = 0.0;
    /** P28：每次稳态核心是否更新斜压流（P28 步骤 5b）。 */
    public static boolean P28_UPDATE_MOMENTUM = true;
    /** P28：T 是否使用与 S 同型的季节储存（默认开；-Deoh.p28.tseasonal=false 可做 A/B）。 */
    public static boolean P28_T_SEASONAL_ON = Boolean.parseBoolean(
            System.getProperty("eoh.p28.tseasonal", "true"));
    /** P28 ⑤ S-only A/B：同 T/速度/冰源场下，用生产 PrognosticSalinity.run 做时间步进参考。 */
    public static boolean P28_S_AB_ON = Boolean.getBoolean("eoh.p28.sab");
    public static double P28_LAST_S_AB_MAX = 0.0, P28_LAST_S_AB_RMS = 0.0, P28_LAST_S_AB_MEAN = 0.0;
    /** P28：稳态核心被调用的次数。 */
    public static int P28_LAST_OUTER = 0;
    /** P28：T 稳态求解最近一次的迭代数与退出原因（诊断）。 */
    public static int P28_LAST_T_ITERS = 0;
    public static String P28_LAST_T_EXIT = "-";
    /** P28 C1/C2 守恒账：最近一季冰量账（面积加权，m³）与输运水量误差。 */
    public static double P28_LAST_INTERIOR_FRAZIL_VOL = 0.0;
    public static double P28_LAST_ICE_LEDGER_REC = 0.0, P28_LAST_ICE_LEDGER_TRUE = 0.0;
    public static double P28_LAST_ICE_LEDGER_GAP = 0.0;
    public static double P28_LAST_ICE_VOL_BEFORE = 0.0, P28_LAST_ICE_VOL_AFTER = 0.0;
    public static double P28_LAST_SNOW_VOL_BEFORE = 0.0, P28_LAST_SNOW_VOL_AFTER = 0.0;
    public static double P28_LAST_SNOW2ICE_VOL = 0.0;
    public static double P28_LAST_TRANSPORT_REL_ERR = 0.0;

    /** P28：外层（真 Newton/Picard）最大迭代数与收敛判据。 */
    public static int P28_NEWTON_MAX = 12;
    public static double P28_NEWTON_TOL_K = 1.0e-3;
    /**
     * P28 自洽审计（-Deoh.p28.audit=true，默认关）：只记录，不改变任何物理/迭代。
     * 把最后一次 T 稳态解使用的闭合场（q/gq、iceMask、h、Tf(S)）与季末实际场对比，
     * 并统计 belowTf；用于证明当前 Stage A→B→C 是否真的闭合。
     */
    public static boolean P28_SELF_AUDIT = Boolean.getBoolean("eoh.p28.audit");
    public static double P28_LAST_SELF_Q_RMS = 0.0, P28_LAST_SELF_Q_MAX = 0.0, P28_LAST_SELF_Q_REF = 0.0;
    public static double P28_LAST_SELF_GQ_RMS = 0.0, P28_LAST_SELF_GQ_MAX = 0.0;
    public static double P28_LAST_SELF_H_RMS = 0.0, P28_LAST_SELF_H_MAX = 0.0;
    public static double P28_LAST_SELF_TF_MAX = 0.0, P28_LAST_SELF_S_MAX = 0.0, P28_LAST_SELF_S_RMS = 0.0;
    public static int P28_LAST_SELF_ICE_TO_ICE = 0, P28_LAST_SELF_ICE_TO_OPEN = 0;
    public static int P28_LAST_SELF_BELOW_TF = 0, P28_LAST_SELF_BELOW_SURF = 0, P28_LAST_SELF_BELOW_INT = 0;
    public static double P28_LAST_SELF_BELOW_MIN = 0.0;
    /**
     * P28 1 自洽闭环（-Deoh.p28.sc=true，默认关）：季末隐式闭合迭代，
     * T/S/冰/ABL 都从同一季初快照重放；不使用 KT/ML mix/conv/post 时间步进对齐项。
     */
    public static boolean P28_SELF_CONSISTENT = Boolean.getBoolean("eoh.p28.sc");
    public static int P28_SC_MAX = Integer.getInteger("eoh.p28.scmax", 8);
    public static double P28_SC_TOL_T = Double.parseDouble(System.getProperty("eoh.p28.sctol", "1.0e-4"));
    public static double P28_SC_TOL_S = Double.parseDouble(System.getProperty("eoh.p28.sctols", "1.0e-7"));
    public static double P28_SC_TOL_ICE = Double.parseDouble(System.getProperty("eoh.p28.sctolice", "1.0e-6"));
    public static double P28_SC_TOL_H = Double.parseDouble(System.getProperty("eoh.p28.sctolh", "1.0e-3"));
    /** 年映射用：季节步跳过 DenseOverflow/表面冰点重钳（它们是 T/S 稳态解之后的 post-step）。 */
    public static boolean P28_SKIP_TS_POST = Boolean.getBoolean("eoh.p28.skippost");
    public static double P28_SC_TOL_ABL = Double.parseDouble(System.getProperty("eoh.p28.sctolabl", "1.0e-4"));
    /** h 为诊断量时 T↔h 的 Picard 阻尼（0<α≤1；只改收敛路径，不改不动点）。 */
    public static double P28_SC_H_RELAX = Double.parseDouble(System.getProperty("eoh.p28.hrelax", "0.5"));
    public static boolean P28_SC_DEBUG = Boolean.getBoolean("eoh.p28.scdebug");
    /** 闭合迭代中 ABL 状态更新阻尼（1=不阻尼；只影响路径）。 */
    public static double P28_SC_ABL_RELAX = Double.parseDouble(System.getProperty("eoh.p28.ablrelax", "0.5"));
    public static int P28_LAST_SC_ITERS = 0;
    public static int P28_LAST_SC_CONVERGED = 0;
    public static double P28_LAST_SC_DT = 0.0, P28_LAST_SC_DS = 0.0, P28_LAST_SC_DICE = 0.0;
    public static double P28_LAST_SC_DH = 0.0, P28_LAST_SC_DABL = 0.0;
    public static double P28_LAST_SC_KTH = 0.0;
    public static int P28_LAST_T_OUTER = 0;
    public static double P28_LAST_T_OUTER_DT = 0.0;
    /** ⑥ 结构对齐实验：P28 用生产的 Kraus–Turner 混合层演化替代密度跳变诊断 h。 */
    public static boolean P28_KT_MLD = Boolean.getBoolean("eoh.p28.kt");
    /**
     * 诊断臂（默认关）：为半光滑 Newton 的冻结分支 Jacobian 记录/重放 KT 混合层活动集。
     * RECORD 时记录每季每格的 kb / db 符号 / K 符号 / 最终钳制分支；REPLAY 时按记录分支求值，
     * 仅用于有限差分方向导数（不改变生产状态路径；关闭时逐位不变）。
     */
    public static boolean P28_HBRANCH_RECORD = false;
    public static boolean P28_HBRANCH_REPLAY = false;
    private static int[] P28_HB_KB, P28_HB_DB, P28_HB_KPOS, P28_HB_FINAL, P28_HB_OBL;
    private static int P28_HB_CELLS = 0, P28_HB_SEASON = 0;
    /**
     * 季节级 h 外层拆分诊断：hSeq 是 4 个季节的固定混合层深度序列（4*n2），
     * 季节 s 的 T/冰/Stage C 都用 hSeq[s]（Stage C 用 hSeq[s+1] 对应生产顺序），
     * KT 输出写入 P28_HSEQ_NEXT[s] 且不影响当季 y 方程。默认关。
     */
    public static boolean P28_HSEQ_ON = false;
    public static double[] P28_HSEQ_ALL = null;
    public static double[] P28_HSEQ_NEXT = null;
    public static int P28_HSEQ_SEASON = 0;
    /**
     * 季节级整块（h/冰/ITD/FSD/thermo/ABL）外层拆分诊断：
     * seasonStates[4] 是四季季初的打包状态（只取 blocked 段），nextStates[si] 收季末输出。
     * 内层 T/S/wAtm 的每个季节只使用外部 blocked 场，Stage B 后的输出不进入 Stage C。默认关。
     */
    public static boolean P28_SEASONBLOCK_ON = false;
    public static double[][] P28_SEASONBLOCK_ALL = null;
    public static double[][] P28_SEASONBLOCK_NEXT = null;
    public static int P28_SEASONBLOCK_SEASON = 0;
    /** 仅抓取四季季节末状态（不覆盖、不改物理），用于外层四季块初值。 */
    public static boolean P28_SBCAPTURE_ON = false;
    public static double[][] P28_SBCAPTURE_NEXT = null;
    public static int P28_SBCAPTURE_SEASON = 0;
    /** T 冻结活动集外层拆分：四季每季一个全深度 fixedCell 掩码（boolean[n]）。 */
    public static boolean P28_TMASK_OUTER_ON = false;
    public static boolean[][] P28_TMASK_OUTER_IN = null;
    public static boolean[][] P28_TMASK_OUTER_OUT = null;
    public static int P28_TMASK_OUTER_SLOT = 0;
    /** 只抓取正常年映射的四季 T 冻结活动集掩码。 */
    public static boolean P28_TMASK_CAPTURE_ON = false;
    public static boolean[][] P28_TMASK_CAPTURE_NEXT = null;
    public static int P28_TMASK_CAPTURE_SLOT = 0;
    /**
     * Stage B→Stage C 通量场季节外层：每季 7 个通量场（iceSaltFlux/iceReturnWater/
     * iceReturnFreshWater/bulkIceWaterFlux/bulkIceSaltFlux/bulkIceEnthalpyFlux/snowToIceSeason）。
     * 这些场不在 packPrognostic 中，若不外层化，内层 y 会通过 Stage B 输出影响 Stage C S 源。
     */
    public static boolean P28_SEASONFLUX_ON = false;
    public static double[][] P28_SEASONFLUX_ALL = null;
    public static double[][] P28_SEASONFLUX_NEXT = null;
    public static int P28_SEASONFLUX_SLOT = 0;
    public static boolean P28_SEASONFLUX_CAPTURE_ON = false;
    public static double[][] P28_SEASONFLUX_CAPTURE_NEXT = null;
    public static int P28_SEASONFLUX_CAPTURE_SLOT = 0;
    public static final int P28_SEASONFLUX_COUNT = 7;
    /**
     * 显式 season T 残差层（新 RSLS solver 专用；默认 false，生产/默认年映射路径不进入）。
     * 开启后 steadyCoreStepCoupled 不做 season T 线性求解/active 循环，而是用调用方提供的
     * T（st.t）和 activeMask，计算 F=A*T-b 以及 qExtra/qLat/fixed/interiorFrazil 后继续
     * Stage B/C；残差/自由残差/Tf 写入下面的输出数组。
     */
    public static boolean P28_EXPLICIT_T_ON = false;
    public static double[] P28_EXPLICIT_T_PREV = null;
    public static boolean[] P28_EXPLICIT_FIXED_IN = null;
    public static double[] P28_EXPLICIT_RES_OUT = null;
    public static double[] P28_EXPLICIT_FREE_RES_OUT = null;
    public static double[] P28_EXPLICIT_TF_OUT = null;
    public static boolean[] P28_EXPLICIT_ICE_OUT = null;
    /** 新 RSLS solver 的 per-season 预条件快照（T 残差评估时刻的 OceanState 与 gq）。 */
    public static OceanState P28_EXPLICIT_STATE_OUT = null;
    public static double[] P28_EXPLICIT_GQ_OUT = null;
    public static double[] P28_EXPLICIT_T_CURRENT = null;
    /** 一致性诊断：正常 season T 求解结束后（Stage B 之前）逐季捕获 st.t。 */
    public static double[][] P28_T_AFTER_SOLVE_NEXT = null;
    /** 一致性诊断：逐季捕获季节 T 储存参考 tStart（上一季 Stage B/C 之后的 T）。 */
    public static double[][] P28_TSTART_CAPTURE_NEXT = null;
    /** 显式 T 分支是否把 iceMask 当作强制 surface active；默认 false，与当前 P28 season 路径传 null 的口径一致。 */
    public static boolean P28_EXPLICIT_ICE_FORCE = false;
    /** 一致性诊断：逐季捕获 T 求解使用的 q/gq/src。 */
    public static double[][] P28_Q_CAPTURE_NEXT = null;
    public static double[][] P28_GQ_CAPTURE_NEXT = null;
    public static double[][] P28_SRC_CAPTURE_NEXT = null;

    public static double[] packSeasonFlux(OceanState st) {
        int n2 = st.iceSaltFlux.length;
        double[] out = new double[P28_SEASONFLUX_COUNT * n2];
        System.arraycopy(st.iceSaltFlux, 0, out, 0, n2);
        System.arraycopy(st.iceReturnWater, 0, out, n2, n2);
        System.arraycopy(st.iceReturnFreshWater, 0, out, 2 * n2, n2);
        System.arraycopy(st.bulkIceWaterFlux, 0, out, 3 * n2, n2);
        System.arraycopy(st.bulkIceSaltFlux, 0, out, 4 * n2, n2);
        System.arraycopy(st.bulkIceEnthalpyFlux, 0, out, 5 * n2, n2);
        System.arraycopy(st.snowToIceSeason, 0, out, 6 * n2, n2);
        return out;
    }

    public static void unpackSeasonFlux(double[] v, OceanState st) {
        int n2 = st.iceSaltFlux.length;
        if (v == null || v.length != P28_SEASONFLUX_COUNT * n2) return;
        System.arraycopy(v, 0, st.iceSaltFlux, 0, n2);
        System.arraycopy(v, n2, st.iceReturnWater, 0, n2);
        System.arraycopy(v, 2 * n2, st.iceReturnFreshWater, 0, n2);
        System.arraycopy(v, 3 * n2, st.bulkIceWaterFlux, 0, n2);
        System.arraycopy(v, 4 * n2, st.bulkIceSaltFlux, 0, n2);
        System.arraycopy(v, 5 * n2, st.bulkIceEnthalpyFlux, 0, n2);
        System.arraycopy(v, 6 * n2, st.snowToIceSeason, 0, n2);
    }
    // ---- 诊断臂：通用存在性/阈值分支磁带（只服务半光滑 Newton 的冻结分支方向导数） ----
    public static final int BT_ICEMASK = 0, BT_SNOW_SKIP = 1, BT_HAS_ICE = 2,
            BT_TS_AREA = 3, BT_TS_PRESENT = 4, BT_TS_MW_EPS = 5, BT_TS_HADMW = 6,
            BT_PHASE_ENTRY = 7, BT_PHASE_MW = 8, BT_PHASE_SNOW = 9, BT_PHASE_QNET_POS = 10,
            BT_PHASE_QNET_NEG = 11, BT_PHASE_QMELT_POS = 12, BT_IHS_ENTRY = 13,
            BT_IHS_SNOW = 14, BT_IHS_LAYER = 15, BT_IHS_LAYER_WRITE = 16, BT_IHS_REJECT = 17,
            BT_MW_HEAT_PRESENT = 18, BT_MW_HEAT_GRIDPOS = 19, BT_MW_HEAT_ETRY = 20,
            BT_SURF_ENTRY = 21, BT_SURF_LAYER = 22, BT_SURF_HASSNOW = 23,
            BT_SURF_HASWATER = 24, BT_SURF_QNET_POS = 25, BT_SURF_QNET_NEG = 26,
            BT_SURF_QMELT_POS = 27, BT_SURF_CONV = 28,
            BT_TEXT_BREAK = 29, BT_UNUSED_NZ = 30, BT_UNUSED_POS = 31,
            BT_FLUSH_ENTRY = 32, BT_BRINE_ENTRY = 33, BT_DRAIN_LAYER = 34,
            BT_DRAIN_AREA = 35, BT_TS_MW_CLEAN = 36, BT_PHASE_SNOW_PRESENT = 37,
    BT_STEADY_CAT = 38, BT_S_LOOP_BREAK = 39, BT_KIND_COUNT = 40;
    private static java.util.HashMap<Long,Integer> P28_BT_MAP;
    private static double[] P28_TR_ICE, P28_TR_SNOW, P28_TR_MW, P28_TR_E;
    private static int P28_TR_N = 0;
    private static double[] P28_TR_T, P28_TR_S;
    public static int P28_CTX_SEASON = 0, P28_CTX_STEP = 0, P28_CTX_JS = 0, P28_CTX_C = 0, P28_CTX_SUB = 0,
            P28_CTX_TITER = 0;
    public static java.util.HashMap<Integer,int[]> P28_TMASK_MAP;
    public static java.util.HashMap<Integer,double[]> P28_TVEC_MAP;
    public static java.util.HashMap<Integer,double[]> P28_TRES_MAP;
    public static java.util.HashMap<Integer,Double> P28_TLIM_MAP;
    private static int P28_CTX_MAP_SEASON = 0;
    public static final int OBS_ER_OK = 0, OBS_ENTH_DONE = 1, OBS_QC_FINITE = 2,
            OBS_LAST_CONV = 3, OBS_UNUSED_NZ = 4, OBS_UNUSED_POS = 5,
            OBS_FLUSH_ENTRY = 6, OBS_BRINE_ENTRY = 7, OBS_DRAIN_LAYER = 8,
            OBS_SURF_ENTRY = 9, OBS_SURF_HASSNOW = 10, OBS_SURF_HASWATER = 11,
            OBS_SURF_QNET_POS = 12, OBS_SURF_QMELT_POS = 13, OBS_PHASE_SNOW = 14,
            OBS_MELTWATER_ENTRY = 15, OBS_MELTWATER_SNOW = 16, OBS_LAYER_VOL = 17,
            OBS_COUNT = 18;
    private static int[][] P28_OBS;
    private static int[] P28_OBS_POS;
    public static int[] P28_OBS_CNT;
    /** 只观察不强制：记录基准分支，重放时若与当前状态 computed 不同就打印（诊断）。 */
    public static boolean observeBranch(int kind, boolean cond) {
        if (!P28_HBRANCH_RECORD && !P28_HBRANCH_REPLAY) return cond;
        if (P28_OBS_POS == null) P28_OBS_POS = new int[OBS_COUNT];
        if (P28_OBS == null) P28_OBS = new int[OBS_COUNT][];
        int pos = P28_OBS_POS[kind]++;
        if (P28_HBRANCH_RECORD) {
            int[] a = P28_OBS[kind];
            if (a == null) { a = new int[1024]; P28_OBS[kind] = a; }
            else if (pos >= a.length) { a = java.util.Arrays.copyOf(a, a.length * 2); P28_OBS[kind] = a; }
            a[pos] = cond ? 1 : 0;
            return cond;
        }
        if (P28_OBS_CNT == null) P28_OBS_CNT = new int[OBS_COUNT];
        int[] a = P28_OBS[kind];
        if (a != null && pos < a.length && (a[pos] != 0) != cond) {
            P28_OBS_CNT[kind]++;
            if (P28_OBS_CNT[kind] <= 3)
                System.out.println("P28OBS_MISMATCH kind=" + kind + " pos=" + pos + " s=" + P28_CTX_SEASON
                        + " step=" + P28_CTX_STEP + " js=" + P28_CTX_JS + " c=" + P28_CTX_C
                        + " sub=" + P28_CTX_SUB + " base=" + (a[pos] != 0) + " cur=" + cond);
        }
        return cond;
    }
    /** 记录/重放一个布尔分支；关闭诊断臂时原样返回。 */
    public static boolean branchTape(int kind, boolean cond) {
        if (!P28_HBRANCH_RECORD && !P28_HBRANCH_REPLAY) return cond;
        long key = (((((((long) P28_CTX_SEASON * 64L + P28_CTX_STEP) * 4096L + P28_CTX_JS) * 8L
                + P28_CTX_C) * 512L + P28_CTX_SUB) * 32L + P28_CTX_TITER) * BT_KIND_COUNT) + kind;
        if (P28_HBRANCH_RECORD) {
            P28_BT_MAP.put(key, cond ? 1 : 0);
            return cond;
        }
        Integer v = P28_BT_MAP.get(key);
        if (v == null) return cond;   // replay path differed at an untaped branch: keep current branch
        return v != 0;
    }
    /** 重置活动集重放季节计数（每次年映射调用前）。 */
    public static void resetHBranchTape() {
        P28_HB_SEASON = 0;
        P28_CTX_MAP_SEASON = 0;
        P28_OBS_POS = new int[OBS_COUNT];
        P28_OBS_CNT = new int[OBS_COUNT];
        if (P28_HBRANCH_RECORD) {
            P28_HB_KB = null; P28_HB_DB = null; P28_HB_KPOS = null; P28_HB_FINAL = null; P28_HB_OBL = null;
            P28_BT_MAP = new java.util.HashMap<>();
            P28_TMASK_MAP = new java.util.HashMap<>();
            P28_TVEC_MAP = new java.util.HashMap<>();
            P28_TRES_MAP = new java.util.HashMap<>();
            P28_TLIM_MAP = new java.util.HashMap<>();
            P28_OBS = new int[OBS_COUNT][];
            P28_TR_ICE = null; P28_TR_SNOW = null; P28_TR_MW = null; P28_TR_E = null;
            P28_TR_T = null; P28_TR_S = null;
        }
    }
    /** ⑥ 结构对齐实验：P28 Stage B 也推进开阔水列的边界层（生产 phase2 每列都推进）。 */

    /**
     * ★ 2026-12-15（⑥）：与生产 solveFluxBoundary 第二循环同一套 Kraus–Turner 混合层 h 更新。
     * 只更新 st.mixedLayerDepth，不在 P28 的稳态 T 步里另做 T/S 混合（那是下一步的结构对齐项）；
     * 调用点：P28 steadyCoreStepCoupled 每季一次。
     */
    public static void updateMixedLayerKT(OceanGrid g, OceanState st, SeaSurfaceForcing f,
                                          double theta, double dt) {
        int nx = g.nx, ny = g.ny, nz = g.nz;
        int hbCells = nx * ny;
        int hbSeason = -1;
        boolean hbRec = P28_HBRANCH_RECORD, hbRep = P28_HBRANCH_REPLAY;
        if (hbRec || hbRep) {
            hbSeason = P28_HB_SEASON & 3;
            if (hbRec) {
                if (P28_HB_KB == null || P28_HB_KB.length < 4 * hbCells) {
                    P28_HB_KB = new int[4 * hbCells]; P28_HB_DB = new int[4 * hbCells];
                    P28_HB_KPOS = new int[4 * hbCells]; P28_HB_FINAL = new int[4 * hbCells];
                    P28_HB_OBL = new int[4 * hbCells];
                }
                P28_HB_CELLS = hbCells;
            }
            if (!hbRec || hbSeason >= 4) { /* no-op */ }
            P28_HB_SEASON++;
        }
        for (int j = 1; j < ny - 1; j++)
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int q0 = st.idx(i, j, 0);
                int js = j * nx + i;
                int hbIdx = (hbSeason >= 0 && hbRep) ? hbSeason * hbCells + js : -1;
                int hbPos = hbSeason >= 0 ? hbSeason * hbCells + js : -1;
                double ts = st.t[q0];
                double ice = st.iceFraction[js];
                double q = f.netHeatFluxWm2((int) Math.round(g.xOf(i)),
                        (int) Math.round(g.zOf(j)), theta, ts, ice);
                double h = Math.max(1.0, st.mixedLayerDepth[js]);
                double tx = f.windStressX((int) Math.round(g.xOf(i)),
                        (int) Math.round(g.zOf(j)), theta);
                double tz = f.windStressZ((int) Math.round(g.xOf(i)),
                        (int) Math.round(g.zOf(j)), theta);
                double ustar = Math.sqrt(Math.hypot(tx, tz) / 1025.0);
                double zc = 0.0;
                int kb = nz - 1;
                if (hbIdx >= 0) {
                    kb = P28_HB_KB[hbIdx];
                } else {
                    for (int k = 0; k < nz; k++) {
                        double zk = zc + 0.5 * g.dz[k];
                        if (zk > h) { kb = k; break; }
                        zc += g.dz[k];
                    }
                    if (hbRec && hbSeason >= 0) {
                        int wi = hbSeason * hbCells + js;
                        P28_HB_KB[wi] = kb;
                    }
                }
                double tbMl = st.t[st.idx(i, j, kb)];
                double sbMl = st.s[st.idx(i, j, kb)];
                double ssMl = st.s[q0];
                double db = WorldContract.GRAVITY
                        * (Thermohaline.ALPHA * (ts - tbMl)
                         - Thermohaline.BETA * (ssMl - sbMl));
                double rho0 = 1027.8 * (1.0 - Thermohaline.ALPHA * (st.t[q0] - 285.0)
                        + Thermohaline.BETA * (st.s[q0] - 35.0));
                double hLimit;
                if (KppBoundaryLayer.ON) {
                    int hbMode = hbSeason < 0 ? 0 : (hbRep ? 2 : 1);
                    hLimit = Math.max(1.0, KppBoundaryLayer.oblDepthTaped(g, st, i, j,
                            P28_HB_OBL, hbPos, hbMode));
                } else {
                    hLimit = Math.max(1.0, jumpDepthM(g, st, i, j, rho0, g.wetLayers[g.idx(i, j)]));
                }
                double qsw0h = f.shortwaveWm2((int) Math.round(g.xOf(i)),
                        (int) Math.round(g.zOf(j)), theta, ts);
                double qeff = q - qsw0h + qswLayer(qsw0h, g.dz, 0);
                double B = WorldContract.GRAVITY * Thermohaline.ALPHA * qeff / (RHO0 * CP_SEA);
                double K;
                double hEnt;
                boolean dbNonPos = db <= 1.0e-9;
                if (hbIdx >= 0) dbNonPos = P28_HB_DB[hbIdx] == 0;
                else if (hbRec && hbSeason >= 0) P28_HB_DB[hbSeason * hbCells + js] = dbNonPos ? 0 : 1;
                if (dbNonPos) {
                    K = 0.0;
                    hEnt = Math.max(h, hLimit);
                } else {
                    K = (2.5 * ustar * ustar * ustar - 0.5 * B * h) / db;
                    boolean kPos = K > 0.0;
                    if (hbIdx >= 0) kPos = P28_HB_KPOS[hbIdx] != 0;
                    else if (hbRec && hbSeason >= 0) P28_HB_KPOS[hbSeason * hbCells + js] = kPos ? 1 : 0;
                    if (kPos) K *= Math.max(0.0, 1.0 - h / hLimit);
                    double h2 = h * h + 2.0 * K * dt;
                    hEnt = Math.sqrt(Math.max(g.dz[0] * g.dz[0], h2));
                }
                double colDepth = g.columnDepthM(i, j);
                double hNew;
                if (hbIdx >= 0) {
                    int br = P28_HB_FINAL[hbIdx];
                    if (br == 0) hNew = g.dz[0];
                    else if (br == 1) hNew = hEnt;
                    else if (br == 2) hNew = hLimit;
                    else if (br == 3) hNew = ML_H_CAP_M;
                    else hNew = colDepth;
                } else {
                    double baseH;
                    int br;
                    if (hEnt <= hLimit) {
                        if (hEnt >= g.dz[0]) { baseH = hEnt; br = 1; }
                        else { baseH = g.dz[0]; br = 0; }
                    } else {
                        if (hLimit >= g.dz[0]) { baseH = hLimit; br = 2; }
                        else { baseH = g.dz[0]; br = 0; }
                    }
                    hNew = baseH;
                    if (ML_H_CAP_M > 0.0 && hNew > ML_H_CAP_M) { hNew = ML_H_CAP_M; br = 3; }
                    if (hNew > colDepth) { hNew = colDepth; br = 4; }
                    if (hbRec && hbSeason >= 0) P28_HB_FINAL[hbSeason * hbCells + js] = br;
                }
                HeatTrace tr=HEAT_TRACE.get();
                if (tr!=null && tr.column==js) {
                    double maxRho=Double.NEGATIVE_INFINITY; int first=-1;
                    for (int k=1;k<g.wetLayers[g.idx(i,j)];k++) {
                        int qi=st.idx(i,j,k);
                        double dr=1027.8*(1-Thermohaline.ALPHA*(st.t[qi]-285)+Thermohaline.BETA*(st.s[qi]-35))-rho0;
                        maxRho=Math.max(maxRho,dr);
                        if (first<0 && dr>MLD_JUMP_KGM3) first=k;
                    }
                    tr.kt[(int)Math.round(2*theta/Math.PI)&3]=new double[]{h,kb,db,qeff,ustar,K,hEnt,hLimit,hNew,
                            maxRho,first,ts,tbMl,ssMl,sbMl,KppBoundaryLayer.ON?1:0};
                }
                if (!ML_FREEZE) st.mixedLayerDepth[js] = hNew;
            }
    }

    /**
     * ★ 2026-12-15（⑥）：与生产 solveFluxBoundary 第二循环相同的 ML T/S 保守平均。
     * 只在 h 已更新之后调用；按 ML_REWRITE_CONSERVATIVE 的层内 frac 写回，保证柱内热/盐守恒。
     */
    static void mixMixedLayerToH(OceanGrid g, OceanState st) {
        int nx = g.nx, ny = g.ny, nz = g.nz;
        for (int j = 1; j < ny - 1; j++)
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int js = j * nx + i;
                double h = Math.max(g.dz[0], Math.min(st.mixedLayerDepth[js], g.columnDepthM(i, j)));
                double dep = 0.0, tsum = 0.0, ssum = 0.0, wsum = 0.0;
                for (int k = 0; k < nz && dep < h; k++) {
                    double w = Math.min(g.dz[k], h - dep);
                    int q = st.idx(i, j, k);
                    tsum += st.t[q] * w;
                    ssum += st.s[q] * w;
                    wsum += w;
                    dep += g.dz[k];
                }
                if (wsum <= 0.0) continue;
                double tbar = tsum / wsum;
                double sbar = ssum / wsum;
                dep = 0.0;
                for (int k = 0; k < nz && dep < h; k++) {
                    double w = Math.min(g.dz[k], h - dep);
                    double frac = g.dz[k] > 0.0 ? w / g.dz[k] : 1.0;
                    int q = st.idx(i, j, k);
                    if (ML_REWRITE_CONSERVATIVE) {
                        st.t[q] += frac * (tbar - st.t[q]);
                        st.s[q] += frac * (sbar - st.s[q]);
                    } else {
                        st.t[q] = tbar;
                        st.s[q] = sbar;
                    }
                    dep += g.dz[k];
                }
            }
    }

    /**
     * ⑥ 受控 T-only 诊断：一季内只推进生产的 T 输运 + phase2 表面步（不做动量/S/冰输运/h 更新）。
     * 和 P28 Stage A 的 seasonal T 求解在同一初值、同 h/同 forcing 下做单季 A/B。
     */
    public static void productionTSurfaceOneSeason(OceanGrid g, OceanState st, SeaSurfaceForcing f,
                                                   double theta, double dt) {
        int nx = g.nx, ny = g.ny;
        double[] surfaceT = new double[nx * ny];
        for (int j = 0; j < ny; j++)
            for (int i = 0; i < nx; i++)
                if (g.isWet(i, j)) surfaceT[j * nx + i] = st.t[st.idx(i, j, 0)];
        double[] src = shortwaveSource(g, st, f, theta);
        PrognosticT.run(g, st, surfaceT, src, dt, SUBSTEPS);
        for (int j = 1; j < ny - 1; j++)
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int js = j * nx + i;
                phase2SurfaceStep(g, st, f, theta, i, j, js,
                        Math.max(1.0, st.mixedLayerDepth[js]), dt);
            }
    }

    /** ⑥/B 受控诊断：同季按块交替 T 输运与 phase2 表面步（同步方案的单季 T-only 版）。 */
    public static void productionTSurfaceOneSeasonSync(OceanGrid g, OceanState st, SeaSurfaceForcing f,
                                                       double theta, double dt) {
        int nx = g.nx, ny = g.ny;
        double[] surfaceT = new double[nx * ny];
        for (int j = 0; j < ny; j++)
            for (int i = 0; i < nx; i++)
                if (g.isWet(i, j)) surfaceT[j * nx + i] = st.t[st.idx(i, j, 0)];
        double[] src = shortwaveSource(g, st, f, theta);
        int nChunk = Math.max(1, SUBSTEPS);
        double dtChunk = dt / nChunk;
        for (int ck = 0; ck < nChunk; ck++) {
            for (int j = 0; j < ny; j++)
                for (int i = 0; i < nx; i++)
                    if (g.isWet(i, j)) surfaceT[j * nx + i] = st.t[st.idx(i, j, 0)];
            PrognosticT.runSkipFreezeClamp(g, st, surfaceT, src, dtChunk, 1);
            for (int j = 1; j < ny - 1; j++)
                for (int i = 0; i < nx; i++) {
                    if (!g.isWet(i, j)) continue;
                    int js = j * nx + i;
                    phase2SurfaceStepChunk(g, st, f, theta, i, j, js,
                            Math.max(1.0, st.mixedLayerDepth[js]), dtChunk, ck == 0);
                }
        }
    }

    public static double[] steadyCoreStep(OceanGrid g, OceanState st, SeaSurfaceForcing f,
                                          double theta, int maxIter) {
        int nx = g.nx, ny = g.ny;
        double rT = 0, rS = 0;
        for (int outer = 0; outer < P28_NEWTON_MAX; outer++) {
            // 用【当前解】重新线性化（这是"真 Newton"与之前"一步旧点线性化"的区别）
            diagnoseMixedLayer(g, st);
            double[] q = new double[nx * ny], gq = new double[nx * ny], tfCol = new double[nx * ny];
            double[] iceRate = new double[nx * ny];
            for (int j = 1; j < ny - 1; j++)
                for (int i = 0; i < nx; i++) {
                    if (!g.isWet(i, j)) continue;
                    int js = j * nx + i;
                    double ts = st.t[st.idx(i, j, 0)];
                    q[js] = openWaterSurfaceFluxWm2(g, st, f, theta, i, j, js, ts);
                    gq[js] = 0.5 * (openWaterSurfaceFluxWm2(g, st, f, theta, i, j, js, ts + 1.0)
                                  - openWaterSurfaceFluxWm2(g, st, f, theta, i, j, js, ts - 1.0));
                    tfCol[js] = FreezingPoint.kelvin(st.s[st.idx(i, j, 0)]);
                }
            double[] tOld = st.t.clone();
            double[] src = shortwaveSource(g, st, f, theta);
            rT = BiCGSTABT.solveFluxBCFreeze(g, st, src, q, gq, tfCol, null, maxIter, 1.0e-8);
            P28_LAST_T_ITERS = BiCGSTABT.LAST_ITERS;
            P28_LAST_T_EXIT = BiCGSTABT.LAST_EXIT;
            double dT = 0.0;
            for (int k = 0; k < tOld.length; k++) dT = Math.max(dT, Math.abs(st.t[k] - tOld[k]));
            if (P28_UPDATE_MOMENTUM) {
                if (R3Momentum.ON) R3Momentum.applyToState(g, st);
                else BaroclinicFlow.apply(g, st);
                applyEkmanFlow(g, st, f, theta);
                VelocityProjection.project(g, st, 3000);
            }
            for (int j = 1; j < ny - 1; j++)
                for (int i = 0; i < nx; i++) {
                    if (!g.isWet(i, j)) continue;
                    int js = j * nx + i;
                    if (Math.abs(st.t[st.idx(i, j, 0)] - tfCol[js]) > 1.0e-6) continue;
                    double qf = openWaterSurfaceFluxWm2(g, st, f, theta, i, j, js, tfCol[js]);
                    iceRate[js] = Math.max(0.0, -qf) / (OceanConstants.RHO_ICE * OceanConstants.L_FUSION);
                }
            double iceSum = 0.0;
            for (double v : iceRate) iceSum += v;
            LAST_P28_ICE_RATE = iceSum;
            rS = BiCGSTABT.solveSteadyS(g, st, null, maxIter, 1.0e-9);
            diagnoseMixedLayer(g, st);
            P28_LAST_OUTER++;
            if (dT < P28_NEWTON_TOL_K) break;
        }
        return new double[]{rT, rS};
    }

    // ==================================================================================
    // P28 完整耦合版（2026-12-14 夜续）：稳态 T/S + 季节冰热力学
    // ==================================================================================
    /**
     * ★★ P28 完整耦合（第一版）：已有冰列强制 T_s=Tf（Dirichlet），其余列用 Robin + 双向活动集；
     * Stage A 收敛 T/S/动量，Stage B 用同一个 qExtra 通量推进一季冰热力学并记冰盐/淡水通量。
     *
     * <p>Stage B 的冰量变化来自两路：
     * <ol>
     *   <li>海洋/开阔水面的相变潜热 Q_lat = Q_extra − (1−a)·Q_ow(Tf)（正=结冰）；</li>
     *   <li>现有 ITD 的大气热力步 {@code thermoStep}（冰面通量/雪/融池）。</li>
     * </ol>
     * 两者都只改变冰，不回写 T；T 的稳态解由 Dirichlet 边界给出。
     *
     * <p>⚠ 第一版：暂不接海冰输运、侧向融化、雪的一季累积与 S 源项；
     *    这些放在下一步（见工作目录/中期/P28-⑤稳态T算子与冻结约束-2026-12-14.md）。
     */
    /**
     * P28 自洽闭环的季初快照：冰/雪/FSD/交换通量载体 + ABL（可选）。
     * 每次闭合外迭代从同一快照重放冰/ABL，防止把时间推进多次。
     */
    private static final class P28IceSnapshot {
        final double[][] itdArea, itdVolume, itdSnow, itdFresh;
        final boolean itdInitialized;
        final BulkIceState[] itdThermo;
        final boolean itdThermoActive;
        final double[][] fsdArea;
        final double[] fsdDiameter;
        final boolean fsdInitialized;
        final double[] iceFraction, iceThickness, snowThickness, iceFreshThickness;
        final double[] meltPondArea, meltPondDepth, iceSurfaceTemp, iceU, iceV;
        final double[] iceSaltFlux, snowMeltFlux, iceFreshFlux, snowToIceSeason;
        final double[] iceReturnWater, iceReturnFreshWater;
        final double[] bulkIceWaterFlux, bulkIceSaltFlux, bulkIceEnthalpyFlux;
        final Object ablSnapshot;
        final boolean hasAbl;

        private P28IceSnapshot(OceanState st, SeaSurfaceForcing f) {
            itdArea = copy2(st.itd.area);
            itdVolume = copy2(st.itd.volume);
            itdSnow = copy2(st.itd.snow);
            itdFresh = copy2(st.itd.fresh);
            itdInitialized = st.itd.initialized;
            itdThermoActive = st.itd.hasThermoState();
            itdThermo = itdThermoActive ? st.itd.snapshotThermoState() : null;
            fsdArea = copy2(st.fsd.area);
            fsdDiameter = st.fsd.diameter.clone();
            fsdInitialized = st.fsd.initialized;
            iceFraction = st.iceFraction.clone();
            iceThickness = st.iceThickness.clone();
            snowThickness = st.snowThickness.clone();
            iceFreshThickness = st.iceFreshThickness.clone();
            meltPondArea = st.meltPondArea.clone();
            meltPondDepth = st.meltPondDepth.clone();
            iceSurfaceTemp = st.iceSurfaceTemp.clone();
            iceU = st.iceU.clone();
            iceV = st.iceV.clone();
            iceSaltFlux = st.iceSaltFlux.clone();
            snowMeltFlux = st.snowMeltFlux.clone();
            iceFreshFlux = st.iceFreshFlux.clone();
            snowToIceSeason = st.snowToIceSeason.clone();
            iceReturnWater = st.iceReturnWater.clone();
            iceReturnFreshWater = st.iceReturnFreshWater.clone();
            bulkIceWaterFlux = st.bulkIceWaterFlux.clone();
            bulkIceSaltFlux = st.bulkIceSaltFlux.clone();
            bulkIceEnthalpyFlux = st.bulkIceEnthalpyFlux.clone();
            ablSnapshot = f == null ? null : f.snapshotBoundaryLayer();
            hasAbl = f != null;
        }

        static P28IceSnapshot capture(OceanState st) { return new P28IceSnapshot(st, null); }

        static P28IceSnapshot captureWithAbl(OceanState st, SeaSurfaceForcing f) {
            return new P28IceSnapshot(st, f);
        }

        void restore(OceanState st, SeaSurfaceForcing f) {
            copyTo(itdArea, st.itd.area);
            copyTo(itdVolume, st.itd.volume);
            copyTo(itdSnow, st.itd.snow);
            copyTo(itdFresh, st.itd.fresh);
            st.itd.initialized = itdInitialized;
            if (itdThermo != null) st.itd.restoreThermoState(itdThermo);
            copyTo(fsdArea, st.fsd.area);
            System.arraycopy(fsdDiameter, 0, st.fsd.diameter, 0, fsdDiameter.length);
            st.fsd.initialized = fsdInitialized;
            System.arraycopy(iceFraction, 0, st.iceFraction, 0, iceFraction.length);
            System.arraycopy(iceThickness, 0, st.iceThickness, 0, iceThickness.length);
            System.arraycopy(snowThickness, 0, st.snowThickness, 0, snowThickness.length);
            System.arraycopy(iceFreshThickness, 0, st.iceFreshThickness, 0, iceFreshThickness.length);
            System.arraycopy(meltPondArea, 0, st.meltPondArea, 0, meltPondArea.length);
            System.arraycopy(meltPondDepth, 0, st.meltPondDepth, 0, meltPondDepth.length);
            System.arraycopy(iceSurfaceTemp, 0, st.iceSurfaceTemp, 0, iceSurfaceTemp.length);
            System.arraycopy(iceU, 0, st.iceU, 0, iceU.length);
            System.arraycopy(iceV, 0, st.iceV, 0, iceV.length);
            System.arraycopy(iceSaltFlux, 0, st.iceSaltFlux, 0, iceSaltFlux.length);
            System.arraycopy(snowMeltFlux, 0, st.snowMeltFlux, 0, snowMeltFlux.length);
            System.arraycopy(iceFreshFlux, 0, st.iceFreshFlux, 0, iceFreshFlux.length);
            System.arraycopy(snowToIceSeason, 0, st.snowToIceSeason, 0, snowToIceSeason.length);
            System.arraycopy(iceReturnWater, 0, st.iceReturnWater, 0, iceReturnWater.length);
            System.arraycopy(iceReturnFreshWater, 0, st.iceReturnFreshWater, 0, iceReturnFreshWater.length);
            System.arraycopy(bulkIceWaterFlux, 0, st.bulkIceWaterFlux, 0, bulkIceWaterFlux.length);
            System.arraycopy(bulkIceSaltFlux, 0, st.bulkIceSaltFlux, 0, bulkIceSaltFlux.length);
            System.arraycopy(bulkIceEnthalpyFlux, 0, st.bulkIceEnthalpyFlux, 0, bulkIceEnthalpyFlux.length);
            if (f != null && hasAbl) f.restoreBoundaryLayer(ablSnapshot);
        }

        /** 季末状态相对本快照的冰场最大变化（只作闭合收敛判据，不含通量载体）。 */
        double maxIceDifference(OceanState st) {
            double m = 0.0;
            m = Math.max(m, maxDiff(iceFraction, st.iceFraction));
            m = Math.max(m, maxDiff(iceThickness, st.iceThickness));
            m = Math.max(m, maxDiff(snowThickness, st.snowThickness));
            m = Math.max(m, maxDiff(iceFreshThickness, st.iceFreshThickness));
            m = Math.max(m, maxDiff2(itdArea, st.itd.area));
            m = Math.max(m, maxDiff2(itdVolume, st.itd.volume));
            m = Math.max(m, maxDiff2(itdSnow, st.itd.snow));
            m = Math.max(m, maxDiff2(itdFresh, st.itd.fresh));
            m = Math.max(m, maxDiff2(fsdArea, st.fsd.area));
            return m;
        }

        private static double[][] copy2(double[][] a) {
            double[][] out = new double[a.length][];
            for (int c = 0; c < a.length; c++) out[c] = a[c].clone();
            return out;
        }

        private static void copyTo(double[][] src, double[][] dst) {
            for (int c = 0; c < src.length; c++)
                if (src[c].length == dst[c].length)
                    System.arraycopy(src[c], 0, dst[c], 0, src[c].length);
        }

        private static double maxDiff(double[] a, double[] b) {
            double m = 0.0;
            int n = Math.min(a.length, b.length);
            for (int i = 0; i < n; i++) m = Math.max(m, Math.abs(a[i] - b[i]));
            return m;
        }

        private static double maxDiff2(double[][] a, double[][] b) {
            double m = 0.0;
            for (int c = 0; c < Math.min(a.length, b.length); c++)
                m = Math.max(m, maxDiff(a[c], b[c]));
            return m;
        }
    }

    public static double[] steadyCoreStepCoupled(OceanGrid g, OceanState st, SeaSurfaceForcing f,
                                                 double theta, int maxIter) {
        return steadyCoreStepCoupled(g, st, f, theta, maxIter, null, null);
    }

    static double[] steadyCoreStepCoupled(OceanGrid g, OceanState st, SeaSurfaceForcing f,
            double theta, int maxIter, IceOceanFluxCoupling.MeltBranch[] capture,
            IceOceanFluxCoupling.MeltBranch[] linearize) {
        BiCGSTABT.traceSeason(theta);
        int nx = g.nx, ny = g.ny;
        boolean prof = Boolean.getBoolean("eoh.p28.prof");
        if (P28_HBRANCH_RECORD || P28_HBRANCH_REPLAY) {
            P28_CTX_SEASON = P28_CTX_MAP_SEASON & 3;
            P28_CTX_MAP_SEASON++;
        } else {
            P28_CTX_SEASON = 0;
        }
        if (!st.itd.initialized) st.itd.initFromState(st);
        else st.itd.syncToState(st);
        if (!st.fsd.initialized) st.fsd.initFromState(st);
        if (BULK_ICE_THERMO_STEP_ON && !st.itd.hasThermoState()) {
            st.itd.initializeThermoState(
                    BulkIceThermo.brineFreezingKelvin(OceanConstants.S_ICE_BULK),
                    BulkIceThermo.T_ZERO_C);
        }
        // 2026-12-14（口径对齐）：生产季节循环在 solveFluxBoundary 之前依次做
        //   AtmosWater.advance → BarotropicSolver.update → 清 vBaroclinic/w → fillDryGhosts
        //   → SteadyFreeSurfaceSolver.solve；P28 之前跳过这些，同口径对照必然不同。
        SeaSurfaceForcing fp = new PeriodicSeaSurfaceForcing(f);
        long tProf0 = prof ? System.nanoTime() : 0L;
        AtmosWater.advance(g, st, fp, theta, SEASON_SECONDS);
        long tProf1 = prof ? System.nanoTime() : 0L;
        BarotropicSolver.update(g, st, fp, theta);
        long tProf2 = prof ? System.nanoTime() : 0L;
        java.util.Arrays.fill(st.vBaroclinic, 0.0);
        java.util.Arrays.fill(st.w, 0.0);
        st.fillDryGhosts();
        SteadyFreeSurfaceSolver.solve(g, st, fp, theta);
        long tProf3 = prof ? System.nanoTime() : 0L;
        // 本季淡水投影（P−E + runoff），让动量投影与稳态 S 用同一个 freshwater 场。
        SnowPartition snowfall = SNOW_ON && st.itd.hasThermoState()
                ? new SnowPartition(nx * ny) : null;
        prepareSeasonFreshwater(g, st, fp, theta, snowfall);
        long tProf4 = prof ? System.nanoTime() : 0L;
        if (prof) System.out.println(String.format(java.util.Locale.ROOT,
                "P28PROF pre season=%d atmos_ms=%.0f baro_ms=%.0f fs_ms=%.0f fw_ms=%.0f",
                P28_CTX_SEASON, (tProf1 - tProf0) / 1e6, (tProf2 - tProf1) / 1e6,
                (tProf3 - tProf2) / 1e6, (tProf4 - tProf3) / 1e6));
        boolean[] iceMask = new boolean[nx * ny];
        // 允许自洽闭环运行（round 47：固定的季初快照重放 + qCond Picard）。
        P28IceSnapshot baseSnap = null;
        double[] sStartBase = null;
        double[] hBase = null;
        if (P28_SELF_CONSISTENT) {
            baseSnap = P28IceSnapshot.captureWithAbl(st, fp);
            if (baseSnap.ablSnapshot == null) {
                throw new IllegalStateException("P28_SELF_CONSISTENT 需要 SeaSurfaceForcing 支持 ABL 快照/恢复");
            }
            sStartBase = st.s.clone();
            hBase = st.mixedLayerDepth.clone();
        }
        double rT = 0.0, rS = 0.0;
        double[] qExtra = new double[nx * ny];
        double[] qLat = new double[nx * ny];
        double[] qExtraLast = new double[nx * ny];
        double[] qLatLast = new double[nx * ny];
        double[] interiorFrazil = new double[nx * ny];
        boolean[] fixed = new boolean[nx * ny];
        double[] tStart = P28_EXPLICIT_T_ON
                ? (P28_EXPLICIT_T_PREV != null ? P28_EXPLICIT_T_PREV.clone() : st.t.clone())
                : st.t.clone();   // 季节 T 储存的 T_prev（与 S 的 sStart 同型）
        double[] auditQ = null, auditGq = null, auditTf = null, auditH = null;
        double[] auditSStart = null;
        int nSc = P28_SELF_CONSISTENT ? Math.max(1, P28_SC_MAX) : 1;
        P28_LAST_SC_ITERS = 0;
        P28_LAST_SC_CONVERGED = 0;
        double[] qCondPicard = new double[nx * ny];
        Object scAblPrevOut = null;
        double dQCondSc = 0.0;
        double[] ledgerSeasonStart = (P28EnergyLedger.ON && P28_SELF_CONSISTENT)
                ? P28EnergyLedger.snapshotTotals() : null;
        double[] scTPrev = null, scSPrev = null, scHPrev = null;
        P28IceSnapshot prevIce = null;
        Object scAblPrev = null;
        if (P28_SELF_CONSISTENT) {
            scTPrev = st.t.clone();
            scSPrev = st.s.clone();
            scHPrev = st.mixedLayerDepth.clone();
            prevIce = P28IceSnapshot.capture(st);
        }
        for (int sc = 0; sc < nSc; sc++) {
            dQCondSc = 0.0;
            if (ledgerSeasonStart != null && sc > 0) P28EnergyLedger.restoreTotals(ledgerSeasonStart);
            if (P28_SELF_CONSISTENT && sc > 0) {
                // 固定点迭代：每轮都从同一季初 T/S/冰/ABL/h 快照重放；
                // 冰底通量猜测量由上一轮 Stage B 的实际逐子步通量提供。
                baseSnap.restore(st, fp);
                System.arraycopy(tStart, 0, st.t, 0, tStart.length);
                System.arraycopy(sStartBase, 0, st.s, 0, sStartBase.length);
                if (P28_KT_MLD && hBase != null) {
                    System.arraycopy(hBase, 0, st.mixedLayerDepth, 0, hBase.length);
                }
            }
            java.util.Arrays.fill(iceMask, false);
            for (int j = 1; j < ny - 1; j++)
                for (int i = 0; i < nx; i++) {
                    if (!g.isWet(i, j)) continue;
                    int js = j * nx + i;
                    P28_CTX_STEP = 0; P28_CTX_JS = js; P28_CTX_C = 0; P28_CTX_SUB = 0;
                    if (branchTape(BT_ICEMASK, st.itd.totalVolume(js) > 1.0e-12)) iceMask[js] = true;
                }
            double[] iceOceanFluxWm2 = new double[nx * ny];
            for (int j = 1; j < ny - 1; j++)
                for (int i = 0; i < nx; i++) {
                    if (!g.isWet(i, j)) continue;
                    int js = j * nx + i;
                    if (!iceMask[js]) continue;
                    double tfIce = FreezingPoint.kelvin(st.s[st.idx(i, j, 0)]);
                    P28_CTX_STEP = 0; P28_CTX_JS = js; P28_CTX_C = 0; P28_CTX_SUB = 0; P28_CTX_TITER = 0;
                    double qc = (P28_SELF_CONSISTENT && sc > 0 && Double.isFinite(qCondPicard[js]))
                            ? qCondPicard[js]
                            : st.itd.steadyOceanHeatFluxWm2(st, fp, theta, i, j, js, tfIce);
                    if (!Double.isFinite(qc)) {
                        throw new IllegalStateException("P28 flux coupling: non-finite ice-ocean heat flux js=" + js);
                    }
                HeatTrace basalTrace=HEAT_TRACE.get();
                if (basalTrace!=null && P28_EXPLICIT_T_ON && basalTrace.reference!=null
                        && basalTrace.replaceSeason==((int)Math.round(2*theta/Math.PI)&3)
                        && (basalTrace.replace&8)!=0 && js==basalTrace.column)
                    qc=basalTrace.reference.stage[basalTrace.replaceSeason][10][js];
                iceOceanFluxWm2[js] = qc;
                if (P28_EXPLICIT_T_ON && P28SeasonTRslsSolver.MELT_AUDIT.get()!=null)
                    P28SeasonTRslsSolver.MELT_AUDIT.get()[3][P28_SEASONBLOCK_SEASON][js]=qc;
            }
            // 修复：WMT 的 vF/速度增量不能在 T outer loop 里逐轮累积；默认每轮从季初基准速度重来。
            // 可用 -Deoh.p28.wmtfresh=false 做旧行为 A/B（仅诊断）。
            boolean wmtFresh = Boolean.parseBoolean(
                    System.getProperty("eoh.p28.wmtfresh", "true"));
            double[] uSnap = null, vSnap = null, wSnap = null, uBSnap = null, vBSnap = null;
            double[] uFSnap = null, vFSnap = null, wFSnap = null;
            double[] uEFSnap = null, vEFSnap = null, wEFSnap = null, psiSnap = null;
            if (wmtFresh) {
                uSnap = st.u.clone(); vSnap = st.v.clone(); wSnap = st.w.clone();
                uBSnap = st.uBaroclinic.clone(); vBSnap = st.vBaroclinic.clone();
                uFSnap = st.uF.clone(); vFSnap = st.vF.clone(); wFSnap = st.wF.clone();
                uEFSnap = st.uEF.clone(); vEFSnap = st.vEF.clone(); wEFSnap = st.wEF.clone();
                psiSnap = st.psi.clone();
            }
            double[] qFinal = null, srcFinal = null, gqFinal = null, tLinFinal = null;
            double[] qOpenFinal = null, gqOpenFinal = null, iceMeltFinal = null;
            int tOuterMax = P28_EXPLICIT_T_ON ? 1 : P28_NEWTON_MAX;
            for (int outer = 0; outer < tOuterMax; outer++) {
            long to0 = prof ? System.nanoTime() : 0L;
            if (wmtFresh) {
                System.arraycopy(uSnap, 0, st.u, 0, uSnap.length);
                System.arraycopy(vSnap, 0, st.v, 0, vSnap.length);
                System.arraycopy(wSnap, 0, st.w, 0, wSnap.length);
                System.arraycopy(uBSnap, 0, st.uBaroclinic, 0, uBSnap.length);
                System.arraycopy(vBSnap, 0, st.vBaroclinic, 0, vBSnap.length);
                System.arraycopy(uFSnap, 0, st.uF, 0, uFSnap.length);
                System.arraycopy(vFSnap, 0, st.vF, 0, vFSnap.length);
                System.arraycopy(wFSnap, 0, st.wF, 0, wFSnap.length);
                System.arraycopy(uEFSnap, 0, st.uEF, 0, uEFSnap.length);
                System.arraycopy(vEFSnap, 0, st.vEF, 0, vEFSnap.length);
                System.arraycopy(wEFSnap, 0, st.wEF, 0, wEFSnap.length);
                System.arraycopy(psiSnap, 0, st.psi, 0, psiSnap.length);
            }
            if (P28_EXPLICIT_T_ON && P28_EXPLICIT_T_CURRENT != null) {
                System.arraycopy(P28_EXPLICIT_T_CURRENT, 0, st.t, 0,
                        Math.min(st.t.length, P28_EXPLICIT_T_CURRENT.length));
            }
            // 与生产 solveFluxBoundary 的同位素顺序：先动量（R3/热成风 + EKMAN 开关），再 T。
            // 注意：BaroclinicFlow.apply 自己会做 VelocityProjection.project（PROJECT_ON=true）；
            // 之前 P28 无条件 applyEkmanFlow+project 与生产默认 EKMAN_UPWELL_ON=false 不一致。
            if (P28_UPDATE_MOMENTUM && !Boolean.getBoolean("eoh.p28.nomomentum")) {
                if (!Boolean.getBoolean("eoh.p28.novel")) {
                    if (R3Momentum.ON) R3Momentum.applyToState(g, st);
                    else BaroclinicFlow.apply(g, st);
                    if (EKMAN_UPWELL_ON) applyEkmanFlow(g, st, fp, theta);
                }
                if (!Boolean.getBoolean("eoh.p28.nowmt"))
                    WaterMassTransformation.applyG1(g, st, fp, theta, 40);
            }
            long to1 = prof ? System.nanoTime() : 0L;
            if (!P28_KT_MLD && !P28_SELF_CONSISTENT) diagnoseMixedLayer(g, st);
            double[] q = new double[nx * ny], gq = new double[nx * ny], tfCol = new double[nx * ny];
            for (int j = 1; j < ny - 1; j++)
                for (int i = 0; i < nx; i++) {
                    if (!g.isWet(i, j)) continue;
                    int js = j * nx + i;
                    double ts = st.t[st.idx(i, j, 0)];
                    q[js] = openWaterSurfaceFluxWm2(g, st, fp, theta, i, j, js, ts);
                    // Prescribed snowfall has no SST derivative. Apply before the freezing constraint.
                    if (snowfall != null) q[js] += snowfall.openHeat[js];
                    gq[js] = 0.5 * (openWaterSurfaceFluxWm2(g, st, fp, theta, i, j, js, ts + 1.0)
                                  - openWaterSurfaceFluxWm2(g, st, fp, theta, i, j, js, ts - 1.0));
                    tfCol[js] = FreezingPoint.kelvin(st.s[st.idx(i, j, 0)]);
                }
            double[] qOpenPure = q.clone();
            double[] gqOpenPure = gq.clone();
            double[] iceMeltNow = new double[nx * ny];
            if (!Boolean.getBoolean("eoh.p28.noicecouple")) {
            for (int j = 1; j < ny - 1; j++)
                for (int i = 0; i < nx; i++) {
                    if (!g.isWet(i, j)) continue;
                    int js = j * nx + i;
                    if (!iceMask[js]) continue;
                    int q0 = st.idx(i, j, 0);
                    double ts = st.t[q0];
                    double tf = tfCol[js];
                    double hMix = Math.max(g.dz[0], Math.min(st.mixedLayerDepth[js], g.columnDepthM(i, j)));
                    double eIce = OceanConstants.RHO_ICE * OceanConstants.L_FUSION
                            * Math.max(0.0, st.itd.totalVolume(js));
                    IceOceanFluxCoupling.Result res = IceOceanFluxCoupling.couple(
                            ts, tf, hMix, SEASON_SECONDS, eIce);
                    double limit = eIce / SEASON_SECONDS;
                    IceOceanFluxCoupling.MeltBranch branch = linearize == null
                            ? IceOceanFluxCoupling.MeltBranch.select(res, limit) : linearize[js];
                    if (capture != null) capture[js] = branch;
                    double heat = linearize == null ? -res.usedMeltWm2 : branch.heat(res, limit);
                    if (P28_EXPLICIT_T_ON && P28SeasonTRslsSolver.MELT_AUDIT.get()!=null) {
                        double[][][] diag=P28SeasonTRslsSolver.MELT_AUDIT.get();
                        diag[0][P28_SEASONBLOCK_SEASON][js]=heat;
                        diag[1][P28_SEASONBLOCK_SEASON][js]=ts-tf;
                        diag[2][P28_SEASONBLOCK_SEASON][js]=eIce/SEASON_SECONDS;
                    }
                    if (branch != IceOceanFluxCoupling.MeltBranch.OFF) {
                        double c = RHO0 * OceanConstants.C_OCEAN * hMix / SEASON_SECONDS;
                        q[js] += heat;
                        if (branch == IceOceanFluxCoupling.MeltBranch.DEMAND) gq[js] += -c;
                        iceMeltNow[js] = -res.usedMeltWm2;
                    }
                }
            }
            if (P28_SELF_AUDIT) {
                auditQ = q; auditGq = gq; auditTf = tfCol; auditH = st.mixedLayerDepth.clone();
            }
            long to2 = prof ? System.nanoTime() : 0L;
            double[] tOld = st.t.clone();
            tLinFinal = tOld;
            double[] src = shortwaveSource(g, st, fp, theta);
            P28_CTX_STEP = 0; P28_CTX_JS = 0; P28_CTX_C = 0; P28_CTX_SUB = 0; P28_CTX_TITER = outer;
            double tSolveTol = Double.parseDouble(
                    System.getProperty("eoh.p28.tsolve.tol", "1.0e-8"));
            if (P28_EXPLICIT_T_ON) {
                int n3e = nx * ny * g.nz;
                boolean[] active = new boolean[n3e];
                if (P28_EXPLICIT_FIXED_IN != null)
                    System.arraycopy(P28_EXPLICIT_FIXED_IN, 0, active, 0,
                            Math.min(active.length, P28_EXPLICIT_FIXED_IN.length));
                if (P28_EXPLICIT_ICE_FORCE) {
                    for (int j = 1; j < ny - 1; j++)
                        for (int i = 0; i < nx; i++) {
                            if (!g.isWet(i, j)) continue;
                            int js = j * nx + i;
                            if (iceMask[js]) active[st.idx(i, j, 0)] = true;
                        }
                }
                if (P28_EXPLICIT_ICE_OUT != null) {
                    if (P28_EXPLICIT_ICE_FORCE)
                        System.arraycopy(iceMask, 0, P28_EXPLICIT_ICE_OUT, 0,
                                Math.min(iceMask.length, P28_EXPLICIT_ICE_OUT.length));
                    else
                        java.util.Arrays.fill(P28_EXPLICIT_ICE_OUT, false);
                }
                if (P28_EXPLICIT_STATE_OUT != null) {
                    OceanState snap = P28_EXPLICIT_STATE_OUT;
                    System.arraycopy(st.t, 0, snap.t, 0, st.t.length);
                    System.arraycopy(st.s, 0, snap.s, 0, st.s.length);
                    System.arraycopy(st.mixedLayerDepth, 0, snap.mixedLayerDepth, 0,
                            st.mixedLayerDepth.length);
                    System.arraycopy(st.u, 0, snap.u, 0, st.u.length);
                    System.arraycopy(st.v, 0, snap.v, 0, st.v.length);
                    System.arraycopy(st.w, 0, snap.w, 0, st.w.length);
                    System.arraycopy(st.uF, 0, snap.uF, 0, st.uF.length);
                    System.arraycopy(st.vF, 0, snap.vF, 0, st.vF.length);
                    System.arraycopy(st.wF, 0, snap.wF, 0, st.wF.length);
                    System.arraycopy(st.uEF, 0, snap.uEF, 0, st.uEF.length);
                    System.arraycopy(st.vEF, 0, snap.vEF, 0, st.vEF.length);
                    System.arraycopy(st.wEF, 0, snap.wEF, 0, st.wEF.length);
                    System.arraycopy(st.iceSaltFlux, 0, snap.iceSaltFlux, 0,
                            st.iceSaltFlux.length);
                    System.arraycopy(st.bulkIceWaterFlux, 0, snap.bulkIceWaterFlux, 0,
                            st.bulkIceWaterFlux.length);
                }
                if (P28_EXPLICIT_GQ_OUT != null)
                    System.arraycopy(gq, 0, P28_EXPLICIT_GQ_OUT, 0,
                            Math.min(gq.length, P28_EXPLICIT_GQ_OUT.length));
                BiCGSTABT.evaluateExplicitSeasonT(g, st, src, q, gq, tfCol,
                        active, tStart, SEASON_SECONDS, iceOceanFluxWm2,
                        qExtra, qLat, fixed, interiorFrazil,
                        P28_EXPLICIT_RES_OUT, P28_EXPLICIT_FREE_RES_OUT,
                        P28_EXPLICIT_TF_OUT);
                rT = 0.0;
                P28_LAST_T_ITERS = 0;
                P28_LAST_T_EXIT = "explicit";
            } else if (P28_T_SEASONAL_ON) {
                // 注意（审计 H1）：P28 季节路径当前传 null，不把 iceMask 作为强制 fixed 传给 T solver；
                // iceMask 仅用于本季 q/gq 的冰-海耦合与 Stage B。若要改为强制冰面 fixed，需先确认物理口径并重钉基线。
                rT = BiCGSTABT.solveSeasonalTFreezeAllFlux(g, st, src, q, gq, tfCol, null,
                        tStart, qExtra, qLat, fixed, interiorFrazil, iceOceanFluxWm2,
                        SEASON_SECONDS, maxIter, tSolveTol);
            } else {
                rT = BiCGSTABT.solveFluxBCFreezeAll(g, st, src, q, gq, tfCol, iceMask,
                        qExtra, qLat, fixed, interiorFrazil, SEASON_SECONDS, maxIter, tSolveTol);
            }
            P28_LAST_T_ITERS = BiCGSTABT.LAST_ITERS;
            P28_LAST_T_EXIT = BiCGSTABT.LAST_EXIT;
            long to3 = prof ? System.nanoTime() : 0L;
            System.arraycopy(qExtra, 0, qExtraLast, 0, qExtra.length);
            System.arraycopy(qLat, 0, qLatLast, 0, qLat.length);
            qFinal = q;
            qOpenFinal = qOpenPure;
            gqOpenFinal = gqOpenPure;
            iceMeltFinal = iceMeltNow;
            srcFinal = src;
            gqFinal = gq;
            if (!P28_KT_MLD && !P28_SELF_CONSISTENT) diagnoseMixedLayer(g, st);
            double dT = 0.0;
            for (int k = 0; k < tOld.length; k++) dT = Math.max(dT, Math.abs(st.t[k] - tOld[k]));
            P28_LAST_T_OUTER = outer + 1;
            P28_LAST_T_OUTER_DT = dT;
            P28_LAST_OUTER++;
            if (prof) System.out.println(String.format(java.util.Locale.ROOT,
                    "P28PROF outer season=%d outer=%d mom_ms=%.0f qprep_ms=%.0f T_ms=%.0f dT=%.3e rT=%.3e tIt=%d tExit=%s",
                    P28_CTX_SEASON, outer, (to1 - to0) / 1e6, (to2 - to1) / 1e6,
                    (to3 - to2) / 1e6, dT, rT, P28_LAST_T_ITERS, P28_LAST_T_EXIT));
            if (P28_EXPLICIT_T_ON) break;
            if (branchTape(BT_TEXT_BREAK, dT < P28_NEWTON_TOL_K)) break;
        }
        // Only the top-layer share of the mixed-layer flux belongs to this constraint.
        for (int p=0;p<fixed.length;p++) if (fixed[p]) {
            double h=Math.max(g.dz[0],Math.min(st.mixedLayerDepth[p],g.columnDepthM(p%nx,p/nx)));
            qLatLast[p]=qExtraLast[p]-(qExtraLast[p]-qLatLast[p])*g.dz[0]/h;
        }
        HeatTrace ht=HEAT_TRACE.get();
        if (ht!=null) {
            int s=(int)Math.round(2*theta/Math.PI)&3, js=ht.column;
            ht.t[s]=st.t.clone(); ht.prev[s]=tStart.clone();
            ht.freeze[s]=new double[nx*ny][7];
            for (int p=0;p<nx*ny;p++) {
                ht.freeze[s][p][5]=qFinal[p]+iceOceanFluxWm2[p];
                ht.freeze[s][p][6]=qLatLast[p];
            }
            ht.heat[s]=new double[]{qExtraLast[js],qLatLast[js],qFinal[js],iceOceanFluxWm2[js],
                    st.t[js],tStart[js],st.mixedLayerDepth[js],fixed[js]?1:0,
                    srcFinal[js]*RHO0*CP_SEA*g.dz[0],0,0,0,0,0,0,0,0};
        }
        if (P28_T_AFTER_SOLVE_NEXT != null) {
            int capSlot = P28_SEASONBLOCK_ON ? P28_SEASONBLOCK_SEASON : 0;
            if (capSlot >= 0 && capSlot < P28_T_AFTER_SOLVE_NEXT.length
                    && P28_T_AFTER_SOLVE_NEXT[capSlot] != null) {
                System.arraycopy(st.t, 0, P28_T_AFTER_SOLVE_NEXT[capSlot], 0,
                        Math.min(st.t.length, P28_T_AFTER_SOLVE_NEXT[capSlot].length));
            }
        }
        if (P28_TSTART_CAPTURE_NEXT != null) {
            int capSlot = P28_SEASONBLOCK_ON ? P28_SEASONBLOCK_SEASON : 0;
            if (capSlot >= 0 && capSlot < P28_TSTART_CAPTURE_NEXT.length
                    && P28_TSTART_CAPTURE_NEXT[capSlot] != null) {
                System.arraycopy(tStart, 0, P28_TSTART_CAPTURE_NEXT[capSlot], 0,
                        Math.min(tStart.length, P28_TSTART_CAPTURE_NEXT[capSlot].length));
            }
        }
        if (P28_Q_CAPTURE_NEXT != null) {
            int capSlot = P28_SEASONBLOCK_ON ? P28_SEASONBLOCK_SEASON : 0;
            if (capSlot >= 0 && capSlot < P28_Q_CAPTURE_NEXT.length
                    && P28_Q_CAPTURE_NEXT[capSlot] != null && qFinal != null)
                System.arraycopy(qFinal, 0, P28_Q_CAPTURE_NEXT[capSlot], 0,
                        Math.min(qFinal.length, P28_Q_CAPTURE_NEXT[capSlot].length));
        }
        if (P28_GQ_CAPTURE_NEXT != null) {
            int capSlot = P28_SEASONBLOCK_ON ? P28_SEASONBLOCK_SEASON : 0;
            if (capSlot >= 0 && capSlot < P28_GQ_CAPTURE_NEXT.length
                    && P28_GQ_CAPTURE_NEXT[capSlot] != null && gqFinal != null)
                System.arraycopy(gqFinal, 0, P28_GQ_CAPTURE_NEXT[capSlot], 0,
                        Math.min(gqFinal.length, P28_GQ_CAPTURE_NEXT[capSlot].length));
        }
        if (P28_SRC_CAPTURE_NEXT != null) {
            int capSlot = P28_SEASONBLOCK_ON ? P28_SEASONBLOCK_SEASON : 0;
            if (capSlot >= 0 && capSlot < P28_SRC_CAPTURE_NEXT.length
                    && P28_SRC_CAPTURE_NEXT[capSlot] != null && srcFinal != null)
                System.arraycopy(srcFinal, 0, P28_SRC_CAPTURE_NEXT[capSlot], 0,
                        Math.min(srcFinal.length, P28_SRC_CAPTURE_NEXT[capSlot].length));
        }
        if (P28EnergyLedger.ON && P28_T_SEASONAL_ON && qFinal != null) {
            BiCGSTABT.budgetSeasonalT(g, st, srcFinal, qFinal, gqFinal, tStart, tLinFinal,
                    BiCGSTABT.LAST_FIXED_CELL_MASK, SEASON_SECONDS, iceOceanFluxWm2, qExtraLast);
        }
        // 诊断（P28EnergyLedger）：累计本季稳态 T 使用的面热通量与穿透短波。
        if (P28EnergyLedger.ON) {
            double qOpenW = 0.0, qExtraW = 0.0, qLatW = 0.0, qSwW = 0.0, qEffW = 0.0, qCondW = 0.0;
            for (int j = 1; j < ny - 1; j++)
                for (int i = 0; i < nx; i++) {
                    if (!g.isWet(i, j)) continue;
                    int js = j * nx + i;
                    double ar = g.cellAreaM2(j);
                    int q0L = st.idx(i, j, 0);
                    double dTlin = st.t[q0L] - tLinFinal[q0L];
                    double qOpenNow = qOpenFinal[js] + gqOpenFinal[js] * dTlin;
                    double qCondNow = iceOceanFluxWm2[js];
                    if (fixed[js]) {
                        qOpenW += qOpenNow * ar;
                        qCondW += qCondNow * ar;
                        qExtraW += qExtraLast[js] * ar;
                        qLatW += qLat[js] * ar;
                        qEffW += qExtraLast[js] * ar;
                    } else {
                        double qFreeNow = qFinal[js] + gqFinal[js] * dTlin + qCondNow;
                        qOpenW += qOpenNow * ar;
                        qCondW += qCondNow * ar;
                        qEffW += qFreeNow * ar;
                        qLatW += (qFreeNow - qOpenNow - qCondNow) * ar;
                    }
                    int wl = Math.min(g.nz, g.wetLayers[g.idx(i, j)]);
                    for (int k = 1; k < wl; k++)
                        qSwW += srcFinal[st.idx(i, j, k)] * RHO0 * CP_SEA * g.dz[k] * ar;
                    // 开阔水部分的表面辐射/湍流分项（与 openWaterSurfaceFluxFull 同口径）。
                    int xw = (int) Math.round(g.xOf(i));
                    int zw = (int) Math.round(g.zOf(j));
                    double ts0 = st.t[st.idx(i, j, 0)];
                    double[] cc = fp.surfaceFluxComponents(xw, zw, theta, ts0, 0.0, 0.0, 0.0, 0.0);
                    if (cc != null) {
                        double a = Math.max(0.0, Math.min(1.0, st.itd.totalArea(js)));
                        double qsw0 = fp.shortwaveWm2(xw, zw, theta, ts0);
                        double swSurf = cc[0] - qsw0 + qswLayer(qsw0, g.dz, 0);
                        double e = (1.0 - a) * ar * SEASON_SECONDS;
                        P28EnergyLedger.addOpenComponents(swSurf * e, -cc[1] * e, -cc[2] * e, -cc[3] * e);
                    }
                }
            P28EnergyLedger.addSeason(qOpenW, qExtraW, qLatW, qSwW, qEffW, SEASON_SECONDS);
            P28EnergyLedger.addIceOceanCond(qCondW * SEASON_SECONDS);
        }
        // Stage B：用最后一轮稳态 T 给出的 Q_extra / Q_lat 推进一季冰热力学。
        // 自洽闭环：每次外迭代必须从季初冰/ABL 快照重放，不能把上一轮推进过的冰再推一次。
        if (P28_SELF_CONSISTENT) {
            scAblPrev = fp.snapshotBoundaryLayer();
            baseSnap.restore(st, fp);
            if (P28_KT_MLD && hBase != null)
                System.arraycopy(hBase, 0, st.mixedLayerDepth, 0, hBase.length);
        }
        double saltSeasonStart = totalSaltKg(g, st);
        IceObserver saltObserver = iceObserver();
        if (saltObserver != null) saltObserver.saltStage(st, 0, theta, sc);
        long tb0 = prof ? System.nanoTime() : 0L;
        double[] iceMeltUsedWm2 = new double[nx * ny];
        for (int j = 1; j < ny - 1; j++)
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int js = j * nx + i;
                if (!iceMask[js]) continue;
                int q0 = st.idx(i, j, 0);
                double ts = st.t[q0];
                double tf = FreezingPoint.kelvin(st.s[q0]);
                double hMix = Math.max(g.dz[0], Math.min(st.mixedLayerDepth[js], g.columnDepthM(i, j)));
                double eIce = OceanConstants.RHO_ICE * OceanConstants.L_FUSION
                        * Math.max(0.0, st.itd.totalVolume(js));
                IceOceanFluxCoupling.Result res = IceOceanFluxCoupling.couple(
                        ts, tf, hMix, SEASON_SECONDS, eIce);
                iceMeltUsedWm2[js] = res.usedMeltWm2;
            }
        if (ht!=null) {
            int s=(int)Math.round(2*theta/Math.PI)&3;
            ht.stage[s]=new double[][]{st.s.clone(),st.mixedLayerDepth.clone(),st.iceThickness.clone(),
                    qExtraLast.clone(),qLatLast.clone(),iceMeltUsedWm2.clone(),interiorFrazil.clone(),
                    st.vF.clone(),st.vEF.clone(),tLinFinal.clone(),iceOceanFluxWm2.clone()};
            ht.outer[s]=P28_LAST_T_OUTER; ht.change[s]=P28_LAST_T_OUTER_DT;
            if (P28_EXPLICIT_T_ON && ht.reference!=null && s==ht.replaceSeason) {
                double[][] ref=ht.reference.stage[s];
                if ((ht.replace&1)!=0) { qExtraLast=ref[3].clone(); qLatLast=ref[4].clone(); }
                if ((ht.replace&2)!=0) iceMeltUsedWm2=ref[5].clone();
                if ((ht.replace&4)!=0) interiorFrazil=ref[6].clone();
            }
        }
        if (!Boolean.getBoolean("eoh.p28.skipstageb")) {
            advanceIceSeason(g, st, fp, theta, SEASON_SECONDS, qExtraLast, qLatLast, fixed,
                    iceMeltUsedWm2, interiorFrazil, snowfall);
            if (ht!=null && st.itd.actualOceanFluxWm2!=null)
                ht.heat[(int)Math.round(2*theta/Math.PI)&3][15]=st.itd.actualOceanFluxWm2[ht.column]/SEASON_SECONDS;
        }
        long tb1 = prof ? System.nanoTime() : 0L;
        if (P28_SELF_CONSISTENT) {
            double[] actQ = st.itd.actualOceanFluxWm2;
            if (actQ != null) {
                for (int js = 0; js < qCondPicard.length; js++) {
                    double qNew = actQ[js] / SEASON_SECONDS;
                    dQCondSc = Math.max(dQCondSc, Math.abs(qNew - qCondPicard[js]));
                    qCondPicard[js] = qNew;
                }
            }
        }
        if (P28_KT_MLD && !P28_SELF_CONSISTENT) {
            // ★ 2026-12-15（⑥）：生产同序——先 T/表面，再用更新后的 T/S/冰做一次 KT h 更新；
            //   下一季 T 解与 Stage C S 源使用这个 h。
            updateMixedLayerKT(g, st, fp, theta, SEASON_SECONDS);
            if (P28_HSEQ_ON && P28_HSEQ_ALL != null && P28_HSEQ_NEXT != null) {
                int n2h = nx * ny;
                System.arraycopy(st.mixedLayerDepth, 0, P28_HSEQ_NEXT,
                        P28_HSEQ_SEASON * n2h, n2h);
                int nextS = (P28_HSEQ_SEASON + 1) & 3;
                System.arraycopy(P28_HSEQ_ALL, nextS * n2h,
                        st.mixedLayerDepth, 0, n2h);
            }
            if (P28_SEASONBLOCK_ON && P28_SEASONBLOCK_ALL != null
                    && P28_SEASONBLOCK_NEXT != null) {
                int si = P28_SEASONBLOCK_SEASON;
                double[] snap = P28AnnualMap.packState(st, g, fp, theta);
                System.arraycopy(snap, 0, P28_SEASONBLOCK_NEXT[si], 0,
                        Math.min(snap.length, P28_SEASONBLOCK_NEXT[si].length));
                int nextS = (si + 1) & 3;
                double[] tmp = P28_SEASONBLOCK_ALL[nextS].clone();
                int n3h = g.nx * g.ny * g.nz;
                int n2h = g.nx * g.ny;
                SaltTrace depthTrace=P28_EXPLICIT_T_ON ? SALT_TRACE.get() : null;
                if (depthTrace!=null && depthTrace.useGeneratedDepthAt==si)
                    System.arraycopy(st.mixedLayerDepth,0,tmp,2*n3h+n2h,n2h);
                System.arraycopy(st.t, 0, tmp, 0, n3h);
                System.arraycopy(st.s, 0, tmp, n3h, n3h);
                System.arraycopy(st.wAtm, 0, tmp, 2 * n3h, n2h);
                P28AnnualMap.unpackState(tmp, st, g, fp, theta);
            }
            if (P28_SBCAPTURE_ON && P28_SBCAPTURE_NEXT != null) {
                int siCap = P28_SBCAPTURE_SEASON;
                double[] snapCap = P28AnnualMap.packState(st, g, fp, theta);
                System.arraycopy(snapCap, 0, P28_SBCAPTURE_NEXT[siCap], 0,
                        Math.min(snapCap.length, P28_SBCAPTURE_NEXT[siCap].length));
            }
            if (P28_SEASONFLUX_ON) {
                int siF = P28_SEASONFLUX_SLOT;
                double[] pf = packSeasonFlux(st);
                if (P28_SEASONFLUX_NEXT != null) {
                    if (P28_SEASONFLUX_NEXT[siF] == null
                            || P28_SEASONFLUX_NEXT[siF].length != pf.length)
                        P28_SEASONFLUX_NEXT[siF] = pf.clone();
                    else System.arraycopy(pf, 0, P28_SEASONFLUX_NEXT[siF], 0, pf.length);
                }
                if (P28_SEASONFLUX_ALL != null && P28_SEASONFLUX_ALL[siF] != null)
                    unpackSeasonFlux(P28_SEASONFLUX_ALL[siF], st);
            }
            if (P28_SEASONFLUX_CAPTURE_ON && P28_SEASONFLUX_CAPTURE_NEXT != null) {
                int siFc = P28_SEASONFLUX_CAPTURE_SLOT;
                double[] pf = packSeasonFlux(st);
                if (P28_SEASONFLUX_CAPTURE_NEXT[siFc] == null
                        || P28_SEASONFLUX_CAPTURE_NEXT[siFc].length != pf.length)
                    P28_SEASONFLUX_CAPTURE_NEXT[siFc] = pf.clone();
                else System.arraycopy(pf, 0, P28_SEASONFLUX_CAPTURE_NEXT[siFc], 0, pf.length);
            }
        }
        // ★★ Stage C（带季节储存的隐式 S）：自洽闭环里必须每个外迭代重解 S，
        //   且储存参考永远取季初 sStartBase；不能把上一轮闭合的 S 当成季节初。
        auditSStart = st.s.clone();   // 最后一次 T 求解看到的 S；审计用它算 S/Tf 闭合差
        double[] sStartForC = P28_SELF_CONSISTENT ? sStartBase : auditSStart;
        SaltTrace auditSalt=P28_EXPLICIT_T_ON ? SALT_TRACE.get() : null;
        int auditSlot=P28_SEASONBLOCK_SEASON;
        if (auditSalt!=null) {
            auditSalt.input[auditSlot]=packSeasonFlux(st);
            auditSalt.depth[auditSlot]=st.mixedLayerDepth.clone();
            auditSalt.before[auditSlot]=sStartForC.clone();
        }
        rS = solveSteadySalinitySeason(g, st, fp, theta, maxIter, sStartForC);
        if (auditSalt!=null) auditSalt.raw[auditSlot]=st.s.clone();
        if (saltObserver != null) saltObserver.saltStage(st, 1, theta, sc);
        conserveSeasonSalt(g, st, saltSeasonStart);
        if (saltObserver != null) saltObserver.saltStage(st, 2, theta, sc);
        if (auditSalt!=null) auditSalt.corrected[auditSlot]=st.s.clone();
        long tb2 = prof ? System.nanoTime() : 0L;
        if (prof) System.out.println(String.format(java.util.Locale.ROOT,
                "P28PROF stage season=%d sc=%d ice_ms=%.0f S_ms=%.0f rS=%.3e",
                P28_CTX_SEASON, sc, (tb1 - tb0) / 1e6, (tb2 - tb1) / 1e6, rS));
        if (P28_SELF_CONSISTENT) {
            double dTsc = 0.0, dSsc = 0.0;
            for (int q = 0; q < st.t.length; q++)
                dTsc = Math.max(dTsc, Math.abs(st.t[q] - scTPrev[q]));
            for (int q = 0; q < st.s.length; q++)
                dSsc = Math.max(dSsc, Math.abs(st.s[q] - scSPrev[q]));
            if (!P28_KT_MLD && !P28_SELF_CONSISTENT) diagnoseMixedLayer(g, st);
            double dHsc = 0.0;
            for (int q = 0; q < st.mixedLayerDepth.length; q++)
                dHsc = Math.max(dHsc, Math.abs(st.mixedLayerDepth[q] - scHPrev[q]));
            // T↔诊断 h 的 Picard 可能 2-cycle；阻尼只影响迭代路径，收敛点仍是 h=diag(T,S)。
            if (!P28_KT_MLD && !P28_SELF_CONSISTENT && P28_SC_H_RELAX < 1.0) {
                for (int q = 0; q < st.mixedLayerDepth.length; q++)
                    st.mixedLayerDepth[q] = scHPrev[q]
                            + P28_SC_H_RELAX * (st.mixedLayerDepth[q] - scHPrev[q]);
            }
            double dIceSc = prevIce.maxIceDifference(st);
            double dAblSc = (scAblPrevOut != null)
                    ? fp.boundaryLayerMaxThetaChange(scAblPrevOut)
                    : fp.boundaryLayerMaxThetaChange(scAblPrev);
            P28_LAST_SC_DT = dTsc;
            P28_LAST_SC_DS = dSsc;
            P28_LAST_SC_DICE = dIceSc;
            P28_LAST_SC_DH = dHsc;
            P28_LAST_SC_DABL = dAblSc;
            P28_LAST_SC_ITERS = sc + 1;
            if (P28_SC_DEBUG) {
                double qMaxDbg = 0.0;
                for (double qq : qCondPicard) qMaxDbg = Math.max(qMaxDbg, Math.abs(qq));
                double dTbaseDbg = 0.0;
                for (int q = 0; q < st.t.length; q++)
                    dTbaseDbg = Math.max(dTbaseDbg, Math.abs(st.t[q] - tStart[q]));
                double dPbDbg = 0.0;
                for (int q = 0; q < st.t.length; q++)
                    dPbDbg = Math.max(dPbDbg, Math.abs(scTPrev[q] - tStart[q]));
                System.out.println(String.format(java.util.Locale.ROOT,
                        "P28SC sc=%d dT=%.3e dTbase=%.3e dPb=%.3e dS=%.3e dIce=%.3e dH=%.3e dAbl=%.3e dQ=%.3e qMax=%.3e tOuter=%d",
                        sc + 1, dTsc, dTbaseDbg, dPbDbg, dSsc, dIceSc, dHsc, dAblSc, dQCondSc, qMaxDbg, P28_LAST_T_OUTER));
            }
            if (dTsc < P28_SC_TOL_T && dSsc < P28_SC_TOL_S && dIceSc < P28_SC_TOL_ICE
                    && dHsc < P28_SC_TOL_H && dAblSc < P28_SC_TOL_ABL) {
                P28_LAST_SC_CONVERGED = 1;
                break;
            }
            // 下一轮迭代的比较基准必须是本轮输出，而不是季初状态；
            // 否则固定点永远在跟“季初→季末季节变化”比较，不可能收敛。
            scTPrev = st.t.clone();
            scSPrev = st.s.clone();
            scHPrev = st.mixedLayerDepth.clone();
            prevIce = P28IceSnapshot.capture(st);
            scAblPrevOut = fp.snapshotBoundaryLayer();
            if (P28_SC_DEBUG && sc == 0) {
                double dAfter = 0.0;
                for (int q = 0; q < st.t.length; q++)
                    dAfter = Math.max(dAfter, Math.abs(st.t[q] - scTPrev[q]));
                System.out.println("P28SC_AFTER sc=1 dAfter=" + dAfter);
            }
            if (P28_SC_ABL_RELAX < 1.0) fp.relaxBoundaryLayer(scAblPrev, P28_SC_ABL_RELAX);
        }
        }
        // 生产对齐的 post-step：DenseOverflow 与表面冰点重钳会在 T/S 稳态解之后
        // 改变 T/S，不进入稳态残差。自洽闭环先排除它们；旧路径保留。
        if (!P28_SELF_CONSISTENT && !P28_SKIP_TS_POST) {
            double hBeforePost = P28EnergyLedger.ON ? P28EnergyLedger.oceanPotentialHeatJ(g, st) : 0.0;
            DenseOverflow.apply(g, st, SEASON_SECONDS);
            if (P28EnergyLedger.ON) {
                P28EnergyLedger.addDiagPostDenseDHeat(P28EnergyLedger.oceanPotentialHeatJ(g, st) - hBeforePost);
            }
            for (int j = 1; j < ny - 1; j++)
                for (int i = 0; i < nx; i++) {
                    if (!g.isWet(i, j)) continue;
                    int q0 = st.idx(i, j, 0);
                    // Stage C keeps consumed fluxes for diagnostics until the next Stage B.
                    double before = st.t[q0];
                    if (before < FreezingPoint.kelvin(st.s[q0])) {
                        closeSurfacePhase(st, q0);
                        if (P28EnergyLedger.ON) P28EnergyLedger.addDiagPostFreezeHeat(
                                RHO0 * CP_SEA * g.dz[0] * (st.t[q0] - before) * g.cellAreaM2(j));
                    }
                }
        }
        if (P28_SELF_AUDIT) {
            double qUse2 = 0.0, qD2 = 0.0, qDMax = 0.0;
            double gqD2 = 0.0, gqDMax = 0.0;
            double tfMax = 0.0, sMax = 0.0, sD2 = 0.0;
            double hD2 = 0.0, hMax = 0.0;
            int nCol = 0, nLay = 0;
            int iceToIce = 0, iceToOpen = 0;
            int below = 0, belowSurf = 0, belowInt = 0;
            double belowMin = 0.0;
            for (int j = 1; j < ny - 1; j++)
                for (int i = 0; i < nx; i++) {
                    if (!g.isWet(i, j)) continue;
                    int js = j * nx + i;
                    int q0 = st.idx(i, j, 0);
                    nCol++;
                    if (auditQ != null) {
                        double ts = st.t[q0];
                        double qNow = openWaterSurfaceFluxWm2(g, st, fp, theta, i, j, js, ts);
                        double gqNow = 0.5 * (openWaterSurfaceFluxWm2(g, st, fp, theta, i, j, js, ts + 1.0)
                                - openWaterSurfaceFluxWm2(g, st, fp, theta, i, j, js, ts - 1.0));
                        double tfNow = FreezingPoint.kelvin(st.s[q0]);
                        double dq = qNow - auditQ[js];
                        qUse2 += auditQ[js] * auditQ[js];
                        qD2 += dq * dq;
                        qDMax = Math.max(qDMax, Math.abs(dq));
                        double dgq = gqNow - auditGq[js];
                        gqD2 += dgq * dgq;
                        gqDMax = Math.max(gqDMax, Math.abs(dgq));
                        tfMax = Math.max(tfMax, Math.abs(tfNow - auditTf[js]));
                        if (auditH != null) {
                            double dh = st.mixedLayerDepth[js] - auditH[js];
                            hD2 += dh * dh;
                            hMax = Math.max(hMax, Math.abs(dh));
                        }
                    }
                    boolean usedIce = iceMask[js];
                    boolean finalIce = st.itd.totalVolume(js) > 1.0e-12;
                    if (usedIce && !finalIce) iceToOpen++;
                    if (!usedIce && finalIce) iceToIce++;
                    int wl = Math.min(g.nz, g.wetLayers[g.idx(i, j)]);
                    for (int k = 0; k < wl; k++) {
                        int q = st.idx(i, j, k);
                        nLay++;
                        double ds = st.s[q] - auditSStart[q];
                        sMax = Math.max(sMax, Math.abs(ds));
                        sD2 += ds * ds;
                        double margin = st.t[q] - FreezingPoint.kelvin(st.s[q]);
                        if (margin < -1.0e-6) {
                            below++;
                            if (k == 0) belowSurf++; else belowInt++;
                            belowMin = Math.min(belowMin, margin);
                        }
                    }
                }
            P28_LAST_SELF_Q_RMS = nCol > 0 ? Math.sqrt(qD2 / nCol) : 0.0;
            P28_LAST_SELF_Q_MAX = qDMax;
            P28_LAST_SELF_Q_REF = nCol > 0 ? Math.sqrt(qUse2 / nCol) : 0.0;
            P28_LAST_SELF_GQ_RMS = nCol > 0 ? Math.sqrt(gqD2 / nCol) : 0.0;
            P28_LAST_SELF_GQ_MAX = gqDMax;
            P28_LAST_SELF_H_RMS = nCol > 0 ? Math.sqrt(hD2 / nCol) : 0.0;
            P28_LAST_SELF_H_MAX = hMax;
            P28_LAST_SELF_TF_MAX = tfMax;
            P28_LAST_SELF_S_MAX = sMax;
            P28_LAST_SELF_S_RMS = nLay > 0 ? Math.sqrt(sD2 / nLay) : 0.0;
            P28_LAST_SELF_ICE_TO_ICE = iceToIce;
            P28_LAST_SELF_ICE_TO_OPEN = iceToOpen;
            P28_LAST_SELF_BELOW_TF = below;
            P28_LAST_SELF_BELOW_SURF = belowSurf;
            P28_LAST_SELF_BELOW_INT = belowInt;
            P28_LAST_SELF_BELOW_MIN = belowMin;
        }
        if (P28_SELF_CONSISTENT) {
            // h 现在是预后季节状态：季内闭合把 h 当输入；季末用 KT 推进到下一季，
            // 不再要求 h_used == h_diag。h 的周期/稳态闭合由年映射（⑦）负责。
            double[] hBeforeKt = st.mixedLayerDepth.clone();
            updateMixedLayerKT(g, st, fp, theta, SEASON_SECONDS);
            double kth = 0.0;
            for (int q = 0; q < st.mixedLayerDepth.length; q++)
                kth = Math.max(kth, Math.abs(st.mixedLayerDepth[q] - hBeforeKt[q]));
            P28_LAST_SC_KTH = kth;
        }
        return new double[]{rT, rS};
    }

    /** Unblocked annual replay: sample pre-ice T and the actual substep flux budget. */
    public static final class HeatTrace {
        public final int column;
        public final double[][] kt=new double[4][];
        // Per wet column: deep latent, new ice energy, actual sea heat, surface latent, new ice energy, imposed surface flux, surface qLat.
        public final double[][][] freeze=new double[4][][];
        public final double[][][] stage=new double[4][][];
        public final double[][][] cat=new double[4][IceThicknessDistribution.NCAT][];
        public final double[][][] abl=new double[4][traceSteps()][];
        public final double[][][] meltLoss=new double[4][traceSteps()][];
        public final double[][][][] phase=new double[4][traceSteps()][IceThicknessDistribution.NCAT][];
        double[] currentPhase;
        int step;
        public final int[] outer=new int[4];
        public final double[] change=new double[4];
        // Explicit diagnostic counterfactual only. Never used by Newton or annual acceptance.
        public HeatTrace reference;
        public int replaceSeason=-1, replace;
        public int phaseHold, heldSteps;
        public final double[][] formation=new double[4][4]; // interior latent, ice dE, surface latent, ice dE
        public final double[][] t=new double[4][], prev=new double[4][], heat=new double[4][];
        public HeatTrace(int column) { this.column=column; }
    }
    /** Exercise the production Stage B operator with prescribed fixed-row forcing. */
    public static void probePhaseDelivery(OceanState st, SeaSurfaceForcing f, double dt,
                                          double[] latent, boolean[] fixed, double[] deep) {
        advanceIceSeason(st.grid, st, f, 0, dt, latent, latent, fixed, null, deep);
    }

    // Integrate extractable sensible heat over wet mixed-layer overlaps only.
    // A nonzero share spends the same fraction of each layer’s available heat.
    private static double lateralHeat(OceanState st, int js, double share) {
        OceanGrid g = st.grid;
        double depth = Math.max(g.dz[0], st.mixedLayerDepth[js]);
        double total = 0.0;
        for (int k = 0; k < g.wetLayers[js] && depth > 0; k++) {
            int q = js + k * g.nx * g.ny;
            double warm = Math.max(0.0, st.t[q] - FreezingPoint.kelvin(st.s[q]));
            double dz = Math.min(depth, g.dz[k]);
            total += warm * dz * RHO0 * CP_SEA;
            if (share > 0) st.t[q] -= warm * (dz / g.dz[k]) * share;
            depth -= dz;
        }
        return total;
    }

    /** Proportional area loss removes the same fraction of total signed enthalpy. */
    public static double lateralRetreat(OceanState st, int js, double flux, double dt) {
        if (!(flux > 0)) return 0;
        double area = st.itd.totalArea(js);
        if (area <= IceThicknessDistribution.EPS) return 0;
        double heat = 0;
        for (int c = 0; c < IceThicknessDistribution.NCAT; c++)
            heat += st.itd.thermoState(c, js).totalInternalEnergyJm2();
        double limit = heat < 0 ? area * Math.min(1.0, lateralHeat(st, js, 0) / -heat) : area;
        return st.fsd.lateralMelt(js, flux, dt, limit);
    }

    private static boolean basalBudget(OceanState st) {
        return PHASE2 && st.itd.initialized && st.itd.hasThermoState();
    }

    private static double meltFromWarmLayers(OceanState st, int js, double window) {
        double before = st.itd.totalVolume(js);
        if (!(before > 0)) return 0;
        double available = lateralHeat(st, js, 0);
        if (!(available > 0)) return 0;
        exchangeMelt(st, js, available, window, true);
        return before - st.itd.totalVolume(js);
    }

    /** Only sea ice and retained liquid enter Stage C. Snow is projected next season. */
    public static double exchangeLateralMelt(OceanState st, int js, double loss, double window) {
        return exchangeMelt(st, js, loss, window, false);
    }

    private static double exchangeMelt(OceanState st, int js, double loss, double window, boolean basal) {
        IceThicknessDistribution ice = st.itd;
        if (!ice.hasThermoState() || !Double.isFinite(window) || window <= 0.0
                || !Double.isFinite(loss) || loss < 0.0) throw new IllegalArgumentException("lateral melt");
        double water = 0, salt = 0, heat = 0, snow = 0;
        for (int c = 0; c < IceThicknessDistribution.NCAT; c++) {
            BulkIceState b = ice.thermoState(c, js);
            water += b.totalFreshWaterKgM2();
            salt += b.totalIceSaltKgM2();
            heat += b.totalInternalEnergyJm2();
            snow += b.snowVolumeM;
        }
        double meltedSnow = 0;
        if (basal) meltedSnow = ice.meltBasal(st, js, loss);
        else ice.applyLateralLoss(js, loss);
        ice.syncCell(st, js);
        double remainingWater = 0, remainingSalt = 0, remainingHeat = 0, remainingSnow = 0;
        for (int c = 0; c < IceThicknessDistribution.NCAT; c++) {
            BulkIceState b = ice.thermoState(c, js);
            remainingWater += b.totalFreshWaterKgM2();
            remainingSalt += b.totalIceSaltKgM2();
            remainingHeat += b.totalInternalEnergyJm2();
            remainingSnow += b.snowVolumeM;
        }
        // Snow has already left the atmosphere. Carry it once as a seasonal mean,
        // not a sum of substep rates. Melting consumes heat now, not at projection.
        double snowKg = basal ? meltedSnow : OceanConstants.RHO_SNOW * (snow - remainingSnow);
        st.snowMeltFlux[js] += snowKg / window;
        water -= remainingWater + snowKg;
        addBulkIceExchange(st, js, water, salt - remainingSalt, window);
        double energy = heat - remainingHeat;
        if (energy < 0) {
            double available = lateralHeat(st, js, 0);
            if (-energy > available + Math.ulp(heat) * (2 * IceThicknessDistribution.NCAT + 2))
                throw new IllegalStateException("lateral demand exceeds available heat");
            if (available > 0) lateralHeat(st, js, Math.min(1.0, -energy / available));
            recordMeltHeat(st, js, window, energy);
        } else if (energy > 0) {
            depositMeltCarry(st.grid, st, js, new IceThicknessDistribution.MeltCarry(), window, energy);
        }
        return water;
    }

    // Snow returning as liquid draws its negative enthalpy from the ocean; stored
    // liquid transfers only its existing enthalpy. Do not charge solid latent heat twice.
    public static void depositMeltCarry(OceanGrid g,OceanState st,int js,IceThicknessDistribution.MeltCarry out,double dt) {
        depositMeltCarry(g,st,js,out,dt,out.enthalpyJ);
    }
    public static void depositMeltCarry(OceanGrid g,OceanState st,int js,IceThicknessDistribution.MeltCarry out,double dt,double energy) {
        if (!(dt>0) || !Double.isFinite(out.waterKg()+energy)) throw new IllegalArgumentException("carry budget");
        addMixedLayerHeat(g, st, js, energy);
        addBulkIceExchange(st,js,out.waterKg(),0,dt);
        recordMeltHeat(st, js, dt, energy);
    }

    private static void addMixedLayerHeat(OceanGrid g, OceanState st, int js, double energy) {
        int i=js%g.nx,j=js/g.nx;
        double h=Math.max(g.dz[0],Math.min(st.mixedLayerDepth[js],g.columnDepthM(i,j)));
        double dT=energy/(RHO0*CP_SEA*h);
        double top=0;
        for (int k=0;k<Math.min(g.nz,g.wetLayers[g.idx(i,j)]);k++) {
            double overlap=Math.max(0,Math.min(g.dz[k],h-top));
            if (overlap>0) st.t[st.idx(i,j,k)]+=dT*(overlap/g.dz[k]);
            top+=g.dz[k];
        }
    }

    // Time-stepping only. P28 already includes its own bottom flux in the T equation.
    static void settleBottomHeat(OceanState st, int js, double heat, double window) {
        if (!Double.isFinite(heat) || !(window > 0)) throw new IllegalArgumentException("bottom heat");
        if (heat == 0) return;
        if (heat > 0) {
            addMixedLayerHeat(st.grid, st, js, heat);
            return;
        }
        double available = lateralHeat(st, js, 0);
        if (available > 0) lateralHeat(st, js, Math.min(1.0, -heat / available));
        double deficit = -heat - available;
        if (deficit > 0) {
            // No sensible heat left: freezing pays the remainder, not a second temperature source.
            double mass = deficit / -BulkIceThermo.iceSpecificEnthalpyJkg(0, OceanConstants.T_FREEZE);
            addRawIceVolume(st.itd, js, mass / OceanConstants.RHO_ICE);
            addBulkIceExchange(st, js, -mass, 0, window);
        }
    }


    private static void recordMeltHeat(OceanState st, int js, double dt, double energy) {
        OceanGrid g = st.grid;
        int j = js / g.nx;
        st.bulkIceEnthalpyFlux[js]+=energy/dt;
        if (P28EnergyLedger.ON) {
            double heat=energy*g.cellAreaM2(j);
            P28EnergyLedger.addOceanFreshwaterHeat(heat);
            P28EnergyLedger.T_SRC_J+=heat; P28EnergyLedger.T_STORAGE_FREE_J+=heat;
        }
    }

    private static final ThreadLocal<Integer> THIRD_STEPS=new ThreadLocal<>();
    private static final ThreadLocal<Integer> THIRD_ABL_STRIDE=new ThreadLocal<>();
    private static int traceSteps() { return THIRD_STEPS.get()==null ? 30 : THIRD_STEPS.get(); }
    public static void probeThirdSteps(int steps) {
        probeThirdSteps(steps,steps);
    }
    public static void probeThirdSteps(int steps,int ablCalls) {
        if (steps==0 && ablCalls==0) { THIRD_STEPS.remove(); THIRD_ABL_STRIDE.remove(); return; }
        if (ablCalls<=0 || steps%ablCalls!=0 || P28EnergyLedger.ON && ablCalls!=steps)
            throw new IllegalArgumentException("ABL cadence requires integer groups without energy ledger");
        if (steps<30 || steps>480 || P28_HBRANCH_RECORD || P28_HBRANCH_REPLAY)
            throw new IllegalArgumentException("invalid third-season refinement");
        THIRD_STEPS.set(steps);
        THIRD_ABL_STRIDE.set(steps/ablCalls);
    }
    private static final ThreadLocal<HeatTrace> HEAT_TRACE=new ThreadLocal<>();
    static HeatTrace currentHeatTrace() { return HEAT_TRACE.get(); }
    public static void traceHeat(HeatTrace h) {
        if (h==null) HEAT_TRACE.remove(); else HEAT_TRACE.set(h);
    }

    /** Stage C observations; optional single-season depth counterfactual, explicit probe only. */
    public static final class SaltTrace {
        public int useGeneratedDepthAt=-1;
        public final double[][][] waterParts=new double[4][][]; // frazil, surface, thermodynamics, lateral, transport
        public final double[][] preTransport=new double[4][];
        public final double[][] input, depth, before, raw, corrected, source;
        public final double[] lastChange=new double[4];
        public final int[] iterations=new int[4];
        public SaltTrace() {
            input=new double[4][]; depth=new double[4][]; before=new double[4][];
            raw=new double[4][]; corrected=new double[4][]; source=new double[4][];
        }
    }
    private static final ThreadLocal<SaltTrace> SALT_TRACE=new ThreadLocal<>();
    public static void traceSalt(SaltTrace t) {
        if (t==null) SALT_TRACE.remove(); else SALT_TRACE.set(t);
    }

    /**
     * P28 Stage C：带季节储存的隐式盐度步（供稳态核/自洽闭环复用）。
     * sStart 是季节初 S（储存项参考），st.s 作为初值/Krylov 初猜；不调用方持有的 sStart 可变性。
     */
    private static double solveSteadySalinitySeason(OceanGrid g, OceanState st, SeaSurfaceForcing fp,
                                                    double theta, int maxIter, double[] sStart) {
        int nx = g.nx, ny = g.ny;
        double rS = 0.0;
        double[] sSrc = new double[nx * ny * g.nz];
        double[] sOld = st.s.clone();
        P28_LAST_S_AB_MAX = 0.0; P28_LAST_S_AB_RMS = 0.0; P28_LAST_S_AB_MEAN = 0.0;
        double[] sRefForAB = null;
        if (P28_S_AB_ON) {
            double[] packed = AnnualMap.pack(st);
            OceanState ref = new OceanState(g);
            AnnualMap.unpack(packed, ref);
            System.arraycopy(st.iceReturnWater, 0, ref.iceReturnWater, 0, st.iceReturnWater.length);
            System.arraycopy(st.iceFreshFlux, 0, ref.iceFreshFlux, 0, st.iceFreshFlux.length);
            System.arraycopy(st.iceReturnFreshWater, 0, ref.iceReturnFreshWater, 0, st.iceReturnFreshWater.length);
            System.arraycopy(st.snowToIceSeason, 0, ref.snowToIceSeason, 0, st.snowToIceSeason.length);
            PrognosticSalinity.run(g, ref, fp, theta, SEASON_SECONDS, AdvectionDiffusionSolver.SUBSTEPS);
            sRefForAB = ref.s;
        }
        P28_LAST_S_SKIPPED = false;
        P28_LAST_S_SOURCE_NET = 0.0;
        P28_LAST_S_SOURCE_ABS = 0.0;
        for (int sIt = 0; sIt < 8; sIt++) {
            fillSteadySalinitySources(g, st, sSrc);
            IceObserver observer = iceObserver();
            if (observer != null) observer.saltSource(st, sIt, SEASON_SECONDS);
            double net = 0.0, abs = 0.0;
            for (int j = 1; j < ny - 1; j++)
                for (int i = 0; i < nx; i++) {
                    if (!g.isWet(i, j)) continue;
                    double ar = g.cellAreaM2(j);
                    for (int k = 0; k < Math.min(g.nz, g.wetLayers[g.idx(i, j)]); k++) {
                        double v = sSrc[st.idx(i, j, k)] * g.dz[k] * ar;
                        net += v; abs += Math.abs(v);
                    }
                }
            P28_LAST_S_SOURCE_NET = net;
            P28_LAST_S_SOURCE_ABS = abs;
            rS = BiCGSTABT.solveSeasonalSFlux(g, st, sStart, sSrc, SEASON_SECONDS, maxIter, 1.0e-12);
            double dS = 0.0;
            for (int q = 0; q < st.s.length; q++) dS = Math.max(dS, Math.abs(st.s[q] - sOld[q]));
            System.arraycopy(st.s, 0, sOld, 0, st.s.length);
            P28_CTX_TITER = sIt;
            SaltTrace trace=P28_EXPLICIT_T_ON ? SALT_TRACE.get() : null;
            if (trace!=null) {
                int slot=P28_SEASONBLOCK_SEASON;
                trace.lastChange[slot]=dS; trace.iterations[slot]=sIt+1; trace.source[slot]=sSrc.clone();
            }
            if (branchTape(BT_S_LOOP_BREAK, dS < 1.0e-7)) break;
        }
        if (sRefForAB != null) {
            double mx = 0.0, sAbs = 0.0, sDiff = 0.0, s2 = 0.0, vol = 0.0;
            for (int j = 1; j < ny - 1; j++) {
                double ar = g.cellAreaM2(j);
                for (int i = 0; i < nx; i++) {
                    if (!g.isWet(i, j)) continue;
                    int wl = Math.min(g.nz, g.wetLayers[g.idx(i, j)]);
                    for (int k = 0; k < wl; k++) {
                        int q = st.idx(i, j, k);
                        double d = st.s[q] - sRefForAB[q];
                        mx = Math.max(mx, Math.abs(d));
                        double dv = ar * g.dz[k];
                        sAbs += Math.abs(d) * dv;
                        sDiff += d * dv;
                        s2 += d * d * dv;
                        vol += dv;
                    }
                }
            }
            P28_LAST_S_AB_MAX = mx;
            P28_LAST_S_AB_MEAN = vol > 0.0 ? sDiff / vol : 0.0;
            P28_LAST_S_AB_RMS = vol > 0.0 ? Math.sqrt(s2 / vol) : 0.0;
        }
        // 生产 PrognosticSalinity 在盐度步末消费并清零 iceReturnWater；P28 同样处理。
        for (int j = 1; j < ny - 1; j++)
            for (int i = 0; i < nx; i++)
                if (g.isWet(i, j)) {
                    st.iceReturnWater[j * nx + i] = 0.0;
                    st.iceReturnFreshWater[j * nx + i] = 0.0;
                }
        return rS;
    }

    /**
     * ★★ P28 Stage B（第一版）：一季的冰热力学（不含输运/雪累积/侧向融化）。
     *
     * <p>对每列每日步：
     * <ul>
     *   <li>Q_lat = Q_extra − (1−a)·Q_ow(Tf)（W/m²，正=结冰/冰生长）；</li>
     *   <li>Q_lat>0：加冰体积（先 frazil 面积律，满盖后加厚）；Q_lat<0：融冰；</li>
     *   <li>再调用现有 {@code thermoStep} 处理冰面/大气热力（含融池/雪）；</li>
     *   <li>最后同步 bulk 冰量；整季结束后写 {@code iceSaltFlux}（kg/m²/s）。</li>
     * </ul>
     */
    private static void accumulateDiagOpenTurb(OceanGrid g, OceanState st, SeaSurfaceForcing f,
                                               double theta, int i, int j, int js, double dtSub) {
        if (!P28EnergyLedger.ON) return;
        int xw = (int) Math.round(g.xOf(i));
        int zw = (int) Math.round(g.zOf(j));
        double aTot = Math.max(0.0, Math.min(1.0, st.itd.totalArea(js)));
        double ts0 = st.t[st.idx(i, j, 0)];
        double[] cc = f.surfaceFluxComponents(xw, zw, theta, ts0, 0.0, 0.0, 0.0, 0.0);
        if (cc != null) {
            P28EnergyLedger.addDiagOpenTurbSubstep(-(cc[2] + cc[3]) * (1.0 - aTot)
                    * g.cellAreaM2(j) * dtSub);
        }
    }

    /** Read-only seasonal energy ledger. Do not accumulate trial fluxes as accepted heat. */
    public static final class SurfaceAudit {
        private double[] startT, startS;
        private double initialHeat, initialSalt, initialWater, initialCarry;
        double explicitClampJ, implicitRejectedClampJ;
        double firstClampJ;
        private double initialColdJ, coldSurfaceJ, maxColdK;
        private int coldCells;
        private void initialDeficit(OceanState st) {
            OceanGrid g = st.grid;
            initialColdJ = coldSurfaceJ = firstClampJ = maxColdK = 0; coldCells = 0;
            for (int j=1; j<g.ny-1; j++) for (int i=0; i<g.nx; i++) {
                for (int k=0; k<g.wetLayers[g.idx(i,j)]; k++) {
                    int q=st.idx(i,j,k);
                    double deficit=FreezingPoint.kelvin(st.s[q])-st.t[q];
                    if (!(deficit>0)) continue;
                    double heat=deficit*RHO0*CP_SEA*g.cellAreaM2(j)*g.dz[k];
                    if (k==0) coldSurfaceJ+=heat; else initialColdJ+=heat;
                    maxColdK=Math.max(maxColdK,deficit); coldCells++;
                }
            }
        }
        private double deliveryWater, deliverySalt, snowMass, snowHeat, frozen, virtualFreeze, saltTerms, clip, removed;
        private int sequence, saltCalls, restores, failedVertical;

        private double[] iceStores(OceanState st) {
            double water = 0, salt = 0, heat = 0, carry = 0;
            OceanGrid g = st.grid;
            for (int j=1; j<g.ny-1; j++) for (int i=0; i<g.nx; i++) if (g.isWet(i,j)) {
                int js = g.idx(i,j);
                double area = g.cellAreaM2(j);
                carry += area * (st.iceFreshFlux[js] + st.snowMeltFlux[js]) * SEASON_SECONDS;
                if (!st.itd.hasThermoState()) continue;
                for (int c=0; c<IceThicknessDistribution.NCAT; c++) {
                    BulkIceState b = st.itd.thermoState(c,js);
                    water += area * b.totalFreshWaterKgM2();
                    salt += area * b.totalIceSaltKgM2();
                    heat += area * b.totalInternalEnergyJm2();
                }
            }
            return new double[]{water,salt,heat,carry};
        }
        void beginSeason(OceanState st) {
            reset(); sequence++;
            explicitClampJ = implicitRejectedClampJ = 0;
            initialDeficit(st);
            startT = st.t.clone(); startS = st.s.clone();
            double[] ice = iceStores(st);
            initialWater = ice[0]; initialSalt = ice[1]; initialHeat = ice[2]; initialCarry = ice[3];
            deliveryWater = deliverySalt = snowMass = snowHeat = frozen = virtualFreeze = saltTerms = clip = removed = 0;
            saltCalls = restores = failedVertical = 0;
        }
        void beforeSalt(OceanState st) {
            OceanGrid g = st.grid;
            for (int j=1; j<g.ny-1; j++) for (int i=0; i<g.nx; i++) if (g.isWet(i,j)) {
                int js = g.idx(i,j);
                double weight = SEASON_SECONDS * g.cellAreaM2(j);
                deliveryWater += st.bulkIceWaterFlux[js] * weight;
                deliverySalt += st.bulkIceSaltFlux[js] * weight;
            }
        }
        void afterSalt() {
            double scale = RHO0 * 1e-3;
            saltTerms += scale * (PrognosticSalinity.LAST_D_ADV + PrognosticSalinity.LAST_D_DIFF
                    + PrognosticSalinity.LAST_D_SURF + PrognosticSalinity.LAST_D_REDI + PrognosticSalinity.LAST_D_CLIP);
            clip += scale * PrognosticSalinity.LAST_D_CLIP;
            restores += PrognosticSalinity.LAST_NONFINITE_RESTORES;
            failedVertical += PrognosticSalinity.LAST_VERTICAL_FAILURES;
            saltCalls++;
        }
        void freezing(double mass, double salinity, double area) {
            frozen += mass * area; virtualFreeze += mass * salinity * 1e-3 * area;
        }
        void inventory(OceanState st, int year, int season, double dt) {
            OceanGrid g = st.grid;
            double area = 0, oceanHeat = 0, oceanSalt = 0;
            for (int j=1; j<g.ny-1; j++) for (int i=0; i<g.nx; i++) if (g.isWet(i,j)) {
                double ar = g.cellAreaM2(j); area += ar;
                for (int k=0; k<g.wetLayers[g.idx(i,j)]; k++) {
                    int q = st.idx(i,j,k); double mass = ar * g.dz[k] * RHO0;
                    oceanHeat += mass * CP_SEA * (st.t[q] - startT[q]);
                    oceanSalt += mass * 1e-3 * (st.s[q] - startS[q]);
                }
            }
            double[] ice = iceStores(st);
            double dWater = ice[0]-initialWater, dSalt = ice[1]-initialSalt, dHeat = ice[2]-initialHeat;
            double iceWaterGap = dWater + deliveryWater + ice[3] - snowMass - frozen;
            double input = delivered + deepSw + iceSw - iceLw - iceSensible - iceLatent + snowHeat;
            double heatGap = (oceanHeat + dHeat - input) / (area * dt);
            System.out.printf(java.util.Locale.ROOT, "P2_COLD seq=%d cells=%d maxK=%g initialDeepWm2=%g initialTopWm2=%g firstWm2=%g laterWm2=%g%n",
                    sequence,coldCells,maxColdK,initialColdJ/(area*dt),coldSurfaceJ/(area*dt),
                    firstClampJ/(area*dt),(explicitClampJ-firstClampJ)/(area*dt));
            System.out.printf(java.util.Locale.ROOT, "P2_CLAMP seq=%d appliedWm2=%g notAppliedWm2=%g afterAppliedWm2=%g%n",
                    sequence, explicitClampJ/(area*dt), implicitRejectedClampJ/(area*dt), heatGap-explicitClampJ/(area*dt));
            double saltGap = (oceanSalt - saltTerms - virtualFreeze) / area;
            double vaporGap = AtmosWater.DELTA_W_KG + AtmosWater.SEA_P_KG - AtmosWater.SEA_E_KG
                    + AtmosWater.LAND_P_KG - AtmosWater.CONVERGENCE_KG;
            if (!Double.isFinite(heatGap + saltGap + iceWaterGap + dSalt + deliverySalt + vaporGap + removed))
                throw new IllegalStateException("non-finite P2 seasonal inventory");
            System.out.printf(java.util.Locale.ROOT,
                    "P2_JOINT seq=%d year=%d season=%d wetM2=%g oceanWm2=%g iceWm2=%g inputWm2=%g unattributedWm2=%g saltCalls=%d oceanSalt=%g iceSalt=%g iceSaltGap=%g saltTerms=%g clip=%g postVirtual=%g otherSalt=%g restores=%d verticalFailures=%d%n",
                    sequence,year,season,area,oceanHeat/(area*dt),dHeat/(area*dt),input/(area*dt),heatGap,
                    saltCalls,oceanSalt/area,dSalt/area,(dSalt+deliverySalt)/area,saltTerms/area,clip/area,
                    virtualFreeze/area,saltGap,restores,failedVertical);
            System.out.printf(java.util.Locale.ROOT,
                    "P2_WATER seq=%d dIceWater=%g bulkToSea=%g snowOnIce=%g postFrozen=%g carryIn=%g carryOut=%g iceWaterGap=%g landOut=%g vaporGap=%g meanRemoved=%g%n",
                    sequence,dWater/area,deliveryWater/area,snowMass/area,frozen/area,initialCarry/area,ice[3]/area,
                    iceWaterGap/area,AtmosWater.LAND_P_KG/area,vaporGap/area,removed/area);
        }
        public double sw, lw, sensible, latent, delivered, openSecondsArea, snow, iceSecondsArea;
        private double topSw, deepSw, availableDeep, iceSw, iceLw, iceSensible, iceLatent, iceWeight;
        private int iceCalls, fallback;
        public int samples;
        private double[] components;
        public void capture(double[] value) { components = value; }
        public void reset() {
            sw = lw = sensible = latent = delivered = openSecondsArea = snow = iceSecondsArea = 0;
            topSw = deepSw = availableDeep = iceSw = iceLw = iceSensible = iceLatent = iceWeight = 0;
            iceCalls = fallback = 0;
            samples = 0; components = null;
        }
        void acceptedIce(double[] value, double weight, boolean transientStep) {
            if (value == null || value.length < 4) throw new IllegalStateException("missing ice components");
            iceSw += weight * value[0]; iceLw += weight * value[1];
            iceSensible += weight * value[2]; iceLatent += weight * value[3];
            iceWeight += weight; iceCalls++;
            if (!transientStep) fallback++;
        }
        private void deepSource(OceanGrid g, OceanState st, double[] src, double dt) {
            for (int j=1; j<g.ny-1; j++) for (int i=0; i<g.nx; i++) {
                double weight = dt * g.cellAreaM2(j) * RHO0 * CP_SEA;
                for (int k=1; k<g.wetLayers[g.idx(i,j)]; k++)
                    deepSw += src[st.idx(i,j,k)] * g.dz[k] * weight;
            }
        }
        private void open(OceanGrid grid, int i, int j, double areaTime, double open, double flux, double snowFlux) {
            if (components == null) throw new IllegalStateException("missing production open-water components");
            double weight = areaTime * open;
            topSw += weight * qswLayer(components[0],grid.dz,0);
            for (int k=1; k<grid.wetLayers[grid.idx(i,j)]; k++)
                availableDeep += weight * qswLayer(components[0],grid.dz,k);
            sw += weight * components[0]; lw += weight * components[1];
            sensible += weight * components[2]; latent += weight * components[3];
            delivered += areaTime * flux; snow += areaTime * snowFlux;
            openSecondsArea += weight; iceSecondsArea += areaTime * (1 - open);
            samples++; components = null;
        }
        public void report(OceanGrid grid, int year, int season, double dt) {
            double area = 0;
            for (int j=1; j<grid.ny-1; j++) for (int i=0; i<grid.nx; i++)
                if (grid.isWet(i,j)) area += grid.cellAreaM2(j);
            double unit = 1 / (area * dt);
            double lv = com.EyeOfHarmonyBuffer.sim.atmos.Radiation.LV;
            System.out.printf(java.util.Locale.ROOT,
                    "P2_SURFACE year=%d season=%d samples=%d coverage=%g ice=%g sw=%g lw=%g sensible=%g latent=%g vapor=%g reference=%g snow=%g deliveredTop=%g%n",
                    year,season,samples,(openSecondsArea+iceSecondsArea)*unit,iceSecondsArea*unit,
                    sw*unit,lw*unit,sensible*unit,latent*unit,AtmosWater.SEA_E_KG*lv*unit,
                    AtmosWater.SEA_E_REFERENCE_KG*lv*unit,snow*unit,delivered*unit);
            double topGap = delivered - (topSw - lw - sensible - latent + snow);
            double transmitted = sw - topSw - availableDeep;
            if (!Double.isFinite(topGap + deepSw + transmitted + iceSw + iceLw + iceSensible + iceLatent))
                throw new IllegalStateException("invalid heat components");
            System.out.printf(java.util.Locale.ROOT,
                    "P2_ENERGY topSW=%g topGap=%g deepSource=%g deepAtSteps=%g timingGap=%g belowBed=%g iceSW=%g iceLW=%g iceH=%g iceLE=%g iceAreaTime=%g iceCalls=%d fallback=%d%n",
                    topSw*unit,topGap*unit,deepSw*unit,availableDeep*unit,(deepSw-availableDeep)*unit,
                    transmitted*unit,iceSw*unit,iceLw*unit,iceSensible*unit,iceLatent*unit,iceWeight*unit,iceCalls,fallback);
        }
    }
    private static final ThreadLocal<SurfaceAudit> SURFACE_AUDIT = new ThreadLocal<>();
    public static SurfaceAudit surfaceAudit() { return SURFACE_AUDIT.get(); }
    public static void observeSurface(SurfaceAudit audit) {
        if (audit == null) SURFACE_AUDIT.remove(); else SURFACE_AUDIT.set(audit);
    }

    /** Read-only Stage B/C observations. No extra flux evaluations. */
    public interface IceObserver {
        // 0: before ice; 1: raw salt solve; 2: after numerical normalization.
        default void saltStage(OceanState st, int stage, double theta, int outer) {}
        default void beforeFreshwater(OceanState st) {}
        default void freshwater(OceanState st, double[] raw, double[][] snow, double mean) {}
        default void saltSource(OceanState st, int iteration, double dt) {}
        void begin(OceanState st);
        void latent(int js, double heat);
        void snowfall(int js, double mass, double temperature);
        void surface(int js, double areaTime, double air, double bottom, boolean transientStep);
        void finish(OceanState st, double dt, double theta, boolean transported);
    }
    private static final ThreadLocal<IceObserver> ICE_OBSERVER = new ThreadLocal<>();
    public static void observeIce(IceObserver observer) {
        if (observer == null) ICE_OBSERVER.remove(); else ICE_OBSERVER.set(observer);
    }
    static IceObserver iceObserver() { return ICE_OBSERVER.get(); }

    static void advanceIceSeason(OceanGrid g, OceanState st, SeaSurfaceForcing f, double theta,
                                 double seasonSeconds, double[] qExtraWm2, double[] qLatWm2,
                                 boolean[] iceMask,
                                 double[] iceMeltUsedWm2,
                                 double[] interiorFrazilM) {
        advanceIceSeason(g, st, f, theta, seasonSeconds, qExtraWm2, qLatWm2, iceMask,
                iceMeltUsedWm2, interiorFrazilM, null);
    }

    private static void advanceIceSeason(OceanGrid g, OceanState st, SeaSurfaceForcing f, double theta,
                                         double seasonSeconds, double[] qExtraWm2, double[] qLatWm2,
                                         boolean[] iceMask, double[] iceMeltUsedWm2,
                                         double[] interiorFrazilM, SnowPartition snowfall) {
        int nx = g.nx, ny = g.ny;
        SaltTrace audit=P28_EXPLICIT_T_ON ? SALT_TRACE.get() : null;
        HeatTrace ht=HEAT_TRACE.get();
        double[][] parts=null;
        if (audit!=null) audit.waterParts[P28_SEASONBLOCK_SEASON]=parts=new double[5][nx*ny];
        P28_CTX_TITER = 0;
        if (Boolean.getBoolean("eoh.p28.trace")
                && (P28_HBRANCH_RECORD || P28_HBRANCH_REPLAY)) {
            double tSum = 0, sSum = 0, iceV = 0, mwV = 0;
            for (int j = 1; j < ny - 1; j++)
                for (int i = 0; i < nx; i++) {
                    if (!g.isWet(i, j)) continue;
                    int js = j * nx + i;
                    for (int k = 0; k < g.nz; k++) {
                        tSum += st.t[st.idx(i, j, k)];
                        sSum += st.s[st.idx(i, j, k)];
                    }
                    iceV += st.itd.totalVolume(js);
                    if (st.itd.hasThermoState())
                        for (int c = 0; c < 5; c++) mwV += st.itd.thermo[c * (nx * ny) + js].meltWaterVolumeM;
                }
            System.out.println(String.format(java.util.Locale.ROOT,
                    "P28TRACEPRE %s s=%d Tsum=%.12e Ssum=%.12e ice=%.12e mw=%.12e",
                    P28_HBRANCH_REPLAY ? "R" : "B", P28_CTX_SEASON, tSum, sSum, iceV, mwV));
            int trLenP = 4 * 31 * nx * ny;
            if (P28_HBRANCH_RECORD && (P28_TR_ICE == null || P28_TR_N < trLenP)) {
                P28_TR_N = trLenP;
                P28_TR_ICE = new double[trLenP]; P28_TR_SNOW = new double[trLenP];
                P28_TR_MW = new double[trLenP]; P28_TR_E = new double[trLenP];
            }
            int trLenTS = 4 * nx * ny * g.nz;
            if (P28_HBRANCH_RECORD && (P28_TR_T == null || P28_TR_T.length < trLenTS)) {
                P28_TR_T = new double[trLenTS]; P28_TR_S = new double[trLenTS];
            }
            double maxDT = 0, maxDS = 0; int wiT = -1, wiS = -1;
            for (int j = 1; j < ny - 1; j++)
                for (int i = 0; i < nx; i++) {
                    if (!g.isWet(i, j)) continue;
                    int js = j * nx + i;
                    for (int k = 0; k < g.nz; k++) {
                        int qi = P28_CTX_SEASON * nx * ny * g.nz + st.idx(i, j, k);
                        if (P28_HBRANCH_RECORD && qi < trLenTS) {
                            P28_TR_T[qi] = st.t[st.idx(i, j, k)];
                            P28_TR_S[qi] = st.s[st.idx(i, j, k)];
                        } else if (qi < trLenTS) {
                            double dtv = Math.abs(st.t[st.idx(i, j, k)] - P28_TR_T[qi]);
                            double dsv = Math.abs(st.s[st.idx(i, j, k)] - P28_TR_S[qi]);
                            if (dtv > maxDT) { maxDT = dtv; wiT = qi; }
                            if (dsv > maxDS) { maxDS = dsv; wiS = qi; }
                        }
                    }
                    double mwc = 0, ec = 0;
                    if (st.itd.hasThermoState()) {
                        ec = st.itd.thermoTotalIceEnergyJm2(js);
                        for (int c = 0; c < 5; c++)
                            mwc += st.itd.thermo[c * (nx * ny) + js].meltWaterVolumeM;
                    }
                    int ti = (P28_CTX_SEASON * 31 + 30) * nx * ny + js;
                    if (P28_HBRANCH_RECORD) {
                        if (ti < P28_TR_N) {
                            P28_TR_ICE[ti] = st.itd.totalVolume(js);
                            P28_TR_SNOW[ti] = st.itd.totalSnow(js);
                            P28_TR_MW[ti] = mwc;
                            P28_TR_E[ti] = ec;
                        }
                    } else if (ti < P28_TR_N) {
                        double di = st.itd.totalVolume(js) - P28_TR_ICE[ti];
                        double ds = st.itd.totalSnow(js) - P28_TR_SNOW[ti];
                        double dm = mwc - P28_TR_MW[ti];
                        double de = ec - P28_TR_E[ti];
                        if (Math.abs(di) > 1.0e-8 || Math.abs(ds) > 1.0e-8
                                || Math.abs(dm) > 1.0e-8 || Math.abs(de) > 1.0e1) {
                            System.out.println(String.format(java.util.Locale.ROOT,
                                    "P28TRACEPRECELL s=%d js=%d dIce=%.6e dSnow=%.6e dMw=%.6e dE=%.6e",
                                    P28_CTX_SEASON, js, di, ds, dm, de));
                        }
                    }
                }
            if (!P28_HBRANCH_RECORD)
                System.out.println(String.format(java.util.Locale.ROOT,
                        "P28TRACEPREMAX s=%d maxDT=%.6e idx=%d maxDS=%.6e idx=%d",
                        P28_CTX_SEASON, maxDT, wiT, maxDS, wiS));
        }
        if (!st.itd.initialized) st.itd.initFromState(st);
        else st.itd.syncToState(st);
        if (BULK_ICE_THERMO_STEP_ON && !st.itd.hasThermoState()) {
            st.itd.initializeThermoState(
                    BulkIceThermo.brineFreezingKelvin(OceanConstants.S_ICE_BULK),
                    BulkIceThermo.T_ZERO_C);
        }
        if (!st.fsd.initialized) st.fsd.initFromState(st);
        // 新冰-海通量账是“本季”量：季初清零，季末由新算子填充；避免跨季累加。
        java.util.Arrays.fill(st.bulkIceWaterFlux, 0.0);
        java.util.Arrays.fill(st.bulkIceSaltFlux, 0.0);
        java.util.Arrays.fill(st.bulkIceEnthalpyFlux, 0.0);
        // 与 solveFluxBoundary 入口一致：逐格暂存冰面温度/底热通量每季归位，保证纯函数性。
        LAST_ICE_SURFACE_TEMP = Double.NaN;
        LAST_ICE_BASE_FLUX = 0.0;
        st.itd.resetActualOceanFlux(nx * ny);
        double[] iceStart = new double[nx * ny];
        double[] snowStart = new double[nx * ny];
        double[] freshStart = new double[nx * ny];
        for (int j = 1; j < ny - 1; j++)
            for (int i = 0; i < nx; i++)
                if (g.isWet(i, j)) {
                    int js = j * nx + i;
                    iceStart[js] = st.iceThickness[js];
                    snowStart[js] = st.snowThickness[js];
                    freshStart[js] = st.iceFreshThickness[js];
                    st.snowToIceSeason[js] = 0.0;
                }
        double snowIceKg0 = LAST_SNOW_ICE_KG;
        // ★★ P28 全深度冻结：T 稳态求解内部过冷释放的潜热折算成 frazil 体积，
        //   在 iceStart 之后加入 ITD，使其进入本季 iceSaltFlux/输运/融化记账。
        P28_LAST_INTERIOR_FRAZIL_VOL = 0.0;
        IceObserver observer = iceObserver();
        if (observer != null) observer.begin(st);
        double newIceHeat = st.itd.hasThermoState()
                ? -BulkIceThermo.iceSpecificEnthalpyJkg(0, OceanConstants.T_FREEZE) : OceanConstants.L_FUSION;
        if (interiorFrazilM != null) {
            for (int j = 1; j < ny - 1; j++)
                for (int i = 0; i < nx; i++) {
                    if (!g.isWet(i, j)) continue;
                    int js = j * nx + i;
                    double dv = interiorFrazilM[js];
                    if (dv > 0.0 && Double.isFinite(dv)) {
                        double constraintHeat=OceanConstants.RHO_ICE*OceanConstants.L_FUSION*dv;
                        if (observer != null) observer.latent(js, constraintHeat);
                        dv = constraintHeat / (OceanConstants.RHO_ICE * newIceHeat);
                        P28EnergyLedger.addIceFrazilLatent(-constraintHeat * g.cellAreaM2(j));
                        double tV0 = st.itd.thermoTotalIceVolumeM(js);
                        double e0=ht==null ? 0 : st.itd.thermoTotalIceEnergyJm2(js);
                        double[] heatRow=ht==null ? null : ht.freeze[(int)Math.round(2*theta/Math.PI)&3][js];
                        addRawIceVolume(st.itd, js, dv);
                        if (heatRow!=null) heatRow[1]+=st.itd.thermoTotalIceEnergyJm2(js)-e0;
                        if (ht!=null && js==ht.column && st.itd.hasThermoState()) {
                            double[] row=ht.formation[(int)Math.round(2*theta/Math.PI)&3];
                            row[0]+=constraintHeat;
                            row[1]+=st.itd.thermoTotalIceEnergyJm2(js)-e0;
                        }
                        st.itd.syncCell(st, js);
                        if (st.itd.hasThermoState()) {
                        double dV = st.itd.thermoTotalIceVolumeM(js) - tV0;
                            if (parts!=null) parts[0][js]-=OceanConstants.RHO_ICE*dV;
                            addBulkIceExchange(st, js, -OceanConstants.RHO_ICE * dV, 0.0,
                                    seasonSeconds);
                        }
                        P28_LAST_INTERIOR_FRAZIL_VOL += dv;
                        // The fixed T row supplied this energy. Do not warm the column twice.
                        if (heatRow != null) heatRow[0] += constraintHeat;
                    }
                }
        }
        // ★★ C2：降雪一季一次（与生产 phase2SurfaceStep 同一做法：大档接雪，面积加权格平均）。
        if (SNOW_ON) {
            for (int j = 1; j < ny - 1; j++)
                for (int i = 0; i < nx; i++) {
                    if (!g.isWet(i, j)) continue;
                    int js = j * nx + i;
                    P28_CTX_STEP = 30; P28_CTX_JS = js; P28_CTX_C = 0; P28_CTX_SUB = 0;
                    if (snowfall != null) {
                        snowfall.deposit(st, js, seasonSeconds);
                        if (observer != null) for (double[] rates : snowfall.rate)
                            observer.snowfall(js, rates[js] * seasonSeconds, snowfall.temp[js]);
                        continue;
                    }
                    if (!branchTape(BT_SNOW_SKIP, st.itd.totalVolume(js) > 1.0e-9)) continue;
                    double pSnow = f.snowfallMperS((int) Math.round(g.xOf(i)),
                            (int) Math.round(g.zOf(j)), theta);
                    if (!(pSnow > 0.0) || !Double.isFinite(pSnow)) continue;
                    int cTop = 0;
                    for (int c = 0; c < IceThicknessDistribution.NCAT; c++)
                        if (st.itd.area[c][js] > st.itd.area[cTop][js]) cTop = c;
                    double aTop = st.itd.area[cTop][js];
                    double ds = pSnow * seasonSeconds * OceanConstants.RHO_FRESH
                            / OceanConstants.RHO_SNOW;
                    double snowT = BulkIceThermo.T_ZERO_C;
                    double[] air = f.airState((int) Math.round(g.xOf(i)),
                            (int) Math.round(g.zOf(j)), theta);
                    if (air != null && Double.isFinite(air[0]))
                        snowT = Math.min(BulkIceThermo.T_ZERO_C, air[0]);
                    st.itd.addSnowfall(js, ds * aTop, snowT);
                    LAST_SNOWFALL_KG += pSnow * seasonSeconds * OceanConstants.RHO_FRESH * aTop;
                }
        }
        int steps = Math.min(30, Math.max(1, (int) Math.round(seasonSeconds / 86400.0)));
        int ablStride=1;
        if (THIRD_STEPS.get()!=null && ((int)Math.round(2*theta/Math.PI)&3)==2) {
            steps=THIRD_STEPS.get();
            ablStride=THIRD_ABL_STRIDE.get();
            if (ablStride!=1 && P28EnergyLedger.ON) throw new IllegalStateException("incompatible ABL ledger");
        }
        double dtSub = seasonSeconds / steps;
        double rhoL = OceanConstants.RHO_ICE * OceanConstants.L_FUSION;
        for (int step = 0; step < steps; step++) {
            // Diagnostic sample-and-hold: advance ABL at the end of each substep group.
            boolean updateAbl=(step+1)%ablStride==0;
            for (int j = 1; j < ny - 1; j++) {
                for (int i = 0; i < nx; i++) {
                    if (!g.isWet(i, j)) continue;
                    int js = j * nx + i;
                    P28_CTX_STEP = step; P28_CTX_JS = js; P28_CTX_C = 0; P28_CTX_SUB = 0;
                    boolean hasIce = branchTape(BT_HAS_ICE, st.itd.totalVolume(js) > 1.0e-12
                            || (iceMask != null && iceMask[js]));
                    if (!hasIce) {
                        if (!updateAbl) continue;
                        int q0w = st.idx(i, j, 0);
                        double tsAblw = st.t[q0w];
                        f.solveSteadyBoundaryLayer((int) Math.round(g.xOf(i)), (int) Math.round(g.zOf(j)),
                                theta, tsAblw, com.EyeOfHarmonyBuffer.sim.atmos.PrecipField.qSat(tsAblw));
                        if (P28EnergyLedger.ON
                                && com.EyeOfHarmonyBuffer.sim.atmos.AtmosphereBoundaryLayer1D.LAST_ENERGY_VALID) {
                            P28EnergyLedger.addAblStep(g.cellAreaM2(j) * dtSub,
                                    com.EyeOfHarmonyBuffer.sim.atmos.AtmosphereBoundaryLayer1D.LAST_SURFACE_WM2,
                                    com.EyeOfHarmonyBuffer.sim.atmos.AtmosphereBoundaryLayer1D.LAST_TOP_K_WM2,
                                    com.EyeOfHarmonyBuffer.sim.atmos.AtmosphereBoundaryLayer1D.LAST_TOP_RAD_WM2,
                                    com.EyeOfHarmonyBuffer.sim.atmos.AtmosphereBoundaryLayer1D.LAST_TOP_ENTRAIN_WM2,
                                    com.EyeOfHarmonyBuffer.sim.atmos.AtmosphereBoundaryLayer1D.LAST_STORAGE_WM2);
                            accumulateDiagOpenTurb(g, st, f, theta, i, j, js, dtSub);
                        }
                        continue;
                    }
                    int q0 = st.idx(i, j, 0);
                    double tf = FreezingPoint.kelvin(st.s[q0]);
                    boolean fixedCol = iceMask != null && iceMask[js];
                    double iceMeltUsed = (iceMeltUsedWm2 == null) ? 0.0 : iceMeltUsedWm2[js];
                    boolean applyQlat = fixedCol || iceMeltUsed > 0.0;
                    if (applyQlat) {
                        double a = Math.max(0.0, Math.min(1.0, st.itd.totalArea(js)));
                        double qOwFull = openWaterSurfaceFluxFullWm2(g, st, f, theta, i, j, js, tf);
                        double qOpen = (1.0 - a) * qOwFull;
                        double qExtra = qExtraWm2 == null ? 0.0 : qExtraWm2[js];
                        double qLat;
                        if (fixedCol) {
                            qLat = qLatWm2 != null ? qLatWm2[js] : (qExtra - qOpen);
                        } else {
                            qLat = -iceMeltUsed;
                        }
                        double dV = qLat>0 ? qLat*dtSub/(OceanConstants.RHO_ICE*newIceHeat)
                                : qLat * dtSub / rhoL;
                        if (dV < 0.0) {
                            double avail = st.itd.totalVolume(js);
                            if (avail <= 1.0e-12) {
                                qLat = 0.0;
                                dV = 0.0;
                            } else if (-dV > avail) {
                                dV = -avail;
                                qLat = dV * rhoL / dtSub;
                            }
                        }
                        if (ht!=null && js==ht.column) {
                            double[] row=ht.heat[(int)Math.round(2*theta/Math.PI)&3];
                            row[9]+=qOpen/steps; row[10]+=a/steps; row[11]+=qLat/steps; row[12]++;
                            if (a>=1-1e-10) row[16]+=qLat/steps;
                        }
                        P28EnergyLedger.addLatUsed(qLat * dtSub * g.cellAreaM2(j));
                        if (observer != null) observer.latent(js, qLat * dtSub);
                        double qLatVolBefore = P28EnergyLedger.ON ? st.itd.totalVolume(js) : 0.0;
                        double qSaltBefore = st.itd.hasThermoState()
                                ? st.itd.thermoTotalIceSaltKgM2(js) : 0.0;
                        double qIceVolBefore = st.itd.hasThermoState()
                                ? st.itd.thermoTotalIceVolumeM(js) : 0.0;
                        double[] loss=null;
                        if (ht!=null && ht.column==js && dV<0 && st.itd.hasThermoState()) {
                            loss=new double[12];
                            for (int c=0;c<IceThicknessDistribution.NCAT;c++) {
                                BulkIceState b=st.itd.thermoState(c,js);
                                loss[0]+=b.totalMassKgM2(); loss[1]+=b.totalInternalEnergyJm2();
                                loss[2]+=b.meltWaterMassKgM2(); loss[3]+=b.snowVolumeM*OceanConstants.RHO_SNOW;
                            }
                        }
                        IceThicknessDistribution.MeltCarry carry=null;
                        if (dV > 0.0) {
                            double e0=ht==null ? 0 : st.itd.thermoTotalIceEnergyJm2(js);
                            addRawIceVolume(st.itd, js, dV);
                            if (ht!=null) {
                                double[] col=ht.freeze[(int)Math.round(2*theta/Math.PI)&3][js];
                                col[3]+=qLat*dtSub; col[4]+=st.itd.thermoTotalIceEnergyJm2(js)-e0;
                            }
                            if (ht!=null && js==ht.column && st.itd.hasThermoState()) {
                                double[] row=ht.formation[(int)Math.round(2*theta/Math.PI)&3];
                                row[2]+=qLat*dtSub;
                                row[3]+=st.itd.thermoTotalIceEnergyJm2(js)-e0;
                            }
                        } else if (dV < 0.0) {
                            if (st.itd.hasThermoState()) {
                                carry = st.itd.meltWithCarry(js, -dV);
                                double energy = carry.oceanHeat(qLat * dtSub);
                                double[] t0=loss==null ? null : st.t.clone();
                                depositMeltCarry(g,st,js,carry,seasonSeconds,energy);
                                if (loss!=null) {
                                    loss[8]=carry.solidJ; loss[9]=carry.enthalpyJ; loss[10]=energy;
                                    for (int k=0;k<Math.min(g.nz,g.wetLayers[g.idx(i,j)]);k++) {
                                        int qk=st.idx(i,j,k);
                                        loss[11]+=(st.t[qk]-t0[qk])*RHO0*CP_SEA*g.dz[k];
                                    }
                                }
                            } else st.itd.meltVolume(js, -dV);
                        }
                        if (st.itd.hasThermoState()) {
                            double saltOut = qSaltBefore - st.itd.thermoTotalIceSaltKgM2(js);
                            double massOut = OceanConstants.RHO_ICE
                                    * (qIceVolBefore - st.itd.thermoTotalIceVolumeM(js));
                            double extra=carry==null ? 0 : carry.waterKg();
                            if (parts!=null) parts[1][js]+=massOut-saltOut+extra;
                            if (loss!=null) {
                                for (int c=0;c<IceThicknessDistribution.NCAT;c++) {
                                    BulkIceState b=st.itd.thermoState(c,js);
                                    loss[0]-=b.totalMassKgM2(); loss[1]-=b.totalInternalEnergyJm2();
                                    loss[2]-=b.meltWaterMassKgM2(); loss[3]-=b.snowVolumeM*OceanConstants.RHO_SNOW;
                                }
                                loss[4]=massOut+extra; loss[5]=saltOut; loss[6]=qLat*dtSub; loss[7]=loss[0]-loss[4];
                                ht.meltLoss[(int)Math.round(2*theta/Math.PI)&3][step]=loss;
                            }
                            addBulkIceExchange(st, js, massOut - saltOut, saltOut, seasonSeconds);
                        }
                        if (P28EnergyLedger.ON) {
                            double qLatVolAfter = st.itd.totalVolume(js);
                            P28EnergyLedger.addIceQlatLatent(-(dV > 0 ? OceanConstants.RHO_ICE * newIceHeat : rhoL) * (qLatVolAfter - qLatVolBefore)
                                    * g.cellAreaM2(j));
                        }
                    }
                    // 冰面/大气热力：默认仍走旧 thermoStep；开发开关打开时走新 BulkIceSurfaceStep 算子。
                    double priorWater=parts==null ? 0 : st.bulkIceWaterFlux[js];
                    if (BULK_ICE_THERMO_STEP_ON) {
                        if (ht!=null && js==ht.column) ht.step=step;
                        BulkIceSurfaceStep.Result tsNew = st.itd.thermoSurfaceStep(
                                st, f, theta, dtSub, tf, i, j, js, seasonSeconds);
                        if (tsNew != null) {
                            LAST_ICE_SURFACE_TEMP = Double.isFinite(st.itd.lastAreaWeightedSurfaceTempK)
                                    ? st.itd.lastAreaWeightedSurfaceTempK : tsNew.tSfK;
                            if (D3_ICE_ATMOS_ON) st.iceSurfaceTemp[js] = tsNew.tSfK;
                        }
                    } else {
                        st.itd.thermoStep(st, f, theta, dtSub, tf, i, j, js);
                    }
                    if (parts!=null) parts[2][js]+=(st.bulkIceWaterFlux[js]-priorWater)*seasonSeconds;
                    st.itd.syncCell(st, js);
                    st.fsd.reconcile(st, js);
                    // ★★ C2：侧向融化（与 phase2 同一 FSD 公式 + 同一开放水温度边）
                    double dTedge = Math.max(0.0, st.t[q0] - tf);
                    double delta = Math.sqrt(OceanConstants.K_WATER * dtSub
                            / (OceanConstants.RHO_REF * OceanConstants.C_OCEAN));
                    double qEdge = delta > 0.0 ? OceanConstants.K_WATER * dTedge / delta : 0.0;
                    boolean bounded = st.itd.hasThermoState();
                    double loss = bounded ? lateralRetreat(st, js, qEdge, dtSub) : st.fsd.lateralMelt(js, qEdge, dtSub);
                    if (loss > 0.0 && bounded) {
                        double before = st.itd.totalVolume(js);
                        double water = exchangeLateralMelt(st, js, loss, seasonSeconds);
                        if (parts != null) parts[3][js] += water;
                        if (P28EnergyLedger.ON) P28EnergyLedger.addIceLateralLatent(
                                rhoL * (before - st.itd.totalVolume(js)) * g.cellAreaM2(j));
                    } else if (loss > 0.0) {
                        double snowBeforeLat = st.itd.totalSnow(js);
                        double iceBeforeLat = P28EnergyLedger.ON ? st.itd.totalVolume(js) : 0.0;
                        st.itd.applyLateralLoss(js, loss);
                        st.itd.syncCell(st, js);
                        if (P28EnergyLedger.ON) {
                            double iceAfterLat = st.itd.totalVolume(js);
                            P28EnergyLedger.addIceLateralLatent(-rhoL * (iceAfterLat - iceBeforeLat)
                                    * g.cellAreaM2(j));
                        }
                        // ★ 2026-12-15：侧向融化带走的雪必须回到淡水通道（标准 FW_WATER 的下一季输入）。
                        double snowLost = Math.max(0.0, snowBeforeLat - st.itd.totalSnow(js));
                        if (snowLost > 0.0) st.snowMeltFlux[js] += snowLost * OceanConstants.RHO_SNOW / dtSub;
                    }
                    if (!updateAbl) continue;
                    // 边界层记忆：与 phase2 同一调用；统一路径按开阔水/冰面积加权的表面 T/q。
                    double tsIce = Double.isFinite(LAST_ICE_SURFACE_TEMP) ? LAST_ICE_SURFACE_TEMP : tf;
                    double aEff = Math.max(0.0, Math.min(1.0, st.itd.totalArea(js)));
                    double tsSst = st.t[q0];
                    double tsAbl = (1.0 - aEff) * tsSst + aEff * tsIce;
                    double qsIce = Double.isFinite(st.itd.lastAreaWeightedSurfaceQsat)
                            ? st.itd.lastAreaWeightedSurfaceQsat
                            : com.EyeOfHarmonyBuffer.sim.atmos.PrecipField.qSat(tsIce);
                    double qSatSst = com.EyeOfHarmonyBuffer.sim.atmos.PrecipField.qSat(tsSst);
                    double qsAbl = (1.0 - aEff) * qSatSst + aEff * qsIce;
                    // 使 ABL 单一有效比湿的截断潜热与 P28 开阔水/冰面分项截断潜热之和一致：
                    // qsEff = q0 + [(1-a)*max(0,qSat(SST)-q0) + a*max(0,qsIce-q0)]，
                    // 其中 q0 取 ABL 当前最低层比湿（与 atmo() 同源）。
                    double[] airNow = f.airState((int) Math.round(g.xOf(i)),
                            (int) Math.round(g.zOf(j)), theta);
                    if (airNow != null && airNow.length > 1 && Double.isFinite(airNow[1]) && airNow[1] > 0.0) {
                        double q0Abl = airNow[1];
                        double qLatEquiv;
                        double[] ca = st.itd.lastCatAreaFraction;
                        double[] cq = st.itd.lastCatSurfaceQsat;
                        if (ca != null && cq != null && ca.length >= IceThicknessDistribution.NCAT) {
                            double iceQ = 0.0;
                            for (int c = 0; c < IceThicknessDistribution.NCAT; c++) {
                                if (ca[c] > 0.0 && Double.isFinite(cq[c])) {
                                    iceQ += ca[c] * Math.max(0.0, cq[c] - q0Abl);
                                }
                            }
                            qLatEquiv = (1.0 - aEff) * Math.max(0.0, qSatSst - q0Abl) + iceQ;
                        } else {
                            qLatEquiv = (1.0 - aEff) * Math.max(0.0, qSatSst - q0Abl)
                                    + aEff * Math.max(0.0, qsIce - q0Abl);
                        }
                        qsAbl = q0Abl + qLatEquiv;
                    }
                    f.solveSteadyBoundaryLayer((int) Math.round(g.xOf(i)), (int) Math.round(g.zOf(j)),
                            theta, tsAbl, qsAbl);
                    if (ht!=null && js==ht.column) {
                        int si=(int)Math.round(2*theta/Math.PI)&3;
                        int xx=(int)Math.round(g.xOf(i)), zz=(int)Math.round(g.zOf(j));
                        double[] profile=f.packBoundaryLayerProfile(xx,zz,theta);
                        if (profile!=null) {
                            double[] record=java.util.Arrays.copyOf(profile,profile.length+2);
                            record[profile.length]=tsAbl; record[profile.length+1]=qsAbl;
                            ht.abl[si][step]=record;
                            if (P28_EXPLICIT_T_ON && ht.reference!=null && ht.replace==16
                                    && si+1==ht.replaceSeason && step==steps-1)
                                f.unpackBoundaryLayerProfile(xx,zz,theta,java.util.Arrays.copyOf(ht.reference.abl[si][step],profile.length));
                        }
                    }
                    if (P28EnergyLedger.ON
                            && com.EyeOfHarmonyBuffer.sim.atmos.AtmosphereBoundaryLayer1D.LAST_ENERGY_VALID) {
                        P28EnergyLedger.addAblStep(g.cellAreaM2(j) * dtSub,
                                com.EyeOfHarmonyBuffer.sim.atmos.AtmosphereBoundaryLayer1D.LAST_SURFACE_WM2,
                                com.EyeOfHarmonyBuffer.sim.atmos.AtmosphereBoundaryLayer1D.LAST_TOP_K_WM2,
                                com.EyeOfHarmonyBuffer.sim.atmos.AtmosphereBoundaryLayer1D.LAST_TOP_RAD_WM2,
                                com.EyeOfHarmonyBuffer.sim.atmos.AtmosphereBoundaryLayer1D.LAST_TOP_ENTRAIN_WM2,
                                com.EyeOfHarmonyBuffer.sim.atmos.AtmosphereBoundaryLayer1D.LAST_STORAGE_WM2);
                        accumulateDiagOpenTurb(g, st, f, theta, i, j, js, dtSub);
                    }
                }
            }
            if (Boolean.getBoolean("eoh.p28.trace")
                    && (P28_HBRANCH_RECORD || P28_HBRANCH_REPLAY)) {
                double iceTot = 0, snowTot = 0, mwTot = 0, eTot = 0;
                int trLen = 4 * 31 * nx * ny;
                if (P28_HBRANCH_RECORD && (P28_TR_ICE == null || P28_TR_N < trLen)) {
                    P28_TR_N = trLen;
                    P28_TR_ICE = new double[trLen]; P28_TR_SNOW = new double[trLen];
                    P28_TR_MW = new double[trLen]; P28_TR_E = new double[trLen];
                }
                for (int j = 1; j < ny - 1; j++)
                    for (int i = 0; i < nx; i++) {
                        if (!g.isWet(i, j)) continue;
                        int js = j * nx + i;
                        iceTot += st.itd.totalVolume(js);
                        snowTot += st.itd.totalSnow(js);
                        double mwCell = 0, eCell = 0;
                        if (st.itd.hasThermoState()) {
                            eTot += st.itd.thermoTotalIceEnergyJm2(js);
                            eCell = st.itd.thermoTotalIceEnergyJm2(js);
                            for (int c = 0; c < 5; c++) {
                                BulkIceState bs = st.itd.thermo[c * (nx * ny) + js];
                                mwTot += bs.meltWaterVolumeM;
                                mwCell += bs.meltWaterVolumeM;
                            }
                        }
                        int ti = (P28_CTX_SEASON * 31 + step) * nx * ny + js;
                        if (P28_HBRANCH_RECORD) {
                            if (ti < P28_TR_N) {
                                P28_TR_ICE[ti] = st.itd.totalVolume(js);
                                P28_TR_SNOW[ti] = st.itd.totalSnow(js);
                                P28_TR_MW[ti] = mwCell;
                                P28_TR_E[ti] = eCell;
                            }
                        } else if (ti < P28_TR_N) {
                            double di = st.itd.totalVolume(js) - P28_TR_ICE[ti];
                            double ds = st.itd.totalSnow(js) - P28_TR_SNOW[ti];
                            double dm = mwCell - P28_TR_MW[ti];
                            double de = eCell - P28_TR_E[ti];
                            if (Math.abs(di) > 1.0e-7 || Math.abs(ds) > 1.0e-7
                                    || Math.abs(dm) > 1.0e-7 || Math.abs(de) > 1.0e2) {
                                System.out.println(String.format(java.util.Locale.ROOT,
                                        "P28TRACECELL s=%d step=%d js=%d dIce=%.6e dSnow=%.6e dMw=%.6e dE=%.6e",
                                        P28_CTX_SEASON, step, js, di, ds, dm, de));
                            }
                        }
                    }
                System.out.println(String.format(java.util.Locale.ROOT,
                        "P28TRACE %s s=%d step=%d ice=%.12e snow=%.12e mw=%.12e e=%.12e",
                        P28_HBRANCH_REPLAY ? "R" : "B", P28_CTX_SEASON, step, iceTot, snowTot, mwTot, eTot));
            }
        }
        double dt = seasonSeconds;
        // ★★ C1（2026-12-14）：热力冰厚变化 → iceSaltFlux 必须在海冰输运之前算，
        //   与生产 solveFluxBoundary:2253 同一时序（输运不是热力相变，不能混进冰盐源）。
        for (int j = 1; j < ny - 1; j++)
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int js = j * nx + i;
                double dTotal = st.iceThickness[js] - iceStart[js];
                double dFresh = st.iceFreshThickness[js] - freshStart[js];
                double dSnow = st.snowToIceSeason[js];
                // 海水冰交换：排除雪冰形成（总冰和雪冰同时增加）及雪冰融失（只减少雪冰）。
                if (st.itd.hasThermoState()) {
                    // 新路径由算子返回的 bulkIceWaterFlux/bulkIceSaltFlux 记账，旧 4 psu 公式停用。
                    st.iceSaltFlux[js] = 0.0;
                    st.iceFreshFlux[js] = 0.0;
                } else {
                    st.iceSaltFlux[js] = -OceanConstants.RHO_ICE * (dTotal - dFresh) / dt;
                    // 雪冰海洋融失：dFresh − dSnow 只剩下雪冰融化；正号=淡水进入海洋。
                    st.iceFreshFlux[js] = -OceanConstants.RHO_ICE * (dFresh - dSnow) / dt;
                }
                if (st.iceThickness[js] <= 1.0e-12) {
                    st.iceFraction[js] = 0.0;
                    st.iceThickness[js] = 0.0;
                }
            }
        // ★★ C1：接入生产已有的海冰输运（面积/体积/雪三通道，守恒水/盐由 transport 内部记账）。
        if (parts!=null) {
            audit.preTransport[P28_SEASONBLOCK_SEASON]=st.iceThickness.clone();
            System.arraycopy(st.bulkIceWaterFlux,0,parts[4],0,nx*ny);
        }
        if (observer != null) observer.finish(st, seasonSeconds, theta, false);
        if (ICE_TRANSPORT_ON && ICE_STATE_V2) {
            if (PHASE2) st.itd.reconcileToBulk(st);
            if (PHASE2) st.itd.transport(st, f, theta, dt);
            else transportIce(g, st, f, theta, dt);
        }
        if (observer != null) observer.finish(st, seasonSeconds, theta, true);
        if (parts!=null) for (int js=0;js<nx*ny;js++)
            parts[4][js]=(st.bulkIceWaterFlux[js]-parts[4][js])*seasonSeconds;
        // ★★ C1/C2 守恒账（与生产 ICESALT 同口径，面积加权 m³）：
        //   rec = 热力 iceSaltFlux + 清理通道 iceReturnWater 对应的冰量；
        //   true = 实际冰体积变化（含输运/清冰/snow2ice）；两者应闭合。
        double rec = 0.0, tru = 0.0, iv0 = 0.0, iv1 = 0.0, sv0 = 0.0, sv1 = 0.0;
        for (int j = 1; j < ny - 1; j++) {
            double ar = g.cellAreaM2(j);
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int js = j * nx + i;
                if (st.itd.hasThermoState()) {
                    // 新路径：冰-海交换由独立 {water,salt} 账记账；旧 4psu 通道已停用。
                    rec += -(st.bulkIceWaterFlux[js] + st.bulkIceSaltFlux[js])
                            * dt / OceanConstants.RHO_ICE * ar;
                } else {
                    rec += (-st.iceSaltFlux[js] - st.iceFreshFlux[js] - st.iceReturnWater[js]
                            - st.iceReturnFreshWater[js]) * dt / OceanConstants.RHO_ICE * ar;
                }
                rec += st.snowToIceSeason[js] * ar;
                tru += (st.iceThickness[js] - iceStart[js]) * ar;
                iv0 += iceStart[js] * ar; iv1 += st.iceThickness[js] * ar;
                sv0 += snowStart[js] * ar; sv1 += st.snowThickness[js] * ar;
            }
        }
        P28_LAST_ICE_LEDGER_REC = rec;
        P28_LAST_ICE_LEDGER_TRUE = tru;
        P28_LAST_ICE_LEDGER_GAP = rec - tru;
        P28_LAST_ICE_VOL_BEFORE = iv0; P28_LAST_ICE_VOL_AFTER = iv1;
        P28_LAST_SNOW_VOL_BEFORE = sv0; P28_LAST_SNOW_VOL_AFTER = sv1;
        P28_LAST_SNOW2ICE_VOL = (LAST_SNOW_ICE_KG - snowIceKg0) / OceanConstants.RHO_ICE * (g.dx * g.dy);
        P28_LAST_TRANSPORT_REL_ERR = LAST_ICE_TRANSPORT_REL_ERR;
    }

    public static void probeSalinitySources(OceanState st, double[] out) {
        fillSteadySalinitySources(st.grid, st, out);
    }

    /**
     * ★★ P28 Stage C 源项：与 {@link PrognosticSalinity} 同一份冰-海**盐水**交换源。
     * 全部淡水（P−E+runoff−落雪、雪融/清理水、雪冰热力融水）由标准 P4 路线在季初
     * prepareSeasonFreshwater → FW_SURF → 速度投影的 divU 承担；
     * 本函数只加海水冰交换（fwB=iceSaltFlux，盐/淡水成对口径）与 iceReturnWater 的 4 psu 盐。
     */
    static void fillSteadySalinitySources(OceanGrid g, OceanState st, double[] srcOut) {
        PrognosticSalinity.IceSource source = new PrognosticSalinity.IceSource();
        java.util.Arrays.fill(srcOut, 0.0);
        int nx = g.nx, ny = g.ny;
        for (int j = 1; j < ny - 1; j++)
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int js = j * nx + i;
                int wl = Math.min(g.nz, g.wetLayers[g.idx(i, j)]);
                double fwB = st.iceSaltFlux[js];
                double fwRet = st.iceReturnWater[js];
                double newWater = st.bulkIceWaterFlux[js];
                double newSalt = st.bulkIceSaltFlux[js];
                source.column(g, i, j, st.mixedLayerDepth[js]);
                for (int k = 0; k < wl; k++) {
                    int q = st.idx(i, j, k);
                    double s = st.s[q];
                    source.layer(g, k, s, fwB, fwRet, newWater, newSalt);
                    double src = source.ice + source.returned + source.bulk;
                    if (k == 0) src += s * AdvectionDiffusionSolver.divU(g, st, i, j, 0);
                    srcOut[q] = src;
                }
            }
    }

    /** Apply the fixed-volume virtual freshwater increment once after the prognostic S step. */
    public static double postSaltFreeze(OceanState st, int js) {
        if (st.bulkIceWaterFlux[js] != 0 || st.bulkIceSaltFlux[js] != 0)
            throw new IllegalStateException("unconsumed ice flux js=" + js);
        return closeSurfacePhase(st, js);
    }

    private static double closeSurfacePhase(OceanState st, int js) {
        if (!st.itd.hasThermoState() || !st.itd.initialized || !Double.isFinite(st.t[js])
                || !(st.s[js] >= 0 && st.s[js] <= 50))
            throw new IllegalArgumentException("invalid post-salt state js=" + js);
        double t = st.t[js], s = st.s[js], tf = FreezingPoint.kelvin(s);
        if (t >= tf) return 0;
        double mass = RHO0 * st.grid.dz[0], cap = mass * CP_SEA;
        double release = -BulkIceThermo.iceSpecificEnthalpyJkg(0, OceanConstants.T_FREEZE);
        double lo = 0, hi = Math.nextUp((tf - t) * cap / release);
        if (!(hi > 0 && hi < mass)) throw new IllegalStateException("invalid freeze bracket js=" + js);
        // S rises with freshwater withdrawal; Tf falls while the water warms.
        while (Math.nextUp(lo) < hi) {
            double mid = lo + (hi - lo) * 0.5;
            if (t + mid * release / cap < FreezingPoint.kelvin(s + s * mid / mass)) lo = mid;
            else hi = mid;
        }
        double nextS = s + s * hi / mass, nextT = t + hi * release / cap;
        if (!(nextS <= 50 && nextT >= FreezingPoint.kelvin(nextS)))
            throw new IllegalStateException("infeasible post-salt freeze js=" + js);
        addRawIceVolume(st.itd, js, hi / OceanConstants.RHO_ICE);
        st.itd.syncCell(st, js);
        st.fsd.reconcile(st, js);
        st.t[js] = nextT;
        st.s[js] = nextS;
        return hi;
    }

    /** 加冰体积：开阔水存在时走 frazil 面积律；全冰盖时按各档面积比例加厚。 */
    private static void addRawIceVolume(IceThicknessDistribution itd, int js, double dV) {
        if (!(dV > 0.0)) return;
        double added = itd.addFrazil(js, dV);
        double rem = dV - added;
        if (rem <= 0.0) return;
        double aTot = 0.0;
        for (int c = 0; c < IceThicknessDistribution.NCAT; c++) aTot += itd.area[c][js];
        if (aTot > 1.0e-12) {
            for (int c = 0; c < IceThicknessDistribution.NCAT; c++)
                itd.addPureIceVolumeToCategory(js, c, rem * itd.area[c][js] / aTot,
                        OceanConstants.T_FREEZE);
        }
    }

    private static double totalSaltKg(OceanGrid g, OceanState st) {
        double sum = 0.0;
        for (int j = 1; j < g.ny - 1; j++) {
            double area = g.cellAreaM2(j);
            for (int i = 0; i < g.nx; i++) {
                if (!g.isWet(i, j)) continue;
                int js = j * g.nx + i;
                for (int k = 0; k < g.wetLayers[js]; k++) {
                    int q = st.idx(i, j, k);
                    sum += st.s[q] * 1.0e-3 * RHO0 * g.dz[k] * area;
                }
                if (st.itd.hasThermoState())
                    sum += st.itd.thermoTotalIceSaltKgM2(js) * area;
            }
        }
        return sum;
    }

    // Legacy numerical normalization, not a physical salt flux. Never include ghosts.
    private static void conserveSeasonSalt(OceanGrid g, OceanState st, double targetKg) {
        if (!Double.isFinite(targetKg)) return;
        double ocean = 0.0, ice = 0.0;
        for (int j = 1; j < g.ny - 1; j++) {
            double area = g.cellAreaM2(j);
            for (int i = 0; i < g.nx; i++) {
                if (!g.isWet(i, j)) continue;
                int js = j * g.nx + i;
                for (int k = 0; k < g.wetLayers[js]; k++) {
                    int q = st.idx(i, j, k);
                    ocean += st.s[q] * 1.0e-3 * RHO0 * g.dz[k] * area;
                }
                if (st.itd.hasThermoState())
                    ice += st.itd.thermoTotalIceSaltKgM2(js) * area;
            }
        }
        double wantOcean = targetKg - ice;
        if (!(ocean > 0.0) || !(wantOcean > 0.0)) return;
        double factor = wantOcean / ocean;
        if (!Double.isFinite(factor) || factor <= 0.0) return;
        for (int j = 1; j < g.ny - 1; j++)
            for (int i = 0; i < g.nx; i++) {
                if (!g.isWet(i, j)) continue;
                for (int k = 0; k < g.wetLayers[g.idx(i, j)]; k++) {
                    int q = st.idx(i, j, k);
                    st.s[q] *= factor;
                }
            }
    }

    /** 把新冰路径的海洋侧水量/盐量交换写入独立通量账（kg/m²，正=进入海洋）；/dt 转成通量。 */
    private static void addBulkIceExchange(OceanState st, int js, double waterKgM2,
                                           double saltKgM2, double dt) {
        if (!(dt > 0.0)) return;
        if (waterKgM2 != 0.0) st.bulkIceWaterFlux[js] += waterKgM2 / dt;
        if (saltKgM2 != 0.0) st.bulkIceSaltFlux[js] += saltKgM2 / dt;
    }

    /**
     * ★★ P28 步骤 1：**开阔水表面净热通量**（W/m²，正 = 进入海洋）。唯一实现。
     *
     * <p>物理：`Q_w = (1−a)·[Q_net(T_s) − SW_0 + SW_layer0]`，即把短波从"全部落在表层"
     * 改回"按层分摊"后的净通量，乘开阔水比例 (1−a)。
     *
     * <p>为什么必须唯一：ML 块（时间步进）和 P28 的稳态求解器（源项）必须消费同一份数，
     * 否则两个口径各算一次，A0-⑥-5 就破了。
     */
    public static double openWaterSurfaceFluxFullWm2(OceanGrid g, OceanState st, SeaSurfaceForcing f,
                                                     double theta, int i, int j, int js, double ts) {
        int xw = (int) Math.round(g.xOf(i)), zw = (int) Math.round(g.zOf(j));
        double qsw0w = f.shortwaveWm2(xw, zw, theta, ts);
        return f.netHeatFluxWm2(xw, zw, theta, ts, 0.0)
                - qsw0w + qswLayer(qsw0w, g.dz, 0);
    }

    private static double openWaterFraction(OceanState st, int js) {
        double ice = st.itd.initialized ? st.itd.totalArea(js) : st.iceFraction[js];
        return 1.0 - Math.max(0.0, Math.min(1.0, ice));
    }

    public static double openWaterSurfaceFluxWm2(OceanGrid g, OceanState st, SeaSurfaceForcing f,
                                                 double theta, int i, int j, int js, double ts) {
        double qSurfW = openWaterSurfaceFluxFullWm2(g, st, f, theta, i, j, js, ts);
        return openWaterFraction(st, js) * qSurfW;
    }

    static boolean phase2SurfaceStep(OceanGrid g, OceanState st, SeaSurfaceForcing f,
                                     double theta, int i, int j, int js,
                                     double h, double dt) {
        return phase2SurfaceStepImpl(g, st, f, theta, i, j, js, h, dt, true, true, null);
    }

    /**
     * 同步 T/表面耦合用：同一季可分成多个时间块重复调用；只有第一块记录季初 ice/fresh/snow 基准，
     * 后续块不清掉 ICE 账的起点。
     */
    static boolean phase2SurfaceStepChunk(OceanGrid g, OceanState st, SeaSurfaceForcing f,
                                          double theta, int i, int j, int js,
                                          double h, double dt, boolean recordStart) {
        return phase2SurfaceStepImpl(g, st, f, theta, i, j, js, h, dt, recordStart, true, null);
    }

    /** 同上，但本块不再加降雪（同步方案用于季初统一加一次雪）。 */
    static boolean phase2SurfaceStepChunkNoSnow(OceanGrid g, OceanState st, SeaSurfaceForcing f,
                                                double theta, int i, int j, int js,
                                                double h, double dt, boolean recordStart) {
        return phase2SurfaceStepImpl(g, st, f, theta, i, j, js, h, dt, recordStart, false, null);
    }

    /** 生产 phase2 的降雪：整季量一次加到 IC 档面积上（同步方案可只在季初调用一次）。 */
    private static void addPhase2SeasonSnow(OceanGrid g, OceanState st, SeaSurfaceForcing f,
                                            double theta, int i, int j, int js, double dt) {
        if (!SNOW_ON || st.itd.totalVolume(js) <= 1.0e-9) return;
        double pSnow = f.snowfallMperS((int) Math.round(g.xOf(i)),
                (int) Math.round(g.zOf(j)), theta);
        if (!(pSnow > 0.0) || !Double.isFinite(pSnow)) return;
        int cTop = 0;
        for (int c = 0; c < IceThicknessDistribution.NCAT; c++) {
            if (st.itd.area[c][js] > st.itd.area[cTop][js]) cTop = c;
        }
        double aTop = st.itd.area[cTop][js];
        double ds = pSnow * dt * OceanConstants.RHO_FRESH / OceanConstants.RHO_SNOW;
        double snowT = BulkIceThermo.T_ZERO_C;
        double[] air = f.airState((int) Math.round(g.xOf(i)), (int) Math.round(g.zOf(j)), theta);
        if (air != null && Double.isFinite(air[0]))
            snowT = Math.min(BulkIceThermo.T_ZERO_C, air[0]);
        st.itd.addSnowfall(js, ds * aTop, snowT);
        LAST_SNOWFALL_KG += pSnow * dt * OceanConstants.RHO_FRESH * aTop;
    }

    private static boolean phase2SurfaceStepImpl(OceanGrid g, OceanState st, SeaSurfaceForcing f,
                                                 double theta, int i, int j, int js,
                                                 double h, double dt, boolean recordStart,
                                                 boolean allowSnow, SnowPartition snowfall) {
        if (!PHASE2) return false;
        int n2 = g.nx * g.ny;
        if (phase2IceStart.length != n2) phase2IceStart = new double[n2];
        if (phase2FreshStart.length != n2) phase2FreshStart = new double[n2];
        if (phase2SnowStart.length != n2) phase2SnowStart = new double[n2];
        if (recordStart) {
            phase2IceStart[js] = st.iceThickness[js];
            phase2FreshStart[js] = st.iceFreshThickness[js];
            phase2SnowStart[js] = st.snowToIceSeason[js];
        }
        int steps = Math.min(30, Math.max(1, (int) Math.round(dt / 86400.0)));
        double dtSub = dt / steps;
        double hMl = Math.min(Math.max(g.dz[0], h), g.columnDepthM(i, j));
        boolean heatBudget = BULK_ICE_THERMO_STEP_ON && st.itd.hasThermoState();
        int q0 = st.idx(i, j, 0);
        if (!st.itd.initialized) st.itd.initFromState(st);
        if (!st.fsd.initialized) st.fsd.initFromState(st);
        st.fsd.reconcile(st, js);
        if (allowSnow) addPhase2SeasonSnow(g, st, f, theta, i, j, js, dt);
        for (int sub = 0; sub < steps; sub++) {
            double ts = st.t[q0];
            double a = Math.max(0.0, Math.min(1.0, st.itd.totalArea(js)));
            int xw = (int) Math.round(g.xOf(i)), zw = (int) Math.round(g.zOf(j));
            if (Boolean.getBoolean("eoh.atmopure") && ATMOPURE_N < 3) {
                // ★ 纯度检查（真实上下文）：同参数连续两次求通量，必须完全相同。
                double pa = f.netHeatFluxWm2(xw, zw, theta, 270.0, 0.6, 0.5, 0.02, 0.0);
                double pb = f.netHeatFluxWm2(xw, zw, theta, 270.0, 0.6, 0.5, 0.02, 0.0);
                if (pa != pb || Double.isNaN(pa)) {
                    ATMOPURE_N++;
                    System.out.println(String.format(java.util.Locale.ROOT,
                            "ATMOPURE mismatch i=%d j=%d theta=%.3f pa=%.9f pb=%.9f dq=%.3e ablCalls=%d advCalls=%d",
                            i, j, theta, pa, pb, pb - pa,
                            com.EyeOfHarmonyBuffer.sim.ocean.DiagnosticSeaSurfaceForcing.ABL_ATMO_CALLS,
                            com.EyeOfHarmonyBuffer.sim.ocean.DiagnosticSeaSurfaceForcing.ABL_ADV_CALLS));
                }
            }
            StaticOceanSolver.profStart(13);
            StaticOceanSolver.profStop(13);
            StaticOceanSolver.profStart(14);
            // ★★ P28 步骤 1（A0-⑥-5，一份物理一个入口）：开阔水表面净通量抽成唯一实现，
            //   ML 块与将来的稳态求解器都调它。运算是同一顺序 ⟹ 逐位不变。
            SurfaceAudit observation = surfaceAudit();
            if (observation != null) observation.components = null;
            double qWater = openWaterSurfaceFluxWm2(g, st, f, theta, i, j, js, ts);
            if (snowfall != null) qWater += snowfall.openHeat[js];
            if (observation != null) observation.open(g, i, j, g.cellAreaM2(j) * dtSub, 1 - a, qWater,
                    snowfall == null ? 0 : snowfall.openHeat[js]);
            StaticOceanSolver.profStop(14);
            double cw = Math.max(0.05, g.cosLat(j));
            lastPhase2OpenHeatCos += qWater * dtSub * cw;
            if (qWater < 0.0) lastPhase2OpenCoolCos += qWater * dtSub * cw;
            else lastPhase2OpenWarmCos += qWater * dtSub * cw;
            lastPhase2OpenWeight += dtSub * cw;
            double dep = 0.0, sum = 0.0, wsum = 0.0;
            for (int k = 0; k < g.nz && dep < hMl; k++) {
                double w = Math.min(g.dz[k], hMl - dep);
                sum += st.t[st.idx(i, j, k)] * w;
                wsum += w;
                dep += g.dz[k];
            }
            double tbar = wsum > 0.0 ? sum / wsum : ts;
            double dT = qWater * dtSub / (RHO0 * CP_SEA * hMl);
            double tbarNew = tbar + dT;
            double tf = FreezingPoint.kelvin(st.s[q0]);
            double deficit = tf - tbarNew;
            if (deficit > lastPhase2MaxDeficitK) lastPhase2MaxDeficitK = deficit;
            if (deficit > 0.0) lastPhase2DeficitEvents++;
            if (tbarNew < tf) {
                double released = !heatBudget ? OceanConstants.L_FUSION
                        : -BulkIceThermo.iceSpecificEnthalpyJkg(0.0, OceanConstants.T_FREEZE);
                double dmRaw = RHO0 * CP_SEA * hMl * (tf - tbarNew) / (OceanConstants.RHO_ICE * released);
                double dm;
                if (heatBudget) {
                    addRawIceVolume(st.itd, js, dmRaw);
                    dm = dmRaw;
                } else dm = st.itd.addFrazil(js, dmRaw);
                if (st.itd.hasThermoState()) {
                    addBulkIceExchange(st, js, -OceanConstants.RHO_ICE * dm, 0.0, SEASON_SECONDS);
                }
                lastPhase2FrazilM += dm;
                lastPhase2CappedM += Math.max(0.0, dmRaw - dm);
                lastPhase2Events++;
                tbarNew += dm * OceanConstants.RHO_ICE * released
                        / (RHO0 * CP_SEA * hMl);
                if (tbarNew > tf) tbarNew = tf;
            } else if (!basalBudget(st) && tbarNew > tf && st.itd.totalVolume(js) > 1.0e-9) {
                double excess = RHO0 * CP_SEA * hMl * (tbarNew - tf);
                double dm = st.itd.meltVolume(js,
                        excess / (OceanConstants.RHO_ICE * OceanConstants.L_FUSION));
                lastPhase2MeltM += dm;
                lastPhase2Events++;
                double used = dm * OceanConstants.RHO_ICE * OceanConstants.L_FUSION;
                tbarNew = tf + Math.max(0.0, excess - used) / (RHO0 * CP_SEA * hMl);
            }
            dT = tbarNew - tbar;
            dep = 0.0;
            for (int k = 0; k < g.nz && dep < hMl; k++) {
                double frac = Math.max(0.0, Math.min(g.dz[k], hMl - dep)) / g.dz[k];
                double add = dT * frac;
                st.t[st.idx(i, j, k)] += add;
                if (DeepBudget.ON) DeepBudget.add(DeepBudget.band(g, j), DeepBudget.T_ML, k,
                        add * g.dz[k] * Math.max(0.05, g.cosLat(j)));
                        CellBudget.addT(CellBudget.T_ML, st.idx(i, j, k), add);
                dep += g.dz[k];
            }
            if (basalBudget(st) && tbarNew > tf) {
                double melted = meltFromWarmLayers(st, js, SEASON_SECONDS);
                lastPhase2MeltM += melted;
                if (melted > 0) lastPhase2Events++;
            }
            StaticOceanSolver.PROF_SUB++;
            StaticOceanSolver.profStart(15);
            if (BULK_ICE_THERMO_STEP_ON) {
                BulkIceSurfaceStep.Result tsNew = st.itd.thermoSurfaceStep(
                        st, f, theta, dtSub, tf, i, j, js, SEASON_SECONDS, null, heatBudget);
                if (tsNew != null) {
                    LAST_ICE_SURFACE_TEMP = Double.isFinite(st.itd.lastAreaWeightedSurfaceTempK)
                                    ? st.itd.lastAreaWeightedSurfaceTempK : tsNew.tSfK;
                    if (D3_ICE_ATMOS_ON) st.iceSurfaceTemp[js] = tsNew.tSfK;
                }
            } else {
                st.itd.thermoStep(st, f, theta, dtSub, tf, i, j, js);
            }
            StaticOceanSolver.profStop(15);
            StaticOceanSolver.profStart(16);
            st.itd.syncCell(st, js);   // ★ 2026-12-14：逐格同步（原全网格版在逐格路径里）
            st.fsd.reconcile(st, js);
            StaticOceanSolver.profStop(16);
            // ★ 2026-12-11（P23 极区表面收支）：把 1-D 边界层接进 **PHASE2 的实际路径**。
            //   为什么必须接：`advanceBoundaryLayer` 原来只在 legacy 冰分支里调用，而生产走 PHASE2
            //   ⟹ 实测 ABL_ADV_CALLS=0，边界层**从未被推进**，`atmo()` 永远读它的初值（= 气候基线 Ta）。
            //   后果：冰面 Ta 比融点低 20–30 K ⟹ 表面通量在 T=273.15 时为 −200…−400 W/m²
            //   ⟹ 融化判据 q0+K(Tf−273.15)/R>0 永远不成立 ⟹ 冰只增不减。
            //   这里用 thermoStep 解出的冰面温度推进同一列（默认 ATMOS_ABL_1D_ON=false ⟹ 空操作）。
            {
                double tsAbl = Double.isFinite(LAST_ICE_SURFACE_TEMP) ? LAST_ICE_SURFACE_TEMP : tf;
                f.advanceBoundaryLayer(xw, zw, theta, dtSub, tsAbl,
                        com.EyeOfHarmonyBuffer.sim.atmos.PrecipField.qSat(tsAbl));
            }
            double dTedge = Math.max(0.0, st.t[q0] - tf);
            double delta = Math.sqrt(OceanConstants.K_WATER * dtSub
                    / (OceanConstants.RHO_REF * OceanConstants.C_OCEAN));
            double qEdge = delta > 0.0 ? OceanConstants.K_WATER * dTedge / delta : 0.0;
            boolean bounded = st.itd.hasThermoState();
            double loss = bounded ? lateralRetreat(st, js, qEdge, dtSub) : st.fsd.lateralMelt(js, qEdge, dtSub);
            if (loss > 0.0 && bounded) {
                exchangeLateralMelt(st, js, loss, SEASON_SECONDS);
            } else if (loss > 0.0) {
                st.itd.applyLateralLoss(js, loss);
                st.itd.syncCell(st, js);   // ★ 2026-12-14：逐格同步（原全网格版在逐格路径里）
            }
            double residual = tf - tbarNew;
            if (residual > lastPhase2ResidualMaxK) lastPhase2ResidualMaxK = residual;
        }
        st.itd.syncCell(st, js);   // ★ 2026-12-14：逐格同步（原全网格版在逐格路径里）
        return true;
    }

    /** Phase 2 diagnostics. */
    public static double lastPhase2FrazilM = 0.0;
    public static double lastPhase2CappedM = 0.0;
    /** Open-water heat loss integrated with cosLat (J/m2 per event) and its weight. */
    public static double lastPhase2OpenHeatCos = 0.0;
    public static double lastPhase2OpenCoolCos = 0.0;
    public static double lastPhase2OpenWarmCos = 0.0;
    public static double lastPhase2OpenWeight = 0.0;
    /** ITD SUBCOOL diagnostics: deficit before freezing and residual after it. */
    public static double lastPhase2MaxDeficitK = 0.0;
    public static double lastPhase2ResidualMaxK = 0.0;
    public static long lastPhase2DeficitEvents = 0L;
    public static double lastPhase2MeltM = 0.0;
    public static long lastPhase2Events = 0L;
    /** Pre-Phase2 ice thickness per cell, for the salt-flux total. */
    static double[] phase2IceStart = new double[0];
    /** Pre-Phase2 snow-ice (fresh) thickness per cell, paired with {@link #phase2IceStart}. */
    static double[] phase2FreshStart = new double[0];
    /** Season snow→ice accumulator at phase-2 entry, to separate snow2ice from ocean exchange. */
    static double[] phase2SnowStart = new double[0];
    /** Diagnostic-only: -Deoh.phase2=true. Default false => bitwise unchanged. */
    // ★ 2026-12-07（世界定义 v1）：Phase-2 冰物理成为**默认**（世界设定，见 World.ICE_PHASE2）；
    //   系统属性仍可强制打开（-Deoh.phase2=true），用于诊断臂。
    public static final boolean PHASE2 =
            Boolean.getBoolean("eoh.phase2") || com.EyeOfHarmonyBuffer.sim.world.World.ICE_PHASE2;
}
