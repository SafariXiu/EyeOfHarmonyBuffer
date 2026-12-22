package com.EyeOfHarmonyBuffer.sim.ocean.staticcore;

/**
 * P28 年映射的能量预算仪表（第一版）。
 *
 * <p>只做诊断，不改变任何物理。累计一年内 P28 稳态 T 求解实际使用的各项面热通量，
 * 并提供状态能量（海洋位温显热、海冰雪相变潜热）的全局积分。
 *
 * <p>第一版明确不包含：TOA/自由大气能量、冰面大气通量的 thermoStep 部分、冰内显热
 * （C_ICE 未使用）、卤水焓、淡水焓、Boussinesq/混合能量项、绝热压缩项。这些缺失项
 * 必须在预算报告里显式列出，不能用本类的残差冒充闭合。
 */
public final class P28EnergyLedger {
    private P28EnergyLedger() {}

    /** 探针/门控总开关（默认关，不改变普通年映射的性能）。 */
    public static boolean ENABLED = Boolean.getBoolean("eoh.p28.energy");
    /** 由 P28AnnualMap 在一次年映射期间打开；旧路径不受影响。 */
    public static boolean ON = false;

    /** 一年累计能量 [J]：P28 稳态 T 使用的各项面热通量。 */
    public static double Q_OPEN_J = 0.0;       // (1-a)*Q_ow，全部湿格
    public static double Q_EXTRA_J = 0.0;      // 固定冰列维持 Tf 所需的 Q_extra
    public static double Q_LAT_J = 0.0;        // Q_lat = Q_extra - Q_open（冰-海潜热）
    public static double Q_SW_INTERIOR_J = 0.0; // k>=1 穿透短波（模型源项）
    public static double Q_EFF_J = 0.0;        // 固定列 Q_extra + 非固定列 (Q_open + Q_ice_cond)
    public static double Q_ICE_COND_J = 0.0;   // 冰-海界面底部导热通量（正=进入海洋）
    public static double Q_OCEAN_FRAZIL_J = 0.0; // 内区冻结潜热释放到海洋的热量（正=进入海洋）
    public static double Q_OCEAN_FRESHWATER_J = 0.0; // 融水/卤水/全液相层返回海洋的焓（正=进入海洋）
    public static double Q_OCEAN_FRAZIL_FIXEDSURF_J = 0.0;
    public static double Q_OCEAN_FRAZIL_FREESURF_J = 0.0;
    public static double DIAG_ICE_COND_ACTUAL_J = 0.0; // 诊断：子步表面步实际底部导热（正=进入海洋）
    public static double DIAG_ICE_SURFSTEP_DENERGY_J = 0.0; // 诊断：BulkIceSurfaceStep 每子步改变的状态内能（后-前）
    public static double DIAG_SURF_UNUSED_OCEAN_J = 0.0; // 表面步未消费正热返回海洋的部分
    public static double DIAG_ENTH_SURFSTEP_MISMATCH_J = 0.0; // 焓步路径表面能量差
    public static double DIAG_FALLBACK_SURFSTEP_MISMATCH_J = 0.0; // 旧准稳态回退路径表面能量差
    public static double DIAG_POST_DENSE_DHEAT_J = 0.0; // 诊断：DenseOverflow 后处理改变的总海洋显热
    public static double DIAG_POST_FREEZE_HEAT_J = 0.0; // 诊断：表面冰点重钳加入的海洋热量
    public static double DIAG_OPEN_TURB_SUBSTEP_J = 0.0; // 诊断：逐子步开阔水湍流（与 ABL 同步）
    public static double Q_ICE_ATM_J = 0.0;    // 冰面/雪面大气净热通量（thermoStep 实际使用的 q）
    public static double Q_LAT_USED_J = 0.0;   // advanceIceSeason 里 qLat 的“尝试”积分（未按冰量封顶）
    public static double E_ICE_QLAT_ACTUAL_J = 0.0; // qLat 实际改变的冰体积对应的潜热变化
    public static double E_ICE_THERMO_J = 0.0; // thermoStep 表面通量驱动的冰潜热变化（负=结冰）
    public static double E_ICE_FRAZIL_J = 0.0; // T 稳态内部冻结释放的潜热所成冰（负=结冰）
    public static double E_ICE_LATERAL_J = 0.0; // FSD 侧向融化导致的冰潜热变化（正=冰减少）
    /** 表面通量分项（原子账）：符号=进入海洋/冰的正负能量，单位 J。 */
    public static double Q_OPEN_SW_J = 0.0, Q_OPEN_LW_J = 0.0, Q_OPEN_SH_J = 0.0, Q_OPEN_LH_J = 0.0;
    public static double Q_ICE_SW_J = 0.0, Q_ICE_LW_J = 0.0, Q_ICE_SH_J = 0.0, Q_ICE_LH_J = 0.0;
    /** 海洋 T 方程的自由格过程项（正=使海洋增温；单位 J）。 */
    public static double T_ADV_J = 0.0, T_DIFF_H_J = 0.0, T_DIFF_V_J = 0.0;
    public static double T_SRC_J = 0.0, T_SURF_FREE_J = 0.0;
    public static double T_STORAGE_FREE_J = 0.0, T_STORAGE_FIXED_J = 0.0;
    public static double T_FIXED_ADV_J = 0.0, T_FIXED_DIFF_H_J = 0.0, T_FIXED_DIFF_V_J = 0.0;
    public static double T_FIXED_SRC_J = 0.0, T_FIXED_SURF_J = 0.0;
    public static double T_FIXEDSURF_ADV_J = 0.0, T_FIXEDSURF_DIFF_H_J = 0.0, T_FIXEDSURF_DIFF_V_J = 0.0;
    public static double T_FIXEDSURF_SRC_J = 0.0, T_FIXEDSURF_SURF_J = 0.0, T_FIXEDSURF_STORE_J = 0.0;
    public static double T_FIXEDSURFDEEP_ADV_J = 0.0, T_FIXEDSURFDEEP_DIFF_H_J = 0.0, T_FIXEDSURFDEEP_DIFF_V_J = 0.0;
    public static double T_FIXEDSURFDEEP_SRC_J = 0.0, T_FIXEDSURFDEEP_SURF_J = 0.0, T_FIXEDSURFDEEP_STORE_J = 0.0;
    /** ABL 热力（位温+水汽）储量与换入自由大气的顶边界通量（工作1外边界）。 */
    public static double ABL_STORAGE_J = 0.0, ABL_SURFACE_J = 0.0;
    public static double ABL_TOP_K_J = 0.0, ABL_TOP_RAD_J = 0.0, ABL_TOP_ENTRAIN_J = 0.0;
    public static double ABL_TOP_BOUNDARY_J = 0.0;
    public static double ABL_CLOSURE_J = 0.0; // storage - surface - top; 0 = ABL 内部热力闭合

    private static final java.lang.reflect.Field[] DOUBLE_FIELDS = collectDoubleFields();

    private static java.lang.reflect.Field[] collectDoubleFields() {
        java.util.List<java.lang.reflect.Field> list = new java.util.ArrayList<>();
        for (java.lang.reflect.Field f : P28EnergyLedger.class.getDeclaredFields()) {
            int mod = f.getModifiers();
            if (java.lang.reflect.Modifier.isStatic(mod)
                    && f.getType() == double.class) {
                f.setAccessible(true);
                list.add(f);
            }
        }
        return list.toArray(new java.lang.reflect.Field[0]);
    }

    /** 诊断用：给所有累计 double 场拍快照（用于多 sc 固定点只保留最终 sc）。 */
    public static double[] snapshotTotals() {
        double[] out = new double[DOUBLE_FIELDS.length];
        try {
            for (int i = 0; i < out.length; i++) out[i] = DOUBLE_FIELDS[i].getDouble(null);
        } catch (IllegalAccessException ex) {
            throw new IllegalStateException("P28EnergyLedger snapshot", ex);
        }
        return out;
    }

    public static void restoreTotals(double[] snap) {
        if (snap == null || snap.length != DOUBLE_FIELDS.length) return;
        try {
            for (int i = 0; i < snap.length; i++) DOUBLE_FIELDS[i].setDouble(null, snap[i]);
        } catch (IllegalAccessException ex) {
            throw new IllegalStateException("P28EnergyLedger restore", ex);
        }
    }

    public static void reset() {
        Q_OPEN_J = 0.0;
        Q_EXTRA_J = 0.0;
        Q_LAT_J = 0.0;
        Q_SW_INTERIOR_J = 0.0;
        Q_EFF_J = 0.0;
        Q_ICE_COND_J = 0.0;
        Q_OCEAN_FRAZIL_J = 0.0;
        Q_OCEAN_FRESHWATER_J = 0.0;
        Q_OCEAN_FRAZIL_FIXEDSURF_J = 0.0;
        Q_OCEAN_FRAZIL_FREESURF_J = 0.0;
        DIAG_ICE_COND_ACTUAL_J = 0.0;
        DIAG_ICE_SURFSTEP_DENERGY_J = 0.0;
        DIAG_SURF_UNUSED_OCEAN_J = 0.0;
        DIAG_ENTH_SURFSTEP_MISMATCH_J = 0.0;
        DIAG_FALLBACK_SURFSTEP_MISMATCH_J = 0.0;
        DIAG_POST_DENSE_DHEAT_J = 0.0;
        DIAG_POST_FREEZE_HEAT_J = 0.0;
        DIAG_OPEN_TURB_SUBSTEP_J = 0.0;
        Q_ICE_ATM_J = 0.0;
        Q_LAT_USED_J = 0.0;
        E_ICE_QLAT_ACTUAL_J = 0.0;
        E_ICE_THERMO_J = 0.0;
        E_ICE_FRAZIL_J = 0.0;
        E_ICE_LATERAL_J = 0.0;
        Q_OPEN_SW_J = 0.0; Q_OPEN_LW_J = 0.0; Q_OPEN_SH_J = 0.0; Q_OPEN_LH_J = 0.0;
        Q_ICE_SW_J = 0.0; Q_ICE_LW_J = 0.0; Q_ICE_SH_J = 0.0; Q_ICE_LH_J = 0.0;
        T_ADV_J = 0.0; T_DIFF_H_J = 0.0; T_DIFF_V_J = 0.0;
        T_SRC_J = 0.0; T_SURF_FREE_J = 0.0;
        T_STORAGE_FREE_J = 0.0; T_STORAGE_FIXED_J = 0.0;
        T_FIXED_ADV_J = 0.0; T_FIXED_DIFF_H_J = 0.0; T_FIXED_DIFF_V_J = 0.0;
        T_FIXED_SRC_J = 0.0; T_FIXED_SURF_J = 0.0;
        T_FIXEDSURF_ADV_J = 0.0; T_FIXEDSURF_DIFF_H_J = 0.0; T_FIXEDSURF_DIFF_V_J = 0.0;
        T_FIXEDSURF_SRC_J = 0.0; T_FIXEDSURF_SURF_J = 0.0; T_FIXEDSURF_STORE_J = 0.0;
        T_FIXEDSURFDEEP_ADV_J = 0.0; T_FIXEDSURFDEEP_DIFF_H_J = 0.0; T_FIXEDSURFDEEP_DIFF_V_J = 0.0;
        T_FIXEDSURFDEEP_SRC_J = 0.0; T_FIXEDSURFDEEP_SURF_J = 0.0; T_FIXEDSURFDEEP_STORE_J = 0.0;
        ABL_STORAGE_J = 0.0; ABL_SURFACE_J = 0.0;
        ABL_TOP_K_J = 0.0; ABL_TOP_RAD_J = 0.0; ABL_TOP_ENTRAIN_J = 0.0;
        ABL_TOP_BOUNDARY_J = 0.0;
        ABL_CLOSURE_J = 0.0;
    }

    /** 各项面热通量已经是 W（乘过面积），dtSeconds 为本季秒数。 */
    public static void addSeason(double qOpenW, double qExtraW, double qLatW,
                                 double qSwInteriorW, double qEffW, double dtSeconds) {
        if (!ON) return;
        Q_OPEN_J += qOpenW * dtSeconds;
        Q_EXTRA_J += qExtraW * dtSeconds;
        Q_LAT_J += qLatW * dtSeconds;
        Q_SW_INTERIOR_J += qSwInteriorW * dtSeconds;
        Q_EFF_J += qEffW * dtSeconds;
    }

    /** 诊断：逐子步开阔水湍流（负=进入海洋；与 ABL 同一步后状态）。只在 ledger ON 时累计。 */
    public static void addDiagOpenTurbSubstep(double energyJ) {
        if (!ON) return;
        DIAG_OPEN_TURB_SUBSTEP_J += energyJ;
    }

    public static void addDiagPostDenseDHeat(double energyJ) {
        if (!ON) return;
        DIAG_POST_DENSE_DHEAT_J += energyJ;
    }

    public static void addDiagPostFreezeHeat(double energyJ) {
        if (!ON) return;
        DIAG_POST_FREEZE_HEAT_J += energyJ;
    }

    /** 诊断：表面步改变的状态内能 [J]（后减前）。 */
    public static void addDiagIceSurfUnusedOcean(double energyJ) {
        if (ON) DIAG_SURF_UNUSED_OCEAN_J += energyJ;
    }

    public static void addDiagEnthSurfMismatch(double energyJ) {
        if (ON) DIAG_ENTH_SURFSTEP_MISMATCH_J += energyJ;
    }

    public static void addDiagFallbackSurfMismatch(double energyJ) {
        if (ON) DIAG_FALLBACK_SURFSTEP_MISMATCH_J += energyJ;
    }

    public static void addDiagIceSurfStepDEnergy(double energyJ) {
        if (!ON) return;
        DIAG_ICE_SURFSTEP_DENERGY_J += energyJ;
    }

    /** 诊断：子步实际底部导热通量 [J]（正=进入海洋）。 */
    public static void addDiagIceCondActual(double energyJ) {
        if (!ON) return;
        DIAG_ICE_COND_ACTUAL_J += energyJ;
    }

    /** 冰-海界面底部导热通量 [J]（网格面积已乘；正=进入海洋）。 */
    public static void addIceOceanCond(double energyJ) {
        if (!ON) return;
        Q_ICE_COND_J += energyJ;
    }

    /** 冰面/雪面大气净热通量（正 = 进入冰/雪表面）[J]，按 thermoStep 的分类面积累加。 */
    public static void addIceSurface(double energyJ) {
        if (!ON) return;
        Q_ICE_ATM_J += energyJ;
    }

    public static void addIceQlatLatent(double energyJ) {
        if (!ON) return;
        E_ICE_QLAT_ACTUAL_J += energyJ;
    }

    public static void addIceLateralLatent(double energyJ) {
        if (!ON) return;
        E_ICE_LATERAL_J += energyJ;
    }

    public static void addOceanFrazilHeat(double energyJ) {
        if (ON) Q_OCEAN_FRAZIL_J += energyJ;
    }

    public static void addOceanFreshwaterHeat(double energyJ) {
        if (ON) Q_OCEAN_FRESHWATER_J += energyJ;
    }

    public static void addOceanFrazilHeatFixedSurf(double energyJ) {
        if (ON) Q_OCEAN_FRAZIL_FIXEDSURF_J += energyJ;
    }

    public static void addOceanFrazilHeatFreeSurf(double energyJ) {
        if (ON) Q_OCEAN_FRAZIL_FREESURF_J += energyJ;
    }

    public static void addIceFrazilLatent(double energyJ) {
        if (!ON) return;
        E_ICE_FRAZIL_J += energyJ;
    }

    /** 一个 ABL 子步的积分能量 [J]；通量符号：正 = 进入 ABL。 */
    public static void addAblStep(double areaDt, double surfaceWm2, double topKWm2,
                                  double topRadWm2, double topEntrainWm2, double storageWm2) {
        if (!ON) return;
        double top = topKWm2 + topRadWm2 + topEntrainWm2;
        ABL_STORAGE_J += storageWm2 * areaDt;
        ABL_SURFACE_J += surfaceWm2 * areaDt;
        ABL_TOP_K_J += topKWm2 * areaDt;
        ABL_TOP_RAD_J += topRadWm2 * areaDt;
        ABL_TOP_ENTRAIN_J += topEntrainWm2 * areaDt;
        ABL_TOP_BOUNDARY_J += top * areaDt;
        ABL_CLOSURE_J += (storageWm2 - surfaceWm2 - top) * areaDt;
    }

    public static void addOceanProcessFixed(double advJ, double diffHJ, double diffVJ,
                                            double srcJ, double surfJ, double storageFixedJ) {
        if (!ON) return;
        T_FIXED_ADV_J += advJ;
        T_FIXED_DIFF_H_J += diffHJ;
        T_FIXED_DIFF_V_J += diffVJ;
        T_FIXED_SRC_J += srcJ;
        T_FIXED_SURF_J += surfJ;
    }

    public static void addOceanProcessFixedSurfaceDeep(double advJ, double diffHJ, double diffVJ,
                                                       double srcJ, double surfJ, double storeJ) {
        if (!ON) return;
        T_FIXEDSURFDEEP_ADV_J += advJ;
        T_FIXEDSURFDEEP_DIFF_H_J += diffHJ;
        T_FIXEDSURFDEEP_DIFF_V_J += diffVJ;
        T_FIXEDSURFDEEP_SRC_J += srcJ;
        T_FIXEDSURFDEEP_SURF_J += surfJ;
        T_FIXEDSURFDEEP_STORE_J += storeJ;
    }

    public static void addOceanProcessFixedSurface(double advJ, double diffHJ, double diffVJ,
                                                   double srcJ, double surfJ, double storeJ) {
        if (!ON) return;
        T_FIXEDSURF_ADV_J += advJ;
        T_FIXEDSURF_DIFF_H_J += diffHJ;
        T_FIXEDSURF_DIFF_V_J += diffVJ;
        T_FIXEDSURF_SRC_J += srcJ;
        T_FIXEDSURF_SURF_J += surfJ;
        T_FIXEDSURF_STORE_J += storeJ;
    }

    public static void addOceanProcess(double advJ, double diffHJ, double diffVJ,
                                       double srcJ, double surfJ, double storageFreeJ,
                                       double storageFixedJ) {
        if (!ON) return;
        T_ADV_J += advJ; T_DIFF_H_J += diffHJ; T_DIFF_V_J += diffVJ;
        T_SRC_J += srcJ; T_SURF_FREE_J += surfJ;
        T_STORAGE_FREE_J += storageFreeJ; T_STORAGE_FIXED_J += storageFixedJ;
    }

    public static void addOpenComponents(double swJ, double lwJ, double shJ, double lhJ) {
        if (!ON) return;
        Q_OPEN_SW_J += swJ; Q_OPEN_LW_J += lwJ; Q_OPEN_SH_J += shJ; Q_OPEN_LH_J += lhJ;
    }

    public static void addIceComponents(double swJ, double lwJ, double shJ, double lhJ) {
        if (!ON) return;
        Q_ICE_SW_J += swJ; Q_ICE_LW_J += lwJ; Q_ICE_SH_J += shJ; Q_ICE_LH_J += lhJ;
    }

    public static void addIceThermoLatent(double energyJ) {
        if (!ON) return;
        E_ICE_THERMO_J += energyJ;
    }

    public static void addLatUsed(double energyJ) {
        if (!ON) return;
        Q_LAT_USED_J += energyJ;
    }

    /** qLat 未兑现 [J] = T 求解器固定列 qLat 需求（Q_LAT_J）与冰状态实际潜热变化（E_ICE_QLAT_ACTUAL）之差。
     * 定义更正（2026-12-16 步骤2）：旧定义 Q_LAT_USED+E_ICE_QLAT_ACTUAL 只量“冰步 cap 内部”的差，
     * 看不到 Q_LAT_J 与 Q_LAT_USED_J 之间“需求已进 T/海洋方程、冰步无法兑现”的部分；
     * 证据见 工作目录/中期/步骤2-能量残差分解-2026-12-16.md（20 年：-76.90 vs 旧 0）。
     * 若需求全部进入冰状态变化则应为 0；非 0 是守恒未闭合的定位量，不是可调参数。 */
    public static double qlatUnappliedJ() {
        return Q_LAT_J + E_ICE_QLAT_ACTUAL_J;
    }

    /** 冰步内部 cap 口径差 [J]（旧定义，保留为诊断）：Q_LAT_USED_J + E_ICE_QLAT_ACTUAL_J。 */
    public static double qlatCapGapJ() {
        return Q_LAT_USED_J + E_ICE_QLAT_ACTUAL_J;
    }

    /** T 求解器给出的固定列 qLat 需求（Q_LAT_J）与冰步实际施加（Q_LAT_USED_J）的差 [J]。
     * 当前 advanceIceSeason 只在冰步内按可用冰量封顶，T 解已经对固定列施加了完整 qLat；
     * 该差值是“需求已进海洋/冰方程、但冰步无法兑现”的部分 [J]，符号与 Q_LAT_J 相同。
     * 这是定位量，不得用调参或把它当 0。 */
    public static double qlatDemandMinusUsedJ() {
        return Q_LAT_J - Q_LAT_USED_J;
    }

    /** 全球（湿格）面积 [m^2]。 */
    public static double wetAreaM2(OceanGrid g) {
        double a = 0.0;
        for (int j = 1; j < g.ny - 1; j++)
            for (int i = 0; i < g.nx; i++)
                if (g.isWet(i, j)) a += g.cellAreaM2(j);
        return a;
    }

    /** 海洋位温显热含量 [J]：rho0*cp * Σ area*dz*T。注意 T 是位温，不是守恒温度。 */
    public static double oceanPotentialHeatJ(OceanGrid g, OceanState st) {
        double rhoCp = AdvectionDiffusionSolver.RHO0 * AdvectionDiffusionSolver.CP_SEA;
        double sum = 0.0;
        for (int j = 1; j < g.ny - 1; j++) {
            double ar = g.cellAreaM2(j);
            for (int i = 0; i < g.nx; i++) {
                if (!g.isWet(i, j)) continue;
                int wl = Math.min(g.nz, g.wetLayers[g.idx(i, j)]);
                for (int k = 0; k < wl; k++)
                    sum += ar * g.dz[k] * st.t[st.idx(i, j, k)];
            }
        }
        return rhoCp * sum;
    }

    /** 海洋 k=0 表层显热 [J]（位温口径）。 */
    public static double oceanPotentialHeatSurfaceJ(OceanGrid g, OceanState st) {
        double rhoCp = AdvectionDiffusionSolver.RHO0 * AdvectionDiffusionSolver.CP_SEA;
        double sum = 0.0;
        for (int j = 1; j < g.ny - 1; j++) {
            double ar = g.cellAreaM2(j);
            for (int i = 0; i < g.nx; i++) {
                if (!g.isWet(i, j)) continue;
                sum += ar * g.dz[0] * st.t[st.idx(i, j, 0)];
            }
        }
        return rhoCp * sum;
    }

    /** 海洋 k>=1 内部显热 [J]（位温口径）。 */
    public static double oceanPotentialHeatInteriorJ(OceanGrid g, OceanState st) {
        double rhoCp = AdvectionDiffusionSolver.RHO0 * AdvectionDiffusionSolver.CP_SEA;
        double sum = 0.0;
        for (int j = 1; j < g.ny - 1; j++) {
            double ar = g.cellAreaM2(j);
            for (int i = 0; i < g.nx; i++) {
                if (!g.isWet(i, j)) continue;
                int wl = Math.min(g.nz, g.wetLayers[g.idx(i, j)]);
                for (int k = 1; k < wl; k++)
                    sum += ar * g.dz[k] * st.t[st.idx(i, j, k)];
            }
        }
        return rhoCp * sum;
    }

    /** 海冰相变潜热 [J]：-rho_ice*L_fusion*Σ area*volume。负号表示相对液态水的焓亏缺。 */
    public static double iceLatentJ(OceanGrid g, OceanState st) {
        double sum = 0.0;
        for (int j = 1; j < g.ny - 1; j++) {
            double ar = g.cellAreaM2(j);
            for (int i = 0; i < g.nx; i++) {
                if (!g.isWet(i, j)) continue;
                int js = j * g.nx + i;
                for (int c = 0; c < IceThicknessDistribution.NCAT; c++)
                    sum += ar * st.itd.volume[c][js];
            }
        }
        return -OceanConstants.RHO_ICE * OceanConstants.L_FUSION * sum;
    }

    /** 雪冰（snow-ice）相变潜热 [J]；仅 itd.fresh 子集。 */
    public static double iceLatentSnowIceJ(OceanGrid g, OceanState st) {
        double sum = 0.0;
        for (int j = 1; j < g.ny - 1; j++) {
            double ar = g.cellAreaM2(j);
            for (int i = 0; i < g.nx; i++) {
                if (!g.isWet(i, j)) continue;
                int js = j * g.nx + i;
                for (int c = 0; c < IceThicknessDistribution.NCAT; c++)
                    sum += ar * st.itd.fresh[c][js];
            }
        }
        return -OceanConstants.RHO_ICE * OceanConstants.L_FUSION * sum;
    }

    /** 海水冰（总冰减雪冰）相变潜热 [J]。 */
    public static double iceLatentSeaJ(OceanGrid g, OceanState st) {
        double sum = 0.0;
        for (int j = 1; j < g.ny - 1; j++) {
            double ar = g.cellAreaM2(j);
            for (int i = 0; i < g.nx; i++) {
                if (!g.isWet(i, j)) continue;
                int js = j * g.nx + i;
                for (int c = 0; c < IceThicknessDistribution.NCAT; c++)
                    sum += ar * (st.itd.volume[c][js] - st.itd.fresh[c][js]);
            }
        }
        return -OceanConstants.RHO_ICE * OceanConstants.L_FUSION * sum;
    }

    /** 雪相变潜热 [J]（近似，用 RHO_SNOW；不含雪显热）。 */
    public static double snowLatentJ(OceanGrid g, OceanState st) {
        double sum = 0.0;
        for (int j = 1; j < g.ny - 1; j++) {
            double ar = g.cellAreaM2(j);
            for (int i = 0; i < g.nx; i++) {
                if (!g.isWet(i, j)) continue;
                int js = j * g.nx + i;
                for (int c = 0; c < IceThicknessDistribution.NCAT; c++)
                    sum += ar * st.itd.snow[c][js];
            }
        }
        return -OceanConstants.RHO_SNOW * OceanConstants.L_FUSION * sum;
    }

    public static double iceVolumeM3(OceanGrid g, OceanState st) {
        double sum = 0.0;
        for (int j = 1; j < g.ny - 1; j++) {
            double ar = g.cellAreaM2(j);
            for (int i = 0; i < g.nx; i++) {
                if (!g.isWet(i, j)) continue;
                int js = j * g.nx + i;
                for (int c = 0; c < IceThicknessDistribution.NCAT; c++)
                    sum += ar * st.itd.volume[c][js];
            }
        }
        return sum;
    }

    /**
     * 新冰/雪/卤水/融水/固相盐状态的能量原子（J，网格面积已乘）。
     * 返回 {iceSolidSensible, iceLatent, brineEnthalpy, snowSensible, snowLatent,
     * meltWaterEnthalpy, mineralEnthalpy, total}；新状态未启用时返回 null。
     */
    public static double[] bulkIceEnergyAtomsJ(OceanGrid g, OceanState st) {
        if (g == null || st == null || st.itd == null || !st.itd.hasThermoState()) return null;
        double[] out = new double[8];
        for (int j = 1; j < g.ny - 1; j++) {
            double ar = g.cellAreaM2(j);
            for (int i = 0; i < g.nx; i++) {
                if (!g.isWet(i, j)) continue;
                int js = j * g.nx + i;
                for (int c = 0; c < IceThicknessDistribution.NCAT; c++) {
                    BulkIceEnergyAtoms.Breakdown b =
                            BulkIceEnergyAtoms.of(st.itd.thermoState(c, js));
                    out[0] += ar * b.iceSolidSensibleJm2;
                    out[1] += ar * b.iceLatentJm2;
                    out[2] += ar * b.brineEnthalpyJm2;
                    out[3] += ar * b.snowSensibleJm2;
                    out[4] += ar * b.snowLatentJm2;
                    out[5] += ar * b.meltWaterEnthalpyJm2;
                    out[6] += ar * b.mineralEnthalpyJm2;
                    out[7] += ar * b.totalJm2;
                }
            }
        }
        return out;
    }

    public static double snowVolumeM3(OceanGrid g, OceanState st) {
        double sum = 0.0;
        for (int j = 1; j < g.ny - 1; j++) {
            double ar = g.cellAreaM2(j);
            for (int i = 0; i < g.nx; i++) {
                if (!g.isWet(i, j)) continue;
                int js = j * g.nx + i;
                for (int c = 0; c < IceThicknessDistribution.NCAT; c++)
                    sum += ar * st.itd.snow[c][js];
            }
        }
        return sum;
    }
}
