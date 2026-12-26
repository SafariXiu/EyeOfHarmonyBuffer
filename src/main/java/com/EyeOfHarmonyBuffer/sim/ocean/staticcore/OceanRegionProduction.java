package com.EyeOfHarmonyBuffer.sim.ocean.staticcore;

import com.EyeOfHarmonyBuffer.sim.ocean.DiagnosticSeaSurfaceForcing;
import com.EyeOfHarmonyBuffer.sim2.land.GeoContext;

/** On-demand regional ocean solutions for the production accessors. */
public final class OceanRegionProduction {
    private OceanRegionProduction() {}

    private static final OceanRegionCache CACHE = new OceanRegionCache();
    static {
        CACHE.setLoader(new OceanRegionCache.Loader() {
            @Override public OceanRegionSolution load(OceanRegionKey key) {
                return compute(key);
            }
        });
    }

    /** Construct the same tile geometry without solving or touching the region cache. */
    public static OceanGrid regionGrid(OceanRegionKey key) {
        int nx = 24, ny = 24;
        double minX = OceanRegionGrid.patchMinX(key.regionX);
        double maxX = OceanRegionGrid.patchMaxX(key.regionX);
        double minZ = OceanRegionGrid.patchMinZ(key.regionZ);
        double maxZ = OceanRegionGrid.patchMaxZ(key.regionZ);
        return com.EyeOfHarmonyBuffer.sim.world.World.tile(key.worldSeed, StaticOceanProduction.CELL,
                GeoContext.nearestMetre(minX), GeoContext.nearestMetre(minZ), nx, ny,
                maxX - minX, maxZ - minZ, true);
    }

    /** Open tiles sample the same seed and absolute world X as their terrain. */
    public static DiagnosticSeaSurfaceForcing regionAir(OceanRegionKey key) {
        return new DiagnosticSeaSurfaceForcing(key.worldSeed, StaticOceanProduction.CELL, 12500);
    }

    private static OceanRegionSolution compute(OceanRegionKey key) {
        OceanGrid g = regionGrid(key);
        // ★ 2026-11-24（S0.3）：**不再翻转全局 REGION_ON**。原来整段求解（分钟级）里
        //   全局 REGION_ON=false ⟹ 其它线程（瓦片生成）读到的海洋采样静默退回粗父解，
        //   同坐标不同结果。现在用「只对本线程生效」的旁路：求解线程读父解，别的线程
        //   照常走 region（未命中就在缓存锁上等到解完）。
        StaticOceanProduction.beginRegionBypass();
        try {
            OceanSolution coarse = StaticOceanProduction.solution(key.worldSeed);
            GlobalBoxParent parent = new GlobalBoxParent(coarse);
            DiagnosticSeaSurfaceForcing f = regionAir(key);
            boolean oldProjection = VelocityProjection.OPEN_X, oldSponge = OceanSponge.OPEN_X;
            OceanParent oldParent = VelocityProjection.OPEN_PARENT;
            try {
                VelocityProjection.OPEN_X = true;
                OceanSponge.OPEN_X = true;
                OceanSolution ps = StaticOceanSolver.solve(g, key.worldSeed, f, 0.0, key.landVersion, 0, 5000, parent, 3);
                ps.requirePhysicalDomain();
                return new OceanRegionSolution(key, ps);
            } finally {
                VelocityProjection.OPEN_PARENT = oldParent;
                VelocityProjection.OPEN_X = oldProjection;
                OceanSponge.OPEN_X = oldSponge;
            }
        } finally {
            StaticOceanProduction.endRegionBypass();
        }
    }

    public static OceanSolution solutionAt(int x, int z, int worldSeed) {
        StaticOceanProduction.requireCacheAccess("region");
        // Always take the parent lock before the tile lock (including invalidation).
        synchronized (StaticOceanProduction.class) {
            StaticOceanProduction.prepareGeography();
            StaticOceanProduction.requireCandidateMode();
            OceanRegionKey key = OceanRegionGrid.keyAt(worldSeed, x, z, 1,
                    StaticOceanSolver.SOLVER_VERSION, OceanRegionKey.QUALITY_FAST);
            return CACHE.get(key).solution;
        }
    }

    static void invalidate() {
        CACHE.clear();
    }

    private static int cell(OceanGrid g, int x, int z) {
        int i = (int) Math.floor(((double)x - g.x0) / g.dx);
        int j = (int) Math.floor(((double)z - g.z0) / g.dy);
        if (i < 0 || i >= g.nx || j < 0 || j >= g.ny || !g.isWet(i,j)) return -1;
        return g.idx(i,j);
    }

    public static boolean wetAt(int x, int z, int worldSeed) {
        return cell(solutionAt(x,z,worldSeed).state.grid,x,z) >= 0;
    }

    static double atTSeason(int x, int z, int worldSeed, int season) {
        OceanSolution s = solutionAt(x,z,worldSeed);
        int q = cell(s.state.grid,x,z);
        double[][] seasons = s.surfaceTBySeason;
        if (q < 0 || seasons == null || season < 0 || season >= seasons.length || seasons[season] == null)
            return Double.NaN;
        return seasons[season][q];
    }

    public static double atT(int x, int z, int worldSeed) {
        OceanSolution s = solutionAt(x,z,worldSeed);
        int q = cell(s.state.grid,x,z);
        return q < 0 ? Double.NaN : s.surfaceT[q];
    }

    public static double atS(int x, int z, int worldSeed) {
        OceanSolution s = solutionAt(x,z,worldSeed);
        int q = cell(s.state.grid,x,z);
        return q < 0 ? Double.NaN : s.state.s[q];
    }

    public static double atU(int x, int z, int worldSeed) {
        OceanSolution s = solutionAt(x,z,worldSeed);
        int q = cell(s.state.grid,x,z);
        return q < 0 ? Double.NaN : s.state.u[q];
    }

    public static double atV(int x, int z, int worldSeed) {
        OceanSolution s = solutionAt(x,z,worldSeed);
        int q = cell(s.state.grid,x,z);
        return q < 0 ? Double.NaN : s.state.v[q];
    }

    public static double atW(int x, int z, int worldSeed) {
        OceanSolution s = solutionAt(x,z,worldSeed);
        int q = cell(s.state.grid,x,z);
        return q < 0 ? Double.NaN : s.state.w[q];
    }

    public static double atWF(int x, int z, int worldSeed) {
        OceanSolution s = solutionAt(x,z,worldSeed);
        int q = cell(s.state.grid,x,z);
        return q < 0 ? Double.NaN : s.state.wF[q];
    }

    public static double iceTempAt(int x, int z, int worldSeed) {
        OceanSolution s = solutionAt(x,z,worldSeed);
        int q = cell(s.state.grid,x,z);
        return q < 0 ? Double.NaN : s.state.iceSurfaceTemp[q];
    }

    public static double iceAt(int x, int z, int worldSeed, boolean thickness) {
        OceanState st = solutionAt(x,z,worldSeed).state;
        int q = cell(st.grid,x,z);
        if (q < 0) return 0;
        return thickness ? st.iceActualThickness(q % st.grid.nx, q / st.grid.nx) : st.iceFraction[q];
    }

    public static int size() { return CACHE.size(); }
}
