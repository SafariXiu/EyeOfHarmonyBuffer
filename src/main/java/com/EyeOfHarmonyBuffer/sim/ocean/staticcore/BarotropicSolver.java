package com.EyeOfHarmonyBuffer.sim.ocean.staticcore;

import com.EyeOfHarmonyBuffer.sim.ocean.SeaSurfaceForcing;
import com.EyeOfHarmonyBuffer.sim.world.WorldContract;

/**
 * F5 最小正压风生环流 solver（J1 起步）。
 *
 * <p>curl(tau)/(rho0 H) = r Laplacian(psi) + beta dpsi/dx; u=-dpsi/dy, v=dpsi/dx.
 * x 周期、y 墙、LandV3 mask；psi=0 于陆地/墙。
 * rho0=1027.8 kg/m3（Stocker 1992 / ClimberOcean）；H=sum(dz)。
 */
public final class BarotropicSolver {

    public static final double RHO0 = 1027.8;
    /** 底摩擦 r=1/adrag，adrag=4 days（MITgcm ocn_par.nml 参考值）。 */
    public static final double R_FRICTION = 1.0 / (4.0 * 86400.0);
    /**
     * ★ 2026-12-08（诊断/性能臂）：SOR 松弛因子。默认 0.2 = 历史值（逐位不变）。
     * <p>0.2 是**欠松弛**，比 Gauss-Seidel(1.0) 慢约 5 倍；实测 allWet 的 72x72 网格
     * 在 50000 次上限处仍未收敛（残差 1.5e-2），而生产窗口 21142 次收敛到 9e-13。
     * <p>可用 -Deoh.sorOmega=1.0 做 A/B；两种设置的**不动点相同**，只在收敛速度上不同。
     */
    public static double SOR_OMEGA = Double.parseDouble(System.getProperty("eoh.sorOmega", "0.2"));

    /**
     * ★ 2026-12-07（用户裁决：极点是线、X 无限无周期）：**本开关已删除**（A3-④：物理只有一条路）。
     *
     * <p>历史：2026-11-10 为了躲开极点行 `dxc = dx·cosφ ≈ 0.044·dx` 把正压 Laplacian 放大 ~500×
     * 导致的 NaN，加了 `USE_COS_METRIC`。**这个奇点本身就是"把极点当成点"的产物**——
     * 极点按线处理后 `OceanGrid.cosLat()` 恒为 1（均匀度量），奇点与开关一起消失。
     * <p>现在的度量一律走 {@link OceanGrid#cosLat(int)}（几何的唯一入口）。
     */
    @Deprecated public static final boolean USE_COS_METRIC = false;   // 只读常量，勿引用（tombstone）

    /**
     * ★ 2026-11-05（A1 的 3D 判据）：最近一次 update 的风应力旋度快照 [N/m^3]（nx*ny，干格 0）。
     *
     * <p>为什么要暴露它：旧门 `GATE_A1_SIGN` 比的是「模型纬向平均风应力旋度 vs 地球观测锚」，
     * 那是地球锚，3D 场换了之后必然漂移。3D 场自洽的判据应该是**模型自己的**
     * 「风旋度 ⟶ 正压流函数」这条链（符号 + 接线都在里面）。
     */
    public static double[] LAST_CURL;
    /** Relative infinity norm of the equation residual; 0 selects the default 1e-12. */
    public static double BARO_RTOL = 0.0;

    /** 诊断：每 2000 次扫描打印一次残差，用来看「收敛慢」还是「卡死」。默认关。 */
    public static boolean BARO_TRACE = Boolean.getBoolean("eoh.baroTrace");

    public static int LAST_ITERS = -1;
    public static double LAST_RESID = Double.NaN;
    /** ★ 2026-12-08（B4-a 只测量，零物理改动）：本 JVM 内正压求解**被调用次数**。 */
    public static int CALLS = 0;
    /** 每次调用的迭代数（最近 64 次，供诊断看分布）。 */
    public static final java.util.ArrayDeque<Integer> ITER_HIST = new java.util.ArrayDeque<>();

    private BarotropicSolver() {}

    /** +j 方向是否指北（球面 +j 指南 ⟹ -1；笛卡尔按 lat 随 z 变化）。 */
    static double northSign(OceanGrid g, int j) {
        int jp = Math.min(g.ny - 1, j + 1);
        int jm = Math.max(0, j - 1);
        double d = g.latAt(jp) - g.latAt(jm);
        return d >= 0.0 ? 1.0 : -1.0;
    }

    public static final class Result {
        public final OceanState state;
        public final int iterations;
        public final double residual;
        Result(OceanState state, int iterations, double residual) {
            this.state = state; this.iterations = iterations; this.residual = residual;
        }
    }

    /** 冷启动版本：新建状态。 */
    public static Result solve(OceanGrid g, SeaSurfaceForcing f, double theta) {
        return update(g, new OceanState(g), f, theta);
    }

    /**
     * ★ 2026-11-02（季节循环）：在【已有状态】上重算风生 psi 与 u/v，**保留 T/S**。
     * 供 4 季/12 月循环使用：每月换一次风场，但不重置海洋的记忆。
     */
    public static Result update(OceanGrid g, OceanState st, SeaSurfaceForcing f, double theta) {
        return update(g, st, f, theta, null);
    }

    /**
     * ★ 2026-11-04（阶段 2c）：带父状态的更新。
     * <p>openY patch 的 ghost 行（j=0 / ny-1）是湿的：psi 取父值（Dirichlet），等于
     * 规定穿过该边界的水体输运；u/v 直接取父（不参与 psi 差分，避免越界）。
     */
    public static Result update(OceanGrid g, OceanState st, SeaSurfaceForcing f, double theta,
                                OceanParent parent) {
        int nx = g.nx, ny = g.ny;
        int n2 = nx * ny;
        boolean openX = OceanSponge.OPEN_X && parent != null;
        double dx = g.dx, dy = g.dy;
        double h = 0.0;
        for (double v : g.dz) h += v;

        double[] rhs = new double[n2];
        double[] curlSnap = new double[n2];
        for (int j = 0; j < ny; j++) {
            // ★ 2026-11-09（阶段 4 / B6+B7）：
            //   B7：windStressZ 是 world +z，只有北支指北；正压解算要的是地理 τ_y，
            //       乘 northSign（球面 +j 指南 ⟹ -1）。旧式漏乘，NH 的 τ_y 项多 +2∂τ_N/∂x。
            //   B6：球面 zonal 度规 dxc = dx·cosφ，旧式按平面 dx。
            double nsJ = northSign(g, j);
            double dxc = g.dx * g.cosLat(j);   // 2026-12-07: 几何唯一入口（PLANE ⟹ 1）
            for (int i = openX ? 1 : 0; i < (openX ? nx - 1 : nx); i++) {
                if (!g.isWet(i, j)) continue;
                int iE = openX ? Math.min(nx - 1, i + 1) : (i + 1) % nx;
                int iW = openX ? Math.max(0, i - 1) : (i - 1 + nx) % nx;
                int xiI = (int) Math.round(g.xOf(i));
                int zjI = (int) Math.round(g.zOf(j));
                int zN = (int) Math.round(g.zOf(j + 1));
                int zS = (int) Math.round(g.zOf(j - 1));
                int xE = (int) Math.round(g.xOf(iE));
                int xW = (int) Math.round(g.xOf(iW));
                // curl_z(tau) = d(tau_y)/dx - d(tau_x)/dy，tau_y = northSign·tau_z
                double tzE = nsJ * f.windStressZ(xE, zjI, theta);
                double tzW = nsJ * f.windStressZ(xW, zjI, theta);
                double txN = f.windStressX(xiI, zN, theta);
                double txS = f.windStressX(xiI, zS, theta);
                double curl = (tzE - tzW) / (2.0 * dxc) - (txN - txS) / (2.0 * dy);
                curlSnap[j * nx + i] = curl;
                rhs[j * nx + i] = curl / (RHO0 * h);
            }
        }

        double[] psi = new double[n2];
        // 2c：ghost 行的 psi = 父值（穿过边界的输运）
        if (parent != null) {
            for (int j : new int[]{0, ny - 1}) {
                for (int i = 0; i < nx; i++) {
                    if (!g.isWet(i, j)) continue;
                    double p = parent.psi(g.xOf(i), g.zOf(j));
                    if (Double.isFinite(p)) psi[j * nx + i] = p;
                }
            }
            if (openX) {
                for (int j = 0; j < ny; j++) {
                    for (int i : new int[]{0, nx - 1}) {
                        if (!g.isWet(i, j)) continue;
                        double p = parent.psi(g.xOf(i), g.zOf(j));
                        if (Double.isFinite(p)) psi[j * nx + i] = p;
                    }
                }
            }
        }
        LAST_RESID = Double.NaN;
        if (!(dx>0 && dy>0 && h>0 && SOR_OMEGA>0) || !Double.isFinite(dx+dy+h+SOR_OMEGA))
            throw new IllegalArgumentException("invalid barotropic grid or relaxation");
        for (double v : rhs) if (!Double.isFinite(v)) throw new ArithmeticException("non-finite wind curl");
        Operator op = new Operator(g,openX);
        double[] boundary = psi.clone(), b = new double[n2];
        // Solve for a correction with homogeneous boundary values. A = -r Laplacian - beta Dx.
        op.apply(boundary,b);
        double scale=0;
        for (int q=0;q<n2;q++) {
            b[q]=op.free[q] ? -rhs[q]-b[q] : 0;
            scale=Math.max(scale,Math.abs(b[q]));
        }
        if (!Double.isFinite(scale)) throw new ArithmeticException("invalid barotropic RHS");
        double[] correction=new double[n2], work=new double[n2];
        final double tol=BARO_RTOL>0 ? BARO_RTOL : 1e-12;
        if (!Double.isFinite(BARO_RTOL) || BARO_RTOL<0 || tol>=1) throw new IllegalArgumentException("invalid BARO_RTOL");
        int iter=0;
        double residual=scale==0 ? 0 : 1;
        boolean force=Boolean.getBoolean("eoh.baroTestFallback");
        if (scale>0 && !force) {
            sweep: for (;iter<50000 && residual>tol;iter++) {
                for (int q=nx;q<n2-nx;q++) if (op.free[q]) {
                    double next=correction[q]+SOR_OMEGA*(b[q]-op.row(correction,q))/op.diag[q/nx];
                    if (!Double.isFinite(next)) break sweep;
                    correction[q]=next;
                }
                if (iter%16==0 || iter==49999) {
                    residual=op.relative(correction,b,work,scale);
                    if (BARO_TRACE && iter%2000==0) System.out.println("BARO_TRACE iter="+iter+" rel="+residual);
                    if (!Double.isFinite(residual) || residual>1.0/Math.sqrt(Math.ulp(1.0))) break;
                }
            }
        }
        if (residual>tol || !Double.isFinite(residual)) {
            java.util.Arrays.fill(correction,0);
            int used=bicgstabBaro(op,b,correction,20000,tol);
            residual=op.relative(correction,b,work,scale);
            // Recursive Krylov residuals can drift. Solve A*delta=b-A*x using the
            // remaining original iteration budget; accept only the true equation defect.
            if (residual > tol && Double.isFinite(residual) && used < 20000) {
                double[] defect = new double[n2], delta = new double[n2];
                while (residual > tol && used < 20000) {
                    for (int q=0; q<n2; q++) defect[q] = b[q] - work[q];
                    java.util.Arrays.fill(delta, 0);
                    int extra = bicgstabBaro(op, defect, delta, 20000 - used, tol);
                    if (extra == 0) break;
                    used += extra;
                    for (int q=0; q<n2; q++) correction[q] += delta[q];
                    double previous = residual;
                    residual = op.relative(correction, b, work, scale);
                    if (!(residual < previous)) break;
                }
            }
            if (BARO_TRACE) System.out.println("BARO_FALLBACK it="+used+" rel="+residual);
            iter+=used;
        }
        if (!Double.isFinite(residual) || residual>tol) throw new IllegalStateException(
                "barotropic solve failed: it="+iter+" relative equation defect="+residual);
        for (int q=0;q<n2;q++) psi[q]=boundary[q]+correction[q];
        if (g.zSeam) {
            System.arraycopy(psi,(ny-2)*nx,psi,0,nx);
            System.arraycopy(psi,nx,psi,(ny-1)*nx,nx);
        }

        st.psi = psi;
        LAST_CURL = curlSnap;   // ★ 2026-11-05：供 A1 的 3D 判据读（符号自洽：风旋度 ⟶ 正压 ψ）
        for (int j = 0; j < ny; j++) {
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                if (j == 0 || j == ny - 1) {
                    if (g.zSeam) continue;      // 守卫行：循环后整体拷贝（见下）
                    // ★ 2c：ghost 行直接用父的 u/v（psi 差分在边界会越界）
                    double x = g.xOf(i), z = g.zOf(j);
                    for (int k = 0; k < g.nz; k++) {
                        int q = st.idx(i, j, k);
                        double pu = parent == null ? Double.NaN : parent.uMs(x, z, k);
                        double pv = parent == null ? Double.NaN : parent.vMs(x, z, k);
                        st.u[q] = Double.isFinite(pu) ? pu : 0.0;
                        st.v[q] = Double.isFinite(pv) ? pv : 0.0;
                    }
                    continue;
                }
                if (openX && (i == 0 || i == nx - 1)) {
                    double x = g.xOf(i), z = g.zOf(j);
                    for (int k = 0; k < g.nz; k++) {
                        int q = st.idx(i, j, k);
                        double pu = parent.uMs(x, z, k);
                        double pv = parent.vMs(x, z, k);
                        st.u[q] = Double.isFinite(pu) ? pu : 0.0;
                        st.v[q] = Double.isFinite(pv) ? pv : 0.0;
                    }
                    continue;
                }
                double dxc = g.dx * g.cosLat(j);   // 2026-12-07: 几何唯一入口（PLANE ⟹ 1）
                double pc = psi[j * nx + i];
                double pE = g.isWet(i + 1, j) ? psi[j * nx + (i + 1) % nx] : -pc;
                double pW = g.isWet(i - 1, j) ? psi[j * nx + (i - 1 + nx) % nx] : -pc;
                double pN = g.isWet(i, j + 1) ? psi[(j + 1) * nx + i] : -pc;
                double pS = g.isWet(i, j - 1) ? psi[(j - 1) * nx + i] : -pc;
                double u = -(pN - pS) / (2.0 * dy);
                double v = (pE - pW) / (2.0 * dxc);
                for (int k = 0; k < g.nz; k++) {
                    int q = st.idx(i, j, k);
                    st.u[q] = u; st.v[q] = v;
                }
            }
        }
        if (g.zSeam) {
            // 守卫行 = 接缝另一侧的真实值（周期），不是"极点速度 0"。
            for (int i = 0; i < nx; i++) {
                for (int k = 0; k < g.nz; k++) {
                    st.u[st.idx(i, 0, k)] = st.u[st.idx(i, ny - 2, k)];
                    st.v[st.idx(i, 0, k)] = st.v[st.idx(i, ny - 2, k)];
                    st.w[st.idx(i, 0, k)] = st.w[st.idx(i, ny - 2, k)];
                    st.u[st.idx(i, ny - 1, k)] = st.u[st.idx(i, 1, k)];
                    st.v[st.idx(i, ny - 1, k)] = st.v[st.idx(i, 1, k)];
                    st.w[st.idx(i, ny - 1, k)] = st.w[st.idx(i, 1, k)];
                }
            }
        }
        for (int q=0;q<st.u.length;q++)
            if (!Double.isFinite(st.u[q]) || !Double.isFinite(st.v[q]))
                throw new ArithmeticException("non-finite barotropic velocity q="+q);
        LAST_ITERS = iter;
        LAST_RESID = residual;
        if (BARO_TRACE) {
            int badPsi=0, badUV=0;
            for (double p : st.psi) if (!Double.isFinite(p)) badPsi++;
            for (int q=0; q<st.u.length; q++)
                if (!Double.isFinite(st.u[q]) || !Double.isFinite(st.v[q])) badUV++;
            System.out.println("BARO_EXIT iter="+iter+" residual="+residual
                    +" badPsi="+badPsi+" badUV="+badUV);
        }
        CALLS++;
        ITER_HIST.addLast(iter);
        while (ITER_HIST.size() > 64) ITER_HIST.removeFirst();
        if (com.EyeOfHarmonyBuffer.sim.ocean.staticcore.AdvectionDiffusionSolver.STIFF_DIAG) {
            System.out.println("BARO ny=" + g.ny + " zSeam=" + g.zSeam + " iters=" + iter + " resid=" + residual
                    + " call=" + CALLS);
            System.out.flush();
        }
        return new Result(st, iter, residual);
    }

    /** Common stencil for relaxation, Krylov and residual. Dry faces use odd reflection. */
    private static final class Operator {
        final OceanGrid grid;
        final int nx,ny;
        final boolean[] free;
        final double[] ax, beta, diag;
        final double ay;
        Operator(OceanGrid g,boolean openX) {
            grid=g; nx=g.nx; ny=g.ny; free=new boolean[nx*ny];
            ax=new double[ny]; beta=new double[ny]; diag=new double[ny];
            ay=R_FRICTION/(g.dy*g.dy);
            for (int j=1;j<ny-1;j++) {
                double dx=g.dx*g.cosLat(j);
                ax[j]=R_FRICTION/(dx*dx);
                beta[j]=WorldContract.betaForLatitude(g.latAt(j))/(2*dx);
                diag[j]=2*(ax[j]+ay);
                for (int i=0;i<nx;i++) free[j*nx+i]=g.isWet(i,j) && (!openX || (i>0 && i<nx-1));
            }
        }
        double row(double[] x,int q) {
            int j=q/nx, i=q%nx;
            int iw=grid.westOf(i), ie=grid.eastOf(i);
            int js=grid.zSeam && j==1 ? ny-2 : j-1;
            int jn=grid.zSeam && j==ny-2 ? 1 : j+1;
            double c=x[q];
            double w=grid.isWet(iw,j)?x[j*nx+iw]:-c, e=grid.isWet(ie,j)?x[j*nx+ie]:-c;
            double s=grid.isWet(i,js)?x[js*nx+i]:-c, n=grid.isWet(i,jn)?x[jn*nx+i]:-c;
            return ax[j]*((c-w)+(c-e))+ay*((c-s)+(c-n))-beta[j]*(e-w);
        }
        void apply(double[] x,double[] y) {
            for (int q=0;q<x.length;q++) y[q]=free[q]?row(x,q):0;
        }
        double relative(double[] x,double[] b,double[] work,double scale) {
            apply(x,work);
            double max=0;
            for (int q=0;q<b.length;q++) max=Math.max(max,Math.abs(b[q]-work[q]));
            return max/scale;
        }
    }

    private static int bicgstabBaro(Operator op,double[] b,double[] x,int maxIter,double tol) {
        int n=x.length;
        double bn=0;
        for (double v:b) bn+=v*v;
        bn=Math.sqrt(bn);
        double[] r=b.clone(), rh=b.clone();
        double[] pv=new double[n], vv=new double[n], sv=new double[n], tv=new double[n];
        double rho=1, alpha=1, omega=1;
        int it=0;
        for (;it<maxIter;it++) {
            double rhoNew = 0.0;
            for (int i = 0; i < n; i++) rhoNew += rh[i] * r[i];
            if (Math.abs(rhoNew) < 1.0e-300) break;
            double bet = (rhoNew / rho) * (alpha / omega);
            for (int i = 0; i < n; i++) pv[i] = r[i] + bet * (pv[i] - omega * vv[i]);
            op.apply(pv, vv);
            double den = 0.0;
            for (int i = 0; i < n; i++) den += rh[i] * vv[i];
            if (Math.abs(den) < 1.0e-300) break;
            alpha = rhoNew / den;
            double sn = 0.0;
            for (int i = 0; i < n; i++) { sv[i] = r[i] - alpha * vv[i]; sn += sv[i] * sv[i]; }
            if (Math.sqrt(sn) < tol*bn/Math.sqrt(n)) {
                for (int i = 0; i < n; i++) x[i] += alpha * pv[i];
                return it+1;
            }
            op.apply(sv, tv);
            double tt = 0.0, ts = 0.0;
            for (int i = 0; i < n; i++) { tt += tv[i] * tv[i]; ts += tv[i] * sv[i]; }
            if (tt == 0.0) break;
            omega = ts / tt;
            for (int i = 0; i < n; i++) { x[i] += alpha * pv[i] + omega * sv[i]; r[i] = sv[i] - omega * tv[i]; }
            rho = rhoNew;
            double rn = 0.0;
            for (int i = 0; i < n; i++) rn += r[i] * r[i];
            if (!Double.isFinite(rn)) break;
            if (Math.sqrt(rn) < tol*bn/Math.sqrt(n)) return it+1;
        }
        return it;
    }
}
