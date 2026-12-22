package com.EyeOfHarmonyBuffer.sim.ocean.staticcore;

/**
 * 2 层冰（表面层 + 内部层）+ 1 层雪的状态布局；冰层数组按 N 层通用。
 *
 * <p>每个网格/厚度档保存：冰分层体积、分层内能、分层盐存量、雪体积、雪内能。
 * 温度/卤水份额由 {@link BulkIceThermo} 的同一冰点关系反解；本类不推进时间。
 */
public final class BulkIceState {

    public final int nIceLayers;
    /** 该厚度档的网格面积分数（0..1）；厚度 = 层体积 / 面积分数。 */
    public double areaFraction;
    /** 每层冰体积（网格面积平均，m）。 */
    public final double[] layerVolumeM;
    /** 每层冰内能（J/m²，相对 0°C 液态水）。 */
    public final double[] layerEnergyJm2;
    /** 每层冰盐存量（kg/m²）。 */
    public final double[] layerSaltKgM2;
    public double snowVolumeM;
    public double snowEnergyJm2;
    /** 表面新鲜液态融水层（淡水，S≡0）的网格面积平均厚度 [m]。 */
    public double meltWaterVolumeM;
    /** 表面新鲜融水层内能 [J/m²，参考 0°C 液态水为 0]。 */
    public double meltWaterEnergyJm2;

    public BulkIceState(int nIceLayers) {
        if (nIceLayers < 1) throw new IllegalArgumentException("nIceLayers");
        this.nIceLayers = nIceLayers;
        layerVolumeM = new double[nIceLayers];
        layerEnergyJm2 = new double[nIceLayers];
        layerSaltKgM2 = new double[nIceLayers];
    }

    public void clear() {
        java.util.Arrays.fill(layerVolumeM, 0.0);
        java.util.Arrays.fill(layerEnergyJm2, 0.0);
        java.util.Arrays.fill(layerSaltKgM2, 0.0);
        snowVolumeM = 0.0;
        snowEnergyJm2 = 0.0;
        meltWaterVolumeM = 0.0;
        meltWaterEnergyJm2 = 0.0;
        areaFraction = 0.0;
    }

    /** 单层冰+单层雪的初始化（面积分数=1 的测试/单位面积入口）。 */
    public void setSingleLayer(double iceVolumeM, double salinityPsu, double iceTempK,
                               double snowVolumeM, double snowTempK) {
        setSingleLayer(1.0, iceVolumeM, salinityPsu, iceTempK, snowVolumeM, snowTempK);
    }

    /** 单层冰+单层雪的初始化（N=1 便捷入口）；volume/area 才是冰厚度。 */
    public void setSingleLayer(double areaFraction, double iceVolumeM, double salinityPsu, double iceTempK,
                               double snowVolumeM, double snowTempK) {
        if (nIceLayers != 1) throw new IllegalStateException("setSingleLayer needs N=1");
        setLayersUniform(areaFraction, iceVolumeM, salinityPsu, iceTempK, snowVolumeM, snowTempK);
    }

    /**
     * 各冰层等厚、同温、同盐的均匀初始化（仅作初值，不是经验盐度剖面/表层厚度）。
     * 总冰体积按 N 层均分；volume/area 才是冰厚度。
     */
    public void setLayersUniform(double areaFraction, double iceVolumeM, double salinityPsu, double iceTempK,
                                 double snowVolumeM, double snowTempK) {
        double a = Math.max(0.0, Math.min(1.0, areaFraction));
        double v = Math.max(0.0, iceVolumeM);
        double s = Math.max(0.0, salinityPsu);
        double per = v / nIceLayers;
        this.areaFraction = v > 0.0 ? a : 0.0;
        for (int k = 0; k < nIceLayers; k++) {
            layerVolumeM[k] = per;
            layerEnergyJm2[k] = BulkIceThermo.iceEnergyJm2(per, s, iceTempK);
            layerSaltKgM2[k] = BulkIceThermo.saltMassKgM2(per, s);
        }
        this.snowVolumeM = Math.max(0.0, snowVolumeM);
        snowEnergyJm2 = BulkIceThermo.snowEnergyJm2(this.snowVolumeM, snowTempK);
    }

    public double totalIceVolumeM() {
        double v = 0.0;
        for (double x : layerVolumeM) v += x;
        return v;
    }

    public double totalIceEnergyJm2() {
        double e = 0.0;
        for (double x : layerEnergyJm2) e += x;
        return e;
    }

    public double totalIceSaltKgM2() {
        double s = 0.0;
        for (double x : layerSaltKgM2) s += x;
        return s;
    }

    /** 表面新鲜融水层质量 kg/m²。 */
    public double meltWaterMassKgM2() {
        return OceanConstants.RHO_FRESH * Math.max(0.0, meltWaterVolumeM);
    }

    /** 表面新鲜融水层温度 K；无融水时为 NaN。 */
    public double meltWaterTemperatureK() {
        return BulkIceThermo.meltWaterTemperatureK(meltWaterEnergyJm2, meltWaterVolumeM);
    }

    /** 一次性设置表面新鲜融水层（体积 m、温度 K）。 */
    public void setMeltWater(double volumeM, double tempK) {
        meltWaterVolumeM = Math.max(0.0, volumeM);
        meltWaterEnergyJm2 = meltWaterVolumeM > 0.0
                ? BulkIceThermo.meltWaterEnergyJm2(meltWaterVolumeM, tempK) : 0.0;
    }

    /**
     * 冰+雪+表面融水的总质量 kg/m²（含盐质量；盐另行用 totalIceSaltKgM2 守恒检查）。
     * 冰体质量为 ρ_ice·V（盐是其中一部分），雪为 ρ_snow·V_s，融水为 ρ_fresh·V_m。
     */
    public double totalMassKgM2() {
        double m = OceanConstants.RHO_ICE * totalIceVolumeM()
                + OceanConstants.RHO_SNOW * Math.max(0.0, snowVolumeM)
                + meltWaterMassKgM2();
        return m;
    }

    /** 总淡水质量 kg/m² = 总质量 − 总盐（盐只在冰体里）。 */
    public double totalFreshWaterKgM2() {
        return totalMassKgM2() - totalIceSaltKgM2();
    }

    /** 全部冰层 + 雪 + 表面融水的总内能 J/m²（参考 0°C 液态水）。 */
    public double totalInternalEnergyJm2() {
        return totalIceEnergyJm2() + snowEnergyJm2 + meltWaterEnergyJm2;
    }

    /** 某层由相平衡导出的卤水质量 kg/m²（不是经验剖面）。 */
    public double layerBrineMassKgM2(int k) {
        if (!(layerVolumeM[k] > 0.0)) return 0.0;
        return BulkIceThermo.brineMassKgM2(layerVolumeM[k],
                layerSalinityPsu(k), layerTemperatureK(k));
    }

    /** 某层卤水体积 m（网格面积平均；ρ_b 用有出处的线性关系）。 */
    public double layerBrineVolumeM(int k) {
        if (!(layerVolumeM[k] > 0.0)) return 0.0;
        double sb = BulkIceThermo.brineSalinityPsu(layerTemperatureK(k));
        double rhoB = BulkIceThermo.brineDensityKgM3(sb);
        return layerBrineMassKgM2(k) / rhoB;
    }

    /** 某层固相纯冰质量 kg/m² = ρ_ice·V − 卤水质量 − 固相矿物质量（含盐+水合水）。 */
    public double layerSolidIceMassKgM2(int k) {
        double v = Math.max(0.0, layerVolumeM[k]);
        if (!(v > 0.0)) return 0.0;
        double t = layerTemperatureK(k);
        double s = layerSalinityPsu(k);
        return BulkIceThermo.pureIceMassKgM2(v, s, t);
    }

    /** 某层固相盐质量 kg/m²（总盐的 fsm(T) 部分）。 */
    public double layerSolidSaltKgM2(int k) {
        double v = Math.max(0.0, layerVolumeM[k]);
        if (!(v > 0.0)) return 0.0;
        return BulkIceThermo.solidSaltMassKgM2(v, layerSalinityPsu(k), layerTemperatureK(k));
    }

    /** 某层固相矿物总质量 kg/m²（固相盐 + 水合水）。 */
    public double layerMineralMassKgM2(int k) {
        double v = Math.max(0.0, layerVolumeM[k]);
        if (!(v > 0.0)) return 0.0;
        return BulkIceThermo.mineralMassKgM2(v, layerSalinityPsu(k), layerTemperatureK(k));
    }

    /** 全部冰层卤水质量 kg/m²（显式相态导出量）。 */
    public double totalBrineMassKgM2() {
        double m = 0.0;
        for (int k = 0; k < nIceLayers; k++) m += layerBrineMassKgM2(k);
        return m;
    }

    /** 冰内溶解在卤水中的盐质量 kg/m²（= 总盐 − 固相盐）。 */
    public double totalBrineSaltKgM2() {
        return Math.max(0.0, totalIceSaltKgM2() - totalSolidSaltKgM2());
    }

    /** 冰内固相盐质量 kg/m²（全部层求和）。 */
    public double totalSolidSaltKgM2() {
        double s = 0.0;
        for (int k = 0; k < nIceLayers; k++) s += layerSolidSaltKgM2(k);
        return s;
    }

    /** 固相矿物总质量 kg/m²（盐+水合水）。 */
    public double totalMineralMassKgM2() {
        double m = 0.0;
        for (int k = 0; k < nIceLayers; k++) m += layerMineralMassKgM2(k);
        return m;
    }

    /** 固相矿物焓 J/m²。 */
    public double totalMineralEnthalpyJm2() {
        double e = 0.0;
        for (int k = 0; k < nIceLayers; k++) {
            if (!(layerVolumeM[k] > 0.0)) continue;
            e += BulkIceThermo.mineralEnthalpyJm2(layerVolumeM[k],
                    layerSalinityPsu(k), layerTemperatureK(k));
        }
        return e;
    }

    /** 全部固相纯冰质量 kg/m²。 */
    public double totalSolidIceMassKgM2() {
        double m = 0.0;
        for (int k = 0; k < nIceLayers; k++) m += layerSolidIceMassKgM2(k);
        return m;
    }

    /** 层的 bulk 盐度 psu；无冰时返回 0。 */
    public double layerSalinityPsu(int k) {
        if (!(layerVolumeM[k] > 0.0)) return 0.0;
        return 1000.0 * layerSaltKgM2[k]
                / (OceanConstants.RHO_ICE * layerVolumeM[k]);
    }

    public double layerTemperatureK(int k) {
        if (!(layerVolumeM[k] > 0.0)) return Double.NaN;
        return BulkIceThermo.iceTemperatureK(layerEnergyJm2[k], layerVolumeM[k], layerSalinityPsu(k));
    }

    public double layerBrineFraction(int k) {
        if (!(layerVolumeM[k] > 0.0)) return 0.0;
        return BulkIceThermo.brineFraction(layerSalinityPsu(k), layerTemperatureK(k));
    }

    public double snowTemperatureK() {
        if (!(snowVolumeM > 0.0)) return Double.NaN;
        return BulkIceThermo.snowTemperatureK(snowEnergyJm2, snowVolumeM);
    }

    public double totalBrineEnthalpyJm2() {
        double e = 0.0;
        for (int k = 0; k < nIceLayers; k++) {
            if (!(layerVolumeM[k] > 0.0)) continue;
            e += BulkIceThermo.brineEnthalpyJm2(layerVolumeM[k], layerSalinityPsu(k), layerTemperatureK(k));
        }
        return e;
    }

    public double totalSolidIceEnthalpyJm2() {
        double e = 0.0;
        for (int k = 0; k < nIceLayers; k++) {
            if (!(layerVolumeM[k] > 0.0)) continue;
            e += BulkIceThermo.solidIceEnthalpyJm2(layerVolumeM[k], layerSalinityPsu(k), layerTemperatureK(k));
        }
        return e;
    }

    public BulkIceState copy() {
        BulkIceState c = new BulkIceState(nIceLayers);
        System.arraycopy(layerVolumeM, 0, c.layerVolumeM, 0, nIceLayers);
        System.arraycopy(layerEnergyJm2, 0, c.layerEnergyJm2, 0, nIceLayers);
        System.arraycopy(layerSaltKgM2, 0, c.layerSaltKgM2, 0, nIceLayers);
        c.areaFraction = areaFraction;
        c.snowVolumeM = snowVolumeM;
        c.snowEnergyJm2 = snowEnergyJm2;
        c.meltWaterVolumeM = meltWaterVolumeM;
        c.meltWaterEnergyJm2 = meltWaterEnergyJm2;
        return c;
    }
}
