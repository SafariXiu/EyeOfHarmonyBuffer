package com.EyeOfHarmonyBuffer.client.hub.draw;

/**
 * Hub 的矢量图标库。
 *
 * <p>全部用 {@link HubDraw} 的图元现画，<b>不依赖任何贴图</b>：
 * 好处是任意分辨率/缩放都不糊、不需要美术资源管线，也避免和资源包冲突；
 * 代价是每个图标都要手写几何。参考图里的图标本身就是纯黑实心象形字，
 * 这种"几何拼"的方式足够还原。
 *
 * <p>尺寸约定：{@code size} 是图标的外接方框边长，图标以 (cx, cy) 为中心。
 */
public final class HubIcons {

    private HubIcons() {}

    /** 按 id 绘制图标；未知 id 退化成一个菱形，保证永远不会画不出来。 */
    public static void draw(String id, float cx, float cy, float size, int argb) {
        if (id == null || size <= 0f) {
            return;
        }
        float h = size * 0.5f;
        switch (id) {
            case "gear":
                gear(cx, cy, h, argb);
                break;
            case "mail":
                mail(cx, cy, h, argb);
                break;
            case "warning":
                warning(cx, cy, h, argb);
                break;
            case "power":
                power(cx, cy, h, argb);
                break;
            case "trophy":
                trophy(cx, cy, h, argb);
                break;
            case "chart":
                chart(cx, cy, h, argb);
                break;
            case "network":
                network(cx, cy, h, argb);
                break;
            case "map":
                map(cx, cy, h, argb);
                break;
            case "book":
                book(cx, cy, h, argb);
                break;
            case "hex":
                polygon(cx, cy, h * 0.92f, 6, 0f, 3f, argb);
                break;
            case "orbit":
                orbit(cx, cy, h, argb);
                break;
            case "atom":
                atom(cx, cy, h, argb);
                break;
            case "arrow":
                arrow(cx, cy, h, argb);
                break;
            case "globe":
                globe(cx, cy, h, argb);
                break;
            case "flask":
                flask(cx, cy, h, argb);
                break;
            case "wrench":
                wrench(cx, cy, h, argb);
                break;
            case "portal":
                portal(cx, cy, h, argb);
                break;
            case "star":
                star(cx, cy, h, argb);
                break;
            case "bolt":
                bolt(cx, cy, h, argb);
                break;
            case "tree":
                tree(cx, cy, h, argb);
                break;
            case "euEnergy":
                euEnergy(cx, cy, h, argb);
                break;
            case "gearSolid":
                gearSolid(cx, cy, h, argb);
                break;
            case "mailSolid":
                mailSolid(cx, cy, h, argb);
                break;
            case "warningSolid":
                warningSolid(cx, cy, h, argb);
                break;
            default:
                HubDraw.circle(cx, cy, h * 0.45f, argb, 4);
                break;
        }
    }

    /** 压暗 RGB、保留 alpha（实心图标的内部细节用）。 */
    private static int shade(int argb, float mul) {
        int a = argb >>> 24 & 0xFF;
        int r = (int) ((argb >> 16 & 0xFF) * mul);
        int g = (int) ((argb >> 8 & 0xFF) * mul);
        int b = (int) ((argb & 0xFF) * mul);
        return a << 24 | r << 16 | g << 8 | b;
    }

    // ==================== 图元辅助 ====================

    /** 正多边形描边。角度 0 指向 +X，顺时针。 */
    private static void polygon(float cx, float cy, float r, int sides, float startDeg, float thick, int argb) {
        float[] xs = new float[sides];
        float[] ys = new float[sides];
        for (int i = 0; i < sides; i++) {
            double a = Math.toRadians(startDeg + 360.0 * i / sides);
            xs[i] = cx + (float) Math.cos(a) * r;
            ys[i] = cy + (float) Math.sin(a) * r;
        }
        for (int i = 0; i < sides; i++) {
            int j = (i + 1) % sides;
            HubDraw.line(xs[i], ys[i], xs[j], ys[j], argb, thick);
        }
    }

    private static void dot(float cx, float cy, float r, int argb) {
        HubDraw.circle(cx, cy, r, argb, 16);
    }

    // ==================== 具体图标 ====================

    private static void gear(float cx, float cy, float h, int argb) {
        float ringOuter = h * 0.66f;
        HubDraw.ring(cx, cy, ringOuter, ringOuter - 3f, argb, 32);
        for (int i = 0; i < 8; i++) {
            double a = Math.toRadians(360.0 * i / 8);
            float c = (float) Math.cos(a);
            float s = (float) Math.sin(a);
            HubDraw.line(cx + c * ringOuter, cy + s * ringOuter, cx + c * h, cy + s * h, argb, 5f);
        }
        HubDraw.ring(cx, cy, ringOuter * 0.42f, ringOuter * 0.42f - 3f, argb, 20);
    }

    /** 小树：实心三角树冠 + 树干，和左侧竖黄条同一种"纯实心象形"风格。 */
    private static void tree(float cx, float cy, float h, int argb) {
        float halfW = h * 0.80f;
        float top = cy - h;
        float base = cy + h * 0.15f;
        HubDraw.triangle(cx, top, cx - halfW, base, cx + halfW, base, argb);
        HubDraw.rect(cx - h * 0.14f, base - 1f, h * 0.28f, cy + h - base + 1f, argb);
    }

    /**
     * 无线 EU：闪电 + 断开的圆环（上下两段弧、左右各留一个缺口）。
     *
     * <p>单色，走 {@link #draw} 的常规通道。
     */
    private static void euEnergy(float cx, float cy, float h, int argb) {
        HubDraw.arc(cx, cy, h * 0.96f, h * 0.96f - h * 0.15f, 32f, 148f, argb, 40);
        HubDraw.arc(cx, cy, h * 0.96f, h * 0.96f - h * 0.15f, 212f, 328f, argb, 40);
        bolt(cx, cy + h * 0.02f, h * 0.62f, argb);
    }

    /**
     * 源石能量：<b>金色尖顶六边形</b>（被一条 45° 斜线切成两块、左下角填金）
     * + 内部<b>橙色缺口方块</b>（缺口在右上边）。
     *
     * <p>两个颜色分开传，所以不走 {@link #draw} 的单色通道。
     */
    public static void drawOrundum(float cx, float cy, float size, int gold, int orange) {
        if (size <= 0f) {
            return;
        }
        float h = size * 0.5f;
        float r = h * 0.98f;
        float[] px = new float[6];
        float[] py = new float[6];
        for (int i = 0; i < 6; i++) {
            double a = Math.toRadians(-90 + 60 * i);
            px[i] = cx + (float) Math.cos(a) * r;
            py[i] = cy + (float) Math.sin(a) * r;
        }
        float thick = Math.max(1.6f, h * 0.17f);
        // 切线：45° 斜线，过 (cx, cy + 0.22h)；法向指向左下 → 保留左下那一半
        float dx = 0.7071068f;
        float dy = 0.7071068f;
        float qx = cx;
        float qy = cy + h * 0.22f;

        // 1) 左下角填充：整块六边形用半平面蒙版裁成一半
        HubDraw.setLineMask(-dx, -dy, qx, qy);
        for (int i = 0; i < 6; i++) {
            int j = (i + 1) % 6;
            HubDraw.triangle(cx, cy, px[i], py[i], px[j], py[j], gold);
        }
        HubDraw.clearLineMask();

        // 2) 六边形描边
        for (int i = 0; i < 6; i++) {
            int j = (i + 1) % 6;
            HubDraw.line(px[i], py[i], px[j], py[j], gold, thick);
        }

        // 3) 切线本体：求它与六边形两条边的交点，连一条直线
        float hitX0 = 0f;
        float hitY0 = 0f;
        float hitX1 = 0f;
        float hitY1 = 0f;
        int hits = 0;
        for (int i = 0; i < 6 && hits < 2; i++) {
            int j = (i + 1) % 6;
            float ex = px[j] - px[i];
            float ey = py[j] - py[i];
            float den = dx * ey - dy * ex;
            if (Math.abs(den) < 1.0e-6f) {
                continue;
            }
            float t = ((px[i] - qx) * ey - (py[i] - qy) * ex) / den;
            float s = ((px[i] - qx) * dy - (py[i] - qy) * dx) / -den;
            if (s >= 0f && s <= 1f) {
                if (hits == 0) {
                    hitX0 = qx + dx * t;
                    hitY0 = qy + dy * t;
                } else {
                    hitX1 = qx + dx * t;
                    hitY1 = qy + dy * t;
                }
                hits++;
            }
        }
        if (hits == 2) {
            HubDraw.line(hitX0, hitY0, hitX1, hitY1, gold, thick);
        }

        // 4) 橙色缺口方块：右上边留 25% 的缺口
        float d2 = h * 0.46f;
        float topX = cx;
        float topY = cy - d2;
        float rightX = cx + d2;
        float rightY = cy;
        float botX = cx;
        float botY = cy + d2;
        float leftX = cx - d2;
        float leftY = cy;
        float ow = Math.max(1.6f, h * 0.16f);
        HubDraw.line(topX + (rightX - topX) * 0.78f, topY + (rightY - topY) * 0.78f, topX, topY, orange, ow);
        HubDraw.line(topX, topY, leftX, leftY, orange, ow);
        HubDraw.line(leftX, leftY, botX, botY, orange, ow);
        HubDraw.line(botX, botY, rightX, rightY, orange, ow);
    }

    /** 实心齿轮：8 个粗齿 + 带孔圆盘（原版是实心块，不是线稿）。 */
    private static void gearSolid(float cx, float cy, float h, int argb) {
        float rBody = h * 0.64f;
        float rHole = h * 0.24f;
        float rTooth = h * 0.96f;
        for (int i = 0; i < 8; i++) {
            double a = Math.toRadians(45.0 * i + 22.5);
            float c = (float) Math.cos(a);
            float s = (float) Math.sin(a);
            HubDraw.line(cx + c * rBody * 0.8f, cy + s * rBody * 0.8f, cx + c * rTooth, cy + s * rTooth,
                argb, h * 0.34f);
        }
        HubDraw.ring(cx, cy, rBody, rHole, argb, 40);
    }

    /** 实心信封：实心矩形 + 深色人字折线 + 底边。 */
    private static void mailSolid(float cx, float cy, float h, int argb) {
        float w = h * 1.62f;
        float hh = h * 1.06f;
        float x0 = cx - w * 0.5f;
        float y0 = cy - hh * 0.5f;
        HubDraw.rect(x0, y0, w, hh, argb);
        int inner = shade(argb, 0.30f);
        HubDraw.line(x0, y0, cx, y0 + hh * 0.58f, inner, h * 0.13f);
        HubDraw.line(x0 + w, y0, cx, y0 + hh * 0.58f, inner, h * 0.13f);
        HubDraw.line(x0, y0 + hh, x0 + w, y0 + hh, inner, h * 0.10f);
    }

    /** 实心警告三角（<b>等边</b>）+ 深色感叹号。 */
    private static void warningSolid(float cx, float cy, float h, int argb) {
        // 等边三角形，但底边宽度就取图标框宽（2h），高 = 2h·√3/2 —— 这样不会比另外两个显大
        float halfW = h;
        float halfH = h * 0.8660254f;
        float top = cy - halfH;
        float base = cy + halfH;
        HubDraw.triangle(cx, top, cx - halfW, base, cx + halfW, base, argb);
        int inner = shade(argb, 0.22f);
        HubDraw.rect(cx - h * 0.09f, cy - halfH * 0.42f, h * 0.18f, h * 0.56f, inner);
        HubDraw.rect(cx - h * 0.09f, cy + halfH * 0.42f, h * 0.18f, h * 0.16f, inner);
    }

    private static void mail(float cx, float cy, float h, int argb) {
        float w = h * 1.55f;
        float hh = h * 1.02f;
        HubDraw.rectOutline(cx - w * 0.5f, cy - hh * 0.5f, w, hh, argb, 2.5f);
        HubDraw.line(cx - w * 0.5f, cy - hh * 0.5f, cx, cy + hh * 0.05f, argb, 2.5f);
        HubDraw.line(cx + w * 0.5f, cy - hh * 0.5f, cx, cy + hh * 0.05f, argb, 2.5f);
    }

    private static void warning(float cx, float cy, float h, int argb) {
        float r = h * 0.95f;
        float topY = cy - r * 0.85f;
        float leftX = cx - r * 0.86f;
        float rightX = cx + r * 0.86f;
        float botY = cy + r * 0.62f;
        HubDraw.line(leftX, botY, cx, topY, argb, 3f);
        HubDraw.line(rightX, botY, cx, topY, argb, 3f);
        HubDraw.line(leftX, botY, rightX, botY, argb, 3f);
        HubDraw.rect(cx - 1.8f, cy - r * 0.28f, 3.6f, r * 0.55f, argb);
        dot(cx, cy + r * 0.42f, 2.2f, argb);
    }

    private static void power(float cx, float cy, float h, int argb) {
        float r = h * 0.78f;
        HubDraw.arc(cx, cy + h * 0.08f, r, r - 3f, -60f, 240f, argb, 40);
        HubDraw.rect(cx - 2.4f, cy - r * 0.95f, 4.8f, r * 0.85f, argb);
    }

    private static void trophy(float cx, float cy, float h, int argb) {
        float w = h * 1.1f;
        HubDraw.rect(cx - w * 0.5f, cy - h * 0.72f, w, h * 0.34f, argb);
        HubDraw.line(cx - w * 0.34f, cy - h * 0.38f, cx - w * 0.12f, cy + h * 0.10f, argb, 3f);
        HubDraw.line(cx + w * 0.34f, cy - h * 0.38f, cx + w * 0.12f, cy + h * 0.10f, argb, 3f);
        HubDraw.rect(cx - 2.2f, cy + h * 0.08f, 4.4f, h * 0.42f, argb);
        HubDraw.rect(cx - w * 0.36f, cy + h * 0.50f, w * 0.72f, h * 0.16f, argb);
    }

    private static void chart(float cx, float cy, float h, int argb) {
        float baseY = cy + h * 0.72f;
        float bw = h * 0.26f;
        float[] hs = { 0.42f, 0.66f, 0.92f, 1.24f };
        for (int i = 0; i < hs.length; i++) {
            float x = cx - h * 0.72f + i * (h * 0.40f);
            float bh = h * hs[i];
            HubDraw.rect(x, baseY - bh, bw, bh, argb);
        }
    }

    private static void network(float cx, float cy, float h, int argb) {
        float topY = cy - h * 0.66f;
        float kidY = cy + h * 0.62f;
        HubDraw.line(cx, topY, cx - h * 0.66f, kidY, argb, 2.5f);
        HubDraw.line(cx, topY, cx + h * 0.66f, kidY, argb, 2.5f);
        HubDraw.line(cx, topY, cx, kidY, argb, 2.5f);
        dot(cx, topY, h * 0.20f, argb);
        dot(cx - h * 0.66f, kidY, h * 0.17f, argb);
        dot(cx, kidY, h * 0.17f, argb);
        dot(cx + h * 0.66f, kidY, h * 0.17f, argb);
    }

    private static void map(float cx, float cy, float h, int argb) {
        float w = h * 1.6f;
        float hh = h * 1.05f;
        HubDraw.rectOutline(cx - w * 0.5f, cy - hh * 0.5f, w, hh, argb, 2.5f);
        HubDraw.line(cx - w * 0.16f, cy - hh * 0.5f, cx - w * 0.16f, cy + hh * 0.5f, argb, 2f);
        HubDraw.line(cx + w * 0.16f, cy - hh * 0.5f, cx + w * 0.16f, cy + hh * 0.5f, argb, 2f);
        HubDraw.line(cx - w * 0.16f, cy - hh * 0.1f, cx + w * 0.16f, cy - hh * 0.24f, argb, 2f);
    }

    private static void book(float cx, float cy, float h, int argb) {
        float w = h * 1.25f;
        float hh = h * 1.45f;
        HubDraw.rectOutline(cx - w * 0.5f, cy - hh * 0.5f, w, hh, argb, 2.5f);
        HubDraw.rect(cx - w * 0.5f, cy - hh * 0.5f, w * 0.20f, hh, argb);
        for (int i = 0; i < 3; i++) {
            float y = cy - hh * 0.22f + i * hh * 0.22f;
            HubDraw.line(cx - w * 0.16f, y, cx + w * 0.36f, y, argb, 2f);
        }
    }

    private static void orbit(float cx, float cy, float h, int argb) {
        HubDraw.ring(cx, cy, h * 0.92f, h * 0.92f - 2.5f, argb, 40);
        dot(cx, cy, h * 0.26f, argb);
        dot(cx + h * 0.92f, cy, h * 0.13f, argb);
        dot(cx - h * 0.65f, cy + h * 0.62f, h * 0.10f, argb);
    }

    private static void atom(float cx, float cy, float h, int argb) {
        dot(cx, cy, h * 0.16f, argb);
        HubDraw.arc(cx, cy, h * 0.92f, h * 0.92f - 2f, 0f, 360f, argb, 40);
        HubDraw.line(cx - h * 0.86f, cy - h * 0.50f, cx + h * 0.86f, cy + h * 0.50f, argb, 2f);
        HubDraw.line(cx - h * 0.86f, cy + h * 0.50f, cx + h * 0.86f, cy - h * 0.50f, argb, 2f);
    }

    private static void arrow(float cx, float cy, float h, int argb) {
        HubDraw.line(cx - h * 0.72f, cy, cx + h * 0.72f, cy, argb, 3.5f);
        HubDraw.line(cx + h * 0.18f, cy - h * 0.46f, cx + h * 0.72f, cy, argb, 3.5f);
        HubDraw.line(cx + h * 0.18f, cy + h * 0.46f, cx + h * 0.72f, cy, argb, 3.5f);
    }

    private static void globe(float cx, float cy, float h, int argb) {
        HubDraw.ring(cx, cy, h * 0.92f, h * 0.92f - 2.5f, argb, 40);
        HubDraw.line(cx - h * 0.92f, cy, cx + h * 0.92f, cy, argb, 2f);
        HubDraw.line(cx, cy - h * 0.92f, cx, cy + h * 0.92f, argb, 2f);
        HubDraw.arc(cx, cy, h * 0.92f, h * 0.92f - 2.5f, 200f, 340f, argb, 30);
    }

    private static void flask(float cx, float cy, float h, int argb) {
        HubDraw.rect(cx - h * 0.16f, cy - h * 0.9f, h * 0.32f, h * 0.5f, argb);
        HubDraw.line(cx - h * 0.16f, cy - h * 0.42f, cx - h * 0.72f, cy + h * 0.78f, argb, 2.5f);
        HubDraw.line(cx + h * 0.16f, cy - h * 0.42f, cx + h * 0.72f, cy + h * 0.78f, argb, 2.5f);
        HubDraw.line(cx - h * 0.72f, cy + h * 0.78f, cx + h * 0.72f, cy + h * 0.78f, argb, 2.5f);
        HubDraw.rect(cx - h * 0.60f, cy + h * 0.30f, h * 1.2f, h * 0.30f, argb);
    }

    private static void wrench(float cx, float cy, float h, int argb) {
        HubDraw.line(cx - h * 0.46f, cy + h * 0.46f, cx + h * 0.34f, cy - h * 0.34f, argb, 5f);
        HubDraw.ring(cx + h * 0.52f, cy - h * 0.52f, h * 0.42f, h * 0.42f - 4f, argb, 20);
        HubDraw.ring(cx - h * 0.64f, cy + h * 0.64f, h * 0.30f, h * 0.30f - 3f, argb, 16);
    }

    private static void portal(float cx, float cy, float h, int argb) {
        HubDraw.ring(cx, cy, h * 0.92f, h * 0.92f - 3f, argb, 40);
        HubDraw.ring(cx, cy, h * 0.42f, h * 0.42f - 5f, argb, 24);
    }

    /** 闪电（体力/能量图标）：两段斜四边形拼成。 */
    private static void bolt(float cx, float cy, float h, int argb) {
        HubDraw.quad(cx - h * 0.10f, cy - h * 0.95f, cx + h * 0.55f, cy - h * 0.95f, cx + h * 0.05f, cy + h * 0.05f,
            cx - h * 0.55f, cy + h * 0.05f, argb);
        HubDraw.quad(cx - h * 0.05f, cy - h * 0.05f, cx + h * 0.55f, cy - h * 0.05f, cx + h * 0.10f, cy + h * 0.95f,
            cx - h * 0.55f, cy + h * 0.95f, argb);
    }

    private static void star(float cx, float cy, float h, int argb) {
        HubDraw.line(cx, cy - h * 0.95f, cx, cy + h * 0.95f, argb, 3f);
        HubDraw.line(cx - h * 0.95f, cy, cx + h * 0.95f, cy, argb, 3f);
        HubDraw.line(cx - h * 0.55f, cy - h * 0.55f, cx + h * 0.55f, cy + h * 0.55f, argb, 2.5f);
        HubDraw.line(cx - h * 0.55f, cy + h * 0.55f, cx + h * 0.55f, cy - h * 0.55f, argb, 2.5f);
    }
}
