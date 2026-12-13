package com.EyeOfHarmonyBuffer.client.hub.map;

import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;

import java.nio.IntBuffer;

/**
 * 地图纹理的 <b>GL 侧</b>：只管 gen / bind / texSubImage / delete。
 *
 * <p>像素怎么算出来的在 {@link HubMapBaker}（纯 CPU，可在工作线程跑）。
 * 两边分开的好处：出问题时能一眼分清是"算错了"还是"传错了/绑错了"。
 *
 * <p>为什么不用 {@code DynamicTexture}：那条路要先注册 {@code ResourceLocation}、
 * 再让 TextureManager 去绑定，中间隔着资源重载、包装对象、状态管理器好几层；
 * 一旦哪一层没按预期工作，表现就是"纹理是空的、画出来完全透明"，而且不报错。
 * 裸 GL 只有 gen/bind/texSubImage 三步，出问题一眼能看出来。
 *
 * <p>像素格式按原版惯例走 {@code GL_BGRA + GL_UNSIGNED_INT_8_8_8_8_REV}：
 * 小端机器上 int 的 0xAARRGGBB 正好落成 BGRA 字节序，省掉逐字节搬运。
 */
public final class HubMapTexture {

    /** 纹理边长（像素）。烘焙输出必须同尺寸，见 {@link HubMapBaker#bakePixels}。 */
    public static final int SIZE = 512;

    private int glId = -1;

    public boolean ready() {
        return glId > 0;
    }

    public int id() {
        return glId;
    }

    /** 主线程：确保 GL 纹理已创建（未烘焙前是全透明）。 */
    public void ensure() {
        if (glId > 0) {
            return;
        }
        glId = GL11.glGenTextures();
        int prev = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, glId);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL11.GL_CLAMP);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL11.GL_CLAMP);
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA, SIZE, SIZE, 0, GL12.GL_BGRA,
            GL12.GL_UNSIGNED_INT_8_8_8_8_REV, (IntBuffer) null);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, prev);
    }

    /** 上传中转缓冲：复用（512x512 的 int 缓冲是 1MB，每次重采都新造一份纯属浪费）。 */
    private IntBuffer uploadBuf;

    /** 主线程：上传烘焙好的像素（行 0 = 北，与 {@link HubMapBaker} 的约定一致）。 */
    public void upload(int[] pixels) {
        ensure();
        if (pixels == null || pixels.length != SIZE * SIZE) {
            return;
        }
        if (uploadBuf == null) {
            uploadBuf = BufferUtils.createIntBuffer(SIZE * SIZE);
        }
        uploadBuf.clear();
        uploadBuf.put(pixels);
        uploadBuf.flip();
        IntBuffer buf = uploadBuf;
        // 保存/还原当前绑定：直接 glBindTexture 会绕过 Angelica 的状态缓存，
        // 还原好就不会让后续的原版绘制拿到错的纹理。
        int prev = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, glId);
        GL11.glTexSubImage2D(GL11.GL_TEXTURE_2D, 0, 0, 0, SIZE, SIZE, GL12.GL_BGRA,
            GL12.GL_UNSIGNED_INT_8_8_8_8_REV, buf);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, prev);
    }

    public void delete() {
        if (glId > 0) {
            GL11.glDeleteTextures(glId);
            glId = -1;
        }
    }
}
