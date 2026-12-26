package com.EyeOfHarmonyBuffer.sim.ocean.staticcore;

import com.EyeOfHarmonyBuffer.sim.atmos.Atmosphere;
import com.EyeOfHarmonyBuffer.sim.atmos.FtorColumn;
import com.EyeOfHarmonyBuffer.sim.atmos.PrecipField;
import com.EyeOfHarmonyBuffer.sim.atmos.Radiation;
import com.EyeOfHarmonyBuffer.sim.atmos.Vegetation;

/**
 * ★ 2026-12-05（陆面进柱解）：**陆面柱净场** asrP_陆 的单一入口 + 每世界缓存。
 *
 * <p>为什么需要缓存：asrP_陆 需要该格的降水（植被反照率）与皮温，`PrecipField.mmPerDay` 很贵
 * （~4.5 ms/格）；而它**只依赖本世界的静态气候**（表 + 种子），与海洋状态无关（v1 口径）。
 * ⟹ 按 (seed, 网格) 算一次、四季缓存（A0②：算一次、缓存）。
 *
 * <p>⚠ 计算期间临时清空 4 个 provider（SST/ICE/TATM/OCEAN_BASE），保证得到的是**气候态**陆面场，
 * 不随迭代中的海温漂移；结束后原样恢复。
 */
public final class LandColumn {
    private LandColumn() {}

    private static long key = Long.MIN_VALUE;
    private static double[][] field;

    /** 第 s 季的陆面柱净场（长度 nx*ny，湿格为 0）。首次调用会建场（~1–2 min/世界）。 */
    public static synchronized double[] season(OceanGrid g, int seed, int s) {
        long k = ((long) seed) * 1000003L + (long) g.nx * 31L + g.ny;
        k = k * 31L + Vegetation.configStamp();
        if (field == null || k != key || field[0].length != g.nx * g.ny) {
            field = build(g, seed);
            key = k;
        }
        return field[s];
    }

    private static double[][] build(OceanGrid g, int seed) {
        int nx = g.nx, ny = g.ny;
        int cell = StaticOceanProduction.CELL;
        int grad = 12_500;
        // 清空 provider：要的是气候态，不是当前迭代态
        Atmosphere.SstProvider sstP = Atmosphere.SST_PROVIDER;
        Atmosphere.IceProvider iceP = Atmosphere.ICE_PROVIDER;
        Atmosphere.TatmProvider tatmP = Atmosphere.TATM_PROVIDER;
        Object baseP = Atmosphere.OCEAN_BASE_PROVIDER;
        Atmosphere.SST_PROVIDER = null;
        Atmosphere.ICE_PROVIDER = null;
        Atmosphere.TATM_PROVIDER = null;
        Atmosphere.OCEAN_BASE_PROVIDER = null;
        try {
            double[][] out = new double[4][nx * ny];
            for (int s = 0; s < 4; s++) {
                double th = 2.0 * Math.PI * s / 4.0;
                double dec = Atmosphere.subsolarLat(th);
                for (int j = 0; j < ny; j++) {
                    double lat = g.latAt(j);
                    int z = (int) Math.round(g.zOf(j));
                    for (int i = 0; i < nx; i++) {
                        if (g.isWet(i, j)) continue;
                        int x = (int) Math.round(g.xOf(i));
                        double pmm = PrecipField.mmPerDay(x, z, seed, cell, th, grad);
                        double ta = Atmosphere.surfaceTemp(x, z, seed, cell, th);
                        double qa = PrecipField.qAir(ta);
                        double[] uv = Atmosphere.windAt(x, z, seed, cell, th, grad);
                        double wind = Math.hypot(uv[0], uv[1]);
                        double chv = Radiation.bulkCoeff(0.0, Math.hypot(wind, Atmosphere.eddyWindSpeed10m(lat, th)));
                        out[s][j * nx + i] = FtorColumn.landColumnAsrPlanet(lat, dec, ta, qa, chv, x, z, seed, cell, pmm);
                    }
                }
            }
            return out;
        } finally {
            Atmosphere.SST_PROVIDER = sstP;
            Atmosphere.ICE_PROVIDER = iceP;
            Atmosphere.TATM_PROVIDER = tatmP;
            Atmosphere.OCEAN_BASE_PROVIDER = (Atmosphere.OceanBaseProvider) baseP;
        }
    }
}