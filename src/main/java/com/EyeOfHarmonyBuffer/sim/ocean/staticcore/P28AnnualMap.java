package com.EyeOfHarmonyBuffer.sim.ocean.staticcore;

import com.EyeOfHarmonyBuffer.sim.atmos.Atmosphere;
import com.EyeOfHarmonyBuffer.sim.ocean.SeaSurfaceForcing;
import com.EyeOfHarmonyBuffer.sim.runtime.SimClimate;
import com.EyeOfHarmonyBuffer.sim.world.World;
import java.util.Arrays;

/**
 * P28 稳态核的 4 季映射（不是年均写回映射）。
 *
 * <p>状态 = AnnualMap.packPrognostic(OceanState) + 逐湿格 ABL 廓线（forcing 提供）。
 * 四季节依次调用 steadyCoreStepCoupled；T/S 由稳态算子求解，h/冰/ABL 按季节预后推进。
 * 返回同一季节相位（下一年的季节 0 初）的状态；不在这里做年均平均或年均后处理。
 * 年周期稳态 = 这个 M 的不动点；AnnualMap 的 Anderson/Newton 接口可喂这个 map。
 */
public final class P28AnnualMap {
    private P28AnnualMap() {}

    private static boolean WARMED = false;
    /** 实验性：抓取四季季初完整打包状态（在 Stage B/C 之后、季 T 求解之前），供显式 season T 层做参考。 */
    private static double[][] START_CAPTURE_NEXT = null;
    /**
     * 安全开关：把 ITD 新热力学状态（每档层体积/内能/盐、雪、融水）纳入 P28 状态向量。
     * 默认 true（-Deoh.p28.thermoState=false 可退回旧 P28 状态布局）；状态长度与 scales/printRes 均依赖此开关。
     */
    public static boolean BULK_ICE_THERMO_STATE =
            Boolean.parseBoolean(System.getProperty("eoh.p28.thermoState", "true"));
    /** 最近一次年映射四季中 T 内迭代最大外层数与最后 dT（诊断）。 */
    public static int LAST_MAX_T_OUTER = 0;
    public static double LAST_MAX_T_OUTER_DT = 0.0;

    /** 测试用：复位 JIT 预热标记。 */
    public static void resetWarmup() { WARMED = false; }

    /** ABL 廓线必须是稳定的 12 个数（3 层 × theta/q/u/v）。 */
    private static final int ABL_PROFILE_SIZE = 12;

    private static int wetCount(OceanGrid g) {
        int n = 0;
        for (int j = 1; j < g.ny - 1; j++)
            for (int i = 0; i < g.nx; i++) if (g.isWet(i, j)) n++;
        return n;
    }

    private static int oldBaseSize(OceanGrid g) {
        return AnnualMap.packPrognostic(new OceanState(g)).length;
    }

    private static int baseSize(OceanGrid g) {
        return oldBaseSize(g) + (BULK_ICE_THERMO_STATE
                ? IceThicknessDistribution.thermoPackedSizeForGrid(g) : 0);
    }

    /** 输入状态 x 是否含 ABL 段（取决于 forcing 是否支持）。 */
    public static int size(OceanGrid g, SeaSurfaceForcing f) {
        int abl = f.boundaryLayerProfileSize();
        return baseSize(g) + (abl > 0 ? wetCount(g) * abl : 0);
    }

    /** 打包 OceanState + 当前 ABL 状态（缺 ABL 列时可被 forcing 初始化为气候态）。 */
    public static double[] packState(OceanState st, OceanGrid g, SeaSurfaceForcing f, double theta) {
        double[] base = AnnualMap.packPrognostic(st);
        if (BULK_ICE_THERMO_STATE) {
            if (!st.itd.hasThermoState()) {
                st.itd.initializeThermoState(
                        BulkIceThermo.brineFreezingKelvin(OceanConstants.S_ICE_BULK),
                        BulkIceThermo.T_ZERO_C);
            }
            double[] th = st.itd.packThermoState();
            double[] withThermo = Arrays.copyOf(base, base.length + th.length);
            System.arraycopy(th, 0, withThermo, base.length, th.length);
            base = withThermo;
        }
        int abl = f.boundaryLayerProfileSize();
        if (abl <= 0) return base;
        int nWet = wetCount(g);
        double[] out = Arrays.copyOf(base, base.length + nWet * abl);
        int o = base.length;
        for (int j = 1; j < g.ny - 1; j++)
            for (int i = 0; i < g.nx; i++) {
                if (!g.isWet(i, j)) continue;
                int x = (int) Math.round(g.xOf(i));
                int z = (int) Math.round(g.zOf(j));
                double[] p = f.packBoundaryLayerProfile(x, z, theta);
                if (p == null || p.length < abl) {
                    throw new IllegalStateException("P28AnnualMap: 缺 ABL 廓线 wet=(" + i + "," + j + ")");
                }
                System.arraycopy(p, 0, out, o, abl);
                o += abl;
            }
        return out;
    }

    /** 拆包状态；ABL 段必须在 f 清缓存之后调用，保证 ABL 不依赖上一次映射。 */
    public static void unpackState(double[] x, OceanState st, OceanGrid g, SeaSurfaceForcing f, double theta) {
        AnnualMap.unpackPrognostic(x, st);
        int o = oldBaseSize(g);
        if (BULK_ICE_THERMO_STATE) {
            st.itd.unpackThermoState(x, o);
            o += IceThicknessDistribution.thermoPackedSizeForGrid(g);
        }
        int abl = f.boundaryLayerProfileSize();
        if (abl <= 0) return;
        o = baseSize(g);
        for (int j = 1; j < g.ny - 1; j++)
            for (int i = 0; i < g.nx; i++) {
                if (!g.isWet(i, j)) continue;
                int xw = (int) Math.round(g.xOf(i));
                int z = (int) Math.round(g.zOf(j));
                double[] p = Arrays.copyOfRange(x, o, o + abl);
                f.unpackBoundaryLayerProfile(xw, z, theta, p);
                o += abl;
            }
    }

    /** 一次年映射；首次调用按 AnnualMap 习惯做一次预热并丢弃。 */
    public static double[] apply(double[] x, OceanGrid g, int worldSeed, SeaSurfaceForcing f) {
        boolean prof = Boolean.getBoolean("eoh.p28.prof");
        for (int i = 0; i < x.length; i++) {
            if (!Double.isFinite(x[i])) {
                throw new IllegalArgumentException("P28AnnualMap.apply: non-finite x[" + i + "]=" + x[i]);
            }
        }
        if (!WARMED) {
            WARMED = true;
            long tw = prof ? System.nanoTime() : 0L;
            applyOnce(x, g, worldSeed, f);
            if (prof) System.out.println("P28PROF map warmup_ms=" + (System.nanoTime() - tw) / 1_000_000L);
        }
        long tm = prof ? System.nanoTime() : 0L;
        double[] out = applyOnce(x, g, worldSeed, f);
        if (prof) System.out.println("P28PROF map map_ms=" + (System.nanoTime() - tm) / 1_000_000L);
        return out;
    }

    private static double[] applyOnce(double[] x, OceanGrid g, int worldSeed, SeaSurfaceForcing f) {
        return applyOnceImpl(x, g, worldSeed, f, null, null, null, null, null, null, null, null, null, null, null);
    }

    /**
     * 2026-12-20（P0-10 A2）：季节级 h 序列外层拆分用年映射。
     * hSeq 长度 4*n2（4 个季节的固定 h 场），hNext 输出每季 KT 算出的 h（4*n2）。
     * 内层 y 方程的每个季节只使用外部 hSeq，KT 输出不影响 y，只用于外层闭合。
     */
    public static double[] applyHSeries(double[] x, double[] hSeq, OceanGrid g, int worldSeed,
                                        SeaSurfaceForcing f, double[] hNext) {
        if (hSeq == null || hNext == null || hSeq.length != 4 * g.nx * g.ny
                || hNext.length != 4 * g.nx * g.ny) {
            throw new IllegalArgumentException("P28AnnualMap.applyHSeries: hSeq/hNext 必须是 4*n2");
        }
        if (!WARMED) {
            WARMED = true;
            applyOnceImpl(x, g, worldSeed, f, hSeq, hNext, null, null, null, null, null, null, null, null, null);
        }
        return applyOnceImpl(x, g, worldSeed, f, hSeq, hNext, null, null, null, null, null, null, null, null, null);
    }

    /**
     * 2026-12-20（A2 第二步）：四季整块（h/冰/ITD/FSD/thermo/ABL）外层拆分。
     * seasonStates[4] 为四季季初打包状态，nextStates[si] 收季末输出；只使用 blocked 段（wAtm 之后）。
     */
    public static double[] applySeasonalBlock(double[] x, double[][] seasonStates,
                                              double[][] nextStates, OceanGrid g, int worldSeed,
                                              SeaSurfaceForcing f) {
        int n = size(g, f);
        if (seasonStates == null || nextStates == null || seasonStates.length != 4
                || nextStates.length != 4)
            throw new IllegalArgumentException("P28AnnualMap.applySeasonalBlock: 需要 4 个季节状态");
        for (int s = 0; s < 4; s++)
            if (seasonStates[s] == null || seasonStates[s].length != n
                    || nextStates[s] == null || nextStates[s].length != n)
                throw new IllegalArgumentException("P28AnnualMap.applySeasonalBlock: 状态长度不匹配");
        if (!WARMED) {
            WARMED = true;
            applyOnceImpl(x, g, worldSeed, f, null, null, seasonStates, nextStates, null, null, null, null, null, null, null);
        }
        return applyOnceImpl(x, g, worldSeed, f, null, null, seasonStates, nextStates, null, null, null, null, null, null, null);
    }

    /** 在 applySeasonalBlock 基础上，把四季 T 冻结活动集掩码也作为外层。 */
    public static double[] applySeasonalBlockT(double[] x, double[][] seasonStates,
                                              double[][] nextStates, boolean[][] tIn,
                                              boolean[][] tOut, OceanGrid g, int worldSeed,
                                              SeaSurfaceForcing f) {
        int n = size(g, f);
        int n3 = g.nx * g.ny * g.nz;
        if (seasonStates == null || nextStates == null || tIn == null || tOut == null
                || seasonStates.length != 4 || nextStates.length != 4 || tIn.length != 4
                || tOut.length != 4)
            throw new IllegalArgumentException("P28AnnualMap.applySeasonalBlockT: 需要 4 个季节状态/掩码");
        for (int s = 0; s < 4; s++)
            if (seasonStates[s] == null || seasonStates[s].length != n
                    || nextStates[s] == null || nextStates[s].length != n
                    || tIn[s] == null || tIn[s].length != n3
                    || tOut[s] == null || tOut[s].length != n3)
                throw new IllegalArgumentException("P28AnnualMap.applySeasonalBlockT: 长度不匹配");
        if (!WARMED) {
            WARMED = true;
            applyOnceImpl(x, g, worldSeed, f, null, null, seasonStates, nextStates, null, tIn, tOut, null, null, null, null);
        }
        return applyOnceImpl(x, g, worldSeed, f, null, null, seasonStates, nextStates, null, tIn, tOut, null, null, null, null);
    }

    /** 四季块 + T 掩码 + Stage B→C 通量场外层（诊断/拆分接口）。 */
    public static double[] applySeasonalBlockTF(double[] x, double[][] seasonStates,
                                               double[][] nextStates, boolean[][] tIn,
                                               boolean[][] tOut, double[][] fluxIn,
                                               double[][] fluxOut, OceanGrid g, int worldSeed,
                                               SeaSurfaceForcing f) {
        int n = size(g, f);
        int n3 = g.nx * g.ny * g.nz;
        int nf = AdvectionDiffusionSolver.P28_SEASONFLUX_COUNT * g.nx * g.ny;
        if (seasonStates == null || nextStates == null || tIn == null || tOut == null
                || fluxIn == null || fluxOut == null || seasonStates.length != 4
                || nextStates.length != 4 || tIn.length != 4 || tOut.length != 4
                || fluxIn.length != 4 || fluxOut.length != 4)
            throw new IllegalArgumentException("P28AnnualMap.applySeasonalBlockTF: 需要 4 季状态/掩码/通量");
        for (int s = 0; s < 4; s++)
            if (seasonStates[s] == null || seasonStates[s].length != n
                    || nextStates[s] == null || nextStates[s].length != n
                    || tIn[s] == null || tIn[s].length != n3
                    || tOut[s] == null || tOut[s].length != n3
                    || fluxIn[s] == null || fluxIn[s].length != nf
                    || fluxOut[s] == null || fluxOut[s].length != nf)
                throw new IllegalArgumentException("P28AnnualMap.applySeasonalBlockTF: 长度不匹配");
        if (!WARMED) {
            WARMED = true;
            applyOnceImpl(x, g, worldSeed, f, null, null, seasonStates, nextStates, null,
                    tIn, tOut, null, fluxIn, fluxOut, null);
        }
        return applyOnceImpl(x, g, worldSeed, f, null, null, seasonStates, nextStates, null,
                tIn, tOut, null, fluxIn, fluxOut, null);
    }

    /**
     * 2026-12-20（阶段 A）：四季块 + Stage B→C 通量外层，T 活动集在 map 内自洽求解，
     * 只把季末 T 活动集捕获到 captureTMask（不把它作为固定输入）。
     * 这样 inner 解不会出现 T<<Tf 的过冷分支；固定 mask 的 JVP 可用上一 Newton 基态捕获的 mask。
     */
    public static double[] applySeasonalBlockTFActive(double[] x, double[][] seasonStates,
                                                      double[][] nextStates, boolean[][] captureTMask,
                                                      double[][] fluxIn, double[][] fluxOut,
                                                      OceanGrid g, int worldSeed, SeaSurfaceForcing f) {
        int n = size(g, f);
        int n3 = g.nx * g.ny * g.nz;
        int nf = AdvectionDiffusionSolver.P28_SEASONFLUX_COUNT * g.nx * g.ny;
        if (seasonStates == null || nextStates == null || captureTMask == null
                || seasonStates.length != 4 || nextStates.length != 4
                || captureTMask.length != 4 || fluxIn == null || fluxOut == null
                || fluxIn.length != 4 || fluxOut.length != 4)
            throw new IllegalArgumentException("P28AnnualMap.applySeasonalBlockTFActive: 参数长度不匹配");
        for (int s = 0; s < 4; s++)
            if (seasonStates[s] == null || seasonStates[s].length != n
                    || nextStates[s] == null || nextStates[s].length != n
                    || captureTMask[s] == null || captureTMask[s].length != n3
                    || fluxIn[s] == null || fluxIn[s].length != nf
                    || fluxOut[s] == null || fluxOut[s].length != nf)
                throw new IllegalArgumentException("P28AnnualMap.applySeasonalBlockTFActive: 长度不匹配");
        if (!WARMED) {
            WARMED = true;
            applyOnceImpl(x, g, worldSeed, f, null, null, seasonStates, nextStates, null,
                    null, null, captureTMask, fluxIn, fluxOut, null);
        }
        return applyOnceImpl(x, g, worldSeed, f, null, null, seasonStates, nextStates, null,
                null, null, captureTMask, fluxIn, fluxOut, null);
    }

    /** 2026-12-20（A2 初值）：正常年映射运行一次，并抓取四季季末打包状态（不改物理）。 */
    public static double[] captureSeasonalBlock(double[] x, double[][] nextStates,
                                                OceanGrid g, int worldSeed, SeaSurfaceForcing f) {
        int n = size(g, f);
        if (nextStates == null || nextStates.length != 4)
            throw new IllegalArgumentException("P28AnnualMap.captureSeasonalBlock: 需要 4 个季节状态");
        for (int s = 0; s < 4; s++)
            if (nextStates[s] == null || nextStates[s].length != n)
                throw new IllegalArgumentException("P28AnnualMap.captureSeasonalBlock: 状态长度不匹配");
        if (!WARMED) {
            WARMED = true;
            applyOnceImpl(x, g, worldSeed, f, null, null, null, null, nextStates, null, null, null, null, null, null);
        }
        return applyOnceImpl(x, g, worldSeed, f, null, null, null, null, nextStates, null, null, null, null, null, null);
    }

    /** 抓取正常年映射四季状态 + 四季 T 冻结活动集掩码（只读）。 */
    public static double[] captureSeasonalBlockT(double[] x, double[][] nextStates,
                                                 boolean[][] nextTMask, OceanGrid g, int worldSeed,
                                                 SeaSurfaceForcing f) {
        int n = size(g, f);
        int n3 = g.nx * g.ny * g.nz;
        if (nextStates == null || nextTMask == null || nextStates.length != 4
                || nextTMask.length != 4)
            throw new IllegalArgumentException("P28AnnualMap.captureSeasonalBlockT: 需要 4 个季节状态/掩码");
        for (int s = 0; s < 4; s++)
            if (nextStates[s] == null || nextStates[s].length != n
                    || nextTMask[s] == null || nextTMask[s].length != n3)
                throw new IllegalArgumentException("P28AnnualMap.captureSeasonalBlockT: 长度不匹配");
        if (!WARMED) {
            WARMED = true;
            applyOnceImpl(x, g, worldSeed, f, null, null, null, null, nextStates, null, null, nextTMask, null, null, null);
        }
        return applyOnceImpl(x, g, worldSeed, f, null, null, null, null, nextStates, null, null, nextTMask, null, null, null);
    }

    /** 抓取正常年映射四季状态 + T 掩码 + Stage B→C 通量场（只读）。 */
    public static double[] captureSeasonalBlockTF(double[] x, double[][] nextStates,
                                                  boolean[][] nextTMask, double[][] nextFlux,
                                                  OceanGrid g, int worldSeed, SeaSurfaceForcing f) {
        int n = size(g, f);
        int n3 = g.nx * g.ny * g.nz;
        int nf = AdvectionDiffusionSolver.P28_SEASONFLUX_COUNT * g.nx * g.ny;
        if (nextStates == null || nextTMask == null || nextFlux == null
                || nextStates.length != 4 || nextTMask.length != 4 || nextFlux.length != 4)
            throw new IllegalArgumentException("P28AnnualMap.captureSeasonalBlockTF: 需要 4 季状态/掩码/通量");
        for (int s = 0; s < 4; s++)
            if (nextStates[s] == null || nextStates[s].length != n
                    || nextTMask[s] == null || nextTMask[s].length != n3
                    || nextFlux[s] == null || nextFlux[s].length != nf)
                throw new IllegalArgumentException("P28AnnualMap.captureSeasonalBlockTF: 长度不匹配");
        if (!WARMED) {
            WARMED = true;
            applyOnceImpl(x, g, worldSeed, f, null, null, null, null, nextStates,
                    null, null, nextTMask, null, null, nextFlux);
        }
        return applyOnceImpl(x, g, worldSeed, f, null, null, null, null, nextStates,
                null, null, nextTMask, null, null, nextFlux);
    }

    /**
     * 实验性：抓取四季季初完整打包状态（每季季前 blocked 装入之后、steadyCoreStepCoupled 之前）。
     * 与 captureSeasonalBlockTF 的「Stage B 后、Stage C 前」季末捕获不同，这里包含上一季 Stage C 后的 S/wAtm。
     */
    public static double[] captureSeasonalStart(double[] x, double[][] startStates,
                                                OceanGrid g, int worldSeed, SeaSurfaceForcing f) {
        int n = size(g, f);
        if (startStates == null || startStates.length != 4)
            throw new IllegalArgumentException("P28AnnualMap.captureSeasonalStart: 需要 4 个季节状态");
        for (int s = 0; s < 4; s++)
            if (startStates[s] == null || startStates[s].length != n)
                throw new IllegalArgumentException("P28AnnualMap.captureSeasonalStart: 状态长度不匹配");
        double[][] old = START_CAPTURE_NEXT;
        START_CAPTURE_NEXT = startStates;
        try {
            if (!WARMED) {
                WARMED = true;
                applyOnceImpl(x, g, worldSeed, f, null, null, null, null, null,
                        null, null, null, null, null, null);
            }
            return applyOnceImpl(x, g, worldSeed, f, null, null, null, null, null,
                    null, null, null, null, null, null);
        } finally {
            START_CAPTURE_NEXT = old;
        }
    }

    private static double[] applyOnceImpl(double[] x, OceanGrid g, int worldSeed, SeaSurfaceForcing f,
                                          double[] hSeq, double[] hNext,
                                          double[][] seasonStates, double[][] nextStates,
                                          double[][] captureNext,
                                          boolean[][] tIn, boolean[][] tOut,
                                          boolean[][] captureTMask,
                                          double[][] fluxIn, double[][] fluxOut,
                                          double[][] captureFlux) {
        if (f.boundaryLayerProfileSize() != ABL_PROFILE_SIZE) {
            throw new IllegalStateException("P28AnnualMap: forcing 不支持 12 数 ABL 剖面，size="
                    + f.boundaryLayerProfileSize());
        }
        boolean oldKT = AdvectionDiffusionSolver.P28_KT_MLD;
        boolean oldSC = AdvectionDiffusionSolver.P28_SELF_CONSISTENT;
        boolean oldSkipPost = AdvectionDiffusionSolver.P28_SKIP_TS_POST;
        boolean oldAudit = AdvectionDiffusionSolver.P28_SELF_AUDIT;
        boolean oldSab = AdvectionDiffusionSolver.P28_S_AB_ON;
        boolean oldScDebug = AdvectionDiffusionSolver.P28_SC_DEBUG;
        boolean oldMomentum = AdvectionDiffusionSolver.P28_UPDATE_MOMENTUM;
        boolean oldTSeasonal = AdvectionDiffusionSolver.P28_T_SEASONAL_ON;
        boolean oldEnergyOn = P28EnergyLedger.ON;
        int oldNewtonMax = AdvectionDiffusionSolver.P28_NEWTON_MAX;
        double oldSeasonSeconds = AdvectionDiffusionSolver.SEASON_SECONDS;
        int oldSubsteps = AdvectionDiffusionSolver.SUBSTEPS;
        boolean oldHseqOn = AdvectionDiffusionSolver.P28_HSEQ_ON;
        double[] oldHseqAll = AdvectionDiffusionSolver.P28_HSEQ_ALL;
        double[] oldHseqNext = AdvectionDiffusionSolver.P28_HSEQ_NEXT;
        int oldHseqSeason = AdvectionDiffusionSolver.P28_HSEQ_SEASON;
        boolean oldSbOn = AdvectionDiffusionSolver.P28_SEASONBLOCK_ON;
        double[][] oldSbAll = AdvectionDiffusionSolver.P28_SEASONBLOCK_ALL;
        double[][] oldSbNext = AdvectionDiffusionSolver.P28_SEASONBLOCK_NEXT;
        int oldSbSeason = AdvectionDiffusionSolver.P28_SEASONBLOCK_SEASON;
        boolean oldCapOn = AdvectionDiffusionSolver.P28_SBCAPTURE_ON;
        double[][] oldCapNext = AdvectionDiffusionSolver.P28_SBCAPTURE_NEXT;
        int oldCapSeason = AdvectionDiffusionSolver.P28_SBCAPTURE_SEASON;
        boolean oldTMaskOn = AdvectionDiffusionSolver.P28_TMASK_OUTER_ON;
        boolean[][] oldTMaskIn = AdvectionDiffusionSolver.P28_TMASK_OUTER_IN;
        boolean[][] oldTMaskOut = AdvectionDiffusionSolver.P28_TMASK_OUTER_OUT;
        int oldTMaskSlot = AdvectionDiffusionSolver.P28_TMASK_OUTER_SLOT;
        boolean oldTmCapOn = AdvectionDiffusionSolver.P28_TMASK_CAPTURE_ON;
        boolean[][] oldTmCapNext = AdvectionDiffusionSolver.P28_TMASK_CAPTURE_NEXT;
        int oldTmCapSlot = AdvectionDiffusionSolver.P28_TMASK_CAPTURE_SLOT;
        boolean oldFluxOn = AdvectionDiffusionSolver.P28_SEASONFLUX_ON;
        double[][] oldFluxAll = AdvectionDiffusionSolver.P28_SEASONFLUX_ALL;
        double[][] oldFluxNext = AdvectionDiffusionSolver.P28_SEASONFLUX_NEXT;
        int oldFluxSlot = AdvectionDiffusionSolver.P28_SEASONFLUX_SLOT;
        boolean oldFluxCapOn = AdvectionDiffusionSolver.P28_SEASONFLUX_CAPTURE_ON;
        double[][] oldFluxCapNext = AdvectionDiffusionSolver.P28_SEASONFLUX_CAPTURE_NEXT;
        int oldFluxCapSlot = AdvectionDiffusionSolver.P28_SEASONFLUX_CAPTURE_SLOT;
        try {
            // 年映射的固定物理配置：h 预后（KT）、全列 ABL 推进、干净季节核（无 T/S post-step）。
            // 原型：默认仍走旧路径，避免在能量账本适配前破坏生产；验证时用 -Deoh.p28.sc=true。
            AdvectionDiffusionSolver.P28_SELF_CONSISTENT = Boolean.getBoolean("eoh.p28.sc");
            AdvectionDiffusionSolver.P28_KT_MLD = true;
            AdvectionDiffusionSolver.P28_SKIP_TS_POST = true;
            AdvectionDiffusionSolver.P28_SELF_AUDIT = false;
            AdvectionDiffusionSolver.P28_S_AB_ON = false;
            AdvectionDiffusionSolver.P28_SC_DEBUG = Boolean.getBoolean("eoh.p28.scdebug");
            AdvectionDiffusionSolver.P28_UPDATE_MOMENTUM = true;
            AdvectionDiffusionSolver.P28_T_SEASONAL_ON = true;
            // 2026-12-20（P28-7 根因修复）：KT hLimit 与生产同一口径：仅 KppBoundaryLayer.ON 时用
            // KPP OBL 深度，否则用连续插值的 jumpDepthM。不再保留年映射专用的 OBL 覆盖开关——
            // OBL 的 bulk-Ri 首层穿越判据在近中性层结处会从整柱跳到 max(1 m)，曾使 h 压到 dz0、
            // 下一季结出 ~1.4 m 冰而造成地图残差跳变（证据见 工作目录/中期/P0-7-*.md）。
            P28EnergyLedger.ON = P28EnergyLedger.ENABLED;
            if (P28EnergyLedger.ON) P28EnergyLedger.reset();
            AdvectionDiffusionSolver.P28_NEWTON_MAX =
                    Integer.getInteger("eoh.p28.mapnewtonmax", 12);
            AdvectionDiffusionSolver.SEASON_SECONDS =
                    com.EyeOfHarmonyBuffer.sim.world.WorldContract.DAYS_PER_YEAR * 86400.0 / 4.0;
            AdvectionDiffusionSolver.SUBSTEPS = AdvectionDiffusionSolver.substepsFor(4);

            OceanState st = new OceanState(g);
            AnnualMap.unpackPrognostic(x, st);
            Object[] mapSnap = StaticOceanSolver.snapshotStatics();
            World.beginSolve();
            try {
                SimClimate.clearCache();
                f.clearMemo();
                Atmosphere.setZonalLandSeed(worldSeed);
                Atmosphere.OCEAN_BASE_PROVIDER = null;
                Atmosphere.TATM_PROVIDER = null;
                unpackState(x, st, g, f, 0.0);
                LAST_MAX_T_OUTER = 0;
                LAST_MAX_T_OUTER_DT = 0.0;
                for (int si = 0; si < 4; si++) {
                    double theta = 2.0 * Math.PI * si / 4.0;
                    if (hSeq != null) {
                        int n2h = g.nx * g.ny;
                        System.arraycopy(hSeq, si * n2h, st.mixedLayerDepth, 0, n2h);
                        AdvectionDiffusionSolver.P28_HSEQ_ON = true;
                        AdvectionDiffusionSolver.P28_HSEQ_ALL = hSeq;
                        AdvectionDiffusionSolver.P28_HSEQ_NEXT = hNext;
                        AdvectionDiffusionSolver.P28_HSEQ_SEASON = si;
                    }
                    if (seasonStates != null) {
                        int n3h = g.nx * g.ny * g.nz, n2h = g.nx * g.ny;
                        double[] tmp = seasonStates[si].clone();
                        System.arraycopy(st.t, 0, tmp, 0, n3h);
                        System.arraycopy(st.s, 0, tmp, n3h, n3h);
                        System.arraycopy(st.wAtm, 0, tmp, 2 * n3h, n2h);
                        unpackState(tmp, st, g, f, theta);
                        AdvectionDiffusionSolver.P28_SEASONBLOCK_ON = true;
                        AdvectionDiffusionSolver.P28_SEASONBLOCK_ALL = seasonStates;
                        AdvectionDiffusionSolver.P28_SEASONBLOCK_NEXT = nextStates;
                        AdvectionDiffusionSolver.P28_SEASONBLOCK_SEASON = si;
                    }
                    if (captureNext != null) {
                        AdvectionDiffusionSolver.P28_SBCAPTURE_ON = true;
                        AdvectionDiffusionSolver.P28_SBCAPTURE_NEXT = captureNext;
                        AdvectionDiffusionSolver.P28_SBCAPTURE_SEASON = si;
                    }
                    if (tIn != null) {
                        AdvectionDiffusionSolver.P28_TMASK_OUTER_ON = true;
                        AdvectionDiffusionSolver.P28_TMASK_OUTER_IN = tIn;
                        AdvectionDiffusionSolver.P28_TMASK_OUTER_OUT = tOut;
                        AdvectionDiffusionSolver.P28_TMASK_OUTER_SLOT = si;
                    }
                    if (captureTMask != null) {
                        AdvectionDiffusionSolver.P28_TMASK_CAPTURE_ON = true;
                        AdvectionDiffusionSolver.P28_TMASK_CAPTURE_NEXT = captureTMask;
                        AdvectionDiffusionSolver.P28_TMASK_CAPTURE_SLOT = si;
                    }
                    if (fluxIn != null) {
                        AdvectionDiffusionSolver.P28_SEASONFLUX_ON = true;
                        AdvectionDiffusionSolver.P28_SEASONFLUX_ALL = fluxIn;
                        AdvectionDiffusionSolver.P28_SEASONFLUX_NEXT = fluxOut;
                        AdvectionDiffusionSolver.P28_SEASONFLUX_SLOT = si;
                    }
                    if (captureFlux != null) {
                        AdvectionDiffusionSolver.P28_SEASONFLUX_CAPTURE_ON = true;
                        AdvectionDiffusionSolver.P28_SEASONFLUX_CAPTURE_NEXT = captureFlux;
                        AdvectionDiffusionSolver.P28_SEASONFLUX_CAPTURE_SLOT = si;
                    }
                    if (START_CAPTURE_NEXT != null && si < START_CAPTURE_NEXT.length
                            && START_CAPTURE_NEXT[si] != null) {
                        double[] snapStart = packState(st, g, f, theta);
                        System.arraycopy(snapStart, 0, START_CAPTURE_NEXT[si], 0,
                                Math.min(snapStart.length, START_CAPTURE_NEXT[si].length));
                    }
                    AdvectionDiffusionSolver.steadyCoreStepCoupled(g, st, f, theta, 800);
                    if (Boolean.getBoolean("eoh.p28.vdiag")) diagVertical(st, g, si);
                    LAST_MAX_T_OUTER = Math.max(LAST_MAX_T_OUTER, AdvectionDiffusionSolver.P28_LAST_T_OUTER);
                    LAST_MAX_T_OUTER_DT = Math.max(LAST_MAX_T_OUTER_DT,
                            AdvectionDiffusionSolver.P28_LAST_T_OUTER_DT);
                }
                // 5. 输出同一季节相位（季 3 末 → 次年季 0 初），不做年均平均/年均后处理。
                return packState(st, g, f, 0.0);
            } finally {
                World.endSolve();
                StaticOceanSolver.restoreStatics(mapSnap);
                SimClimate.clearCache();
                f.clearMemo();
            }
        } finally {
            AdvectionDiffusionSolver.P28_KT_MLD = oldKT;
            AdvectionDiffusionSolver.P28_SELF_CONSISTENT = oldSC;
            AdvectionDiffusionSolver.P28_SKIP_TS_POST = oldSkipPost;
            AdvectionDiffusionSolver.P28_SELF_AUDIT = oldAudit;
            AdvectionDiffusionSolver.P28_S_AB_ON = oldSab;
            AdvectionDiffusionSolver.P28_SC_DEBUG = oldScDebug;
            AdvectionDiffusionSolver.P28_UPDATE_MOMENTUM = oldMomentum;
            AdvectionDiffusionSolver.P28_T_SEASONAL_ON = oldTSeasonal;
            P28EnergyLedger.ON = oldEnergyOn;
            AdvectionDiffusionSolver.P28_NEWTON_MAX = oldNewtonMax;
            AdvectionDiffusionSolver.SEASON_SECONDS = oldSeasonSeconds;
            AdvectionDiffusionSolver.SUBSTEPS = oldSubsteps;
            AdvectionDiffusionSolver.P28_HSEQ_ON = oldHseqOn;
            AdvectionDiffusionSolver.P28_HSEQ_ALL = oldHseqAll;
            AdvectionDiffusionSolver.P28_HSEQ_NEXT = oldHseqNext;
            AdvectionDiffusionSolver.P28_HSEQ_SEASON = oldHseqSeason;
            AdvectionDiffusionSolver.P28_SEASONBLOCK_ON = oldSbOn;
            AdvectionDiffusionSolver.P28_SEASONBLOCK_ALL = oldSbAll;
            AdvectionDiffusionSolver.P28_SEASONBLOCK_NEXT = oldSbNext;
            AdvectionDiffusionSolver.P28_SEASONBLOCK_SEASON = oldSbSeason;
            AdvectionDiffusionSolver.P28_SBCAPTURE_ON = oldCapOn;
            AdvectionDiffusionSolver.P28_SBCAPTURE_NEXT = oldCapNext;
            AdvectionDiffusionSolver.P28_SBCAPTURE_SEASON = oldCapSeason;
            AdvectionDiffusionSolver.P28_TMASK_OUTER_ON = oldTMaskOn;
            AdvectionDiffusionSolver.P28_TMASK_OUTER_IN = oldTMaskIn;
            AdvectionDiffusionSolver.P28_TMASK_OUTER_OUT = oldTMaskOut;
            AdvectionDiffusionSolver.P28_TMASK_OUTER_SLOT = oldTMaskSlot;
            AdvectionDiffusionSolver.P28_TMASK_CAPTURE_ON = oldTmCapOn;
            AdvectionDiffusionSolver.P28_TMASK_CAPTURE_NEXT = oldTmCapNext;
            AdvectionDiffusionSolver.P28_TMASK_CAPTURE_SLOT = oldTmCapSlot;
            AdvectionDiffusionSolver.P28_SEASONFLUX_ON = oldFluxOn;
            AdvectionDiffusionSolver.P28_SEASONFLUX_ALL = oldFluxAll;
            AdvectionDiffusionSolver.P28_SEASONFLUX_NEXT = oldFluxNext;
            AdvectionDiffusionSolver.P28_SEASONFLUX_SLOT = oldFluxSlot;
            AdvectionDiffusionSolver.P28_SEASONFLUX_CAPTURE_ON = oldFluxCapOn;
            AdvectionDiffusionSolver.P28_SEASONFLUX_CAPTURE_NEXT = oldFluxCapNext;
            AdvectionDiffusionSolver.P28_SEASONFLUX_CAPTURE_SLOT = oldFluxCapSlot;
        }
    }

    /** DEFAULT-OFF diagnostic only: measure deep vertical velocity/ventilation inside the annual map. */
    private static void diagVertical(OceanState st, OceanGrid g, int si) {
        int nx = g.nx, ny = g.ny;
        double maxW = 0.0, sumAbsDeep = 0.0, sumDeep = 0.0, maxWT = 0.0;
        double maxWC = 0.0, sumAbsDeepC = 0.0, sumDeepC = 0.0, maxWCT = 0.0;
        int nDeep = 0, nAll = 0;
        for (int j = 1; j < ny - 1; j++) {
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int wl = g.wetLayers[g.idx(i, j)];
                double depth = 0.0;
                for (int k = 0; k < wl; k++) {
                    depth += g.dz[k];
                    int q = st.idx(i, j, k);
                    double w = st.wF[q];
                    double wc = st.w[q];
                    if (!Double.isFinite(w)) continue;
                    maxW = Math.max(maxW, Math.abs(w));
                    if (Double.isFinite(wc)) {
                        maxWC = Math.max(maxWC, Math.abs(wc));
                    }
                    nAll++;
                    if (depth > 1000.0) {
                        sumAbsDeep += Math.abs(w);
                        sumDeep += w;
                        if (Double.isFinite(wc)) { sumAbsDeepC += Math.abs(wc); sumDeepC += wc; }
                        nDeep++;
                        if (k + 1 < wl) {
                            double gradT = (st.t[q] - st.t[st.idx(i, j, k + 1)]) / g.dz[k];
                            maxWT = Math.max(maxWT, Math.abs(w * gradT));
                            maxWCT = Math.max(maxWCT, Math.abs(wc * gradT));
                        }
                    }
                }
            }
        }
        double deepMeanAbs = nDeep > 0 ? sumAbsDeep / nDeep : 0.0;
        double ventYears = deepMeanAbs > 0.0 ? 2000.0 / deepMeanAbs / (365.25 * 86400.0) : Double.POSITIVE_INFINITY;
        System.out.println(String.format(java.util.Locale.ROOT,
                "P28VDIAG si=%d max|wF|=%.3e nAll=%d deepMeanAbs=%.3e deepMean=%.3e deepN=%d ventYears=%.1f max|wFTz|=%.3e",
                si, maxW, nAll, deepMeanAbs, nDeep > 0 ? sumDeep / nDeep : 0.0, nDeep, ventYears, maxWT));
        System.out.println(String.format(java.util.Locale.ROOT,
                "P28VDIAG-CELL si=%d max|w|=%.3e deepMeanAbs=%.3e deepMean=%.3e max|wTz|=%.3e",
                si, maxWC, nDeep > 0 ? sumAbsDeepC / nDeep : 0.0,
                nDeep > 0 ? sumDeepC / nDeep : 0.0, maxWCT));
    }
}
