package com.EyeOfHarmonyBuffer.client.hub.text;

import com.EyeOfHarmonyBuffer.client.hub.gl.HubGlBatch;
import com.EyeOfHarmonyBuffer.client.hub.gl.HubGlBatchShader;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;

import java.nio.FloatBuffer;

/**
 * 文字渲染器：把字形当作<b>纹理三角形</b>送进 GPU，和几何走同一条投影。
 *
 * <p>为什么要有它：原版 {@code FontRenderer} 进不了批处理，只能 CPU 端算位置再用
 * GL 变换摆放 —— 一条 3D 流水线里混进了一段 2D 操作，缩放、偏航、透视都会让文字
 * 和它的框逐渐错位。现在字形是<b>真正的顶点</b>，投影在顶点着色器里完成，
 * 位置由几何本身决定，从原理上不可能再漂。
 *
 * <p>投影直接复用 {@link HubGlBatchShader#PROJECT}，所以它永远和其它图元同一套倾斜、
 * 透视、视角跟随、整体缩放、入场姿态。
 */
public final class HubTextRenderer {

    private HubTextRenderer() {}

    /** GL_R8（GL 3.0 的显式内部格式；LWJGL2 的 GL11 里没有这个常量）。 */
    private static final int GL_R8 = 0x8229;

    private static final int MAX_QUADS = 4096;
    /** 每顶点：x,y,z | u,v | r,g,b,a | clip(x0,y0,x1,y1)。 */
    private static final int FLOATS_PER_VERT = 13;
    private static final int VERTS_PER_QUAD = 6;

    private static final String VS = "#version 330 core\n"
        + "in vec3 Position;\n"
        + "in vec2 UV;\n"
        + "in vec4 Color;\n"
        + "in vec4 Clip;\n"
        + "out vec2 vUV;\n"
        + "out vec4 vColor;\n"
        + "out vec2 vDesign;\n"
        + "out vec4 vClip;\n"
        + HubGlBatchShader.PROJECT + "\n"
        + "void main() {\n"
        + "    vUV = UV;\n"
        + "    vColor = Color;\n"
        + "    vDesign = Position.xy;\n"
        + "    vClip = Clip;\n"
        + "    float k;\n"
        + "    vec2 ndc = hubProject(Position.xy, Position.z, k);\n"
        + "    gl_Position = vec4(ndc, 0.0, 1.0);\n"
        + "}\n";

    private static final String FS = "#version 330 core\n"
        + "in vec2 vUV;\n"
        + "in vec4 vColor;\n"
        + "in vec2 vDesign;\n"
        + "in vec4 vClip;\n"
        + "uniform sampler2D uTex;\n"
        + "out vec4 fragColor;\n"
        + "void main() {\n"
        // 视口裁剪：和卡片图标用的是同一条规则（设计空间矩形，片元级），所以边缘一样平滑
        + "    if (vClip.x <= vClip.z && (vDesign.x < vClip.x || vDesign.x > vClip.z\n"
        + "        || vDesign.y < vClip.y || vDesign.y > vClip.w)) { discard; }\n"
        // SDF：0.5 是字形边缘，用屏幕导数决定过渡宽度 —— 任意缩放都锐利
        + "    float d = texture(uTex, vUV).r;\n"
        + "    float w = max(fwidth(d) * 0.7, 0.004);\n"
        + "    float a = smoothstep(0.5 - w, 0.5 + w, d);\n"
        + "    if (a <= 0.004) { discard; }\n"
        + "    fragColor = vec4(vColor.rgb, vColor.a * a);\n"
        + "}\n";

    private static int program = -1;
    private static int vbo = -1;
    private static int tex = -1;
    private static int uploadedVersion = -1;
    /** 投影公共段的 uniform 位置：<b>链接后查一次</b>，不再每帧十几次字符串查找。 */
    private static int uTex = -1;
    private static int uOffset = -1;
    private static int uScale = -1;
    private static int uFrame = -1;
    private static int uPivot = -1;
    private static int uTilt = -1;
    private static int uYaw = -1;
    private static int uCamDist = -1;
    private static int uFocal = -1;
    private static int uDepthGain = -1;
    private static int uViewScale = -1;
    private static int uShiftX = -1;
    private static boolean failed;

    private static FloatBuffer data;
    private static int used;
    private static int quads;

    /** 当前提交的裁剪矩形（无效时 x0 > x1，片元着色器会跳过判断）。 */
    private static float clipX0 = 1f;
    private static float clipY0 = 0f;
    private static float clipX1 = 0f;
    private static float clipY1 = 0f;

    /** 着色器与缓冲是否可用。 */
    public static boolean ready() {
        ensure();
        return !failed && program > 0;
    }

    private static void ensure() {
        if (program > 0 || failed) {
            return;
        }
        try {
            int vs = compile(GL20.GL_VERTEX_SHADER, VS);
            int fs = compile(GL20.GL_FRAGMENT_SHADER, FS);
            program = GL20.glCreateProgram();
            GL20.glAttachShader(program, vs);
            GL20.glAttachShader(program, fs);
            GL20.glBindAttribLocation(program, 0, "Position");
            GL20.glBindAttribLocation(program, 1, "UV");
            GL20.glBindAttribLocation(program, 2, "Color");
            GL20.glBindAttribLocation(program, 3, "Clip");
            GL20.glLinkProgram(program);
            if (GL20.glGetProgrami(program, GL20.GL_LINK_STATUS) == 0) {
                throw new IllegalStateException(GL20.glGetProgramInfoLog(program, 4096));
            }
            GL20.glDeleteShader(vs);
            GL20.glDeleteShader(fs);

            uTex = GL20.glGetUniformLocation(program, "uTex");
            uOffset = GL20.glGetUniformLocation(program, "uOffset");
            uScale = GL20.glGetUniformLocation(program, "uScale");
            uFrame = GL20.glGetUniformLocation(program, "uFrame");
            uPivot = GL20.glGetUniformLocation(program, "uPivot");
            uTilt = GL20.glGetUniformLocation(program, "uTilt");
            uYaw = GL20.glGetUniformLocation(program, "uYaw");
            uCamDist = GL20.glGetUniformLocation(program, "uCamDist");
            uFocal = GL20.glGetUniformLocation(program, "uFocal");
            uDepthGain = GL20.glGetUniformLocation(program, "uDepthGain");
            uViewScale = GL20.glGetUniformLocation(program, "uViewScale");
            uShiftX = GL20.glGetUniformLocation(program, "uShiftX");

            vbo = GL15.glGenBuffers();
            data = BufferUtils.createFloatBuffer(MAX_QUADS * VERTS_PER_QUAD * FLOATS_PER_VERT);

            tex = GL11.glGenTextures();
            int prev = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, tex);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL11.GL_CLAMP);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL11.GL_CLAMP);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, prev);
            // 采样器单元是常量，绑定一次就够（每帧重设只是白跑一次 GL 调用）
            GL20.glUseProgram(program);
            GL20.glUniform1i(uTex, 0);
            GL20.glUseProgram(0);
        } catch (Throwable t) {
            failed = true;
            program = -1;
        }
    }

    private static int compile(int type, String src) {
        int id = GL20.glCreateShader(type);
        GL20.glShaderSource(id, src);
        GL20.glCompileShader(id);
        if (GL20.glGetShaderi(id, GL20.GL_COMPILE_STATUS) == 0) {
            throw new IllegalStateException(GL20.glGetShaderInfoLog(id, 4096));
        }
        return id;
    }

    /**
     * 记下当前写入位置。配合 {@link #rollback(int)}：一串文字要么<b>整串</b>都进批，
     * 要么整体回退 —— 这样就不需要先"预检一遍字形"再"再发一遍"。
     */
    public static int mark() {
        return used;
    }

    /** 本帧提交的字形四边形数（仪表用）。 */
    public static int glyphsThisFrame() {
        return quads;
    }

    /** 回退到 {@link #mark()} 的位置（用于整串回退到原版字体）。 */
    public static void rollback(int mark) {
        used = mark;
        quads = used / (VERTS_PER_QUAD * FLOATS_PER_VERT);
    }

    /** 开始攒一帧的文字。 */
    public static void begin() {
        used = 0;
        quads = 0;
        clearClip();
    }

    /**
     * 设定后续字形的裁剪矩形（设计空间）。和批处理的卡片蒙版同一套坐标，
     * 所以文字会和图标一样被视口<b>逐像素</b>裁掉，滚动时平滑进出。
     */
    public static void setClip(float x0, float y0, float x1, float y1) {
        clipX0 = x0;
        clipY0 = y0;
        clipX1 = x1;
        clipY1 = y1;
    }

    public static void clearClip() {
        clipX0 = 1f;
        clipY0 = 0f;
        clipX1 = 0f;
        clipY1 = 0f;
    }

    /**
     * 追加一个字形。四个角是<b>设计坐标</b>，z 是该文字所在层深；
     * 投影全部交给顶点着色器。
     */
    public static void glyph(float x0, float y0, float x1, float y1, float z, HubFont.Glyph g, int argb) {
        if (failed || g == null || quads >= MAX_QUADS) {
            return;
        }
        // 纹素坐标 → 归一化 UV（宽度固定、高度会变，所以分开算）
        float invW = 1f / HubFont.atlasWidth();
        float invH = 1f / HubFont.atlasHeight();
        float u0 = g.u0 * invW;
        float v0 = g.v0 * invH;
        float u1 = g.u1 * invW;
        float v1 = g.v1 * invH;
        float a = (argb >>> 24 & 255) / 255f;
        if (a <= 0f) {
            return;
        }
        float r = (argb >> 16 & 255) / 255f;
        float gg = (argb >> 8 & 255) / 255f;
        float b = (argb & 255) / 255f;
        vertex(x0, y0, z, u0, v0, r, gg, b, a);
        vertex(x0, y1, z, u0, v1, r, gg, b, a);
        vertex(x1, y1, z, u1, v1, r, gg, b, a);
        vertex(x0, y0, z, u0, v0, r, gg, b, a);
        vertex(x1, y1, z, u1, v1, r, gg, b, a);
        vertex(x1, y0, z, u1, v0, r, gg, b, a);
        quads++;
    }

    private static void vertex(float x, float y, float z, float u, float v, float r, float g, float b, float a) {
        if (used + FLOATS_PER_VERT > data.capacity()) {
            return;
        }
        data.put(x).put(y).put(z).put(u).put(v).put(r).put(g).put(b).put(a).put(clipX0).put(clipY0).put(clipX1)
            .put(clipY1);
        used += FLOATS_PER_VERT;
    }

    /** 上传并提交。调用前可以穿插别的绘制，但这里会切换程序与纹理。 */
    public static void draw() {
        if (failed || program <= 0 || quads == 0) {
            return;
        }
        uploadAtlasIfNeeded();

        data.flip();
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, vbo);
        GL15.glBufferData(GL15.GL_ARRAY_BUFFER, data, GL15.GL_DYNAMIC_DRAW);
        data.clear();

        GL20.glUseProgram(program);
        GL20.glUniform2f(uOffset, HubGlBatch.LAST_OFF_X,
            HubGlBatch.LAST_OFF_Y);
        GL20.glUniform1f(uScale, HubGlBatch.LAST_SCALE);
        GL20.glUniform2f(uFrame, HubGlBatch.LAST_FRAME_W,
            HubGlBatch.LAST_FRAME_H);
        GL20.glUniform2f(uPivot, 960f, 540f);
        GL20.glUniform1f(uTilt,
            HubGlBatch.TILT + HubGlBatch.VIEW_PITCH + HubGlBatch.INTRO_PITCH);
        GL20.glUniform1f(uYaw, HubGlBatch.VIEW_YAW);
        GL20.glUniform1f(uCamDist, HubGlBatch.CAM_DIST);
        GL20.glUniform1f(uFocal, HubGlBatch.FOCAL);
        GL20.glUniform1f(uDepthGain, HubGlBatch.DEPTH_GAIN);
        GL20.glUniform1f(uViewScale, HubGlBatch.VIEW_SCALE);
        GL20.glUniform1f(uShiftX, HubGlBatch.UI_SHIFT_X);

        GL11.glEnable(GL11.GL_BLEND);
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        int prevTex = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, tex);

        // 顶点属性走 glVertexAttribPointer（和批处理同一套做法；核心模式下 client 数组不可用）
        int stride = FLOATS_PER_VERT * 4;
        GL20.glEnableVertexAttribArray(0);
        GL20.glVertexAttribPointer(0, 3, GL11.GL_FLOAT, false, stride, 0L);
        GL20.glEnableVertexAttribArray(1);
        GL20.glVertexAttribPointer(1, 2, GL11.GL_FLOAT, false, stride, 12L);
        GL20.glEnableVertexAttribArray(2);
        GL20.glVertexAttribPointer(2, 4, GL11.GL_FLOAT, false, stride, 20L);
        GL20.glEnableVertexAttribArray(3);
        GL20.glVertexAttribPointer(3, 4, GL11.GL_FLOAT, false, stride, 36L);
        GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, quads * VERTS_PER_QUAD);
        GL20.glDisableVertexAttribArray(3);
        GL20.glDisableVertexAttribArray(2);
        GL20.glDisableVertexAttribArray(1);
        GL20.glDisableVertexAttribArray(0);

        GL11.glBindTexture(GL11.GL_TEXTURE_2D, prevTex);
        GL20.glUseProgram(0);
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
    }

    /** 图集上传的中转缓冲：<b>复用</b>，不再每次上传都 new 一个 1MB 的直接缓冲。 */
    private static java.nio.ByteBuffer atlasBuf;
    /** 当前纹理的存储高度：只有它变了才需要 {@code glTexImage2D} 重新分配。 */
    private static int uploadedAtlasH = -1;

    /** 图集有新增字形时重新上传（按版本号判断）。 */
    private static void uploadAtlasIfNeeded() {
        int version = HubFont.version();
        if (version == uploadedVersion) {
            return;
        }
        byte[] pix = HubFont.atlasData();
        if (pix == null) {
            return;
        }
        int w = HubFont.atlasWidth();
        int h = HubFont.atlasHeight();
        // 单通道：1 字节/像素，显存是 RGBA 的 1/4
        if (atlasBuf == null || atlasBuf.capacity() != w * h) {
            atlasBuf = BufferUtils.createByteBuffer(w * h);
        }
        atlasBuf.clear();
        atlasBuf.put(pix, 0, w * h);
        atlasBuf.flip();
        int prev = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, tex);
        if (uploadedAtlasH != h) {
            // 图集长高时才重新分配存储（宽度不变，已排版的字形仍然有效）
            GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL_R8, w, h, 0, GL11.GL_RED, GL11.GL_UNSIGNED_BYTE, atlasBuf);
            uploadedAtlasH = h;
        } else {
            // 只是多了几个字形：原地更新，省掉整张纹理的重新分配
            GL11.glTexSubImage2D(GL11.GL_TEXTURE_2D, 0, 0, 0, w, h, GL11.GL_RED, GL11.GL_UNSIGNED_BYTE, atlasBuf);
        }
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, prev);
        uploadedVersion = version;
    }
}
