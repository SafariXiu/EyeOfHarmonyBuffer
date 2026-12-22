package com.EyeOfHarmonyBuffer.sim.ocean.staticcore;

import com.EyeOfHarmonyBuffer.sim.ocean.SeaSurfaceForcing;
import com.EyeOfHarmonyBuffer.sim.ocean.Thermohaline;

/**
 * Walin water-mass transformation (WMT) diagnostic core.
 *
 * <p>This class is the first G1 building block: given T/S, surface buoyancy flux and the
 * model's own vertical diffusivity, it bins water by linear EOS density and
 * returns the per-bin surface/mixing transformation plus the cumulative overturning
 * streamfunction.  The diagnose/computeFields entry points are read-only; the explicit
 * applyDepthToState/applyG1 entry points DO mutate OceanState face velocities, vertical
 * velocity and cell velocities (callers must opt in).
 *
 * <p>Sign convention: B = g*alpha*Q/(rho0*cp) + g*beta*S*(P-E)/rho0, positive = buoyancy gain
 * (warming/freshening). Legacy arrays contain normalized density forcing moments [m3/s],
 * not independently verified cross-isopycnal rates. For uniform density drho=0,
 * bin 0 retains the forcing and unresolved circulation remains zero. The cumulative
 * psi is integrated from the densest bin upward.
 */
public final class WaterMassTransformation {
    /** Fixed density centres. G is positive toward denser water, in m3/s.
     * A linear mass split is used only for diagnostics, not for velocity injection. */
    public static final class DensityBudget {
        public final double first, last, step;
        public final double[] storage, crossing;
        public DensityBudget(double first, double last, int count) {
            if (!(last>first) || !Double.isFinite(last-first) || count<2)
                throw new IllegalArgumentException("invalid density centres");
            this.first=first; this.last=last; step=(last-first)/(count-1);
            storage=new double[count]; crossing=new double[count+1];
        }
        private double index(double density) {
            if (!(density>=first && density<=last)) throw new IllegalArgumentException("outside density support: "+density);
            return (density-first)/step;
        }
        public void add(double[] a, double density, double rate) {
            if (a.length!=storage.length || !Double.isFinite(rate)) throw new IllegalArgumentException("invalid rate");
            double x=index(density);
            int i=Math.min((int)x,a.length-2);
            double upper=rate*Math.min(1,x-i);
            a[i]+=rate-upper; a[i+1]+=upper;
        }
        /** Known density displacement: integrate each traversed interval exactly. */
        public void move(double from, double to, double volumePerSecond) {
            double a=index(from), b=index(to);
            if (!(volumePerSecond>=0) || !Double.isFinite(volumePerSecond)) throw new IllegalArgumentException("volume/dt");
            for (int i=(int)Math.min(a,b);i<Math.max(a,b) && i<storage.length-1;i++) {
                double width=Math.min(i+1,Math.max(a,b))-Math.max(i,Math.min(a,b));
                crossing[i+1]+=Math.copySign(width*volumePerSecond,b-a);
            }
            add(storage,from,-volumePerSecond); add(storage,to,volumePerSecond);
        }
        public double formation(int i) { return crossing[i]-crossing[i+1]; }
    }

    /** Diagnostic finite-volume transport measure: retain the depth coordinate,
     * since integrating it out destroys the information needed for inversion. */
    public static final class FaceMeasure {
        private final DensityBudget axis;
        public final double[][] layers;
        public final double[] classes;
        public FaceMeasure(DensityBudget axis,int nz) {
            this.axis=axis;
            layers=new double[nz][axis.storage.length];
            classes=new double[axis.storage.length];
        }
        public void addFace(int k,double density,double volumeFlux) {
            axis.add(layers[k],density,volumeFlux);
            axis.add(classes,density,volumeFlux);
        }
        public double[] depthTransport() {
            double[] out=new double[layers.length];
            for (int k=0;k<out.length;k++) for(double q:layers[k]) out[k]+=q;
            return out;
        }
    }

    public static final class Result {
        public final int nbins;
        public final double rhoMin, rhoMax, drho;
        public final double[] surfaceM3S, mixingM3S, residualM3S, psiM3S;
        public final double maxAbsPsiM3S, psiRangeM3S, sumSurfaceM3S, sumMixingM3S, sumResidualM3S;
        Result(int nbins, double rhoMin, double rhoMax, double drho,
               double[] surfaceM3S, double[] mixingM3S, double[] residualM3S, double[] psiM3S) {
            this.nbins = nbins; this.rhoMin = rhoMin; this.rhoMax = rhoMax; this.drho = drho;
            this.surfaceM3S = surfaceM3S; this.mixingM3S = mixingM3S;
            this.residualM3S = residualM3S; this.psiM3S = psiM3S;
            double mn = 0.0, pmax = Double.NEGATIVE_INFINITY, pmin = Double.POSITIVE_INFINITY, ss = 0.0, sm = 0.0, sr = 0.0;
            for (int m = 0; m < nbins; m++) {
                mn = Math.max(mn, Math.abs(psiM3S[m]));
                pmax = Math.max(pmax, psiM3S[m]); pmin = Math.min(pmin, psiM3S[m]);
                ss += surfaceM3S[m]; sm += mixingM3S[m]; sr += residualM3S[m];
            }
            this.maxAbsPsiM3S = mn; this.psiRangeM3S = pmax - pmin;
            this.sumSurfaceM3S = ss; this.sumMixingM3S = sm;
            this.sumResidualM3S = sr;
        }
    }

    /** Latitude-resolved WMT result: [j][density bin]. psi is cumulative in latitude. */
    public static final class LatitudeResult {
        public final int ny, nbins;
        public final double rhoMin, rhoMax, drho;
        public final double[][] surfaceM3S, mixingM3S, psiM3S;
        public final double maxAbsPsiM3S, psiRangeM3S;
        LatitudeResult(int ny, int nbins, double rhoMin, double rhoMax, double drho,
                       double[][] surfaceM3S, double[][] mixingM3S, double[][] psiM3S) {
            this.ny = ny; this.nbins = nbins; this.rhoMin = rhoMin; this.rhoMax = rhoMax; this.drho = drho;
            this.surfaceM3S = surfaceM3S; this.mixingM3S = mixingM3S; this.psiM3S = psiM3S;
            double mn = 0.0, pmax = Double.NEGATIVE_INFINITY, pmin = Double.POSITIVE_INFINITY;
            for (int j = 0; j < ny; j++)
                for (int m = 0; m < nbins; m++) {
                    mn = Math.max(mn, Math.abs(psiM3S[j][m]));
                    pmax = Math.max(pmax, psiM3S[j][m]); pmin = Math.min(pmin, psiM3S[j][m]);
                }
            this.maxAbsPsiM3S = mn; this.psiRangeM3S = pmax - pmin;
        }
    }

    /** Depth-mapped streamfunction and total layer/interface transports (m3/s). */
    public static final class DepthResult {
        public final int ny, nz;
        public final double[][] psiFaceM3S;          // [j][k], k=0..nz
        public final double[][] meridionalLayerM3S;  // [j][k], k=0..nz-1
        public final double[][] verticalInterfaceM3S;// [j][k], k=0..nz
        public final double maxAbsPsiM3S;
        DepthResult(int ny, int nz, double[][] psiFaceM3S,
                    double[][] meridionalLayerM3S, double[][] verticalInterfaceM3S) {
            this.ny = ny; this.nz = nz; this.psiFaceM3S = psiFaceM3S;
            this.meridionalLayerM3S = meridionalLayerM3S;
            this.verticalInterfaceM3S = verticalInterfaceM3S;
            double mx = 0.0;
            for (double[] row : psiFaceM3S) for (double v : row) mx = Math.max(mx, Math.abs(v));
            this.maxAbsPsiM3S = mx;
        }
    }

    private WaterMassTransformation() {}

    /** Diagnose WMT for the current state using the production surface forcing. */
    public static Result diagnose(OceanGrid g, OceanState st, SeaSurfaceForcing f,
                                   double theta, int nbins) {
        return diagnose(g, st, f, theta, nbins, null);
    }

    public static Result diagnose(OceanGrid g, OceanState st, SeaSurfaceForcing f,
                                   double theta, int nbins, double[] dVdtM3S) {
        int nx = g.nx, ny = g.ny, n2 = nx * ny, n3 = nx * ny * g.nz;
        double[] bSurf = new double[n2];
        for (int j = 1; j < ny - 1; j++)
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int js = j * nx + i;
                int q0 = st.idx(i, j, 0);
                double ts = st.t[q0];
                double tc = ts - 273.15;
                double s0 = st.s[q0];
                double rho = linearRho(s0, ts);
                if (!(rho > 0.0)) continue;
                int xw = (int) Math.round(g.xOf(i));
                int zw = (int) Math.round(g.zOf(j));
                double q = (1.0 - Math.max(0.0, Math.min(1.0, st.iceFraction[js])))
                        * f.netHeatFluxWm2(xw, zw, theta, ts, 0.0);
                // Use the same freshwater field that the momentum projection consumes when it is
                // available (it already contains the season-mean removal and snow/ice freshwater).
                double fw;
                if (AdvectionDiffusionSolver.FW_SURF_SEASON != null
                        && AdvectionDiffusionSolver.FW_SURF_SEASON.length == n2) {
                    fw = AdvectionDiffusionSolver.FW_SURF_SEASON[js];
                } else {
                    fw = f.freshwaterFluxKgM2S(xw, zw, theta, ts);
                }
                bSurf[js] = 9.81 * (Thermohaline.ALPHA * q / (AdvectionDiffusionSolver.RHO0 * AdvectionDiffusionSolver.CP_SEA)
                        + Thermohaline.BETA * s0 * fw / AdvectionDiffusionSolver.RHO0);
            }
        double[] kv3 = new double[n3];
        for (int j = 1; j < ny - 1; j++)
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int wl = g.wetLayers[g.idx(i, j)];
                for (int k = 0; k < wl; k++) {
                    int q = st.idx(i, j, k);
                    kv3[q] = AdvectionDiffusionSolver.kvAt(g, st, i, j, k);
                }
            }
        return computeFields(g, st.t, st.s, bSurf, kv3, dVdtM3S, nbins);
    }

    /** Annual-mean WMT diagnostic: average the surface buoyancy flux over four seasons. */
    public static Result diagnoseAnnual(OceanGrid g, OceanState st, SeaSurfaceForcing f,
                                        int nbins) {
        return diagnoseAnnual(g, st, f, nbins, null);
    }

    public static Result diagnoseAnnual(OceanGrid g, OceanState st, SeaSurfaceForcing f,
                                        int nbins, double[] dVdtM3S) {
        int nx = g.nx, ny = g.ny, n2 = nx * ny, n3 = nx * ny * g.nz;
        double[] bSurf = new double[n2];
        for (int ss = 0; ss < 4; ss++) {
            double theta = 2.0 * Math.PI * ss / 4.0;
            double fwSum = 0.0, areaSum = 0.0;
            for (int j = 1; j < ny - 1; j++)
                for (int i = 0; i < nx; i++) {
                    if (!g.isWet(i, j)) continue;
                    int js = j * nx + i;
                    int q0 = st.idx(i, j, 0);
                    double ts = st.t[q0];
                    int xw = (int) Math.round(g.xOf(i));
                    int zw = (int) Math.round(g.zOf(j));
                    double ar = g.cellAreaM2(j);
                    fwSum += f.freshwaterFluxKgM2S(xw, zw, theta, ts) * ar;
                    areaSum += ar;
                }
            double fwMean = areaSum > 0.0 ? fwSum / areaSum : 0.0;
            double inv = 0.25;
            for (int j = 1; j < ny - 1; j++)
                for (int i = 0; i < nx; i++) {
                    if (!g.isWet(i, j)) continue;
                    int js = j * nx + i;
                    int q0 = st.idx(i, j, 0);
                    double ts = st.t[q0];
                    double tc = ts - 273.15;
                    double s0 = st.s[q0];
                    double rho = linearRho(s0, ts);
                    if (!(rho > 0.0)) continue;
                    int xw = (int) Math.round(g.xOf(i));
                    int zw = (int) Math.round(g.zOf(j));
                    double q = (1.0 - Math.max(0.0, Math.min(1.0, st.iceFraction[js])))
                            * f.netHeatFluxWm2(xw, zw, theta, ts, 0.0);
                    double fw = f.freshwaterFluxKgM2S(xw, zw, theta, ts) - fwMean;
                    bSurf[js] += inv * 9.81 * (Thermohaline.ALPHA * q
                            / (AdvectionDiffusionSolver.RHO0 * AdvectionDiffusionSolver.CP_SEA)
                            + Thermohaline.BETA * s0 * fw / AdvectionDiffusionSolver.RHO0);
                }
        }
        double[] kv3 = new double[n3];
        for (int j = 1; j < ny - 1; j++)
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int wl = g.wetLayers[g.idx(i, j)];
                for (int k = 0; k < wl; k++)
                    kv3[st.idx(i, j, k)] = AdvectionDiffusionSolver.kvAt(g, st, i, j, k);
            }
        return computeFields(g, st.t, st.s, bSurf, kv3, dVdtM3S, nbins);
    }

    /** Core WMT binning; exposed for synthetic/analytic tests. */
    public static Result computeFields(OceanGrid g, double[] tK, double[] sPsu,
                                       double[] bSurf, double[] kv3, int nbins) {
        return computeFields(g, tK, sPsu, bSurf, kv3, null, nbins);
    }

    /** Annual-mean, latitude-resolved WMT for G1 streamfunction construction. */
    /** Seasonal, latitude-resolved WMT (uses the same surface freshwater field as the tracer step). */
    public static LatitudeResult diagnoseLatitude(OceanGrid g, OceanState st, SeaSurfaceForcing f,
                                                  double theta, int nbins) {
        int nx = g.nx, ny = g.ny, n2 = nx * ny;
        if (nbins < 1) nbins = 1;
        double[] bSurf = new double[n2];
        for (int j = 1; j < ny - 1; j++)
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int js = j * nx + i;
                int q0 = st.idx(i, j, 0);
                double ts = st.t[q0], s0 = st.s[q0];
                if (!(linearRho(s0, ts) > 0.0)) continue;
                int xw = (int) Math.round(g.xOf(i));
                int zw = (int) Math.round(g.zOf(j));
                double q = (1.0 - Math.max(0.0, Math.min(1.0, st.iceFraction[js])))
                        * f.netHeatFluxWm2(xw, zw, theta, ts, 0.0);
                double fw;
                if (AdvectionDiffusionSolver.FW_SURF_SEASON != null
                        && AdvectionDiffusionSolver.FW_SURF_SEASON.length == n2) {
                    fw = AdvectionDiffusionSolver.FW_SURF_SEASON[js];
                } else {
                    fw = f.freshwaterFluxKgM2S(xw, zw, theta, ts);
                }
                bSurf[js] = 9.81 * (Thermohaline.ALPHA * q
                        / (AdvectionDiffusionSolver.RHO0 * AdvectionDiffusionSolver.CP_SEA)
                        + Thermohaline.BETA * s0 * fw / AdvectionDiffusionSolver.RHO0);
            }
        return latitudeFromB(g, st, bSurf, nbins);
    }

    /** Annual-mean, latitude-resolved WMT for G1 streamfunction construction. */
    public static LatitudeResult diagnoseLatitude(OceanGrid g, OceanState st, SeaSurfaceForcing f,
                                                  int nbins) {
        int nx = g.nx, ny = g.ny, nz = g.nz, n2 = nx * ny;
        if (nbins < 1) nbins = 1;
        double[] bSurf = new double[n2];
        for (int ss = 0; ss < 4; ss++) {
            double theta = 2.0 * Math.PI * ss / 4.0;
            double fwSum = 0.0, areaSum = 0.0;
            for (int j = 1; j < ny - 1; j++)
                for (int i = 0; i < nx; i++) {
                    if (!g.isWet(i, j)) continue;
                    int q0 = st.idx(i, j, 0);
                    int xw = (int) Math.round(g.xOf(i));
                    int zw = (int) Math.round(g.zOf(j));
                    fwSum += f.freshwaterFluxKgM2S(xw, zw, theta, st.t[q0]) * g.cellAreaM2(j);
                    areaSum += g.cellAreaM2(j);
                }
            double fwMean = areaSum > 0.0 ? fwSum / areaSum : 0.0;
            for (int j = 1; j < ny - 1; j++)
                for (int i = 0; i < nx; i++) {
                    if (!g.isWet(i, j)) continue;
                    int js = j * nx + i;
                    int q0 = st.idx(i, j, 0);
                    double ts = st.t[q0], s0 = st.s[q0];
                    double rho = linearRho(s0, ts);
                    if (!(rho > 0.0)) continue;
                    int xw = (int) Math.round(g.xOf(i));
                    int zw = (int) Math.round(g.zOf(j));
                    double q = (1.0 - Math.max(0.0, Math.min(1.0, st.iceFraction[js])))
                            * f.netHeatFluxWm2(xw, zw, theta, ts, 0.0);
                    double fw = f.freshwaterFluxKgM2S(xw, zw, theta, ts) - fwMean;
                    bSurf[js] += 0.25 * 9.81 * (Thermohaline.ALPHA * q
                            / (AdvectionDiffusionSolver.RHO0 * AdvectionDiffusionSolver.CP_SEA)
                            + Thermohaline.BETA * s0 * fw / AdvectionDiffusionSolver.RHO0);
                }
        }
        return latitudeFromB(g, st, bSurf, nbins);
    }

    /** Probe-only: replay bin membership, not fluxes or density values. */
    static final class BinAudit {
        final int[][] bins;
        int slot, changes;
        boolean replay, freezeLatitude, freezeDepth;
        BinAudit(int n) { bins=new int[4][n]; }
        // Diagnostic 2x2: topology (new/lost bins) vs motion of persistent nodes.
        final java.util.Map<Integer,double[]> depths=new java.util.HashMap<>();
        int geometry, born, lost, moved, inversions;
        void geometry(int mode) {
            geometry=mode; born=lost=moved=inversions=changes=0;
        }
        void nodes(int j, int ny, double[] vol, double[] zsum) {
            int key=slot*ny+j;
            if (!replay) {
                double[] z=new double[vol.length];
                for (int b=0;b<z.length;b++) if (vol[b]>0) z[b]=zsum[b]/vol[b];
                depths.put(key,z);
                return;
            }
            if (geometry==0) return;
            double[] old=depths.get(key), z=new double[vol.length];
            for (int b=0;b<z.length;b++) {
                if (vol[b]>0) z[b]=zsum[b]/vol[b];
                if (old[b]>0 && z[b]>0) {
                    if (old[b]!=z[b]) moved++;
                    for (int a=0;a<b;a++) if (old[a]>0 && z[a]>0 && (old[a]>old[b])!=(z[a]>z[b])) inversions++;
                } else if (old[b]>0) lost++;
                else if (z[b]>0) born++;
                // 1: candidate topology, old common positions; 2: old topology, moved common positions.
                boolean common=old[b]>0 && z[b]>0;
                if ((geometry==1 && common) || (geometry==2 && !common)) {
                    vol[b]=old[b]>0 ? 1 : 0; zsum[b]=old[b];
                }
            }
        }
    }
    static final ThreadLocal<BinAudit> BIN_AUDIT = new ThreadLocal<>();

    private static LatitudeResult latitudeFromB(OceanGrid g, OceanState st, double[] bSurf, int nbins) {
        int nx = g.nx, ny = g.ny, nz = g.nz;
        double rhoMin = Double.POSITIVE_INFINITY, rhoMax = Double.NEGATIVE_INFINITY;
        double[] rho3 = new double[nx * ny * nz];
        for (int j = 1; j < ny - 1; j++)
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int wl = g.wetLayers[g.idx(i, j)];
                for (int k = 0; k < wl; k++) {
                    int q = (k * ny + j) * nx + i;
                    double rho = linearRho(st.s[q], st.t[q]);
                    rho3[q] = rho;
                    rhoMin = Math.min(rhoMin, rho); rhoMax = Math.max(rhoMax, rho);
                }
            }
        if (rhoMin==Double.POSITIVE_INFINITY && rhoMax==Double.NEGATIVE_INFINITY)
            return new LatitudeResult(ny, nbins, 0, 0, 0, new double[ny][nbins],
                    new double[ny][nbins], new double[ny][nbins]);
        if (!Double.isFinite(rhoMin) || !Double.isFinite(rhoMax)) throw new ArithmeticException("non-finite density");
        double drho = (rhoMax - rhoMin) / nbins;
        if (rhoMax>rhoMin && drho<1.0e-9) drho = 1.0e-9;
        BinAudit audit=BIN_AUDIT.get();
        int[] bins=audit==null ? null : audit.bins[audit.slot];
        if (audit!=null) for (int q=0;q<rho3.length;q++) {
            if (rho3[q]==0) continue;
            int current=binOf(rho3[q],rhoMin,drho,nbins);
            if (!audit.replay) bins[q]=current;
            else if (bins[q]!=current) audit.changes++;
        }
        if (audit!=null && !audit.freezeLatitude) bins=null;
        double[][] surf = new double[ny][nbins], mix = new double[ny][nbins], psi = new double[ny][nbins];
        for (int j = 1; j < ny - 1; j++)
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int js = j * nx + i;
                int q0 = j * nx + i;
                double b = bSurf[js];
                if (Double.isFinite(b)) {
                    int m = bins==null ? binOf(rho3[q0], rhoMin, drho, nbins) : bins[q0];
                    surf[j][m] += b * g.cellAreaM2(j) / 9.81;
                }
                int wl = g.wetLayers[js];
                for (int k = 0; k + 1 < wl; k++) {
                    int qU = (k * ny + j) * nx + i;
                    int qD = ((k + 1) * ny + j) * nx + i;
                    double kk = 0.5 * (AdvectionDiffusionSolver.kvAt(g, st, i, j, k)
                            + AdvectionDiffusionSolver.kvAt(g, st, i, j, k + 1));
                    if (!Double.isFinite(kk)) continue;
                    double dzI = 0.5 * (g.dz[k] + g.dz[k + 1]);
                    double qMix = kk * (rho3[qD] - rho3[qU]) / dzI * g.cellAreaM2(j)
                            / AdvectionDiffusionSolver.RHO0;
                    if (!Double.isFinite(qMix) || Math.abs(qMix) < 1.0e-30) continue;
                    int mD = bins==null ? binOf(rho3[qD], rhoMin, drho, nbins) : bins[qD];
                    int mU = bins==null ? binOf(rho3[qU], rhoMin, drho, nbins) : bins[qU];
                    // mixing moves volume from the dense bin to the light bin
                    if (mD != mU) { mix[j][mD] -= qMix; mix[j][mU] += qMix; }
                }
            }
        // A point mass has a forcing moment but no resolved density interval.
        // Do not infer a depth circulation from an undefined rate.
        if (rhoMax==rhoMin) return new LatitudeResult(ny,nbins,rhoMin,rhoMax,0,surf,mix,psi);
        double[] acc = new double[nbins];
        for (int j = 1; j < ny - 1; j++) {
            for (int m = 0; m < nbins; m++) {
                acc[m] += surf[j][m] + mix[j][m];
            }
            // The latitudinally accumulated transformation per density bin is dPsi/dsigma;
            // the streamfunction itself is its cumulative integral over density bins.
            double next = 0.0;
            for (int m = nbins - 1; m >= 0; m--) {
                next += acc[m];
                psi[j][m] = next;
            }
        }
        return new LatitudeResult(ny, nbins, rhoMin, rhoMax, drho, surf, mix, psi);
    }

    /** Map the latitude-density streamfunction to the model depth levels and derive total transports. */
    public static DepthResult diagnoseDepth(OceanGrid g, OceanState st, LatitudeResult lr) {
        BinAudit audit=BIN_AUDIT.get();
        int nx = g.nx, ny = g.ny, nz = g.nz;
        double hTotal = 0.0;
        for (double dz : g.dz) hTotal += dz;
        double[] zFace = new double[nz + 1];
        for (int k = 0; k < nz; k++) zFace[k + 1] = zFace[k] + g.dz[k];
        double[][] psiFace = new double[ny][nz + 1];
        double[][] tv = new double[ny][nz];
        for (int j = 1; j < ny - 1; j++) {
            double[] vol = new double[lr.nbins], zsum = new double[lr.nbins];
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int wl = g.wetLayers[g.idx(i, j)];
                for (int k = 0; k < wl; k++) {
                    int q = (k * ny + j) * nx + i;
                    int m = audit==null || !audit.freezeDepth
                            ? binOf(linearRho(st.s[q], st.t[q]), lr.rhoMin, lr.drho, lr.nbins)
                            : audit.bins[audit.slot][q];
                    vol[m] += g.dz[k];
                    zsum[m] += g.dz[k] * g.zCenter[k];
                }
            }
            if (audit!=null) audit.nodes(j,ny,vol,zsum);
            int n = 0;
            for (int m = 0; m < lr.nbins; m++) if (vol[m] > 0.0) n++;
            double[] zz = new double[n + 2], pp = new double[n + 2];
            int c = 0;
            zz[c] = 0.0; pp[c++] = 0.0;
            for (int m = 0; m < lr.nbins; m++) if (vol[m] > 0.0) {
                // close the overturning streamfunction at both latitude boundaries
                double ref = lr.psiM3S[1][m]
                        + (lr.psiM3S[ny - 2][m] - lr.psiM3S[1][m])
                        * (double) (j - 1) / Math.max(1, ny - 3);
                zz[c] = zsum[m] / vol[m]; pp[c] = lr.psiM3S[j][m] - ref; c++;
            }
            zz[c] = hTotal; pp[c] = 0.0;
            // insertion sort by depth
            for (int a = 1; a < zz.length; a++) {
                double za = zz[a], pa = pp[a];
                int b = a - 1;
                while (b >= 0 && zz[b] > za) { zz[b + 1] = zz[b]; pp[b + 1] = pp[b]; b--; }
                zz[b + 1] = za; pp[b + 1] = pa;
            }
            for (int k = 0; k <= nz; k++) {
                double z = zFace[k];
                double p = 0.0;
                if (z <= zz[0]) p = pp[0];
                else if (z >= zz[zz.length - 1]) p = pp[zz.length - 1];
                else {
                    for (int a = 0; a + 1 < zz.length; a++) {
                        if (z >= zz[a] && z <= zz[a + 1]) {
                            double den = zz[a + 1] - zz[a];
                            p = den > 0.0 ? pp[a] + (pp[a + 1] - pp[a]) * (z - zz[a]) / den : pp[a];
                            break;
                        }
                    }
                }
                psiFace[j][k] = p;
            }
            // integrate v = -dPsi/dz over each layer
            for (int k = 0; k < nz; k++) tv[j][k] = -(psiFace[j][k + 1] - psiFace[j][k]);
        }
        double[][] tw = new double[ny][nz + 1];
        for (int j = 1; j < ny - 1; j++) {
            tw[j][nz] = 0.0;
            for (int k = nz - 1; k >= 0; k--)
                tw[j][k] = tv[j - 1][k] - tv[j][k] + tw[j][k + 1];
        }
        return new DepthResult(ny, nz, psiFace, tv, tw);
    }

    /** Diagnostic: add a [y][density-bin] storage residual to a latitude WMT result. */
    public static LatitudeResult withLatitudeResidual(LatitudeResult lr, double[][] residualM3S) {
        int ny = lr.ny, nb = lr.nbins;
        double[][] surf = new double[ny][nb], mix = new double[ny][nb], psi = new double[ny][nb];
        for (int j = 0; j < ny; j++) {
            double[] acc = new double[nb];
            for (int m = 0; m < nb; m++) {
                double base = (m == nb - 1) ? lr.psiM3S[j][m]
                        : lr.psiM3S[j][m] - lr.psiM3S[j][m + 1];
                acc[m] = base + (residualM3S != null && j < residualM3S.length
                        && m < residualM3S[j].length ? residualM3S[j][m] : 0.0);
                surf[j][m] = lr.surfaceM3S[j][m];
                mix[j][m] = lr.mixingM3S[j][m];
            }
            double next = 0.0;
            for (int m = nb - 1; m >= 0; m--) {
                next += acc[m];
                psi[j][m] = next;
            }
        }
        return new LatitudeResult(ny, nb, lr.rhoMin, lr.rhoMax, lr.drho, surf, mix, psi);
    }

    /** Diagnostic integration: add depth-mapped overturning meridional transport to the state faces. */
    public static void applyDepthToState(OceanGrid g, OceanState st, DepthResult dr) {
        double[] dv = meridionalFaceIncrement(g, dr);
        for (int q = 0; q < st.vF.length; q++) st.vF[q] += dv[q];
        VelocityProjection.recomputeVerticalVelocity(g, st);
        VelocityProjection.syncCellsFromFacesPublic(g, st);
    }

    /** G1 meridional face-velocity increment (m/s), before projection/vertical recompute. */
    public static double[] meridionalFaceIncrement(OceanGrid g, DepthResult dr) {
        int nx = g.nx, ny = g.ny, nz = g.nz;
        double[] out = new double[nx * ny * nz];
        for (int j = 1; j < ny - 1; j++) {
            for (int k = 0; k < nz; k++) {
                double area = 0.0;
                for (int i = 0; i < nx; i++)
                    if (g.isWet(i, j, k) && g.isWet(i, j + 1, k))
                        area += g.dx * g.cosLat(j) * g.dz[k];
                if (!(area > 0.0)) continue;
                double v = dr.meridionalLayerM3S[j][k] / area;
                if (!Double.isFinite(v)) continue;
                for (int i = 0; i < nx; i++)
                    if (g.isWet(i, j, k) && g.isWet(i, j + 1, k))
                        out[(k * ny + j) * nx + i] += v;
            }
        }
        return out;
    }

    /** Read-only G1 instrumentation. The callback must copy any state it retains. */
    public interface TransportObserver {
        void sample(double theta, OceanState state, LatitudeResult latitude, DepthResult depth, double[] before);
    }
    private static final ThreadLocal<TransportObserver> OBSERVER = new ThreadLocal<>();
    public static void observeTransport(TransportObserver observer) {
        if (observer == null) OBSERVER.remove(); else OBSERVER.set(observer);
    }

    /** G1 default-path closure: seasonal WMT streamfunction mapped to face velocities.
     *  注意：本方法会修改 OceanState 的 vF、w 与 cell 速度，不是只读诊断。 */
    public static void applyG1(OceanGrid g, OceanState st, SeaSurfaceForcing f, double theta, int nbins) {
        BinAudit audit=BIN_AUDIT.get();
        if (audit!=null) audit.slot=AdvectionDiffusionSolver.P28_SEASONBLOCK_SEASON;
        LatitudeResult lr = diagnoseLatitude(g, st, f, theta, nbins);
        DepthResult dr = diagnoseDepth(g, st, lr);
        TransportObserver observer = OBSERVER.get();
        double[] before = observer == null ? null : st.vF.clone();
        applyDepthToState(g, st, dr);
        if (observer != null) observer.sample(theta, st, lr, dr, before);
    }

    public static Result computeFields(OceanGrid g, double[] tK, double[] sPsu,
                                       double[] bSurf, double[] kv3, double[] dVdtM3S, int nbins) {
        int nx = g.nx, ny = g.ny, nz = g.nz;
        int n3 = nx * ny * nz;
        if (nbins < 1) nbins = 1;
        double[] rho3 = new double[n3];
        double rhoMin = Double.POSITIVE_INFINITY, rhoMax = Double.NEGATIVE_INFINITY;
        for (int j = 1; j < ny - 1; j++)
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int wl = g.wetLayers[g.idx(i, j)];
                for (int k = 0; k < wl; k++) {
                    int q = (k * ny + j) * nx + i;
                    double rho = linearRho(sPsu[q], tK[q]);
                    rho3[q] = rho;
                    rhoMin = Math.min(rhoMin, rho); rhoMax = Math.max(rhoMax, rho);
                }
            }
        if (rhoMin==Double.POSITIVE_INFINITY && rhoMax==Double.NEGATIVE_INFINITY) {
            return new Result(nbins, 0.0, 0.0, 0.0,
                    new double[nbins], new double[nbins], new double[nbins], new double[nbins]);
        }
        if (!Double.isFinite(rhoMin) || !Double.isFinite(rhoMax)) throw new ArithmeticException("non-finite density");
        double drho = (rhoMax - rhoMin) / nbins;
        if (rhoMax>rhoMin && drho<1.0e-9) drho = 1.0e-9;
        double[] surf = new double[nbins], mix = new double[nbins], res = new double[nbins], psi = new double[nbins];
        double area;
        for (int j = 1; j < ny - 1; j++)
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int js = j * nx + i;
                int q0 = j * nx + i;
                double b = bSurf == null ? 0.0 : bSurf[js];
                if (Double.isFinite(b)) {
                    int m = binOf(rho3[q0], rhoMin, drho, nbins);
                    area = g.cellAreaM2(j);
                surf[m] += b * area / 9.81;
                }
                if (kv3 != null) {
                    int wl = g.wetLayers[js];
                    area = g.cellAreaM2(j);
                    for (int k = 0; k + 1 < wl; k++) {
                        int qU = (k * ny + j) * nx + i;
                        int qD = ((k + 1) * ny + j) * nx + i;
                        double ku = kv3[qU], kd = kv3[qD];
                        double kk = 0.5 * (ku + kd);
                        if (!Double.isFinite(kk)) continue;
                        double dzI = 0.5 * (g.dz[k] + g.dz[k + 1]);
                double qMix = kk * (rho3[qD] - rho3[qU]) / dzI * area
                        / AdvectionDiffusionSolver.RHO0;
                        if (!Double.isFinite(qMix) || Math.abs(qMix) < 1.0e-30) continue;
                        int mD = binOf(rho3[qD], rhoMin, drho, nbins);
                        int mU = binOf(rho3[qU], rhoMin, drho, nbins);
                if (mD != mU) { mix[mD] -= qMix; mix[mU] += qMix; }
                    }
                }
            }
        double next = 0.0;
        for (int m = nbins - 1; m >= 0; m--) {
            double rv = (dVdtM3S != null && m < dVdtM3S.length) ? dVdtM3S[m] : 0.0;
            res[m] = Double.isFinite(rv) ? rv : 0.0;
            next += surf[m] + mix[m] + res[m];
            psi[m] = rhoMax==rhoMin ? 0 : next;
        }
        return new Result(nbins, rhoMin, rhoMax, drho, surf, mix, res, psi);
    }

    public static int binOf(double rho, double rhoMin, double drho, int nbins) {
        if (drho==0 && rho==rhoMin) return 0;
        int m = (int) Math.floor((rho - rhoMin) / drho);
        if (m < 0) m = 0;
        if (m >= nbins) m = nbins - 1;
        return m;
    }

    /** Same linear EOS as the active hydrostatic dynamics (Thermohaline constants). */
    public static double linearRho(double sPsu, double tK) {
        return AdvectionDiffusionSolver.RHO0 * (1.0
                - Thermohaline.ALPHA * (tK - 285.0)
                + Thermohaline.BETA * (sPsu - 35.0));
    }
}
