package com.EyeOfHarmonyBuffer.client.hub.gl;

import com.EyeOfHarmonyBuffer.EyeOfHarmonyBuffer;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;

import java.nio.FloatBuffer;

/**
 * 用 <b>GLSL 330 + VBO</b> 画一个带纹理的圆盘，替代 1.7.10 的立即模式/Tessellator 路径。
 *
 * <h3>为什么不用 Tessellator</h3>
 * 这套环境是 Angelica 2.1.49（Embeddium/Sodium 重写版）+ lwjgl3ify + GL 4.6。
 * 启动日志里 GLSM 明确说了 {@code OpenGL 4.5 detected, enabling DSA} —— 它用
 * <b>Direct State Access</b> 管理纹理单元绑定。而 {@code glGenTextures + glBindTexture}
 * 是旧路径，和 GLSM 的 DSA 状态是两套账，很容易出现"我们以为绑上了、实际没绑上"，
 * 结果圆盘采样到的是上一张纹理（字体图集），其 alpha 基本为 0，再被 GUI 的 alpha test
 * 全部丢弃 —— 表现就是"画了但完全看不见"。
 *
 * <p>所以这里改走本项目里<b>唯一被验证过的 330-core 路径</b>
 * （{@code EOHEPostChain} 同款）：静态 VBO + {@code glBindAttribLocation} +
 * {@code glVertexAttribPointer(..., 0L)} + {@code glDrawArrays}，纹理单元显式指定，
 * 着色器里自己算圆盘裁切。
 *
 * <h3>顺带的好处</h3>
 * 圆形裁切放在片元着色器里（{@code smoothstep}），边缘自带 1px 抗锯齿，
 * 比三角扇干净，而且整块地图只要 1 个 draw call。
 */
public final class HubGlQuad {

    /**
     * 顶点着色器。
     *
     * <p>投影本身<b>不在这里定义</b>：它来自 {@link HubGlBatchShader#PROJECT}，
     * 和批处理几何共用同一段 GLSL —— 保证地图和 UI 永远在同一个 3D 平面上。
     *
     * <p>唯一的区别是 {@code w}：圆盘是<b>贴图</b>，必须用 {@code w = 1/k} 让 UV 按
     * 透视校正插值。用 {@code w = 1}（仿射）的话，贴图会被"线性拉伸"在斜视平面上，
     * 30° 倾角下盘心处与设计坐标错开约 42 设计像素（≈24 格），
     * 而箭头是逐点投影的 —— 表现就是"地图内容和箭头对不上"（交接说明 §十）。
     */
    private static final String VS = "#version 330 core\n" + "in vec4 Position;\n"
        + "in vec2 UV;\n"
        + "out vec2 vUV;\n"
        + "uniform vec4 uRect;\n"
        + "uniform float uZ;\n"
        + HubGlBatchShader.PROJECT + "\n"
        + "void main() {\n"
        + "    vUV = UV;\n"
        + "    vec2 d = mix(uRect.xy, uRect.zw, Position.xy);\n"
        + "    float k;\n"
        + "    vec2 ndc = hubProject(d, uZ, k);\n"
        + "    float w = 1.0 / k;\n"
        + "    gl_Position = vec4(ndc * w, 0.0, w);\n"
        + "}\n";

    private static final String FS = "#version 330 core\n" + "in vec2 vUV;\n"
        + "out vec4 fragColor;\n"
        + "uniform sampler2D uTex;\n"
        + "uniform vec4 uTint;\n"
        // uUv = 视口在整张地图纹理里对应的子矩形 (u0, v0, u1, v1)：
        // 玩家在纹理里的位置被摆到 uv=0.5，于是"箭头钉在盘心、地图平移"。
        + "uniform vec4 uUv;\n"
        + "uniform float uRound;\n"
        + "void main() {\n"
        + "    vec2 d = vUV - vec2(0.5);\n"
        + "    float r = length(d) * 2.0;\n"
        + "    float a = mix(1.0, 1.0 - smoothstep(0.985, 1.0, r), uRound);\n"
        + "    if (a <= 0.002) discard;\n"
        + "    vec4 c = texture(uTex, mix(uUv.xy, uUv.zw, vUV));\n"
        // 边缘暗角：从 0.88R 开始压黑，到盘缘压到 8% 亮度 —— 像地形图上墨收边。
        // 原来的范围是 0.984~1.0（只有 8 设计像素），在深灰底上基本看不出来。
        + "    float edge = smoothstep(0.88, 1.0, r) * uRound;\n"
        + "    vec3 col = c.rgb * uTint.rgb * mix(1.0, 0.08, edge);\n"
        + "    fragColor = vec4(col, c.a * uTint.a * a);\n"
        + "}\n";

    private int program = -1;
    private int vbo = -1;
    private int uRect = -1;
    private int uOffset = -1;
    private int uScale = -1;
    private int uFrame = -1;
    private int uTex = -1;
    private int uTint = -1;
    private int uUv = -1;
    private int uRound = -1;
    /**
     * 投影公共段（{@link HubGlBatchShader#PROJECT}）里的 uniform。
     *
     * <p>这些以前是<b>每次 draw 现查</b>：{@code glGetUniformLocation} 是驱动里的字符串哈希查找，
     * 一帧两次（地图圆盘 + 头像）就是二十来次纯浪费；缓存在 ensure() 里查一次即可。
     */
    private int uPivot = -1;
    private int uTilt = -1;
    private int uYaw = -1;
    private int uViewScale = -1;
    private int uShiftX = -1;
    private int uCamDist = -1;
    private int uFocal = -1;
    private int uDepthGain = -1;
    private int uZ = -1;
    private boolean failed;

    public boolean ready() {
        ensure();
        return program > 0 && !failed;
    }

    public boolean failed() {
        return failed;
    }

    private void ensure() {
        if (program > 0 || failed) {
            return;
        }
        try {
            program = buildProgram();
            // [0,1]^2 的四边形：Position.xy 作为角点，UV 与之相同
            FloatBuffer buf = BufferUtils.createFloatBuffer(16);
            buf.put(0f).put(0f).put(0f).put(0f);
            buf.put(0f).put(1f).put(0f).put(1f);
            buf.put(1f).put(1f).put(1f).put(1f);
            buf.put(1f).put(0f).put(1f).put(0f);
            buf.flip();
            vbo = GL15.glGenBuffers();
            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, vbo);
            GL15.glBufferData(GL15.GL_ARRAY_BUFFER, buf, GL15.GL_STATIC_DRAW);
            uRect = GL20.glGetUniformLocation(program, "uRect");
            uOffset = GL20.glGetUniformLocation(program, "uOffset");
            uScale = GL20.glGetUniformLocation(program, "uScale");
            uFrame = GL20.glGetUniformLocation(program, "uFrame");
            uTex = GL20.glGetUniformLocation(program, "uTex");
            uTint = GL20.glGetUniformLocation(program, "uTint");
            uUv = GL20.glGetUniformLocation(program, "uUv");
            uRound = GL20.glGetUniformLocation(program, "uRound");
            uPivot = GL20.glGetUniformLocation(program, "uPivot");
            uTilt = GL20.glGetUniformLocation(program, "uTilt");
            uYaw = GL20.glGetUniformLocation(program, "uYaw");
            uViewScale = GL20.glGetUniformLocation(program, "uViewScale");
            uShiftX = GL20.glGetUniformLocation(program, "uShiftX");
            uCamDist = GL20.glGetUniformLocation(program, "uCamDist");
            uFocal = GL20.glGetUniformLocation(program, "uFocal");
            uDepthGain = GL20.glGetUniformLocation(program, "uDepthGain");
            uZ = GL20.glGetUniformLocation(program, "uZ");
            EyeOfHarmonyBuffer.LOGGER.debug("[EOHB][hub] map shader ready (program={})", program);
        } catch (Throwable t) {
            failed = true;
            EyeOfHarmonyBuffer.LOGGER.error("[EOHB][hub] map shader 编译失败", t);
        }
    }

    /**
     * 画圆盘。
     *
     * @param cx/cy/radius 设计空间下的圆心与半径
     * @param offX/offY/scale 设计空间 -> GUI 单位的变换（与 HubScreen 一致）
     * @param frameW/frameH GUI 尺寸
     */
    public void drawDisc(float cx, float cy, float radius, int textureId, int tint, float offX, float offY, float scale,
        float frameW, float frameH, float u0, float v0, float u1, float v1) {
        draw(cx - radius, cy - radius, cx + radius, cy + radius, textureId, tint, offX, offY, scale, frameW, frameH,
            u0, v0, u1, v1, 1f, 0f);
    }

    /**
     * 方形贴图（头像等）：<b>不裁圆、不加暗角</b>，直接铺满矩形。
     *
     * <p>变换沿用 {@link HubGlBatch} 本帧的 {@code begin(...)} 参数，所以调用方不用再传一遍；
     * 调用前请先 {@code HubGlBatch.flush()}，否则它会被后画的批几何盖住。
     */
    public void drawRect(float x, float y, float w, float h, int textureId, int tint,
        float u0, float v0, float u1, float v1) {
        draw(x, y, x + w, y + h, textureId, tint, HubGlBatch.LAST_OFF_X, HubGlBatch.LAST_OFF_Y,
            HubGlBatch.LAST_SCALE, HubGlBatch.LAST_FRAME_W, HubGlBatch.LAST_FRAME_H, u0, v0, u1, v1, 0f,
            HubGlBatch.depth());
    }

    /** 共用实现：{@code round = 1} 圆盘、{@code 0} 方形。 */
    private void draw(float x0, float y0, float x1, float y1, int textureId, int tint, float offX, float offY,
        float scale, float frameW, float frameH, float u0, float v0, float u1, float v1, float round, float z) {
        if (!ready() || textureId <= 0) {
            return;
        }
        // 显式存/还原本方法碰到的 6 个状态。
        // 原来是 glPushAttrib(GL_ALL_ATTRIB_BITS)：那是"把整个固定管线状态拍一张快照"，
        // 驱动要复制上百个状态位，每次 draw 都来一遍；而我们其实只改这几项。
        final boolean stBlend = GL11.glIsEnabled(GL11.GL_BLEND);
        final boolean stAlpha = GL11.glIsEnabled(GL11.GL_ALPHA_TEST);
        final boolean stDepth = GL11.glIsEnabled(GL11.GL_DEPTH_TEST);
        final boolean stCull = GL11.glIsEnabled(GL11.GL_CULL_FACE);
        final boolean stTex = GL11.glIsEnabled(GL11.GL_TEXTURE_2D);
        // 混合因子<b>故意不存不还</b>：本方法之后紧接着的 HubGlBatch.flush() 与
        // HubTextRenderer.draw() 都会显式 glBlendFunc 一次，还回去也没人用。
        // 而 glGetInteger(GL_BLEND_SRC/DST) 是每次都要问驱动的同步查询 ——
        // JFR 实测这一步占客户端线程 1.3% 的 CPU，其中 2/3 就是这两条。
        final int stTexId = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        try {
            GL11.glDisable(GL11.GL_ALPHA_TEST);
            GL11.glDisable(GL11.GL_DEPTH_TEST);
            GL11.glDisable(GL11.GL_CULL_FACE);
            GL11.glEnable(GL11.GL_BLEND);
            GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);

            GL20.glUseProgram(program);
            GL20.glUniform4f(uRect, x0, y0, x1, y1);
            GL20.glUniform2f(uOffset, offX, offY);
            GL20.glUniform1f(uScale, scale);
            GL20.glUniform2f(uFrame, frameW, frameH);
            GL20.glUniform2f(uPivot, 960f, 540f);
            GL20.glUniform1f(uTilt, HubGlBatch.TILT + HubGlBatch.VIEW_PITCH + HubGlBatch.INTRO_PITCH);
            GL20.glUniform1f(uYaw, HubGlBatch.VIEW_YAW);
            GL20.glUniform1f(uViewScale, HubGlBatch.VIEW_SCALE);
            GL20.glUniform1f(uShiftX, HubGlBatch.UI_SHIFT_X);
            GL20.glUniform1f(uCamDist, HubGlBatch.CAM_DIST);
            GL20.glUniform1f(uFocal, HubGlBatch.FOCAL);
            GL20.glUniform1f(uDepthGain, HubGlBatch.DEPTH_GAIN);
            // 必须和批几何同层深：层深差 1 就是 ~7.5px 的屏幕抬升，差 10 会直接飘出卡片
            GL20.glUniform1f(uZ, z);
            GL20.glUniform4f(uTint, (tint >> 16 & 255) / 255f, (tint >> 8 & 255) / 255f, (tint & 255) / 255f,
                (tint >>> 24 & 255) / 255f);
            GL20.glUniform4f(uUv, u0, v0, u1, v1);
            GL20.glUniform1f(uRound, round);

            GL13.glActiveTexture(GL13.GL_TEXTURE0);
            GL11.glEnable(GL11.GL_TEXTURE_2D);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, textureId);
            GL20.glUniform1i(uTex, 0);

            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, vbo);
            GL20.glEnableVertexAttribArray(0);
            GL20.glVertexAttribPointer(0, 2, GL11.GL_FLOAT, false, 16, 0L);
            GL20.glEnableVertexAttribArray(1);
            GL20.glVertexAttribPointer(1, 2, GL11.GL_FLOAT, false, 16, 8L);
            GL11.glDrawArrays(GL11.GL_TRIANGLE_FAN, 0, 4);
            GL20.glDisableVertexAttribArray(0);
            GL20.glDisableVertexAttribArray(1);
            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
            GL20.glUseProgram(0);
        } finally {
            setCap(GL11.GL_BLEND, stBlend);
            setCap(GL11.GL_ALPHA_TEST, stAlpha);
            setCap(GL11.GL_DEPTH_TEST, stDepth);
            setCap(GL11.GL_CULL_FACE, stCull);
            setCap(GL11.GL_TEXTURE_2D, stTex);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, stTexId);
        }
    }

    private static void setCap(int capability, boolean on) {
        if (on) {
            GL11.glEnable(capability);
        } else {
            GL11.glDisable(capability);
        }
    }

    public void close() {
        if (program > 0) {
            GL20.glDeleteProgram(program);
            program = -1;
        }
        if (vbo > 0) {
            GL15.glDeleteBuffers(vbo);
            vbo = -1;
        }
    }

    // ==================== 着色器编译 ====================

    private static int buildProgram() {
        int vs = compile(GL20.GL_VERTEX_SHADER, VS);
        int fs = compile(GL20.GL_FRAGMENT_SHADER, FS);
        int id = GL20.glCreateProgram();
        GL20.glAttachShader(id, vs);
        GL20.glAttachShader(id, fs);
        GL20.glBindAttribLocation(id, 0, "Position");
        GL20.glBindAttribLocation(id, 1, "UV");
        GL20.glLinkProgram(id);
        if (GL20.glGetProgrami(id, GL20.GL_LINK_STATUS) == 0) {
            String log = GL20.glGetProgramInfoLog(id, 4096);
            throw new IllegalStateException("link failed: " + log);
        }
        GL20.glDeleteShader(vs);
        GL20.glDeleteShader(fs);
        return id;
    }

    private static int compile(int type, String src) {
        int shader = GL20.glCreateShader(type);
        GL20.glShaderSource(shader, src);
        GL20.glCompileShader(shader);
        if (GL20.glGetShaderi(shader, GL20.GL_COMPILE_STATUS) == 0) {
            String log = GL20.glGetShaderInfoLog(shader, 4096);
            throw new IllegalStateException("compile failed: " + log);
        }
        return shader;
    }
}
