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
        "out vec4 fragColor;",
        "void main() {",
        "    if (uMaskOn > 0.5 && (vLayout.x < uMask.x || vLayout.x > uMask.z"
            + " || vLayout.y < uMask.y || vLayout.y > uMask.w)) { discard; }",
        "    if (uLineOn > 0.5 && (vLayout.x * uLine.x + vLayout.y * uLine.y) < uLine.z) { discard; }",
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
        "        fragColor = vec4(vColor.rgb, vColor.a * a);",
        "    } else {",
        "        fragColor = vColor;",
        "    }",
        "}");
}
