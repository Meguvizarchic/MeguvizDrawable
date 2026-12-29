---
name: meguviz-drawable
description: 在 Android 或纯 Java 工程中接入 MeguvizDrawable（Central 1.2.0 及 main/下版新增能力：DrawingRecipe、RecipeDrawable、RecipeRipples、rememberRecipePainter、FlightCache、BindingScope、ViewSlots、MeguvizBinding、UiSession.bindRecipeBackground/Foreground、LumenSurfaceBridge/LumenPrismBridge），或将 DrawableToolbox、手工 GradientDrawable/StateListDrawable、匿名 RippleDrawable 与无界位图缓存迁移为不可变绘制配方与作用域绑定。涉及窗口与 Fragment 生命周期调度时转交 MeguvizAndroid，涉及完整原生 View 树与布局 DSL 时转交 MeguvizUI，涉及玻璃 blur/折射材质与手势动效时转交 LumenCoacervationEngine。
---

# MeguvizDrawable 接入与迁移

面向需要以不可变配方统一绘制 Android View 背景/前景、Compose Painter、水波纹轮廓与共享结果缓存，或替代存量 `GradientDrawable` / `DrawableToolbox` / 匿名 `RippleDrawable` / 自建缓存的工程，按以下四个阶段完成评估、接入、迁移与验证。

## 第 1 阶段：盘点工程现状与发布双轨

1. **检查构建配置、工具链与双轨发布边界**
   - 读取 `settings.gradle(.kts)`、`build.gradle(.kts)`、`gradle/libs.versions.toml` 及模块 `AndroidManifest.xml`。
   - **双轨口径（严防消费方在 Central `1.2.0` 上误用 `main` 新增 API 导致编译失败）**：
     - **Maven Central 已发布基线（`1.2.0`）**：`meguviz-drawable-core` / `-android` / `-compose` / `-meguviz-android` / `-meguviz-ui` 均已上线 Central 并由 `io.github.jichuo1.meguviz:meguviz-bom:1.2.0` 管理；其中 Kotlin 桥接制品由 Kotlin `2.4.21`（元数据 `2.4.0`）编译，要求 Kotlin 消费方 `2.3+`。
     - **当前 `main`（下一发布版预备）**：Gradle `9.9.4`、AGP `9.5.3`、Kotlin `2.5.0`（元数据 `2.5.0`，源码构建 Kotlin 消费方须 `2.4+`，推荐 `2.5.0`）；**零 JitPack**，`:lumen` 桥直接解析 Maven Central `io.github.jichuo1:lumen-engine:1.6.6`；Java 字节码版本不变（`:core`/`:android` Java 8，其余四桥 Java 17）。本文标注 **`[main/下版]`** 的 API 尚未进入不可变的 Central `1.2.0` 制品，需源码/本地 staging 构建或升级至下一发布版本。
   - 核对各模块 SDK 基线（全部 Android 模块 `compileSdk 37+`）：
     - `meguviz-drawable-core`：纯 Java 8 JAR（零 Android、零第三方、零 `kotlin-stdlib`）。
     - `meguviz-drawable-android`：`minSdk 21`，纯 Java 8（不引入 `kotlin-stdlib`）。
     - `meguviz-drawable-compose`：`minSdk 23`，Java 17 + Kotlin（需匹配 Compose BOM `2026.09.00`）。
     - `meguviz-drawable-meguviz-android`（Java 17）与 `meguviz-drawable-meguviz-ui`（Java 17 + Kotlin）：`minSdk 27`。
     - `meguviz-drawable-lumen`：`minSdk 27`，Java 17，依赖 Maven Central `io.github.jichuo1:lumen-engine:1.6.6` 与本地 `:core` `BindingScope.claim`；**尚未发布至 Maven Central，仅支持源码或本地 staging 构建（`-Pmeguviz.profile=bridges`）**。
2. **检索存量绘制与缓存反模式**
   - 重点替换对象：XML `<shape>`/`<selector>`、手工 `GradientDrawable`/`StateListDrawable`、`DrawableToolbox`、为补齐 `clipToOutline`/阴影而手写的匿名 `RippleDrawable` 子类、手工保存 `getPaddingLeft/Right` 破坏 RTL 的背景切换、自建 `LruCache<Key, Bitmap>` 或加锁 `close()+重建` 缓存、以及把 `Drawable`/`Binding` 塞进 `WeakHashMap<View, ...>` 的内存泄漏环。
   - 核对关键差异：是否依赖 `elevation` 阴影或 `View.setClipToOutline(true)`（`RecipeDrawable.getOutline` 故意保持 1.0.0 空轮廓，需要轮廓时在 `[main/下版]` 使用 `RecipeRipples`）、是否依赖 AOSP `StateListDrawable` 二次通配兜底、以及是否需要保留 XML 预设 View padding（含 RTL 相对 padding）。
3. **输出评估摘要后再改代码**
   - 明确目标宿主类型（纯 View、Compose、MeguvizAndroid、MeguvizUI 或 Lumen），确定最小依赖集合与版本轨道。

## 第 2 阶段：按场景选择模块与接入依赖

启用 `google()` 与 `mavenCentral()`（**无需 JitPack**）：

| 接入场景 | 选用模块 | 最低 SDK 与说明 |
| --- | --- | --- |
| 纯 Java 配方模型、预编译 `StateMatcher`、`FlightCache`、`BindingScope` | `meguviz-drawable-core` | JVM 8+；纯 Java 零依赖 |
| Android View `RecipeDrawable`、`ViewSlots`、`MainThreadPoster`、`BitmapWeigher`、`RecipeRipples` `[main/下版]` | `meguviz-drawable-android` | `minSdk 21`；传递引入 `core`，零 `kotlin-stdlib` |
| Jetpack Compose `rememberRecipePainter` / `DrawableState` | `meguviz-drawable-compose` | `minSdk 23`；复用 `RecipeDrawable`，无第二套渲染器 |
| 对接 `MeguvizAndroid` 生命周期、资源权威与 `BoundedMailbox` | `meguviz-drawable-meguviz-android` | `minSdk 27`；须已接入 `meguviz-android-runtime:1.2.0` |
| 对接 `MeguvizUI` 属性绑定（`bindRecipeBackground` / `bindRecipeForeground` `[main/下版]`） | `meguviz-drawable-meguviz-ui` | `minSdk 27`；须已接入 `meguviz-ui-core:1.2.0` |
| 以 `BindingScope.claim` 托管 Lumen 1.6.6 玻璃/棱镜背景 | `meguviz-drawable-lumen`（源码构建） | `minSdk 27`；`-Pmeguviz.profile=bridges`，解析 Central `lumen-engine:1.6.6` |

```kotlin
dependencies {
    implementation(platform("io.github.jichuo1.meguviz:meguviz-bom:1.2.0"))
    implementation("io.github.jichuo1.meguviz:meguviz-drawable-android")
    // 按需追加桥接模块（禁止引入未使用的桥）：
    // implementation("io.github.jichuo1.meguviz:meguviz-drawable-compose")
    // implementation("io.github.jichuo1.meguviz:meguviz-drawable-meguviz-android")
    // implementation("io.github.jichuo1.meguviz:meguviz-drawable-meguviz-ui")
}
```

**跨仓边界与转交原则**：纯 View 项目禁止误引 `-compose`、`-meguviz-android` 或 `-meguviz-ui`；窗口/Fragment/Dialog 生命周期、Insets 与邮箱调度转交 `$meguviz-android`；原生 View 树与布局 DSL 转交 `$meguviz-ui`；玻璃模糊/折射/云母/棱镜渲染与弹性动效转交 `$lumen-coacervation-engine`。

## 第 3 阶段：快路径速查、反模式对照与核心铁律

### 1. 9 组高频场景：常见笨拙反模式 vs 推荐快路径

| 场景 | 笨拙/旧写法（反模式） | 推荐快路径写法 | 关键收益与避坑 |
| --- | --- | --- | --- |
| 带描边配方 | `new DrawingRecipe(s, f, st, LayoutMetrics.unspecified())` 或每次绑定重造 | 配方提为 `static final`；`DrawingRecipe.of(s, f, st)` `[main/下版]`（1.2.0 用 `of(s, f).withStroke(st)`） | 3 参 `of` 单次分配（无多余 `LayoutMetrics`/中间 `DrawingRecipe`）；按值共享且缓存 `hashCode` |
| 常规圆角背景 | 每处 `new GradientDrawable()`，或多个 View 共用同一 `RecipeDrawable` | `RecipeDrawable.forView(view, SHARED_RECIPE)` | uniform 圆角零 `float[8]` 零 `Path`，无描边不建 `strokePaint`；每 View 独占防状态互串 |
| 保 Padding 切背景 | 手读 `paddingLeft/Right` 再 `setPadding(...)`（破坏 RTL `paddingStart/End`） | 单次用 `ViewSlots.setBackgroundPreservingPadding(view, bg)` `[main/下版]`；托管用 `ViewSlots.background(view, PRESERVE_HOST)` | 自动保持 `isPaddingRelative()` 家族，未变时跳过恢复 |
| 水波纹 + `Outline` | 匿名继承 `RippleDrawable` 覆写 `getOutline`，或指望 `RecipeDrawable` 吐轮廓 | `RecipeRipples.forView(view, recipe, rippleColor)`；仅罩层用 `maskOnlyForView(...)` `[main/下版]` | 凸形自动生成 `Outline` + 精确异形 mask，不破坏 `RecipeDrawable.getOutline()` 1.0.0 契约 |
| MeguvizUI 背景+前景 | 手写 `if (SDK_INT >= 23) view.foreground = ...` 且漏清/漏追密度 | `uiSession.bindRecipeBackground(ref)` + `uiSession.bindRecipeForeground(ref)` `[main/下版]` | 同 View `"background"`/`"foreground"` 零冲突、自动追 `(densityDpi, density)`、API < 23 自动 no-op |
| MeguvizAndroid 周期绑定 | 每次刷新重建 `MeguvizBinding`，或裸 `Handler.post` 写 View | 纯主线程两参 `MeguvizBinding.create(scope.lifecycle(), scope.resources().state())`；后台回主线程五参复用同一实例 `begin`/`post` | 复用同纪元共享 `BindingLease` 与双槽无锁 `PostedWork` 池（`main`：`begin` 64 B） |
| 共享光栅 `FlightCache` | 绘制线程同步渲染；忘判 `Status.READY`；低内存加锁 `close()` + 重建缓存 | 绘制线程仅调 `peek(key)`；`request` 后立刻同步判 `READY`；`onTrimMemory` 调 `trimToWeight(cap)`/`clear()` `[main/下版]` | `peek`/命中/拒收无锁 **0 B**、`join` **40 B**；裁剪保留在途飞行且不关闭缓存 |
| 高频状态匹配 | 热循环调用 `StateMatcher.matchIndex(rules, state)` 或每帧查共享 `HashMap` | `RecipeDrawable` 内自动惰性走 `StateMatcherCache.shared()`；独立逻辑持有 `StateMatcher.prepare(rules)` | 3 层分发 `O(state.length)` + `K<=64` 64-bit bitmask 求值器（宽规则免退化慢扫描） |
| Lumen 1.6.6 背景互斥 | 裸调 `session.bind()` 与 `SlotBinding` 互踩背景，或忘记释放 `LumenPrismGlass` | 液态/磨砂用 `LumenSurfaceBridge.bindSource(view, opts, src, enh)` `[main/下版]`；棱镜用 `LumenPrismBridge.attach(scope)` / 静态 `bind(...)` `[main/下版]` | 通过 `BindingScope.claim("background")` 防双写，幂等跳更新，宿主覆写报 `LOST`，共享会话必传 `ownsSession=false` |

### 2. 生命周期、所有权与防泄漏铁律

1. **【头号红线】严禁 `WeakHashMap<View, Drawable/Binding>`**：`RecipeDrawable`、`SlotBinding`、`LumenSurfaceBridge.Registration`、`LumenPrismBridge.Registration` 等均直接或经 `Callback`/`Session` 间接强引用 `View`。以 `View` 为弱键、绑定或 Drawable 为值存入 `WeakHashMap` 会形成**永久强引用泄漏环**！所有权必须挂入 `BindingScope` / `UiSession` / `LifecycleScope`，或仅将值包在 `WeakReference` 中。
2. **所有权与线程隔离**：`DrawingRecipe` / `ShapeSpec` / `FillSpec` / `StateColorList` / `RequestStamp` 不可变可跨线程共享；`RecipeDrawable`、`RecipePainter`、`BindingScope`、`SlotBinding`、`MeguvizBinding`（除 `post`）、`LumenSurfaceBridge` 与 `LumenPrismBridge` 均严格限主/owner 线程且不可跨 View 共享。
3. **密度与折叠屏动态 DPI**：`RecipeDrawable.forView` 与 `RecipeRipples.forView` 仅在创建时读取一次 View 资源密度，配置/折叠屏密度切换后须重建；Compose 的 `rememberRecipePainter` 与 MeguvizUI 的 `bindRecipeBackground` / `bindRecipeForeground` 会自动感知密度变更并重建。
4. **渲染与状态语义**：`LayoutMetrics.opticalInset*` 必须全为 `0`；居中描边总宽须小于边界宽/高；`StateColorList` 按声明顺序首匹配（无 AOSP 二次通配），无匹配回退 `fallbackColor`；`FlightCache` 命中 `READY` **不会回调 `onReady`** 且超重值（`> maxWeight`）仅直接交付不入缓存；组件离场时务必在主线程调 `ticket.cancel()`（并释放终态 `Ticket` 引用）与 `scope.close()`。

> **按需深入阅读**：完整模块坐标、Central `1.2.0` 与 `[main/下版]` 全量 API 签名见 [API 与模块速查](references/api-and-modules.md)；9 组旧库替换前后对照、配置变更重建与排障表见 [迁移对照与排障](references/migration-patterns.md)。

## 第 4 阶段：验证与交付清单

1. **消费方工程验证**
   - 依赖检查：`./gradlew :app:dependencies --configuration debugRuntimeClasspath`，确认纯 Java View 场景未意外引入 `kotlin-stdlib`，且若仅依赖 Central `1.2.0` 未误调 `[main/下版]` 符号。
   - 构建与回归：`./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleRelease`。
   - 行为核对：按压/选中状态切换色正确、RTL 相对 padding 未被覆盖、密度切换后圆角/描边比例正确、`RecipeRipples` 轮廓裁剪正常、`SlotBinding.isOwned()` 感知宿主覆盖、`FlightCache` 命中 `READY` 同步生效且 `onTrimMemory` 走 `trimToWeight`/`clear`。
2. **MeguvizDrawable 仓库源码自检（维护本库时执行，JDK 17）**
   - 纯 Java 核心合同：`./gradlew --no-daemon check :core:contractStress`
   - Android 模块：`./gradlew --no-daemon -Pmeguviz.profile=android check :android:assembleDebugAndroidTest`
   - 全桥接与发布的 ABI/许可门禁：`./gradlew --no-daemon -Pmeguviz.profile=bridges check publishCandidatePublicationToStagingRepository`，并运行 `bash benchmark/run-probes.sh --compile-only`、`python3 tools/check_abi_superset.py` 与 `python3 tools/verify_candidate_licenses.py`。
3. **交付与回退**：确认无遗留 `WeakHashMap<View, Binding>`、未取消的 `FlightCache.Ticket` 或未关闭的 `BindingScope` / `RecipePainter` / `Lumen*Bridge`，附带改动清单、验证命令及按控件可逆回退路径。
