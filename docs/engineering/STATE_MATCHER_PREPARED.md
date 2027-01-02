# 状态匹配预编译、64-bit Bitmask 与共享缓存（PreparedMatcher & StateMatcherCache）

## 概述

`StateMatcher.prepare(StateColorList)` 将不可变的状态色规则列表编译为可复用的 `PreparedMatcher`（公开方法仅 `matchIndex(int[])`）。默认的 `StateMatcher.matchIndex` 与 `matches` 保持零准备的直接遍历匹配；当同一套状态规则会被多次查询时，调用方持有 `PreparedMatcher` 可消除重复扫描。

`RecipeDrawable` 采取**按实例惰性解析 + `ConstantState` 共享**：不在构造阶段或 `ConstantState.newDrawable()` 时建表（避免大量永不切换状态的实例支付建表成本）；规则条数 `<= 1` 时直接短路不查缓存。超过 1 条规则的 `STATEFUL_SOLID` 填充在首次状态切换时向 `StateMatcherCache.shared()` 查询（命中后存入 `ConstantState` 共享 `MatcherCell`）；若 `StateMatcherCache` 返回 `null`（例如 17–64 个 distinct condition IDs 或超出查表编译预算），则在第二次状态切换时校验可达不同 ID 数 `<= 64` 后，自动晋升为独立的 64-bit bitmask `StateMatcher.PreparedMatcher` 并存入 `ConstantState` 共享 `MatcherCell`（同 `ConstantState` 克隆共享，不构造 `MODE_DIRECT` 包装器），超过 64 个可达 ID 则直接维持 `StateMatcher.matchIndex`。

## 三层编译分发策略（当前 `1.2.3`）

设去重后的正条件 ID 数为 `K`（取正负条件绝对值）、规则条数为 `R`：

| 层级 | 触发条件 | 编码与匹配机制 | 载荷与特性 |
| --- | --- | --- | --- |
| **第 1 层：`short[]` 紧凑查表** | `K <= 16` 且 `R <= 32767` 且 `(1 << K) * R <= 1 << 22` | `K = 0` 常量直返；`K <= 2` 寄存器展开（无数组查表）；`3 <= K <= 16` 优先构造 1-probe 乘法完美哈希，否则线性探测哈希；最后一次 `table[mask]` 数组读 | 最大载荷 `2 * 2^16 = 128 KiB`；建表后不保留 `StateColorList` 引用；**可入 `StateMatcherCache`** |
| **第 2 层：64-bit Bitmask 快速求值器** | 不满足第 1 层条件，但 `K <= 64`（例如宽规则 `wide20` 或超预算 `budgetFallback`） | 同样采用 `K <= 2` 展开 / 完美哈希 / 线性探测将输入 `state[]` 编码为单 64 位位掩码 `long bits`，再按序扫紧凑的 `(relevantMask, expectedMask)` 规则数组（遇到必中通配规则后截断死规则） | 表载荷 `0 B`；数组按需倍增避免超大规则集预分配浪费；不进 `StateMatcherCache`，由 `StateMatcher.prepare` 独立持有或在 `RecipeDrawable` 第二次状态切换时自动晋升至 `ConstantState` 共享单元 |
| **第 3 层：直接匹配回退** | `K > 64` | 委托 `StateMatcher.matchIndex(rules, state)` | 零编译开销，无 ID 数量上限 |

- **复杂度**：第 1 层单次查询状态编码为 **`O(state.length)`**（寄存器比较或 O(1) 哈希探查，较旧版 `O(state.length * K)` 消除对 `K` 的线性依赖），查表为一次数组读；第 2 层编码为 `O(state.length)`、匹配为每条可达规则一次 `(bits & relevant) == expected` 位运算。
- 扫描条件 ID 时一旦发现第 `17` 个不同 ID 立即跳过第 1 层转入第 2 层（超过 `64` 转入第 3 层）；`R > 32767` 直接跳过第 1 层。

## 有界共享缓存：`StateMatcherCache`

`StateMatcherCache` 为进程级、按权重上限管理的有界 LRU 缓存，供 `RecipeDrawable` 在每实例首次状态切换时调用 `acquire`（初版随 `1.2.0` 发布，`1.2.3` 补齐 0 分配命中探测、精确计重与 `trimToWeight`）：

- **缓存键仅含条件列表与 0 分配命中探测（`1.2.3`）**：键为有序 `StateSpec` 数组而不含颜色值，规则条件相同但配色不同的两个 `StateColorList` 共享同一张查找表。命中查询通过监视器保护下的可复用 `probeKey` 直接比对入参 `StateColorList`（查完立即清空 `probeRules`），**稳态缓存命中零堆分配**，仅未命中且通过准入校验时才构建不可变 `Key`。
- **缓存接收策略与单次去重扫描**：`rules.size() > 32767` 直接返回 `null`；未命中时预扫描收集去重条件 ID 至局部 `idBuf` 并直接传递给 `StateMatcher.prepareTable`（避免二次扫描）。`distinct <= 8` 时按容量允许接收；`distinct > 8` 时要求表载荷（`2 * 2^K` 字节，不含键与对象头开销）不超过 `maxWeight / 8`，因此在默认 `1 MiB` 上限下最大表 `K = 16`（`128 KiB`）恰好可入缓存。单条总成本（表载荷 + 键估算 + 表结构开销）超过 `maxWeight` 或无法在表建构前满足下界时直接拒绝；第 2/3 层非 `short[]` 表不入缓存。
- **精确权重记账与主动裁剪 `trimToWeight(long)`（`1.2.3`）**：单条成本计入三项之和：① 表载荷 `2 * 2^K`；② `Key.estimateRetainedBytes(rules)`（`Key` 壳体、`StateSpec[]` 与每个 `StateSpec.conditions` `int[]`）；③ `PreparedMatcher.tableOverheadBytes()`（对象头、`short[]` 头与乘法哈希数组）。新增 `trimToWeight(long targetBytes)` 按 LRU 淘汰至总权重 `<= targetBytes` 并返回回收字节数（传 `0` 或清空后重建紧凑哈希桶，与 `clear()` 一致，可经 `DrawableMemoryPolicies.bindTrimCallbacks` 与 `FlightCache` 联动响应 `ComponentCallbacks2`）。建表与查表仍在锁外执行，监视器仅保护缓存映射读写；`StateMatcherCache` 仍面向“每实例初始化查一次”，不应在每帧查询热路径中重复查表。

## 等价性与平台差异

`PreparedMatcher` 三层实现与直接匹配在所有输入下逐点等价：相同有序规则首匹配、正/负条件语义、`0` 提前终止、无匹配返回 `-1`、`null` 抛 `NullPointerException`，并保留自定义 ID、负数状态、空数组与无终止符数组的行为。

**与 AOSP `StateListDrawable` 的差异**：AOSP 在 `indexOfStateSet` 返回 `-1` 后会用 `StateSet.WILD_CARD` 再做一次通配匹配；本库不做二次通配，`matchIndex` 返回 `-1` 后交由 `RecipeDrawable` 的 `fallbackColor` 处理，空 `StateSpec()` 只是按序排列的一条普通规则。

## 宿主 JVM 静默探针实测（Round 2，2026-12-29）

环境：OpenJDK `17.0.21.1`（OpenJDK 64-Bit Server VM，Linux `amd64`，4 cores），探针 `benchmark/StateMatcherProbe.java`（`bash benchmark/run-probes.sh --probe state-matcher`，每轮 `1,000,000` 次查询，4 轮热身 + 7 轮测量取中位数，差分校验 100% `ok`）：

| 夹具 | K | R | 策略层 | 建表耗时 (ns) | 表大小 (B) | direct (ns/1M) | prepared (ns/1M) | 实测加速比 | 回本查询次数 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| `pilot8` | 8 | 13 | 第 1 层（完美哈希查表） | `8,995` | `512` | `92.16M` | `15.06M` | **`6.12×`** (`6.119`) | `117` |
| `page2` | 2 | 2 | 第 1 层（寄存器展开） | `260` | `8` | `13.60M` | `7.07M` | **`1.92×`** (`1.924`) | `40` |
| `real4` | 4 | 4 | 第 1 层（完美哈希查表） | `1,800` | `32` | `17.71M` | `12.91M` | **`1.37×`** (`1.372`) | `375` |
| `custom6` | 6 | 9 | 第 1 层（完美哈希查表） | `1,000` | `128` | `49.22M` | `10.14M` | **`4.86×`** (`4.856`) | `26` |
| `short1` | 1 | 1 | 第 1 层（寄存器展开） | `536` | `4` | `8.84M` | `6.39M` | **`1.38×`** (`1.384`) | `219` |
| `wide20` | 20 | 9 | 第 2 层（64-bit bitmask） | `29,082` | `0` | `46.47M` | `12.51M` | **`3.71×`**（注 1） | — |
| `budgetFallback` | 16 | 65 | 第 2 层（64-bit bitmask） | `2,584` | `0` | `634.86M` | `3.49M` | **`181.9×`**（注 1） | — |

> 注 1：探针 CSV 因 `table == null`（`delegates=true`）在 `speedup` 列打印 `n/a`，表格中的 `3.71×` 与 `181.9×` 直接由同轮实测 `direct_ns / prepared_ns` 算出（`46,469,415 / 12,511,911` 与 `634,855,338 / 3,490,673`）。不同物理机/JVM 版本单次运行仍存在环境抖动。

### Round 3 专项对照实测（OpenJDK `17.0.21.1` Linux `x86_64` 纯宿主 JVM）

- **`StateMatcherCache.acquire()` 稳态命中分配（500k ops × 7 轮中位数，`default` 与 `-XX:-DoEscapeAnalysis` 双视图）**：
  - `real4_sameList`：`40.000 B (default) / 64.000 B (raw)` → **`0.000 B`**（双视图），耗时 `40.43 / 41.26 ns/op`（`2.25× / 1.79×` 提速）；
  - `pilot8_sameList`：`96.000 B` → **`0.000 B`**（双视图），耗时 `48.83 / 52.32 ns/op`（`2.67× / 2.28×` 提速）；
  - `pilot8_diffColors`（同条件异色共享命中）：`96.000 B` → **`0.000 B`**（双视图），耗时 `49.18 / 55.91 ns/op`（`2.52× / 1.99×` 提速）；
  - 精确计重核验：`size=2` 缓存权重由 R2 `648 B` 修正为 `1,472 B`（完整计入键与表结构开销）。
- **`RecipeDrawable` 24–32 个条件 ID 自动晋升 `MODE_BITMASK_PERFECT` 对照（AB/BA，1M ops × 7 轮中位数，稳态查询双视图均为 `0.000 B/op`）**：
  - `wide24_18rules`：核心匹配 `187.00 → 40.87 ns/op`（**`4.57×`**），端到端 `RecipeDrawable.setState` `230.59 → 91.00 ns/op`（**`2.53×`**）；
  - `wide28_22rules`：核心匹配 `161.59 → 40.31 ns/op`（**`4.01×`**），端到端 `setState` `198.70 → 63.08 ns/op`（**`3.15×`**）；
  - `wide32_26rules`：核心匹配 `202.06 → 41.05 ns/op`（**`4.92×`**），端到端 `setState` `234.11 → 65.12 ns/op`（**`3.60×`**）；
  - `wide32_48rules`：核心匹配 `273.61 → 45.26 ns/op`（**`6.05×`**），端到端 `setState` `296.21 → 70.72 ns/op`（**`4.19×`**）；
  - 克隆共享验证：`ConstantState.newDrawable()` 克隆体首次即继承已晋升的 `MODE_BITMASK_PERFECT` 匹配器。

## 适用范围与验证说明

- 实现位于 `core/src/main/java/io/github/jichuo1/meguviz/drawable/core/StateMatcher.java` 与 `StateMatcherCache.java`，由 `StateMatcherFastPathTest`、`StateMatcherCacheContractTest` 与 `CoreOptimizationContractTest` 覆盖，完整穷举与差分语料可通过 `./gradlew :core:contractStress --no-daemon` 运行。
- 上述数据全部来自宿主 HotSpot JVM，不外推至 Android ART 性能、设备帧耗时或真实功耗收益。
