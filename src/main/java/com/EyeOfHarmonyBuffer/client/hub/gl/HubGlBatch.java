package com.EyeOfHarmonyBuffer.client.hub.gl;

import com.EyeOfHarmonyBuffer.EyeOfHarmonyBuffer;
import com.EyeOfHarmonyBuffer.client.hub.theme.HubTheme;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;

import java.nio.FloatBuffer;

/**
 * 纯色几何批处理器：把整个界面所有实心/描边图元收进<b>一个 VBO</b>，
 * 每帧只做 <b>1 次 {@code glDrawArrays}</b>。
 *
 * <h3>为什么需要它</h3>
 * 改造前每个矩形/线/弧段都是一次 {@code Tessellator.draw()}（客户端数组 + 状态切换），
 * 整个界面每帧 300+ 次。在这套栈（Angelica 2.1.49 / GLSM DSA / lwjgl3ify）上，
 * 这条旧路径不仅慢，而且状态不可控 —— 地图纹理那次"绑了等于没绑"就是同一个根因。
 *
 * <h3>实现要点</h3>
 * <ul>
 *   <li>顶点 = (设计空间 x, y) + RGBA，6 个 float；颜色逐顶点，所以一批里可以有任意多颜色</li>
 *   <li>用 {@code GL_TRIANGLES}（每个四边形 6 个顶点）：核心模式下 {@code GL_QUADS} 不可用</li>
 *   <li>顶点属性指针<b>每次 flush 都重设</b>，这样别的绘制（地图的 program、FontRenderer）
 *       动过全局状态也不会污染我们</li>
 *   <li>容量满了自动 flush 并继续追加，调用方无需关心</li>
 * </ul>
 */
public final class HubGlBatch {

    /** 顶点上限（超出会自动 flush）。 */
    private static final int MAX_VERTS = 48000;
    /**
     * 每个顶点的 float 数：x, y, r, g, b, a, localX, localY, halfW, halfH, radius。
     *
     * <p>后 5 个是给圆角 SDF 用的：{@code radius < 0} 表示"这是普通多边形，跳过 SDF"。
     * 这样圆角矩形和平直多边形可以混在同一批里，不需要拆成两次 draw call。
     */
    /** 顶点步长（float 数）。包内可见：{@link HubDrawOrderCheck} 要用它扫包围盒。 */
    static final int FLOATS_PER_VERT = 13;
    private static final int STRIDE_BYTES = FLOATS_PER_VERT * 4;

    /** 顶点数据。包内可见：{@link HubDrawOrderCheck} 只读扫描，其它类请勿直接碰。 */
    static final float[] DATA = new float[MAX_VERTS * FLOATS_PER_VERT];
    /** 已写入的 float 数。包内可见：同上。 */
    static int used;
    private static int program = -1;
    private static int vbo = -1;
    private static int uOffset = -1;
    private static int uScale = -1;
    private static int uFrame = -1;
    private static int uPivot = -1;
    private static int uTilt = -1;
    private static int uYaw = -1;
    private static int uViewScale = -1;
    private static int uShiftX = -1;
    private static int uCamDist = -1;
    private static int uFocal = -1;
    private static int uDepthGain = -1;
    private static int uMask = -1;
    private static int uMaskOn = -1;
    private static int uLine = -1;
    private static int uLineOn = -1;
    private static int uGridCell = -1;
    private static int uGridLine = -1;
    private static int uGridStrength = -1;
    private static int uGridColor = -1;
    private static int uContourPitch = -1;
    private static int uContourWarp = -1;
    private static int uContourCell = -1;
    private static int uContourLine = -1;
    private static int uContourStrength = -1;
    private static int uContourFaint = -1;
    private static int uContourAccent = -1;
    private static int uContourColor = -1;
    private static boolean maskOn;
    private static boolean lineOn;
    /** 当前绘制的图层深度（由调用方设定，写进每个顶点）。 */
    private static float currentDepth;
    private static FloatBuffer upload;
    private static boolean failed;
    private static boolean started;

    private HubGlBatch() {}

    /** 批处理是否可用（着色器编译成功且在 begin/end 之间）。 */
    public static boolean active() {
        return started && program > 0 && !failed;
    }

    /** 3D 管线是否已就绪（不看是否处于 begin/end 之间，文字投影用它判断）。 */
    public static boolean enabled() {
        return program > 0 && !failed;
    }

    public static void begin(float offX, float offY, float scale, float frameW, float frameH) {
        if (!ensure()) {
            return;
        }
        saveState();
        started = true;
        used = 0;
        // 帧首层深归零：以前 currentDepth 是跨帧残留的静态量，于是"第一个 setDepth 之前画的图元"
        // （背景网格）会沿用上一帧最后一层的层深（= Z_PANEL），被多抬了约 75 像素。
        currentDepth = 0f;
        frameVertices = 0;
        frameFlushes = 0;
        HubDrawOrderCheck.frameStart(currentDepth);
        // 每帧同步一次配置：改 hub.cfg 后 /eoh_reloadconfig 即可生效，不用重编译
        TILT = (float) Math.toRadians(com.EyeOfHarmonyBuffer.Config.HubConfig.uiTiltDeg);
        CAM_DIST = Math.max(200f, com.EyeOfHarmonyBuffer.Config.HubConfig.uiCamDist);
        DEPTH_GAIN = com.EyeOfHarmonyBuffer.Config.HubConfig.uiDepthGain;
        GL20.glUseProgram(program);
        LAST_OFF_X = offX;
        LAST_OFF_Y = offY;
        LAST_SCALE = scale;
        LAST_FRAME_W = frameW;
        LAST_FRAME_H = frameH;
        GL20.glUniform2f(uOffset, offX, offY);
        GL20.glUniform1f(uScale, scale);
        GL20.glUniform2f(uFrame, frameW, frameH);
        GL20.glUniform2f(uPivot, 960f, 540f);
        // 视角跟随：俯仰 = 基础倾角 + 鼠标偏移；偏航直接叠加
        GL20.glUniform1f(uTilt, TILT + VIEW_PITCH + INTRO_PITCH);
        GL20.glUniform1f(uYaw, VIEW_YAW);
        GL20.glUniform1f(uViewScale, VIEW_SCALE);
        GL20.glUniform1f(uShiftX, UI_SHIFT_X);
        GL20.glUniform1f(uCamDist, CAM_DIST);
        GL20.glUniform1f(uFocal, FOCAL);
        GL20.glUniform1f(uDepthGain, DEPTH_GAIN);
        maskOn = false;
        lineOn = false;
        GL20.glUniform1f(uMaskOn, 0f);
        GL20.glUniform4f(uMask, 0f, 0f, 0f, 0f);
        GL20.glUniform1f(uLineOn, 0f);
        // 卡片材质网格：一帧一次，逐图元靠 SdfStroke < -1.5 启用
        GL20.glUniform1f(uGridCell, HubTheme.CARD_GRID_CELL);
        GL20.glUniform1f(uGridLine, HubTheme.CARD_GRID_LINE);
        GL20.glUniform1f(uGridStrength, HubTheme.CARD_GRID_STRENGTH);
        GL20.glUniform3f(uGridColor,
            (HubTheme.CARD_GRID_COLOR >> 16 & 255) / 255f,
            (HubTheme.CARD_GRID_COLOR >> 8 & 255) / 255f,
            (HubTheme.CARD_GRID_COLOR & 255) / 255f);
        // 等高线材质：同样一帧一次，逐图元靠 SdfStroke == -3 启用
        GL20.glUniform1f(uContourPitch, HubTheme.CARD_CONTOUR_PITCH);
        GL20.glUniform1f(uContourWarp, HubTheme.CARD_CONTOUR_WARP);
        GL20.glUniform1f(uContourCell, HubTheme.CARD_CONTOUR_CELL);
        GL20.glUniform1f(uContourLine, HubTheme.CARD_CONTOUR_LINE);
        GL20.glUniform1f(uContourStrength, HubTheme.CARD_CONTOUR_STRENGTH);
        GL20.glUniform1f(uContourFaint, HubTheme.CARD_CONTOUR_FAINT);
        GL20.glUniform1f(uContourAccent, HubTheme.CARD_CONTOUR_ACCENT);
        GL20.glUniform3f(uContourColor,
            (HubTheme.CARD_CONTOUR_COLOR >> 16 & 255) / 255f,
            (HubTheme.CARD_CONTOUR_COLOR >> 8 & 255) / 255f,
            (HubTheme.CARD_CONTOUR_COLOR & 255) / 255f);
    }

    /**
     * 开启蒙版：只有落在该矩形（<b>布局坐标</b>，不是屏幕坐标）内的像素才绘制。
     *
     * <p>为什么不用 {@code glScissor}：scissor 是屏幕空间的轴对齐矩形，
     * 而我们的内容经过倾斜 + 透视，布局矩形投影后是梯形，scissor 对不上；
     * 在着色器里用布局坐标判断，天然跟着 3D 变换走。
     */
    public static void setMask(float x0, float y0, float x1, float y1) {
        if (!active()) {
            return;
        }
        flush();
        maskOn = true;
        GL20.glUniform4f(uMask, x0, y0, x1, y1);
        GL20.glUniform1f(uMaskOn, 1f);
    }

    /**
     * 半平面蒙版：只保留 {@code nx*x + ny*y >= 过点(px,py) 的值} 的一侧。
     *
     * <p>用来做<b>斜切</b> —— 矩形蒙版切不出斜线。和矩形蒙版一样，判断用的是布局坐标，
     * 所以切出来的斜边在屏幕上始终是一条直的斜线，不受 3D 倾斜影响。
     */
    public static void setLineMask(float nx, float ny, float px, float py) {
        if (!active()) {
            return;
        }
        flush();
        float len = (float) Math.sqrt(nx * nx + ny * ny);
        if (len < 1.0e-5f) {
            return;
        }
        nx /= len;
        ny /= len;
        lineOn = true;
        GL20.glUniform3f(uLine, nx, ny, nx * px + ny * py);
        GL20.glUniform1f(uLineOn, 1f);
    }

    public static void clearLineMask() {
        if (!active() || !lineOn) {
            return;
        }
        flush();
        lineOn = false;
        GL20.glUniform1f(uLineOn, 0f);
    }

    public static void clearMask() {
        if (!active() || !maskOn) {
            return;
        }
        flush();
        maskOn = false;
        GL20.glUniform1f(uMaskOn, 0f);
    }

    /**
     * 反投影：把屏幕（设计空间已投影后的坐标）还原到某一图层的布局平面。
     *
     * <p>渲染走了倾斜 + 透视，命中检测必须走逆变换，否则"看到的"和"点得到的"会错位。
     * 由于透视缩放系数 {@code k} 依赖 {@code q.z}、而 {@code q.z} 又依赖未知的 {@code p.y}，
     * 这是个不动点方程，用几次迭代收敛（倾角小，3~4 次就够）。
     *
     * @param z 该图层的深度（必须和绘制时用的一致）
     * @param out 输出 {布局 x, 布局 y}
     */
    public static void unproject(float sx, float sy, float z, float[] out) {
        if (!enabled()) {
            out[0] = sx;
            out[1] = sy;
            return;
        }
        float pz = z * DEPTH_GAIN;
        float tilt = TILT + VIEW_PITCH + INTRO_PITCH;
        float cy = (float) Math.cos(tilt);
        float sy2 = (float) Math.sin(tilt);
        float cyaw = (float) Math.cos(VIEW_YAW);
        float syaw = (float) Math.sin(VIEW_YAW);
        if (Math.abs(cy) < 1.0e-4f || Math.abs(cyaw) < 1.0e-4f) {
            out[0] = sx;
            out[1] = sy;
            return;
        }
        float k = 1f;
        float px = 0f;
        float py = 0f;
        float vs = Math.abs(VIEW_SCALE) < 1.0e-4f ? 1.0e-4f : VIEW_SCALE;
        for (int i = 0; i < 6; i++) {
            float qx = (sx - 960f) / (k * vs);
            float qy = (sy - 540f) / (k * vs);
            // 反偏航：p'.x = qx → px = (p'.x − pz·sin)/cos
            px = (qx - pz * syaw) / cyaw;
            float az = -px * syaw + pz * cyaw;   // 偏航后的 z（俯仰前）
            // 反俯仰：qy = py·c − az·s → py = (qy + az·s)/c
            py = (qy + az * sy2) / cy;
            float qz = py * sy2 + az * cy;
            k = FOCAL / Math.max(50f, CAM_DIST - qz);
        }
        out[0] = px + 960f - UI_SHIFT_X;   // 去掉全局横向偏移，回到布局坐标
        out[1] = py + 540f;
    }

    /** 设定后续图元的投影深度（只影响透视，不影响遮挡）。 */
    public static void setDepth(float depth) {
        if (depth == currentDepth) {
            return;
        }
        HubDrawOrderCheck.depthChanged(depth, used);
        currentDepth = depth;
    }

    public static float depth() {
        return currentDepth;
    }

    // ==================== 每帧仪表 ====================
    // 只想回答两个问题：这一帧塞了多少顶点、切换了几次 draw call。
    // 它们决定 CPU 侧的规模（顶点生成 + 状态提交），也是 JFR 里对不上的时候的参照物。

    /** 本帧累计写入的顶点数（各次 flush 之和）。 */
    public static int frameVertices;
    /** 本帧 flush（= draw call）次数。 */
    public static int frameFlushes;

    /** 调试期顺序检查的暂停/恢复，见 {@code HubDraw.pauseOrderCheck()}。发布版是空操作。 */
    public static void pauseOrderCheck() {
        HubDrawOrderCheck.pause(used);
    }

    public static void resumeOrderCheck() {
        HubDrawOrderCheck.resume(used, currentDepth);
    }

    // ---- 透视参数（可按配置覆盖） ----
    /** 倾斜角（弧度）。0 = 正视；越大越像"从上往下看一块表"。 */
    public static float TILT = (float) Math.toRadians(12.0);
    /**
     * 相机距离（设计空间）。现在是<b>真正的相机位置</b>：
     * 变小 = 拉近（整体变大），变大 = 拉远（整体变小）。
     */
    public static float CAM_DIST = 2400f;
    /** 焦距（固定）。保证相机距离 = FOCAL 时整体尺寸正好是设计尺寸。 */
    public static float FOCAL = 2400f;
    /** 图层号到 z 的放大倍数。 */
    public static float DEPTH_GAIN = 14f;

    /**
     * 视角跟随鼠标的<b>偏移角</b>（弧度），由 {@code HubScreen} 每帧写入。
     *
     * <p>这是整条管线的最后一环：投影里叠加这两个角，所有图元（几何、文字、
     * 地图圆盘、命中反投影）自动跟随，新增元素<b>不需要</b>各自处理。
     */
    public static float VIEW_PITCH = 0f;
    /** 偏航角（弧度）：绕 Y 轴，左右跟随。 */
    public static float VIEW_YAW = 0f;

    /**
     * 入场/退场姿态的<b>额外俯仰</b>（弧度）。和 {@link #VIEW_PITCH}（鼠标跟随）
     * <b>分开存</b>：两者在投影里相加，谁也不会覆盖谁。
     */
    public static float INTRO_PITCH = 0f;

    /**
     * 出场/入场的<b>整体缩放</b>（绕 pivot）。0 = 缩成中心一个点，1 = 正常。
     *
     * <p>同样是管线最后一环：所有图元和文字一起缩放，新增元素不用处理。
     */
    public static float VIEW_SCALE = 1f;

    /**
     * 整块界面在<b>设计空间</b>的横向偏移（正 = 往右）。
     *
     * <p>在透视之前平移，所以透视中心仍在屏幕中央（不是"移动相机"）。
     * 和视角跟随/缩放一样属于管线最后一环，所有元素与命中检测自动跟随。
     */
    public static float UI_SHIFT_X = 0f;

    /** 当帧的 设计空间→GUI 变换（{@code begin()} 里记下，文字渲染器要用同一份）。 */
    public static float LAST_OFF_X, LAST_OFF_Y, LAST_SCALE, LAST_FRAME_W, LAST_FRAME_H;

    public static void end() {
        if (!started) {
            return;
        }
        flush();
        started = false;
        GL20.glUseProgram(0);
        HubDrawOrderCheck.frameEnd();
        // 把借来的 GL 状态还回去：以前这里只解绑 program，混合/深度/剔除的改动会一直留到下一帧，
        // 在 1.7.10 里"界面画完世界就没深度了"这类问题就是从这儿来的。
        restoreState();
    }

    /** 别的绘制要接管状态时调用（例如地图的 program 或 FontRenderer）。 */
    public static void suspend() {
        if (!active()) {
            return;
        }
        flush();
        GL20.glUseProgram(0);
    }

    /** 接管结束后恢复。 */
    public static void resume() {
        if (!started || program <= 0 || failed) {
            return;
        }
        GL20.glUseProgram(program);
    }

    /** 一个四边形（逆时针或顺时针均可，不剔除面）。 */
    public static void quad(float x0, float y0, float x1, float y1, float x2, float y2, float x3, float y3, int argb) {
        if (!active()) {
            return;
        }
        if (used + 6 * FLOATS_PER_VERT > DATA.length) {
            flush();
        }
        float a = (argb >>> 24 & 255) / 255f;
        if (a <= 0f) {
            return;
        }
        float r = (argb >> 16 & 255) / 255f;
        float g = (argb >> 8 & 255) / 255f;
        float b = (argb & 255) / 255f;
        // 两个三角形：(0,1,2) + (0,2,3)
        putVertex(x0, y0, r, g, b, a);
        putVertex(x1, y1, r, g, b, a);
        putVertex(x2, y2, r, g, b, a);
        putVertex(x0, y0, r, g, b, a);
        putVertex(x2, y2, r, g, b, a);
        putVertex(x3, y3, r, g, b, a);
    }

    /**
     * 带<b>细网格</b>材质的多边形四边形（不走 SDF，例如环形主按钮）。
     *
     * <p>材质要有"局部坐标"才能锚在形状上：这里额外收一个原点，
     * 每个顶点的局部坐标 = 顶点 − 原点，写进 SdfLocal（SdfHalf 置 0），
     * 材质码写进 SdfStroke，着色器据此把材质叠上去。
     */
    public static void quadGrid(float x0, float y0, float x1, float y1, float x2, float y2, float x3, float y3,
        float originX, float originY, int argb) {
        quadMaterial(x0, y0, x1, y1, x2, y2, x3, y3, originX, originY, 0f, GRID_FILL_STROKE, argb);
    }

    /**
     * 带<b>等高线</b>材质的多边形四边形（左列大卡、环形主按钮的实心段）。
     *
     * @param angleDeg 平行线的方向（度，0 = 水平）。这里在<b>顶点侧</b>把局部坐标转过去，
     *                 着色器永远只按 {@code p.y} 取等值线 —— 于是方向是逐形状的数据，不用加 uniform。
     */
    public static void quadContour(float x0, float y0, float x1, float y1, float x2, float y2, float x3, float y3,
        float originX, float originY, float angleDeg, int argb) {
        quadMaterial(x0, y0, x1, y1, x2, y2, x3, y3, originX, originY, angleDeg, CONTOUR_FILL_STROKE, argb);
    }

    /** 多边形四边形 + 材质码：局部坐标写进 SdfLocal（已按 angleDeg 旋转），SdfHalf 置 0。 */
    private static void quadMaterial(float x0, float y0, float x1, float y1, float x2, float y2, float x3, float y3,
        float originX, float originY, float angleDeg, float stroke, int argb) {
        if (!active()) {
            return;
        }
        if (used + 6 * FLOATS_PER_VERT > DATA.length) {
            flush();
        }
        float a = (argb >>> 24 & 255) / 255f;
        if (a <= 0f) {
            return;
        }
        float r = (argb >> 16 & 255) / 255f;
        float g = (argb >> 8 & 255) / 255f;
        float b = (argb & 255) / 255f;
        float rad = (float) Math.toRadians(angleDeg);
        float ca = (float) Math.cos(rad);
        float sa = (float) Math.sin(rad);
        materialVertex(x0, y0, originX, originY, ca, sa, r, g, b, a, stroke);
        materialVertex(x1, y1, originX, originY, ca, sa, r, g, b, a, stroke);
        materialVertex(x2, y2, originX, originY, ca, sa, r, g, b, a, stroke);
        materialVertex(x0, y0, originX, originY, ca, sa, r, g, b, a, stroke);
        materialVertex(x2, y2, originX, originY, ca, sa, r, g, b, a, stroke);
        materialVertex(x3, y3, originX, originY, ca, sa, r, g, b, a, stroke);
    }

    /** 材质顶点：局部坐标先绕原点旋转 -angle，再写进 SdfLocal（着色器只按 p.y 取等值线）。 */
    private static void materialVertex(float x, float y, float originX, float originY, float ca, float sa,
        float r, float g, float b, float a, float stroke) {
        float dx = x - originX;
        float dy = y - originY;
        float lx = dx * ca + dy * sa;
        float ly = -dx * sa + dy * ca;
        putVertex(x, y, r, g, b, a, lx, ly, 0f, 0f, -1f, stroke);
    }

    /**
     * 三角形，<b>每个顶点带自己的层深</b>。
     *
     * <p>常规图元都平铺在界面平面上（同一 {@link #setDepth 投影深度}），
     * 这个图元用来画<b>垂直于界面平面</b>的东西（"立起来"的面）：
     * 例如底边抬到 {@code z=H}、顶点压在 {@code z=0}，
     * 在 30° 倾角下顶点每 1 单位层深会被抬升约 9 像素，看起来就是竖着的一片。
     */
    public static void triangleZ(float x0, float y0, float z0, float x1, float y1, float z1,
        float x2, float y2, float z2, int argb) {
        if (!active()) {
            return;
        }
        if (used + 6 * FLOATS_PER_VERT > DATA.length) {
            flush();
        }
        float a = (argb >>> 24 & 255) / 255f;
        if (a <= 0f) {
            return;
        }
        float r = (argb >> 16 & 255) / 255f;
        float g = (argb >> 8 & 255) / 255f;
        float b = (argb & 255) / 255f;
        putVertexZ(x0, y0, z0, r, g, b, a);
        putVertexZ(x1, y1, z1, r, g, b, a);
        putVertexZ(x2, y2, z2, r, g, b, a);
    }

    /** 四边形，每个顶点带自己的层深<b>和颜色</b>（用来画"立着"的渐变面，例如地图中心的金色信标）。 */
    public static void quadZGradient(float x0, float y0, float z0, int c0, float x1, float y1, float z1, int c1,
        float x2, float y2, float z2, int c2, float x3, float y3, float z3, int c3) {
        if (!active()) {
            return;
        }
        if (used + 6 * FLOATS_PER_VERT > DATA.length) {
            flush();
        }
        putVertexZc(x0, y0, z0, c0);
        putVertexZc(x1, y1, z1, c1);
        putVertexZc(x2, y2, z2, c2);
        putVertexZc(x0, y0, z0, c0);
        putVertexZc(x2, y2, z2, c2);
        putVertexZc(x3, y3, z3, c3);
    }

    private static void putVertexZc(float x, float y, float z, int argb) {
        putVertexZ(x, y, z, (argb >> 16 & 255) / 255f, (argb >> 8 & 255) / 255f, (argb & 255) / 255f,
            (argb >>> 24 & 255) / 255f);
    }

    /** 四边形，每个顶点带自己的层深（用来画"立着"的粗线/面）。 */
    public static void quadZ(float x0, float y0, float z0, float x1, float y1, float z1, float x2, float y2,
        float z2, float x3, float y3, float z3, int argb) {
        if (!active()) {
            return;
        }
        if (used + 6 * FLOATS_PER_VERT > DATA.length) {
            flush();
        }
        float a = (argb >>> 24 & 255) / 255f;
        if (a <= 0f) {
            return;
        }
        float r = (argb >> 16 & 255) / 255f;
        float g = (argb >> 8 & 255) / 255f;
        float b = (argb & 255) / 255f;
        putVertexZ(x0, y0, z0, r, g, b, a);
        putVertexZ(x1, y1, z1, r, g, b, a);
        putVertexZ(x2, y2, z2, r, g, b, a);
        putVertexZ(x0, y0, z0, r, g, b, a);
        putVertexZ(x2, y2, z2, r, g, b, a);
        putVertexZ(x3, y3, z3, r, g, b, a);
    }

    /** 顶点写入（z 由调用方给定，不做 SDF）。 */
    private static void putVertexZ(float x, float y, float z, float r, float g, float b, float a) {
        int i = used;
        DATA[i] = x;
        DATA[i + 1] = y;
        DATA[i + 2] = z;
        DATA[i + 3] = r;
        DATA[i + 4] = g;
        DATA[i + 5] = b;
        DATA[i + 6] = a;
        DATA[i + 7] = 0f;
        DATA[i + 8] = 0f;
        DATA[i + 9] = 0f;
        DATA[i + 10] = 0f;
        DATA[i + 11] = -1f;
        DATA[i + 12] = -1f;
        used = i + FLOATS_PER_VERT;
    }

    /** 三角形（用末点重复的退化四边形表达）。 */
    public static void triangle(float x0, float y0, float x1, float y1, float x2, float y2, int argb) {
        quad(x0, y0, x1, y1, x2, y2, x2, y2, argb);
    }

    private static void putVertex(float x, float y, float r, float g, float b, float a) {
        putVertex(x, y, r, g, b, a, 0f, 0f, 0f, 0f, -1f, -1f);
    }

    private static void putVertex(float x, float y, float r, float g, float b, float a, float lx, float ly, float hx,
        float hy, float radius, float stroke) {
        int i = used;
        DATA[i] = x;
        DATA[i + 1] = y;
        DATA[i + 2] = currentDepth;
        DATA[i + 3] = r;
        DATA[i + 4] = g;
        DATA[i + 5] = b;
        DATA[i + 6] = a;
        DATA[i + 7] = lx;
        DATA[i + 8] = ly;
        DATA[i + 9] = hx;
        DATA[i + 10] = hy;
        DATA[i + 11] = radius;
        DATA[i + 12] = stroke;
        used = i + FLOATS_PER_VERT;
    }

    /**
     * 与着色器同一套变换，把设计坐标 + 深度投影到屏幕（仍在设计空间）。
     * 文字走 {@code FontRenderer}，没法进 VBO，就靠这个函数算位置与缩放。
     *
     * @param out 输出 {屏幕x, 屏幕y, 透视缩放系数}
     */
    public static void project(float x, float y, float z, float[] out) {
        float px = x + UI_SHIFT_X - 960f;
        float py = y - 540f;
        float pz = z * DEPTH_GAIN;
        // 1) 偏航（必须和 hubProject 同序）
        float cyaw = (float) Math.cos(VIEW_YAW);
        float syaw = (float) Math.sin(VIEW_YAW);
        float ax = px * cyaw + pz * syaw;
        float az = -px * syaw + pz * cyaw;
        // 2) 俯仰（基础倾角 + 鼠标跟随 + 入场姿态）
        float tilt = TILT + VIEW_PITCH + INTRO_PITCH;
        float cy = (float) Math.cos(tilt);
        float sy = (float) Math.sin(tilt);
        float qx = ax;
        float qy = py * cy - az * sy;
        float qz = py * sy + az * cy;
        // 必须和着色器、unproject 用同一条公式，否则文字不会跟着相机距离缩放，就会和图元错位
        float k = FOCAL / Math.max(50f, CAM_DIST - qz);
        out[0] = 960f + qx * k * VIEW_SCALE;
        out[1] = 540f + qy * k * VIEW_SCALE;
        out[2] = k;
    }

    /**
     * 圆角矩形：圆角由片元着色器的 SDF 算，带 1px 抗锯齿，
     * 和平直多边形共用同一批，不增加 draw call。
     */
    public static void roundRect(float x, float y, float w, float h, float radius, int argb) {
        roundRectInternal(x, y, w, h, radius, -1f, argb);
    }

    /**
     * 圆角矩形填充 + 材质细网格。
     *
     * <p>网格由片元着色器程序化生成（{@code HubGlBatchShader.FS}），<b>不占顶点、不依赖纹理</b>。
     * 靠 {@code SdfStroke} 的语义区分：{@code -1} = 普通填充，{@code < -1.5} = 带网格的填充，
     * 这样不必给顶点格式加属性。
     */
    public static void roundRectGrid(float x, float y, float w, float h, float radius, int argb) {
        roundRectInternal(x, y, w, h, radius, GRID_FILL_STROKE, argb);
    }

    /** 材质码：细网格（见 {@link #roundRectGrid} / {@link #quadGrid}）。 */
    private static final float GRID_FILL_STROKE = -2f;
    /** 材质码：等高线（见 {@link #quadContour}）。 */
    private static final float CONTOUR_FILL_STROKE = -3f;

    /**
     * 带<b>左右渐变</b>的圆角描边环：左端 leftColor、右端 rightColor，逐顶点插值。
     *
     * <p>环本身就是一个 SDF 四边形，四个角给不同颜色后片元颜色会沿 x 线性插值 ——
     * 正好是"越往右越淡"，而且不需要额外 draw call。
     */
    public static void roundRectRingGradient(float x, float y, float w, float h, float radius, float thickness,
        int leftColor, int rightColor) {
        if (!active() || w <= 0f || h <= 0f || thickness <= 0f) {
            return;
        }
        if (used + 6 * FLOATS_PER_VERT > DATA.length) {
            flush();
        }
        float hx = w * 0.5f;
        float hy = h * 0.5f;
        float rr = Math.min(radius, Math.min(hx, hy));
        float cx = x + hx;
        float cy = y + hy;
        for (int k = 0; k < CORNER_ORDER.length; k++) {
            int idx = CORNER_ORDER[k];
            float px = cornerX(idx, x, w);
            float py = cornerY(idx, y, h);
            int col = lerpColor(leftColor, rightColor, (px - x) / w);
            putVertex(px, py, (col >> 16 & 255) / 255f, (col >> 8 & 255) / 255f, (col & 255) / 255f,
                (col >>> 24 & 255) / 255f, px - cx, py - cy, hx, hy, rr, thickness);
        }
    }

    /**
     * 圆角矩形两个三角形的顶点顺序（{@code 0=左上 1=左下 2=右下 3=右上}）。
     *
     * <p>以前这里是每次调用现建的 {@code float[4][2]} + {@code int[6]}：界面里每帧要画上百个
     * 圆角矩形（卡片、面板、胶囊），等于每帧上千个短命对象，纯粹是给 GC 找事。
     */
    private static final int[] CORNER_ORDER = { 0, 1, 2, 0, 2, 3 };

    private static float cornerX(int idx, float x, float w) {
        return (idx == 2 || idx == 3) ? x + w : x;
    }

    private static float cornerY(int idx, float y, float h) {
        return (idx == 1 || idx == 2) ? y + h : y;
    }

    /** 两个 ARGB 之间线性插值。 */
    private static int lerpColor(int a, int b, float t) {
        if (t <= 0f) {
            return a;
        }
        if (t >= 1f) {
            return b;
        }
        int aa = (int) ((a >>> 24 & 255) + ((b >>> 24 & 255) - (a >>> 24 & 255)) * t);
        int ar = (int) ((a >> 16 & 255) + ((b >> 16 & 255) - (a >> 16 & 255)) * t);
        int ag = (int) ((a >> 8 & 255) + ((b >> 8 & 255) - (a >> 8 & 255)) * t);
        int ab = (int) ((a & 255) + ((b & 255) - (a & 255)) * t);
        return (aa & 255) << 24 | (ar & 255) << 16 | (ag & 255) << 8 | (ab & 255);
    }

    /** 圆角描边环：只画距离场边界 ±thickness/2 的一圈。 */
    public static void roundRectOutline(float x, float y, float w, float h, float radius, float thickness, int argb) {
        roundRectInternal(x, y, w, h, radius, thickness, argb);
    }

    private static void roundRectInternal(float x, float y, float w, float h, float radius, float stroke, int argb) {
        if (!active() || w <= 0f || h <= 0f) {
            return;
        }
        float a = (argb >>> 24 & 255) / 255f;
        if (a <= 0f) {
            return;
        }
        if (used + 6 * FLOATS_PER_VERT > DATA.length) {
            flush();
        }
        float r = (argb >> 16 & 255) / 255f;
        float g = (argb >> 8 & 255) / 255f;
        float b = (argb & 255) / 255f;
        float hx = w * 0.5f;
        float hy = h * 0.5f;
        float rr = Math.min(radius, Math.min(hx, hy));
        float cx = x + hx;
        float cy = y + hy;
        // 四个角：左上、左下、右下、右上（不建数组，见 CORNER_ORDER 的说明）
        for (int k = 0; k < CORNER_ORDER.length; k++) {
            int idx = CORNER_ORDER[k];
            float px = cornerX(idx, x, w);
            float py = cornerY(idx, y, h);
            putVertex(px, py, r, g, b, a, px - cx, py - cy, hx, hy, rr, stroke);
        }
    }

    /** 上传并绘制已累积的顶点。 */
    public static void flush() {
        if (!started || used <= 0) {
            return;
        }
        int verts = used / FLOATS_PER_VERT;
        frameVertices += verts;
        frameFlushes++;
        upload.clear();
        upload.put(DATA, 0, used);
        upload.flip();

        // 每次都自己绑定 program：suspend()/地图着色器/文字渲染/头像贴图都可能把 program 置 0 或换成别的，
        // 之前这里假设"进 flush 时 program 一定是我们自己"，一旦别人先解绑就会用 0 号程序画（黑屏/花屏）。
        GL20.glUseProgram(program);
        GL11.glDisable(GL11.GL_ALPHA_TEST);
        GL11.glDisable(GL11.GL_DEPTH_TEST);
        GL11.glDisable(GL11.GL_CULL_FACE);
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);

        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, vbo);
        GL15.glBufferData(GL15.GL_ARRAY_BUFFER, upload, GL15.GL_STREAM_DRAW);

        // 每次都重设属性指针：别的绘制可能动过全局顶点数组状态
        GL20.glEnableVertexAttribArray(0);
        GL20.glVertexAttribPointer(0, 3, GL11.GL_FLOAT, false, STRIDE_BYTES, 0L);
        GL20.glEnableVertexAttribArray(1);
        GL20.glVertexAttribPointer(1, 4, GL11.GL_FLOAT, false, STRIDE_BYTES, 12L);
        GL20.glEnableVertexAttribArray(2);
        GL20.glVertexAttribPointer(2, 2, GL11.GL_FLOAT, false, STRIDE_BYTES, 28L);
        GL20.glEnableVertexAttribArray(3);
        GL20.glVertexAttribPointer(3, 2, GL11.GL_FLOAT, false, STRIDE_BYTES, 36L);
        GL20.glEnableVertexAttribArray(4);
        GL20.glVertexAttribPointer(4, 1, GL11.GL_FLOAT, false, STRIDE_BYTES, 44L);
        GL20.glEnableVertexAttribArray(5);
        GL20.glVertexAttribPointer(5, 1, GL11.GL_FLOAT, false, STRIDE_BYTES, 48L);

        GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, verts);

        GL20.glDisableVertexAttribArray(0);
        GL20.glDisableVertexAttribArray(1);
        GL20.glDisableVertexAttribArray(2);
        GL20.glDisableVertexAttribArray(3);
        GL20.glDisableVertexAttribArray(4);
        GL20.glDisableVertexAttribArray(5);
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);

        HubDrawOrderCheck.beforeFlush(used);
        used = 0;
        // program 继续绑定：setMask/clearMask 紧接着就要设 uniform，下次 flush 也直接可用
    }

    // ==================== GL 状态快照 ====================

    /**
     * {@link #flush()} 会改动 4 个开关和混合函数。{@code begin()} 存下来、{@code end()} 还原，
     * 这样不管原版/MC 的状态缓存怎么记账，进出这一帧的状态都是同一份。
     */
    private static boolean stateSaved;
    private static boolean stBlend;
    private static boolean stAlpha;
    private static boolean stDepth;
    private static boolean stCull;
    private static int stBlendSrc;
    private static int stBlendDst;

    private static void saveState() {
        stBlend = GL11.glIsEnabled(GL11.GL_BLEND);
        stAlpha = GL11.glIsEnabled(GL11.GL_ALPHA_TEST);
        stDepth = GL11.glIsEnabled(GL11.GL_DEPTH_TEST);
        stCull = GL11.glIsEnabled(GL11.GL_CULL_FACE);
        stBlendSrc = GL11.glGetInteger(GL11.GL_BLEND_SRC);
        stBlendDst = GL11.glGetInteger(GL11.GL_BLEND_DST);
        stateSaved = true;
    }

    private static void restoreState() {
        if (!stateSaved) {
            return;
        }
        stateSaved = false;
        setCap(GL11.GL_BLEND, stBlend);
        setCap(GL11.GL_ALPHA_TEST, stAlpha);
        setCap(GL11.GL_DEPTH_TEST, stDepth);
        setCap(GL11.GL_CULL_FACE, stCull);
        GL11.glBlendFunc(stBlendSrc, stBlendDst);
    }

    private static void setCap(int capability, boolean on) {
        if (on) {
            GL11.glEnable(capability);
        } else {
            GL11.glDisable(capability);
        }
    }

    public static void close() {
        if (program > 0) {
            GL20.glDeleteProgram(program);
            program = -1;
        }
        if (vbo > 0) {
            GL15.glDeleteBuffers(vbo);
            vbo = -1;
        }
        started = false;
        used = 0;
    }

    // ==================== 初始化 ====================

    private static boolean ensure() {
        if (program > 0) {
            return true;
        }
        if (failed) {
            return false;
        }
        try {
            program = buildProgram();
            uOffset = GL20.glGetUniformLocation(program, "uOffset");
            uScale = GL20.glGetUniformLocation(program, "uScale");
            uFrame = GL20.glGetUniformLocation(program, "uFrame");
            uPivot = GL20.glGetUniformLocation(program, "uPivot");
            uTilt = GL20.glGetUniformLocation(program, "uTilt");
            uYaw = GL20.glGetUniformLocation(program, "uYaw");
            uViewScale = GL20.glGetUniformLocation(program, "uViewScale");
            uShiftX = GL20.glGetUniformLocation(program, "uShiftX");
            uCamDist = GL20.glGetUniformLocation(program, "uCamDist");
            uFocal = GL20.glGetUniformLocation(program, "uFocal");
            uDepthGain = GL20.glGetUniformLocation(program, "uDepthGain");
            uMask = GL20.glGetUniformLocation(program, "uMask");
            uMaskOn = GL20.glGetUniformLocation(program, "uMaskOn");
            uLine = GL20.glGetUniformLocation(program, "uLine");
            uLineOn = GL20.glGetUniformLocation(program, "uLineOn");
            uGridCell = GL20.glGetUniformLocation(program, "uGridCell");
            uGridLine = GL20.glGetUniformLocation(program, "uGridLine");
            uGridStrength = GL20.glGetUniformLocation(program, "uGridStrength");
            uGridColor = GL20.glGetUniformLocation(program, "uGridColor");
            uContourPitch = GL20.glGetUniformLocation(program, "uContourPitch");
            uContourWarp = GL20.glGetUniformLocation(program, "uContourWarp");
            uContourCell = GL20.glGetUniformLocation(program, "uContourCell");
            uContourLine = GL20.glGetUniformLocation(program, "uContourLine");
            uContourStrength = GL20.glGetUniformLocation(program, "uContourStrength");
            uContourFaint = GL20.glGetUniformLocation(program, "uContourFaint");
            uContourAccent = GL20.glGetUniformLocation(program, "uContourAccent");
            uContourColor = GL20.glGetUniformLocation(program, "uContourColor");
            vbo = GL15.glGenBuffers();
            upload = BufferUtils.createFloatBuffer(MAX_VERTS * FLOATS_PER_VERT);
            EyeOfHarmonyBuffer.LOGGER.info("[EOHB][hub] solid batch ready (program={})", program);
            return true;
        } catch (Throwable t) {
            failed = true;
            EyeOfHarmonyBuffer.LOGGER.error("[EOHB][hub] solid batch shader 编译失败", t);
            return false;
        }
    }

    private static int buildProgram() {
        int vs = compile(GL20.GL_VERTEX_SHADER, HubGlBatchShader.VS);
        int fs = compile(GL20.GL_FRAGMENT_SHADER, HubGlBatchShader.FS);
        int id = GL20.glCreateProgram();
        GL20.glAttachShader(id, vs);
        GL20.glAttachShader(id, fs);
        GL20.glBindAttribLocation(id, 0, "Position");
        GL20.glBindAttribLocation(id, 1, "Color");
        GL20.glBindAttribLocation(id, 2, "SdfLocal");
        GL20.glBindAttribLocation(id, 3, "SdfHalf");
        GL20.glBindAttribLocation(id, 4, "SdfRadius");
        GL20.glBindAttribLocation(id, 5, "SdfStroke");
        GL20.glLinkProgram(id);
        if (GL20.glGetProgrami(id, GL20.GL_LINK_STATUS) == 0) {
            throw new IllegalStateException("link failed: " + GL20.glGetProgramInfoLog(id, 4096));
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
            throw new IllegalStateException("compile failed: " + GL20.glGetShaderInfoLog(shader, 4096));
        }
        return shader;
    }
}
