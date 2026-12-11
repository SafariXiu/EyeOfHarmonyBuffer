package com.EyeOfHarmonyBuffer.sim.ocean.staticcore;

import com.EyeOfHarmonyBuffer.sim.ocean.SeaSurfaceForcing;

/**
 * Standard 5-category ice thickness distribution (ITD) skeleton.
 *
 * <p>This is the Phase 2c structure: area/volume/snow per thickness category, instead
 * of forcing frazil into one bulk ice state. It is deliberately not wired into the
 * production path yet. The category bounds are a numerical discretization (CICE-like
 * 0.1/0.3/0.7/1.5 m); they are not physical constants and can be revisited.
 *
 * <p>Units: area is grid-cell fraction; volume is grid-cell mean ice volume (m);
 * snow is grid-cell mean snow volume (m snow). Ice thickness in a category is
 * h = volume / max(area, eps).
 */
public final class IceThicknessDistribution {

    public static final int NCAT = 5;
    public static final double[] BOUNDS = {0.0, 0.1, 0.3, 0.7, 1.5, Double.POSITIVE_INFINITY};
    public static final double EPS = 1.0e-12;
    /** A-1: minimum thickness of new frazil ice [m] (CICE ice_therm_itd.F90: hfrazilmin = 0.05). */
    public static final double H_FRAZIL_MIN = 0.05;

    public final double[][] area;    // [cat][js]
    public final double[][] volume;  // [cat][js]
    public final double[][] snow;    // [cat][js]
    private final double[] remapA = new double[NCAT];
    private final double[] remapV = new double[NCAT];
    private final double[] remapS = new double[NCAT];
    private final int n2;
    /** True once categories have been populated from the bulk state. */
    public boolean initialized = false;

    public IceThicknessDistribution(OceanGrid g) {
        n2 = g.nx * g.ny;
        area = new double[NCAT][n2];
        volume = new double[NCAT][n2];
        snow = new double[NCAT][n2];
    }

    /** Rebuild categories from the existing bulk state. */
    public void initFromState(OceanState st) {
        clear();
        OceanGrid g = st.grid;
        for (int j = 0; j < g.ny; j++) {
            for (int i = 0; i < g.nx; i++) {
                if (!g.isWet(i, j)) continue;
                int js = j * g.nx + i;
                double a = Math.max(0.0, Math.min(1.0, st.iceFraction[js]));
                double v = Math.max(0.0, st.iceThickness[js]);
                if (a <= EPS || v <= EPS) continue;
                double h = v / a;
                int c = category(h);
                area[c][js] += a;
                volume[c][js] += v;
                snow[c][js] += Math.max(0.0, st.snowThickness[js]);
            }
        }
        initialized = true;
    }

    /**
     * ★ 2026-12-11（P21-b）：把本格**所有档**的冰体积按 {@code frac}（0..1）缩放，保持档位分布形状。
     *
     * <p>为什么需要：{@code meltIceFromSurfaceHeat} 是**只改 bulk 冰厚**的物理步（对流掺上来的热量
     * 先融冰），而 PHASE2 生产路径的冰真值在 {@code st.itd.volume[]}；下一次
     * {@code itd.transport} 结尾的 {@link #syncToState} 会用档位总和**覆盖** bulk
     * ⟹ 底部融化被静默撤销，可它的淡水/盐通量已经记进账 ⟹ 海洋凭空多一份融水、少一份盐。
     * 实测（探针 ICESALT，1×36×15）：块内账目逐位相等，块后每季凭空少 1.4–3.3 m 冰。
     *
     * <p>缩放而不是 {@link #initFromState}：后者会把整格冰塞进**一个**档，抹掉分布。
     */
    public void scaleVolume(int js, double frac) {
        if (!(frac > 0.0)) return;
        double keep = Math.max(0.0, 1.0 - frac);
        for (int c = 0; c < NCAT; c++) {
            volume[c][js] *= keep;
            if (volume[c][js] <= EPS) {
                volume[c][js] = 0.0;
                area[c][js] = 0.0;   // 不变量：a>0 ⟺ h>0
            }
        }
    }

    /**
     * ★ 2026-12-11（P21-b）：把 **bulk 冰厚** 与 **各档体积** 对齐（按比例缩放，保持分布形状）。
     *
     * <p>为什么必须有这一步：PHASE2 生产路径有两处会写冰体积 —— ① {@code phase2SurfaceStep}
     * → {@link #thermoStep}（走档位）；② 第二个格点循环里的核化 / 过冷增长 / 侧向融化（**只写 bulk**）。
     * 而 {@link #transport} 读的是**档位**、结尾 {@link #syncToState} 又把档位总和写回 bulk
     * ⟹ ② 的那些变化在输运时被**静默覆盖**（它们对应的淡水/盐通量却已经记进账）。
     *
     * <p>实测（探针 ICESALT，1×36×15，-Deoh.iceledger）：块内 rec==true 逐位相等；
     * {@code afterMelt} 仍相等；**{@code afterTransport} 每季凭空少 1.4–3.3 m 冰** ⟹ 就是这个覆盖。
     *
     * <p>缩放而不是 {@link #initFromState}：后者把整格冰塞进一个档，抹掉厚度分布。
     */
    public void reconcileToBulk(OceanState st) {
        if (!initialized) return;
        OceanGrid g = st.grid;
        for (int j = 1; j < g.ny - 1; j++)
            for (int i = 0; i < g.nx; i++) {
                if (!g.isWet(i, j)) continue;
                int js = j * g.nx + i;
                double tot = totalVolume(js);
                double bulk = Math.max(0.0, st.iceThickness[js]);
                if (tot > EPS) {
                    double k = bulk / tot;
                    if (Math.abs(k - 1.0) > 1.0e-12) {
                        for (int c = 0; c < NCAT; c++) {
                            volume[c][js] *= k;
                            if (volume[c][js] <= EPS) {
                                volume[c][js] = 0.0;
                                area[c][js] = 0.0;   // 不变量：a>0 ⟺ h>0
                            }
                        }
                    }
                } else if (bulk > EPS) {
                    // 新冰（核化）只进了 bulk：按 A-1 的面积律放进最薄档。
                    double a = Math.max(0.0, Math.min(1.0,
                            AdvectionDiffusionSolver.iceAreaFromVolume(bulk)));
                    int c = category(a > EPS ? bulk / a : bulk);
                    area[c][js] += a;
                    volume[c][js] += bulk;
                }
                // ★ 2026-12-11（P21-c）：面积也按 bulk 对齐，否则下一次 syncToState 会把
                //   bulk 的 iceFraction（例如"年平均口径"那一次写回）覆盖成上一季的档位面积。
                double aTot = totalArea(js);
                double aBulk = Math.max(0.0, Math.min(1.0, st.iceFraction[js]));
                if (aTot > EPS && aBulk > EPS) {
                    double ka = aBulk / aTot;
                    if (Math.abs(ka - 1.0) > 1.0e-12) {
                        for (int c = 0; c < NCAT; c++) area[c][js] *= ka;
                    }
                }
            }
    }

    public void clear() {
        initialized = false;
        for (int c = 0; c < NCAT; c++) {
            java.util.Arrays.fill(area[c], 0.0);
            java.util.Arrays.fill(volume[c], 0.0);
            java.util.Arrays.fill(snow[c], 0.0);
        }
    }

    public int category(double h) {
        if (!(h > 0.0)) return 0;
        for (int c = 0; c < NCAT; c++) {
            if (h < BOUNDS[c + 1]) return c;
        }
        return NCAT - 1;
    }

    public double totalArea(int js) {
        double s = 0.0;
        for (int c = 0; c < NCAT; c++) s += area[c][js];
        return s;
    }

    public double totalVolume(int js) {
        double s = 0.0;
        for (int c = 0; c < NCAT; c++) s += volume[c][js];
        return s;
    }

    public double totalSnow(int js) {
        double s = 0.0;
        for (int c = 0; c < NCAT; c++) s += snow[c][js];
        return s;
    }

    /** Write totals back to the bulk state (single-category coupling). */
    public void syncToState(OceanState st) {
        OceanGrid g = st.grid;
        for (int j = 0; j < g.ny; j++) {
            for (int i = 0; i < g.nx; i++) {
                if (!g.isWet(i, j)) continue;
                int js = j * g.nx + i;
                double a = totalArea(js);
                if (a > 1.0) {
                    // ★ 2026-11-21（#4 底层审查）：面积是几何量；体积/雪是质量/能量。
                    // 面积 >1 时只能把面积归一到 1（cap area + retain mass），
                    // 绝不能把 volume/snow 一起缩放，否则静默丢质量。
                    // 完整的机械重分布 ψ 在后续步骤补；这里只修质量守恒 bug。
                    double inv = 1.0 / a;
                    for (int c = 0; c < NCAT; c++) {
                        area[c][js] *= inv;
                    }
                    a = 1.0;
                }
                st.iceFraction[js] = Math.max(0.0, Math.min(1.0, a));
                st.iceThickness[js] = Math.max(0.0, totalVolume(js));
                st.snowThickness[js] = Math.max(0.0, totalSnow(js));
            }
        }
    }

    /**
     * Add frazil volume to the thinnest category. The new area is the remaining
     * open-water fraction; no reference thickness is used. Returns the volume created.
     */
    public double addFrazil(int js, double dm) {
        if (!(dm > 0.0)) return 0.0;
        double open = Math.max(0.0, 1.0 - totalArea(js));
        if (open <= EPS) return 0.0;
        // A-1 (2026-12-02): area grows continuously with the volume created:
        //   dA = dm / H_FRAZIL_MIN  (capped by the open-water fraction), as in CICE
        //   ai0new = min(aice0, vi0new/hfrazilmin). The old code filled the whole
        //   open-water area at once, making the year map discontinuous.
        double dA = Math.min(open, dm / H_FRAZIL_MIN);
        area[0][js] += dA;
        volume[0][js] += dm;
        return dm;
    }

    /** Largest absolute difference between category totals and the bulk state. */
    public double conservationError(OceanState st) {
        double err = 0.0;
        OceanGrid g = st.grid;
        for (int j = 0; j < g.ny; j++) {
            for (int i = 0; i < g.nx; i++) {
                if (!g.isWet(i, j)) continue;
                int js = j * g.nx + i;
                err = Math.max(err, Math.abs(totalArea(js) - st.iceFraction[js]));
                err = Math.max(err, Math.abs(totalVolume(js) - st.iceThickness[js]));
                err = Math.max(err, Math.abs(totalSnow(js) - st.snowThickness[js]));
            }
        }
        return err;
    }

    /**
     * Standard per-category zero-layer thermodynamics for one grid cell.
     * The caller owns the open-water/ML part and the salt/freshwater totals.
     */
    public void thermoStep(OceanState st, SeaSurfaceForcing f, double theta,
                           double dt, double tf, int i, int j, int js) {
        OceanGrid g = st.grid;
        int x = (int) Math.round(g.xOf(i));
        int z = (int) Math.round(g.zOf(j));
        double dVsum = 0.0;   // 本步该格的总体积变化（融池的水源）
        for (int c = 0; c < NCAT; c++) {
            double a = area[c][js];
            if (a <= EPS) continue;
            double v = volume[c][js];
            double h = v / a;
            double hs = snow[c][js] / a;
            double qAtTf = f.netHeatFluxWm2(x, z, theta, tf, 1.0, h);
            double dV;
            if (qAtTf > 0.0) {
                double qIce = qAtTf;
                if (snow[c][js] > 0.0 && hs > 0.0) {
                    double dSnow = Math.min(snow[c][js],
                            qAtTf * dt * a / (OceanConstants.RHO_SNOW * OceanConstants.L_FUSION));
                    snow[c][js] -= dSnow;
                    if (dSnow > 0.0) {
                        st.snowMeltFlux[js] += dSnow * OceanConstants.RHO_SNOW / dt;
                        AdvectionDiffusionSolver.LAST_SNOW_MELT_KG += dSnow * OceanConstants.RHO_SNOW;
                        qIce -= dSnow * OceanConstants.RHO_SNOW * OceanConstants.L_FUSION / (dt * a);
                    }
                }
                dV = -Math.max(0.0, qIce) * dt
                        / (OceanConstants.RHO_ICE * OceanConstants.L_FUSION) * a;
            } else {
                double pond = AdvectionDiffusionSolver.MELT_POND_CESM_ON
                        ? st.meltPondArea[js] / Math.max(a, 1.0e-9) : 0.0;
                double qs = AdvectionDiffusionSolver.iceSurfaceFlux(f, theta, x, z,
                        tf, h, 1.0, hs, pond);
                if (AdvectionDiffusionSolver.D3_ICE_ATMOS_ON) {
                    st.iceSurfaceTemp[js] = AdvectionDiffusionSolver.LAST_ICE_SURFACE_TEMP;
                }
                dV = qs * dt
                        / (OceanConstants.RHO_ICE * OceanConstants.L_FUSION) * a;
            }
            if (i == TRACE_I && j == TRACE_J) {
                TRACE_QSUM += qAtTf * dt;
                TRACE_DVSUM += dV;
                TRACE_MAXH = Math.max(TRACE_MAXH, v / Math.max(EPS, a));
                TRACE_SNOWMAX = Math.max(TRACE_SNOWMAX, snow[c][js] / Math.max(EPS, a));
                TRACE_N++;
            }
            // ★ 2026-12-11（P24）：把零层热力步的收支拆成两项（只写不读）。
            if (dV > 0.0) AdvectionDiffusionSolver.LAST_ITD_CONDGROW_M += dV;
            else AdvectionDiffusionSolver.LAST_ITD_SURFMELT_M += -dV;
            v += dV;
            dVsum += dV;
            if (v <= 0.0 || a <= EPS) {
                area[c][js] = 0.0;
                volume[c][js] = 0.0;
                if (snow[c][js] > 0.0) {
                    st.snowMeltFlux[js] += snow[c][js] * OceanConstants.RHO_SNOW / dt;
                    AdvectionDiffusionSolver.LAST_SNOW_MELT_KG += snow[c][js] * OceanConstants.RHO_SNOW;
                }
                snow[c][js] = 0.0;
            } else {
                volume[c][js] = v;
            }
            // snow -> ice conversion when snow load exceeds freeboard (mass-conserving)
            if (v > 0.0 && a > EPS && snow[c][js] > 0.0) {
                double hh = v / a;
                double freeboard = Math.max(0.0,
                        hh * (OceanConstants.RHO_REF - OceanConstants.RHO_ICE)
                                / OceanConstants.RHO_REF);
                double hsNow = snow[c][js] / a;
                if (hsNow > freeboard) {
                    double excess = hsNow - freeboard;
                    double snowVol = excess * a;
                    snow[c][js] -= snowVol;
                    volume[c][js] += snowVol * OceanConstants.RHO_SNOW / OceanConstants.RHO_ICE;
                    AdvectionDiffusionSolver.LAST_SNOW_ICE_KG += snowVol * OceanConstants.RHO_SNOW;
                }
            }
        }
        // Lateral melt is applied by FloeSizeDistribution after thermoStep.
        if (ITD_REMAP_ON) remapCategories(js);
        // ★ 2026-12-07（A0-③⑤）：融池更新放在**它被读取的同一个方法**里（见上方 pond 变量），
        //   这样「读得到、不演化」在结构上不可能再发生。旧分支（!PHASE2）也走同一个入口。
        double aTot = totalArea(js), vTot = totalVolume(js);
        double tsfcPond = Double.isFinite(st.iceSurfaceTemp[js]) ? st.iceSurfaceTemp[js] : tf;
        double meltRate = (aTot > 1.0e-9 && dt > 0.0)
                ? Math.max(0.0, -dVsum) / aTot / dt : 0.0;
        AdvectionDiffusionSolver.updateMeltPond(st, js, aTot, vTot, tsfcPond, meltRate, 0.0, dt);
    }

    /**
     * 一阶守恒厚度重映射：每个类别的 mean h = V/A 落到新的厚度 bin；
     * area/volume/snow 一起搬，总量严格守恒。默认不调用（ITD_REMAP_ON=false）。
     */
    public void remapCategories(int js) {
        for (int c = 0; c < NCAT; c++) { remapA[c] = 0.0; remapV[c] = 0.0; remapS[c] = 0.0; }
        for (int c = 0; c < NCAT; c++) {
            double a = area[c][js];
            if (a <= EPS) continue;
            double v = volume[c][js];
            double h = v / a;
            int t = category(h);
            remapA[t] += a;
            remapV[t] += v;
            remapS[t] += snow[c][js];
        }
        for (int c = 0; c < NCAT; c++) {
            area[c][js] = remapA[c];
            volume[c][js] = remapV[c];
            snow[c][js] = remapS[c];
        }
    }

    /** Remap all wet cells (used after transport when ITD_REMAP_ON). */
    public void remapAll(OceanState st) {
        OceanGrid g = st.grid;
        for (int j = 1; j < g.ny - 1; j++) {
            for (int i = 0; i < g.nx; i++) {
                if (!g.isWet(i, j)) continue;
                remapCategories(j * g.nx + i);
            }
        }
    }

    /**
     * Transport each category with the existing single-category upwind transport.
     * This is a transition implementation: it reuses transportIce per category and
     * then syncs totals; it is not a full ridging/remapping scheme.
     */
    public void transport(OceanState st, SeaSurfaceForcing f, double theta, double dt) {
        LAST_AREA_BEFORE = 0.0; LAST_AREA_AFTER = 0.0;
        LAST_RIDGE_LOST = 0.0; LAST_RIDGE_VOL = 0.0; LAST_RIDGE_COUNT = 0L;
        LAST_RIDGE_AREA_IN = 0.0; LAST_RIDGE_AREA_OUT = 0.0;
        LAST_RIDGE_VOL_IN = 0.0; LAST_RIDGE_VOL_OUT = 0.0;
        LAST_RIDGE_PREV_IN = 0.0; LAST_RIDGE_PREV_OUT = 0.0;
        LAST_RIDGE_ORPHAN_VOL = 0.0; LAST_RIDGE_ORPHAN = 0L;
        int n = st.iceFraction.length;
        double[] areaBefore = null;
        double[] volBefore = null;
        if (RIDGING_ON) {
            areaBefore = new double[n];
            volBefore = new double[n];
            for (int js = 0; js < n; js++) { areaBefore[js] = totalArea(js); volBefore[js] = totalVolume(js); }
        }
        if (!st.fsd.initialized) st.fsd.initFromState(st);
        for (int c = 0; c < NCAT; c++) {
            for (int js = 0; js < n; js++) {
                st.iceFraction[js] = area[c][js];
                st.iceThickness[js] = volume[c][js];
                st.snowThickness[js] = snow[c][js];
            }
            AdvectionDiffusionSolver.transportIce(st.grid, st, f, theta, dt);
            for (int js = 0; js < n; js++) {
                area[c][js] = st.iceFraction[js];
                volume[c][js] = st.iceThickness[js];
                snow[c][js] = st.snowThickness[js];
            }
        }
        for (int js = 0; js < n; js++) LAST_AREA_BEFORE += areaBefore == null ? 0.0 : areaBefore[js];
        for (int js = 0; js < n; js++) LAST_AREA_AFTER += totalArea(js);
        // Ridging must use the area loss *before* syncToState caps total area;
        // otherwise the cap loss and the ridging loss double-count.
        // ★★ 2026-12-07（读完 transportIce 之后的裁决）：**ITD 层不做第二套 ridging**。
        //
        // 原因：脊化（面积开阖 + 体积保留）**已经**在 {@code AdvectionDiffusionSolver.transportIce}
        // 里实现了，而且是正确的三连闭合：
        //   areaAfterRidging / areaAfterConvergence / areaAfterVolumeConvergence，
        // 每个的注释都写明"**体积/雪由调用方保留**"⟹ 面积缩小、体积不动 ⟹ 厚度上升。
        //
        // 这里如果再来一次，就是**同一份物理算两遍**：面积被扣两次（本类原 redistribute），
        // 或者体积被堆两次（本类的 ridgeVolume）。两者都破坏守恒——实测：
        //   · redistribute 版：面积重复扣减，drop ≠ LOST（4/5 种子不通过）
        //   · ridgeVolume 版：每年凭空造冰 +0.9%～+1.9%（ASSERT-2 抓到）
        //
        // 所以：{@code RIDGING_ON} 恒为 false；ITD 只负责"多档容器 + 档间重映射"（ITD_REMAP_ON），
        // 不负责脊化。脊化的唯一入口是 transportIce 的面积闭合。
        if (RIDGING_ON && areaBefore != null) {
            for (int js = 0; js < n; js++) {
                double lost = areaBefore[js] - totalArea(js);
                if (lost > EPS) { st.fsd.reconcile(st, js); st.fsd.breakup(js, lost); }
            }
        }
        syncToState(st);
        for (int js = 0; js < n; js++) st.fsd.reconcile(st, js);
    }

    /**
     * ★ 2026-11-20（P3）：机械重分布（ridging）—— Thorndike et al. (1975) 的 ψ(g) 的**体块实现**。
     *
     * <p>物理：冰盖**辐聚**时面积减少而体积保留 ⟹ 剩下的冰必须变厚。本方法把损失的面积
     * {@code dArea} 从**最薄的类别**里扣掉（这些冰被压碎、并入厚冰），把对应的体积
     * **全部并入最厚的非空类别**（不增加它的面积）⟹ 该类别厚度上升。
     *
     * <p>守恒：面积恰好减少 {@code dArea}；**体积严格守恒**（扣除的体积 = 加入的体积）。
     * 这与 Thorndike 1975 的 ψ 在「只保留 ridging 模态、无热力源汇」时一致；
     * 与 Lipscomb (2001) 的 remapping 相比，这里不做跨类别的重映射（5 类粗分档下重映射的
     * 数值扩散大于物理增益），只做「薄 → 厚」的体积转移。
     *
     * <p>默认不启用（由 {@link #RIDGING_ON} 控制）；关闭时本方法不被调用 ⟹ 逐位不变。
     *
     * @param js    网格单元
     * @param dArea 因辐聚损失的冰面积（>0，单位：格子比例）
     * @return 被转移的体积（m，诊断用）
     */
    /**
     * ★ 2026-12-07（A0-① 修复）：**辐聚只堆体积，不扣面积**。
     *
     * <p>物理（Thorndike 1975）：辐聚减少的是**面积**（由输运负责），体积必须留在格内
     * ——输运带走的 `dVol` 要原样堆到最厚的非空档，使平均厚度上升。
     *
     * <p>不变量：
     * <ul>
     *   <li>面积**不变**（本方法一行都不改 {@code area[][]}）；</li>
     *   <li>体积严格守恒（只做加法）；</li>
     *   <li>格内已无冰时不静默丢体积，记账到 {@link #LAST_RIDGE_ORPHAN_VOL} 供测试报警。</li>
     * </ul>
     *
     * @param js   网格单元
     * @param dVol 输运从这个格带走的体积（m，>0）
     * @param dArea 输运从这个格带走的面积（仅用于诊断/长度守恒的校核）
     * @return 实际堆回去的体积
     */
    public double ridgeVolume(int js, double dVol, double dArea) {
        if (!(dVol > 0.0)) return 0.0;
        int top = -1;
        for (int c = NCAT - 1; c >= 0; c--) if (area[c][js] > EPS) { top = c; break; }
        if (top < 0) {
            // 格内已经没有冰了：体积无处可放。这不该发生（都空了说明输运把体积也搬走了，
            // 那 lostV 应当≈0）。记账，不许静默吞掉。
            LAST_RIDGE_ORPHAN_VOL += dVol;
            LAST_RIDGE_ORPHAN++;
            return 0.0;
        }
        LAST_RIDGE_AREA_IN += totalArea(js);
        LAST_RIDGE_VOL_IN += totalVolume(js);
        LAST_RIDGE_COUNT++;
        LAST_RIDGE_LOST += dArea;
        volume[top][js] += dVol;
        LAST_RIDGE_VOL += dVol;
        LAST_RIDGE_AREA_OUT += totalArea(js);
        LAST_RIDGE_VOL_OUT += totalVolume(js);
        return dVol;
    }

    /** @deprecated 2026-12-07：会**重复扣面积**（输运已扣过一次）。保留仅供历史对照，勿调用。 */
    @Deprecated
    public double redistribute(int js, double dArea) {
        if (!(dArea > 0.0)) return 0.0;
        double aTot = totalArea(js);
        if (aTot <= EPS) return 0.0;
        // 守恒审计（2026-12-07）：入口/出口的体积与面积，供 RIDGETEST 核对。
        LAST_RIDGE_AREA_IN += aTot;
        LAST_RIDGE_VOL_IN += totalVolume(js);
        double take = Math.min(dArea, aTot);
        LAST_RIDGE_LOST += take;
        LAST_RIDGE_COUNT++;
        double removedVol = 0.0;
        double removedSnow = 0.0;
        double removedArea = 0.0;
        double left = take;
        for (int c = 0; c < NCAT && left > EPS; c++) {
            double a = area[c][js];
            if (a <= EPS) continue;
            double da = Math.min(a, left);
            double h = volume[c][js] / a;
            double ds = da * (snow[c][js] / a);
            area[c][js] = a - da;
            double dv = da * h;
            volume[c][js] -= dv;
            snow[c][js] -= ds;
            removedVol += dv;
            removedSnow += ds;
            removedArea += da;
            left -= da;
            if (area[c][js] <= EPS) {
                // ★ 2026-12-07（守恒修复）：清零时必须把**残余体积**并进 removedVol，
                //   否则 category 被"抹平"时那一点体积凭空消失（面积被丢弃、体积也必须被搬运）。
                removedSnow += snow[c][js];
                removedVol += volume[c][js];
                area[c][js] = 0.0;
                volume[c][js] = 0.0;
                snow[c][js] = 0.0;
            }
        }
        // 并入最厚的非空类别；若全空，则把面积与体积放回第 0 类（保守退化）
        int top = -1;
        for (int c = NCAT - 1; c >= 0; c--) if (area[c][js] > EPS) { top = c; break; }
        if (top < 0) {
            area[0][js] += removedArea;
            volume[0][js] += removedVol;
            snow[0][js] += removedSnow;
        } else {
            volume[top][js] += removedVol;
            snow[top][js] += removedSnow;
        }
        LAST_RIDGE_VOL += removedVol;
        LAST_RIDGE_AREA_OUT += totalArea(js);
        LAST_RIDGE_VOL_OUT += totalVolume(js);
        return removedVol;
    }

    /** 是否启用 ridging（默认 false ⟹ 不改变任何现有行为）。 */
    // ★ 2026-12-07：作为**世界设定**登记（World.ICE_RIDGING，默认 false，待漂移场验证后再开）。
    public static boolean RIDGING_ON = com.EyeOfHarmonyBuffer.sim.world.World.ICE_RIDGING;
    public static double LAST_AREA_BEFORE = 0.0, LAST_AREA_AFTER = 0.0;
    public static double LAST_RIDGE_LOST = 0.0, LAST_RIDGE_VOL = 0.0;
    /** 守恒审计（2026-12-07）：ridging 前后累计的面积/体积。 */
    public static double LAST_RIDGE_AREA_IN = 0.0, LAST_RIDGE_AREA_OUT = 0.0;
    public static double LAST_RIDGE_VOL_IN = 0.0, LAST_RIDGE_VOL_OUT = 0.0;
    /** 输运前 / 辐聚后的体积（必须相等：辐聚只是把输运带走的体积堆回去）。 */
    public static double LAST_RIDGE_PREV_IN = 0.0, LAST_RIDGE_PREV_OUT = 0.0;
    /** 格内无冰却还有体积可堆 ⟹ 静默丢冰；必须为 0。 */
    public static double LAST_RIDGE_ORPHAN_VOL = 0.0;
    public static long LAST_RIDGE_ORPHAN = 0L;
    public static long LAST_RIDGE_COUNT = 0L;
    public static int TRACE_I = -1, TRACE_J = -1;
    public static double TRACE_QSUM = 0.0, TRACE_DVSUM = 0.0, TRACE_MAXH = 0.0, TRACE_SNOWMAX = 0.0;
    public static long TRACE_N = 0L;

    /**
     * ★ 2026-11-21（#4 步骤②）：热力改变厚度后做**厚度空间守恒重映射**
     * （一阶 donor-cell；CICE/Lipscomb 的线性 remap 后续可替换）。
     * 默认 false ⟹ Phase2 路径逐位不变。
     */
    // ★ 2026-12-07（世界定义 v1）：热力重映射成为默认（World.ICE_ITD_REMAP）。
    public static boolean ITD_REMAP_ON = com.EyeOfHarmonyBuffer.sim.world.World.ICE_ITD_REMAP;

    /** Apply an area loss to all categories proportionally (FSD lateral melt). */
    public void applyLateralLoss(int js, double lossArea) {
        if (!(lossArea > 0.0)) return;
        double a = totalArea(js);
        if (a <= EPS) return;
        double f = Math.max(0.0, 1.0 - lossArea / a);
        for (int c = 0; c < NCAT; c++) {
            area[c][js] *= f;
            volume[c][js] *= f;
            snow[c][js] *= f;
        }
    }

    /** Remove up to dm of ice volume, starting at the thinnest category. */
    public double meltVolume(int js, double dm) {
        double left = Math.max(0.0, dm);
        double removed = 0.0;
        for (int c = 0; c < NCAT && left > 0.0; c++) {
            double v = volume[c][js];
            if (v <= 0.0) continue;
            double take = Math.min(v, left);
            volume[c][js] = v - take;
            left -= take;
            removed += take;
            if (volume[c][js] <= EPS) {
                area[c][js] = 0.0;
                volume[c][js] = 0.0;
                snow[c][js] = 0.0;
            }
        }
        return removed;
    }
}
