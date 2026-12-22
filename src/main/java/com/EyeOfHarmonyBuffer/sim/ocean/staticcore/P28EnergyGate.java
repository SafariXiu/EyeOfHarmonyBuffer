package com.EyeOfHarmonyBuffer.sim.ocean.staticcore;

/**
 * P28 能量门的唯一判定入口（工程化）。
 *
 * <p>原则：
 *  - 只有所有必需原子都已量化、且残差通过，才允许 PASS；
 *  - 有任一缺失原子 ⟹ INCOMPLETE，不得把缺失项当 0；
 *  - 残差门是数值判据，不是物理调参；默认 0.4 W/m² 取自项目既有能量账工程精度
 *    （工作目录/待裁决/438-裁决-稳态判据-R残差门.md §3；可用 -Deoh.energy.tol 覆盖）。
 *
 * <p><b>工作范围（用户 2026-12-15 裁决）：</b>
 *  - 工作1（本门）：P28 域 = 海洋 + 海冰/雪 + ABL；自由大气作为 ABL 顶的外强迫边界。
 *  - 工作2（明确标记、不并入本门）：自由大气柱 + TOA 的完整地表–TOA 能量门；
 *    需要把自由大气能量状态接入 P28（当前状态只有 ABL）。
 */
public final class P28EnergyGate {
    private P28EnergyGate() {}

    /** 尚未量化的必需原子（工作1）；实现一项就从这个列表删一项。 */
    public static final String[] MISSING_ATOMS = {
        "SURFACE_RADIATION_PATH_BYPASSES_ABL",
        // OCEAN_INTERIOR_PROCESS_TERMS：2026-12-16 第27轮已量化并闭合
        // （自由格 ADV/DIFF/SRC 残差 +0.1202 W/m² < 门限；固定格 top/deep/interior 过程分解闭合，
        //   interior RES + Q_OCEAN_FRAZIL = 0.0000），故从缺失原子移除。
        "FRESHWATER_ENTHALPY",
        // ICE_TRANSPORT_SNOW2ICE_ENTHALPY：2026-12-16 第29轮核查完成并移除：
        // BulkIceTransport 用同一迎风通量输运 area/snowV/snowE/mwV/mwE/layer V/E/S（能量守恒）；
        // convertSnowToIceInThermo 将雪能量精确移到冰层；ICETHERMO 的
        // bulk_ice_transport_conservation 与 snow_to_ice_conservation 均 PASS。
        "OCEAN_KINETIC_ENERGY",
        "BOUSSINESQ_MIXING_ENERGY",
        "ADIABATIC_COMPRESSION_ENERGY",
        "CONSERVATIVE_TEMPERATURE_ACCOUNTING"
    };

    /** 工作2：自由大气 + TOA，明确不在工作1门内，不得用现有诊断假装闭合。 */
    public static final String[] WORK2_ATOMS = {
        "FREE_ATMOSPHERE_ABOVE_ABL",
        "TOA_RADIATION"
    };

    public static double CLOSURE_TOL_WM2 =
            Double.parseDouble(System.getProperty("eoh.energy.tol", "0.4"));

    public static String verdict(double residualWm2) {
        return verdict(residualWm2, 0.0, 0.0, 0.0, 0.0);
    }

    /** 多残差版：工作1主残差、海洋自由格过程残差、ABL 内部闭合、qLat 未兑现、ABL 表面湍流不一致。
     *  任一项超阈值都不得 PASS；缺失原子仍先判 INCOMPLETE。 */
    public static String verdict(double work1ResidualWm2, double oceanProcessResidualWm2,
                                 double ablClosureWm2, double qlatUnappliedWm2,
                                 double ablSurfaceMismatchWm2) {
        if (MISSING_ATOMS.length > 0) return "INCOMPLETE";
        double[] checks = {work1ResidualWm2, oceanProcessResidualWm2, ablClosureWm2,
                qlatUnappliedWm2, ablSurfaceMismatchWm2};
        for (double v : checks) {
            if (!Double.isFinite(v) || Math.abs(v) > CLOSURE_TOL_WM2) return "FAIL";
        }
        return "PASS";
    }

    public static String work2Summary() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < WORK2_ATOMS.length; i++) {
            if (i > 0) sb.append(';');
            sb.append(WORK2_ATOMS[i]);
        }
        return sb.toString();
    }

    public static String missingSummary() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < MISSING_ATOMS.length; i++) {
            if (i > 0) sb.append(';');
            sb.append(MISSING_ATOMS[i]);
        }
        return sb.toString();
    }
}
