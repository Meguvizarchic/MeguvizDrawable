# MeguvizDrawable API 与模块速查

本文件整理 `MeguvizDrawable` 的模块坐标、版本差异（当前仓库 `1.2.3` 与 Maven Central 历史基线 `1.2.0`）、SDK/语言要求、全量公开 API 签名及家族桥接边界。

> **版本标记说明**：未标注的 API 已包含于 Maven Central **`1.2.0`**；标注 **`[main/下版]`** 的公开 API 包含在当前 **`1.2.3`**（`main`）中，尚未包含在已发布的 Central `1.2.0` 制品中。

## 1. 模块坐标、平台要求与发布状态

6 个模块在当前仓库中统一版本为 **`1.2.3`**（`groupId`：`io.github.jichuo1.meguviz`）；除 `meguviz-drawable-lumen` 外，前 5 个制品在 Maven Central 的已发布基线为 `1.2.0`（由 `io.github.jichuo1.meguviz:meguviz-bom:1.2.0` 对齐）。全仓已彻底移除 JitPack，仅启用 `google()` 与 `mavenCentral()`。

| Artifact ID | 子项目 | minSdk / 运行时 | compileSdk / 语言 | Central 状态 | 关键依赖与说明 |
| --- | --- | --- | --- | --- | --- |
| `meguviz-drawable-core` | `:core` | JVM 8+ | Java 8 | `1.2.0` 已发布（仓库 `1.2.3`） | 零外部依赖；配方模型、状态编译与缓存、`FlightCache`、`BindingScope`、SPI；内嵌 `META-INF/proguard/meguviz-drawable-core.pro` |
| `meguviz-drawable-android` | `:android` | `21` | `37` / Java 8 | `1.2.0` 已发布（仓库 `1.2.3`） | 仅依赖 `core`；零 `kotlin-stdlib` / Compose 运行时；内嵌 `consumer-rules.pro` |
| `meguviz-drawable-compose` | `:compose` | `23` | `37` / Java 17 + Kotlin | `1.2.0` 已发布（仓库 `1.2.3`） | 依赖 `android`、Compose BOM `2026.09.00`（`runtime`/`ui-graphics`/`ui`）与显式 `kotlin-stdlib` |
| `meguviz-drawable-meguviz-android` | `:meguviz-android` | `27` | `37` / Java 17 | `1.2.0` 已发布（仓库 `1.2.3`） | 依赖 `android` 与 `meguviz-android-runtime:1.2.0`；零 `kotlin-stdlib`；内嵌 `consumer-rules.pro` |
| `meguviz-drawable-meguviz-ui` | `:meguviz-ui` | `27` | `37` / Java 17 + Kotlin | `1.2.0` 已发布（仓库 `1.2.3`） | 依赖 `android` 与 `meguviz-ui-core:1.2.0` |
| `meguviz-drawable-lumen` | `:lumen` | `27` | `37` / Java 17 | 未入 Central（已纳入 `1.2.3` 6 模块 `centralBundle`） | 依赖本地 `:core`（`BindingScope.claim`）、`:android` 与 Central `io.github.jichuo1:lumen-engine:1.6.6` |

> **工具链、R8 与构建说明**：
> - **`1.2.3`（`main`）**：Gradle `9.9.4`、AGP `9.5.3`、Kotlin `2.5.0`（元数据 `2.5.0`，Kotlin 消费方须 `2.4+`，推荐 `2.5.0`）、`androidx-activity 1.13.0`、Maven Central `io.github.jichuo1:lumen-engine:1.6.6`；Java 字节码版本不变（`:core`/`:android` Java 8，其余四桥 Java 17）。
> - **R8 消费者规则（`1.2.3`）**：`:core` 内嵌 `META-INF/proguard/meguviz-drawable-core.pro` 保护 `FlightCache$CacheEntry.pending`；`:android` 内嵌 `consumer-rules.pro` 保护 `ViewSlots$ForegroundSlot`、`OwnedDrawableWrapper$Api23`、`RecipeRipples$Api30`、`BitmapWeigher$Api34` 隔离类；`:meguviz-android` 内嵌 `consumer-rules.pro` 保护 `MeguvizBinding.workSlot0`/`workSlot1`、`Request.used`、`PostedWork.state`。
> - **Central `1.2.0` 制品**：Kotlin 模块（`:compose`、`:meguviz-ui`）以 Kotlin `2.4.21`（元数据 `2.4.0`）编译，兼容 Kotlin `2.3+` 消费方。
> - 根 `build.gradle.kts` 的 `centralBundle` 现已改为打包全部 6 个工作树模块（含 `:lumen`），需传入 `-Pmeguviz.profile=bridges -Pmeguviz.sign=true` 且不得混用 `-Pmeguviz.againstPublished=true`（后者专用于 CI 对已发布 `1.0.0` 基础库的三桥向后兼容检查）。
> - 仓库通过 `-Pmeguviz.profile=host|android|bridges` 控制包含的子项目，默认 `host` 仅包含 `:core`。

## 2. 核心公开 API 签名速查

### 2.1 `core` — 不可变配方模型（`io.github.jichuo1.meguviz.drawable.model`）

所有模型均完全不可变、按值判等、惰性缓存 `hashCode`（跨进程确定），可提为 `static final` 跨线程与跨 View 复用。

- `DrawingRecipe`
  - `static DrawingRecipe of(ShapeSpec shape, FillSpec fill)`（无描边，复用私有默认 `LayoutMetrics`，单次分配 `32 B`）
  - `static DrawingRecipe of(ShapeSpec shape, FillSpec fill, StrokeSpec stroke)` **`[main/下版]`**（带描边单次分配，避免 `of(...).withStroke(...)` 的中间对象）
  - `DrawingRecipe(ShapeSpec shape, FillSpec fill, StrokeSpec stroke, LayoutMetrics metrics)`
  - `DrawingRecipe withStroke(StrokeSpec stroke)` / `DrawingRecipe withMetrics(LayoutMetrics metrics)`（同值短路返回 `this`）
  - `shape()` / `fill()` / `stroke()` / `metrics()`
- `ShapeSpec`
  - `static ShapeSpec rectangle()` / `static ShapeSpec ellipse()`
  - `static ShapeSpec roundRect(Length radius)`（走 uniform 快路径：零数组、零 `Path`）
  - `static ShapeSpec roundRect(Length topLeft, Length topRight, Length bottomRight, Length bottomLeft)` **`[main/下版]`**（圆形四角简写，四角全相等时自动收敛至 uniform 快路径）
  - `static ShapeSpec roundRect(Length... radii)`（8 个分量：TL、TR、BR、BL 的 x/y；全相等时自动收敛至 uniform）
  - `Length uniformRadius()` **`[main/下版]`**（uniform 圆角返回半径，否则 `null`）
  - `Length radiusAt(int index)` **`[main/下版]`**（无拷贝按索引 `[0, 7]` 读圆角分量；`radii()` 返回防御性拷贝）
- `FillSpec`
  - `static FillSpec solid(int color)`
  - `static FillSpec statefulSolid(StateColorList rules, int fallbackColor)`
  - `static FillSpec linearGradient(float startX, float startY, float endX, float endY, int[] colors, float[] stops)`（端点与 stops 在 `[0, 1]`，2..64 个单调不减停靠点）
  - `kind()` / `color()`（仅 `SOLID`）/ `stateColors()` & `fallbackColor()`（仅 `STATEFUL_SOLID`）/ `startX()`..`endY()` / `colors()` & `stops()`（防御拷贝）
- `StrokeSpec(Length width, int color)`（居中描边；透明色仍保留描边宽；在 `RecipeDrawable` 中宽须小于边界宽/高）
- `Length`：`px(float)`、`dp(float)`、`boundsFraction(float value, Axis axis)`（`Axis.WIDTH`/`Axis.HEIGHT`，`[0, 1]`；`-0.0f` 归 `+0.0f`，拒 `NaN`/无穷）
- `LayoutMetrics`：`unspecified()`、`LayoutMetrics(12 个像素参数)`（当前 Android Canvas 后端要求 `opticalInset*` 全为 `0`）
- `StateSpec(int... conditions)`（正数要求存在，负数要求不存在，`0` 提前终止；禁止 `Integer.MIN_VALUE`；注意 `0` 之后元素仍参与 `equals`/`hashCode`）
- `StateColorList(List<StateSpec> specs, int[] colors)`（顺序首匹配，无 AOSP 二次通配，大小须一致）

### 2.2 `core` — 几何归一化、状态编译、单飞缓存与作用域（`...core` / `...cache` / `...binding`）

- `CornerRadii`
  - `static float[] normalize(float width, float height, float[] radii)`（统一比例缩放，返回新数组）
  - `static void normalizeInto(float width, float height, float[] radii, float[] out)` **`[main/下版]`**（零分配原地归一化，`out` 可与 `radii` 别名）
- `StateMatcher` & `StateMatcherCache`
  - `static boolean matches(StateSpec spec, int[] state)` / `static int matchIndex(StateColorList rules, int[] state)`
  - `static PreparedMatcher prepare(StateColorList rules)`：3 层编译快路径——`K <= 16` 且 `R <= 32767` 且 `(1<<K)*R <= 1<<22` 编 `short[]` 查找表（`K<=2` 寄存器展开 / 1-probe 乘法完美哈希 / 线性探测）；否则 `K <= 64` 自动使用 64-bit bitmask 快速求值器；仅 `K > 64` 退回直接匹配。编码复杂度 `O(state.length)`。
  - `StateMatcherCache`:
    - `static StateMatcherCache shared()` / `new StateMatcherCache(long maxWeight)`（默认上限 `DEFAULT_MAX_WEIGHT = 1 MiB`）
    - `PreparedMatcher acquire(StateColorList rules)`（按条件列表缓存 `short[]` 表；`[main/下版]` 通过可复用 `probeKey` 实现 0 分配命中探测，并按表载荷 + 键驻留估算 + 表结构开销精确计重；仅每实例初始化查一次，不缓存 fallback）
    - `long trimToWeight(long targetBytes)` **`[main/下版]`**（按 LRU 淘汰至总权重 `<= targetBytes` 并返回回收字节数，`0` 或清空后重建紧凑哈希桶）
    - `long weight()` / `int size()` / `void clear()`
- `FlightCache<K, V> implements AutoCloseable`
  - `static <K, V> Builder<K, V> builder(Executor workers, OwnerPoster owner)`
  - `Builder`: `maxEntries(int)`（默认 64）、`maxWeight(long)`、`maxFlights(int)`（默认 16）、`weigher(Weigher<V>)`、`evictionListener(EvictionListener<K, V>)`、`abandonRunning(boolean)`、`build()`
  - `V peek(K key)`（无锁 0 B 只读查表，不触发计算）
  - `Ticket<V> request(K key, Producer<K, V> producer, Subscriber<V> subscriber)`（命中 `READY` 与 `REJECTED_*` 均无锁/零分配；`Status { READY, JOINED, STARTED, REJECTED_CAPACITY, REJECTED_CLOSED }`；命中不回调 `onReady` 须同步取 `ticket.value()`；`Ticket.cancel()` 仅 owner 线程调用；`[main/下版]` 全部终态清 `Ticket.owner = null` 解钉缓存，`Producer`/`owner.post`/`onEvicted` 抛出致命 `Error` 时清理票据链并向上传播）
  - `V computeNow(K key, Producer<K, V> producer) throws Exception`（调用线程同步计算，不排队）
  - `void clear()` **`[main/下版]`**（以 `EvictionReason.CAPACITY` 清空所有已缓存条目并重置排空缓冲至初始容量 `16`，不关缓存、不撤在途飞行）
  - `long trimToWeight(long maxWeight)` **`[main/下版]`**（按 LRU 淘汰至总权重 `<= maxWeight` 并返回回收权重；`0` 清空含 0 权条目并重置排空缓冲；面向 `onTrimMemory`；平时连续 8 次低利用率亦自动折半缩容）
  - `long version()` / `Stats stats()` / `boolean isClosed()` / `void close()`
- `BindingScope implements AutoCloseable` & `SlotBinding<T>`
  - `BindingScope(long ownerEpoch)`: `bind(BindingEnvironment)`、`suspend()`、`resume(BindingEnvironment)`、`updateEnvironment(BindingEnvironment)`、`slot(String key, Slot<T>, Releaser<T>)`、`claim(String key)`（返回 `Claim`，与 `slot` 共享 32 个槽位上限，key 长度 `[1,64]`）、`begin(String key)`（64 key 上限，返回 `RequestStamp`）、`commit(RequestStamp, R, Installer<R>, Releaser<R>)`、`own(Releasable)`、`close()`（逆序释放并提升 Fatal `Error`）
  - `SlotBinding<T>`: `ensure(T expected, Object spec, long revision, Factory<T>)`（`Ensure { UNCHANGED, INSTALLED, REPLACED, NOT_OWNED }`）、`takeOver(T replacement, Object spec, long revision)`、`isOwned()`、`current()`、`appliedSpec()`、`environmentRevision()`、`close()`
- `spi`（实验性冷路径多边形扩展）
  - `ShapeProviderRegistry.Builder`: `offer(...)`、`register(ShapeProviderDescriptor, ShapeProviderFactory)`、`unregister(String id)`、`snapshot(long revision)`
  - `prepare(String id, ShapeRequest)` / `prepareWithFallback(String id, ShapeRequest)` / `contains(String id)`

### 2.3 `android`（`io.github.jichuo1.meguviz.drawable.android`）

- `RecipeDrawable extends Drawable`
  - `RecipeDrawable(DrawingRecipe recipe, float density)` / `static RecipeDrawable forView(View view, DrawingRecipe recipe)`
  - `DrawingRecipe recipe()`、`setAlpha`、`setColorFilter`、`setTintList`/`setTint`/`setTintMode`、`getConstantState()`（含 tint 或显式滤镜返回 `null`；`[main/下版]` 17–64 可达条件 ID 在第二次状态变更自动晋升 64-bit bitmask 匹配器并经 `ConstantState` 共享）、`mutate()`（返回自身）、`getOutline()`（保持 1.0.0 空轮廓，需轮廓请用 `RecipeRipples`）
- `RecipeRipples` **`[main/下版]`**（opt-in 凸形/API 30+ 非对称 `Outline` + 32 槽无锁缓存精确 mask 的标准 `RippleDrawable` 工厂，API 21+；全透明 `STATEFUL_SOLID` 轮廓 alpha 自动归 `0f`）
  - `create(RecipeDrawable content, ColorStateList|int rippleColor)`
  - `create(DrawingRecipe recipe, float density, ColorStateList|int rippleColor)`
  - `forView(View view, DrawingRecipe recipe, ColorStateList|int rippleColor)`
  - `maskOnly(ShapeSpec shape, float density, ColorStateList|int rippleColor)`（无内容层，轮廓 alpha 为 `0f` 仅裁剪不投阴影）
  - `maskOnlyForView(View view, ShapeSpec shape, ColorStateList|int rippleColor)`
- `ViewSlots`
  - `enum PaddingPolicy { PRESERVE_HOST, ADOPT_DRAWABLE }`
  - `static SlotBinding.Slot<Drawable> background(View view)` **`[main/下版]`**（默认使用 `PaddingPolicy.PRESERVE_HOST`）
  - `static SlotBinding.Slot<Drawable> background(View view, PaddingPolicy policy)`
  - `static void setBackgroundPreservingPadding(View view, Drawable background)` **`[main/下版]`**（一次性保留绝对/相对 padding 家族安装背景，未变时跳过恢复）
  - `static SlotBinding.Slot<Drawable> foreground(View view)`（仅 API 23+）
- `DrawableMemoryPolicies` **`[main/下版]`**（纯 Android SDK，`minSdk 21`，零 AndroidX）
  - `static long recommendedCacheWeightBytes(Context context)`（按屏幕像素与设备内存类计算 `min(2 * W * H * 4, (lowRam ? 0.12 : 0.20) * memClassBytes)`，下限 `1L`）
  - `static AutoCloseable bindTrimCallbacks(Context context, FlightCache<?, ?> cache)`（向应用 `Context` 注册 `ComponentCallbacks2`，弱引用持有 `cache`，按压力等级联动裁剪 `cache` 与 `StateMatcherCache.shared()`，返回幂等解绑句柄）
- `ViewLifecycleBinder`: `static ViewLifecycleBinder attach(View, BindingScope, EnvironmentSource)`
- `MainThreadPoster implements FlightCache.OwnerPoster`（共享静态主线程 `Handler`）
- `BitmapWeigher.INSTANCE`（按 `getAllocationByteCount()` 计重；`[main/下版]` API 34+ 经 `Api34` 隔离类累加 Ultra HDR `Gainmap` 底层位图字节；已回收返回 `0`）
- `OwnedDrawableWrapper extends Drawable implements Drawable.Callback, AutoCloseable`（单所有者外部 Drawable 包装器，最多 256 个挂起调度，不转发 API 29 `BlendMode`）
- `ExperimentalPolygonDrawable`（配合 `ShapePlanView` 的实验性多边形 Drawable）

### 2.4 可选桥接模块

- **`compose`（`io.github.jichuo1.meguviz.drawable.compose`）**
  - `@Composable fun rememberRecipePainter(recipe: DrawingRecipe, state: DrawableState = DrawableState.Default, mirrorInRtl: Boolean = false): Painter`
  - `RecipePainter(recipe, density, mirrorInRtl, state)`（`main` 上补齐非有限 DP 圆角与梯度坍塌安全跳过绘制，并通过 `DrawableState.sharedStateSet()` 零分配传态）
  - `DrawableState(enabled, focused, pressed, hovered, selected, checked, activated)`：`[main/下版]` 新增 `copy(...)`（无变化返回 `this`），底层采用 128 项静态 `STATE_SET_TABLE`
- **`meguviz-android`（`io.github.jichuo1.meguviz.drawable.meguviz.android`）**
  - `MeguvizBinding.create(LifecycleScope, ResourceState)`（纯 owner 线程简写）
  - `MeguvizBinding.create(LifecycleScope, ResourceState, BoundedMailbox)` **`[main/下版]`**（带邮箱无自定义 `RegistrySource` 简写）
  - `MeguvizBinding.create(LifecycleScope, ResourceState, BoundedMailbox, RegistrySource, long ownerEpoch)`（复用同一实例享同代次共享 `BindingLease` + 双槽无锁 `PostedWork` 池快路径）
  - `scope()`、`project()`、`density()`、`isActive()`、`sync()`、`begin(String key)`、`commit(Request, R, Installer<R>, Releaser<R>)`、`post(Request, R, Installer<R>, Releaser<R>, Listener)`、`close()`
- **`meguviz-ui`（`io.github.jichuo1.meguviz.drawable.ui`）**
  - `const val BACKGROUND_PROPERTY = "background"`
  - `fun <V : View> UiSession.bindRecipeBackground(ref: ViewRef<V>, padding: PaddingPolicy = PRESERVE_HOST, propertyId: String = BACKGROUND_PROPERTY): RecipeBackground`
  - `RecipeBackground`: `submit(DrawingRecipe)`（`[main/下版]` 前置校验 `opticalInsets` 全为 `0`，非零同步抛 `IllegalArgumentException`）、`invalidate()`、`writes`、`skips`、`isOwned`、`reclaim()`、`close()`
  - `const val FOREGROUND_PROPERTY = "foreground"` **`[main/下版]`**
  - `fun <V : View> UiSession.bindRecipeForeground(ref: ViewRef<V>, propertyId: String = FOREGROUND_PROPERTY): RecipeForeground` **`[main/下版]`**（委托 `ViewSlots.foreground`；本模块 `minSdk = 27`，运行时 `isSupported` 恒为 `true`）
  - `RecipeForeground` **`[main/下版]`**: `isSupported`、`submit(DrawingRecipe)`（同步校验 `opticalInsets`）、`invalidate()`、`writes`、`skips`、`isOwned`、`reclaim()`、`close()`
- **`lumen`（`io.github.jichuo1.meguviz.drawable.lumen`，依赖 Central `io.github.jichuo1:lumen-engine:1.6.6`）**
  - `LumenSurfaceBridge(BindingScope, LumenSurfaceSession, boolean ownsSession)`：
    - `bind([String key,] View, LumenSurfaceOptions, View source)`
    - `bind([String key,] View, LumenSurfaceOptions, View source, LumenSurfaceEnhancements)` **`[main/下版]`**
    - `bindSource([String key,] View, LumenSurfaceOptions, LumenContentSource[, LumenSurfaceEnhancements])` **`[main/下版]`**（以 `bindSource` 命名避免 Java `bind(view, opts, null)` 重载歧义）
    - `pause()`、`resume()`、`isClosed()`、`close()`
  - `LumenSurfaceBridge.Registration`：`key()`、`options()`、`enhancements()` **`[main/下版]`**、`status()`（`BOUND`/`UNBOUND`/`LOST`/`CLOSED`）、`update(LumenSurfaceOptions)`、`updateEnhancements(LumenSurfaceEnhancements)` **`[main/下版]`**、`update(LumenSurfaceOptions, LumenSurfaceEnhancements)` **`[main/下版]`**、`refresh()`、`close()`
  - `LumenPrismBridge` **`[main/下版]`**（针对 Central `lumen-engine:1.6.6` `LumenPrismGlass` 的托管与一次性工厂）：
    - `static LumenPrismBridge attach(BindingScope)` / `attach(BindingScope, LumenSurfaceSession, boolean ownsSession)`
    - `static Registration bind(BindingScope, [String key,] View, LumenPalette, LumenPrismOptions, LumenSurfaceSession, View source)`
    - 实例 `bind([String key,] View, LumenPalette, LumenPrismOptions, View source)`、`isClosed()`、`close()`
    - `LumenPrismBridge.Registration`：`key()`、`options()`、`palette()`、`isClosed()`、`isOwned()`、`update(LumenPrismOptions)`、`updatePalette(LumenPalette)`、`notifyPositionChanged()`、`setMaterialOpacity(float)`、`close()`

## 3. 与家族兄弟库的配合边界

- **`MeguvizAndroid`**：需接管 Activity/Fragment/Dialog 窗口生命周期、`BoundedMailbox`、`InsetsSlot` 或 `ResourceScope` 时转交 `$meguviz-android`；仅需把已有 `ViewScope` 接入配方提交时添加 `meguviz-drawable-meguviz-android:1.2.0`。
- **`MeguvizUI`**：需构建原生 View 树与布局作用域时转交 `$meguviz-ui`；仅需以属性方式把配方绑到 `ViewRef` 背景/前景时添加 `meguviz-drawable-meguviz-ui`（`bindRecipeBackground` 与 `LumenUiBridge` 共享同一 `UiSession` 节点的 `"background"` 互斥槽；`bindRecipeForeground` 独立占用 `"foreground"` 可共存）。
- **`LumenCoacervationEngine`**：需毛玻璃/液态折射/云母/棱镜/弹性动效时转交 `$lumen-coacervation-engine`；`meguviz-drawable-lumen` 仅提供 `BindingScope.claim` 互斥登记、幂等更新与宿主覆盖检测，不参与渲染。
