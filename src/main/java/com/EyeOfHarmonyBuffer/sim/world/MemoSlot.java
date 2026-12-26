package com.EyeOfHarmonyBuffer.sim.world;

import java.util.function.Supplier;

/**
 * 一个**在求解求值模式下自动旁路**的 ThreadLocal 记忆槽（访问模式边界，2026-12-07）。
 *
 * <p><b>为什么需要它</b>：本仓的缓存是按"程序化采样"设计的——同一个 (x,z) 的答案永不改变。
 * 但 M(x) 是"求解求值"：同一个 (x,z) 的答案随状态 x 改变。两者共用一份缓存 ⟹ 缓存变成隐藏状态
 * （实测：大网格两次 M(x) 差 1e-8；任何清理反而恶化到 5.13～7868）。
 *
 * <p><b>语义</b>：{@link #get()} 在 {@link World#inSolve()} 为真时返回一个**全新的初始值**
 * （即读不到旧值、写入也写进一次性的对象），因此等价于"本次不缓存"；
 * 但它**不清空**底层存储⟹ 退出求解模式后，P 模式（世界生成）仍然复用原有内容。
 * 这一点是关键的：清空会破坏一次性初始化（已实测），旁路不会。
 *
 * <p><b>只能用于"纯值缓存"</b>：旁路后结果必须不变（只是变慢）。
 * 若某个缓存在旁路后会改变控制流（例如"自旋期间嵌套调用返回 1.0"这种），
 * 它属于语义耦合缓存，不能换成这个类（见 SoilMoisture.MEMO 的实测反例）。
 */
public final class MemoSlot<T> extends ThreadLocal<T> {

    private final Supplier<T> init;

    public MemoSlot(Supplier<T> init) {
        this.init = init;
    }

    @Override
    protected T initialValue() {
        return init.get();
    }

    @Override
    public T get() {
        // 求解模式：每次给一个全新的初始值 ⟹ 等价于旁路（不清空、不读旧值）。
        if (World.inSolve()) return init.get();
        return super.get();
    }

    @Override public void set(T value) {
        if (!World.inSolve()) super.set(value);
    }

    @Override public void remove() {
        if (!World.inSolve()) super.remove();
    }
}
