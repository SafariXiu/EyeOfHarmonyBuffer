package com.EyeOfHarmonyBuffer.sim.ocean;

/**
 * F2 L0 -> L1 海表通量接口（新，默认无实现）。
 *
 * <p>ADR-001：z 无限；所有方法使用原始 z，不做 z 周期回卷。
 * <p>单位：
 * <ul>
 *   <li>windStressX/Z: Pa；</li>
 *   <li>netHeatFluxWm2: W/m2，正 = 进入海洋；</li>
 *   <li>freshwaterFluxKgM2S: kg/(m2 s)，正 = 进入海洋（降水 - 蒸发）。</li>
 * </ul>
 *
 * <p>本接口只定义契约，不提供数值；实现必须来自 L0 大气/辐射，
 * 不得在此处硬编码地球表或拟合系数。
 */
public interface SeaSurfaceForcing {

    /** 海表风应力 x 分量（Pa）。 */
    double windStressX(int x, int z, double theta);

    /** 海表风应力 z 分量（Pa）。 */
    double windStressZ(int x, int z, double theta);

    /** 海表风矢量 u（m/s）；默认 0。只给冰漂移参数化用。 */
    default double windU(int x, int z, double theta) { return 0.0; }

    /** 海表风矢量 v（m/s）；默认 0。 */
    default double windV(int x, int z, double theta) { return 0.0; }

    /** 2026-11-22 (#4): advance a 1D ABL column after the ice step; default no-op. */
    default void advanceBoundaryLayer(int x, int z, double theta, double dt, double tsK, double qs) { }

    /** 完全稳态 P28：把 1D ABL 列直接解到 d/dt=0 的稳态（不推进时间）；默认 no-op。 */
    default void solveSteadyBoundaryLayer(int x, int z, double theta, double tsK, double qs) { }

    /**
     * P28 自洽闭合用：快照当前 1D 边界层状态；默认 null=实现不支持。
     * 详见 DiagnosticSeaSurfaceForcing 与 P28 季初重放逻辑。
     */
    default Object snapshotBoundaryLayer() { return null; }

    /** 恢复由 snapshotBoundaryLayer 取得的快照；实现不支持时为空操作。 */
    default void restoreBoundaryLayer(Object snapshot) { }

    /** 当前 ABL 与快照中共同存在的列的最大位温差 [K]；默认 0 = 不支持比较。 */
    default double boundaryLayerMaxThetaChange(Object snapshot) { return 0.0; }

    /** 把当前 ABL 向 snapshot 做欠松弛（仅共同列；只影响迭代路径）；默认空操作。 */
    default void relaxBoundaryLayer(Object snapshot, double newWeight) { }

    /** P28 年映射状态用：单列 ABL 廓线长度（theta,q,u,v × levels）；默认 0=不支持。 */
    default int boundaryLayerProfileSize() { return 0; }

    /** 读取一列 ABL 廓线；缺列时允许实现用 theta 气候态初始化。默认 null。 */
    default double[] packBoundaryLayerProfile(int x, int z, double theta) { return null; }

    /** 写入一列 ABL 廓线；默认空操作。 */
    default void unpackBoundaryLayerProfile(int x, int z, double theta, double[] profile) { }

    /**
     * ★★ 2026-11-28（修 bug，A3-④ 直接改对）：清空实现内部的记忆化。
     *
     * <p>为什么必须有：`DiagnosticSeaSurfaceForcing.atmo()` 的记忆化键只有 (x,z,θ)，
     * **不含 SST/冰 provider 的状态**（A6 那条「缓存键漏了输入」）。而 `AirSeaCoupling`
     * 每轮迭代都装新的 `SST_PROVIDER` 后重解，若不清记忆化，第 2 轮起看到的仍是第 1 轮的
     * 旧大气 ⟹ **海气耦合名存实亡**（实测：5 年 maxThick 8.236 m 未耦合 / 8.893 m 耦合，
     * 而清空后同一配置 **0.500 m**，差 16 倍）。
     *
     * <p>默认空实现 ⟹ 不改变任何现有实现的行为（逐位不变），只有换 provider 的调用方需要显式调用。
     */
    default void clearMemo() { }

    /**
     * ★★ 2026-12-14（性能）：只清 atmo() 的单条记忆化。
     *
     * <p>为什么不能直接用 clearMemo()：它会把边界层（每列状态）一起清空，
     * 而 P23 的物理依赖边界层在季节内连续演化。
     *
     * <p>为什么需要它：iceSurfaceFlux 的 24 次二分会用同一个 (x,z,θ) 反复调
     * netHeatFluxWm2 ⟹ atmo() 里的 surfaceTemp/windAt 被重复计算 26 次。
     * 二分内部冰/边界层状态不变，所以这 26 次可以复用同一次 atmo 结果；
     * 每次二分入口调本方法即可保证"缓存键包含全部输入"（A6）。
     */


    /** 净热通量（W/m2，正 = 进入海洋）。 */
    double netHeatFluxWm2(int x, int z, double theta, double sstK);

    /** 带冰覆盖率的最小扩展；默认退化为无冰。 */
    default double netHeatFluxWm2(int x, int z, double theta, double sstK, double iceFraction) {
        return netHeatFluxWm2(x, z, theta, sstK);
    }

    /** 带【冰厚】的扩展；默认退化为 5 参数（旧实现逐位不变）。 */
    default double netHeatFluxWm2(int x, int z, double theta, double sstK, double iceFraction, double iceThicknessM) {
        return netHeatFluxWm2(x, z, theta, sstK, iceFraction);
    }

    /** 带【雪厚】的扩展；默认退化为 6 参数（旧实现逐位不变）。 */
    default double netHeatFluxWm2(int x, int z, double theta, double sstK, double iceFraction,
                                  double iceThicknessM, double snowThicknessM) {
        return netHeatFluxWm2(x, z, theta, sstK, iceFraction, iceThicknessM);
    }

    /** 带【融池面积分数】的扩展；默认退化为 7 参数（旧实现逐位不变）。 */
    default double netHeatFluxWm2(int x, int z, double theta, double sstK, double iceFraction,
                                  double iceThicknessM, double snowThicknessM, double pondFraction) {
        return netHeatFluxWm2(x, z, theta, sstK, iceFraction, iceThicknessM, snowThicknessM);
    }

    /**
     * ★★ 2026-12-14（性能 + 物理口径）：**大气快照**。
     *
     * <p>为什么必须有：冰面温度二分（iceSurfaceFlux，24 次迭代 + 2 次端点）用的是
     * 同一时刻的大气；但每次求通量都会重新调 atmo() ⟹ 一次二分算 26 遍大气。
     * 而 atmo() **不是纯函数**（依赖正在演化的边界层/大气状态），所以它不能缓存 ——
     * 只能在**二分入口快照一次**，把这份快照用于该次二分的全部 26 次求值。
     * 这同时更符合物理：一次冰面温度求解期间，大气不该演化 26 次。
     *
     * @return 实现自定义的不透明句柄；null = 不支持快照（调用方退回普通路径）
     */
    default Object atmSnapshot(int x, int z, double theta) { return null; }

    /** 用快照求 8 参数净热通量；默认退化为普通调用（旧实现逐位不变）。 */
    default double netHeatFluxWm2Snap(Object snap, int x, int z, double theta, double sstK,
                                      double iceFraction, double iceThicknessM,
                                      double snowThicknessM, double pondFraction) {
        return netHeatFluxWm2(x, z, theta, sstK, iceFraction, iceThicknessM, snowThicknessM, pondFraction);
    }

    /** 短波（W/m2）；默认 0，由具体实现覆盖。 */
    default double shortwaveWm2(int x, int z, double theta, double sstK) { return 0.0; }

    /**
     * ★ 2026-11-20（B 取证）：表面净通量的**分项** [Qsw, Qlw, Qsen, Qlat]（W/m²，同
     * {@link com.EyeOfHarmonyBuffer.sim.atmos.Radiation#components} 口径，Qnet = Qsw−Qlw−Qsen−Qlat）。
     *
     * <p>默认 null = 实现不提供；调用方必须判空（不得用假 0 顶替）。
     * 用途：把「全球表面通量 +10.8 W/m²」拆开，定位是长波、感热还是潜热。
     */
    default double[] surfaceFluxComponents(int x, int z, double theta, double sstK,
                                           double iceFraction) {
        return null;
    }

    /** 带实际冰厚/雪厚/融池的表面分项 [Qsw, Qlw, Qsen, Qlat]；默认 null = 不提供。 */
    default double[] surfaceFluxComponents(int x, int z, double theta, double sstK,
                                           double iceFraction, double iceThicknessM,
                                           double snowThicknessM, double pondFraction) {
        return null;
    }

    /**
     * ★ 2026-11-20（B 取证）：驱动表面通量的**空气状态** [ta(K), qa(kg/kg), chv(kg/m²/s)]。
     * 默认 null = 不提供。用途：核对 `LH = chv*(qSat(Ts)-qa)*L` 里到底是 chv 小还是 qa 太饱和。
     */
    default double[] airState(int x, int z, double theta) { return null; }

    /** 淡水通量（kg/(m2 s)，正 = 进入海洋）。 */
    double freshwaterFluxKgM2S(int x, int z, double theta, double sstK);

    /**
     * 降雪率（m/s 水当量，正 = 落到冰面/海面）。默认 0；Stage B 的生产实现
     * 用总降水 × 温度分配。降雪不再同时作为海洋淡水，需从 freshwaterFlux 中扣除。
     */
    default double snowfallMperS(int x, int z, double theta) { return 0.0; }
}
