package com.EyeOfHarmonyBuffer.sim.ocean.staticcore;

import com.EyeOfHarmonyBuffer.sim.atmos.Atmosphere;
import com.EyeOfHarmonyBuffer.sim.ocean.SeaSurfaceForcing;
import com.EyeOfHarmonyBuffer.sim.runtime.SimClimate;
import com.EyeOfHarmonyBuffer.sim.world.World;
import com.EyeOfHarmonyBuffer.sim.world.WorldContract;

/**
 * 显式 season T 残差系统的季节步评估器（实验性，默认路径不调用）。
 * 复用 AdvectionDiffusionSolver.steadyCoreStepCoupled 的显式 T 分支、Stage B/C 和 P28AnnualMap
 * 的 seasonStates/fluxStates 接口；不复制物理公式。S/wAtm 可选地按季节参考场固定（Stage 1 T-only）。
 */
public final class P28SeasonTSystem {
    private final OceanGrid g;
    private final SeaSurfaceForcing f;
    private final int seed;
    private final int n3;
    private final int n2;
    private final int nf;
    private final double[] xBase;
    private final double[][] seasonStates;
    private final double[][] fluxStates;
    private final double[][] sRef;
    private final double[][] wRef;
    private final double[][] prevTRef;
    private final double seasonSeconds;

    public static final class Result {
        public double[][] residual;
        public double[][] freeResidual;
        public double[][] tf;
        public boolean[][] ice;
        /** 每季 T 残差评估时刻的状态快照与 gq，供 inactive T 预条件器使用。 */
        public OceanState[] state;
        public double[][] gq;
        IceOceanFluxCoupling.MeltBranch[][] melt;
        /** Coupled evaluations only: wet-cell S and all-column W annual defects. */
        public double[] saltDefect, waterDefect;
        /** Indexed by producing season; state targets (s+1)%4, flux targets s. */
        public double[][] nextState, nextFlux;
        public double[] endT;
        public double[] endState;
    }

    public P28SeasonTSystem(OceanGrid g, SeaSurfaceForcing f, int seed, double[] xBase,
                            double[][] seasonStates, double[][] fluxStates,
                            double[][] sRef, double[][] wRef) {
        this(g, f, seed, xBase, seasonStates, fluxStates, sRef, wRef, null);
    }

    public P28SeasonTSystem(OceanGrid g, SeaSurfaceForcing f, int seed, double[] xBase,
                            double[][] seasonStates, double[][] fluxStates,
                            double[][] sRef, double[][] wRef, double[][] prevTRef) {
        this.g = g;
        this.f = f;
        this.seed = seed;
        this.n3 = g.nx * g.ny * g.nz;
        this.n2 = g.nx * g.ny;
        this.nf = AdvectionDiffusionSolver.P28_SEASONFLUX_COUNT * n2;
        this.xBase = xBase.clone();
        this.seasonStates = seasonStates;
        this.fluxStates = fluxStates;
        this.sRef = sRef;
        this.wRef = wRef;
        this.prevTRef = prevTRef;
        this.seasonSeconds = WorldContract.DAYS_PER_YEAR * 86400.0 / 4.0;
    }

    /** 本系统季节步使用的真实秒数（不要用 AdvectionDiffusionSolver.SEASON_SECONDS 的恢复后默认值）。 */
    public double seasonSeconds() { return seasonSeconds; }

    public Result evaluate(double[][] T4, boolean[][] activeMask) {
        return evaluate(T4, activeMask, null, null);
    }

    /** Fixed branch Jacobian: active T remains an equality T-Tf(S), not a clipped variable.
     * Supply both annual boundary fields or neither; never overwrite them with seasonal data. */
    public Result evaluate(double[][] T4, boolean[][] activeMask, double[] salt, double[] water) {
        return evaluate(T4,activeMask,salt,water,null);
    }

    Result evaluate(double[][] T4, boolean[][] activeMask, double[] salt, double[] water,
                    IceOceanFluxCoupling.MeltBranch[][] linearize) {
        return evaluate(T4,activeMask,salt,water,linearize,null);
    }

    /** One explicit year, with a separate post-ice temperature at the year boundary. */
    public Result evaluateCarried(double[][] t, boolean[][] mask, double[] salt, double[] water, double[] startT) {
        if (startT==null || startT.length!=n3 || prevTRef!=null || salt==null || water==null)
            throw new IllegalArgumentException("carried year requires annual T/S/W without seasonal overrides");
        return evaluate(t,mask,salt,water,null,startT);
    }

    Result evaluate(double[][] T4, boolean[][] activeMask, double[] salt, double[] water,
                            IceOceanFluxCoupling.MeltBranch[][] linearize, double[] startT) {
        if (startT!=null && (prevTRef!=null || startT.length!=n3))
            throw new IllegalArgumentException("incompatible annual temperature");
        boolean coupled = salt != null || water != null;
        if (coupled && (salt == null || water == null || salt.length != n3 || water.length != n2
                || sRef != null || wRef != null || activeMask == null))
            throw new IllegalArgumentException("Expected annual S/W and mask without seasonal overrides");
        if (T4 == null || T4.length != 4)
            throw new IllegalArgumentException("P28SeasonTSystem: T4 must be 4 seasons");
        for (int s = 0; s < 4; s++)
            if (T4[s] == null || T4[s].length != n3)
                throw new IllegalArgumentException("P28SeasonTSystem: T4[" + s + "] length");
        if (f.boundaryLayerProfileSize() != 12)
            throw new IllegalStateException("P28SeasonTSystem: forcing ABL profile size != 12");
        if (seasonStates != null) {
            if (seasonStates.length != 4) throw new IllegalArgumentException("seasonStates length");
            for (int s = 0; s < 4; s++)
                if (seasonStates[s] == null || seasonStates[s].length != xBase.length)
                    throw new IllegalArgumentException("seasonStates[" + s + "] length");
        }
        if (fluxStates != null) {
            if (fluxStates.length != 4) throw new IllegalArgumentException("fluxStates length");
            for (int s = 0; s < 4; s++)
                if (fluxStates[s] == null || fluxStates[s].length != nf)
                    throw new IllegalArgumentException("fluxStates[" + s + "] length");
        }
        boolean oldKT = AdvectionDiffusionSolver.P28_KT_MLD;
        boolean oldSC = AdvectionDiffusionSolver.P28_SELF_CONSISTENT;
        boolean oldSkipPost = AdvectionDiffusionSolver.P28_SKIP_TS_POST;
        boolean oldAudit = AdvectionDiffusionSolver.P28_SELF_AUDIT;
        boolean oldSab = AdvectionDiffusionSolver.P28_S_AB_ON;
        boolean oldScDebug = AdvectionDiffusionSolver.P28_SC_DEBUG;
        boolean oldMomentum = AdvectionDiffusionSolver.P28_UPDATE_MOMENTUM;
        boolean oldTSeasonal = AdvectionDiffusionSolver.P28_T_SEASONAL_ON;
        boolean oldEnergy = P28EnergyLedger.ON;
        int oldNewtonMax = AdvectionDiffusionSolver.P28_NEWTON_MAX;
        double oldSeasonSeconds = AdvectionDiffusionSolver.SEASON_SECONDS;
        int oldSubsteps = AdvectionDiffusionSolver.SUBSTEPS;
        boolean oldSb = AdvectionDiffusionSolver.P28_SEASONBLOCK_ON;
        double[][] oldSbAll = AdvectionDiffusionSolver.P28_SEASONBLOCK_ALL;
        double[][] oldSbNext = AdvectionDiffusionSolver.P28_SEASONBLOCK_NEXT;
        int oldSbSeason = AdvectionDiffusionSolver.P28_SEASONBLOCK_SEASON;
        boolean oldFlux = AdvectionDiffusionSolver.P28_SEASONFLUX_ON;
        double[][] oldFluxAll = AdvectionDiffusionSolver.P28_SEASONFLUX_ALL;
        double[][] oldFluxNext = AdvectionDiffusionSolver.P28_SEASONFLUX_NEXT;
        int oldFluxSlot = AdvectionDiffusionSolver.P28_SEASONFLUX_SLOT;
        boolean oldExp = AdvectionDiffusionSolver.P28_EXPLICIT_T_ON;
        double[] oldExpPrev = AdvectionDiffusionSolver.P28_EXPLICIT_T_PREV;
        boolean[] oldExpFixed = AdvectionDiffusionSolver.P28_EXPLICIT_FIXED_IN;
        double[] oldExpRes = AdvectionDiffusionSolver.P28_EXPLICIT_RES_OUT;
        double[] oldExpFree = AdvectionDiffusionSolver.P28_EXPLICIT_FREE_RES_OUT;
        double[] oldExpTf = AdvectionDiffusionSolver.P28_EXPLICIT_TF_OUT;
        boolean[] oldExpIce = AdvectionDiffusionSolver.P28_EXPLICIT_ICE_OUT;
        OceanState oldExpState = AdvectionDiffusionSolver.P28_EXPLICIT_STATE_OUT;
        double[] oldExpGq = AdvectionDiffusionSolver.P28_EXPLICIT_GQ_OUT;
        double[] oldExpCur = AdvectionDiffusionSolver.P28_EXPLICIT_T_CURRENT;
        try {
            AdvectionDiffusionSolver.P28_SELF_CONSISTENT = false;
            AdvectionDiffusionSolver.P28_KT_MLD = true;
            AdvectionDiffusionSolver.P28_SKIP_TS_POST = true;
            AdvectionDiffusionSolver.P28_SELF_AUDIT = false;
            AdvectionDiffusionSolver.P28_S_AB_ON = false;
            AdvectionDiffusionSolver.P28_SC_DEBUG = false;
            AdvectionDiffusionSolver.P28_UPDATE_MOMENTUM = true;
            AdvectionDiffusionSolver.P28_T_SEASONAL_ON = true;
            P28EnergyLedger.ON = false;
            AdvectionDiffusionSolver.P28_NEWTON_MAX = 12;
            AdvectionDiffusionSolver.SEASON_SECONDS = seasonSeconds;
            AdvectionDiffusionSolver.SUBSTEPS = AdvectionDiffusionSolver.substepsFor(4);
            OceanState st = new OceanState(g);
            AnnualMap.unpackPrognostic(xBase, st);
            Object[] mapSnap = StaticOceanSolver.snapshotStatics();
            World.beginSolve();
            try {
                SimClimate.clearCache();
                f.clearMemo();
                Atmosphere.setZonalLandSeed(seed);
                Atmosphere.OCEAN_BASE_PROVIDER = null;
                Atmosphere.TATM_PROVIDER = null;
                P28AnnualMap.unpackState(xBase, st, g, f, 0.0);
                if (coupled) {
                    System.arraycopy(salt, 0, st.s, 0, n3);
                    System.arraycopy(water, 0, st.wAtm, 0, n2);
                }
                Result out = new Result();
                out.residual = new double[4][n3];
                out.freeResidual = new double[4][n3];
                out.tf = new double[4][n3];
                out.ice = new boolean[4][n2];
                out.state = new OceanState[4];
                out.gq = new double[4][n2];
                if (coupled) out.melt = new IceOceanFluxCoupling.MeltBranch[4][n2];
                for (int s = 0; s < 4; s++) out.state[s] = new OceanState(g);
                double[][] nextScratch = new double[4][xBase.length];
                double[][] fluxNextScratch = new double[4][nf];
                if (seasonStates != null || startT!=null) out.nextState=nextScratch;
                if (fluxStates != null || out.nextState!=null) out.nextFlux=fluxNextScratch;
                double[] resScratch = new double[n3];
                double[] freeScratch = new double[n3];
                double[] tfScratch = new double[n3];
                boolean[] iceScratch = new boolean[n2];
                AdvectionDiffusionSolver.P28_EXPLICIT_T_ON = true;
                AdvectionDiffusionSolver.P28_EXPLICIT_RES_OUT = resScratch;
                AdvectionDiffusionSolver.P28_EXPLICIT_FREE_RES_OUT = freeScratch;
                AdvectionDiffusionSolver.P28_EXPLICIT_TF_OUT = tfScratch;
                AdvectionDiffusionSolver.P28_EXPLICIT_ICE_OUT = iceScratch;
                for (int s = 0; s < 4; s++) {
                    double theta = 2.0 * Math.PI * s / 4.0;
                    if (seasonStates != null) {
                        double[] tmp = seasonStates[s].clone();
                        System.arraycopy(st.t, 0, tmp, 0, n3);
                        System.arraycopy(st.s, 0, tmp, n3, n3);
                        System.arraycopy(st.wAtm, 0, tmp, 2 * n3, n2);
                        P28AnnualMap.unpackState(tmp, st, g, f, theta);
                    }
                    if (sRef != null && sRef[s] != null)
                        System.arraycopy(sRef[s], 0, st.s, 0, n3);
                    if (wRef != null && wRef[s] != null)
                        System.arraycopy(wRef[s], 0, st.wAtm, 0, n2);
                    // Stage B can warm the column after the T solve. Clone before the core overwrites st.t.
                    double[] prevT = startT!=null ? (s==0 ? startT : st.t.clone())
                            : (prevTRef != null && prevTRef[s] != null) ? prevTRef[s] : T4[(s + 3) & 3];
                    System.arraycopy(prevT, 0, st.t, 0, n3);
                    AdvectionDiffusionSolver.P28_SEASONBLOCK_ON = seasonStates != null;
                    AdvectionDiffusionSolver.P28_SEASONBLOCK_SEASON = s;
                    if (seasonStates != null) {
                        AdvectionDiffusionSolver.P28_SEASONBLOCK_ALL = seasonStates;
                        AdvectionDiffusionSolver.P28_SEASONBLOCK_NEXT = nextScratch;
                    }
                    // Null input captures Stage B for inspection without overriding the Stage C source.
                    AdvectionDiffusionSolver.P28_SEASONFLUX_ON = out.nextFlux != null;
                    if (out.nextFlux != null) {
                        AdvectionDiffusionSolver.P28_SEASONFLUX_ALL = fluxStates;
                        AdvectionDiffusionSolver.P28_SEASONFLUX_NEXT = fluxNextScratch;
                        AdvectionDiffusionSolver.P28_SEASONFLUX_SLOT = s;
                    }
                    AdvectionDiffusionSolver.P28_EXPLICIT_T_PREV = prevT;
                    AdvectionDiffusionSolver.P28_EXPLICIT_T_CURRENT = T4[s];
                    AdvectionDiffusionSolver.P28_EXPLICIT_FIXED_IN =
                            activeMask != null ? activeMask[s] : null;
                    AdvectionDiffusionSolver.P28_EXPLICIT_STATE_OUT = out.state[s];
                    AdvectionDiffusionSolver.P28_EXPLICIT_GQ_OUT = out.gq[s];
                    AdvectionDiffusionSolver.steadyCoreStepCoupled(g, st, f, theta, 800,
                            coupled ? out.melt[s] : null, linearize == null ? null : linearize[s]);
                    if (seasonStates==null && startT!=null)
                        nextScratch[s]=P28AnnualMap.packState(st,g,f,theta);
                    System.arraycopy(resScratch, 0, out.residual[s], 0, n3);
                    System.arraycopy(freeScratch, 0, out.freeResidual[s], 0, n3);
                    System.arraycopy(tfScratch, 0, out.tf[s], 0, n3);
                    System.arraycopy(iceScratch, 0, out.ice[s], 0, n2);
                }
                if (coupled) {
                    if (startT!=null) out.endT=st.t.clone();
                    if (seasonStates==null && startT!=null) out.endState=P28AnnualMap.packState(st,g,f,0.0);
                    out.saltDefect = new double[n3];
                    out.waterDefect = new double[n2];
                    for (int js = 0; js < n2; js++) {
                        out.waterDefect[js] = st.wAtm[js] - water[js];
                        int j = js / g.nx, i = js % g.nx;
                        if (j == 0 || j == g.ny - 1 || !g.isWet(i, j)) continue;
                        for (int k = 0; k < Math.min(g.nz, g.wetLayers[g.idx(i, j)]); k++) {
                            int q = st.idx(i, j, k);
                            out.saltDefect[q] = st.s[q] - salt[q];
                        }
                    }
                }
                return out;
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
            P28EnergyLedger.ON = oldEnergy;
            AdvectionDiffusionSolver.P28_NEWTON_MAX = oldNewtonMax;
            AdvectionDiffusionSolver.SEASON_SECONDS = oldSeasonSeconds;
            AdvectionDiffusionSolver.SUBSTEPS = oldSubsteps;
            AdvectionDiffusionSolver.P28_SEASONBLOCK_ON = oldSb;
            AdvectionDiffusionSolver.P28_SEASONBLOCK_ALL = oldSbAll;
            AdvectionDiffusionSolver.P28_SEASONBLOCK_NEXT = oldSbNext;
            AdvectionDiffusionSolver.P28_SEASONBLOCK_SEASON = oldSbSeason;
            AdvectionDiffusionSolver.P28_SEASONFLUX_ON = oldFlux;
            AdvectionDiffusionSolver.P28_SEASONFLUX_ALL = oldFluxAll;
            AdvectionDiffusionSolver.P28_SEASONFLUX_NEXT = oldFluxNext;
            AdvectionDiffusionSolver.P28_SEASONFLUX_SLOT = oldFluxSlot;
            AdvectionDiffusionSolver.P28_EXPLICIT_T_ON = oldExp;
            AdvectionDiffusionSolver.P28_EXPLICIT_T_PREV = oldExpPrev;
            AdvectionDiffusionSolver.P28_EXPLICIT_FIXED_IN = oldExpFixed;
            AdvectionDiffusionSolver.P28_EXPLICIT_RES_OUT = oldExpRes;
            AdvectionDiffusionSolver.P28_EXPLICIT_FREE_RES_OUT = oldExpFree;
            AdvectionDiffusionSolver.P28_EXPLICIT_TF_OUT = oldExpTf;
            AdvectionDiffusionSolver.P28_EXPLICIT_ICE_OUT = oldExpIce;
            AdvectionDiffusionSolver.P28_EXPLICIT_STATE_OUT = oldExpState;
            AdvectionDiffusionSolver.P28_EXPLICIT_GQ_OUT = oldExpGq;
            AdvectionDiffusionSolver.P28_EXPLICIT_T_CURRENT = oldExpCur;
        }
    }
}
