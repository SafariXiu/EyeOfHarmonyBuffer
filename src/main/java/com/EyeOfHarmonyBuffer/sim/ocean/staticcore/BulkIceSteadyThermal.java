package com.EyeOfHarmonyBuffer.sim.ocean.staticcore;

import java.util.function.DoubleUnaryOperator;

/**
 * N 层冰 + 1 层雪的无时间项局部稳态热传导 + 表面相变活动集求解器（PDAS/互补）。
 *
 * <p>方程：各层稳态热流残差 = 0（{@link BulkIceThermal#conductionResidualN}），
 * 表面满足互补条件
 *   T_sf ≤ T_melt，q = F_atm(T_sf) + G_top·(T_top − T_sf) ≥ 0，
 *   (T_melt − T_sf)·q = 0。
 * 活动集：先求未融化支（T_sf 未知、q=0）；若 T_sf > T_melt 则改用融化支
 * （T_sf=T_melt 固定），此时 q 即可用于相变融化的表面融热。
 * 不含时间储存项，不使用焓法平滑相变约束；表面融化温度由调用方给出（雪/淡水冰 0°C，
 * 含盐海冰由其 bulk 盐度液相线给出）。
 */
public final class BulkIceSteadyThermal {

    private BulkIceSteadyThermal() {}

    public static final class Result {
        public final double[] tIceK;
        public final double tSnowK;
        public final double tSfK;
        public final double qMeltWm2;
        public final boolean melting;
        public final boolean converged;
        public final double residualNorm;
        Result(double[] tIceK, double tSnowK, double tSfK, double qMeltWm2,
               boolean melting, boolean converged, double residualNorm) {
            this.tIceK = tIceK;
            this.tSnowK = tSnowK;
            this.tSfK = tSfK;
            this.qMeltWm2 = qMeltWm2;
            this.melting = melting;
            this.converged = converged;
            this.residualNorm = residualNorm;
        }
    }

    private interface Residual {
        double[] eval(double[] x);
    }

    /** 固定表面温度（Dirichlet）的稳态导热解（用于融化活动集或表面融水层 0°C 边界）。 */
    public static final class ConductionResult {
        public final double[] tIceK;
        public final double tSnowK;
        public final boolean converged;
        public final double residualNorm;
        ConductionResult(double[] tIceK, double tSnowK, boolean converged, double residualNorm) {
            this.tIceK = tIceK;
            this.tSnowK = tSnowK;
            this.converged = converged;
            this.residualNorm = residualNorm;
        }
    }

    public static ConductionResult solveFixedSurfaceTemperature(
            double[] hIceM, double[] guessIceK, double hSnowM, double guessSnowK,
            double tfK, double tSfK, int maxIter, double tol) {
        int n = hIceM.length;
        if (n < 1) throw new IllegalArgumentException("nIceLayers");
        if (guessIceK == null || guessIceK.length < n)
            throw new IllegalArgumentException("args");
        boolean hasSnow = hSnowM > 1.0e-12;
        double[] hIce = new double[n];
        for (int k = 0; k < n; k++) hIce[k] = Math.max(1.0e-6, hIceM[k]);
        int nLayer = n + (hasSnow ? 1 : 0);
        // 固定上下边界的导热是线性稳态方程：直接组装线性系统求解，避免极薄雪层
        // （热导极大）时有限差分 Jacobian 病态导致 Newton 失败。
        double hs = hasSnow ? Math.max(0.0, hSnowM) : 0.0;
        double gTopSnow = hasSnow ? 2.0 * OceanConstants.K_SNOW / Math.max(1.0e-30, hs) : Double.NaN;
        double gSI = hasSnow ? 1.0 / (hs / (2.0 * OceanConstants.K_SNOW)
                + hIce[0] / (2.0 * OceanConstants.K_ICE)) : Double.NaN;
        double gBase = 2.0 * OceanConstants.K_ICE / hIce[n - 1];
        double[][] A = new double[nLayer][nLayer];
        double[] b = new double[nLayer];
        for (int k = 0; k < n; k++) {
            double diag = 0.0;
            if (k == 0) {
                if (hasSnow) {
                    A[0][n] += gSI;
                    diag -= gSI;
                } else {
                    double gSurf = 2.0 * OceanConstants.K_ICE / hIce[0];
                    diag -= gSurf;
                    b[0] -= gSurf * tSfK;
                }
            } else {
                double g = 2.0 * OceanConstants.K_ICE / (hIce[k - 1] + hIce[k]);
                A[k][k - 1] += g;
                diag -= g;
            }
            if (k == n - 1) {
                diag -= gBase;
                b[k] -= gBase * tfK;
            } else {
                double g = 2.0 * OceanConstants.K_ICE / (hIce[k] + hIce[k + 1]);
                A[k][k + 1] += g;
                diag -= g;
            }
            A[k][k] += diag;
        }
        if (hasSnow) {
            A[n][n] -= (gTopSnow + gSI);
            A[n][0] += gSI;
            b[n] -= gTopSnow * tSfK;
        }
        double[] x = solveLinear(A, b);
        double[] tIce = new double[n];
        if (x == null) {
            for (int k = 0; k < n; k++) tIce[k] = clamp(guessIceK[k]);
            return new ConductionResult(tIce, hasSnow ? guessSnowK : Double.NaN, false, Double.NaN);
        }
        System.arraycopy(x, 0, tIce, 0, n);
        double tSnow = hasSnow ? x[n] : Double.NaN;
        double[] res = BulkIceThermal.conductionResidualN(hIceM, tIce,
                hasSnow ? hs : 0.0, hasSnow ? tSnow : 0.0, tfK, tSfK);
        double norm = 0.0;
        boolean finite = true;
        for (int k = 0; k < nLayer; k++) {
            if (!Double.isFinite(res[k])) finite = false;
            norm = Math.max(norm, Math.abs(res[k]));
        }
        double scale = 1.0;
        for (int i = 0; i < nLayer; i++) {
            double row = Math.abs(b[i]);
            for (int j = 0; j < nLayer; j++) row += Math.abs(A[i][j] * x[j]);
            scale = Math.max(scale, row);
        }
        boolean converged = finite && (norm <= tol || norm <= 1.0e-12 * scale);
        return new ConductionResult(tIce, tSnow, converged, norm);
    }

    /** 求解默认容差（1e-9 W/m²，50 次 Newton）的局部稳态。 */
    public static Result solve(double[] hIceM, double[] guessIceK, double hSnowM, double guessSnowK,
                               double tfK, DoubleUnaryOperator atmFluxWm2, double surfaceMeltK) {
        return solve(hIceM, guessIceK, hSnowM, guessSnowK, tfK, atmFluxWm2, surfaceMeltK, 50, 1.0e-9);
    }

    public static Result solve(double[] hIceM, double[] guessIceK, double hSnowM, double guessSnowK,
                               double tfK, DoubleUnaryOperator atmFluxWm2, double surfaceMeltK,
                               int maxIter, double tol) {
        int n = hIceM.length;
        if (n < 1) throw new IllegalArgumentException("nIceLayers");
        if (guessIceK == null || guessIceK.length < n || atmFluxWm2 == null)
            throw new IllegalArgumentException("args");
        boolean hasSnow = hSnowM > 1.0e-12;
        double[] hIce = new double[n];
        for (int k = 0; k < n; k++) hIce[k] = Math.max(1.0e-6, hIceM[k]);
        double gTop = BulkIceThermal.topConductanceWm2K(hIce, hasSnow ? hSnowM : 0.0);
        int nLayer = n + (hasSnow ? 1 : 0);
        final boolean hs = hasSnow;

        // 快速精确路径：稳态导热对固定表面温度是线性的，可把内部温度消元为总热阻 R，
        // 表面相变活动集退化为标量 q(T)=F(T)+(tf-T)/R 的括号求根；Newton 保留为边际回退。
        Result fast = solveBySurfaceBalance(hIceM, guessIceK, hSnowM, guessSnowK, tfK,
                atmFluxWm2, surfaceMeltK);
        if (fast != null) return fast;

        // 支 1：未融化（q=0，T_sf 为未知量）
        double[] xInact = new double[nLayer + 1];
        for (int k = 0; k < n; k++) xInact[k] = clamp(guessIceK[k]);
        if (hasSnow) xInact[n] = clamp(guessSnowK);
        // 表面温度初值（未融化支）：取顶层节点估计；此前默认 0 K 会使 Newton 从极远点起步。
        xInact[nLayer] = hasSnow ? clamp(guessSnowK) : clamp(guessIceK[0]);
        final double[] hIceF = hIce;
        final double hSnowF = hasSnow ? Math.max(0.0, hSnowM) : 0.0;
        final double tfF = tfK;
        final double meltF = surfaceMeltK;
        Residual rInact = x -> {
            double[] tIce = new double[n];
            System.arraycopy(x, 0, tIce, 0, n);
            double tSnow = hs ? x[n] : 0.0;
            double tSf = x[nLayer];
            double[] c = BulkIceThermal.conductionResidualN(hIceF, tIce, hSnowF, tSnow, tfF, tSf);
            double[] r = new double[nLayer + 1];
            System.arraycopy(c, 0, r, 0, nLayer);
            double tTop = hs ? tSnow : tIce[0];
            r[nLayer] = atmFluxWm2.applyAsDouble(tSf) + gTop * (tTop - tSf);
            return r;
        };
        NewtonOutcome inact = newton(xInact, rInact, maxIter, tol);

        // 支 2：融化活动集（T_sf = T_melt 固定）
        double[] xAct = new double[nLayer];
        for (int k = 0; k < n; k++) {
            xAct[k] = clamp(guessIceK[k]);
        }
        if (hasSnow) xAct[n] = clamp(guessSnowK);
        Residual rAct = x -> {
            double[] tIce = new double[n];
            System.arraycopy(x, 0, tIce, 0, n);
            double tSnow = hs ? x[n] : 0.0;
            double[] c = BulkIceThermal.conductionResidualN(hIceF, tIce, hSnowF, tSnow, tfF, meltF);
            double[] r = new double[nLayer];
            System.arraycopy(c, 0, r, 0, nLayer);
            return r;
        };
        NewtonOutcome act = newton(xAct, rAct, maxIter, tol);

        Result best = null;
        if (inact.converged) {
            double tSf = inact.x[nLayer];
            double[] tIce = new double[n];
            System.arraycopy(inact.x, 0, tIce, 0, n);
            double tSnow = hasSnow ? inact.x[n] : Double.NaN;
            if (tSf <= surfaceMeltK + 1.0e-9) {
                best = new Result(tIce, tSnow, tSf, 0.0, false, true, inact.norm);
                return best;
            }
        }
        if (act.converged) {
            double[] tIce = new double[n];
            System.arraycopy(act.x, 0, tIce, 0, n);
            double tSnow = hasSnow ? act.x[n] : Double.NaN;
            double tTop = hasSnow ? tSnow : tIce[0];
            double qMelt = atmFluxWm2.applyAsDouble(surfaceMeltK) + gTop * (tTop - surfaceMeltK);
            Result rr = new Result(tIce, tSnow, surfaceMeltK, Math.max(0.0, qMelt),
                    qMelt > 0.0, qMelt >= -1.0e-9, act.norm);
            if (qMelt >= -1.0e-9) return rr;
            best = rr;
        }
        if (inact.converged) {
            double[] tIce = new double[n];
            System.arraycopy(inact.x, 0, tIce, 0, n);
            double tSnow = hasSnow ? inact.x[n] : Double.NaN;
            if (best == null) best = new Result(tIce, tSnow, inact.x[nLayer], 0.0,
                    false, true, inact.norm);
        }
        if (best == null || !best.converged) {
            Result fallback = solveInactiveBySurfaceBalance(hIceM, guessIceK, hSnowM, guessSnowK,
                    tfK, atmFluxWm2, surfaceMeltK);
            if (fallback != null) return fallback;
        }
        if (best != null) return best;
        double[] tIce = new double[n];
        for (int k = 0; k < n; k++) tIce[k] = clamp(guessIceK[k]);
        return new Result(tIce, guessSnowK, surfaceMeltK, 0.0, true, false, 1.0e300);
    }

    /** 固定表面温度 + 底部通量边界 qBaseIntoIce（正=从海洋进入冰）的稳态导热解。 */
    public static ConductionResult solveFixedSurfaceWithBottomFlux(
            double[] hIceM, double[] guessIceK, double hSnowM, double guessSnowK,
            double qBaseIntoIceWm2, double tSfK, int maxIter, double tol) {
        int n = hIceM.length;
        if (n < 1) throw new IllegalArgumentException("nIceLayers");
        if (guessIceK == null || guessIceK.length < n) throw new IllegalArgumentException("args");
        boolean hasSnow = hSnowM > 1.0e-12;
        double[] hIce = new double[n];
        for (int k = 0; k < n; k++) hIce[k] = Math.max(1.0e-6, hIceM[k]);
        int nLayer = n + (hasSnow ? 1 : 0);
        // 线性稳态方程直接组装求解（底边界为给定进入冰的通量 qBaseIntoIceWm2），
        // 避免极薄雪层热导极大时有限差分 Newton 病态。
        double hs = hasSnow ? Math.max(0.0, hSnowM) : 0.0;
        double gTopSnow = hasSnow ? 2.0 * OceanConstants.K_SNOW / Math.max(1.0e-30, hs) : Double.NaN;
        double gSI = hasSnow ? 1.0 / (hs / (2.0 * OceanConstants.K_SNOW)
                + hIce[0] / (2.0 * OceanConstants.K_ICE)) : Double.NaN;
        double[][] A = new double[nLayer][nLayer];
        double[] b = new double[nLayer];
        for (int k = 0; k < n; k++) {
            double diag = 0.0;
            if (k == 0) {
                if (hasSnow) {
                    A[0][n] += gSI;
                    diag -= gSI;
                } else {
                    double gSurf = 2.0 * OceanConstants.K_ICE / hIce[0];
                    diag -= gSurf;
                    b[0] -= gSurf * tSfK;
                }
            } else {
                double g = 2.0 * OceanConstants.K_ICE / (hIce[k - 1] + hIce[k]);
                A[k][k - 1] += g;
                diag -= g;
            }
            if (k == n - 1) {
                b[k] -= qBaseIntoIceWm2;
            } else {
                double g = 2.0 * OceanConstants.K_ICE / (hIce[k] + hIce[k + 1]);
                A[k][k + 1] += g;
                diag -= g;
            }
            A[k][k] += diag;
        }
        if (hasSnow) {
            A[n][n] -= (gTopSnow + gSI);
            A[n][0] += gSI;
            b[n] -= gTopSnow * tSfK;
        }
        double[] x = solveLinear(A, b);
        double[] tIce = new double[n];
        if (x == null) {
            for (int k = 0; k < n; k++) tIce[k] = clamp(guessIceK[k]);
            return new ConductionResult(tIce, hasSnow ? guessSnowK : Double.NaN, false, Double.NaN);
        }
        System.arraycopy(x, 0, tIce, 0, n);
        double tSnow = hasSnow ? x[n] : Double.NaN;
        double[] res = BulkIceThermal.conductionResidualNFlux(hIceM, tIce,
                hasSnow ? hs : 0.0, hasSnow ? tSnow : 0.0, tSfK, qBaseIntoIceWm2);
        double norm = 0.0;
        boolean finite = true;
        for (int k = 0; k < nLayer; k++) {
            if (!Double.isFinite(res[k])) finite = false;
            norm = Math.max(norm, Math.abs(res[k]));
        }
        double scale = 1.0;
        for (int i = 0; i < nLayer; i++) {
            double row = Math.abs(b[i]);
            for (int j = 0; j < nLayer; j++) row += Math.abs(A[i][j] * x[j]);
            scale = Math.max(scale, row);
        }
        boolean converged = finite && (norm <= tol || norm <= 1.0e-12 * scale);
        return new ConductionResult(tIce, tSnow, converged, norm);
    }

    /**
     * 底部通量边界版本（2026-12-16 通量耦合）：给定 qBaseIntoIce（正=海洋向冰传热），
     * 表面热平衡 qMelt = F_atm(T_sf) + qBaseIntoIce（未融化支 qMelt=0 解 T_sf）。
     * 与 {@link #solve} 同一套活动集物理，只是底边界由 Tf Dirichlet 换成海洋热通量。
     */
    public static Result solveWithBottomFlux(double[] hIceM, double[] guessIceK,
                                             double hSnowM, double guessSnowK,
                                             double qBaseIntoIceWm2, DoubleUnaryOperator atmFluxWm2,
                                             double surfaceMeltK, int maxIter, double tol) {
        int n = hIceM.length;
        if (n < 1) throw new IllegalArgumentException("nIceLayers");
        if (guessIceK == null || guessIceK.length < n || atmFluxWm2 == null
                || !Double.isFinite(qBaseIntoIceWm2)) throw new IllegalArgumentException("args");
        boolean hasSnow = hSnowM > 1.0e-12;
        double qAtMelt = atmFluxWm2.applyAsDouble(surfaceMeltK) + qBaseIntoIceWm2;
        if (!Double.isFinite(qAtMelt)) {
            double[] tIce = new double[n];
            for (int k = 0; k < n; k++) tIce[k] = clamp(guessIceK[k]);
            return new Result(tIce, guessSnowK, surfaceMeltK, 0.0, true, false, 1.0e300);
        }
        if (qAtMelt >= -1.0e-9) {
            ConductionResult cr = solveFixedSurfaceWithBottomFlux(hIceM, guessIceK, hSnowM, guessSnowK,
                    qBaseIntoIceWm2, surfaceMeltK, maxIter, tol);
            if (!cr.converged) {
                double[] tIce = new double[n];
                for (int k = 0; k < n; k++) tIce[k] = clamp(guessIceK[k]);
                return new Result(tIce, guessSnowK, surfaceMeltK, 0.0, true, false, cr.residualNorm);
            }
            double q = Math.max(0.0, qAtMelt);
            return new Result(cr.tIceK, cr.tSnowK, surfaceMeltK, q, qAtMelt > 0.0,
                    qAtMelt >= -1.0e-9, cr.residualNorm);
        }
        double lo = 180.0, hi = surfaceMeltK;
        double qlo = atmFluxWm2.applyAsDouble(lo) + qBaseIntoIceWm2;
        if (!Double.isFinite(qlo)) {
            double[] tIce = new double[n];
            for (int k = 0; k < n; k++) tIce[k] = clamp(guessIceK[k]);
            return new Result(tIce, guessSnowK, surfaceMeltK, 0.0, true, false, 1.0e300);
        }
        double tSf;
        if (qlo < 0.0) {
            tSf = lo;
        } else {
            for (int it = 0; it < 60; it++) {
                if (hi - lo < 1.0e-9) break;
                double mid = 0.5 * (lo + hi);
                double qm = atmFluxWm2.applyAsDouble(mid) + qBaseIntoIceWm2;
                if (!Double.isFinite(qm)) break;
                if (qm > 0.0) lo = mid; else hi = mid;
            }
            tSf = 0.5 * (lo + hi);
        }
        ConductionResult cr = solveFixedSurfaceWithBottomFlux(hIceM, guessIceK, hSnowM, guessSnowK,
                qBaseIntoIceWm2, tSf, maxIter, tol);
        if (!cr.converged) {
            double[] tIce = new double[n];
            for (int k = 0; k < n; k++) tIce[k] = clamp(guessIceK[k]);
            return new Result(tIce, guessSnowK, tSf, 0.0, false, false, cr.residualNorm);
        }
        return new Result(cr.tIceK, cr.tSnowK, tSf, 0.0, false, true, cr.residualNorm);
    }

    private static final class NewtonOutcome {
        final double[] x; final boolean converged; final double norm;
        NewtonOutcome(double[] x, boolean converged, double norm) {
            this.x = x; this.converged = converged; this.norm = norm;
        }
    }

    private static NewtonOutcome newton(double[] x0, Residual f, int maxIter, double tol) {
        int n = x0.length;
        double[] x = x0.clone();
        for (int k = 0; k < n; k++) x[k] = clamp(x[k]);
        double[] r = f.eval(x);
        double norm = norm(r);
        double norm0 = norm;
        if (!Double.isFinite(norm)) return new NewtonOutcome(x, false, norm);
        for (int it = 0; it < maxIter; it++) {
            // 绝对容差或相对初残差容差：薄雪/薄冰使导热系数极大时，绝对 W/m² 残差
            // 可能落到双精度舍入底（~1e-8）而无法继续下降；相对判据避免把数值舍入底
            // 当成物理不收敛（不改变方程，只判收敛）。
            if (norm < tol || norm < 1.0e-13 * norm0) return new NewtonOutcome(x, true, norm);
            double[][] jac = new double[n][n];
            double eps = 1.0e-4;
            for (int col = 0; col < n; col++) {
                double[] xp = x.clone();
                xp[col] += eps;
                double[] rp = f.eval(xp);
                for (int row = 0; row < n; row++) jac[row][col] = (rp[row] - r[row]) / eps;
            }
            double[] step = solveLinear(jac, r);
            if (step == null) return new NewtonOutcome(x, false, norm);
            double maxStep = 0.0;
            for (double v : step) maxStep = Math.max(maxStep, Math.abs(v));
            if (maxStep < 1.0e-10) return new NewtonOutcome(x, true, norm);
            double alpha = 1.0;
            boolean accepted = false;
            for (int ls = 0; ls < 16; ls++) {
                double[] xt = new double[n];
                for (int k = 0; k < n; k++) xt[k] = clamp(x[k] - alpha * step[k]);
                double[] rt = f.eval(xt);
                double nt = norm(rt);
                if (Double.isFinite(nt) && (nt < norm || nt < 1.0e-13 * norm0)) {
                    x = xt; r = rt; norm = nt; accepted = true; break;
                }
                alpha *= 0.5;
            }
            if (!accepted) return new NewtonOutcome(x, false, norm);
        }
        return new NewtonOutcome(x, norm < tol, norm);
    }

    // Probe only: both endpoints of a finite difference must use the same local accuracy.
    static final ThreadLocal<Boolean> PRECISE_JVP = new ThreadLocal<>();

    /**
     * 快速精确路径：总热阻消元后的标量表面平衡。
     * q(T)=F_atm(T)+(tf-T)/R；q(Tmelt)>=0 为融化活动集，否则在 [180,Tmelt] 括号求根。
     * 内部节点由固定表面温度传导解求出。失败返回 null 时回退到 Newton。
     */
    private static Result solveBySurfaceBalance(double[] hIceM, double[] guessIceK,
                                               double hSnowM, double guessSnowK, double tfK,
                                               DoubleUnaryOperator atmFluxWm2, double surfaceMeltK) {
        int n = hIceM.length;
        boolean hasSnow = hSnowM > 1.0e-12;
        double[] h = new double[n];
        double R = hasSnow ? Math.max(0.0, hSnowM) / OceanConstants.K_SNOW : 0.0;
        for (int k = 0; k < n; k++) {
            h[k] = Math.max(1.0e-6, hIceM[k]);
            R += h[k] / OceanConstants.K_ICE;
        }
        if (!(R > 0.0) || !Double.isFinite(R)) return null;
        final double Rtot = R;
        java.util.function.DoubleUnaryOperator qFun =
                T -> atmFluxWm2.applyAsDouble(T) + (tfK - T) / Rtot;
        double qMelt = qFun.applyAsDouble(surfaceMeltK);
        if (!Double.isFinite(qMelt)) return null;
        if (qMelt >= -1.0e-9) {
            ConductionResult cr = solveFixedSurfaceTemperature(hIceM, guessIceK, hSnowM, guessSnowK,
                    tfK, surfaceMeltK, 50, 1.0e-9);
            if (!cr.converged) return null;
            double q = Math.max(0.0, qMelt);
            return new Result(cr.tIceK, cr.tSnowK, surfaceMeltK, q, qMelt > 0.0, true, cr.residualNorm);
        }
        double lo = 180.0, hi = surfaceMeltK;
        double qlo = qFun.applyAsDouble(lo);
        double qhi = qMelt;
        if (!Double.isFinite(qlo)) return null;
        if (qlo < 0.0) {
            // 物理区间内无根：与旧 Semtner 下界一致，夹在 180 K，不造虚假融热。
            ConductionResult cr = solveFixedSurfaceTemperature(hIceM, guessIceK, hSnowM, guessSnowK,
                    tfK, lo, 50, 1.0e-9);
            if (!cr.converged) return null;
            return new Result(cr.tIceK, cr.tSnowK, lo, 0.0, false, true, cr.residualNorm);
        }
        int side = 0;
        boolean precise = Boolean.TRUE.equals(PRECISE_JVP.get());
        for (int it = 0; it < (precise ? 80 : 24); it++) {
            if (hi - lo < (precise ? 4 * Math.ulp(hi) : 1.0e-5)) break;
            double xr = (qlo * hi - qhi * lo) / (qlo - qhi);
            if (!(xr > lo) || !(xr < hi)) xr = 0.5 * (lo + hi);
            double q = qFun.applyAsDouble(xr);
            if (!Double.isFinite(q)) return null;
            if (q > 0.0) {
                lo = xr; qlo = q;
                if (side == 1) qhi *= 0.5;
                side = 1;
            } else {
                hi = xr; qhi = q;
                if (side == -1) qlo *= 0.5;
                side = -1;
            }
        }
        double tSf = 0.5 * (lo + hi);
        ConductionResult cr = solveFixedSurfaceTemperature(hIceM, guessIceK, hSnowM, guessSnowK,
                tfK, tSf, 50, 1.0e-9);
        if (!cr.converged) return null;
        return new Result(cr.tIceK, cr.tSnowK, tSf, 0.0, false, true, cr.residualNorm);
    }

    /**
     * 稳定供体：未融化支的标量表面平衡 + 固定表面温度线性节点解。
     * 仅当 Newton 双支均失败时调用；不改变正常路径。
     */
    private static Result solveInactiveBySurfaceBalance(double[] hIceM, double[] guessIceK,
                                                        double hSnowM, double guessSnowK, double tfK,
                                                        DoubleUnaryOperator atmFluxWm2, double surfaceMeltK) {
        int n = hIceM.length;
        boolean hasSnow = hSnowM > 1.0e-12;
        double[] h = new double[n];
        double R = hasSnow ? Math.max(0.0, hSnowM) / OceanConstants.K_SNOW : 0.0;
        for (int k = 0; k < n; k++) {
            h[k] = Math.max(1.0e-6, hIceM[k]);
            R += h[k] / OceanConstants.K_ICE;
        }
        if (!(R > 0.0) || !Double.isFinite(R)) return null;
        double lo = 180.0, hi = surfaceMeltK;
        double qlo = atmFluxWm2.applyAsDouble(lo) + (tfK - lo) / R;
        double qhi = atmFluxWm2.applyAsDouble(hi) + (tfK - hi) / R;
        if (!Double.isFinite(qlo) || !Double.isFinite(qhi)) return null;
        if (qhi > 0.0 || qlo < 0.0) return null;
        for (int it = 0; it < 24; it++) {
            if (hi - lo < 1.0e-5) break;
            double mid = 0.5 * (lo + hi);
            double q = atmFluxWm2.applyAsDouble(mid) + (tfK - mid) / R;
            if (!Double.isFinite(q)) return null;
            if (q > 0.0) lo = mid; else hi = mid;
        }
        final double tSf = 0.5 * (lo + hi);
        final boolean hs = hasSnow;
        final double hSnow = Math.max(0.0, hSnowM);
        int nLayer = n + (hasSnow ? 1 : 0);
        double[] x0 = new double[nLayer];
        for (int k = 0; k < n; k++) x0[k] = clamp(guessIceK[k]);
        if (hasSnow) x0[n] = clamp(guessSnowK);
        Residual rFixed = x -> {
            double[] tIce = new double[n];
            System.arraycopy(x, 0, tIce, 0, n);
            double tSnow = hs ? x[n] : 0.0;
            double[] c = BulkIceThermal.conductionResidualN(h, tIce, hSnow, tSnow, tfK, tSf);
            double[] r = new double[nLayer];
            System.arraycopy(c, 0, r, 0, nLayer);
            return r;
        };
        NewtonOutcome out = newton(x0, rFixed, 100, 1.0e-9);
        if (!out.converged) return null;
        double[] tIce = new double[n];
        System.arraycopy(out.x, 0, tIce, 0, n);
        double tSnow = hasSnow ? out.x[n] : Double.NaN;
        return new Result(tIce, tSnow, tSf, 0.0, false, true, out.norm);
    }

    private static double clamp(double t) {
        return Math.max(150.0, Math.min(400.0, t));
    }

    private static double norm(double[] r) {
        double s = 0.0;
        for (double v : r) s += v * v;
        return Math.sqrt(s);
    }

    private static double[] solveLinear(double[][] a, double[] b) {
        int n = b.length;
        double[][] m = new double[n][n + 1];
        for (int i = 0; i < n; i++) {
            System.arraycopy(a[i], 0, m[i], 0, n);
            m[i][n] = b[i];
        }
        for (int col = 0; col < n; col++) {
            int piv = col;
            for (int i = col + 1; i < n; i++)
                if (Math.abs(m[i][col]) > Math.abs(m[piv][col])) piv = i;
            if (Math.abs(m[piv][col]) < 1.0e-30) return null;
            double[] tmp = m[col]; m[col] = m[piv]; m[piv] = tmp;
            for (int i = col + 1; i < n; i++) {
                double fac = m[i][col] / m[col][col];
                for (int j = col; j <= n; j++) m[i][j] -= fac * m[col][j];
            }
        }
        double[] x = new double[n];
        for (int i = n - 1; i >= 0; i--) {
            double s = m[i][n];
            for (int j = i + 1; j < n; j++) s -= m[i][j] * x[j];
            if (Math.abs(m[i][i]) < 1.0e-30) return null;
            x[i] = s / m[i][i];
        }
        return x;
    }
}
