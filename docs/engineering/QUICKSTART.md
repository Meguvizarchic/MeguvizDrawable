# 快速上手

本页核心 Java 代码片段与以下两份受测样例保持一致：

- 纯 Java 部分：[`QuickStartSample.java`](../../core/src/test/java/io/github/jichuo1/meguviz/drawable/samples/QuickStartSample.java)，由 `:core:contractTest`（`gradlew check`）编译并运行，结果由 `CoreAdditionalContractTest.quickStartSampleRuns` 断言。
- Android 部分：[`AndroidQuickStartSample.java`](../../android/src/androidTest/java/io/github/jichuo1/meguviz/drawable/android/samples/AndroidQuickStartSample.java)，由 `:android:assembleDebugAndroidTest` 随 Android 构建编译校验（不直接作为设备用例执行）。

> **版本说明**：
> - **当前版本 `1.2.3`（`main`）**：在 `1.2.0` 基础上新增 `DrawingRecipe.of(shape, fill, stroke)`、`ShapeSpec.roundRect(tl, tr, br, bl)`、`ShapeSpec.uniformRadius()`/`radiusAt(int)`、`CornerRadii.normalizeInto`、`StateMatcherCache.trimToWeight(long)`、`FlightCache.clear()`/`trimToWeight(long)`、`RecipeRipples`、`ViewSlots.background(view)`、`ViewSlots.setBackgroundPreservingPadding`、`DrawableMemoryPolicies`、`BitmapWeigher` API 34+ Ultra HDR `Gainmap` 计重、`DrawableState.copy`、`MeguvizBinding.create(lifecycle, resources, mailbox)`、`UiSession.bindRecipeForeground`、`:meguviz-ui` `opticalInsets` 提交期前置校验、`LumenSurfaceBridge.bindSource` + `LumenSurfaceEnhancements`、`LumenPrismBridge`，以及 `:core`/`:android`/`:meguviz-android` 内置 R8 消费者规则。
> - **Maven Central 已发布基线 `1.2.0`**（`io.github.jichuo1.meguviz:meguviz-bom:1.2.0`）：包含 `DrawingRecipe.of(shape, fill)`、`withStroke`、`withMetrics`、`RecipeDrawable.forView`、`FlightCache`、`StateMatcherCache`、`ViewSlots.background(view, policy)`/`foreground` 及 3 座已发布桥接，不含下方标注 **`[1.2.3]`** 的新增能力。

## 1 分钟接入

启用 `google()` 与 `mavenCentral()`（无需 JitPack）：

```kotlin
dependencies {
    implementation("io.github.jichuo1.meguviz:meguviz-drawable-android:1.2.3") // 已传递包含 core，零 kotlin-stdlib，内置 R8 规则
    // 若对齐 Maven Central 已发布的 1.2.0 家族 BOM：
    // implementation(platform("io.github.jichuo1.meguviz:meguviz-bom:1.2.0"))
    // implementation("io.github.jichuo1.meguviz:meguviz-drawable-android")
}
```

一个带圆角与描边的 View 背景（与 `AndroidQuickStartSample.applyBackground` 一致）：

```java
DrawingRecipe card = DrawingRecipe.of(ShapeSpec.roundRect(Length.dp(16)), FillSpec.solid(0xFFFFFFFF))
        .withStroke(new StrokeSpec(Length.dp(1), 0x1F000000));
view.setBackground(RecipeDrawable.forView(view, card));
```

- 在 `1.2.3` 中，带描边配方推荐使用单次分配的 3 参工厂 `DrawingRecipe.of(shape, fill, stroke)`（避免 `of(...).withStroke(...)` 的中间对象），四角不同圆角可直接写 4 参 `ShapeSpec.roundRect(tl, tr, br, bl)`（四角相等时自动收敛至 uniform 快路径），并优先将不变配方提为 `static final` 常量跨页面复用。
- `RecipeDrawable.forView(view, recipe)` 等价于 `new RecipeDrawable(recipe, view.getResources().getDisplayMetrics().density)`：仅在调用时读取一次 View 自身资源密度，不安装监听器也不缓存实例；配置或折叠屏密度变化后需新建实例（Compose 的 `rememberRecipePainter` 与 MeguvizUI 的 `bindRecipeBackground` / `bindRecipeForeground` 会自动感知密度变更）。
- `DrawingRecipe.of` 复用私有默认 `LayoutMetrics` 常量，只分配返回的 recipe 对象；直接调用四参构造器配合公开 `LayoutMetrics.unspecified()` 会额外分配一个 `LayoutMetrics`（宿主 JVM 分配探针实测 `32 B` vs `96 B`，见 [PERFORMANCE_GUIDE.md](PERFORMANCE_GUIDE.md)）。

## 配方（Recipe）规则

- `DrawingRecipe` 不可变、按值判等且惰性缓存 `hashCode`，可在线程间及多个 `Drawable` 间共享；**`RecipeDrawable` 不可共享**，每个宿主 View 独占一个实例。
- uniform 圆角（`ShapeSpec.roundRect(Length)`、4 参等值圆角或 8 个相等分量）在 `RecipeDrawable` 中走零 `float[8]`、零 `Path` 快路径；无描边时不分配 `strokePaint`。
- 状态色按规则列表顺序首个匹配（不做 AOSP `StateListDrawable` 的二次通配匹配），未命中时使用 `fallbackColor`（与 `QuickStartSample.button` 一致）：

```java
StateColorList colors = new StateColorList(
        Arrays.asList(new StateSpec(PRESSED), new StateSpec()),   // first match wins
        new int[] {0xFF1E4FD8, 0xFF3366FF});
return DrawingRecipe.of(ShapeSpec.roundRect(Length.dp(12)), FillSpec.statefulSolid(colors, 0xFF3366FF))
        .withStroke(new StrokeSpec(Length.dp(1), 0x33000000));
```

- 线性渐变：`FillSpec.linearGradient(startX, startY, endX, endY, colors, stops)`，端点与停靠点采用相对边界的 `[0, 1]` 坐标（2..64 个停靠点）。
- 尺寸单位：`Length.px`、`Length.dp` 或 `Length.boundsFraction(value, axis)`；`dp` 在构造 `RecipeDrawable` 时按当前密度换算。

## 水波纹与轮廓、保留 Padding（`[1.2.3]`）

- **水波纹 + `clipToOutline` / `elevation` 阴影**：`RecipeDrawable.getOutline()` 为维持 `1.0.0` 视觉契约故意返回空轮廓（alpha `0`）；需要按形状裁剪或投射平台阴影并叠加标准水波纹时，直接用 `RecipeRipples` 而非手写匿名 `RippleDrawable` 子类（内置 32 槽无锁 mask 配方缓存；非对称圆角在 API 30+ 经 `Outline.setPath` 提供轮廓裁剪，API 21–29 回退空轮廓且 mask 仍按异形裁剪；全透明 `STATEFUL_SOLID` 轮廓 alpha 自动归 `0f` 不错投阴影）：
  ```java
  // 带内容层 + 精确水波纹 mask + 凸形/API 30+ 非对称 Outline：
  view.setBackground(RecipeRipples.forView(view, card, 0x22000000));
  // 仅罩层（轮廓 alpha=0，仅裁剪不投阴影）：
  view.setForeground(RecipeRipples.maskOnlyForView(view, ShapeSpec.roundRect(Length.dp(12)), 0x1F000000));
  ```
- **保留 View 原有 Padding（RTL 安全）**：一次性安装背景调用 `ViewSlots.setBackgroundPreservingPadding(view, drawable)`（自动保持 `isPaddingRelative()` 绝对/相对家族，避免手写 `setPadding` 破坏 RTL `paddingStart/End`）；需要同时检测宿主覆写与自动清理时使用 `BindingScope` + `ViewSlots.background(view)`（`1.2.3` 单参默认采用 `PaddingPolicy.PRESERVE_HOST`）。

## 共享缓存：`FlightCache` 与内存策略

相同键在同一时间只由工作线程生产一次，并在所有者线程交付结果；条目数、总权重与并行飞行数均受上限约束，绘制路径仅调用无锁 `0 B` 的 `peek` 只读查询（与 `AndroidQuickStartSample.tileCache` 一致）：

```java
// [1.2.3] 按屏幕像素与设备内存类计算建议字节预算，BitmapWeigher 在 API 34+ 自动累加 Ultra HDR Gainmap
long budgetBytes = DrawableMemoryPolicies.recommendedCacheWeightBytes(context);
FlightCache<String, Bitmap> cache = FlightCache.<String, Bitmap>builder(workers, new MainThreadPoster())
        .weigher(BitmapWeigher.INSTANCE)
        .maxWeight(budgetBytes)
        .maxEntries(64)
        .maxFlights(8)
        .build();
// [1.2.3] 一行绑定 ComponentCallbacks2，按压力等级协同裁剪 cache 与 StateMatcherCache.shared()
AutoCloseable trimBinding = DrawableMemoryPolicies.bindTrimCallbacks(context, cache);
```

- `request` 返回 `READY` 时走无锁 `0 B` 快路径且**不会回调 `onReady`**，必须当场读取 `ticket.value()`；`STARTED` 或 `JOINED` 会在所有者线程回调一次（除非取消、代次过期或缓存关闭）。
- 收到系统 `onTrimMemory` 时，在 `[1.2.3]` 可直接通过 `DrawableMemoryPolicies.bindTrimCallbacks(context, cache)` 自动联动裁剪，或手动调用 `trimToWeight(targetBytes)` / `clear()` 原地裁剪，保留在途工作而不关闭缓存。完整语义见 [FLIGHT_CACHE.md](FLIGHT_CACHE.md)。

## 常见误区与推荐写法

| 场景 | 不推荐写法 | 推荐写法 |
| --- | --- | --- |
| 带描边与四角配方 | `new DrawingRecipe(s, f, st, LayoutMetrics.unspecified())`、8 参拼圆形四角或每次现建 | `static final` 复用 + `DrawingRecipe.of(s, f, st)` & `ShapeSpec.roundRect(tl, tr, br, bl)` `[1.2.3]` |
| 保 Padding 切背景 | 手读 `paddingLeft/Right` 后 `setPadding(...)`（破坏 RTL） | `ViewSlots.setBackgroundPreservingPadding(view, bg)` 或 `ViewSlots.background(view)` `[1.2.3]` |
| 水波纹 + 轮廓阴影 | 匿名 `RippleDrawable` 覆写 `getOutline` | `RecipeRipples.forView(...)` / `maskOnlyForView(...)` `[1.2.3]` |
| 缓存配额与低内存清理 | 手拍固定缓存字节上限、加锁 `close()` 重建 `FlightCache` | `DrawableMemoryPolicies.recommendedCacheWeightBytes(context)` + `bindTrimCallbacks(context, cache)` `[1.2.3]` |
| 关联 View 与绑定 | 把 `Drawable` / `SlotBinding` / 桥句柄存进 `WeakHashMap<View, ...>` | 会形成反向强引用环导致内存泄漏；应交由 `BindingScope` / `UiSession` / `LifecycleScope` 托管 |

## `1.0.0` 至 `1.2.0` / `1.2.3` 便捷 API 迁移

| 旧写法（`1.0.0`） | 新写法 | 起始版本 | 说明 |
| --- | --- | --- | --- |
| `new DrawingRecipe(shape, fill, null, LayoutMetrics.unspecified())` | `DrawingRecipe.of(shape, fill)` | `1.2.0` | 单次分配 `32 B`，按 `equals` 相等 |
| `new DrawingRecipe(shape, fill, stroke, LayoutMetrics.unspecified())` | `DrawingRecipe.of(shape, fill, stroke)` | `1.2.3` | 单次分配，免中间 recipe |
| `ShapeSpec.roundRect(tl, tl, tr, tr, br, br, bl, bl)` | `ShapeSpec.roundRect(tl, tr, br, bl)` | `1.2.3` | 四角相等时自动收敛至 uniform 快路径 |
| `new DrawingRecipe(r.shape(), r.fill(), stroke, r.metrics())` | `r.withStroke(stroke)` | `1.2.0` | 同值短路返回 `this`，原 recipe 不变 |
| `new DrawingRecipe(r.shape(), r.fill(), r.stroke(), metrics)` | `r.withMetrics(metrics)` | `1.2.0` | 同值短路返回 `this`，原 recipe 不变 |
| `new RecipeDrawable(recipe, view.getResources().getDisplayMetrics().density)` | `RecipeDrawable.forView(view, recipe)` | `1.2.0` | 同一密度来源，逐像素一致 |
| `ViewSlots.background(view, ViewSlots.PaddingPolicy.PRESERVE_HOST)` | `ViewSlots.background(view)` | `1.2.3` | 单参默认保留宿主 padding 家族 |

四参 `DrawingRecipe` 构造器与两参 `RecipeDrawable` 构造器继续保留，不会弃用。

## 常见问题排查

| 现象 | 原因与处理 |
| --- | --- |
| 仅引入 Central `1.2.0` 时找不到 `RecipeRipples` / `of(s,f,st)` / `clear()` / `bindRecipeForeground` | 属 `[main/下版]` 新增 API，需源码/staging 构建或升级下一版本 |
| 构造 `RecipeDrawable` 抛 `optical insets are not supported` | 当前 Canvas 后端不支持非零光学内边距，请保留 `opticalInset*` 为 `0` |
| `setBounds` 抛 `stroke is too wide` 或 `collapse at Canvas float precision` | 描边宽度大于等于边界宽/高，或坐标在 float 精度下塌缩，需调整描边或尺寸 |
| 设置 tint 或 `setColorFilter` 后 `getConstantState()` 返回 `null` | 有意保守处理：任意外部滤镜与 tint 无法安全重建 |
| `FlightCache.request` 返回 `READY` 却未触发 `onReady` | 命中路径不走异步回调，须紧接 `request` 同步读取 `ticket.value()` |
| `RecipeDrawable` 配 `elevation` 无阴影或 `clipToOutline` 不生效 | `RecipeDrawable.getOutline` 为保 `1.0.0` 视觉契约有意返回空轮廓（alpha `0`）；需要凸形轮廓与裁剪时在 `[main/下版]` 使用 `RecipeRipples`，或由外层容器提供 `ViewOutlineProvider` |
| 单条结果权重大于 `maxWeight` | `1.2.0` 起超重值只直接交付而不入缓存、不触发 `CAPACITY` 淘汰、不计 `produced` 也不递增 `version()`，`peek` 仍为 `null`；需观察每次交付请使用 `Subscriber.onReady` |

## 延伸阅读

- 性能协议与 Round 2 静默测量记录：[PERFORMANCE_GUIDE.md](PERFORMANCE_GUIDE.md)
- 可选桥接模块（Compose、MeguvizAndroid、MeguvizUI、Lumen）：[BRIDGES.md](BRIDGES.md)
- 状态表预编译、64-bit bitmask 与共享缓存：[STATE_MATCHER_PREPARED.md](STATE_MATCHER_PREPARED.md)
- 工程状态与发布说明：[STATUS.md](STATUS.md) · [RELEASE.md](RELEASE.md)
