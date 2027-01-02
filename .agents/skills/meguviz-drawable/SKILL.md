---
name: meguviz-drawable
description: 在 Android 或纯 Java 工程中接入 MeguvizDrawable（1.2.3 / Central 1.2.0 基线：DrawingRecipe、RecipeDrawable、RecipeRipples、rememberRecipePainter、FlightCache、BindingScope、ViewSlots、MeguvizBinding、UiSession.bindRecipeBackground/Foreground、LumenSurfaceBridge/LumenPrismBridge），或将 DrawableToolbox、手工 GradientDrawable/StateListDrawable、匿名 RippleDrawable 与无界位图缓存迁移为不可变绘制配方与作用域绑定。涉及窗口与 Fragment 生命周期调度时转交 MeguvizAndroid，涉及完整原生 View 树与布局 DSL 时转交 MeguvizUI，涉及玻璃 blur/折射材质与手势动效时转交 LumenCoacervationEngine。
---

# MeguvizDrawable 接入与迁移

面向需要以不可变配方统一绘制 Android View 背景/前景、Compose Painter、水波纹轮廓与共享结果缓存，或替代存量 `GradientDrawable` / `DrawableToolbox` / 匿名 `RippleDrawable` / 自建缓存的工程，按以下四个阶段完成评估、接入、迁移与验证。

## 第 1 阶段：盘点工程现状与版本差异

1. **检查构建配置、工具链与版本差异**
   - 读取 `settings.gradle(.kts)`、`build.gradle(.kts)`、`gradle/libs.versions.toml` 及模块 `AndroidManifest.xml`。
   - **版本说明（避免在历史 Central `1.2.0` 上误用 `1.2.3` 新增 API）**：
     - **当前仓库版本（`1.2.3` / `main`）**：6 个模块版本均已提升至 **`1.2.3`**，采用 Gradle `9.9.4`、AGP `9.5.3`、Kotlin `2.5.0`（元数据 `2.5.0`，Kotlin 消费方须 `2.4+`，推荐 `2.5.0`）；**零 JitPack**，`:lumen` 桥直接解析 Maven Central `io.github.jichuo1:lumen-engine:1.6.6`；Java 字节码版本不变（`:core`/`:android` Java 8，其余四桥 Java 17）；`:core` 内嵌 `META-INF/proguard/meguviz-drawable-core.pro`，`:android` 与 `:meguviz-android` 内嵌 `consumer-rules.pro` 提供 R8 开箱保护。本文标注 **`[1.2.3]`** / **`[main/下版]`** 的 API 均包含在 `1.2.3` 中。
     - **历史 Maven Central 已发布基线（`1.2.0`）**：`meguviz-drawable-core` / `-android` / `-compose` / `-meguviz-android` / `-meguviz-ui` 均已上线 Central 并由 `io.github.jichuo1.meguviz:meguviz-bom:1.2.0` 管理；其中 Kotlin 桥接制品由 Kotlin `2.4.21`（元数据 `2.4.0`）编译，要求 Kotlin 消费方 `2.3+`；在 `1.2.3` 上线 Maven Central 前，Central 解析仍为 `1.2.0` 且不含 `[1.2.3]` 新增 API。
   - 核对各模块 SDK 基线（全部 Android 模块 `compileSdk 37+`）：
     - `meguviz-drawable-core`：纯 Java 8 JAR（零 Android、零第三方、零 `kotlin-stdlib`，内嵌 `META-INF/proguard/meguviz-drawable-core.pro`）。
     - `meguviz-drawable-android`：`minSdk 21`，纯 Java 8（不引入 `kotlin-stdlib`，内嵌 `consumer-rules.pro`）。
     - `meguviz-drawable-compose`：`minSdk 23`，Java 17 + Kotlin（需匹配 Compose BOM `2026.09.00`）。
     - `meguviz-drawable-meguviz-android`（Java 17，内嵌 `consumer-rules.pro`）与 `meguviz-drawable-meguviz-ui`（Java 17 + Kotlin）：`minSdk 27`。
     - `meguviz-drawable-lumen`：`minSdk 27`，Java 17，依赖本地 `:core` `BindingScope.claim` 与 Maven Central `io.github.jichuo1:lumen-engine:1.6.6`；已纳入 `1.2.3` 全 6 模块 `centralBundle`，尚未正式上线 Central，源码构建传 `-Pmeguviz.profile=bridges`。
2. **检索存量绘制与缓存问题**
   - 重点替换对象：XML `<shape>`/`<selector>`、手工 `GradientDrawable`/`StateListDrawable`、`DrawableToolbox`、为补齐 `clipToOutline`/阴影而手写的匿名 `RippleDrawable` 子类、手工保存 `getPaddingLeft/Right` 破坏 RTL 的背景切换、手拍固定位图缓存大小或加锁 `close()+重建` 缓存、以及把 `Drawable`/`Binding` 塞进 `WeakHashMap<View, ...>` 的内存泄漏环。
   - 核对关键差异：是否依赖 `elevation` 阴影或 `View.setClipToOutline(true)`（`RecipeDrawable.getOutline` 故意保持 1.0.0 空轮廓，需要轮廓时在 `1.2.3` 使用 `RecipeRipples`，API 30+ 亦支持非对称圆角 `Outline.setPath`）、是否依赖 AOSP `StateListDrawable` 二次通配回退、以及是否需要保留 XML 预设 View padding（含 RTL 相对 padding）。
3. **输出评估摘要后再改代码**
   - 明确目标宿主类型（纯 View、Compose、MeguvizAndroid、MeguvizUI 或 Lumen），确定最小依赖集合与版本。

## 第 2 阶段：按场景选择模块与接入依赖

启用 `google()` 与 `mavenCentral()`（**无需 JitPack**）：

| 接入场景 | 选用模块 | 最低 SDK 与说明 |
| --- | --- | --- |
| 纯 Java 配方模型（`ShapeSpec.roundRect` 4 参 `[1.2.3]`）、预编译 `StateMatcher` / 0 分配命中探测 `StateMatcherCache`、`FlightCache`、`BindingScope` | `meguviz-drawable-core` | JVM 8+；纯 Java 零依赖；含 `META-INF/proguard/meguviz-drawable-core.pro` |
| Android View `RecipeDrawable`（17–64 IDs 共享 bitmask 晋升 `[1.2.3]`）、`ViewSlots`（1 参 `background` `[1.2.3]`）、`MainThreadPoster`、`BitmapWeigher`（API 34+ Gainmap `[1.2.3]`）、`DrawableMemoryPolicies` `[1.2.3]`、`RecipeRipples` `[1.2.3]` | `meguviz-drawable-android` | `minSdk 21`；传递引入 `core`，零 `kotlin-stdlib`；含 `consumer-rules.pro` |
| Jetpack Compose `rememberRecipePainter` / `DrawableState`（`copy` 与静态表 `[1.2.3]`） | `meguviz-drawable-compose` | `minSdk 23`；复用 `RecipeDrawable`，无第二套渲染器 |
| 对接 `MeguvizAndroid` 生命周期、资源状态与 `BoundedMailbox`（3 参 `MeguvizBinding.create` `[1.2.3]`） | `meguviz-drawable-meguviz-android` | `minSdk 27`；须已接入 `meguviz-android-runtime:1.2.0`；含 `consumer-rules.pro` |
| 对接 `MeguvizUI` 属性绑定（`bindRecipeBackground` / `bindRecipeForeground` `[1.2.3]`，提交期 `opticalInsets` 校验） | `meguviz-drawable-meguviz-ui` | `minSdk 27`；须已接入 `meguviz-ui-core:1.2.0` |
| 以 `BindingScope.claim` 托管 Lumen 1.6.6 玻璃/棱镜背景 | `meguviz-drawable-lumen`（源码/6 模块 bundle） | `minSdk 27`；`-Pmeguviz.profile=bridges`，解析 Central `lumen-engine:1.6.6` |

```kotlin
dependencies {
    implementation(platform("io.github.jichuo1.meguviz:meguviz-bom:1.2.0"))
    implementation("io.github.jichuo1.meguviz:meguviz-drawable-android")
    // 按需追加桥接模块（不要引入未使用的桥）：
    // implementation("io.github.jichuo1.meguviz:meguviz-drawable-compose")
    // implementation("io.github.jichuo1.meguviz:meguviz-drawable-meguviz-android")
    // implementation("io.github.jichuo1.meguviz:meguviz-drawable-meguviz-ui")
}
```

**跨仓边界与转交原则**：纯 View 项目不要误引 `-compose`、`-meguviz-android` 或 `-meguviz-ui`；窗口/Fragment/Dialog 生命周期、Insets 与邮箱调度转交 `$meguviz-android`；原生 View 树与布局 DSL 转交 `$meguviz-ui`；玻璃模糊/折射/云母/棱镜渲染与弹性动效转交 `$lumen-coacervation-engine`。

## 第 3 阶段：推荐用法与注意事项

### 1. 常见误区与推荐写法

| 场景 | 不推荐写法 | 推荐写法 | 说明 |
| --- | --- | --- | --- |
| 带描边与四角配方 | `new DrawingRecipe(s, f, st, LayoutMetrics.unspecified())`、8 参拼四角或每次绑定重造 | 配方提为 `static final`；`DrawingRecipe.of(s, f, st)` 与 `ShapeSpec.roundRect(tl, tr, br, bl)` `[1.2.3]`（1.2.0 用 `of(s, f).withStroke(st)`） | 3 参 `of` 单次分配；4 参 `roundRect` 等值自动收敛至 uniform 快路径；按值共享且缓存 `hashCode` |
| 常规圆角背景 | 每处 `new GradientDrawable()`，或多个 View 共用同一 `RecipeDrawable` | `RecipeDrawable.forView(view, SHARED_RECIPE)` | uniform 圆角零 `float[8]` 零 `Path`，无描边不建 `strokePaint`；每 View 独占防状态互串 |
| 保 Padding 切背景 | 手读 `paddingLeft/Right` 再 `setPadding(...)`（破坏 RTL `paddingStart/End`） | 单次用 `ViewSlots.setBackgroundPreservingPadding(view, bg)` `[1.2.3]`；托管用 `ViewSlots.background(view)` `[1.2.3]`（默认 `PRESERVE_HOST`） | 自动保持 `isPaddingRelative()` 家族，未变时跳过恢复 |
| 水波纹 + `Outline` | 匿名继承 `RippleDrawable` 覆写 `getOutline`，或指望 `RecipeDrawable` 返回轮廓 | `RecipeRipples.forView(view, recipe, rippleColor)`；仅罩层用 `maskOnlyForView(...)` `[1.2.3]` | 32 槽无锁 mask 缓存；凸形自动生成 `Outline`，API 30+ 非对称圆角走 `Outline.setPath`，全透明 `STATEFUL_SOLID` 轮廓 alpha 自动归 `0f` |
| MeguvizUI 背景+前景 | 手写 `if (SDK_INT >= 23) view.foreground = ...` 且漏清/漏追密度 | `uiSession.bindRecipeBackground(ref)` + `uiSession.bindRecipeForeground(ref)` `[1.2.3]` | 同 View `"background"`/`"foreground"` 无冲突、自动追 `(densityDpi, density)`、`submit()` 同步校验 `opticalInsets` 全为 `0` |
| MeguvizAndroid 周期绑定 | 每次刷新重建 `MeguvizBinding`，或裸 `Handler.post` 写 View | 纯主线程 2 参 `create(lifecycle, resources)`；带邮箱无自定义注册表用 3 参 `create(lifecycle, resources, mailbox)` `[1.2.3]`；复用同一实例 `begin`/`post` | 同代次共享 `BindingLease` + 双槽无锁 `PostedWork` 池（`1.2.3`：`begin` 64 B），内置 `consumer-rules.pro` |
| 共享光栅 `FlightCache` | 绘制线程同步渲染；手拍固定字节上限；忘判 `Status.READY`；低内存加锁 `close()` + 重建缓存 | 绘制线程仅调 `peek(key)`；`request` 后同步判 `READY`；用 `DrawableMemoryPolicies.recommendedCacheWeightBytes(ctx)` + `BitmapWeigher.INSTANCE`（API 34+ Gainmap）+ `bindTrimCallbacks(ctx, cache)` `[1.2.3]` | `peek`/命中/拒收无锁 **0 B**、`join` **40 B**；全终态 `Ticket.owner` 解钉；致命 `Error` 向上传播；`ComponentCallbacks2` 联动裁剪 `FlightCache` 与 `StateMatcherCache.shared()` |
| 高频状态匹配 | 热循环调用 `StateMatcher.matchIndex(rules, state)` 或每帧查共享 `HashMap` | `RecipeDrawable` 惰性走 0 分配命中探测的 `StateMatcherCache.shared()`，17–64 可达 ID 在第二次状态变更自动晋升 `ConstantState` 共享 bitmask 匹配器 `[1.2.3]`；独立逻辑持有 `StateMatcher.prepare(rules)` | 3 层分发 `O(state.length)` + `K<=64` 64-bit bitmask 求值器 |
| Compose 状态更新 | 手写构造新 `DrawableState` 或每帧调 `stateSet` | `state.copy(...)` `[1.2.3]`（无变化返回 `this`）；`RecipePainter` 内部零分配读取 128 项静态表 | 消除频繁交互态下的临时状态数组分配 |
| Lumen 1.6.6 背景互斥 | 裸调 `session.bind()` 与 `SlotBinding` 互踩背景，或忘记释放 `LumenPrismGlass` | 液态/磨砂用 `LumenSurfaceBridge.bindSource(view, opts, src, enh)` `[1.2.3]`；棱镜用 `LumenPrismBridge.attach(scope)` / 静态 `bind(...)` `[1.2.3]` | 通过 `BindingScope.claim("background")` 防双写，幂等跳更新，宿主覆写报 `LOST`，共享会话必传 `ownsSession=false` |

### 2. 生命周期、所有权与内存管理注意

1. **禁止使用 `WeakHashMap<View, Drawable/Binding>`**：`RecipeDrawable`、`SlotBinding`、`LumenSurfaceBridge.Registration`、`LumenPrismBridge.Registration` 等均直接或经 `Callback`/`Session` 间接强引用 `View`。以 `View` 为弱键、绑定或 Drawable 为值存入 `WeakHashMap` 会形成强引用环导致内存泄漏。所有权应挂入 `BindingScope` / `UiSession` / `LifecycleScope`，或将值包在 `WeakReference` 中。
2. **所有权与线程隔离**：`DrawingRecipe` / `ShapeSpec` / `FillSpec` / `StateColorList` / `RequestStamp` 不可变可跨线程共享；`RecipeDrawable`、`RecipePainter`、`BindingScope`、`SlotBinding`、`MeguvizBinding`（除 `post`）、`LumenSurfaceBridge` 与 `LumenPrismBridge` 均限主/owner 线程且不可跨 View 共享。
3. **密度与折叠屏动态 DPI**：`RecipeDrawable.forView` 与 `RecipeRipples.forView` 仅在创建时读取一次 View 资源密度，配置/折叠屏密度切换后须重建；Compose 的 `rememberRecipePainter` 与 MeguvizUI 的 `bindRecipeBackground` / `bindRecipeForeground` 会自动感知密度变更并重建。
4. **渲染与状态语义**：`LayoutMetrics.opticalInset*` 必须全为 `0`（`:meguviz-ui` 的 `submit()` 会同步校验并前置抛 `IllegalArgumentException`）；居中描边总宽须小于边界宽/高；`StateColorList` 按声明顺序首匹配（无 AOSP 二次通配），无匹配回退 `fallbackColor`；`FlightCache` 命中 `READY` **不会回调 `onReady`** 且超重值（`> maxWeight`）仅直接交付不入缓存；`1.2.3` 所有终态票据已将 `Ticket.owner` 置 `null` 解钉共享缓存，但组件离场时仍应在主线程调 `ticket.cancel()`、`trimBinding.close()` 与 `scope.close()`。

> **按需深入阅读**：完整模块坐标、Central `1.2.0` 与 `[1.2.3]` 全量 API 签名见 [API 与模块速查](references/api-and-modules.md)；存量写法替换前后对照、配置变更重建与排障表见 [迁移对照与排障](references/migration-patterns.md)。

## 第 4 阶段：验证与交付清单

1. **消费方工程验证**
   - 依赖检查：`./gradlew :app:dependencies --configuration debugRuntimeClasspath`，确认纯 Java View 场景未意外引入 `kotlin-stdlib`，且若仅依赖 Central `1.2.0` 未误调 `[1.2.3]` 符号。
   - 构建与回归：`./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleRelease`（`:core` / `:android` / `:meguviz-android` 在 `1.2.3` 均内嵌 R8 消费者规则，开箱可用）。
   - 行为核对：按压/选中状态切换色正确、RTL 相对 padding 未被覆盖、密度切换后圆角/描边比例正确、`RecipeRipples` 轮廓裁剪（含 API 30+ 非对称圆角与透明状态色）正常、`SlotBinding.isOwned()` 感知宿主覆盖、`FlightCache` 命中 `READY` 同步生效且 `DrawableMemoryPolicies.bindTrimCallbacks` 正常裁剪。
2. **MeguvizDrawable 仓库源码自检（维护本库时执行，JDK 17）**
   - 纯 Java 核心合同：`./gradlew --no-daemon check :core:contractStress`
   - Android 模块：`./gradlew --no-daemon -Pmeguviz.profile=android check :android:assembleDebugAndroidTest`
   - 全桥接与发布的 ABI/许可门禁：`./gradlew --no-daemon -Pmeguviz.profile=bridges check publishCandidatePublicationToStagingRepository`，并运行 `bash benchmark/run-probes.sh --compile-only`、`python3 tools/check_abi_superset.py` 与 `python3 tools/verify_candidate_licenses.py`；CI 向后兼容检查执行 `bash gradlew -Pmeguviz.profile=bridges -Pmeguviz.againstPublished=true :compose:check :meguviz-android:check :meguviz-ui:check`。
3. **交付与回退**：确认无遗留 `WeakHashMap<View, Binding>`、未取消的 `FlightCache.Ticket`、未解绑的 `DrawableMemoryPolicies` 句柄或未关闭的 `BindingScope` / `RecipePainter` / `Lumen*Bridge`，附带改动清单、验证命令及按控件可逆回退路径。
