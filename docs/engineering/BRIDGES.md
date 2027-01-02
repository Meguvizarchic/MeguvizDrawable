# 桥接模块与接口对齐表

各桥接模块均为独立可选制品；基础库 `meguviz-drawable-core` 与 `meguviz-drawable-android` 不反向依赖任何桥接模块或上游运行时，且保持纯 Java 8、零 `kotlin-stdlib`。

设计原则：不复制上游内部对象图，仅调用上游公开 API。`meguviz-drawable-compose`、`meguviz-drawable-meguviz-android` 与 `meguviz-drawable-meguviz-ui` 已随基础库发布至 Maven Central `1.2.0`（`io.github.jichuo1.meguviz:meguviz-bom:1.2.0`）；`meguviz-drawable-lumen` 已全面切换至 Maven Central `io.github.jichuo1:lumen-engine:1.6.6`（零 JitPack），目前保留源码构建。

> **版本说明**：当前仓库 6 个模块版本均已提升至 **`1.2.3`**（`main`，采用 Gradle `9.9.4` / AGP `9.5.3` / Kotlin `2.5.0`，元数据 `2.5.0`，Kotlin 消费方须 `2.4+` / Java 17）；Maven Central 已发布历史基线为 `1.2.0`（由 Kotlin `2.4.21` / 元数据 `2.4.0` 编译，消费方 `2.3+`）。下文标注 **`[main/下版]`** / **`[main]`** 的新增 API 与优化包含于 `1.2.3`，尚未进入已发布的 Central `1.2.0` 制品。

## 制品一览与发布状态

| 制品 | 上游依赖（零 JitPack） | minSdk | 语言 / 字节码 | Central 状态 |
| --- | --- | --- | --- | --- |
| `meguviz-drawable-compose` | Compose BOM `2026.09.00`（`runtime`、`ui`、`ui-graphics`） | `23` | Kotlin / Java 17 | `1.2.0` 已发布（纳入 `meguviz-bom:1.2.0`） |
| `meguviz-drawable-meguviz-android` | `io.github.jichuo1.meguviz:meguviz-android-runtime:1.2.0` | `27` | 纯 Java / Java 17 | `1.2.0` 已发布（纳入 `meguviz-bom:1.2.0`） |
| `meguviz-drawable-meguviz-ui` | `io.github.jichuo1.meguviz:meguviz-ui-core:1.2.0` | `27` | Kotlin / Java 17 | `1.2.0` 已发布（纳入 `meguviz-bom:1.2.0`） |
| `meguviz-drawable-lumen` | Maven Central `io.github.jichuo1:lumen-engine:1.6.6` | `27` | 纯 Java / Java 17 | **未入 Central（已纳入 `1.2.3` 6 模块 `centralBundle`）** |

> **说明**：
> - `meguviz-drawable-lumen` 已彻底移除 JitPack 依赖并直接解析 Maven Central `io.github.jichuo1:lumen-engine:1.6.6`；根 `build.gradle.kts` 的 `centralBundle` 已调整为将全部 6 个工作树模块（含 `:lumen`）打包为 `meguviz-drawable-<version>-central-bundle.zip`，与仅用于 CI 向后兼容检查的 `-Pmeguviz.againstPublished=true` 解耦。源码构建请使用 `-Pmeguviz.profile=bridges`。
> - 请勿在桥接调用侧把 `RecipeBackground`、`RecipeForeground`、`MeguvizBinding`、`LumenSurfaceBridge.Registration` 或 `LumenPrismBridge.Registration` 存入 `WeakHashMap<View, ...>`，以免形成反向强引用环导致内存泄漏。

## Compose 桥（`meguviz-drawable-compose`）

`RecipePainter` 继承 `Painter`，渲染仍走 `RecipeDrawable`，Compose 端不引入第二套渲染器；`rememberRecipePainter` 按组合作用域管理生命周期。

| 输入变化 / 边界 | 处理方式 | 依据 |
| --- | --- | --- |
| `recipe`（按值）、`density`、`mirrorInRtl` | 重建新 `RecipePainter`，旧实例在组合遗忘时自动 `close()` | `RecipeDrawable` 固定配方与密度 |
| `state`（`DrawableState`） | 原地更新同一个 `RecipePainter`，外观未变则不触发重绘；`[1.2.3]` 新增 `DrawableState.copy(...)`（全标志未变时直接返回 `this` 零分配），内部预建 128 项（`1 shl 7`）静态 `STATE_SET_TABLE`，`RecipePainter` 通过 `sharedStateSet()` 零分配传态，公开 `stateSet` 直接克隆预建数组 | 消除频繁交互状态变更下的临时数组分配 |
| 尺寸（`Size`）与极端几何 | 绘制时四舍五入为整数像素边界；`[main]` 在 `onDraw` 前检查非有限尺寸、超宽描边、非有限 DP 圆角（`density <= 1f` 快速短路跳过遍历）及极小尺寸下线性渐变端点坍塌（安全跳过绘制而不崩溃） | 避免 `RecipeDrawable.setBounds` 异常中断 Compose 绘制流程 |
| 布局方向 | 仅当 `mirrorInRtl == true` 且为 RTL 时水平翻转绘制，不进入缓存键 | 配方本身与方向无关 |
| `alpha`、`ColorFilter` | `applyAlpha` / `applyColorFilter` 直接转发至 drawable，不额外触发二次重绘 | 同值守卫避免多余 `invalidate` |

离开组合时 `close()` 会移除 drawable callback 并将可见性设为 `false`，之后绘制为空操作并忽略迟到的状态赋值。纯 View 工程引入 `meguviz-drawable-android` 不会传递引入任何 Compose 或 Kotlin 依赖。

## MeguvizAndroid 桥（`meguviz-drawable-meguviz-android`）

`MeguvizBinding` 将 `BindingScope` 接入 `MeguvizAndroid` 的三个核心组件，不自建线程、Handler 或帧回调。

- **纯主线程简写（2 参）**：`MeguvizBinding.create(lifecycle, resources)`（等价于 `mailbox = null`、恒为 `0` 修订号的 `RegistrySource`、`ownerEpoch = 0`；对接 `ViewScope` 写作 `MeguvizBinding.create(scope.lifecycle(), scope.resources().state())`）。
- **带邮箱无自定义注册表简写（3 参，`[1.2.3]`）**：`MeguvizBinding.create(lifecycle, resources, mailbox)`，等价于 `create(lifecycle, resources, mailbox, NO_REGISTRY, 0L)`，构造时通过无副作用 `mailbox.newSlot()` 及早校验邮箱归属线程与打开状态。
- **异步帧安装（3 参 / 5 参）**：调用 `begin(key)` + `post(...)`。**请复用同一个 `MeguvizBinding` 实例**以享受以下 `[main]` 优化与加固：
  - **同代次共享 `BindingLease`**：同一 attach/rebind/resource/theme 代次内所有 `begin(key)` 共享同一张 `BindingLease` 与 `WorkToken`，仅在代次推进时轮换关闭旧租约，消除每请求创建/关闭租约的开销；
  - **双槽无锁 `PostedWork` + `ReleaseWork` 池**：`post` 复用最多 2 组预绑 `ReleaseWork` 的 `PostedWork`（`AtomicReferenceFieldUpdater` `getAndSet`/`CAS`，无 ABA，`volatile boolean closed` 终态撤回，释放器先清载荷且抛错不回池），结合 `core` 侧 `RequestStamp.EpochSnapshot`（`64 B → 32 B`），宿主探针实测 `begin()` 降至 `64 B`、`begin+post+drain+frame` 降至 `185.3 B`（default）/ `208.0 B`（raw），详见 [PERFORMANCE_GUIDE.md](PERFORMANCE_GUIDE.md)；
  - **`commit()` 直接双重校验与异常隔离**：直接核对 `lifecycle.isCurrent(token)` 与 `lifecycle.isActive()`，不再构造每调用闭包与单元素数组；`sync()` 仅在资源/主题 `EpochDomain` 关闭时关闭桥接，不吞掉宿主 `registry.revision()` 抛出的 `IllegalStateException`；`begin()` 失败时不泄漏新分配的 `slots` 条目；
  - **R8 消费者规则（`1.2.3`）**：`meguviz-android/consumer-rules.pro` 以 `-keepclassmembers,allowshrinking` 保护 `MeguvizBinding.workSlot0`/`workSlot1`、`Request.used` 与 `PostedWork.state` 的反射字段名，确保 R8 混淆下 `Atomic*FieldUpdater` 正常工作。

| 上游组件 | 采用字段 | 映射对象 |
| --- | --- | --- |
| `ResourceState.dependencies(ALL)` | 两个 `EpochDomain` 的 `epoch()` 之和 | `BindingEnvironment.resourceRevision`（按 `EpochDomain.matches` 增量复用不可变 `BindingEnvironment`） |
| `ResourceState.snapshot().densityDpi` | `densityDpi / 160f` | `density()`，供 `RecipeDrawable` 使用 |
| 调用方 `RegistrySource` | `revision()` | `BindingEnvironment.registryRevision`（校验非负） |
| `LifecycleScope.isActive()` | `sync()` 对齐 | 不活跃则 `suspend`，恢复则 `resume` |
| `LifecycleScope.lease(ALL, 资源域)` / `WorkToken` | 同代次共享租约（`[main]`） | `commit`/`post` 同时通过 `WorkToken` 与 `BindingScope` `RequestStamp` 双重校验 |
| `LifecycleScope.own(Registration)` | 生命周期关闭时级联关闭桥与 `BindingScope` | 仅在槽位仍为本库所有时清除；异常合并优先提升 Fatal `Error` |
| `BoundedMailbox.offerState` | 按 `key` 分配 `Slot`（上限 64） | `post` 仅保留最新项；被替换/拒绝/丢弃时执行线程安全的 `releaser` |

**与上游的有意差异**：`LifecycleScope.commit` 回调若抛异常会关闭整个 `LifecycleScope`，`MeguvizBinding.commit` 先释放结果再重抛而不关闭共享生命周期；`post` 传入 `Listener` 时，非致命异常转交 `Listener.onFailure` 而不关闭共享邮箱（Fatal `Error` 仍立即重抛）。View 分离导致 `attach` 代次变化时令牌失效返回 `STALE`；仅 `setStarted(false)` 等不改代次的暂停返回 `INACTIVE`。

## MeguvizUI 桥（`meguviz-drawable-meguviz-ui`）

本模块以 `MeguvizUI` 属性机制管理 View 背景与前景：

- **`UiSession.bindRecipeBackground(ref, padding = PRESERVE_HOST, propertyId = "background")`**（Central `1.2.0`）：返回 `RecipeBackground`，以 `PropertyOwnership.EXCLUSIVE` 占用 `"background"`（与 `LumenUiBridge` 共享同一 `UiSession` 节点的 `"background"` 互斥槽，重复绑定会显式抛冲突异常）。
- **`UiSession.bindRecipeForeground(ref, propertyId = "foreground")`**（**`[1.2.3]`**）：返回 `RecipeForeground`，以 `PropertyOwnership.EXCLUSIVE` 占用 `"foreground"`，可与 `bindRecipeBackground` 或 `LumenUiBridge` 在同一 View 上零冲突共存。委托 `ViewSlots.foreground(view)`（不触碰 View padding）；本模块 `minSdk = 27`，因此在支持的 Android 运行时上 `isSupported` 恒为 `true`（属性保留用于源码/二进制兼容）。

两者共有的所有权、校验与密度快路径（底层统一委托内部 `RecipeSlotWriter`）：
- **`[1.2.3]` `opticalInsets` 提交期前置校验**：`RecipeBackground.submit(recipe)` 与 `RecipeForeground.submit(recipe)` 在提交时同步检查 `opticalInset*` 全为 `0`，非零立即抛出 `IllegalArgumentException`，防止不支持的配方延后到 `UiScheduler` 帧回调内才抛错。
- 等值配方由属性绑定跳过；调用 `invalidate()` 后若配方与密度均未变，仍保留已安装的 `RecipeDrawable`。
- **`[main]` 复合密度追踪与单帧采样复用**：同时编码 `(densityDpi, floatToRawIntBits(density))` 检测离散 DPI 与浮点缩放变化（且仅在写入成功后提交密度状态，异常或 `NOT_OWNED` 不污染缓存）；`densityUnchanged()` 采样到的密度缓存供同帧紧随的 `write()` 直接消费，消除同帧二次 `displayMetrics` 读取，并复用单例 `SlotBinding.Factory` 消除每次写入的闭包分配。
- 宿主在外部覆盖背景/前景后，`isOwned` 立即变为 `false`，后续写入不会误覆盖宿主对象；调用 `reclaim()` 会先 `binding.invalidate()` 清掉等值缓存，使随后提交同一配方时也能收回所有权。
- View 释放、节点 `rebind` 或会话关闭时自动关闭绑定，且仅在槽位仍为本绑定安装的实例时将其清除。

## Lumen 桥（`meguviz-drawable-lumen`，依赖 Central `lumen-engine:1.6.6`）

### 1. `LumenSurfaceBridge`（表面会话桥）

`LumenSurfaceBridge` 通过 `BindingScope.claim(key)` 独占属性登记（默认 key `"background"`），材质、采样与动画仍由 Lumen 控制。`[main/下版]` 在完整保留 `1.0.0` `bind([key,] view, options, View source)` 签名的基础上新增：
- **`LumenSurfaceEnhancements` 绑定重载**：`bind([key,] view, options, View source, LumenSurfaceEnhancements)`；
- **`LumenContentSource` 绑定重载**：`bindSource([key,] view, options, LumenContentSource)` 与 `bindSource([key,] view, options, LumenContentSource, LumenSurfaceEnhancements)`（使用独立方法名 `bindSource` 避免 Java 调用 `bind(view, options, null)` 的重载二义性）；
- **`Registration` 增量方法**：`enhancements()`、`updateEnhancements(LumenSurfaceEnhancements)` 与原子 `update(LumenSurfaceOptions, LumenSurfaceEnhancements)`（`options.enabled` 切换或后续异常后即时同步 `installed` 避免假 `LOST`；`close()`/`abandon()` 清空 `view`/`source`/`contentSource` 防句柄滞留泄漏，并优先提升 Fatal `Error`）。

| 实际观测行为 | 桥接层处理方式 |
| --- | --- |
| `bind` 将 View 背景替换为 Lumen `SurfaceDrawable`，`update` 复用同一实例 | 记录已安装背景引用；`update`/`updateEnhancements` 仅在配置变化时透传给 Lumen |
| 宿主替换背景后，Lumen 原生 `isBound()` 仍可能返回 `true` | 桥接对比 `view.getBackground()` 与已记录实例，立即报告 `LOST` 并停止写入 |
| View 分离时 Lumen 自动解绑并恢复原背景，重附着后不会自发重绑 | 状态转为 `UNBOUND`；重附着后调用 `refresh()` 按原 `source`/`contentSource` + 最新选项/增强重绑并返回 `REBOUND` |
| 会话已关闭时直接调用原生 `bind` 可能返回无效绑定而不抛错 | 桥接在占用 `key` 前检查 `session.isClosed()` 并抛出 `IllegalStateException` |

使用共享 `LumenSurfaceSession` 时**必须**将 `ownsSession` 设为 `false`，桥接关闭时不会暂停或销毁共享会话。

### 2. `LumenPrismBridge`（棱镜玻璃桥，`[main/下版]`）

面向 Central `lumen-engine:1.6.6` 的 `LumenPrismGlass` 提供 opt-in 托管适配器与一次性静态工厂，均严格检查主线程（`Looper.getMainLooper().getThread()` + owner 线程）、失败完整回滚 `BindingScope.Claim`、检测宿主替换背景（`isOwned()`）、`close()` 幂等清理 View 引用并提升 Fatal `Error`：
- **托管多视图**：`LumenPrismBridge.attach(scope)` 或 `LumenPrismBridge.attach(scope, session, ownsSession)`，随后调用 `bridge.bind([key,] view, palette, options, source)`；
- **一次性单视图**：`LumenPrismBridge.bind(scope, [key,] view, palette, options, session, source)`；
- **`Registration` 操作**：`key()`、`options()`、`palette()`、`isClosed()`、`isOwned()`、`update(LumenPrismOptions)`（幂等）、`updatePalette(LumenPalette)`（幂等）、`notifyPositionChanged()`、`setMaterialOpacity(float)`、`close()`。

> 注：针对 Central `io.github.jichuo1:lumen-engine:1.6.6` 基线，当前 `LumenPrismBridge` 的绑定入参为 `View source`（与 Central `1.6.6` `LumenPrismGlass` 构造签名一致）。

## 适用范围与验证说明

- **已验证覆盖**：宿主 JVM 上全部 6 模块通过 `bash gradlew -Pmeguviz.profile=bridges --no-daemon check`（含 `CoreContractTest`、`MeguvizBindingTest`、`RecipeRipplesTest`、`RecipeForegroundUnitTest`、`LumenSurfaceBridgeTest`、`LumenPrismBridgeTest`、全部模块 Lint、许可校验、`1.0.0` & `1.2.0` ABI 超集校验，以及 `-Pmeguviz.againstPublished=true` 对 Central 1.0.0 基线的三桥构建）；全部 4 座桥的 `androidTest` APK 组装通过；单台 API 34 模拟器早期已通过 Compose（89 项，含硬件窗口 PixelCopy）、MeguvizAndroid 桥（17 项）、MeguvizUI 桥（58 项）与 Lumen 桥（45 项）设备合同。
- **未覆盖边界**：API 23–26 上的 Compose 桥、API 27–33 上的各桥接模块、Lumen `1.6.6` 新桥重载与 `LumenPrismBridge` 的真机硬件渲染矩阵、`R8` 混淆后的桥接消费及 `BoundedMailbox` 真机高压场景，均须在各自目标设备环境补跑验证。
