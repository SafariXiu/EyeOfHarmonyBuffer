package com.EyeOfHarmonyBuffer.sim.ocean.staticcore;

/** A computed ocean candidate. Domain validation is not a steady-state certificate. */
public final class OceanSolution {
    public enum Qualification { UNVERIFIED_CANDIDATE }
    public final Qualification qualification = Qualification.UNVERIFIED_CANDIDATE;

    public final OceanCacheKey key;
    public final OceanState state;
    public final double[] surfaceT;
    public final int baroIterations;
    public final int advIterations;
    public final double baroResidual;
    public final double advResidual;
    /** 正压流函数极值（m^2/s）与代理 MOC（Sv）。 */
    public final double psiMin, psiMax, mocSv;
    public final double salinityBudgetMax, salinityBudgetMean;

    /**
     * ★ 2026-11-06（用户裁决）：**逐季的表层 T**（长度 = 季节数，每个 nx*ny；可能为 null）。
     *
     * <p>为什么需要：上升流、季节性岸流、冬季混合层都是**季节**现象；
     * 只存年均的话，它们在年均场里会互相抵消（NUPWELL 四版实测 corr≈0 就是这个原因）。
     * <p>只存不算 ⇒ 年均路径逐位不变。
     */
    public final double[][] surfaceTBySeason;
    // The last coupled solve consumed this exact field, not a reconstruction from its output.
    double[][] forcingAir;
    private com.EyeOfHarmonyBuffer.sim.atmos.Atmosphere.OceanBaseProvider baseProvider;
    private com.EyeOfHarmonyBuffer.sim.atmos.Atmosphere.TatmProvider airProvider;

    void restoreAtmosphere() {
        if (forcingAir != null && airProvider == null) {
            baseProvider = AirSeaCoupling.baseProvider(AirSeaCoupling.zonalMeanSST(surfaceT, state.grid), state.grid);
            airProvider = AirSeaCoupling.tatmProvider(forcingAir, state.grid);
        }
        com.EyeOfHarmonyBuffer.sim.atmos.Atmosphere.OCEAN_BASE_PROVIDER = baseProvider;
        com.EyeOfHarmonyBuffer.sim.atmos.Atmosphere.TATM_PROVIDER = airProvider;
    }

    public OceanSolution(OceanCacheKey key, OceanState state, double[] surfaceT,
                         int baroIterations, int advIterations,
                         double baroResidual, double advResidual,
                         double psiMin, double psiMax, double mocSv) {
        this(key, state, surfaceT, baroIterations, advIterations, baroResidual, advResidual,
            psiMin, psiMax, mocSv, 0.0, 0.0);
    }

    public OceanSolution(OceanCacheKey key, OceanState state, double[] surfaceT,
                         int baroIterations, int advIterations,
                         double baroResidual, double advResidual,
                         double psiMin, double psiMax, double mocSv,
                         double salinityBudgetMax, double salinityBudgetMean) {
        this(key, state, surfaceT, baroIterations, advIterations, baroResidual, advResidual,
            psiMin, psiMax, mocSv, salinityBudgetMax, salinityBudgetMean, null);
    }

    public OceanSolution(OceanCacheKey key, OceanState state, double[] surfaceT,
                         int baroIterations, int advIterations,
                         double baroResidual, double advResidual,
                         double psiMin, double psiMax, double mocSv,
                         double salinityBudgetMax, double salinityBudgetMean,
                         double[][] surfaceTBySeason) {
        this.surfaceTBySeason = surfaceTBySeason;
        this.key = key;
        this.state = state;
        this.surfaceT = surfaceT;
        this.baroIterations = baroIterations;
        this.advIterations = advIterations;
        this.baroResidual = baroResidual;
        this.advResidual = advResidual;
        this.psiMin = psiMin;
        this.psiMax = psiMax;
        this.mocSv = mocSv;
        this.salinityBudgetMax = salinityBudgetMax;
        this.salinityBudgetMean = salinityBudgetMean;
    }

    /** Necessary state-domain checks only. This does not certify an annual fixed point. */
    public void requirePhysicalDomain() {
        OceanGrid g = state.grid;
        for (int j = 1; j < g.ny - 1; j++) for (int i = 0; i < g.nx; i++) {
            int js = g.idx(i,j);
            nonnegative(state.wAtm[js], "vapor", js);
            if (!g.isWet(i,j)) continue;
            kelvin(surfaceT[js], js);
            if (forcingAir != null) for (double[] season : forcingAir) kelvin(season[js], js);
            if (!Double.isFinite(state.surfaceW[js])) throw invalid("surface velocity", js);
            if (surfaceTBySeason != null) for (double[] season : surfaceTBySeason) kelvin(season[js], js);
            nonnegative(state.iceFraction[js], "ice area", js);
            if (state.iceFraction[js] > 1) throw invalid("ice area", js);
            nonnegative(state.iceThickness[js], "ice", js);
            nonnegative(state.snowThickness[js], "snow", js);
            for (int k = 0; k < g.wetLayers[js]; k++) {
                int q = state.idx(i,j,k);
                kelvin(state.t[q], q);
                nonnegative(state.s[q], "salt", q);
                if (!Double.isFinite(state.u[q]) || !Double.isFinite(state.v[q]) || !Double.isFinite(state.w[q]))
                    throw invalid("velocity", q);
            }
            if (!state.itd.hasThermoState()) continue;
            for (int c = 0; c < IceThicknessDistribution.NCAT; c++) {
                BulkIceState b = state.itd.thermoState(c,js);
                nonnegative(b.snowVolumeM, "snow volume", js);
                nonnegative(b.meltWaterVolumeM, "melt volume", js);
                nonnegative(b.areaFraction, "category area", js);
                if (b.areaFraction > 1 || !Double.isFinite(b.snowEnergyJm2) || !Double.isFinite(b.meltWaterEnergyJm2))
                    throw invalid("ice category", js);
                for (int k = 0; k < b.nIceLayers; k++) {
                    nonnegative(b.layerVolumeM[k], "layer volume", js);
                    nonnegative(b.layerSaltKgM2[k], "layer salt", js);
                    if (!Double.isFinite(b.layerEnergyJm2[k]) || b.layerSaltKgM2[k] > OceanConstants.RHO_ICE*b.layerVolumeM[k])
                        throw invalid("ice layer", js);
                }
            }
        }
    }

    private static void kelvin(double t, int q) {
        if (!(t > 0) || !Double.isFinite(t)) throw invalid("kelvin", q);
    }

    private static void nonnegative(double value, String field, int q) {
        if (!(value >= 0) || !Double.isFinite(value)) throw invalid(field, q);
    }

    private static IllegalStateException invalid(String field, int q) {
        return new IllegalStateException("OCEAN_INVALID_STATE " + field + " index=" + q);
    }
}
