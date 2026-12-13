package com.EyeOfHarmonyBuffer.client.hub.gl;

/**
 * 批处理的着色器源码。
 *
 * <p>单独拆出来，是为了让 {@link HubGlBatch} 只留"缓冲与状态"的逻辑 ——
 * 它原本将近 500 行，其中 120 行是这两段 GLSL。
 *
 * <h3>顶点着色器做什么</h3>
 * 把设计坐标 + 图层深度做<b>倾斜 + 透视</b>，再换算成 NDC：
 * <pre>
 *   p  = (xy - pivot, z * depthGain)          // 抬到三维
 *   q  = 绕 X 轴倾斜 θ                        // 低头看
 *   k  = focal / (camDist - q.z)              // 透视缩放（焦距固定，所以相机距离能改整体大小）
 *   ndc = ((offset + q.xy * k * scale) / frame) * 2 - 1
 * </pre>
 *
 * <h3>片元着色器做什么</h3>
 * <ol>
 *   <li>两个<b>布局空间</b>的蒙版：矩形（右列视口）与半平面（斜切分界）</li>
 *   <li>圆角矩形走距离场（SDF）：实心 / 描边环，都带 1px 抗锯齿</li>
 *   <li>没有 SDF 数据时直接输出顶点色（任意四边形、线段等）</li>
 * </ol>
 *
 * <p><b>注意</b>：透视公式有<b>四份</b>拷贝，必须同步修改：
 * <ol>
 *   <li>本类的 {@code VS}（几何）；</li>
 *   <li>{@code HubGlBatch.project}（文字投影）；</li>
 *   <li>{@code HubGlBatch.unproject}（命中反投影）；</li>
 *   <li>{@code HubGlQuad.VS}（地图圆盘）—— 它还额外用 {@code w = 1/k} 做透视校正插值，
 *       漏了这条贴图就会被仿射拉伸（见交接说明 §十）。</li>
 * </ol>
 */
public final class HubGlBatchShader {

    private HubGlBatchShader() {}

    /**
     * 设计空间 → NDC 的<b>公共投影</b>：几何、文字、地图圆盘的着色器共用这一段。
     *
     * <p>它把"倾斜 + 透视"的定义收敛到<b>一处</b>：以前 {@code HubGlBatch.VS}、
     * {@code HubGlQuad.VS} 各抄一份，改一处漏一处就会让地图和别的图元错位
     * （交接说明 §十 那次"偏 24 格"就是这个家族的另一个成员造成的）。
     *
     * <p>{@code kOut} 返回该点的透视缩放系数。绝大多数图元用不到它，
     * 但<b>贴图类</b>图元（地图圆盘）必须用它做 {@code w = 1/k} 的透视校正插值 ——
     * 否则 UV 会按仿射插值，贴图被"线性拉伸"在斜视平面上。
     *
     * <p>引用它的着色器<b>不要</b>再自己声明这 8 个 uniform，否则 GLSL 会报重复声明。
     */
    public static final String PROJECT = String.join("\n",
        "uniform vec2 uOffset;",
        "uniform float uScale;",
        "uniform vec2 uFrame;",
        "uniform vec2 uPivot;",
        "uniform float uTilt;",
        "uniform float uYaw;",
        "uniform float uCamDist;",
        "uniform float uFocal;",
        "uniform float uDepthGain;",
        "uniform float uViewScale;",
        "uniform float uShiftX;",
        "vec2 hubProject(vec2 designXY, float z, out float kOut) {",
        // 全局横向偏移：整块界面在透视之前平移，透视中心仍在屏幕中央
        "    vec3 p = vec3(designXY + vec2(uShiftX, 0.0) - uPivot, z * uDepthGain);",
        // 1) 偏航：绕 Y 轴，左右跟随鼠标
        "    float cyaw = cos(uYaw), syaw = sin(uYaw);",
        "    p = vec3(p.x * cyaw + p.z * syaw, p.y, -p.x * syaw + p.z * cyaw);",
        // 2) 俯仰：绕 X 轴（uTilt 已含鼠标偏移）
        "    float cy = cos(uTilt), sy = sin(uTilt);",
        "    vec3 q = vec3(p.x, p.y * cy - p.z * sy, p.y * sy + p.z * cy);",
        "    float k = uFocal / max(50.0, uCamDist - q.z);",
        "    kOut = k;",
        // 出场/入场：绕 pivot 整体缩放（0 = 中心一个点）
        "    vec2 s = uPivot + q.xy * k * uViewScale;",
        "    vec2 g = uOffset + s * uScale;",
        "    return vec2(g.x / uFrame.x * 2.0 - 1.0, 1.0 - g.y / uFrame.y * 2.0);",
        "}");

    public static final String VS = String.join("\n",
        "#version 330 core",
        "in vec4 Position;",
        "in vec4 Color;",
        "in vec2 SdfLocal;",
        "in vec2 SdfHalf;",
        "in float SdfRadius;",
        "in float SdfStroke;",
        "out vec4 vColor;",
        "out vec2 vLocal;",
        "out vec2 vHalf;",
        "out float vRadius;",
        "out float vStroke;",
        "out vec2 vLayout;",
        PROJECT,
        "void main() {",
        "    vColor = Color;",
        "    vLocal = SdfLocal;",
        "    vHalf = SdfHalf;",
        "    vRadius = SdfRadius;",
        "    vStroke = SdfStroke;",
        "    vLayout = Position.xy;",
        "    float k;",
        "    vec2 ndc = hubProject(Position.xy, Position.z, k);",
        "    gl_Position = vec4(ndc, 0.0, 1.0);",
        "}");

    public static final String FS = String.join("\n",
        "#version 330 core",
        "in vec4 vColor;",
        "in vec2 vLocal;",
        "in vec2 vHalf;",
        "in float vRadius;",
        "in float vStroke;",
        "in vec2 vLayout;",
        "uniform vec4 uMask;",
        "uniform float uMaskOn;",
        "uniform vec3 uLine;",
        "uniform float uLineOn;",
        // 卡片材质的细网格：参数来自 HubTheme；uv 用 vLocal + vHalf（卡片局部 0..w / 0..h）
        "uniform float uGridCell;",
        "uniform float uGridLine;",
        "uniform float uGridStrength;",
        "uniform vec3 uGridColor;",
        "uniform float uContourPitch;",
        "uniform float uContourWarp;",
        "uniform float uContourCell;",
        "uniform float uContourLine;",
        "uniform float uContourStrength;",
        "uniform float uContourFaint;",
        "uniform float uContourAccent;",
        "uniform vec3 uContourColor;",
        "out vec4 fragColor;",
        "float cardGrid(vec2 p) {",
        "    float cell = max(uGridCell, 0.5);",
        "    vec2 f = fract(p / cell);",
        "    vec2 d = min(f, 1.0 - f) * cell;",
        "    float dist = min(d.x, d.y);",
        "    float aa = max(fwidth(dist), 0.001);",
        "    return 1.0 - smoothstep(uGridLine * 0.5, uGridLine * 0.5 + aa, dist);",
        "}",

        // 等高线材质：同一个平滑标量场的等值线。等值线不可能相交 —— 平行是数学保证，
        // 不是"碰巧画成这样"；梯度大的地方自然变密，还能长出闭合环。
        "float hubHash(vec2 p) {",
        "    return fract(sin(dot(p, vec2(127.1, 311.7))) * 43758.5453);",
        "}",
        "float hubNoise(vec2 p) {",
        "    vec2 i = floor(p);",
        "    vec2 f = fract(p);",
        "    vec2 u = f * f * (3.0 - 2.0 * f);",
        "    float a = hubHash(i);",
        "    float b = hubHash(i + vec2(1.0, 0.0));",
        "    float c = hubHash(i + vec2(0.0, 1.0));",
        "    float d = hubHash(i + vec2(1.0, 1.0));",
        "    return mix(mix(a, b, u.x), mix(c, d, u.x), u.y);",
        "}",
        "float cardContour(vec2 p) {",
        "    float cell = max(uContourCell, 8.0);",
        "    float pitch = max(uContourPitch, 2.0);",
        // 扰动的等值线：h = y + 噪声。等值线彼此平行、永不交叉（扰动梯度远小于 1，等值线还是单值的）
        "    vec2 q = vec2(p.x * 0.45, p.y) / cell;",
        "    float w = hubNoise(q) - 0.5 + (hubNoise(q * 2.7 + 3.1) - 0.5) * 0.45;",
        "    float c = (p.y + w * uContourWarp) / pitch;",
        "    float f = fract(c);",
        "    float dist = min(f, 1.0 - f);",
        "    float aa = max(fwidth(c) * 1.5, 1.0e-4);",
        "    float halfBand = max(uContourLine, 0.3) * 0.5 / pitch;",
        "    float line = 1.0 - smoothstep(halfBand, halfBand + aa, dist);",
        // 扰动太陡的地方线条会挤在一起：淡出，避免摩尔纹
        "    line *= 1.0 - smoothstep(0.18, 0.45, aa);",
        // 浓淡：按"线编号"哈希挑出约 20% 的线加重。用 floor(c + 0.5) 而不是 floor(c)，
        // 这样整条线（跨过 c 的整数）编号一致，线两侧不会一半重一半淡。
        "    float id = floor(c + 0.5);",
        "    float accent = step(0.8, hubHash(vec2(id, 7.0)));",
        "    return line * mix(uContourFaint, uContourAccent, accent);",
        "}",
        "void main() {",
        "    if (uMaskOn > 0.5 && (vLayout.x < uMask.x || vLayout.x > uMask.z"
            + " || vLayout.y < uMask.y || vLayout.y > uMask.w)) { discard; }",
        "    if (uLineOn > 0.5 && (vLayout.x * uLine.x + vLayout.y * uLine.y) < uLine.z) { discard; }",
        // 材质网格：SDF 形状和多边形共用这一段。
        // SdfStroke 语义：>0 = 描边环、-1 = 实心、< -1.5 = 实心 + 材质网格
        // （见 HubGlBatch.roundRectGrid / quadGrid；多边形的"局部坐标"由顶点自己带）
        "    vec3 rgb = vColor.rgb;",
        // SdfStroke 材质码：-2 = 细网格、-3 = 等高线（见 HubGlBatch.GRID_FILL_STROKE / CONTOUR_FILL_STROKE）
        "    if (vStroke < -1.5) {",
        "        vec2 lp = vLocal + vHalf;",
        "        if (vStroke < -2.5) {",
        "            rgb = mix(rgb, uContourColor, cardContour(lp) * uContourStrength);",
        "        } else {",
        "            rgb = mix(rgb, uGridColor, cardGrid(lp) * uGridStrength);",
        "        }",
        "    }",
        "    if (vRadius >= 0.0) {",
        "        vec2 q = abs(vLocal) - vHalf + vec2(vRadius);",
        "        float d = length(max(q, vec2(0.0))) + min(max(q.x, q.y), 0.0) - vRadius;",
        "        float aa = max(fwidth(d), 0.001);",
        "        float a;",
        "        if (vStroke > 0.0) {",
        "            float ring = abs(d) - vStroke * 0.5;",
        "            a = 1.0 - smoothstep(-aa, aa, ring);",
        "        } else {",
        "            a = 1.0 - smoothstep(-aa, aa, d);",
        "        }",
        "        if (a <= 0.002) discard;",
        "        fragColor = vec4(rgb, vColor.a * a);",
        "    } else {",
        "        fragColor = vec4(rgb, vColor.a);",
        "    }",
        "}");
}
