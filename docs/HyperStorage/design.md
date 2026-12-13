# 超维仓储（HyperStorage）设计文档

> 状态：设计稿（Design Spike）。**只做设计，不改生产代码。**
> 版本：v2（2026-12-13）—— 数量模型从 long 饱和改为 BigInteger 精确模型。
> 目标环境：Minecraft 1.7.10 / GTNH；GT5-Unofficial 5.09.54.20；AE2 rv3-beta-998；GTNHLib 0.11.24；ModularUI2 2.3.79。
> Java：仓库已启用 jvmDowngrader（downgradeTargetVersion=8，multi-release 17/21/25），运行时是 Java 17/21/25，但主代码仍应按 Java 8 字节码约束来写。
> 相关现有代码：[GTCM_MultiMachineBase.java](../../src/main/java/com/EyeOfHarmonyBuffer/common/multiMachineClasses/GTCM_MultiMachineBase.java)、[OrundumWirelessMultiMachineBase.java](../../src/main/java/com/EyeOfHarmonyBuffer/common/multiMachineClasses/OrundumWirelessMultiMachineBase.java)、[WirelessComputeManager.java](../../src/main/java/com/EyeOfHarmonyBuffer/common/multiMachineClasses/WirelessComputeNetwork/WirelessComputeManager.java)、[DysonCore.java](../../src/main/java/com/EyeOfHarmonyBuffer/common/Machine/ArknightsMachine/Dyson/DysonCore.java)。

---

## 0. 结论先行

这个模块不应该做成「一个容量特别大的 AE2 存储元件」，而应该做成一个**独立的存储账本（Ledger）**，AE2 只作为可选网关：

1. **账本层**：稀疏哈希表，按需创建类型；每类数量用 BigInteger 精确计数（小值走 long 快路径，溢出提升到 BigCell）；256 个 hash 段，段内开放寻址。查找 O(1)，不随类型数线性变慢。
2. **流水层**：每次入库/出库都带「原因 + 节点」上下文；每个类型维护终身 in/out/consumed/produced 计数；热类型额外维护 60 个 1 秒桶。统计由「变动条目」驱动，绝不每 tick 扫全表。
3. **接入层**：GT 总线/仓、玩家终端、AE2 网关、跨网络桥。所有接入都走同一个事务 API，服务端单线程提交。
4. **持久化**：TE 的 NBT 只存 network UUID 和节点配置；真正的数据在世界级 manifest + 256 个段文件 + 追加日志里。保存时序优先保证「不刷物品」，其次才是「不丢最近几秒」。
5. **吞吐与容量解耦**：容量逻辑上无限，吞吐有限（ops/tick、EU/t、等级），这是玩法平衡的核心。

一句话：**容量无限靠稀疏账本，实时统计靠增量计数，工程稳定靠分段持久化和单写者事务。**

---

## 1. 需求拆解

### 1.1 功能需求

| 编号 | 需求 | 说明 |
| --- | --- | --- |
| F1 | 无限种物品 | 不预分配槽位；类型第一次出现时创建；类型数由内存和配置决定，不设硬编码上限 |
| F2 | 无限种流体 | FluidStack 身份；含 NBT 变体 |
| F3 | 无限种气体 | GTNH 里气体本质是 FluidStack 的一种状态；见第 5.6 节，不另开一套账本 |
| F4 | 每种无限个 | 每类数量 BigInteger；不设 64 位上限；小值内存内联，溢出精确提升；显示科学计数法/完整值 |
| F5 | 实时流动统计 | 每类的入库、出库、消耗、产出、净变化；1 秒/1 分/1 时窗口 |
| F6 | 按节点归因 | 能回答「是哪台机器吃掉了这些铁」 |
| F7 | 玩家终端 | 搜索、分页、取出、存入、排序；不一次性同步全库 |
| F8 | 机器接入 | GT 输入/输出总线、流体仓、气体仓；可选 AE2 网关 |
| F9 | 多人/队伍 | 网络归属、权限、审计 |
| F10 | 崩溃安全 | 世界保存/崩溃后不复制物品；可恢复 |

### 1.2 非功能需求

| 编号 | 需求 | 目标 |
| --- | --- | --- |
| N1 | 类型规模 | 1M 小值类型可在线运行；全大数时建议 250k~500k；配置可调 |
| N2 | 操作延迟 | 小值单次查找/插入/取出 < 300ns（1M 类型下）；大值 < 1us（256~1024 bit） |
| N3 | tick 预算 | 10k 次操作 + 统计结算 < 3ms/tick |
| N4 | 终端响应 | 单页 50 条 < 20ms；搜索 1M 类型 5~15ms（可取消/分帧） |
| N5 | 保存 | 全量快照 1M 类型 50~150ms（后台），不阻塞正常 tick |
| N6 | 内存 | 1M 小值类型约 100~140MB；1M 全大数约 400MB+（见 5.8.6） |
| N7 | 兼容 | 不破坏 GT/AE2 现有行为；AE2 不可用时模块仍可工作 |

### 1.3 明确不做

- 不做「数学意义上的无限」：类型数受内存约束，单值受 maxMagnitudeBytes/内存约束。本文的「无限」是无固定逻辑上限 + 工程可扩展；数量语义本身没有 64 位上限。
- 不做 AE2 全库镜像：AE2 的网络物品列表和终端同步是按类型数工作的，全库镜像会把 AE2 拖死。
- 不做每 tick 全表扫描的统计：统计必须是增量的。
- 不做「每个物品一个 TileEntity / 一个槽位」：那是最容易实现、也最先崩掉的做法。
- v1 不做自动合成（autocrafting）；先把存储、统计、接入做稳。

---

## 2. 「无限」的工程定义

把「无限」拆成五个维度，分别定边界。这是整个设计最重要的前提。

| 维度 | 逻辑语义 | 工程实现 | 实际上限 |
| --- | --- | --- | --- |
| 类型数 | 任意 item/meta/NBT、任意 fluid/NBT 都可以成为一个类型 | 稀疏哈希，按需创建，256 段 | 64 位哈希空间；实际由内存和 maxTypes 配置决定 |
| 单类数量 | 每类可以一直加 | BigInteger 精确计数；小值 long 快路径 + BigCell 提升 | 无 64 位语义上限；受单值字节上限和内存约束 |
| 网络总量 | 所有类型求和 | 混合 BigInteger 计数器，O(1) 维护 | 不参与每 tick 全表求和 |
| 吞吐 | 每秒能搬多少 | ops/tick × 单次上限；等级/EU/模块决定 | 有限，且必须有限 |
| 统计 | 每类进出多少 | 终身 BigInteger 计数 + 热类型时间窗 | 时间窗只保留热类型 |

### 2.1 为什么是 BigInteger，以及为什么不能每个字段都放 BigInteger

GTNH 已经是增量游戏：EOH、戴森球、无线 EU 等数值会轻松越过 long 的 9.22e18。存储账本如果再按 long 设计，迟早会在「库存/统计」上失真或卡死，所以数量语义必须是 BigInteger。

但「语义用 BigInteger」不等于「每个字段都放一个 BigInteger 对象」。1M 类型 ×（amount + totalIn + totalOut + tickIn + tickOut）= 5M 个 BigInteger，保守 300MB+，而且每次 add 都分配；GC 会先于性能崩。

因此采用 **BigInt 语义 + 混合表示**：

- API、持久化、网络协议全部以 BigInteger 为准，没有 9.22e18 上限；
- 内存里小值仍用 long 内联，溢出时才创建 BigCell（BigInteger 侧表）；这是编码优化，不是语义上限；
- 需要「全 BigInteger」时提供 forceBigInteger 模式（小网络/正确性测试），但不作为 1M 类型默认。

### 2.2 类型数的真实瓶颈

类型数受三件事约束：

1. **内存**：每类型约 100~140B（含 key 对象），1M 约 100~140MB，10M 约 1~1.4GB。
2. **保存**：全量快照与段文件大小；见第 8 节的分段设计。
3. **玩家可理解性**：几百万类型的终端如果没有搜索/分组，等于不可用。

因此 maxTypes 是一个**配置项**，默认建议 1,000,000；达到上限时明确报错（返回 TYPE_LIMIT），绝不静默丢弃物品。

### 2.3 高版本 Java 的边界

- 语法：仓库已启用 jvmDowngrader，可以用 records、switch 表达式、var 等现代语法；它们会被降级到 Java 8 字节码。
- API：核心账本尽量只用 Java 8 标准库。不要用虚拟线程、java.lang.foreign、较新的 NIO/序列化 API；这些在降级目标上不可靠。
- 多版本：17/21/25 的 multi-release 只用于客户端渲染等可选优化；存储核心走公共代码路径，避免「开发环境能跑、Java 8 客户端崩」。
- 并发：不要因为运行时是高版本 Java 就引入新的并发原语；账本仍然是服务端单线程模型。

---

## 3. 为什么不直接建在 AE2 存储单元上

AE2 是一个很好的参照，但它的不变量和本需求冲突：

| AE2 的机制 | 与本需求的冲突 |
| --- | --- |
| 存储元件按 byte 计容量，每个类型还占固定 byte | 容量有限；类型越多可用容量越少；无法「无限类型 + 无限数量」 |
| 单个元件类型数约 63/69 | 类型数有硬上限；百万类型需要海量元件 |
| 网络物品列表/终端按类型全量构建与同步 | 类型数一大，网络和客户端都被拖慢；这是 AE2 的设计前提（类型有界） |
| 存储总线是槽位视图 | 无法表达「无限类型」；只能一槽一类 |
| GT ME 总线本质是 16 个槽位 + 自动拉取 | 单槽 64 个；大量类型时要靠反复拉取，吞吐和统计都不好做 |
| AE2 的 IAEStack 在 GTNH 分支里是 long | 数量可以超过 int，但 cell 的 byte/type 限制仍在；只能说明「桥接可行」，不能说明「适合做底座」 |

补充说明：GTNH 的 AE2 分支确实把 IAEStack 的数量改成了 long（见 IAEStack.getStackSize），并且引入了 IAEStackType 注册表，这让「自定义 stack 类型」成为可能。但网络列表、终端、存储元件的模型仍然假设类型有界。把百万类型塞进 ICellProvider，会让 GridStorageCache 每次变更都枚举全部类型，这是不可接受的。

**结论**：账本自己做；AE2 只做「镜像网关」，把用户明确选择的少量类型暴露给 ME 网络；完整库用我们自己的终端。

---

## 4. 总体架构

    +---------------------------+     +---------------------------+
    | GT 机器 / 总线 / 仓        |     | 玩家终端 / 流量仪表盘      |
    | (IInventory / IFluidHandler)|    | (ModularUI2)              |
    +-------------+-------------+     +-------------+-------------+
                  |                                 |
                  v                                 v
    +---------------------------+     +---------------------------+
    | 接入层：Port / Bus / Hatch |     | 查询层：Search / Page     |
    | - 物品端口 / 流体端口       |     | - 服务端分页              |
    | - 气体端口                 |     | - 结果缓存                |
    | - 回收总线 / 补料总线       |     | - 5Hz 增量推送            |
    +-------------+-------------+     +-------------+-------------+
                  |                                 |
                  +----------------+----------------+
                                   |
                                   v
    +---------------------------------------------------------------+
    |                    Storage Network (UUID)                     |
    |                                                               |
    |  +---------------------+      +----------------------------+  |
    |  | Ledger              |      | Flow Tracker               |  |
    |  | 256 segments        |      | lifetime counters          |  |
    |  | open addressing     |      | 60 x 1s rings (hot keys)   |  |
    |  | BigInteger amounts  |      | node attribution           |  |
|  | + BigCell side table|      |                            |  |
    |  +---------------------+      +----------------------------+  |
    |  +---------------------+      +----------------------------+  |
    |  | Tx / Op Queue       |      | Node Registry              |  |
    |  | undo log, commit    |      | UUID, type, config, stats  |  |
    |  +---------------------+      +----------------------------+  |
    +-------------------------------+-------------------------------+
                                    |
                                    v
    +---------------------------------------------------------------+
    | Persistence                                                   |
    | WorldSavedData(manifest) + 256 segment files + WAL            |
    | 后台压缩 / 原子替换 / 崩溃重放                                  |
    +---------------------------------------------------------------+

分层职责：

| 层 | 职责 | 不应该做什么 |
| --- | --- | --- |
| L0 Key | 身份规范化、hash、比较、缓存 | 不做数量运算 |
| L1 Ledger | 数量、终身计数、段表、淘汰 | 不做 IO、不做网络 |
| L2 Flow | tick 增量、时间窗、节点/原因聚合 | 不做每 tick 全表扫描 |
| L3 Tx | 原子批量、回滚、提交 | 不直接写文件 |
| L4 Network | UUID、节点注册、tick 调度、预算 | 不做具体物品逻辑 |
| L5 Adapter | GT/AE2/玩家接口、批量搬运 | 不持有权威数量 |
| L6 Persistence | 快照、WAL、恢复 | 不在 tick 线程做重 IO |

---

## 5. 数据模型

### 5.1 SubstanceKey：类型身份

一个类型由「域 + 规范化载荷」唯一确定：

| 域 | 载荷 | 说明 |
| --- | --- | --- |
| ITEM | registry name + meta + canonical NBT | 不用数字 itemId 持久化；GTNH 有重映射风险 |
| FLUID | fluid registry name + canonical NBT | 液体和气体共用这个域 |
| GAS | 不单独存在 | 气体是 FLUID 上的 class 视图，见 5.6 |

SubstanceKey 的字段建议：

    final class SubstanceKey {
        byte domain;          // ITEM / FLUID
        byte substanceClass;  // ITEM / LIQUID / GAS / PLASMA / OTHER，仅展示与过滤
        byte[] payload;       // 规范化身份字节
        long hash1;           // 64 位
        long hash2;           // 64 位，降低碰撞
        String debugName;     // 可选，不参与相等
    }

相等规则：domain 相同 + payload 逐字节相同。substanceClass、debugName 不参与相等。hash1/hash2 只用于定位，碰撞时用 payload 兜底，所以逻辑上不因 hash 碰撞而合并类型。

hash 计算建议用 FNV-1a 64 或 Murmur3 混合，不要用 String.hashCode；要在 Java 8 上稳定、跨版本一致。持久化时存 payload，不存 hash（加载时重算）。

### 5.2 NBT 规范化

这是最容易埋雷的地方：

1. **递归按键名排序**：NBTTagCompound 内部是 HashMap，直接写字节顺序不稳定；必须自己遍历、排序、再写。
2. **数值类型保持原样**：byte/short/int/long 不互相归一，否则两个语义不同的物品会被合并。
3. **列表顺序保留**：列表是有序的，不要排序。
4. **不默认删除 display/RepairCost**：名字、附魔、书内容都是身份的一部分。只提供配置项让整合包选择「忽略某些 tag」。
5. **统一化放在适配层**：GT 的 GTOreDictUnificator 可以在入库前把等价物品映射到规范物品；不要在 Key 层偷偷合并。
6. **载荷上限**：单 key payload 建议上限 64KB（可配置）。超大 NBT（例如成书）超过上限时明确拒绝并提示，不截断。
7. **缓存**：ItemStack 到 Key 的转换要缓存；NBT 规范化结果（payload 字节）缓存在 Key 里；显示用 ItemStack 按需重建。

### 5.3 段与表

Ledger 固定 256 个段，段号取 hash1 的最高 8 位。每个段是一个独立的小表：

    Segment {
        int[] table;             // 0=空, -1=墓碑, 其它=条目下标+1
        SubstanceKey[] keys;
        long[] h2;               // 可选；也可只存 hash1 后比较 payload
        long[] amountLow;        // 小值快路径
        long[] totalInLow;
        long[] totalOutLow;
        long[] tickInLow;
        long[] tickOutLow;
        // 溢出条目：BigCell side table（entrySlot -> BigCell），见 5.8
        int[] lastAccessTick;
        byte[] flags;            // WATCHED / EMPTY / DIRTY / ...
        int[] freeSlots;
        int size, tombstones, mask;
    }

索引：段号 = hash1 >>> 56；表下标 = hash1 的低位 & mask；用线性探测；删除用墓碑，墓碑过多时重建。

为什么分段：

- 1M 类型 / 256 段 ≈ 每段 4k 条，单段扩容/重哈希只需 ~4k 次搬移，不会出现百万级 rehash 卡顿。
- 持久化天然按段切分，只重写脏段，见第 8 节。
- 缓存局部性比一个大表更好。

### 5.4 单条目内存预算

| 字段 | 字节（小值条目） |
| --- | --- |
| keys[] 引用 | 8 |
| amountLow | 8 |
| totalInLow / totalOutLow | 16 |
| tickInLow / tickOutLow | 16 |
| lastAccessTick | 4 |
| flags | 1 |
| table 分摊（0.65 负载） | ~6 |
| 小计（不含 key 对象） | ~59 |
| Key 对象（对象头 + payload，平均 40~80B） | 40~80 |
| 小值合计 | ~99~139B/类型 |

大值条目额外有 BigCell（~48B）+ 实际使用的 BigInteger 字段（每个约 40~120B，取决于位宽）。1M 类型中 1% 溢出只多几 MB；100% 溢出且都是 10^100 时约 400MB+，见 5.8.6。

1M 小值类型约 100~140MB。优化手段：

- **Key Arena**：payload 放在全局 byte 数组里，Key 对象只存 offset/len，可把 key 开销降到 ~24B，1M 约 80~90MB。
- **紧凑模式**：冷类型不保存 tickIn/tickOut 和终身 in/out，统计放到冷归档；1M 约 60~70MB。
- **BigCell 稀疏表**：小值条目不分配 BigCell；溢出比例高时切换密集数组。
- 不建议在 v1 做 off-heap；先保证逻辑正确和可测。

### 5.5 类型生命周期

状态机：

    NEW -> ACTIVE(amount > 0) -> EMPTY(amount == 0) -> EVICTED
                    ^                    |
                    +---- 再次入库 --------+

- 首次 insert 时创建条目。
- amount 归零后不立即删除：保留 zeroRetentionTicks（默认 1200 tick = 1 分钟），避免「机器一进一出」造成类型反复创建/销毁。
- 超过保留期且不是 WATCHED 的条目可被淘汰；淘汰前把终身统计写入冷统计归档（可选）。
- **淘汰/槽位复用必须清除 BigCell 和 BIG 标志**，否则旧大数会挂到新类型上。淘汰只在 endTick 之后执行。
- 达到 maxTypes 时：
  - 先尝试淘汰可淘汰的 EMPTY 条目；
  - 仍满则拒绝新类型，insert 返回 BigInteger.ZERO，并带 TYPE_LIMIT 原因；
  - GUI/Waila 明确显示，不静默丢物品。

### 5.6 气体：流体账本上的分类视图

GTNH 里气体没有独立的存储能力，气体就是 FluidStack（GTFluid 的 FluidState 为 GAS/PLASMA，Fluid.isGaseous 为 true）。因此：

- **不建立独立的 GAS 账本**，否则同一个氢会有「液体氢」和「气体氢」两本账，玩家一操作就穿帮。
- Key 的域是 FLUID；substanceClass 记录 LIQUID/GAS/PLASMA，用于端口过滤、UI 分组、统计筛选。
- 气体端口只是「只接受 class=GAS 的流体端口」；它和流体端口操作同一份库存。
- 对非 Forge 流体的气体 API（如果某个 mod 有独立 gas 对象），在适配层映射成带命名空间的合成 FLUID key，例如 modid:gas/xxx；这是扩展点，不影响主账本。

### 5.7 物品 meta/耐久策略

- 默认：meta 是身份的一部分（与 AE2 一致）。工具不同耐久 = 不同类型。
- 可选配置：对 maxDamage > 0 的物品忽略 damage，只按 item+NBT 归一。开启后所有耐久变体共用库存，适合「只存材料」的整合包，不适合工具收集。
- 默认关闭该选项，并在终端显示「类型数警告」，避免玩家用磨损工具刷类型。

### 5.8 BigInteger 精确数量模型

#### 5.8.1 语义

- 库存、入库、出库、终身统计、时间窗计数都是非负 BigInteger；没有 9.22e18 饱和，没有 STATS_SATURATED。
- API、持久化、网络协议以 BigInteger 为准；long 只是内存/运算快路径。
- 单值大小受 maxMagnitudeBytes（默认 64KB，约 10^157000 量级）和内存限制；这是防滥用保护，不是数值语义上限。
- 负数只出现在「净流量（in - out）」展示；库存和计数永远非负。
- 非法值：负数、超过 maxMagnitudeBytes 一律拒绝并记录。
- maxAmountPerOp 只约束**外部请求**（终端/端口/自动化）；受信机器直连写入不受它限制，否则机器产出 10^200 会被存储拒绝，违背「无限个」。

#### 5.8.2 表示：long 快路径 + BigCell 侧表

条目主数组仍是 long：

    amountLow, totalInLow, totalOutLow, tickInLow, tickOutLow

任一位段溢出时，创建 BigCell：

    final class BigCell {
        BigInteger amount;     // null => 该字段仍用 long
        BigInteger totalIn;
        BigInteger totalOut;
        BigInteger tickIn;
        BigInteger tickOut;
    }

- 条目 flags 里置 BIG。
- BigCell 存在段内的 side table：entrySlot -> BigCell。
- 小值条目完全不分配 BigCell；1M 小值仍是 ~100~140MB。
- 大值条目按需分配 BigInteger 字段：只溢出 amount 的条目，不会为 totalIn 分配对象。
- 降级：当所有字段都能放回 long，清空 BigCell、清 BIG；降级放在 endTick 或淘汰扫描，不在热路径。

#### 5.8.3 运算规则

- insert/extract/transfer 的参数是 BigInteger；先 signum 校验。
- 小路径：先看 delta.bitLength()，能放进 long 才 longValue()；再用 Math.addExact / subtractExact；溢出则 promote 到 BigCell，再用 BigInteger 运算。绝不用 longValue() 截断大数。
- 大请求打到小条目时，先用 bitLength/compareTo 判断「肯定不够」，直接返回 ZERO，避免为一次失败请求构造 BigInteger。
- 大路径：BigInteger.add/subtract/compareTo。
- 统计先累加到 tickIn/tickOut，endTick 再一次性加到 totalIn/totalOut；把「每操作一次大数加法」降为「每 key 每 tick 一次」。
- 读取：先看 BIG 标志；没有则读 long 数组，避免任何 BigInteger 分配。
- 内部比较/判断不要调用 amount() 生成对象；用 amountLow/hasBigAmount 或 amountCappedToLong。BigInteger 只在 API 边界/真正需要精确值时出现。
- 实时读取 totalIn/totalOut 时，把当前 tick 的 tickIn/tickOut 加上（或在 endTick 后统一刷新）；这样 GUI 不会差一 tick。
- 不要用 double/科学计数法做库存运算；只在显示层格式化。
- 比较：BigInteger.compareTo；排序/堆比较同理。
- 常量：BigInteger.ZERO/ONE 复用；Java 8 没有 BigInteger.TWO，用 valueOf(2)。

#### 5.8.4 时间窗与总量

- 1 秒桶：long 数组 + 懒分配的 BigInteger[] 溢出槽；只有超过 long 的桶才创建对象。
- 网络/节点总量：混合 BigCounter（long + BigInteger），O(1) 更新。
- 费率 = 桶和 / 秒数，查询时用 BigInteger 除法；显示科学计数法。
- 守恒校验全部用 BigInteger：amount + totalOut - totalIn == 0；networkIn/out 与 Σ 条目一致。

#### 5.8.5 编码

段文件、WAL、网络包统一用 BigValue：

    BigValue:
        kind u8          // 0 = long, 1 = big
        longValue i64    // kind=0
        length u32       // kind=1
        bytes            // BigInteger.toByteArray()

- 反序列化 new BigInteger(bytes)。
- 长度超过 maxMagnitudeBytes 直接拒绝。
- 版本字段允许未来换编码（sign-magnitude、varint limbs、压缩）。
- 不要把 BigInteger 转成字符串存 NBT（体积和解析都亏）。

#### 5.8.6 内存与性能

| 场景 | 每类型估算 | 1M 类型 |
| --- | --- | --- |
| 小值（<2^63） | ~110B | ~110MB |
| 1% 大数 | ~115B 平均 | ~115MB |
| 100% 大数（10^100） | ~110B + ~300B | ~400MB+ |
| forceBigInteger 全字段 | 5 个 BigInteger/条 | 300MB+，不推荐 1M |

- 大数加法约 50~300ns（64~512 bit），远高于 long；10k 大数 op/tick 可能 1~3ms，需要预算。
- 小值路径不分配；大值路径靠「每 tick 汇总统计」和「同 key 批量」降低分配。
- 极端热大数（同一 key 每 tick 上万次操作）：v1 接受；v2 可用可变累加器/批量提交。
- 1M 全大数时建议 maxTypes 降到 250k~500k，或开紧凑模式。

#### 5.8.7 显示

- stock/速率：先尝试 long 十进制；超过阈值（例如 10^15）用科学计数法（4 位有效数字），hover 显示完整值。
- 终端排序用 BigInteger 精确比较，不用格式化后的字符串。
- AE2 网关另有 long 上限，见 10.2。



---

## 6. 事务、并发与原子性

### 6.1 单写者模型

- 所有账本变更只在服务端主线程执行（Minecraft tick 线程）。
- 不加锁；Ledger 不是线程安全的，这是设计约束，不是缺陷。
- 后台线程只做「已经复制好的快照」的压缩和写盘，绝不碰活动账本。

### 6.2 事务 API

    try (StorageTx tx = network.beginTx()) {
        BigInteger need = BigInteger.valueOf(64);
        BigInteger a = tx.extract(keyIron, need, FlowCause.RECIPE_INPUT, nodeId);
        BigInteger b = tx.extract(keyCarbon, need, FlowCause.RECIPE_INPUT, nodeId);
        if (!a.equals(need) || !b.equals(need)) {
            tx.rollback();       // try-with-resources 未 commit 时自动回滚
            return;
        }
        tx.insert(keySteel, need, FlowCause.RECIPE_OUTPUT, nodeId);
        tx.commit();
    }

语义：

- tx 内部的操作立即作用于账本，同时把「首次触碰的条目旧状态」写入 undo log。
- undo log 对小值保存 long，对 BigCell 保存 BigInteger 引用（不可变，恢复时直接还原引用）；不复制大数。
- commit：清空 undo log，把本次事务的 WAL 记录一次性提交。
- rollback：逆序恢复条目字段和 BigCell 引用；网络总计数在 endTick 才汇总，本 tick 尚未写入，无需回滚（若实现选择即时汇总，则一并恢复）。新建条目保留为 amount=0 的空条目，交给淘汰器处理。
- 不允许嵌套事务；适配器不得在事务中调用会重入账本的 IInventory 回调。

### 6.3 跨系统事务

「从世界里的机器槽位取出 → 写入账本」不是同一个存储系统，无法真正两阶段提交。采用补偿：

1. 先从世界库存扣除；
2. 再写账本；
3. 账本失败（类型上限/无权限）则把物品放回；
4. 放回失败则记录审计日志并转入 VOID 统计，绝不静默消失。

### 6.4 防重入

- 账本对外只暴露不可变 EntryView 和操作 API，不暴露内部数组。
- IInventory 的 setInventorySlotContents 可能在 GT 逻辑里被递归调用；适配器用 staging buffer + 提交后统一应用，或者用 reentrancy guard 直接拒绝。
- 终端取出、总线补料、AE2 注入都走同一个 tx；不允许直接改 amount。

---

## 7. 流动统计（核心需求）

### 7.1 先定义口径

「进入多少、消耗多少」必须先说清楚「消耗」是什么。否则统计数字会互相矛盾。

| 原因 FlowCause | 方向 | in | out | produced | consumed | voided |
| --- | --- | --- | --- | --- | --- | --- |
| PLAYER_DEPOSIT 玩家存入 | 入 | 是 |  |  |  |  |
| PLAYER_WITHDRAW 玩家取出 | 出 |  | 是 |  |  |  |
| RECIPE_INPUT 机器/配方消耗 | 出 |  | 是 |  | 是 |  |
| RECIPE_OUTPUT 机器产出 | 入 | 是 |  | 是 |  |  |
| PORT_INPUT 端口输入 | 入 | 是 |  |  |  |  |
| PORT_OUTPUT 端口输出 | 出 |  | 是 |  |  |  |
| NETWORK_TRANSFER 网络内移动 | 内部 |  |  |  |  |  |
| VOID 主动销毁 | 出 |  | 是 |  |  | 是 |
| ADMIN 管理员操作 | 双向 | 是 | 是 |  |  |  |

定义（所有计数都是非负 BigInteger；net 可能为负；没有长整型饱和）：

- in：所有进入账本的数量。
- out：所有离开账本的数量（含 VOID）。
- consumed：out 中原因属于「生产消耗」的子集。
- produced：in 中原因属于「机器产出」的子集。
- withdrawn：out 中原因属于玩家取出的子集。
- net：in - out。
- stock 守恒：stock(t) = stock(0) + in - out。VOID 已包含在 out 中，不重复扣。

补充：**同一网络内部的节点间搬移不要走 insert/extract**，否则 key 的 in/out 会被内部搬运污染。内部搬移走专用 transfer：只更新 from 节点的 out、to 节点的 in 和 transferred 计数，不改 key 的 totalIn/totalOut；跨网络搬运才在两端各记 in/out。

这样「进入多少、消耗多少」就是 in 和 consumed 两个数，而玩家取出不会被误算成消耗。

例子：

- 机器从账本取 64 铁锭，产出 64 齿轮：铁 out +64、consumed +64；齿轮 in +64、produced +64。
- 玩家取 64 铁锭：铁 out +64、withdrawn +64、consumed 不变。
- 销毁 64 铁锭：铁 out +64、voided +64、consumed 不变。
- A 节点把物品搬到 B 节点：net 不变，记 transferred；不污染 consumed/produced。
- 机器消耗 2^70 铁锭、产出 2^70 齿轮：所有计数用 BigInteger，精确记录，不溢出、不饱和。


### 7.2 事件管线

    适配器构造 FlowContext(cause, nodeId, playerId)
        -> Ledger.apply()
            -> amount +/-（小值 long，溢出提升 BigCell）
            -> tickIn/tickOut += n（BigInteger 可溢出提升）
            -> 把条目加入 changed 列表（同 tick 去重）
        -> apply() 同时把 n 累加到 nodeAcc[nodeId]（节点级增量，O(1)）
        -> endTick()
            -> 对 changed 列表中每个条目：
                 totalIn += tickIn；totalOut += tickOut   // 每 key 每 tick 一次大数加法
                 FlowWindow.add(second, tickIn, tickOut)
                 tickIn = tickOut = 0
            -> 对 nodeAcc 中每个节点：
                 nodeWindow.add(second, nodeIn, nodeOut)
                 nodeIn = nodeOut = 0
            -> globalTimeline.add(second, totalDelta)
            -> tick++

关键点：

- **每个操作不做 map 查找来更新统计**：tickIn/tickOut 就在条目里，直接数组写。
- **changed 列表同 tick 去重**：用 flags 的 IN_CHANGED 位，避免同一物品被机器刷 1 万次就产生 1 万个列表项。
- **endTick 只遍历 changed 条目**：复杂度 O(操作数)，不是 O(类型数)。
- **时间窗按秒聚合**：20 tick 一个桶；每秒最多一次窗口写入。
- **大数统计延后汇总**：tickIn/tickOut 先累加，endTick 才加到终身计数；避免每操作一次 BigInteger.add。
- **节点归因在 apply 时记录**：同一物品在同一 tick 可能被多个节点操作，不能等 endTick 再按条目归属。
- **nodeAcc 只遍历本 tick 活跃节点**：按 nodeId 的小数组/小 map，清零不扫全节点表。
- **内部搬移单独走 transfer()**：不改 key 的 in/out，只记节点方向和 transferred；避免「左口袋进右口袋」把吞吐统计刷高。
- **networkIn/networkOut 与条目 totalIn/totalOut 在同一个 endTick 汇总**，这样 /verify 不会因为半 tick 状态误报。

### 7.3 时间窗

热类型的 FlowWindow：

    FlowWindow {
        int[] secondStamp;    // 每个桶属于哪一秒
        long[] inLow;         // 该秒入库；小值
        long[] outLow;        // 该秒出库；小值
        BigInteger[] bigIn;   // 懒分配：只有超过 long 的桶才创建
        BigInteger[] bigOut;
        // 60 个桶 = 60 秒；大数桶用 BigInteger 侧槽
    }

查询：

- 最近 1 秒：当前桶。
- 最近 1 分：60 桶求和 / 60；和是 BigInteger（任一桶为大数则提升）。
- 最近 5 分：如果只保留 60 秒，则用 1 分钟粒度的外环（可选）。
- 平滑显示：EWMA，alpha = 2 / (N + 1)，N=20（1 秒）或 N=60（1 分）；EWMA 用 BigInteger/定点，不用 double 参与库存运算。

冷类型：只保留终身 totalIn/totalOut，不分配 FlowWindow。热类型上限默认 2048，按最近活跃时间 LRU 淘汰。这样统计内存与「活跃类型数」相关，而不是与「总类型数」相关。

### 7.4 节点归因

每个端口/总线/终端都有稳定的 node UUID（不是坐标，避免搬机器丢历史）。节点统计：

- node.in / node.out 终身（BigInteger 混合计数）；
- node 的 60 秒窗口；
- node 对 top N 类型的贡献（可选，LRU 采样，避免 (类型 × 节点) 爆炸）；
- node 的最近一次操作时间、玩家 UUID、原因。

这样终端里点开一个物品，可以看到「谁在吃」：例如 铁锭 最近 1 分钟 out 12000，其中 高炉阵列 8000、装配线 4000。

### 7.5 守恒校验与审计

- 每个网络维护 networkIn/networkOut 终身 BigInteger 计数；定期（例如每 5 分钟或手动 /verify）抽样核对：Σ条目.totalIn.equals(networkIn)，Σ条目.totalOut.equals(networkOut)。
- 单条目校验：amount.signum() >= 0；amount.add(totalOut).subtract(totalIn).signum() == 0（对未淘汰条目）。
- 所有比较用 BigInteger.compareTo，不要先转 long/double。
- 命令 /eohb storage verify 输出差异；差异超过阈值时报警并写日志。
- 统计是「审计数据」，不是「权威库存」；权威永远是 amount。统计出错不能影响库存。

### 7.6 实时同步协议

不能把 1M 类型同步到客户端。协议分三种：

1. **仪表盘增量**（5Hz，即每 4 tick）：
   - 网络总量、类型数、ops/t、EU/t；
   - top 16 类型的 keyId、stock、1s in/out 速率；
   - 节点摘要（最多 16 个）。
   - 单包约 0.5~1KB。
2. **终端分页**（按请求）：
   - 客户端发 query + sort + page；
   - 服务端返回 50 行：keyId、display stack（ItemStack/FluidStack）、amount、inRate、outRate、class；
   - 单页约 8~20KB（含物品显示数据），只在翻页/搜索时发。
3. **Key 字典**（按需）：
   - 服务端为每个终端会话分配 32 位 keyId；客户端缓存 keyId -> display；
   - 新 key 出现时发 KeyDef 包；
   - 不重复发 NBT payload。

所有金额用 BigValue 编码（1 字节 kind + long 或 u32 长度 + 大数字节）；null 用 0 或 hasValue 标志。客户端绝不能发「任意 key + 任意数量」让服务端直接扣；服务端只接受 keyId + BigInteger 数量，并做权限/上限/库存校验、maxMagnitudeBytes 校验。

### 7.7 统计成本

| 操作 | 成本 |
| --- | --- |
| 一次 insert/extract（小值） | 账本探测 + 4~6 次数组写；无对象分配 |
| 一次 insert/extract（大值） | BigInteger add/compare + BigCell 访问；约 50~300ns 额外 |
| endTick | changed 条目数 × 常数；10k 条约 0.3~0.8ms（小值） |
| 仪表盘查询 | top 列表 + 60 桶求和；BigInteger 求和按大数桶数计；通常 < 0.2ms |
| 单物品详情 | 60 桶求和；微秒级 |
| 搜索 | 见 11.3，分帧预算 |

---

## 8. 持久化

### 8.1 总体原则

- **TE 的 NBT 不放条目**：只放 network UUID、node UUID、配置、少量缓存。否则区块保存会被百万条目撑爆。
- **世界级数据**：WorldSavedData 存 manifest（网络列表、节点配置、段表、统计总量）；条目在侧文件里。manifest 以主世界（dim 0）的 mapStorage 为单例，避免每个维度各存一份。
- **大数编码**：amount/totalIn/totalOut 用 BigValue 编码（kind + long 或 u32 长度 + BigInteger.toByteArray）；没有饱和，没有 STATS_SATURATED。
- **单值上限**：maxMagnitudeBytes 只防滥用（默认 64KB，足够 10^100 级别）；超限拒绝并记录，不截断。
- **分段**：一个网络 256 个段文件；只重写脏段。
- **WAL**：每 tick 的变更先追加日志；快照后台做；崩溃后重放。
- **保存时序优先防刷**：见 8.4。

### 8.2 文件布局

    world/data/eohb_hyperstorage/
        manifest.bin
        net-<uuid>/
            seg-000.bin
            seg-001.bin
            ...
            seg-255.bin
            wal-000001.log
            wal-000002.log
            nodes.bin          （可选；也可放 manifest）
        backup/
            manifest.bin.bak
            net-<uuid>/...

manifest.bin 内容：

- magic + version；
- 网络列表：UUID、owner、team、displayName、创建时间、最后保存时间；
- 节点列表：node UUID、type、dim/x/y/z、config、统计快照；
- 段表：每段的 generation、entryCount、fileLength、crc32、lastModified；
- 全局统计：totalIn/totalOut、类型数、最后 snapshotSeq。

### 8.3 段文件格式

    header:
        magic "EHST" (4B)
        version u16
        segmentId u16
        entryCount u32
        rawLength u32
        crc32 u32
        flags u16
        reserved u16
    body:
        deflate(level 1) of entries sorted by hash1
    entry:
        domain u8
        substanceClass u8
        payloadLength u32
        payload bytes
        amount BigValue
        totalIn BigValue
        totalOut BigValue
        lastAccessTick i64
        flags u8

    BigValue: kind u8（0=long, 1=big）+ i64 或（u32 长度 + BigInteger.toByteArray）

加载时：

- 校验 magic/version/crc；
- 反序列化到新 Ledger 的对应段；
- 任何一段损坏：隔离该段（改名 .bad），记录日志，继续加载其它段；用 WAL 和备份尝试恢复该段。

### 8.4 WAL 与保存时序（防刷关键）

WAL 记录：

    record:
        length u32
        crc32 u32
        seq u64
        op u8          // INSERT / EXTRACT / VOID / SET
        cause u8
        nodeId u16
        tick i32
        amount BigValue       // 变更量的绝对值；方向由 op 决定
        payloadLength u32
        payload bytes  // v1 每条带 key；v2 用 keyId 优化

保存顺序（重要）：

1. tick 内：应用账本变更，把 WAL 记录写入进程缓冲（不 fsync）。
2. 世界保存：Minecraft 正常写区块/玩家数据。
3. 世界保存完成后：flush + fsync WAL。
4. 如果到了快照周期：把脏段复制成不可变快照，交给后台线程压缩写盘；写 manifest（原子替换）；WAL 轮转。

为什么 WAL 要放在世界保存之后刷：

- 如果先刷 WAL、后保存世界，崩溃时世界回滚（机器里的物品回来了），但账本已经记了「取出」，于是物品凭空多出一份——刷物品。
- 放在世界保存之后刷，最坏情况是「世界已经没了、账本还没记」，玩家损失最近几秒的操作，但不会复制。
- 这是本设计的明确取舍：**宁可丢最近几秒，不可复制**。配置项可以调整 fsync 频率，但默认按防刷执行。
- 重放时如果 EXTRACT 的记录量大于当前库存（日志损坏/顺序错误），按实际库存扣减并写 WARN，绝不产生负库存；SET 记录按 BigValue 精确覆盖。

### 8.5 快照与后台写

- 每个段维护 dirty 位；变更只置位，不立即写盘。
- 快照时在服务端线程按段复制（每段 ~4k 条，复制约几百 KB，耗时 < 1ms），后台线程压缩/写临时文件/fsync/原子 rename。
- 复制要分片：不要在一 tick 复制全部 256 段；每 tick 复制 8~16 段，复制期间的新变更继续写 WAL。全量 1M 类型的复制摊到 16~32 tick，避免保存瞬间卡顿。
- 全部脏段完成后写 manifest；旧 generation 保留为 backup。
- WAL 在快照落盘后轮转；快照之前的 WAL 可删除。
- 快照频率默认 5 分钟（6000 tick）；WAL 大小上限触发提前快照。

### 8.6 加载与迁移

- 服务器启动：只读 manifest，不加载条目；网络第一次被访问（控制器加载/命令/端口注册）时按需加载段。
- 也可以配置「启动预加载所有网络」，避免第一次访问卡顿。
- version 字段：每个段和 WAL 都有版本；新版本读取旧版本时做字段补齐；未知字段保留（写回时尽量不丢）。
- 从旧格式/其它存储迁移：只做一次性导入命令，不把迁移逻辑放进 tick。

### 8.7 容量与性能

| 项目 | 估算 |
| --- | --- |
| 1M 类型快照（全脏，小值） | 原始约 60~80MB，deflate 后约 20~30MB；后台 50~150ms；大数值按 magnitude 字节增加 |
| 单段（4k 条）写盘 | 几毫秒 |
| WAL 每条 | 约 40~100B（含 payload，小值）；大数值增加 magnitude 字节（10^100 约 42B）；10k ops/tick 时约 0.4~1MB/s，需要轮转 |
| 启动加载 1M 类型 | 约 0.5~2s（取决于磁盘/压缩），按需加载可隐藏 |

---

## 9. 网络、节点与机器

### 9.1 网络

- 每个网络有 UUID、owner、team、displayName。
- team 解析沿用现有体系：[OrundumEnergyService.getTeamIdForUser](../../src/main/java/com/EyeOfHarmonyBuffer/common/misc/OrundumEnergyService.java)；需要更细权限时叠加 GTNHLib TeamManager。
- 控制器是网络的「权威节点」：只有控制器在线时网络才 online；端口在控制器离线时进入 STALL（不丢物品、不扣库存）。
- 同一 UUID 出现第二个控制器：按坐标排序选主，另一个只读并报错，避免双 tick 双写。
- 控制器被拆：数据保留；核心物品携带 UUID；新核心可以重新附着。数据不在物品里，复制核心物品不会复制库存。

### 9.2 节点类型

| 节点 | 作用 | 统计原因 |
| --- | --- | --- |
| 物品端口 | 相邻 IInventory / GT 总线 | PORT_INPUT / PORT_OUTPUT |
| 流体端口 | IFluidHandler | PORT_INPUT / PORT_OUTPUT |
| 气体端口 | IFluidHandler + class=GAS | PORT_INPUT / PORT_OUTPUT |
| 补料总线 | 从账本补到真实槽位 | RECIPE_INPUT（按补料量计，v1 近似）；v2 虚拟总线后精确 |
| 回收总线 | 把真实槽位吸回账本 | RECIPE_OUTPUT |
| 普通物品端口 | 相邻容器搬运 | PORT_INPUT / PORT_OUTPUT |
| 终端 | 玩家搜索/取出/存入 | PLAYER_* |
| 流量监视器 | 只读仪表盘 | 无 |
| ME 网关 | AE2 镜像 | PORT_* / NETWORK_TRANSFER |
| 桥 | 两个网络之间搬运 | NETWORK_TRANSFER |

说明：账本内部是 BigInteger，但节点单次搬运受对方接口限制（IInventory 单槽 64、IFluidHandler 单次 int、玩家背包 int）。节点通过多次操作/排队搬运大数库存，库存本身不截断。

### 9.3 tick 与背压

- 每个网络每 tick 有 op 预算：opsPerTick。
- 端口把操作放进有界队列；队列满时端口进入 STALL，不丢物品。
- 预算用完后剩余操作顺延到下一 tick；GUI 显示 backlog。
- 吞吐由等级、模块、EU 决定；容量不设限，吞吐必须有限。
- 统计和账本操作在同一个 tick 线程完成；不做异步库存修改。

### 9.4 多方块形态（建议）

- 核心：5×5×5 的「超维仓储核心」，控制器在正面中心；外壳等级决定基础 ops/tick。
- 可选 4 座 3×3×7 的「吞吐塔」：每座提供额外 ops/tick 和端口槽，不提供容量（容量本来就是无限的）。
- 端口可以是核心上的仓/总线，也可以是独立的 1×1 方块，用「量子链接器」绑定网络 UUID（跨维度需配置）。
- 结构检查沿用 [GTCM_MultiMachineBase](../../src/main/java/com/EyeOfHarmonyBuffer/common/multiMachineClasses/GTCM_MultiMachineBase.java) 的风格；GUI 沿用 MTEMultiBlockBaseGui + ModularUI2。
- 无线供能可复用 GT 的 WirelessNetworkManager；团队归属复用 Orundum 体系。

### 9.5 数值与进度（量级示例，待平衡）

| 等级 | ops/tick | 单次物品 | 单次流体 | 待机 EU/t | 说明 |
| --- | --- | --- | --- | --- | --- |
| T1 | 64 | 64 | 1000 mB | 2^18 | 入门，约 4k 物品/tick |
| T2 | 256 | 64 | 4000 mB | 2^22 | 中型基地 |
| T3 | 1024 | 64 | 16000 mB | 2^26 | 大型基地 |
| T4 | 4096 | 64 | 64000 mB | 2^30 | 终局 |

建议再加一条「维持费」：每 1000 个非空类型额外 X EU/t。理由是：无限类型会鼓励玩家把垃圾也塞进去；维持费让「整理/淘汰」有意义，也给服务器减负。

BigInt 数量还带来一个平衡问题：如果单次操作可以搬 10^100，ops/tick 就失去意义。因此再加一个 **maxAmountPerOp**（BigInteger 配置，按等级递增）：它是**外部请求上限**（终端/端口/自动化），不是账本单值上限。单次外部请求超过上限时拒绝（TOO_LARGE），由调用方拆成多次；受信机器直连可以一次写入任意 BigInteger（只受 maxMagnitudeBytes 限制）。玩家终端另有背包容量上限（通常远小于 maxAmountPerOp），「全部取出」只取到背包满。EU 成本建议按操作次数 + 位宽（bitLength/64）计费，避免「一次搬 10^100」免费。

所有数值放配置，默认关闭/保守；不要在设计阶段把平衡写死。

---

## 10. 与 GT / AE2 的集成

### 10.1 GT 总线与仓

**v1：真实槽位补料/回收（不改 GT 逻辑）**

- 补料总线：每 tick 检查配置的过滤表；槽位低于阈值时从账本 extract 到槽位，cause 用 RECIPE_INPUT（口径 = 补料量，不是实际消耗量）。
- 回收总线：每 tick 把槽位内容 insert 回账本，cause 用 RECIPE_OUTPUT。
- 普通物品端口（不针对配方）：cause 用 PORT_INPUT / PORT_OUTPUT，不计入 consumed/produced。
- 优点：不 mixin，稳定；缺点：补料量会略高于实际消耗（机器缓冲），v2 虚拟总线再精确到消耗点。

**v2：虚拟无限总线（需要 spike 验证）**

- 输入总线实现 IInventory 的 16 个「虚拟槽」：getStackInSlot 返回 min(64, stock) 的副本；decrStackSize 从账本扣减并记 RECIPE_INPUT；setInventorySlotContents 入账。
- 这样 GT 配方匹配看到的是「库存无限」的槽位，消耗点也能精确统计。
- 风险：GT 的配方逻辑/输出逻辑可能直接读写 mInventory 数组（例如 MTEHatchOutputBus 的存档代码），不一定全走 IInventory 方法。必须先做 spike，确认：
  - 配方查找是否只通过 getStackInSlot；
  - 消耗是否通过 IGregTechTileEntity.decrStackSize；
  - 输出是否通过 setInventorySlotContents。
- 如果输出直接写数组：输出侧用 4 槽缓冲 + 每 tick 吸回账本（sweeper），输入侧用虚拟槽。这是折中方案。

**适配器的 BigInt 快路径**

- GT/AE2 的单次接口最多只需要 long/int；不要为了填一个 64 的槽位去构造 BigInteger。
- 账本提供 amountCappedToLong(key, cap)：小值直接 long，大值返回 cap；适配器用它做快速判断，只有真正需要精确值时才 BigInteger。
- 大数库存搬运是「多次小操作」+ 队列，不是一次塞 10^100；库存本身不截断。

**流体/气体仓**

- IFluidHandler 的 fill/drain 是 int 数量；账本内部 BigInteger；每次调用批量搬运（例如 1000/4000 mB），多次调用即可。大数库存不会截断，只是需要更多次操作/更长的队列。
- 气体仓只是过滤 class=GAS 的流体仓；不另开账本。

### 10.2 AE2 网关（镜像模式）

不建议把整个库注册成 ICellProvider。建议：

- 一个「ME 网关」方块/部件，实现 ICellProvider + IGridProxyable；
- 通过 IStorageGrid.registerCellProvider 注册；
- getCellArray(IAEStackType) 只返回「镜像集合」内的类型；
- 镜像集合由玩家显式配置：白名单（物品/流体/矿辞）或「按库存 top N」「按活跃 top N」；
- 默认上限 64~256 类，超出时 GUI 警告；
- 网关的 IMEInventoryHandler：
  - injectItems：Actionable.SIMULATE 只计算可接收量，MODULATE 才写账本；
  - extractItems：同理；
  - getAvailableItems：填充镜像集合的 IItemList；缓存 + 版本号，避免每次全量重建；
  - 必须正确实现 getAccess/getPriority/getSlot/validForPass。
- 为什么不全部镜像：getAvailableItems 会被 AE2 周期性调用，类型越多，网络列表/终端同步越慢；AE2 的模型假设类型有界。

**AE2 的硬上限**：AE2 的 IAEStack 数量是 long（GTNH 分支），所以网关能表达的最大单类数量是 9.22e18。BigInteger 库存超过这个值时，网关必须二选一：

- 不镜像该类型（推荐默认）：AE2 终端看不到，提示「请用超维终端查看」；
- 镜像为 Long.MAX_VALUE 的「封顶视图」：AE2 最多只能请求/显示 9.22e18，永远不会超过真实库存，因此不会刷物品，但会少报。需要 GUI 明确标注 capped。

无论哪种，**AE2 都不是 BigInt 库存的权威视图**；完整精度只在超维终端。injectItems 方向不受影响：AE2 每次最多注入 long，重复调用可以继续增加。

如果未来要支持「AE2 终端直接看全库」，正确做法不是塞 cell，而是写一个 AE2 终端扩展/自定义终端，把查询转发给我们的服务端分页接口。这属于 v3。

### 10.3 与现有代码的复用

- 多方块基类：MTEExtendedPowerMultiBlockBase 或 [GTCM_MultiMachineBase](../../src/main/java/com/EyeOfHarmonyBuffer/common/multiMachineClasses/GTCM_MultiMachineBase.java)。
- 无线/团队：OrundumEnergyService、WirelessNetworkManager。
- GUI：MTEMultiBlockBaseGui + ModularUI2 的 PanelSyncManager；BigInteger 不能塞 LongSyncValue，用 GenericSyncValue<BigInteger> 或自定义 BigValue 包。
- 网络包：GTNHLib NetworkChannel / IPacket（不要自己再造一套）。
- 数字格式化：NumberFormatUtil.formatNumber（若支持 BigInteger 直接用）；否则自定义科学计数法，hover 显示完整值。
- 物品 NBT：ItemStackNBT / GTUtility.areStacksEqual 等现成工具。

---

## 11. 终端与 UI

### 11.1 页面结构

- 总览：网络名、状态、类型数、非空类型数、总库存（分物品/流体/气体）、ops/t、EU/t、backlog。
- 终端：搜索框、排序、分页、每行物品图标/名称/库存/1s in/out、取出 1/64/1000/自定义、存入手中物品。
- 流量：最近 60 秒总 in/out 曲线；top 10 入库/出库；点进某个物品看 60 秒曲线、按节点归因、最近事件。
- 节点：节点列表、状态、ops、错误、重命名、权限。
- 设置：镜像白名单、过滤、淘汰策略、访问控制。

### 11.2 交互

- 服务端分页；客户端只缓存最近几页。
- 搜索输入防抖 250ms；请求带 queryVersion，服务端可取消旧查询。
- 排序：库存/名称/ID/1s 入库/1s 出库；top 模式用堆，不全排序。
- Shift 点击 = 取一组（64）；Ctrl 点击 = 取 1000；右键 = 取 1；中键 = 取一桶流体（1000mB）。
- 存取数量输入框支持 k/m/b/e 后缀；服务端做 BigInteger 解析、signum 校验、maxMagnitudeBytes 和单次上限校验。
- 「全部取出」= 取到背包满或单次上限，不是把 10^100 全部塞进背包；没取走的部分留在库存里。超大库存的转移用网络桥/批量命令，不要指望玩家背包。
- NEI 拖拽物品到搜索框；从终端拖到 NEI 不实现（只读展示）。

### 11.3 搜索

1M 类型的搜索不能每次全表扫。策略：

- 首次搜索：按段遍历，8ms 时间预算，达到预算就把游标存起来，下一 tick 继续；结果达到 200 条提前结束。
- 结果缓存：key 列表 + queryVersion；库存变化不使缓存失效（金额单独更新），只有类型增删才失效。
- 常用过滤：modid、物品注册名前缀、矿辞、class（GAS/PLASMA）；这些可以在 Key 创建时建轻量倒排（modid -> 段位图），避免全扫。
- 客户端本地过滤当前页：翻页后即时过滤，不再请求服务端。

### 11.4 实时曲线

- 服务端只发 60 个 1 秒桶的 BigValue 数组（top 条目）或按需单条；小值用 long，大值用 BigInteger 编码；
- 客户端用 ModularUI2 的 DynamicDrawable/自定义 widget 画折线；
- 不做每帧请求；5Hz 足够。

---

## 12. 性能预算与验证

### 12.1 目标

| 指标 | 目标 | 备注 |
| --- | --- | --- |
| 单次查找（小值） | < 150ns | 1M 类型，命中/未命中分别测 |
| 单次插入/取出（小值） | < 300ns | 含统计计数 |
| 单次插入/取出（大值） | < 1us | 256~1024 bit BigInteger；不含极端 10^10000 |
| endTick | < 1ms @ 10k changed | 含窗口/节点聚合；大数 key 更慢 |
| 终端一页 | < 20ms | 50 行 |
| 搜索 1M | 5~15ms | 可跨 tick |
| 快照 1M 全脏 | 50~150ms | 后台线程 |
| 内存 1M 小值 | 100~140MB | 标准模式 |
| 内存 1M 全大数 | 400MB+ | 见 5.8.6，需降 maxTypes |
| 保存 WAL | 不阻塞 tick | 只做缓冲写 |

这些是设计目标，不是承诺；P1 阶段要用基准测试验证并调整数据结构。

### 12.2 热路径规则

- 不做 NBT 序列化/反序列化；Key 在适配器入口一次算好。
- 不做字符串拼接/格式化；UI 才格式化。
- 不做 map 分配；changed 列表复用数组。
- 不做全表扫描；统计只看 changed。
- 不做阻塞 IO；WAL 只写缓冲。
- 不在 tick 线程做压缩。
- **小值路径零 BigInteger 分配**：只有溢出才创建 BigCell/BigInteger。
- **大值路径合并统计加法**：tick 内累加，endTick 一次加到终身计数。
- **不要用 double**：比较、求和、排序全部 BigInteger；double 只用于绘图坐标。

### 12.3 基准测试计划

- 纯 Java 核心（不依赖 Minecraft）：
  - 1M 合成 key 的 insert/lookup/extract；
  - 1k 个大数 key（10^100、10^1000）的 insert/extract、promote/demote、BigValue codec；
  - 2^63 边界附近的加法/减法/比较；
  - 随机 1000 万次操作；
  - 10k changed 的 endTick；
  - 60 桶窗口查询；
  - 段编码/解码 roundtrip；
  - WAL 截断/重放。
- 游戏内：
  - /eohb storage bench <types> <ops>；
  - 观察 tick 时间、GC、内存；
  - Spark/VisualVM 采样。
- 失败模式：类型数暴涨、NBT 巨型物品、终端狂点搜索、AE2 网关全量镜像、WAL 磁盘慢。

---

## 13. 多人、安全与防刷

### 13.1 权限

- 网络 owner（玩家 UUID）+ team（Orundum 队伍）。
- 角色：OWNER / MEMBER / READONLY。
- 端口默认继承网络权限；可单独设置公开/私有。
- 终端打开时校验权限；会话绑定玩家 UUID，过期失效。

### 13.2 服务端权威

- 客户端只发 keyId + 数量（BigInteger）+ 操作类型；服务端校验：
  - keyId 属于该会话的 key 字典；
  - 数量 signum() > 0；终端/端口请求还要 compareTo(maxAmountPerOp) <= 0（受信机器直连不走这条）；
  - 数量解码后不超过 maxMagnitudeBytes；
  - 权限；
  - 库存足够；
  - 玩家背包空间（存入/取出）。
- 任何负数、零、超长 magnitude、超大值直接拒绝并记录。
- **信任边界**：内部 insert/extract 只给本 mod 的受信 MTE 使用（@Internal/包内可见）；第三方/玩家/自动化一律走带 keyId、权限、maxAmountPerOp 校验的请求 API。不要让公开 API 直接暴露无上限的账本写入。

### 13.3 防刷清单

- 世界库存扣除与账本写入在同一 tick 完成；失败则补偿放回。
- 保存顺序：先世界保存，后 WAL fsync（见 8.4）。
- 区块卸载时端口只做「已完成」的操作，不做跨 tick 的两段式。
- 控制器拆除/替换：数据不在物品里；重复 UUID 只允许一个主控。
- 玩家死亡/传送/维度切换：终端会话关闭；不缓存未提交操作。
- 配置热重载：不允许改变段数/存储格式；只改限额。
- 命令：/eohb storage void 需要二次确认 + 审计。

### 13.4 审计

- 记录 ADMIN/VOID 操作的玩家、数量、key、时间。
- 记录每次网络创建/删除/转移。
- 日志滚动，避免无限增长。

---

## 14. 测试计划

| 层级 | 内容 | 工具 |
| --- | --- | --- |
| 单元 | Key 规范化/相等/hash；Ledger insert/extract；long→BigCell 提升/降级；淘汰；事务回滚 | JUnit 4（仓库已有） |
| 大数 | 2^63 边界、10^100、10^1000、正负/零、比较/排序、守恒 | JUnit 属性测试 |
| 编码 | BigValue roundtrip（long/big）、截断、CRC、长度上限 | 纯 Java |
| 属性测试 | 随机操作序列后库存守恒；in/out 与 amount 一致；无负数 | JUnit + 自写随机 |
| 编解码 | 段 roundtrip；CRC 损坏；截断；旧版本兼容 | 纯 Java |
| 崩溃恢复 | WAL 截断到最后一条；manifest 丢失；段损坏隔离 | 纯 Java + 文件模拟 |
| 集成 | 多方块成型；端口搬运；终端分页；GT 总线 | dev server |
| 负载 | 1M 类型；10k ops/tick；100 终端；保存/加载 | /bench + profiler |
| 防刷 | 保存/崩溃/拆机器/复制核心/队伍变更 | 手动清单 |

注意：1.7.10 没有 GameTest；集成测试靠 dev server + 命令 + JUnit 核心。

---

## 15. 分阶段实施

| 阶段 | 交付 | 退出标准 | 估计 |
| --- | --- | --- | --- |
| P0 | 本文设计稿 | 关键决策确认 | 0.5 周 |
| P1 | 纯 Java 核心 + 单元测试 | 1M 类型基准达标；BigInt 提升/降级与守恒测试通过 | 2~2.5 周 |
| P2 | 持久化 + 管理器 + 命令 | 崩溃恢复测试通过；保存不卡 tick | 1~1.5 周 |
| P3 | 多方块 + 端口 + 终端 | 玩家可存取；分页/搜索可用 | 2~3 周 |
| P4 | GT 适配 + AE2 网关 | GT 总线稳定；AE2 镜像不拖慢网络 | 1.5~2 周 |
| P5 | 平衡/本地化/文档 | 配置齐全；服务器压测通过 | 1 周 |

P1 必须先做「纯 Java 核心」，不碰 Minecraft 类。这样基准、属性测试、编解码都能快速迭代，也不会被 GT 的类加载拖慢。

---

## 16. 风险与备选方案

| 风险 | 影响 | 缓解 |
| --- | --- | --- |
| 类型爆炸（NBT/耐久变体） | 内存/保存/搜索变慢 | 规范化、类型预算、耐久策略、UI 警告、淘汰 |
| Key 规范化太慢 | 每次入库都卡 | 缓存 canonical payload；适配器入口一次计算；避免热路径 NBT 写 |
| 搜索体验差 | 百万类型找不到东西 | 服务端分页 + modid/矿辞索引 + NEI 拖拽 |
| AE2 网关拖慢网络 | ME 网络卡顿 | 只镜像白名单；版本缓存；默认 64 类 |
| GT 配方逻辑绕过 IInventory | 虚拟总线不可行 | 先 spike；输出用 sweeper；输入退回真实槽位补料 |
| 保存/崩溃刷物品 | 经济崩坏 | 保存时序、事务、补偿、审计、防刷清单 |
| 平衡失控 | 物流玩法消失 | 吞吐/维持费/EU/等级门控；配置化 |
| Java 8 字节码限制 | 不能用现代 API | jvmDowngrader 可用语法，但核心只用 Java 8 API |
| BigInteger 分配/GC | 大数热路径卡顿 | long 快路径、每 tick 汇总、BigCell 按需、大数 op 预算 |
| 大数 magnitude 过大 | 单值占内存/包体 | maxMagnitudeBytes、maxAmountPerOp、拒绝并提示 |
| AE2 long 上限 | 大于 9.22e18 的类型在 ME 里少报 | 默认不镜像；封顶视图需标注；完整精度用超维终端 |
| 多人权限漏洞 | 偷库存 | 服务端校验、会话、角色、审计 |

备选方案：

- **AE2 cell 扩展**：实现最快，但类型/容量/终端模型不满足需求；只适合作为 v0 原型。
- **外部数据库（SQLite/LevelDB）**：查询强，但 1.7.10 原生库/打包/并发/存档一致性风险高；v1 不采用。
- **内存映射文件**：适合 10M+ 类型，但实现复杂；作为未来优化。
- **每字段直接放 BigInteger**：语义正确，但 1M 类型内存/GC 不可接受；只作为 forceBigInteger 测试模式或小网络选择。
- **long 账本 + 溢出忽略/饱和**：会丢数值或复制物品；直接否决。

---

## 17. 待确认决策

下面这些需要你拍板，括号内是我的建议：

1. **BigInt 表示**：BigInt 语义 + long 快路径 + BigCell 侧表（推荐），还是每个字段直接放 BigInteger（实现简单，但 1M 类型内存/GC 不可接受）？
2. **forceBigInteger 模式**：是否保留？推荐保留，给测试/小网络用，不作为默认。
3. **单次操作上限**：maxAmountPerOp 按等级配置（推荐），还是全局一个上限？EU 是否按 bitLength 计费？
4. **AE2 超过 long 的类型**：不镜像（推荐，提示用超维终端）还是镜像为 Long.MAX_VALUE 封顶视图？
5. **气体是否独立账本**：推荐「流体账本 + class 视图」，避免同一物质两本账。
6. **AE2 定位**：终端优先 + 白名单镜像网关（推荐），还是必须让 AE2 终端直接看全库？后者需要自定义 AE2 终端，工作量大。
7. **消耗统计口径**：v1 补料量近似（推荐先做），还是必须精确到 GT 配方消耗（虚拟总线/mixin，v2 再做）？
8. **类型上限默认值**：1M 小值约 100~140MB；全大数约 400MB+；服务器内存预算多少？
9. **机器形态/等级**：5×5×5 核心 + 吞吐塔，UXV/MAX 门控，是否合适？是否要单方块版本？
10. **权限模型**：只跟 Orundum 队伍，还是需要独立的好友/公会权限？
11. **是否需要跨网络桥/跨维度**：v1 是否只做单网络？

---

## 附录 A：API 草案（仅设计，不落地）

    public interface StorageNetwork {
        BigInteger amount(SubstanceKey key);                   // 精确值，可能分配
        boolean hasBigAmount(SubstanceKey key);                // 内部/适配器快路径
        long amountLow(SubstanceKey key);                      // 仅 !hasBigAmount() 有效
        long amountCappedToLong(SubstanceKey key, long cap);   // 适配器快路径，避免构造 BigInteger
        BigInteger insert(SubstanceKey key, BigInteger amount, FlowCause cause, int nodeId);
        BigInteger extract(SubstanceKey key, BigInteger amount, FlowCause cause, int nodeId);
        BigInteger transfer(SubstanceKey key, BigInteger amount, int fromNodeId, int toNodeId);
        StorageTx beginTx();
        FlowView flow(SubstanceKey key);
        TerminalPage query(StorageQuery query, int page, int pageSize);
        void tick(long serverTick);
    }

    public interface StorageTx extends AutoCloseable {
        BigInteger insert(SubstanceKey key, BigInteger amount, FlowCause cause, int nodeId);
        BigInteger extract(SubstanceKey key, BigInteger amount, FlowCause cause, int nodeId);
        void commit();
        void rollback();
        void close();   // 未 commit 则 rollback
    }

    public interface FlowView {
        BigInteger stock();
        BigInteger totalIn();
        BigInteger totalOut();
        BigInteger totalConsumed();
        BigInteger totalProduced();
        BigInteger inLastSecond();
        BigInteger outLastSecond();
        BigInteger inLastMinute();
        BigInteger outLastMinute();
    }

    public final class EntryView {
        SubstanceKey key();
        BigInteger amount();      // 精确值
        boolean hasBigAmount();   // false 时可用 amountLow() 避免分配
        long amountLow();         // 仅 hasBigAmount()==false 有效
        BigInteger totalIn();
        BigInteger totalOut();
        int lastAccessTick();
        boolean watched();
    }

## 附录 B：配置草案

    [storage]
    maxTypes = 1000000
    zeroRetentionTicks = 1200
    segmentCount = 256
    maxKeyPayloadBytes = 65536
    maxMagnitudeBytes = 65536
    amountEncoding = HYBRID          // HYBRID / BIGINTEGER_ALWAYS（测试/小网络）
    typeLimitPolicy = REJECT_NEW

    [flow]
    trackHotKeys = 2048
    windowSeconds = 60
    dashboardIntervalTicks = 4
    nodeTopKeys = 8

    [persistence]
    snapshotIntervalTicks = 6000
    journalFlushAfterWorldSave = true
    journalBufferKB = 256
    backupGenerations = 2
    loadOnDemand = true

    [balance]
    tier = UXV
    opsPerTick = 4096
    itemPerOp = 64
    fluidPerOp = 4000
    maxAmountPerOp = 1e30            // 外部请求上限（终端/端口/自动化）；精确解析为 BigInteger，禁止先转 double；受信机器直连不受此限
    idleEuPer1000Types = 0
    euPerOp = 0
    euPerBigLimb = 0

    [integration]
    ae2GatewayEnabled = true
    ae2MirrorMaxTypes = 64
    ae2MirrorMode = WHITELIST
    gasPortsEnabled = true
    openComputersEnabled = false

## 附录 C：参考的现有类/接口

- GT 多方块：MTEExtendedPowerMultiBlockBase、MTEMultiBlockBaseGui、MTEHatchInputBus、MTEHatchOutputBus、MTEHatchInput、MTEHatchOutput。
- GT ME：MTEHatchInputBusME、MTEHatchOutputMEBase（ICellProvider/IMEInventoryHandler 的现成参考）。
- AE2：ICellProvider、IStorageGrid、IMEInventoryHandler、IAEStackType、IAEStack（long 数量——网关最高只能表达 Long.MAX_VALUE，BigInt 库存需封顶或不镜像）。
- GTNHLib：NetworkChannel、IPacket、ItemStackNBT、NumberFormatUtil、TeamManager。
- MC 1.7.10：WorldSavedData、IInventory、IFluidHandler、NBTTagCompound。
- 本仓库：OrundumEnergyService、WirelessComputeManager、GTCM_MultiMachineBase、DysonCore（ModularUI2 用法参考）。

---

## 附录 D：一句话总结给未来的自己

「无限」不是把数组开大：**类型不占空位、数量没有 long 上限、统计只跟变动走、存档只写脏段、接入只走一个事务**。大数用 BigInt 语义，但不要给每个字段一个 BigInteger——小值内联、溢出提升到 BigCell。这五件事做到，百万类型和实时流水就是工程问题，不是魔法。
