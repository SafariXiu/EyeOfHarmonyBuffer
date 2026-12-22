package com.EyeOfHarmonyBuffer.sim.ocean.staticcore;

/**
 * 冰-海界面通量耦合（2026-12-16 调研后实现的第一版核心）。
 *
 * <p>依据 CICE/Icepack（Icepack Science Guide §2.1 Boundary Forcing）、
 * MITgcm THSICE（ice_forcing.F）与 NEMO SI3 的共同做法：
 * 海洋先给出冻结/融化潜势 frzmlt = (Tf - SST) * rho_w * c_w * h_mix / dt；
 * 冰只使用其中能用的部分（受可用冰潜热限制）；实际使用部分进入海洋热收支，
 * 未使用的融化潜势留在海洋（CICE F_hocn 返还），冰全部融完后剩余能量加热海洋上层。
 *
 * <p>符号约定：
 *  - frzmlt > 0：海洋过冷/冻结潜势；frazil 结冰，潜热释放给海洋（oceanHeatFlux > 0）；
 *  - frzmlt < 0：融化潜势（可用海洋热）；used 为实际用于融冰的海洋热（oceanHeatFlux = -used）；
 *  - returned = -frzmlt - used：未被冰使用的融化潜势，仍留在海洋，不进入表面通量。
 *
 * <p>不使用可调参数：只用仓库既有常数 rho_w=RHO_REF、c_w=C_OCEAN、L_fusion、rho_ice。
 */
public final class IceOceanFluxCoupling {
    private IceOceanFluxCoupling() {}

    /** Generalized derivative selection for the explicit T operator only. At zero
     * demand choose the non-melting side; at exhaustion choose the capped side. */
    enum MeltBranch {
        OFF, DEMAND, CAPPED;

        static MeltBranch select(Result r, double limit) {
            if (!(r.usedMeltWm2 > 0)) return OFF;
            return -r.frzmltWm2 < limit ? DEMAND : CAPPED;
        }

        // Smooth continuation of ONE branch, never an actual ice volume exchange.
        double heat(Result r, double limit) {
            return this == DEMAND ? r.frzmltWm2 : this == CAPPED ? -limit : 0.0;
        }
    }

    /** 一次耦合结果（W/m² 为通量，冰体积为网格面积平均厚度 m）。 */
    public static final class Result {
        public final double frzmltWm2;          // (Tf-SST)*rho*c*h_mix/dt; >0 冻结潜势, <0 融化潜势
        public final double usedMeltWm2;        // 实际用于融冰的海洋热 [W/m²]（>=0）
        public final double returnedMeltWm2;    // 未用融化潜势，留在海洋 [W/m²]（>=0）
        public final double oceanHeatFluxWm2;   // 进入海洋的净冰-海热通量：冻结 +, 融化 -
        public final double iceVolumeChangeM;   // 冰体积变化（网格平均 m；冻结 +, 融化 -）
        public final double iceEnergyChangeJm2; // 冰潜热变化（J/m²；冻结为负=更负，融化/融冰为正）
        Result(double frzmltWm2, double usedMeltWm2, double returnedMeltWm2,
               double oceanHeatFluxWm2, double iceVolumeChangeM, double iceEnergyChangeJm2) {
            this.frzmltWm2 = frzmltWm2;
            this.usedMeltWm2 = usedMeltWm2;
            this.returnedMeltWm2 = returnedMeltWm2;
            this.oceanHeatFluxWm2 = oceanHeatFluxWm2;
            this.iceVolumeChangeM = iceVolumeChangeM;
            this.iceEnergyChangeJm2 = iceEnergyChangeJm2;
        }
    }

    /**
     * 冻结/融化潜势 [W/m²]（CICE Icepack icepack_ocean.F90；MITgcm THSICE ice_forcing.F 同式）。
     * h_mix <= 0 或 dt <= 0 时返回 0（无可用混合层热容/时间步）。
     */
    public static double freezingPotentialWm2(double tSurfK, double tfK, double hMixM, double dtSeconds) {
        if (!(dtSeconds > 0.0) || !(hMixM > 0.0)) return 0.0;
        return (tfK - tSurfK) * OceanConstants.RHO_REF * OceanConstants.C_OCEAN
                * hMixM / dtSeconds;
    }

    /**
     * 给定海洋表面温度、冰点、混合层厚度、时间步与可用冰潜热，算出冰-海通量分配。
     * @param availableIceLatentEnergyJm2 可用冰潜热 [J/m²]（网格面积平均；由 BulkIceState 的冰量/能量给出）
     */
    public static Result couple(double tSurfK, double tfK, double hMixM, double dtSeconds,
                                double availableIceLatentEnergyJm2) {
        double frzmlt = freezingPotentialWm2(tSurfK, tfK, hMixM, dtSeconds);
        double rhoL = OceanConstants.RHO_ICE * OceanConstants.L_FUSION;
        if (!(dtSeconds > 0.0)) {
            return new Result(0.0, 0.0, 0.0, 0.0, 0.0, 0.0);
        }
        if (frzmlt >= 0.0) {
            // 过冷/冻结：潜热释放给海洋，形成 frazil 冰（体积增加）。
            double dv = frzmlt * dtSeconds / rhoL;
            return new Result(frzmlt, 0.0, 0.0, frzmlt, dv, -frzmlt * dtSeconds);
        }
        double meltDemand = -frzmlt;
        double availFlux = Math.max(0.0, availableIceLatentEnergyJm2) / dtSeconds;
        double used = Math.min(meltDemand, availFlux);
        double returned = Math.max(0.0, meltDemand - used);
        double dv = -used * dtSeconds / rhoL;
        return new Result(frzmlt, used, returned, -used, dv, used * dtSeconds);
    }
}
