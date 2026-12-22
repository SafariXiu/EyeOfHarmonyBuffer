package com.EyeOfHarmonyBuffer.sim.ocean.staticcore;

import java.util.Arrays;
import java.util.Locale;

/**
 * 显式 season T 变量层的 reduced-space active-set（RSLS）Newton 求解器（实验性，默认路径不调用）。
 * 未知量为四季 T 场；active T 由 Tf(S) 导出（T-only 阶段 S 固定），残差为
 *   active: T - Tf(S)， free: F = A*T - b。
 * 线性子问题矩阵自由（FD JVP，按当前 active set 冻结），线搜索投影 T=max(Tf, T+alpha*d)。
 */
public final class P28SeasonTRslsSolver {
    static final ThreadLocal<double[][][]> MELT_AUDIT=new ThreadLocal<>();
    private interface MatVec { void apply(double[] v, double[] out); }
    private static double LAST_LIN_REL = 1.0;

    public static final class Result {
        public double[][] T;
        public double[] salt, water, startT;
        public boolean[][] active;
        public int newtonIterations;
        public int krylovIterations;
        public int evaluations;
        public double residualNorm;
        public boolean converged;
    }

    private static int idx(OceanGrid g, int i, int j, int k) {
        return (k * g.ny + j) * g.nx + i;
    }

    private static double[][] copyT(double[][] T) {
        double[][] out = new double[4][];
        for (int s = 0; s < 4; s++) out[s] = T[s].clone();
        return out;
    }

    private static double[] flatten(double[][] T, int n3) {
        double[] out = new double[4 * n3];
        for (int s = 0; s < 4; s++)
            System.arraycopy(T[s], 0, out, s * n3, n3);
        return out;
    }

    private static double[][] unflatten(double[] flat, int n3) {
        double[][] out = new double[4][n3];
        for (int s = 0; s < 4; s++)
            System.arraycopy(flat, s * n3, out[s], 0, n3);
        return out;
    }

    private static double norm2(double[] a) {
        double s = 0.0;
        for (double v : a) s += v * v;
        return Math.sqrt(s);
    }

    private static double dot(double[] a, double[] b) {
        double s = 0.0;
        for (int i = 0; i < a.length; i++) s += a[i] * b[i];
        return s;
    }

    /** 由当前 (T,F) 重建 active set；返回变化格数。 */
    private static int updateActive(boolean[][] A, double[][] T,
                                    P28SeasonTSystem.Result res, OceanGrid g, double ztol) {
        int changed = 0;
        for (int s = 0; s < 4; s++)
            for (int j = 1; j < g.ny - 1; j++)
                for (int i = 0; i < g.nx; i++) {
                    if (!g.isWet(i, j)) continue;
                    int js = j * g.nx + i;
                    int wl = Math.min(g.nz, g.wetLayers[g.idx(i, j)]);
                    for (int k = 0; k < wl; k++) {
                        int q = idx(g, i, j, k);
                        boolean ice = (k == 0) && res.ice[s][js];
                        boolean act = ice || (T[s][q] <= res.tf[s][q] + ztol
                                && res.freeResidual[s][q] > 0.0);
                        if (act != A[s][q]) {
                            A[s][q] = act;
                            changed++;
                        }
                    }
                }
        return changed;
    }

    private static void projectActive(double[][] T, P28SeasonTSystem.Result res,
                                      boolean[][] A, OceanGrid g) {
        for (int s = 0; s < 4; s++)
            for (int j = 1; j < g.ny - 1; j++)
                for (int i = 0; i < g.nx; i++) {
                    if (!g.isWet(i, j)) continue;
                    int wl = Math.min(g.nz, g.wetLayers[g.idx(i, j)]);
                    for (int k = 0; k < wl; k++) {
                        int q = idx(g, i, j, k);
                        if (A[s][q]) T[s][q] = res.tf[s][q];
                        else if (T[s][q] < res.tf[s][q]) T[s][q] = res.tf[s][q];
                    }
                }
    }

    private static double reducedNorm(double[][] R, boolean[][] A, OceanGrid g) {
        double s2 = 0.0;
        for (int s = 0; s < 4; s++)
            for (int j = 1; j < g.ny - 1; j++)
                for (int i = 0; i < g.nx; i++) {
                    if (!g.isWet(i, j)) continue;
                    int wl = Math.min(g.nz, g.wetLayers[g.idx(i, j)]);
                    for (int k = 0; k < wl; k++) {
                        int q = idx(g, i, j, k);
                        if (A[s][q]) continue;
                        double v = R[s][q];
                        s2 += v * v;
                    }
                }
        return Math.sqrt(s2);
    }

    private static boolean[] freeMask(boolean[][] A, OceanGrid g, int n3) {
        boolean[] free = new boolean[4 * n3];
        for (int s = 0; s < 4; s++)
            for (int j = 1; j < g.ny - 1; j++)
                for (int i = 0; i < g.nx; i++) {
                    if (!g.isWet(i, j)) continue;
                    int wl = Math.min(g.nz, g.wetLayers[g.idx(i, j)]);
                    for (int k = 0; k < wl; k++) {
                        int q = idx(g, i, j, k);
                        if (!A[s][q]) free[s * n3 + q] = true;
                    }
                }
        return free;
    }

    private static int gmres(MatVec jv, MatVec precond, double[] b, boolean[] free, int maxIter,
                             double target, double[] dx) {
        return gmres(jv,precond,b,free,maxIter,target,dx,false);
    }

    private static int gmres(MatVec jv, MatVec precond, double[] b, boolean[] free, int maxIter,
                             double target, double[] dx, boolean flexible) {
        int n = b.length;
        Arrays.fill(dx, 0.0);
        double bn = norm2(b);
        if (bn <= target || maxIter <= 0) { LAST_LIN_REL = 0.0; return 0; }
        int m = Math.min(maxIter, n);
        double[][] V = new double[m + 1][n];
        double[][] Z = flexible ? new double[m][] : null;
        double[][] H = new double[m + 1][m];
        double[] g = new double[m + 1];
        double[] cs = new double[m];
        double[] sn = new double[m];
        for (int i = 0; i < n; i++) V[0][i] = free[i] ? b[i] / bn : 0.0;
        g[0] = bn;
        int k = 0;
        for (int j = 0; j < m; j++) {
            double[] pv = new double[n];
            if (precond != null) precond.apply(V[j], pv);
            else System.arraycopy(V[j], 0, pv, 0, n);
            if (flexible) Z[j] = pv;
            double[] w = new double[n];
            jv.apply(pv, w);
            for (int i = 0; i < n; i++) if (!free[i]) w[i] = 0.0;
            for (int pass = 0; pass < 2; pass++) {
                for (int i = 0; i <= j; i++) {
                    double h = dot(w, V[i]);
                    H[i][j] += h;
                    for (int q = 0; q < n; q++) w[q] -= h * V[i][q];
                }
            }
            double normW = norm2(w);
            H[j + 1][j] = normW;
            if (normW > 0.0) {
                for (int q = 0; q < n; q++) V[j + 1][q] = w[q] / normW;
            }
            for (int i = 0; i < j; i++) {
                double h1 = H[i][j], h2 = H[i + 1][j];
                H[i][j] = cs[i] * h1 + sn[i] * h2;
                H[i + 1][j] = -sn[i] * h1 + cs[i] * h2;
            }
            double a = H[j][j], bb = H[j + 1][j];
            double rr = Math.hypot(a, bb);
            if (rr <= 0.0) break;
            cs[j] = a / rr;
            sn[j] = bb / rr;
            H[j][j] = cs[j] * a + sn[j] * bb;
            H[j + 1][j] = 0.0;
            double g0 = g[j], g1 = g[j + 1];
            g[j] = cs[j] * g0 + sn[j] * g1;
            g[j + 1] = -sn[j] * g0 + cs[j] * g1;
            k = j + 1;
            if (Math.abs(g[j + 1]) <= target) break;
            if (normW <= 0.0) break;
        }
        double[] y = new double[k];
        for (int r = k - 1; r >= 0; r--) {
            double s = g[r];
            for (int c = r + 1; c < k; c++) s -= H[r][c] * y[c];
            y[r] = Math.abs(H[r][r]) > 0.0 ? s / H[r][r] : 0.0;
        }
        double[] yvec = new double[n];
        for (int j = 0; j < k; j++)
            for (int i = 0; i < n; i++) yvec[i] += y[j] * (flexible ? Z[j][i] : V[j][i]);
        if (!flexible && precond != null) precond.apply(yvec, dx);
        else System.arraycopy(yvec, 0, dx, 0, n);
        for (int i = 0; i < n; i++) if (!free[i]) dx[i] = 0.0;
        LAST_LIN_REL = (k > 0) ? Math.abs(g[k]) / Math.max(1.0e-300, bn) : 1.0;
        return k;
    }

    private static MatVec temperaturePC(OceanGrid g, P28SeasonTSystem.Result prefRes,
                                        boolean[] free, double prefDt, int preIter, double preTol) {
        final int prefN3 = g.nx*g.ny*g.nz;
        return new MatVec() {
            @Override public void apply(double[] v, double[] out) {
                Arrays.fill(out, 0.0);
                double[] rhsS = new double[prefN3];
                boolean[] fixedS = new boolean[prefN3];
                double[][] zAll = new double[4][prefN3];
                // 默认做两遍前向 block Gauss-Seidel 以近似四季 storage -I 的周期耦合；
                // 可用 precondcoupling/sweeps 覆盖诊断（0 = block-diagonal）。
                int sweeps = Integer.getInteger("eoh.p28.seasonT.precondsweeps", 2);
                double cSign = Double.parseDouble(
                        System.getProperty("eoh.p28.seasonT.precondcoupling", "1"));
                for (int sweep = 0; sweep < sweeps; sweep++) {
                    for (int s = 0; s < 4; s++) {
                        Arrays.fill(rhsS, 0.0);
                        double[] zPrev = zAll[(s + 3) & 3];
                        for (int q = 0; q < prefN3; q++) {
                            int p = s * prefN3 + q;
                            if (free[p]) rhsS[q] = v[p] + cSign * zPrev[q];
                            fixedS[q] = !free[p];
                        }
                        P28AnnualTSPreconditioner.applySeasonT(g, prefRes.state[s],
                                rhsS, zAll[s], prefDt, prefRes.gq[s], preIter, preTol,
                                fixedS);
                    }
                }
                for (int s = 0; s < 4; s++)
                    System.arraycopy(zAll[s], 0, out, s * prefN3, prefN3);
            }
        };
    }

    public static double[] saltRows(double[] w, double[] defect, double[] s, double[] initial) {
        double[] rows = defect.clone();
        double[] change = new double[s.length];
        for (int q = 0; q < s.length; q++) change[q] = s[q]-initial[q];
        double correction = saltMean(w,change)-saltMean(w,defect);
        for (int q = 0; q < s.length; q++) if (w[q] > 0) rows[q] += correction;
        return rows;
    }

    public static double saltMean(double[] w, double[] a) {
        double sum = 0, corr = 0;
        for (int q = 0; q < w.length; q++) {
            double y = w[q]*a[q]-corr, next = sum+y;
            corr = (next-sum)-y;
            sum = next;
        }
        return sum;
    }

    /** Fixed seasonal ice inventory only. All norms use 1 K, 1 psu and 1 kg/m2 units. */
    public static final class Joint {
        private final OceanGrid grid;
        private final P28SeasonTSystem system;
        private final int n, m, so, wo;
        private final double[] yearStart;
        private final double[] weights, initial;
        private final boolean[] live;
        private int evaluations;

        public Joint(OceanGrid g, P28SeasonTSystem sys, double[] salt) {
            this(g,sys,salt,null);
        }

        public Joint(OceanGrid g, P28SeasonTSystem sys, double[] salt, double[] startT) {
            yearStart=startT==null ? null : startT.clone();
            grid = g; system = sys; initial = salt.clone();
            m = g.nx*g.ny; n = m*g.nz; so = yearStart==null ? 4*n : 5*n; wo = so+n;
            if (yearStart!=null && yearStart.length!=n) throw new IllegalArgumentException("year T size");
            weights = new double[n]; live = new boolean[wo+m];
            double volume = 0;
            for (int j=1; j<g.ny-1; j++) for (int i=0; i<g.nx; i++) {
                if (!g.isWet(i,j)) continue;
                if (g.wetLayers[g.idx(i,j)] != g.nz)
                    throw new IllegalArgumentException("Audit shallow-column salt budget first");
                for (int k=0; k<g.nz; k++) {
                    int q = idx(g,i,j,k);
                    weights[q] = g.cellAreaM2(j)*g.dz[k];
                    volume += weights[q];
                    for (int s=0; s<=so/n; s++) live[s*n+q] = true;
                }
            }
            if (!(volume > 0) || salt.length != n) throw new IllegalArgumentException("salt grid");
            for (int q=0; q<n; q++) weights[q] /= volume;
            Arrays.fill(live, wo, wo+m, true);
        }

        private final class Point {
            final double[] x, r;
            final boolean[][] mask;
            final P28SeasonTSystem.Result fields;
            final double norm, rawS, inventory;
            int bad, release;
            double gap;

            Point(double[] x, boolean[][] mask) {
                this(x,mask,null);
            }

            Point(double[] x, boolean[][] mask, IceOceanFluxCoupling.MeltBranch[][] linearize) {
                this.x = x; this.mask = mask;
                double[] salt = Arrays.copyOfRange(x,so,wo);
                fields = system.evaluate(unflatten(x,n),mask,salt,Arrays.copyOfRange(x,wo,x.length),linearize,
                        yearStart==null ? null : Arrays.copyOfRange(x,4*n,so));
                evaluations++;
                r = Arrays.copyOf(flatten(fields.residual,n),x.length);
                if (yearStart!=null) for (int q=0;q<n;q++) if (live[q])
                    r[4*n+q]=x[4*n+q]-fields.endT[q];
                System.arraycopy(saltRows(weights,fields.saltDefect,salt,initial),0,r,so,n);
                System.arraycopy(fields.waterDefect,0,r,wo,m);
                inventory = saltMean(weights,salt)-saltMean(weights,initial);
                rawS = norm2(fields.saltDefect); norm = norm2(r);
                if (!Double.isFinite(norm+rawS+inventory)) throw new ArithmeticException("non-finite joint residual");
                for (int p=0; p<4*n; p++) if (live[p]) {
                    int s=p/n, q=p%n;
                    if (x[p] < fields.tf[s][q]-1e-6) bad++;
                    if (mask[s][q]) {
                        gap = Math.max(gap,Math.abs(r[p]));
                        if (fields.freeResidual[s][q] < 0 && !(q<m && fields.ice[s][q])) release++;
                    }
                }
            }
        }

        private Point derivativePoint(double[] x, boolean[][] mask, IceOceanFluxCoupling.MeltBranch[][] branches, boolean precise) {
            if (!precise) return new Point(x,mask,branches);
            BulkIceSteadyThermal.PRECISE_JVP.set(true);
            try { return new Point(x,mask,branches); }
            finally { BulkIceSteadyThermal.PRECISE_JVP.remove(); }
        }

        // Only trials rebuild the active set. Jv differentiates T-Tf(S) on the base branch.
        private Point project(double[] x, boolean[][] old, double ztol) {
            return project(x,old,ztol,null);
        }

        private Point project(double[] x, boolean[][] old, double ztol, double[] trace) {
            boolean[][] a = new boolean[4][];
            for (int s=0;s<4;s++) a[s]=old[s].clone();
            for (int pass=0;pass<20;pass++) {
                Point p = new Point(x,a);
                if (trace!=null && pass==0) trace[0]=p.norm;
                boolean changed = false;
                // Retract the old active branch onto the new salinity-dependent bound
                // before testing its multiplier. Otherwise a moving Tf causes false releases.
                for (int i=0;i<4*n;i++) if (live[i]) {
                    int s=i/n, q=i%n;
                    double tf=p.fields.tf[s][q];
                    if ((a[s][q] || x[i]<tf) && x[i]!=tf) {
                        x[i]=tf; changed=true;
                    }
                }
                if (changed) continue;
                if (trace!=null && Double.isNaN(trace[1])) trace[1]=p.norm;
                for (int i=0;i<4*n;i++) if (live[i]) {
                    int s=i/n, q=i%n;
                    double tf=p.fields.tf[s][q];
                    boolean forced=q<m && p.fields.ice[s][q];
                    boolean next=forced || (x[i]<=tf+ztol && p.fields.freeResidual[s][q]>0);
                    double value=next ? tf : Math.max(x[i],tf);
                    changed |= next!=a[s][q] || value!=x[i];
                    a[s][q]=next; x[i]=value;
                }
                if (!changed) return p;
            }
            return null;
        }

        private String groups(double[] v) {
            return String.format(Locale.ROOT,"T=%.6e S=%.6e W=%.6e",
                    norm2(Arrays.copyOf(v,so)),norm2(Arrays.copyOfRange(v,so,wo)),
                    norm2(Arrays.copyOfRange(v,wo,v.length)));
        }

        // Re-evaluate the combined direction, independently of the Arnoldi estimate.
        private double[] diagnose(Point p, MatVec jv, double[] dx, int maxK) {
            double[] jd=new double[dx.length], err=p.r.clone();
            jv.apply(dx,jd);
            for (int i=0;i<err.length;i++) err[i]+=jd[i];
            System.out.printf(Locale.ROOT,"JDIAG estimate=%g direct=%g residual %s dx %s%n",
                    LAST_LIN_REL,norm2(err)/p.norm,groups(err),groups(dx));
            double[] sum=new double[dx.length];
            int[] cuts={0,so,wo,dx.length};
            for (int block=0;block<3;block++) {
                double[] v=new double[dx.length], y=new double[dx.length];
                for (int i=cuts[block];i<cuts[block+1];i++) v[i]=dx[i];
                if (norm2(v)>0) jv.apply(v,y);
                for (int i=0;i<sum.length;i++) sum[i]+=y[i];
                System.out.println("JDIAG from="+"TSW".charAt(block)+" "+groups(y));
            }
            for (int i=0;i<sum.length;i++) sum[i]-=jd[i];
            System.out.println("JDIAG nonadditivity "+groups(sum));
            double[] rhs=new double[dx.length], ds=new double[dx.length];
            boolean[] saltOnly=new boolean[dx.length];
            for (int i=so;i<wo;i++) { rhs[i]=-p.r[i]; saltOnly[i]=live[i]; }
            double saved=LAST_LIN_REL;
            try {
                if (norm2(rhs)>0) {
                    int used=gmres(jv,null,rhs,saltOnly,maxK,1e-3*norm2(rhs),ds,true);
                    double[] y=new double[dx.length];
                    if (norm2(ds)>0) jv.apply(ds,y);
                    for (int i=so;i<wo;i++) y[i]-=rhs[i];
                    System.out.printf(Locale.ROOT,"JDIAG Sonly K=%d estimate=%g direct=%g response %s%n",
                            used,LAST_LIN_REL,norm2(Arrays.copyOfRange(y,so,wo))/norm2(rhs),groups(y));
                }
            } finally { LAST_LIN_REL=saved; }
            if (!Arrays.equals(p.r,new Point(p.x,p.mask).r)) throw new IllegalStateException("base drift");
            return jd;
        }

        // Same h for the combined and component increments, no per-block renormalisation.
        private void micro(Point base, double[] dx, double eps, WaterMassTransformation.BinAudit bins, boolean locked) {
            System.out.println("CAUSE meltLocked="+locked);
            int[] cuts={0,so,wo,dx.length};
            WaterMassTransformation.BIN_AUDIT.set(bins);
            double[][] saved=AdvectionDiffusionSolver.P28_Q_CAPTURE_NEXT;
            try {
                for (double factor : new double[]{1,10,100}) {
                    double h=factor*eps/norm2(dx);
                    double[] err=new double[dx.length];
                    double[][] qerr=new double[4][m], verr=new double[4][n], werr=new double[4][n];
                    double[][] melt=new double[4][m];
                    double[][] basal=new double[4][m];
                    double[][][][] samples=new double[5][4][4][m];
                    bins.geometry(0);
                    for (int mode=0;mode<5;mode++) {
                        double[] x=base.x.clone();
                        int lo=mode==0 ? 0 : cuts[mode-1], hi=mode==0 ? x.length : mode==4 ? 0 : cuts[mode];
                        for (int i=lo;i<hi;i++) x[i]+=h*dx[i];
                        double[][] heat=new double[4][m];
                        AdvectionDiffusionSolver.P28_Q_CAPTURE_NEXT=heat;
                        MELT_AUDIT.set(samples[mode]);
                        Point p=new Point(x,base.mask,locked ? base.fields.melt : null);
                        double sign=mode==0 ? 1 : mode==4 ? 2 : -1;
                        for (int i=0;i<err.length;i++) err[i]+=sign*(p.r[i]-base.r[i])/h;
                        for (int s=0;s<4;s++) {
                            OceanState st=p.fields.state[s];
                            for (int q=0;q<n;q++) {
                                verr[s][q]+=sign*st.vF[q]; werr[s][q]+=sign*st.wF[q];
                                if (q<m) qerr[s][q]+=sign*heat[s][q];
                                if (q<m) melt[s][q]+=sign*samples[mode][0][s][q];
                                if (q<m) basal[s][q]+=sign*samples[mode][3][s][q];
                            }
                        }
                    }
                    int worst=0;
                    for (int i=0;i<4*n;i++) if (Math.abs(err[i])>Math.abs(err[worst])) worst=i;
                    double[] other=Arrays.copyOf(err,so);
                    double[] basalT=new double[so];
                    double open=0;
                    for (int s=0;s<4;s++) for (int js=0;js<m;js++) {
                        open=Math.hypot(open,(qerr[s][js]-melt[s][js])/h);
                        if (!live[js]) continue;
                        double depth=Math.max(grid.dz[0],Math.min(base.fields.state[s].mixedLayerDepth[js],
                                grid.columnDepthM(js%grid.nx,js/grid.nx)));
                        double top=0;
                        for (int k=0;k<grid.nz;k++) {
                            int q=k*m+js;
                            double frac=Math.max(0,Math.min(grid.dz[k],depth-top))/grid.dz[k];
                            top+=grid.dz[k];
                            if (!base.mask[s][q]) other[s*n+q]+=frac*melt[s][js]/h*system.seasonSeconds()
                                    /(AdvectionDiffusionSolver.RHO0*OceanConstants.C_OCEAN*depth);
                            if (!base.mask[s][q]) basalT[s*n+q]=-frac*basal[s][js]/h*system.seasonSeconds()
                                    /(AdvectionDiffusionSolver.RHO0*OceanConstants.C_OCEAN*depth);
                        }
                    }
                    int season=worst/n, col=worst%m;
                    double[] remainder=other.clone();
                    for (int i=0;i<so;i++) remainder[i]-=basalT[i];
                    System.out.printf(Locale.ROOT,"CAUSE basalQ=%g basalT=%g afterBoth=%g worstErr=%g worstBasal=%g%n",
                            norm2(flatten(basal,m))/h,norm2(basalT),norm2(remainder),err[worst],basalT[worst]);
                    System.out.printf(Locale.ROOT,"CAUSE melt=%g open=%g remainingT=%g season=%d js=%d cap=%g gap(base,all,T,S)=%g,%g,%g,%g%n",
                            norm2(flatten(melt,m))/h,open,norm2(other),season,col,samples[4][2][season][col],
                            samples[4][1][season][col],samples[0][1][season][col],samples[1][1][season][col],samples[2][1][season][col]);
                    System.out.printf(Locale.ROOT,"CAUSE eps=%g crossings=%d addErr %s worst=%d Q=%g vF=%g wF=%g%n",
                            h*norm2(dx),bins.changes,groups(err),worst,norm2(flatten(qerr,m))/h,
                            norm2(flatten(verr,n))/h,norm2(flatten(werr,n))/h);
                }
            } finally {
                AdvectionDiffusionSolver.P28_Q_CAPTURE_NEXT=saved;
                MELT_AUDIT.remove();
                WaterMassTransformation.BIN_AUDIT.remove();
            }
        }

        // Approximate M by (I+D)^-1 on the zero-volume-mean subspace, where
        // D=sum(dt L_s). Then (M-I)^-1 ≈ -I-D^-1. Never pin a physical salt cell.
        private void saltPC(Point p, double[] v, double[] z, int iters, double tol) {
            double[] rhs=Arrays.copyOfRange(v,so,wo), corr=new double[n];
            boolean[] wet=Arrays.copyOfRange(live,so,wo);
            double mean=saltMean(weights,rhs);
            for(int q=0;q<n;q++) if(wet[q]) rhs[q]-=mean;
            MatVec transport=(x,y)->{
                P28AnnualTSPreconditioner.annualTransport(grid,p.fields.state,system.seasonSeconds(),x,y);
                double shift=saltMean(weights,x)-saltMean(weights,y);
                for(int q=0;q<n;q++) if(wet[q]) y[q]+=shift;
            };
            double saved=LAST_LIN_REL;
            try {
                gmres(transport,null,rhs,wet,iters,tol*norm2(rhs),corr);
            } finally { LAST_LIN_REL=saved; }
            double offset=saltMean(weights,corr);
            for(int q=0;q<n;q++) if(wet[q]) z[so+q]=mean-rhs[q]-corr[q]+offset;
        }

        // Eliminate dStart from dStart-dT3=bStart in the approximate periodic T block.
        // The true JVP includes the full Stage B response, including frazil heating.
        private MatVec jointThermal(Point p,int iters,double tol) {
            MatVec thermal=temperaturePC(grid,p.fields,freeMask(p.mask,grid,n),system.seasonSeconds(),iters,tol);
            return (v,z)->{
                double[] rhs=Arrays.copyOf(v,4*n);
                if (yearStart!=null) for (int q=0;q<n;q++) rhs[q]+=v[4*n+q];
                thermal.apply(rhs,z);
                for (int i=0;i<4*n;i++) if (p.mask[i/n][i%n]) z[i]=v[i];
                if (yearStart!=null) for (int q=0;q<n;q++) z[4*n+q]=v[4*n+q]+z[3*n+q];
            };
        }

        private MatVec pc(Point p, int iters, double tol, MatVec jv, boolean annualSalt, boolean cross) {
            MatVec thermal=jointThermal(p,iters,tol);
            return (v,z) -> {
                Arrays.fill(z,0);
                if (annualSalt) saltPC(p,v,z,iters,tol);
                else {
                    double mean = saltMean(weights,Arrays.copyOfRange(v,so,wo));
                    for (int q=0;q<n;q++) if (live[so+q]) z[so+q]=2*mean-v[so+q];
                }
                for (int i=wo;i<z.length;i++) z[i]=-v[i];
                // Upper triangular inverse: T RHS -= J_TS zS. Keep the same base
                // and melt branch as the outer Krylov solve; no candidate is committed.
                double[] rhs=v;
                if (cross) {
                    double[] ds=new double[v.length], response=new double[v.length];
                    System.arraycopy(z,so,ds,so,n);
                    if (norm2(ds)>0) jv.apply(ds,response);
                    rhs=v.clone();
                    for (int i=0;i<so;i++) rhs[i]-=response[i];
                }
                double[] temp=new double[so];
                thermal.apply(rhs,temp);
                System.arraycopy(temp,0,z,0,so);
            };
        }

        // Nonlinear trial correction: keep the proposed annual S/W, re-solve T on
        // the new geometry. Every acceptance uses the unfrozen joint residual.
        private Point correctTemperature(Point start, int steps, int maxK, double eps, double ztol,
                                         int iters, double pcTol, boolean precise, boolean lockMelt, Result result) {
            Point cur=start;
            double outerEstimate=LAST_LIN_REL;
            try {
                for (int step=0;step<steps;step++) {
                    final Point p=cur;
                    double[] rhs=Arrays.copyOf(p.r,so), dt=new double[so];
                    for (int i=0;i<so;i++) rhs[i]=-rhs[i];
                    double initialT=norm2(rhs);
                    if (!(initialT>0)) break;
                    IceOceanFluxCoupling.MeltBranch[][] branches=lockMelt ? p.fields.melt : null;
                    double[] ref=precise ? derivativePoint(p.x,p.mask,branches,true).r : p.r;
                    MatVec jv=(v,out)->{
                        double vn=norm2(v);
                        if (!(vn>0)) throw new ArithmeticException("zero T correction direction");
                        double h=eps/vn;
                        double[] trial=p.x.clone();
                        for (int i=0;i<so;i++) trial[i]+=h*v[i];
                        Point pert=derivativePoint(trial,p.mask,branches,precise);
                        for (int i=0;i<so;i++) out[i]=(pert.r[i]-ref[i])/h;
                    };
                    MatVec pre=jointThermal(p,iters,pcTol);
                    int used=gmres(jv,pre,rhs,Arrays.copyOf(live,so),maxK,1e-3*initialT,dt,true);
                    result.krylovIterations+=used;
                    for (int ls=0;ls<6;ls++) {
                        double a=Math.scalb(1.0,-ls);
                        double[] x=p.x.clone();
                        for (int i=0;i<so;i++) x[i]+=a*dt[i];
                        Point trial=project(x,p.mask,ztol);
                        if (trial!=null && trial.norm<p.norm) { cur=trial; break; }
                    }
                    System.out.printf(Locale.ROOT,"JOINT correctT step=%d K=%d estimate=%g before=%g after=%g %s%n",
                            step,used,LAST_LIN_REL,p.norm,cur.norm,groups(cur.r));
                    if (cur==p) break;
                }
                return cur;
            } finally { LAST_LIN_REL=outerEstimate; }
        }

        public Result solve(double[][] t, boolean[][] mask, double[] water, int maxN, int maxK,
                            double tol, double ztol, double eps, boolean usePC, int iters, double pcTol) {
            return solveFrom(t,mask,initial,water,maxN,maxK,tol,ztol,eps,usePC,iters,pcTol);
        }

        // Warm starts must not redefine the reference salt inventory.
        public Result solveFrom(double[][] t, boolean[][] mask, double[] saltStart, double[] water, int maxN, int maxK,
                                double tol, double ztol, double eps, boolean usePC, int iters, double pcTol) {
            if (saltStart.length!=n) throw new IllegalArgumentException("salt start length");
            if (maxN<0 || maxK<1 || !(eps>0) || !(tol>0) || !(ztol>=0) || water.length!=m)
                throw new IllegalArgumentException("joint solver controls");
            evaluations=0;
            final boolean lockMelt=Boolean.getBoolean("p28fp.seasonT.meltJvp");
            final int pcStart=Integer.getInteger("p28fp.seasonT.pcStart",0);
            final boolean salt=Boolean.getBoolean("p28fp.seasonT.saltPC");
            final boolean cross=Boolean.getBoolean("p28fp.seasonT.crossPC");
            final int correctT=Integer.getInteger("p28fp.seasonT.correctT",0);
            System.out.println("JOINT meltJvp="+lockMelt+" saltPC="+salt+" crossPC="+cross+" pcStart="+pcStart);
            double[] x=Arrays.copyOf(flatten(t,n),wo+m);
            if (yearStart!=null) System.arraycopy(yearStart,0,x,4*n,n);
            System.arraycopy(saltStart,0,x,so,n); System.arraycopy(water,0,x,wo,m);
            Point cur=project(x,mask,ztol);
            if (cur==null) throw new IllegalStateException("initial active projection cycled");
            Result result=new Result();
            for (int k=0;k<=maxN;k++) {
                final Point base=cur;
                System.out.printf(Locale.ROOT,"JOINT it=%d r=%.9e T=%.6e Sraw=%.6e W=%.6e inventory=%.3e badT=%d gap=%.3e release=%d active=%s%n",
                        k,base.norm,norm2(Arrays.copyOf(base.r,so)),base.rawS,norm2(base.fields.waterDefect),
                        base.inventory,base.bad,base.gap,base.release,activeCount(base.mask,grid));
                if (yearStart!=null) System.out.printf(Locale.ROOT,"JOINT yearT=%.9e seasonT=%.9e%n",
                        norm2(Arrays.copyOfRange(base.r,4*n,so)),norm2(Arrays.copyOf(base.r,4*n)));
                result.newtonIterations=k;
                result.converged=base.norm<=tol && base.rawS<=tol && base.bad==0 && base.release==0
                        && base.gap<=ztol && Math.abs(base.inventory)<=tol/Math.sqrt(n);
                if (result.converged || k==maxN) break;
                double[] b=base.r.clone(), dx=new double[b.length];
                for (int i=0;i<b.length;i++) b[i]=-b[i];
                boolean audit=k==Integer.getInteger("p28fp.seasonT.jointdiag",-1);
                if (audit) System.out.printf(Locale.ROOT,"JDIAG baseHash=%08x maskHash=%08x residualHash=%08x%n",
                        Arrays.hashCode(base.x),Arrays.deepHashCode(base.mask),Arrays.hashCode(base.r));
                final WaterMassTransformation.BinAudit bins=audit && Boolean.getBoolean("p28fp.seasonT.bincheck")
                        ? new WaterMassTransformation.BinAudit(n) : null;
                if (bins!=null) {
                    WaterMassTransformation.BIN_AUDIT.set(bins);
                    try {
                        if (!Arrays.equals(base.r,new Point(base.x,base.mask).r))
                            throw new IllegalStateException("bin capture changed base");
                        bins.replay=true;
                    } finally { WaterMassTransformation.BIN_AUDIT.remove(); }
                }
                int[] calls={0};
                final IceOceanFluxCoupling.MeltBranch[][] branches=lockMelt ? base.fields.melt : null;
                if (audit && !Arrays.equals(base.r,new Point(base.x,base.mask,base.fields.melt).r))
                    throw new IllegalStateException("melt linearization changed base");
                final boolean precise=Boolean.getBoolean("p28fp.seasonT.preciseJvp")
                        && k>=Integer.getInteger("p28fp.seasonT.preciseStart",0);
                final double[] reference=precise ? derivativePoint(base.x,base.mask,branches,true).r : base.r;
                if (precise) {
                    double[] delta=reference.clone();
                    for (int i=0;i<delta.length;i++) delta[i]-=base.r[i];
                    System.out.println("JOINT preciseJvp referenceShift "+groups(delta));
                }
                MatVec jv=(v,out)->{
                    double vn=norm2(v);
                    if (!(vn>0)) throw new ArithmeticException("zero joint direction");
                    double h=eps/vn;
                    double[] trial=base.x.clone();
                    for (int i=0;i<v.length;i++) if (live[i]) trial[i]+=h*v[i];
                    Point pert;
                    if (bins==null) pert=derivativePoint(trial,base.mask,branches,precise);
                    else {
                        bins.changes=0;
                        WaterMassTransformation.BIN_AUDIT.set(bins);
                        try { pert=derivativePoint(trial,base.mask,branches,precise); }
                        finally { WaterMassTransformation.BIN_AUDIT.remove(); }
                        System.out.printf(Locale.ROOT,"JDIAG jvp=%d eps=%g crossings=%d%n",++calls[0],eps,bins.changes);
                    }
                    for (int i=0;i<v.length;i++) out[i]=live[i] ? (pert.r[i]-reference[i])/h : 0;
                };
                int used=gmres(jv,usePC ? pc(base,iters,pcTol,jv,k>=pcStart && salt,k>=pcStart && cross) : null,b,live,maxK,
                        1e-3*base.norm,dx,true);
                result.krylovIterations+=used;
                double[] jd=audit && norm2(dx)>0 ? diagnose(base,jv,dx,maxK) : null;
                boolean cause=bins!=null && jd!=null && Boolean.getBoolean("p28fp.seasonT.cause");
                if (cause) {
                    micro(base,dx,eps,bins,false);
                    micro(base,dx,eps,bins,true);
                }
                boolean accepted=false;
                for (int ls=0;ls<12;ls++) {
                    double alpha=Math.scalb(1.0,-ls);
                    double[] cand=base.x.clone();
                    for (int i=0;i<cand.length;i++) if (live[i]) {
                        cand[i]+=alpha*dx[i];
                        if (i>=wo) cand[i]=Math.max(0,cand[i]);
                    }
                    // Remove the inexact Krylov step’s inventory drift on the fixed-ice manifold.
                    double drift=saltMean(weights,Arrays.copyOfRange(cand,so,wo))-saltMean(weights,initial);
                    boolean feasible=true;
                    for (int q=0;q<n;q++) if (live[so+q]) {
                        cand[so+q]-=drift;
                        if (!(cand[so+q]>0)) feasible=false;
                    }
                    if (!feasible) continue;
                    if (bins!=null) {
                        WaterMassTransformation.BIN_AUDIT.set(bins);
                        try {
                            for (int mode=1;mode<=3;mode++) {
                                bins.geometry(0);
                                bins.freezeLatitude=(mode&1)!=0;
                                bins.freezeDepth=(mode&2)!=0;
                                Point frozen=new Point(cand,base.mask);
                                System.out.printf(Locale.ROOT,"JDIAG alpha=%g freezeLat=%b freezeDepth=%b changes=%d norm=%.8g %s%n",
                                        alpha,bins.freezeLatitude,bins.freezeDepth,bins.changes,frozen.norm,groups(frozen.r));
                            }
                            if (cause && (ls==0 || ls==3 || ls==6)) {
                                bins.freezeLatitude=bins.freezeDepth=false;
                                for (int mode=1;mode<=2;mode++) {
                                    bins.geometry(mode);
                                    Point alt=new Point(cand,base.mask);
                                    System.out.printf(Locale.ROOT,"CAUSE alpha=%g mode=%d born=%d lost=%d moved=%d inversions=%d r=%g %s%n",
                                            alpha,mode,bins.born,bins.lost,bins.moved,bins.inversions,alt.norm,groups(alt.r));
                                }
                            }
                        } finally { WaterMassTransformation.BIN_AUDIT.remove(); }
                    }
                    double[] trace=jd==null ? null : new double[]{Double.NaN,Double.NaN};
                    Point next=project(cand,base.mask,ztol,trace);
                    if (trace!=null && next!=null) {
                        int changes=0, worst=0;
                        double[] model=base.r.clone();
                        for (int i=0;i<model.length;i++) {
                            model[i]+=alpha*jd[i];
                            if (i<4*n && next.mask[i/n][i%n]!=base.mask[i/n][i%n]) changes++;
                            if (Math.abs(next.r[i])>Math.abs(next.r[worst])) worst=i;
                        }
                        System.out.printf(Locale.ROOT,"JDIAG alpha=%g pred=%g fixed=%g projected=%g dynamic=%g flips=%d worst=%d %s%n",
                                alpha,norm2(model),trace[0],trace[1],next.norm,changes,worst,groups(next.r));
                    }
                    if (next==null) System.out.printf(Locale.ROOT,"JOINT cycle alpha=%g%n",alpha);
                    if (next!=null && ls==0 && correctT>0 && k>=pcStart)
                        next=correctTemperature(next,correctT,maxK,eps,ztol,iters,pcTol,precise,lockMelt,result);
                    if (next!=null && next.norm<base.norm) {
                        cur=next; accepted=true;
                        System.out.printf(Locale.ROOT,"JOINT step alpha=%g krylov=%d linEst=%g%n",alpha,used,LAST_LIN_REL);
                        break;
                    }
                }
                if (!accepted) { System.out.println("JOINT line-search failed"); break; }
            }
            result.T=unflatten(cur.x,n); result.active=cur.mask;
            result.startT=yearStart==null ? null : Arrays.copyOfRange(cur.x,4*n,so);
            result.salt=Arrays.copyOfRange(cur.x,so,wo); result.water=Arrays.copyOfRange(cur.x,wo,wo+m);
            result.residualNorm=cur.norm; result.evaluations=evaluations;
            return result;
        }
    }

    public static Result solve(P28SeasonTSystem sys, OceanGrid g,
                               double[][] T0, boolean[][] active0,
                               int maxNewton, int maxKrylov, double tol, double ztol,
                               double fdEps, double maxAlpha, boolean freezeMask,
                               int freezeAfter, boolean usePrecond, int preIter, double preTol,
                               boolean verbose) {
        int n3 = g.nx * g.ny * g.nz;
        int N = 4 * n3;
        double[][] T = copyT(T0);
        boolean[][] A = new boolean[4][n3];
        if (active0 != null)
            for (int s = 0; s < 4; s++)
                if (active0[s] != null)
                    System.arraycopy(active0[s], 0, A[s], 0,
                            Math.min(n3, active0[s].length));
        Result out = new Result();
        int[] evalCount = { 1 };
        P28SeasonTSystem.Result res = sys.evaluate(T, A);
        int newton = 0, krylovTotal = 0;
        double rnorm = reducedNorm(res.residual, A, g);
        boolean converged = false;
        if (verbose)
            System.out.println(String.format(Locale.ROOT,
                    "P28TNEWTON start n=%d r=%.6e tol=%.3e", N, rnorm, tol));
        if (freezeMask) {
            for (int recon = 0; recon < 20; recon++) {
                int ch = updateActive(A, T, res, g, ztol);
                if (ch == 0) break;
                projectActive(T, res, A, g);
                res = sys.evaluate(T, A);
                evalCount[0]++;
            }
            rnorm = reducedNorm(res.residual, A, g);
            if (verbose)
                System.out.println(String.format(Locale.ROOT,
                        "P28TNEWTON freeze-mask active=%s r=%.6e", activeCount(A, g), rnorm));
        }
        while (newton < maxNewton) {
            boolean frozen = freezeMask
                    || (freezeAfter >= 0 && newton >= freezeAfter);
            int maskDelta = 0;
            if (!frozen) {
                for (int recon = 0; recon < 20; recon++) {
                    int ch = updateActive(A, T, res, g, ztol);
                    if (ch == 0) break;
                    maskDelta += ch;
                    projectActive(T, res, A, g);
                    res = sys.evaluate(T, A);
                    evalCount[0]++;
                }
            }
            rnorm = reducedNorm(res.residual, A, g);
            if (verbose)
                System.out.println(String.format(Locale.ROOT,
                        "P28TNEWTON it=%d r=%.6e active=%s dmask=%d frozen=%b",
                        newton, rnorm, activeCount(A, g), maskDelta, frozen));
            if (rnorm <= tol) {
                converged = true;
                break;
            }
            final double[][] Tb = T;
            final P28SeasonTSystem.Result resB = res;
            final boolean[][] Ab = A;
            double[] rflat = flatten(resB.residual, n3);
            boolean[] free = freeMask(Ab, g, n3);
            double[] b = new double[N];
            double xrms2 = 0.0;
            int nfree = 0;
            for (int s = 0; s < 4; s++)
                for (int q = 0; q < n3; q++) {
                    int p = s * n3 + q;
                    if (free[p]) {
                        b[p] = -rflat[p];
                        xrms2 += Tb[s][q] * Tb[s][q];
                        nfree++;
                    }
                }
            final double xrms = nfree > 0 ? Math.sqrt(xrms2 / nfree) : 1.0;
            MatVec jv = new MatVec() {
                @Override public void apply(double[] v, double[] out) {
                    Arrays.fill(out, 0.0);
                    double vn = 0.0;
                    for (int p = 0; p < N; p++)
                        if (free[p]) vn += v[p] * v[p];
                    vn = Math.sqrt(vn);
                    if (!(vn > 0.0) || !Double.isFinite(vn)) return;
                    double eps = fdEps * Math.max(1.0, xrms) / vn;
                    double[][] Tp = new double[4][n3];
                    for (int s = 0; s < 4; s++) Tp[s] = Tb[s].clone();
                    for (int s = 0; s < 4; s++)
                        for (int q = 0; q < n3; q++) {
                            int p = s * n3 + q;
                            if (free[p]) Tp[s][q] += eps * v[p];
                        }
                    P28SeasonTSystem.Result rp = sys.evaluate(Tp, Ab);
                    evalCount[0]++;
                    for (int s = 0; s < 4; s++)
                        for (int q = 0; q < n3; q++) {
                            int p = s * n3 + q;
                            if (free[p])
                                out[p] = (rp.residual[s][q] - resB.residual[s][q]) / eps;
                        }
                }
            };
            MatVec precond = usePrecond ? temperaturePC(g,resB,free,sys.seasonSeconds(),preIter,preTol) : null;
            if (precond != null && Boolean.getBoolean("eoh.p28.seasonT.pcdiag")) {
                double[] vt = b.clone();
                double bn = norm2(vt);
                if (!(bn > 0.0)) {
                    for (int i = 0; i < N; i++) if (free[i]) vt[i] = 1.0;
                }
                double[] pt = new double[N];
                precond.apply(vt, pt);
                double[] jpt = new double[N];
                jv.apply(pt, jpt);
                double en = 0.0, vn = 0.0;
                for (int i = 0; i < N; i++) {
                    if (!free[i]) continue;
                    double e = jpt[i] - vt[i];
                    en += e * e;
                    vn += vt[i] * vt[i];
                }
                System.out.println(String.format(Locale.ROOT,
                        "P28TNEWTON pcdiag it=%d |JPv-v|/|v|=%.3e", newton,
                        Math.sqrt(en / Math.max(1.0e-300, vn))));
                if (Boolean.getBoolean("eoh.p28.seasonT.pcdiag.isolate")) {
                    double[] v0 = new double[N];
                    for (int q = 0; q < n3; q++) if (free[q]) v0[q] = b[q];
                    double[] p0 = new double[N];
                    precond.apply(v0, p0);
                    double[] jp0 = new double[N];
                    jv.apply(p0, jp0);
                    double ed = 0.0, eo = 0.0, vn0 = 0.0;
                    for (int i = 0; i < N; i++) {
                        if (!free[i]) continue;
                        if (i < n3) {
                            double e = jp0[i] - v0[i];
                            ed += e * e;
                            vn0 += v0[i] * v0[i];
                        } else {
                            eo += jp0[i] * jp0[i];
                        }
                    }
                    System.out.println(String.format(Locale.ROOT,
                            "P28TNEWTON pcdiag.isolate s0 diagRel=%.3e couplingRel=%.3e",
                            Math.sqrt(ed / Math.max(1.0e-300, vn0)),
                            Math.sqrt(eo / Math.max(1.0e-300, vn0))));
                }
            }
            double[] dx = new double[N];
            int used = gmres(jv, precond, b, free, maxKrylov,
                    Math.max(1.0e-12, 1.0e-3 * rnorm), dx);
            krylovTotal += used;
            boolean accepted = false;
            double alphaUsed = 0.0;
            double[][] Tnext = null;
            P28SeasonTSystem.Result resNext = null;
            double rnext = rnorm;
            for (int ls = 0; ls < 12; ls++) {
                double alpha = maxAlpha * Math.pow(0.5, ls);
                double[][] cand = new double[4][n3];
                for (int s = 0; s < 4; s++) {
                    cand[s] = Tb[s].clone();
                    for (int q = 0; q < n3; q++) {
                        int p = s * n3 + q;
                        if (Ab[s][q]) cand[s][q] = resB.tf[s][q];
                        else {
                            double val = Tb[s][q] + alpha * dx[p];
                            if (val < resB.tf[s][q]) val = resB.tf[s][q];
                            cand[s][q] = val;
                        }
                    }
                }
                P28SeasonTSystem.Result rc = sys.evaluate(cand, Ab);
                evalCount[0]++;
                double rnc = reducedNorm(rc.residual, Ab, g);
                if (Double.isFinite(rnc) && rnc < rnorm) {
                    accepted = true;
                    alphaUsed = alpha;
                    Tnext = cand;
                    resNext = rc;
                    rnext = rnc;
                    break;
                }
            }
            if (!accepted) {
                if (verbose)
                    System.out.println(String.format(Locale.ROOT,
                            "P28TNEWTON it=%d line-search failed r=%.6e krylov=%d",
                            newton, rnorm, used));
                break;
            }
            T = Tnext;
            res = resNext;
            rnorm = rnext;
            newton++;
            if (verbose)
                System.out.println(String.format(Locale.ROOT,
                        "P28TNEWTON it=%d accepted alpha=%.4f r=%.6e krylov=%d linRel=%.3e",
                        newton, alphaUsed, rnorm, used, LAST_LIN_REL));
        }
        // 最后再同步一次 active set 与状态（不额外牛顿步）
        if (!freezeMask && !(freezeAfter >= 0 && newton >= freezeAfter)) {
            for (int recon = 0; recon < 20; recon++) {
                int ch = updateActive(A, T, res, g, ztol);
                if (ch == 0) break;
                projectActive(T, res, A, g);
                res = sys.evaluate(T, A);
                evalCount[0]++;
            }
        }
        rnorm = reducedNorm(res.residual, A, g);
        if (rnorm <= tol) converged = true;
        out.T = copyT(T);
        out.active = new boolean[4][n3];
        for (int s = 0; s < 4; s++) out.active[s] = A[s].clone();
        out.newtonIterations = newton;
        out.krylovIterations = krylovTotal;
        out.evaluations = evalCount[0];
        out.residualNorm = rnorm;
        out.converged = converged;
        if (verbose)
            System.out.println(String.format(Locale.ROOT,
                    "P28TNEWTON done newton=%d krylov=%d evals=%d r=%.6e conv=%b active=%s",
                    newton, krylovTotal, evalCount[0], rnorm, converged, activeCount(A, g)));
        return out;
    }

    private static String activeCount(boolean[][] A, OceanGrid g) {
        StringBuilder sb = new StringBuilder();
        for (int s = 0; s < 4; s++) {
            int c = 0;
            for (int j = 1; j < g.ny - 1; j++)
                for (int i = 0; i < g.nx; i++) {
                    if (!g.isWet(i, j)) continue;
                    int wl = Math.min(g.nz, g.wetLayers[g.idx(i, j)]);
                    for (int k = 0; k < wl; k++) {
                        int q = idx(g, i, j, k);
                        if (A[s][q]) c++;
                    }
                }
            if (s > 0) sb.append(",");
            sb.append(c);
        }
        return sb.toString();
    }
}
