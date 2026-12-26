package com.EyeOfHarmonyBuffer.sim.ocean.staticcore;

/**
 * 新冰/雪/卤水/融水状态的显热-潜热-卤水焓分解（供 P28 工作1 能量门原子接线与对账）。
 *
 * <p>定义（全部相对 0°C 液态水参考）：
 * <ul>
 *  <li>iceSolidSensible = Σ 固相纯冰质量 · C_ICE · (T−T0)</li>
 *  <li>iceLatent = Σ 固相纯冰质量 · (−L_f)</li>
 *  <li>brineEnthalpy = Σ 卤水质量 · C_OCEAN · (T−T0)</li>
 *  <li>snowSensible / snowLatent = 雪质量上同样用纯冰 C_ICE 与 L_f</li>
 *  <li>meltWaterEnthalpy = 融水质量 · CP_FRESH · (T_m−T0)（= state.meltWaterEnergyJm2）</li>
 *  <li>mineralEnthalpy = 固相矿物的焓（含盐+水合水；按 BulkIceThermo.mineralEnthalpyJm2，含析盐/融盐反应焓）</li>
 * </ul>
 * 七项之和 = state.totalInternalEnergyJm2()（已在 ICETHERMO 对账）。
 * 不引入任何新常数；全部调用现有有出处的物性。
 */
public final class BulkIceEnergyAtoms {

    private BulkIceEnergyAtoms() {}

    public static final class Breakdown {
        public final double iceSolidSensibleJm2;
        public final double iceLatentJm2;
        public final double brineEnthalpyJm2;
        public final double snowSensibleJm2;
        public final double snowLatentJm2;
        public final double meltWaterEnthalpyJm2;
        public final double mineralEnthalpyJm2;
        public final double totalJm2;
        Breakdown(double iceSolidSensibleJm2, double iceLatentJm2, double brineEnthalpyJm2,
                  double snowSensibleJm2, double snowLatentJm2, double meltWaterEnthalpyJm2,
                  double mineralEnthalpyJm2, double totalJm2) {
            this.iceSolidSensibleJm2 = iceSolidSensibleJm2;
            this.iceLatentJm2 = iceLatentJm2;
            this.brineEnthalpyJm2 = brineEnthalpyJm2;
            this.snowSensibleJm2 = snowSensibleJm2;
            this.snowLatentJm2 = snowLatentJm2;
            this.meltWaterEnthalpyJm2 = meltWaterEnthalpyJm2;
            this.mineralEnthalpyJm2 = mineralEnthalpyJm2;
            this.totalJm2 = totalJm2;
        }
        public double sumOfPartsJm2() {
            return iceSolidSensibleJm2 + iceLatentJm2 + brineEnthalpyJm2
                    + snowSensibleJm2 + snowLatentJm2 + meltWaterEnthalpyJm2
                    + mineralEnthalpyJm2;
        }
    }

    public static Breakdown of(BulkIceState state) {
        if (state == null) throw new IllegalArgumentException("state");
        double iceSens = 0.0, iceLat = 0.0, brine = 0.0, mineral = 0.0;
        int n = state.nIceLayers;
        for (int k = 0; k < n; k++) {
            double v = state.layerVolumeM[k];
            if (!(v > 0.0)) continue;
            double t = state.layerTemperatureK(k);
            double s = state.layerSalinityPsu(k);
            if (!Double.isFinite(t)) continue;
            double solidMass = state.layerSolidIceMassKgM2(k);
            double tc = t - BulkIceThermo.T_ZERO_C;
            iceSens += solidMass * OceanConstants.C_ICE * tc;
            iceLat += -OceanConstants.L_FUSION * solidMass;
            brine += BulkIceThermo.brineEnthalpyJm2(v, s, t);
            mineral += BulkIceThermo.mineralEnthalpyJm2(v, s, t);
        }
        double snowSens = 0.0, snowLat = 0.0;
        if (state.snowVolumeM > 0.0) {
            double ts = state.snowTemperatureK();
            if (Double.isFinite(ts)) {
                double sm = OceanConstants.RHO_SNOW * state.snowVolumeM;
                snowSens = sm * OceanConstants.C_ICE * (ts - BulkIceThermo.T_ZERO_C);
                snowLat = -OceanConstants.L_FUSION * sm;
            }
        }
        double mw = state.meltWaterEnergyJm2;
        double total = state.totalInternalEnergyJm2();
        return new Breakdown(iceSens, iceLat, brine, snowSens, snowLat, mw, mineral, total);
    }
}
