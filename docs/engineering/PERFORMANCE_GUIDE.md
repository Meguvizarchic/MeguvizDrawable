# 性能测量指南

本文件记录 MeguvizDrawable 的性能测量协议与宿主 JVM 测量演进。原则：仅报告可复现测量，分配、准备成本、内存与帧耗时分开陈述，且每次改动前必须先通过对应正确性合同与 ABI 超集检查。不同硬件/JDK 的绝对纳秒数分开记录、不跨机器混比。

## 测量协议

| 项 | 方法 |
| --- | --- |
| 分配计数 | 宿主 JVM 使用 `com.sun.management.ThreadMXBean.getThreadAllocatedBytes(tid)` 包裹测量循环，报告单次调用分配字节数 |
| 运行视图 | 每次对比同时记录默认视图（开启逃逸分析 EA）与 `-XX:-DoEscapeAnalysis`（原始分配视图） |
| 固定夹具 | 预建键、生产者与订阅者，循环内夹具零额外分配；核心探针每轮 `1,000,000` 次调用（4 轮热身 + 7 轮测量取中位数），绑定探针 `200,000` 次 |
| 进程隔离 | 每个视图与探针在独立 JVM 进程中运行 |
| 正确性前提 | 同源码先通过 `bash gradlew -Pmeguviz.profile=bridges --no-daemon check :core:contractStress` 与 `tools/check_abi_superset.py` |

## 复现命令（Linux / macOS / Windows）

```bash
# 1. 全模块编译、单测、Lint 与扩展压力语料（JDK 17）：
bash gradlew -Pmeguviz.profile=bridges --no-daemon check :core:contractStress

# 2. 跨平台宿主 JVM 探针（Linux / macOS，CI 默认运行 --compile-only）：
bash benchmark/run-probes.sh --compile-only
bash benchmark/run-probes.sh --probe flightcache-alloc --view default
bash benchmark/run-probes.sh --probe flightcache-alloc --view raw
bash benchmark/run-probes.sh --probe flightcache-hit
bash benchmark/run-probes.sh --probe flightcache-retention
bash benchmark/run-probes.sh --probe state-matcher
bash benchmark/run-probes.sh --probe model
bash benchmark/run-probes.sh --probe binding --view raw --runtime-jar <path-to-meguviz-android-runtime.jar>
```

Windows PowerShell 亦保留等价脚本：`benchmark/run-flightcache-probe.ps1`、`benchmark/run-binding-probe.ps1`、`benchmark/run-pilot.ps1`。

---

## Round 1 & Round 2 架构升级与静默基准汇总（2026-12-29）

静默测量环境：OpenJDK `17.0.21.1`（OpenJDK 64-Bit Server VM，Linux `amd64`，4 cores），独立进程顺序采集（`bash benchmark/run-probes.sh`）。

### 1. `FlightCache`：无锁热读 + Dekker 延迟 LRU + 单对象 `Ticket`（`FlightCacheAllocationProbe` & `FlightCacheHitLatencyProbe`）

核心架构演进：
- **无锁零分配热读**：以 `ConcurrentHashMap` + 无锁 `pendingHead` 延迟触摸栈 + 8-stripe `AtomicLongArray` 命中计数 + `CacheEntry.readyTicket` / 共享静态拒绝 `Ticket` 取代读路径持锁与临时对象构造。
- **单对象 `Ticket` 合并 `Sub`**：将内部订阅节点合并入 `Ticket<V>` 本体（`byte statusCode` + 3 `boolean` 紧贴 12 B 对象头，互斥生命周期复用 `Object prevOrValue`），在 64-bit CompressedOops 下每张在途票精准 **`40 B`**（相对 Round 1 的 `64 B` 降 **`-37.5%`**，相对 2026-11-04 基线 `56 B` 再降 **`-28.6%`**），且保持 `O(1)` 侵入式双向链表取消；同时私有 `Flight<K, V>` 直接实现 `Cancellation, Runnable` 省去 `STARTED` 匿名 `Runnable` 闭包。
- **低内存裁剪**：新增 `clear()` 与 `trimToWeight(long)` 原地按 LRU 裁剪缓存，保留在途飞行且不关闭缓存。

分配结果（每调用分配字节数，7 轮中位数）：

| 路径 | 历史基线 `2690458` (raw) | 2026-11-04 (default / raw) | Round 1 (default / raw) | **Round 2 当前 `main` (default / raw)** |
| --- | --- | --- | --- | --- |
| 命中 (`hit`) | `104.000` | `32.000 / 32.000` | `0.000 / 0.000` | **`0.000 / 0.000`** |
| 加入 (`join`) | `104.000` | `56.000 / 56.000` | `64.000 / 64.000` | **`40.000 / 40.000`** |
| 拒绝 (`reject`) | `136.000` | `32.000 / 64.000` | `0.000 / 0.000` | **`0.000 / 0.000`** |
| `peek` 参照 | `0.000` | `0.000 / 0.000` | `0.000 / 0.000` | **`0.000 / 0.000`** |

同主机（OpenJDK `17.0.21.1` Linux `amd64`）单线程 `FlightCacheHitLatencyProbe`（7 轮中位数）：`peek_hit_ns = 41.45 ns/op`，`request_hit_ns = 41.07 ns/op`（`stats_hits_per_measured_op = 1.0`）。`FlightRetentionProbe` 实测 `weak_total = 14, remaining_while_ticket_retained = 0, remaining_after_ticket_dropped = 0, violations = 0`。

### 2. `StateMatcher.PreparedMatcher`：三层 `O(state.length)` 编码 + 64-bit Bitmask（`StateMatcherProbe`）

- 升级为 3 层分发：① `short[]` 查表（`K <= 2` 寄存器展开 / 1-probe 乘法完美哈希 / 线性探测），② `K <= 64` 64-bit bitmask 快速求值器（按需倍增避免超大规则集预分配），③ `K > 64` 直接匹配。
- OpenJDK `17.0.21.1` Linux `amd64` 静默实测（每轮 100 万次，完整 7 夹具明细见 [STATE_MATCHER_PREPARED.md](STATE_MATCHER_PREPARED.md)）：
  - `pilot8`（`K=8, R=13`）：`92.16 ms → 15.06 ms`（**`6.12×`**，回本 `117` 次）
  - `custom6`（`K=6, R=9`）：`49.22 ms → 10.14 ms`（**`4.86×`**，回本 `26` 次）
  - `wide20`（`K=20, R=9`，64-bit bitmask）：`46.47 ms → 12.51 ms`（**`3.71×`**）
  - `budgetFallback`（`K=16, R=65`，64-bit bitmask）：`634.86 ms → 3.49 ms`（**`181.9×`**）

### 3. `MeguvizBinding` + `BindingScope`：`EpochSnapshot` + 同纪元共享 `BindingLease` + 双槽无锁池（`BindingPostAllocationProbe`）

核心优化：
- **`core` 侧 `RequestStamp.EpochSnapshot`**：同纪元内共享不可变快照，`RequestStamp` 由 `64 B → 32 B`，`BindingScope.commit()` 正常路径降为单次引用比较；
- **`meguviz-android` 侧同纪元共享 `BindingLease`**：同一 attach/rebind/resource/theme 纪元复用单张 `BindingLease` 与 `WorkToken`；
- **`meguviz-android` 侧双槽无锁 `PostedWork` + `ReleaseWork` 池**：`AtomicReferenceFieldUpdater` 无 ABA 复用，预绑固定 `releaseTask`，`volatile boolean closed` 终态防残留；`commit()` 直接核对双门禁省去闭包/数组分配。

结果（OpenJDK `17.0.21.1` Linux `amd64`，`200,000` 次/场景，配合同轮 `MeguvizAndroid` 运行时）：

| 路径 | 2026-11-07 改前 (default / raw) | 2026-11-07 投影缓存 (default / raw) | **Round 2 当前 `main` (default / raw)** | Round 2 耗时 (default / raw) |
| --- | --- | --- | --- | --- |
| `project()` | `32 / 104 B` | `0 / 0 B` | **`0.000 / 0.000 B`** | `75.3 / 36.7 ns` |
| `begin()` | `352 / 456 B` | `328 / 328 B` | **`64.000 / 64.000 B`** | `219.6 / 133.3 ns` |
| `begin+post+drain+frame()` | `621.2 / 944 B` | `594.8 / 712 B` | **`185.267 / 208.001 B`** | `890.9 / 608.9 ns` |

*(跨 3 仓联合 `JointPipelineProbe` 含 `stage4-drawable-bridge` 静默实测：`12,145 checks passed`，`joint_steady` 8 槽 × 4,000 轮中位 `2,835 ns`（`2.84 µs/frame`）、p95 `5,170 ns`、p99 `9,742 ns`、`136 B/frame`，纯宿主模拟。)*

### 4. 模型构造、哈希与 `RecipeDrawable` / 桥接零分配快路径

- **不可变模型（`ModelProbe`，OpenJDK `17.0.21.1` Linux `amd64` 7 轮中位数）**：
  - `DrawingRecipe.of(shape, fill)`：`32.0 B`（四参构造器配合 `LayoutMetrics.unspecified()` 为 `96.0 B`）；`[main]` 新增 3 参 `DrawingRecipe.of(shape, fill, stroke)` 省去 `of().withStroke()` 的中间对象；`FillSpec.solid(c)` 为 `56.0 B`；
  - 惰性确定性 `hashCode()`：`0.126 ns`；等值非同一键 `HashMap.get`：`134.99 ns`；`ShapeSpec.uniformRadius()` / `radiusAt(int)` 与 `CornerRadii.normalizeInto(...)` 零拷贝。
- **`RecipeDrawable` 结构减负**：
  - 无描边时 `strokePaint = null`（惰性，零多余 `Paint`）；
  - uniform 圆角（`ShapeSpec.roundRect(Length)` 或 8 相等分量）直接由 `normalizeUniformRadius` 标量归一化并走 `Canvas.drawRoundRect`，**零 `float[8]`、零 `Path`**；仅非对称圆角才惰性分配 `float[8]` 与 `roundedPath` 并原地调用 `CornerRadii.normalizeInto`；
  - 线性渐变按 4 坐标缓存 `LinearGradient` 实例，边界平移/尺寸未改梯度端点时不重建着色器；
  - `setTintList`/`setTintMode` 同引用短路 + 2-slot `PorterDuffColorFilter` 缓存；
  - 首次 `STATEFUL_SOLID` 状态变更才惰性向 `StateMatcherCache.shared()` 获取 `PreparedMatcher`；`draw()` 热路径零分配。
- **`MeguvizUI` 桥与 `Compose` 桥**：`RecipeBackground`/`RecipeForeground` 复用单例 `SlotBinding.Factory` 且用 `(densityDpi, floatToRawIntBits(density))` 精确判等；`DrawableState.stateSet` 先计数后单次精确分配 `IntArray(count)`。

---

## 历史测量归档参考（2026-11-08 Apple M4 macOS JDK `21.0.12.1`）

早先存档于 `docs/engineering/evidence/runs/` 的原始 CSV（macOS aarch64 Apple M4 / OpenJDK `21.0.12.1`，与上述 Linux amd64 JDK 17 环境不同，仅供纵向对照当时基线提交 `b087b3f` / `c006a11`）：
- `2026-11-08-model-probe/model-probe.csv`：重复 `hashCode()` `29.3 ns → 0.049 ns`，`HashMap.get` `106.3 ns → 85.5 ns`，`FillSpec.solid` `80 B → 56 B`，`DrawingRecipe.of` `32 B` vs `96 B`。
- `2026-11-08-flightcache-hit/fc-hit-probe.csv`：锁内 10 项计数器去原子后单线程 `peek` `6.64 → 5.29 ns`、`request` `10.06 → 9.65 ns`。

## 平台渲染与模块独立性红线

- `RecipeDrawable` 的 `ConstantState`/`mutate`、Paint/Path 惰性复用与 `PreparedMatcher` 符合平台 copy-on-write 原则；非 uniform 圆角依赖 `drawPath` 光栅化；复杂模糊/液态折射与 `RenderEffect`/`RuntimeShader` 交由 Lumen，基础库保持纯 Java 8 且不引入 `BlurMaskFilter`、RenderScript、AndroidX 或 `kotlin-stdlib`。
- `:core`（默认 `host` profile）零 Android 与兄弟库依赖；`:android`（`-Pmeguviz.profile=android`）零 Kotlin 与 Compose 依赖；四座可选桥接（`-Pmeguviz.profile=bridges`）仅单向依赖基础库与各自上游，见 [BRIDGES.md](BRIDGES.md)。

## 适用范围与验证说明

- 本文记录的所有微基准、分配字节数与延迟中位数均采集于桌面宿主 HotSpot JVM，用于对比纯 JVM 路径的局部开销。
- 上述数据不代表 Android ART 对象布局、GC 停顿、设备帧耗时（FPS）、热节流或真实业务页面收益；Android 与硬件 Canvas 表现须以设备 instrumentation 测试及业务页面基准为准。
