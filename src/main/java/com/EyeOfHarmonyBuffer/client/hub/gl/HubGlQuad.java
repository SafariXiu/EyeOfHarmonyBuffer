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

    private static final String VS = "#version 330 core\n" + "in vec4 Position;\n"
        + "in vec2 UV;\n"
        + "out vec2 vUV;\n"
        + "uniform vec4 uRect;\n"
        + "uniform vec2 uOffset;\n"
        + "uniform float uScale;\n"
        + "uniform vec2 uFrame;\n"
        + "uniform vec2 uPivot;\n"
        + "uniform float uTilt;\n"
        + "uniform float uCamDist;\n" + "uniform float uFocal;\n"
        + "uniform float uDepthGain;\n"
        + "uniform float uZ;\n"
        + "void main() {\n"
        + "    vUV = UV;\n"
        + "    vec2 d = mix(uRect.xy, uRect.zw, Position.xy);\n"
        // 与 HubGlBatch 完全同一套倾斜 + 透视，保证地图和 UI 在同一个 3D 平面上
        + "    vec3 p = vec3(d - uPivot, uZ * uDepthGain);\n"
        + "    float cy = cos(uTilt), sy = sin(uTilt);\n"
        + "    vec3 q = vec3(p.x, p.y * cy - p.z * sy, p.y * sy + p.z * cy);\n"
        + "    float k = uFocal / max(50.0, uCamDist - q.z);\n"
        + "    vec2 s = q.xy * k + uPivot;\n"
        + "    vec2 g = uOffset + s * uScale;\n"
        + "    vec2 ndc = vec2(g.x / uFrame.x * 2.0 - 1.0, 1.0 - g.y / uFrame.y * 2.0);\n"
        // w = 1/k 是这条投影的齐次权重：交给 GPU 做透视校正插值，
        // UV 才会在设计空间里线性分布。
        // 若用 w = 1（仿射），整张圆盘会被"线性拉伸"贴在梯形上，
        // 而箭头是按投影公式逐点算的 —— 两者在盘心处错开最多，30° 倾角下约 42 设计像素（≈24 格）。
        // 表现就是"地图内容和箭头对不上，而且只差南北方向"。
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
        + "void main() {\n"
        + "    vec2 d = vUV - vec2(0.5);\n"
        + "    float r = length(d) * 2.0;\n"
        + "    float a = 1.0 - smoothstep(0.985, 1.0, r);\n"
        + "    if (a <= 0.002) discard;\n"
        + "    vec4 c = texture(uTex, mix(uUv.xy, uUv.zw, vUV));\n"
        // 边缘暗角：圆盘最外 ~0.016R（约 8 设计像素）渐变压黑，像地形图收边
        + "    float edge = smoothstep(0.984, 1.0, r);\n"
        + "    vec3 col = c.rgb * uTint.rgb * (1.0 - edge * 0.85);\n"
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
        if (!ready() || textureId <= 0) {
            return;
        }
        GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
        try {
            GL11.glDisable(GL11.GL_ALPHA_TEST);
            GL11.glDisable(GL11.GL_DEPTH_TEST);
            GL11.glDisable(GL11.GL_CULL_FACE);
            GL11.glEnable(GL11.GL_BLEND);
            GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);

            GL20.glUseProgram(program);
            GL20.glUniform4f(uRect, cx - radius, cy - radius, cx + radius, cy + radius);
            GL20.glUniform2f(uOffset, offX, offY);
            GL20.glUniform1f(uScale, scale);
            GL20.glUniform2f(uFrame, frameW, frameH);
            GL20.glUniform2f(GL20.glGetUniformLocation(program, "uPivot"), 960f, 540f);
            GL20.glUniform1f(GL20.glGetUniformLocation(program, "uTilt"), HubGlBatch.TILT);
            GL20.glUniform1f(GL20.glGetUniformLocation(program, "uCamDist"), HubGlBatch.CAM_DIST);
            GL20.glUniform1f(GL20.glGetUniformLocation(program, "uFocal"), HubGlBatch.FOCAL);
            GL20.glUniform1f(GL20.glGetUniformLocation(program, "uDepthGain"), HubGlBatch.DEPTH_GAIN);
            GL20.glUniform1f(GL20.glGetUniformLocation(program, "uZ"), 0f);
            GL20.glUniform4f(uTint, (tint >> 16 & 255) / 255f, (tint >> 8 & 255) / 255f, (tint & 255) / 255f,
                (tint >>> 24 & 255) / 255f);
            GL20.glUniform4f(uUv, u0, v0, u1, v1);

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
            GL11.glPopAttrib();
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
