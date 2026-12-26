package com.EyeOfHarmonyBuffer.sim.ocean.staticcore;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * 2026-11-11: on-disk cache for the PRODUCTION ocean solution (handoff doc section 5-2).
 *
 * WHY: the user's rule A0-2 says the final deliverable is ONE converged steady state,
 * computed once and then cached. Today the only cache is the in-memory slot in
 * StaticOceanProduction, so every fresh JVM pays the full spin-up again (11 min at
 * SEASONAL_YEARS=1, ~80 min at 12). This class writes the solution to a file keyed by
 * (worldSeed, flagsHash, SOLVER_VERSION) and reads it back bit-identically.
 *
 * DISCIPLINE (rule A3-5 / A6 'cache key missed an input'): the file name carries the
 * seed, the full solver flags hash and SOLVER_VERSION; the header repeats them, so a
 * stale or foreign file is REJECTED rather than silently used.
 *
 * Pure Java (no Minecraft import): the caller decides the directory.
 */
public final class OceanSolutionIO {
    private OceanSolutionIO() {}

    /** v9 represents experimental candidates only. No steady-state loader may use this format. */
    public static final int FORMAT_VERSION = 9;
    public static final String MAGIC = "EOHOCN-CANDIDATE-NO-L1-L2";

    public static synchronized String fileName(int worldSeed, long flagsHash, int solverVersion) {
        return String.format(java.util.Locale.ROOT, "candidate_v%d_seed%d_%016x.ocn.gz",
                solverVersion, worldSeed, flagsHash);
    }

    // ------------------------------------------------------------------ write

    public static synchronized void write(Path file, OceanSolution sol, long flagsHash) throws IOException {
        StaticOceanProduction.requireCacheAccess("solutionWrite");
        sol.requirePhysicalDomain();
        OceanCacheKey k = sol.key;
        OceanGrid g = sol.state.grid;
        if (k.worldHash != com.EyeOfHarmonyBuffer.sim.world.World.hash()
                || k.solverVersion != StaticOceanSolver.SOLVER_VERSION || k.sphere != g.sphere
                || k.nx != g.nx || k.ny != g.ny || k.nz != g.nz || k.x0 != g.x0 || k.z0 != g.z0
                || !validPeriodicGuards(g))
            throw new IOException("solution identity mismatch");
        Path tmp = file.resolveSibling(file.getFileName().toString() + ".tmp");
        OutputStream os = new BufferedOutputStream(Files.newOutputStream(tmp), 1 << 16);
        DataOutputStream o = new DataOutputStream(new GZIPOutputStream(os, 1 << 16));
        try {
            o.writeUTF(MAGIC);
            o.writeInt(FORMAT_VERSION);
            o.writeLong(flagsHash);
            o.writeInt(StaticOceanSolver.SOLVER_VERSION);
            o.writeLong(k.worldHash);
            o.writeInt(k.worldSeed); o.writeInt(k.x0); o.writeInt(k.z0);
            o.writeInt(k.landVersion); o.writeInt(k.solverVersion); o.writeInt(k.season);
            o.writeBoolean(k.sphere); o.writeInt(k.nx); o.writeInt(k.ny); o.writeInt(k.nz);
            o.writeBoolean(k.bathyMask);
            o.writeInt(g.nx); o.writeInt(g.ny); o.writeInt(g.nz);
            o.writeDouble(g.dx); o.writeDouble(g.dy);
            for (int i = 0; i < g.nz; i++) o.writeDouble(g.dz[i]);
            o.writeBoolean(g.sphere); o.writeInt(g.x0); o.writeInt(g.z0);
            // v6 stores both topology bits. New grids require face and mask topology to agree.
            o.writeBoolean(g.zSeam); o.writeBoolean(g.zSeam);
            writeBools(o, g.wet);
            for (int v : g.wetLayers) o.writeInt(v);
            OceanState st = sol.state;
            writeDoubles(o, st.t); writeDoubles(o, st.s);
            writeDoubles(o, st.u); writeDoubles(o, st.v); writeDoubles(o, st.w);
            writeDoubles(o, st.vBaroclinic); writeDoubles(o, st.uBaroclinic);
            writeDoubles(o, st.eta); writeDoubles(o, st.surfaceLayer);
            writeDoubles(o, st.mixedLayerDepth); writeDoubles(o, st.hTOld);
            writeDoubles(o, st.hTNew); writeDoubles(o, st.iceFraction);
            writeDoubles(o, st.iceThickness); writeDoubles(o, st.iceFreshThickness);
            writeDoubles(o, st.iceSaltFlux); writeDoubles(o, st.iceFreshFlux);
            writeDoubles(o, st.iceReturnWater); writeDoubles(o, st.iceReturnFreshWater);
            writeDoubles(o, st.snowToIceSeason);
            writeDoubles(o, st.snowThickness);
            for (int c = 0; c < IceThicknessDistribution.NCAT; c++)
                writeDoubles(o, st.itd.area[c]);
            for (int c = 0; c < IceThicknessDistribution.NCAT; c++)
                writeDoubles(o, st.itd.volume[c]);
            for (int c = 0; c < IceThicknessDistribution.NCAT; c++)
                writeDoubles(o, st.itd.snow[c]);
            for (int c = 0; c < IceThicknessDistribution.NCAT; c++)
                writeDoubles(o, st.itd.fresh[c]);
            // v3 (F3): ice dynamics + snow melt flux
            writeDoubles(o, st.iceU); writeDoubles(o, st.iceV);
            writeDoubles(o, st.sig1); writeDoubles(o, st.sig2); writeDoubles(o, st.sig12);
            writeDoubles(o, st.snowMeltFlux);
            writeDoubles(o, st.psi); writeDoubles(o, st.uF); writeDoubles(o, st.vF); writeDoubles(o, st.wF);
            writeDoubles(o, st.surfaceW);
            writeDoubles(o, st.wAtm);
            writeDoubles(o, st.meltPondArea);
            writeDoubles(o, st.meltPondDepth);
            writeDoubles(o, st.iceSurfaceTemp);
            writeDoubles(o, st.bulkIceWaterFlux);
            writeDoubles(o, st.bulkIceSaltFlux);
            writeDoubles(o, st.bulkIceEnthalpyFlux);
            writeDoubles(o, st.uEF);
            writeDoubles(o, st.vEF);
            writeDoubles(o, st.wEF);
            o.writeBoolean(st.itd.initialized);
            o.writeBoolean(st.itd.hasThermoState());
            o.writeInt(IceThicknessDistribution.NCAT);
            o.writeInt(st.itd.thermo[0].nIceLayers);
            for (BulkIceState b : st.itd.thermo) {
                o.writeDouble(b.areaFraction);
                o.writeDouble(b.snowVolumeM); o.writeDouble(b.snowEnergyJm2);
                o.writeDouble(b.meltWaterVolumeM); o.writeDouble(b.meltWaterEnergyJm2);
                for (int kIce = 0; kIce < b.nIceLayers; kIce++) {
                    o.writeDouble(b.layerVolumeM[kIce]);
                    o.writeDouble(b.layerEnergyJm2[kIce]);
                    o.writeDouble(b.layerSaltKgM2[kIce]);
                }
            }
            o.writeBoolean(st.fsd.initialized);
            o.writeInt(FloeSizeDistribution.N);
            for (double[] bin : st.fsd.area) writeDoubles(o, bin);
            writeDoubles(o, sol.surfaceT);
            o.writeInt(sol.baroIterations); o.writeInt(sol.advIterations);
            o.writeDouble(sol.baroResidual); o.writeDouble(sol.advResidual);
            o.writeDouble(sol.psiMin); o.writeDouble(sol.psiMax); o.writeDouble(sol.mocSv);
            o.writeDouble(sol.salinityBudgetMax); o.writeDouble(sol.salinityBudgetMean);
            double[][] seas = sol.surfaceTBySeason;
            o.writeInt(seas == null ? -1 : seas.length);
            if (seas != null) for (double[] arr : seas) writeDoubles(o, arr);
            o.writeBoolean(sol.forcingAir != null);
            if (sol.forcingAir != null) for (double[] row : sol.forcingAir) writeDoubles(o, row);
        } finally {
            o.close();
        }
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
    }

    // ------------------------------------------------------------------- read

    // The guard rows are copies, not additional physical columns. A valid layer count
    // alone does not guarantee that the two sides of the periodic face agree.
    private static boolean validPeriodicGuards(OceanGrid g) {
        if (!g.zSeam) return true;
        if (g.sphere || g.ny < 4) return false;
        for (int j = 0; j < g.ny; j += g.ny - 1) {
            int source = j == 0 ? g.ny - 2 : 1;
            for (int i = 0; i < g.nx; i++) {
                int a = j * g.nx + i, b = source * g.nx + i;
                if (g.wet[a] != g.wet[b] || g.wetLayers[a] != g.wetLayers[b]) return false;
            }
        }
        return true;
    }

    // A valid isolated patch is not necessarily the requested production world.
    static boolean productionGeometry(OceanGrid g) {
        int rows = 2 * OceanGrid.WORLD_NY;
        return g.zSeam && !g.sphere && g.x0 == 0
                && g.nx == OceanGrid.WORLD_NX && g.ny == rows + 2
                && g.dx == OceanGrid.WIDTH_M / g.nx && g.dy == OceanGrid.HEIGHT_M / rows
                && g.z0 == -(int) Math.round(g.dy)
                && java.util.Arrays.equals(g.dz, OceanGrid.BATHY_ON ? OceanGrid.DZ_BATHY : OceanGrid.DZ);
    }

    /** Returns null (never throws) when the file is missing, foreign or stale. */
    public static synchronized OceanSolution read(Path file, int worldSeed, long flagsHash) {
        return read(file, worldSeed, flagsHash, false);
    }

    static synchronized OceanSolution readExperiment(Path file, int worldSeed, long flagsHash) {
        return read(file, worldSeed, flagsHash, true);
    }

    private static OceanSolution read(Path file, int worldSeed, long flagsHash, boolean production) {
        StaticOceanProduction.requireCacheAccess("solutionRead");
        if (!Files.isRegularFile(file)) return null;
        try (InputStream is = new BufferedInputStream(Files.newInputStream(file), 1 << 16);
             DataInputStream i = new DataInputStream(new GZIPInputStream(is, 1 << 16))) {
            if (!MAGIC.equals(i.readUTF())) return null;
            if (i.readInt() != FORMAT_VERSION) return null;
            if (i.readLong() != flagsHash) return null;
            if (i.readInt() != StaticOceanSolver.SOLVER_VERSION) return null;
            long world = i.readLong();
            if (world != com.EyeOfHarmonyBuffer.sim.world.World.hash()) return null;
            int seed = i.readInt(), x0 = i.readInt(), z0 = i.readInt();
            int landV = i.readInt(), solverV = i.readInt(), season = i.readInt();
            boolean sphere = i.readBoolean();
            int knx = i.readInt(), kny = i.readInt(), knz = i.readInt();
            boolean bathyMask = i.readBoolean();
            if (seed != worldSeed || solverV != StaticOceanSolver.SOLVER_VERSION) return null;
            int nx = i.readInt(), ny = i.readInt(), nz = i.readInt();
            if (nx != knx || ny != kny || nz != knz || nx <= 0 || ny <= 0 || nz <= 0) return null;
            int cells = Math.multiplyExact(nx, ny);
            Math.multiplyExact(cells, nz);
            double dx = i.readDouble(), dy = i.readDouble();
            if (!(dx > 0 && dy > 0 && Double.isFinite(dx) && Double.isFinite(dy))) return null;
            double[] dz = new double[nz];
            for (int k = 0; k < nz; k++) {
                dz[k] = i.readDouble();
                if (!(dz[k] > 0 && Double.isFinite(dz[k]))) return null;
            }
            boolean gsphere = i.readBoolean();
            int gx0 = i.readInt(), gz0 = i.readInt();
            if (sphere != gsphere || x0 != gx0 || z0 != gz0) return null;
            boolean seam = i.readBoolean(), periodic = i.readBoolean();
            boolean[] wet = readBools(i, cells);
            int[] wl = new int[cells];
            for (int c = 0; c < wl.length; c++) {
                wl[c] = i.readInt();
                if (wl[c] < 0 || wl[c] > nz || wet[c] != (wl[c] > 0)) return null;
            }
            OceanGrid g = OceanGrid.restoreCached(nx, ny, nz, dx, dy, dz, wet, wl, gx0, gz0, gsphere, periodic);
            if (g.zSeam != seam || !validPeriodicGuards(g)) return null;
            if (production && (!productionGeometry(g) || landV != 1 || season != 0
                    || bathyMask != (OceanGrid.BATHY_ON && OceanGrid.BATHY_MASK_ON))) return null;
            OceanState st = new OceanState(g);
            readDoubles(i, st.t); readDoubles(i, st.s);
            readDoubles(i, st.u); readDoubles(i, st.v); readDoubles(i, st.w);
            readDoubles(i, st.vBaroclinic); readDoubles(i, st.uBaroclinic);
            readDoubles(i, st.eta); readDoubles(i, st.surfaceLayer);
            readDoubles(i, st.mixedLayerDepth); readDoubles(i, st.hTOld);
            readDoubles(i, st.hTNew); readDoubles(i, st.iceFraction);
            readDoubles(i, st.iceThickness); readDoubles(i, st.iceFreshThickness);
            readDoubles(i, st.iceSaltFlux); readDoubles(i, st.iceFreshFlux);
            readDoubles(i, st.iceReturnWater); readDoubles(i, st.iceReturnFreshWater);
            readDoubles(i, st.snowToIceSeason);
            readDoubles(i, st.snowThickness);
            for (int c = 0; c < IceThicknessDistribution.NCAT; c++)
                readDoubles(i, st.itd.area[c]);
            for (int c = 0; c < IceThicknessDistribution.NCAT; c++)
                readDoubles(i, st.itd.volume[c]);
            for (int c = 0; c < IceThicknessDistribution.NCAT; c++)
                readDoubles(i, st.itd.snow[c]);
            for (int c = 0; c < IceThicknessDistribution.NCAT; c++)
                readDoubles(i, st.itd.fresh[c]);
            readDoubles(i, st.iceU); readDoubles(i, st.iceV);
            readDoubles(i, st.sig1); readDoubles(i, st.sig2); readDoubles(i, st.sig12);
            readDoubles(i, st.snowMeltFlux);
            readDoubles(i, st.psi);
            readDoubles(i, st.uF); readDoubles(i, st.vF); readDoubles(i, st.wF);
            readDoubles(i, st.surfaceW);
            readDoubles(i, st.wAtm);
            readDoubles(i, st.meltPondArea);
            readDoubles(i, st.meltPondDepth);
            readDoubles(i, st.iceSurfaceTemp);
            readDoubles(i, st.bulkIceWaterFlux);
            readDoubles(i, st.bulkIceSaltFlux);
            readDoubles(i, st.bulkIceEnthalpyFlux);
            readDoubles(i, st.uEF);
            readDoubles(i, st.vEF);
            readDoubles(i, st.wEF);
            st.itd.initialized = i.readBoolean();
            boolean active = i.readBoolean();
            if (i.readInt() != IceThicknessDistribution.NCAT || i.readInt() != st.itd.thermo[0].nIceLayers) return null;
            for (BulkIceState b : st.itd.thermo) {
                b.areaFraction = i.readDouble();
                b.snowVolumeM = i.readDouble(); b.snowEnergyJm2 = i.readDouble();
                b.meltWaterVolumeM = i.readDouble(); b.meltWaterEnergyJm2 = i.readDouble();
                for (int kIce = 0; kIce < b.nIceLayers; kIce++) {
                    b.layerVolumeM[kIce] = i.readDouble();
                    b.layerEnergyJm2[kIce] = i.readDouble();
                    b.layerSaltKgM2[kIce] = i.readDouble();
                }
            }
            st.itd.restoreThermoActivation(active);
            st.fsd.initialized = i.readBoolean();
            if (i.readInt() != FloeSizeDistribution.N) return null;
            for (double[] bin : st.fsd.area) readDoubles(i, bin);
            double[] surf = new double[nx * ny]; readDoubles(i, surf);
            int bi = i.readInt(), ai = i.readInt();
            double br = i.readDouble(), ar = i.readDouble();
            double pmin = i.readDouble(), pmax = i.readDouble(), moc = i.readDouble();
            double sbMax = i.readDouble(), sbMean = i.readDouble();
            int ns = i.readInt();
            if (production && ns != Math.max(1, StaticOceanSolver.SEASONAL_N)) return null;
            double[][] seas = null;
            if (ns >= 0) {
                seas = new double[ns][];
                for (int s2 = 0; s2 < ns; s2++) { seas[s2] = new double[nx * ny]; readDoubles(i, seas[s2]); }
            }
            boolean coupled = i.readBoolean();
            if (production && coupled != StaticOceanProduction.COUPLING_ON) return null;
            double[][] forcingAir = coupled ? new double[4][cells] : null;
            if (coupled) for (double[] row : forcingAir) readDoubles(i, row);
            if (ns < -1 || i.read() != -1) return null; // also verify the gzip trailer
            OceanCacheKey key = new OceanCacheKey(seed, x0, z0, landV, solverV, season,
                    sphere, knx, kny, knz, bathyMask, world);
            OceanSolution candidate = new OceanSolution(key, st, surf, bi, ai, br, ar, pmin, pmax, moc,
                    sbMax, sbMean, seas);
            candidate.forcingAir = forcingAir;
            candidate.requirePhysicalDomain();
            VelocityProjection.FACES_READY = true;
            return candidate;
        } catch (EOFException e) {
            return null;
        } catch (IOException e) {
            return null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    // ---------------------------------------------------------------- helpers

    private static void writeBools(DataOutputStream o, boolean[] a) throws IOException {
        o.writeInt(a.length);
        int n = 0;
        for (boolean b : a) if (b) n++;
        o.writeInt(n);
        for (int c = 0; c < a.length; c += 8) {
            int v = 0;
            for (int b = 0; b < 8 && c + b < a.length; b++) if (a[c + b]) v |= (1 << b);
            o.writeByte(v);
        }
    }

    private static boolean[] readBools(DataInputStream i, int expected) throws IOException {
        int len = i.readInt();
        if (len != expected) throw new IOException("mask size mismatch");
        boolean[] a = new boolean[len];
        int count = i.readInt();
        for (int c = 0; c < len; c += 8) {
            int v = i.readUnsignedByte();
            for (int b = 0; b < 8 && c + b < len; b++) a[c + b] = (v & (1 << b)) != 0;
        }
        for (boolean b : a) if (b) count--;
        if (count != 0) throw new IOException("wet count mismatch");
        return a;
    }

    private static void writeDoubles(DataOutputStream o, double[] a) throws IOException {
        o.writeInt(a.length);
        for (double v : a) o.writeDouble(v);
    }

    private static void readDoubles(DataInputStream i, double[] a) throws IOException {
        int n = i.readInt();
        if (n != a.length) throw new IOException("length mismatch " + n + " != " + a.length);
        for (int c = 0; c < n; c++) a[c] = i.readDouble();
    }
}
