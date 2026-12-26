package com.EyeOfHarmonyBuffer.sim.ocean.staticcore;

import java.util.function.DoubleUnaryOperator;

/**
 * N 层冰 + 1 层雪的无时间项局部稳态热传导 + 表面相变活动集求解器（PDAS/互补）。
 *
 * <p>方程：各层稳态热流残差 = 0（{@link BulkIceThermal#conductionResidualN}），
 * 表面满足互补条件
 *   T_sf ≤ T_melt，q = F_atm(T_sf) + G_top·(T_top − T_sf) ≥ 0，
 *   (T_melt − T_sf)·q = 0。
 * 先用总热阻消元求表面平衡；融点仍有余热时用于相变，再解内部线性导热。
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

    private static Result checkedSteady(double[] h, double[] guess, double hs, double snowGuess,
                                        double boundary, DoubleUnaryOperator air, double melt,
                                        int iterations, double tol, boolean fluxBoundary) {
        double resistance = hs > 1e-12 ? hs / OceanConstants.K_SNOW : 0;
        for (double layer : h) resistance += Math.max(1e-6, layer) / OceanConstants.K_ICE;
        final double r = resistance;
        double[] skin = BulkIceThermal.checkedSurface(t -> air.applyAsDouble(t)
                + (fluxBoundary ? boundary : (boundary - t) / r), melt, tol, fluxBoundary ? 0 : 1 / r);
        ConductionResult c = fluxBoundary
                ? solveFixedSurfaceWithBottomFlux(h, guess, hs, snowGuess, boundary, skin[0], iterations, tol)
                : solveFixedSurfaceTemperature(h, guess, hs, snowGuess, boundary, skin[0], iterations, tol);
        return new Result(c.tIceK, c.tSnowK, skin[0], skin[1], skin[1] > 0,
                c.converged, Math.max(c.residualNorm, skin[2]));
    }

    /** 默认稳态残差容差为 1e-9 W/m²。 */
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
        return checkedSteady(hIceM, guessIceK, hSnowM, guessSnowK,
                tfK, atmFluxWm2, surfaceMeltK, maxIter, tol, false);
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
        return checkedSteady(hIceM, guessIceK, hSnowM, guessSnowK,
                qBaseIntoIceWm2, atmFluxWm2, surfaceMeltK, maxIter, tol, true);
    }

    private static double clamp(double t) {
        return Math.max(150.0, Math.min(400.0, t));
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
