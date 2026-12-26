package com.EyeOfHarmonyBuffer.sim.ocean.staticcore;

import java.util.Arrays;

/**
 * Matrix-free Newton-Krylov skeleton for an annual map F(x)=M(x)-x.
 *
 * <p>This class is deliberately not wired into the production solver. It solves a
 * nonlinear algebraic system using Newton outer iterations and a matrix-free
 * BiCGSTAB Krylov inner solve (Jv by finite differences). It introduces no physical
 * constants: all tolerances are numerical solver controls.
 */
public final class SteadyNewtonKrylov {
    private SteadyNewtonKrylov() {}

    /** Annual map: returns M(x). It must not mutate x. */
    /** 线搜索最多回溯次数（数值控制，不是物理参数；通用默认 20）。 */
    public static int MAX_BACKTRACK = 20;
    /** 数值诊断：打印 Newton 步/线搜索过程（默认关）。 */
    public static boolean VERBOSE = Boolean.getBoolean("eoh.newton.verbose");
    /** 内层 Krylov：true 用 GMRES，false 用历史 BiCGSTAB（默认 false，待验证后切换）。 */
    public static boolean USE_GMRES = Boolean.getBoolean("eoh.newton.gmres");
    /** JVP 有限差分相对步长（数值控制；默认 1e-6；可用 -Deoh.newton.fdeps 覆盖）。 */
    public static double FD_EPS_REL = Double.parseDouble(System.getProperty("eoh.newton.fdeps", "1e-6"));
    /** P0-78: print per-iteration GMRES rel / linear residual groups (diagnostic, default off). */
    public static boolean KRYLOV_TRACE = Boolean.getBoolean("eoh.newton.krylovtrace");
    public static boolean PC_DIAG = Boolean.getBoolean("eoh.newton.pcdiag");
    /** LM 阻尼：解 (J_R + lambda I) dx = -F（数值控制；默认 0 = 纯 Newton；-Deoh.newton.lm）。 */
    public static double LM_LAMBDA = Double.parseDouble(System.getProperty("eoh.newton.lm", "0"));
    /** P0-4：线搜索失败/方向不可用时，增大 LM 阻尼并重解（信任域式全局化；-Deoh.newton.lmretry）。 */
    public static boolean LM_RETRY = Boolean.parseBoolean(System.getProperty("eoh.newton.lmretry", "true"));
    public static double LM_UP = Double.parseDouble(System.getProperty("eoh.newton.lmup", "10"));
    public static double LM_DOWN = Double.parseDouble(System.getProperty("eoh.newton.lmdown", "0.2"));
    public static int LM_MAX_RETRY = Integer.getInteger("eoh.newton.lmmaxretry", 8);
    public static double LM_MAX = Double.parseDouble(System.getProperty("eoh.newton.lmmax", "1e6"));

    public interface AnnualMap {
        double[] apply(double[] x);
        /** Directional/FD evaluation used only for the Jacobian-vector product. */
        default double[] jvpApply(double[] x) { return apply(x); }
        /**
         * Feasibility guard（P0-1）：Newton 试探点/扰动点是否仍在物理可行域内。
         * 默认全部可行（不改动既有调用方行为）。
         */
        default boolean feasible(double[] x) { return true; }
        /**
         * Active-set 投影：把方向投影到当前迭代点的可行切锥（如把边界上的分量冻结）。
         * 默认原样返回（不改动既有调用方行为）。
         */
        default double[] projectDirection(double[] x, double[] dx) { return dx; }
        /**
         * 分数步长上界：返回 [0,1]，保证 x + alpha*dx 不越过硬边界。
         * 默认 1.0（不改动既有调用方行为）。
         */
        default double maxStep(double[] x, double[] dx) { return 1.0; }
        /**
         * 试探点投影（P0-4）：把候选状态投影回可行域（默认恒等）。
         * 线搜索先投影再判可行/求残差，使被接受的 x 始终可行；不动点方程不变。
         */
        default double[] projectState(double[] x) { return x; }
        /**
         * 冻结活动集的试探映射（半光滑 Newton）：线搜索候选用它评估（默认等同 apply）。
         * 为 true 时 solve 在每步接受后会用 apply 重算真实残差并重录分支。
         */
        default double[] trialApply(double[] x) { return apply(x); }
        default boolean frozenTrial() { return false; }
        /** P0-70: true-map candidate evaluation for line search (does not clobber Newton frozen state). */
        default double[] lineSearchApply(double[] x) { return apply(x); }
        /** P0-70: commit the accepted line-search candidate's state (e.g. active mask). */
        default void commitAccepted() {}
        /** 右预条件器近似 A^{-1}（default 恒等，不改既有调用方行为）。 */
        default double[] precondition(double[] v) { return v; }
        /** P0-71: lower bounds for x components (null / -Inf = no bound). */
        default double[] lowerBounds(double[] x) { return null; }
        /** P0-73: called at the start of each Newton iteration (lets PC rebuild at current x). */
        default void beginNewton(double[] x) {}
        /** P0-78: diagnostic callback with GMRES actual linear residual (may print groups). */
        default void reportLinearResidual(double[] r, int krylovIter) {}
        /** P0-80: diagnostic callback for preconditioner quality by component group. */
        default void reportPcDiagnostic(double[] v, double[] pv, double[] apv) {}
        /** P0-81: current Newton (x, f) so PC can apply an approximate J_R for refinement. */
        default void onNewtonPoint(double[] x, double[] f) {}
    }

    public static final class Result {
        public final double[] x;
        public final double residual;
        public final int newtonIterations;
        public final int krylovIterations;
        public final boolean converged;
        Result(double[] x, double residual, int newtonIterations, int krylovIterations, boolean converged) {
            this.x = x;
            this.residual = residual;
            this.newtonIterations = newtonIterations;
            this.krylovIterations = krylovIterations;
            this.converged = converged;
        }
    }

    public static Result solve(AnnualMap map, double[] x0, int maxNewton, int maxKrylov, double tol) {
        double[] x = x0.clone();
        double[] lb = map.lowerBounds(x);
        double[] f = residual(map, x);
        double fn = viNorm(f, x, lb);
        int newton = 0;
        int krylovTotal = 0;
        double lambda = LM_LAMBDA;
        int retry = 0;
        if (VERBOSE) System.out.println(String.format(java.util.Locale.ROOT,
                "SNK start n=%d fn=%.3e tol=%.3e maxK=%d lambda=%.3e lmretry=%b",
                x.length, fn, tol, maxKrylov, lambda, LM_RETRY));
        while (newton < maxNewton) {
            if (!Double.isFinite(fn) || fn <= tol) break;
            map.beginNewton(x);
            map.onNewtonPoint(x, f);
            boolean[] active = activeSet(x, f, lb);
            double[] dx = new double[x.length];
            int used = USE_GMRES
                    ? gmres(map, x, f, dx, maxKrylov, 1.0e-3 * fn, lambda, active)
                    : bicgstab(map, x, f, dx, maxKrylov, 1.0e-3 * fn, lambda, active);
            krylovTotal += used;
            if (VERBOSE) System.out.println(String.format(java.util.Locale.ROOT,
                    "SNK newton=%d krylov=%d fn=%.3e |dx|=%.3e lambda=%.3e",
                    newton, used, fn, norm2(dx), lambda));
            boolean ok = finite(dx);
            // P0-1：把 Newton 方向投影到可行切锥，并用分数步长限制不越过硬边界。
            if (ok) {
                if (active != null)
                    for (int q = 0; q < dx.length; q++) if (active[q]) dx[q] = 0.0;
                dx = map.projectDirection(x, dx);
                if (active != null)
                    for (int q = 0; q < dx.length; q++) if (active[q]) dx[q] = 0.0;
                ok = finite(dx);
            }
            double stepMax = ok ? map.maxStep(x, dx) : 1.0;
            if (ok && (!(stepMax > 0.0) || !Double.isFinite(stepMax))) {
                if (VERBOSE) System.out.println("SNK stepMax invalid stepMax=" + stepMax);
                ok = false;
            }
            if (ok && norm2(dx) <= 1.0e-300) {
                if (VERBOSE) System.out.println("SNK zero step -> retry");
                ok = false;
            }
            double step = ok ? Math.min(1.0, stepMax) : 1.0;
            double[] candidate = null;
            double[] fc = null;
            double fcn = Double.POSITIVE_INFINITY;
            if (ok) {
                for (int ls = 0; ls < MAX_BACKTRACK; ls++) {
                    candidate = axpy(x, step, dx);
                    candidate = map.projectState(candidate);
                    clampLower(candidate, lb);
                    if (!map.feasible(candidate)) {
                        if (VERBOSE) System.out.println(String.format(java.util.Locale.ROOT,
                                "SNK  ls=%d step=%.3e infeasible", ls, step));
                        candidate = null;
                        step *= 0.5;
                        continue;
                    }
                    fc = map.frozenTrial() ? residualTrial(map, candidate)
                            : residualLineSearch(map, candidate);
                    fcn = viNorm(fc, candidate, map.lowerBounds(candidate));
                    if (VERBOSE) System.out.println(String.format(java.util.Locale.ROOT,
                            "SNK  ls=%d step=%.3e fcn=%.3e fn=%.3e", ls, step, fcn, fn));
                    if (Double.isFinite(fcn) && fcn < fn) break;
                    step *= 0.5;
                }
                ok = candidate != null && Double.isFinite(fcn) && fcn < fn;
            }
            if (ok) {
                x = candidate;
                map.commitAccepted();
                lb = map.lowerBounds(x);
                if (map.frozenTrial()) {
                    f = residual(map, x);
                    fn = viNorm(f, x, lb);
                    if (VERBOSE) System.out.println(String.format(java.util.Locale.ROOT,
                            "SNK true residual after frozen step fn=%.3e (frozen fcn=%.3e)", fn, fcn));
                } else {
                    f = fc;
                    fn = fcn;
                }
                newton++;
                retry = 0;
                if (lambda > 0.0) {
                    lambda *= LM_DOWN;
                    if (lambda < 1.0e-12) lambda = 0.0;
                }
            } else {
                if (LM_RETRY && retry < LM_MAX_RETRY) {
                    double next = lambda <= 0.0 ? 1.0 : lambda * LM_UP;
                    if (next > LM_MAX) next = LM_MAX;
                    if (next == lambda) break;
                    lambda = next;
                    retry++;
                    if (VERBOSE) System.out.println(String.format(java.util.Locale.ROOT,
                            "SNK retry=%d lambda=%.3e", retry, lambda));
                    continue;
                }
                if (VERBOSE) System.out.println("SNK line search failed");
                break;
            }
        }
        return new Result(x, fn, newton, krylovTotal, fn <= tol);
    }

    /** 右端 b=-f；A=J_R=J_M-I。完整 GMRES（不重启），每个 Krylov 步 1 次 map。 */
    private static int gmres(AnnualMap map, double[] x, double[] f, double[] dx, int maxIter, double tol,
                             double lambda, boolean[] active) {
        int n = x.length;
        double[] b = new double[n];
        double[] m0 = new double[n];
        for (int i = 0; i < n; i++) {
            b[i] = (active != null && active[i]) ? 0.0 : -f[i];
            m0[i] = f[i] + x[i];
        }
        Arrays.fill(dx, 0.0);
        double bn = norm2(b);
        // tol is the ABSOLUTE linear-residual target supplied by solve() (= eta * ||F||).
        // The previous tol*max(1,bn) multiplied by ||F|| a second time and made the
        // linear solve stop immediately whenever ||F|| > 1.
        double target = tol;
        if (bn <= target || maxIter <= 0) return 0;
        int m = Math.min(maxIter, n);
        double[][] V = new double[m + 1][n];
        double[][] H = new double[m + 1][m];
        double[] g = new double[m + 1];
        double[] cs = new double[m];
        double[] sn = new double[m];
        for (int i = 0; i < n; i++) V[0][i] = b[i] / bn;
        g[0] = bn;
        int k = 0;
        for (int j = 0; j < m; j++) {
            double[] w = new double[n];
            double[] pv = map.precondition(V[j]);
            jvp(map, x, pv, m0, w, active);
            if (PC_DIAG && j == 0) {
                double q2 = 0.0, v2 = 0.0;
                double[] apv = new double[n];
                for (int q = 0; q < n; q++) {
                    double av = w[q] + lambda * pv[q];
                    apv[q] = av;
                    q2 += (av - V[0][q]) * (av - V[0][q]);
                    v2 += V[0][q] * V[0][q];
                }
                System.out.println(String.format(java.util.Locale.ROOT,
                        "SNK  pcdiag |A*P*v-v|/|v|=%.3e", Math.sqrt(q2 / Math.max(1e-300, v2))));
                map.reportPcDiagnostic(V[0], pv, apv);
            }
            if (lambda != 0.0) {
                for (int q = 0; q < n; q++)
                    if (active == null || !active[q]) w[q] += lambda * pv[q];
            }
            // P0-3：两次 Modified Gram-Schmidt（reorthogonalization），减少 V 失去正交性导致的 GMRES 停滞。
            for (int pass = 0; pass < 2; pass++) {
                for (int i = 0; i < j; i++) {
                    double h = dot(w, V[i]);
                    H[i][j] += h;
                    for (int q = 0; q < n; q++) w[q] -= h * V[i][q];
                }
            }
            H[j + 1][j] = norm2(w);
            double normW = H[j + 1][j];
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
            // P0-3：零列（a=bb=0）表示该 Krylov 方向对算子无贡献；不得把 g[j+1] 误当 0 而假收敛。
            if (rr <= 0.0) break;
            if (rr > 0.0) { cs[j] = a / rr; sn[j] = bb / rr; } else { cs[j] = 1.0; sn[j] = 0.0; }
            H[j][j] = cs[j] * a + sn[j] * bb;
            H[j + 1][j] = -sn[j] * a + cs[j] * bb;
            double g0 = g[j], g1 = g[j + 1];
            g[j] = cs[j] * g0 + sn[j] * g1;
            g[j + 1] = -sn[j] * g0 + cs[j] * g1;
            k = j + 1;
            if (KRYLOV_TRACE)
                System.out.println(String.format(java.util.Locale.ROOT,
                        "SNK  gmres k=%d rel=%.3e", k,
                        Math.abs(g[j + 1]) / Math.max(1.0, bn)));
            if (Math.abs(g[j + 1]) <= target) break;
            if (normW <= 0.0) break; // 注意：Givens 后 H[j+1][j] 已被旋成 0，必须用旋转前的 Arnoldi 范数
        }
        double[] y = new double[k];
        for (int r = k - 1; r >= 0; r--) {
            double s = g[r];
            for (int c = r + 1; c < k; c++) s -= H[r][c] * y[c];
            y[r] = Math.abs(H[r][r]) > 0.0 ? s / H[r][r] : 0.0;
        }
        for (int j = 0; j < k; j++)
            for (int i = 0; i < n; i++) dx[i] += y[j] * V[j][i];
        double[] pdx = map.precondition(dx);
        if (pdx != dx) System.arraycopy(pdx, 0, dx, 0, n);
        if (active != null)
            for (int q = 0; q < n; q++) if (active[q]) dx[q] = 0.0;
        if (VERBOSE || KRYLOV_TRACE) {
            double[] adx = new double[n];
            jvp(map, x, pdx, m0, adx, active);
            double[] rr = new double[n];
            double rn2 = 0.0;
            for (int q = 0; q < n; q++) {
                double aq = adx[q] + ((active != null && active[q]) ? 0.0 : lambda * pdx[q]);
                rr[q] = (active != null && active[q]) ? 0.0 : (b[q] - aq);
                rn2 += rr[q] * rr[q];
            }
            System.out.println(String.format(java.util.Locale.ROOT,
                    "SNK  gmres actualRel=%.3e", Math.sqrt(rn2) / Math.max(1.0, bn)));
            map.reportLinearResidual(rr, k);
        }
        double res2 = g[k] * g[k];
        for (int r = 0; r < k; r++) {
            double s = g[r];
            for (int c = r; c < k; c++) s -= H[r][c] * y[c];
            res2 += s * s;
        }
        if (VERBOSE) System.out.println(String.format(java.util.Locale.ROOT,
                "SNK  gmres used=%d rel=%.3e target=%.3e", k, Math.sqrt(Math.max(0.0, res2)) / Math.max(1.0, bn), target));
        return k;
    }

    /** Solve J dx = -f by matrix-free BiCGSTAB. */
    private static int bicgstab(AnnualMap map, double[] x, double[] f, double[] dx, int maxIter, double tol,
                                double lambda, boolean[] active) {
        int n = x.length;
        double[] b = new double[n];
        double[] m0 = new double[n];
        for (int i = 0; i < n; i++) {
            b[i] = (active != null && active[i]) ? 0.0 : -f[i];
            m0[i] = f[i] + x[i]; // M(x) = R(x) + x，用于组装 J_R = J_M - I
        }
        double[] r = b.clone();
        double[] rhat = b.clone();
        double[] p = new double[n];
        double[] v = new double[n];
        double[] s = new double[n];
        double[] t = new double[n];
        double[] jv = new double[n];
        double rho = 1.0, alpha = 1.0, omega = 1.0;
        double[] pv = new double[n];
        double[] sv = new double[n];
        Arrays.fill(p, 0.0);
        Arrays.fill(v, 0.0);
        Arrays.fill(dx, 0.0);
        double bn = norm2(b);
        // See gmres: tol is an absolute linear-residual target (eta * ||F||).
        double target = tol;
        int used = 0;
        double finalRel = 1.0;
        for (int k = 0; k < maxIter; k++) {
            used = k + 1;
            double rhoNew = dot(rhat, r);
            if (Math.abs(rhoNew) < 1e-300) break;
            double beta = (rhoNew / rho) * (alpha / omega);
            for (int i = 0; i < n; i++) p[i] = r[i] + beta * (p[i] - omega * v[i]);
            jvp(map, x, p, m0, jv, active);
            if (lambda != 0.0) {
                for (int i = 0; i < n; i++)
                    if (active == null || !active[i]) jv[i] += lambda * p[i];
            }
            double denom = dot(rhat, jv);
            if (Math.abs(denom) < 1e-300) break;
            alpha = rhoNew / denom;
            for (int i = 0; i < n; i++) s[i] = r[i] - alpha * jv[i];
            finalRel = norm2(s) / Math.max(1.0, bn);
            if (norm2(s) <= target) {
                for (int i = 0; i < n; i++) dx[i] += alpha * p[i];
                break;
            }
            jvp(map, x, s, m0, jv, active);
            if (lambda != 0.0) {
                for (int i = 0; i < n; i++)
                    if (active == null || !active[i]) jv[i] += lambda * s[i];
            }
            double tt = dot(jv, jv);
            if (tt < 1e-300) break;
            omega = dot(jv, s) / tt;
            for (int i = 0; i < n; i++) dx[i] += alpha * p[i] + omega * s[i];
            for (int i = 0; i < n; i++) r[i] = s[i] - omega * jv[i];
            finalRel = norm2(r) / Math.max(1.0, bn);
            if (norm2(r) <= target) break;
            rho = rhoNew;
        }
        if (VERBOSE) System.out.println(String.format(java.util.Locale.ROOT,
                "SNK  lin used=%d rel=%.3e target=%.3e", used, finalRel, target));
        return used;
    }

    private static void jvp(AnnualMap map, double[] x, double[] v, double[] mapX, double[] out,
                            boolean[] active) {
        // ★ 2026-12-08（T3 前置）：步长必须由 **v 的大小**定，而不是由 ‖x‖ 定。
        // 旧式 eps = 1e-6·max(1,‖x‖) 直接乘 v ⟹ 扰动大小 = eps·‖v‖，
        // 在 30 万维上 ‖x‖≈1.5e5、‖v‖ 同量级时扰动可达 1e1，FD 早已非线性。
        // 现在：把扰动总量固定为 1e-6 × x 的 RMS（每个分量 ~0.3 mK / 3e-4 psu）。
        //
        // ★ 2026-12-15：原来的 mapX 传参是 R(x)=M(x)-x，导致
        // out=(M(x+εv)-R(x))/ε = J_M v + x/ε，线性算子被 x/ε 击穿。
        // 现在传 M(x)，并显式减去 v（J_R = J_M - I）。
        int n = x.length;
        // P0-1：对扰动方向做 active-set 投影（边界分量冻结），避免 FD 扰动进入非法态。
        double[] vp = map.projectDirection(x, v);
        if (active != null)
            for (int i = 0; i < n; i++) if (active[i]) vp[i] = 0.0;
        double vn = norm2(vp);
        if (!(vn > 0.0) || !Double.isFinite(vn)) { Arrays.fill(out, 0.0); return; }
        double xrms = norm2(x) / Math.sqrt(n);
        double eps = FD_EPS_REL * Math.max(1.0, xrms) / vn;
        double[] xp = new double[x.length];
        double[] fp = null;
        // 若投影后扰动点仍不可行（阈值/非线性约束），缩小 eps 再试；仍不行则输出 0 方向。
        for (int attempt = 0; attempt < 20; attempt++) {
            for (int i = 0; i < x.length; i++) xp[i] = x[i] + eps * vp[i];
            if (map.feasible(xp)) {
                fp = map.jvpApply(xp);
                if (finite(fp)) break;
                fp = null;
            }
            eps *= 0.5;
        }
        if (fp == null) {
            if (VERBOSE) System.out.println("SNK  jvp infeasible -> zero direction");
            Arrays.fill(out, 0.0);
            return;
        }
        for (int i = 0; i < x.length; i++)
            out[i] = (active != null && active[i]) ? 0.0 : (fp[i] - mapX[i]) / eps - vp[i];
    }

    private static double[] residual(AnnualMap map, double[] x) {
        double[] m = map.apply(x);
        double[] f = new double[x.length];
        for (int i = 0; i < x.length; i++) f[i] = m[i] - x[i];
        return f;
    }

    private static double[] residualTrial(AnnualMap map, double[] x) {
        double[] m = map.trialApply(x);
        double[] f = new double[x.length];
        for (int i = 0; i < x.length; i++) f[i] = m[i] - x[i];
        return f;
    }

    private static double[] residualLineSearch(AnnualMap map, double[] x) {
        double[] m = map.lineSearchApply(x);
        double[] f = new double[x.length];
        for (int i = 0; i < x.length; i++) f[i] = m[i] - x[i];
        return f;
    }

    private static double[] axpy(double[] x, double a, double[] y) {
        double[] z = new double[x.length];
        for (int i = 0; i < x.length; i++) z[i] = x[i] + a * y[i];
        return z;
    }

    private static double dot(double[] a, double[] b) {
        double s = 0.0;
        for (int i = 0; i < a.length; i++) s += a[i] * b[i];
        return s;
    }

    private static double norm2(double[] a) {
        double s = 0.0;
        for (double v : a) s += v * v;
        return Math.sqrt(s);
    }

    private static boolean[] activeSet(double[] x, double[] f, double[] lb) {
        if (lb == null) return null;
        boolean[] a = new boolean[x.length];
        for (int i = 0; i < x.length; i++)
            if (Double.isFinite(lb[i]) && x[i] <= lb[i] + 1.0e-8 && f[i] > 0.0) a[i] = true;
        return a;
    }

    /** PETSc-VI inactive residual norm: active components (x at lb and F>0) are excluded. */
    private static double viNorm(double[] f, double[] x, double[] lb) {
        if (lb == null) return norm2(f);
        double s = 0.0;
        for (int i = 0; i < f.length; i++) {
            if (Double.isFinite(lb[i]) && x[i] <= lb[i] + 1.0e-8 && f[i] > 0.0) continue;
            s += f[i] * f[i];
        }
        return Math.sqrt(s);
    }

    private static void clampLower(double[] x, double[] lb) {
        if (lb == null) return;
        for (int i = 0; i < x.length; i++)
            if (Double.isFinite(lb[i]) && x[i] < lb[i]) x[i] = lb[i];
    }

    private static boolean finite(double[] a) {
        for (double v : a) if (!Double.isFinite(v)) return false;
        return true;
    }
}
