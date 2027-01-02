# MeguvizDrawable 迁移对照、快路径与排障

本文档提供从旧绘制库、匿名 `RippleDrawable`、手写 padding/缓存方案迁移至 `MeguvizDrawable`（`1.2.3` 与历史 Central `1.2.0` 基线；标注 `[main/下版]` 的新能力包含于 `1.2.3`）的前后对照、线程与所有权注意、常见排障及回退方案。

## 1. 存量代码迁移与快路径范式

### 1.1 `DrawableToolbox` / 手工 `GradientDrawable` -> `DrawingRecipe` + `RecipeDrawable`

**反模式**：为每个 View 或每次刷新构造可变的 `DrawableBuilder` / `GradientDrawable`，或每次绑定现拼 `new DrawingRecipe(..., LayoutMetrics.unspecified())`（多分配一个 `LayoutMetrics`）。

**推荐快路径**：

```java
// 配方不可变且惰性缓存 hashCode，应提为 static final 常量跨界面/跨线程复用
// Central 1.2.0：
private static final DrawingRecipe CARD_120 = DrawingRecipe.of(
        ShapeSpec.roundRect(Length.dp(16)), FillSpec.solid(0xFFFFFFFF))
        .withStroke(new StrokeSpec(Length.dp(1), 0x1F000000));

// [main/下版] 单次分配 3 参工厂（零中间 DrawingRecipe），四角不同时用 4 参 ShapeSpec.roundRect(tl, tr, br, bl)：
private static final DrawingRecipe CARD_RECIPE = DrawingRecipe.of(
        ShapeSpec.roundRect(Length.dp(16)),
        FillSpec.solid(0xFFFFFFFF),
        new StrokeSpec(Length.dp(1), 0x1F000000));

// 每个 View 独占一个 RecipeDrawable（uniform 圆角零 float[8]、零 Path）
view.setBackground(RecipeDrawable.forView(view, CARD_RECIPE));
```

### 1.2 匿名 `RippleDrawable` 覆写 `getOutline` -> `RecipeRipples` `[main/下版]`

**反模式**：因为 `RecipeDrawable.getOutline` 故意返回空轮廓，业务代码在多处弹窗/列表项里手建两个 `RecipeDrawable`（内容 + 掩膜）再写匿名 `object : RippleDrawable(...) { override fun getOutline(...) }`。

**推荐快路径**：

```java
// 带内容层 + 32 槽无锁缓存精确水波纹 mask + 自动 Outline（支持 clipToOutline 与 elevation 阴影）：
view.setBackground(RecipeRipples.forView(view, CARD_RECIPE, 0x22000000));

// 仅需水波纹罩层（例如作为前景或容器已有独立背景；轮廓 alpha=0 仅裁剪不投阴影）：
view.setForeground(RecipeRipples.maskOnlyForView(
        view, ShapeSpec.roundRect(Length.dp(12)), 0x1F000000));
```

> 注：非对称圆角在 API 30+ 会经 `Outline.setPath` 提供裁剪轮廓（校验 `Outline.canClip()`），API 21–29 回退为空 `0f` 轮廓；在所有版本上水波纹 mask 均按精确异形裁剪。全透明的 `STATEFUL_SOLID` 配方轮廓 alpha 自动归 `0f`，避免透明按钮错投阴影。

### 1.3 保 Padding 切换背景（RTL 安全）-> `ViewSlots`

**反模式**：手写 `val l = view.paddingLeft; ... view.background = bg; view.setPadding(l, t, r, b)`——在 RTL 环境下会把 XML 的 `paddingStart`/`paddingEnd` 永久转成物理左右 padding 导致镜像错位。

**推荐快路径**：

```java
// 1) 一次性安装且无需所有权追踪 [main/下版]：
ViewSlots.setBackgroundPreservingPadding(view, RecipeDrawable.forView(view, CARD_RECIPE));

// 2) 需要防业务覆写检测与作用域自动清理（[main/下版] 单参默认 PRESERVE_HOST）：
BindingScope scope = new BindingScope(1L);
scope.bind(new BindingEnvironment(1L, 1L));
SlotBinding<Drawable> bgSlot = scope.slot("background", ViewSlots.background(view), null);
bgSlot.ensure(view.getBackground(), CARD_RECIPE, 1L, () -> RecipeDrawable.forView(view, CARD_RECIPE));
// 若业务中途覆盖了背景，后续 ensure 返回 NOT_OWNED 不会误覆写；需要收回时调 takeOver(...)
```

### 1.4 `StateListDrawable` -> `StateColorList` + `FillSpec.statefulSolid`

**反模式**：依赖 AOSP `StateListDrawable` 隐式二次通配回退，或在自定义热循环里反复调用 `StateMatcher.matchIndex(rules, state)`。

**推荐快路径**：按优先级明确规则，未命中进入显式 `fallbackColor`；`RecipeDrawable` 首次状态变化时自动经 0 分配命中探测的 `StateMatcherCache.shared()` 惰性获取查找表，17–64 可达 ID 在第二次状态变更自动晋升至 `ConstantState` 共享 bitmask 匹配器；纯 Java 独立调用方可持有 `StateMatcher.prepare(rules)`（`O(state.length)` 3 层快路径 + `K <= 64` 64-bit bitmask 求值器）：

```java
StateColorList colors = new StateColorList(
        Arrays.asList(
                new StateSpec(-android.R.attr.state_enabled), // 禁用态优先（负号表示非）
                new StateSpec(android.R.attr.state_pressed),  // 按下态
                new StateSpec()                               // 显式默认规则
        ),
        new int[] { 0xFF9AA0A6, 0xFF1E4FD8, 0xFF3366FF }
);
DrawingRecipe buttonRecipe = DrawingRecipe.of(
        ShapeSpec.roundRect(Length.dp(12)),
        FillSpec.statefulSolid(colors, 0xFF3366FF));
```

### 1.5 `LruCache<Key, Bitmap>` 与低内存清理 -> `FlightCache` + `DrawableMemoryPolicies`

**反模式**：
- 绘制线程未命中时同步渲染；
- 手拍固定缓存字节上限，或收到 `onTrimMemory` 时加锁把整个 `FlightCache` 替换成新实例并 `previous.close()`（白白取消所有在途工作）；
- 调用 `request(...)` 后忘记同步处理 `Status.READY`（导致命中时界面空白）。

**推荐快路径**：

```java
// [main/下版] 按窗口像素与设备内存类计算建议字节预算，BitmapWeigher 在 API 34+ 自动累加 Ultra HDR Gainmap
long budgetBytes = DrawableMemoryPolicies.recommendedCacheWeightBytes(context);
FlightCache<TileKey, Bitmap> tileCache = FlightCache.<TileKey, Bitmap>builder(workers, new MainThreadPoster())
        .weigher(BitmapWeigher.INSTANCE)
        .maxWeight(budgetBytes)
        .maxEntries(64)
        .maxFlights(8)
        .build();
// [main/下版] 一行绑定 ComponentCallbacks2，按压力等级协同裁剪 tileCache 与 StateMatcherCache.shared()
AutoCloseable trimBinding = DrawableMemoryPolicies.bindTrimCallbacks(context, tileCache);

// 1) 绘制路径：无锁 0 B 只读查表，不阻塞
Bitmap ready = tileCache.peek(key);
if (ready != null) {
    canvas.drawBitmap(ready, 0f, 0f, null);
    return;
}

// 2) 异步准备：必须同步判断 READY（命中路径无锁 0 B，且不会回调 onReady）
FlightCache.Ticket<Bitmap> ticket = tileCache.request(key, (k, cancel) -> renderTile(k, cancel),
        new FlightCache.Subscriber<Bitmap>() {
            @Override public boolean isCurrent() { return generation == activeGeneration; }
            @Override public void onReady(Bitmap value) { installAndInvalidate(value); }
            @Override public void onFailed(Throwable failure) { reportFailure(failure); }
        });
if (ticket.status() == FlightCache.Status.READY) {
    installAndInvalidate(ticket.value());
}

// 3) 如需手动裁剪 [main/下版]：原地按权重裁剪或清空，保留在途飞行且不关闭缓存
// tileCache.trimToWeight(budgetBytes / 2L);
// tileCache.clear();
// 4) 界面离场在主线程取消票据并解绑：ticket.cancel(); ticket = null; trimBinding.close();
```

### 1.6 接入 `MeguvizAndroid`、`MeguvizUI` 与 `Lumen 1.6.6`

- **`MeguvizAndroid` 宿主**：
  - 纯主线程：2 参 `MeguvizBinding.create(viewScope.lifecycle(), viewScope.resources().state())`；
  - 后台准备回主线程安装且无自定义 provider 注册表：`[1.2.3]` 直接用 3 参 `MeguvizBinding.create(lifecycle, resources, mailbox)`（有自定义注册表时用 5 参）；**复用同一 `MeguvizBinding` 实例反复 `begin(key)`/`post(...)`**，自动命中同代次共享 `BindingLease` 与双槽无锁 `PostedWork` 复用快路径（不要每次刷新重建 `MeguvizBinding`）。
- **`MeguvizUI` 宿主**：
  - 同一个 `ViewRef` 可同时绑定背景与前景且无冲突，两者均自动跟踪 `(densityDpi, density)` 浮点密度变更并在 `submit()` 时同步校验 `opticalInsets` 全为 `0`：
    ```kotlin
    val bg = uiSession.bindRecipeBackground(viewRef)      // Central 1.2.0；与 LumenUiBridge 共享 "background" 互斥
    val fg = uiSession.bindRecipeForeground(viewRef)      // [1.2.3] 委托 ViewSlots.foreground（minSdk=27 上 isSupported 恒为 true）
    bg.submit(cardRecipe)
    fg.submit(highlightBorderRecipe)
    ```
- **`Lumen` 1.6.6 宿主（`-Pmeguviz.profile=bridges`）**：
  - 液态/磨砂表面：`LumenSurfaceBridge(scope, session, ownsSession = false)` + `bindSource(view, options, contentSource, enhancements)` `[1.2.3]` + `reg.update(options, enhancements)`（共享会话**必须**传 `ownsSession = false`）；
  - 棱镜玻璃：`LumenPrismBridge.attach(scope, session, ownsSession = false)` 或静态一次性 `LumenPrismBridge.bind(scope, view, palette, options, session, source)` `[1.2.3]`。

### 1.7 Compose 迁移与折叠屏/动态 DPI 应对

```kotlin
val state = DrawableState.Default.copy(enabled = enabled, pressed = isPressed, focused = isFocused)
val painter = rememberRecipePainter(recipe = CARD_RECIPE, state = state, mirrorInRtl = true)
Box(modifier = Modifier.paint(painter, contentScale = ContentScale.FillBounds))
```

- **动态密度 / 折叠屏切换**：`rememberRecipePainter`、`UiSession.bindRecipeBackground` 与 `UiSession.bindRecipeForeground` 自动随 `density` / `densityDpi` 重建 `RecipeDrawable`；纯 View 宿主手用 `RecipeDrawable.forView` / `RecipeRipples.forView` 时，应在 `onConfigurationChanged` 或检测到 `view.resources.displayMetrics.density` 变化时重建实例。

## 2. 线程、所有权与内存管理注意

> **不要将 `Drawable` / `SlotBinding` / `Lumen*Bridge.Registration` 存入 `WeakHashMap<View, ...>`**
> `RecipeDrawable`（经 `Drawable.Callback`）、`SlotBinding`（经 `ViewSlots`）、`LumenSurfaceBridge.Registration` 与 `LumenPrismBridge.Registration` 均强引用目标 `View`。以 `View` 为弱键、上述对象为值会形成 `WeakHashMap.Entry → Value → View` 强引用环，导致整个 `Activity`/`View` 树无法 GC。请将生命周期交给 `BindingScope`/`UiSession`/`LifecycleScope` 托管，或将值包裹在 `WeakReference` 中。

| 对象 / 方法 | 线程限制 | 所有权与共享边界 |
| --- | --- | --- |
| `DrawingRecipe` / `ShapeSpec` / `FillSpec` / `StateColorList` / `RequestStamp` | 任意线程 | 完全不可变、按值比较，提为常量全局共享 |
| `RecipeDrawable` / `RecipeRipples` 返回值 / `OwnedDrawableWrapper` | 仅创建（owner）线程 | **不要在多个 View 间共用同一 Drawable 实例**；密度变化须新建 |
| `RecipePainter` | 仅 Compose UI 线程 | 一对一拥有 `RecipeDrawable`；组合遗忘自动 `close()`，手动构造须自行 `close()` |
| `BindingScope` / `SlotBinding` / `ViewSlots` / `Lumen*Bridge` | 仅创建（owner）线程（`LumenPrismBridge` 额外强制主 Looper） | `close()` 逆序释放并提升 Fatal `Error`，仅清除仍属自己的槽位 |
| `FlightCache.request` / `peek` / `computeNow` / `clear` / `trimToWeight` | 线程安全 | `Ticket.cancel()` 与 `Subscriber` 回调在 owner 线程；`1.2.3` 全部终态自动清 `Ticket.owner = null` 解钉共享缓存；勿在 `EvictionListener` 中直接 `recycle()` 在屏 Bitmap |

## 3. 高频错误与排障对照表

| 报错 / 现象 | 原因 | 处理方法 |
| --- | --- | --- |
| 依赖 Central `1.2.0` 编译找不到 `RecipeRipples` / `DrawableMemoryPolicies` / `bindRecipeForeground` / `clear()` / `of(s,f,st)` / `roundRect(4参)` | 这些 API 为 `1.2.3` 新增，Central `1.2.0` 不可变快照中尚不包含 | 切至源码/本地 staging 构建或升级下一发布版本；若锁定 `1.2.0` 请改用 2 参 `of().withStroke()`、`ViewSlots.background(view, policy)` 等 1.2.0 API |
| `IllegalArgumentException: optical insets are not supported by this backend` 或 `DrawingRecipe optical insets are not supported by RecipeDrawable` | `LayoutMetrics.opticalInset*` 非 `0`（`:meguviz-ui` 的 `submit()` 在 `1.2.3` 会提前同步抛出） | 将 `opticalInset*` 置 `0`，或使用 `DrawingRecipe.of(...)` |
| `IllegalArgumentException: stroke is too wide for these bounds` | 描边宽 `>=` 边界宽或高 | 缩小描边宽度或确保最小测量尺寸（Compose `RecipePainter` 在 `1.2.3` 已自动跳过绘制防崩） |
| `FlightCache.request` 返回 `READY` 但界面空白 | 命中路径走无锁快路径，**不回调 `Subscriber.onReady`** | 紧接 `request` 后判 `ticket.status() == READY` 并同步读取 `ticket.value()` |
| 折叠屏/多屏切换密度后圆角描边比例错位 | `RecipeDrawable.forView` / `RecipeRipples.forView` 仅构造时读一次密度 | 配置/密度变化时重建，或使用 `rememberRecipePainter` / `UiSession.bindRecipeBackground` / `bindRecipeForeground` |
| `RecipeDrawable` 配 `elevation` / `clipToOutline` 无阴影或裁剪 | `RecipeDrawable.getOutline` 为保 1.0.0 契约有意返回空轮廓 | `[1.2.3]` 改用 `RecipeRipples.forView(...)` / `maskOnlyForView(...)`（API 30+ 亦支持非对称圆角），或由外层容器提供 `ViewOutlineProvider` |
| `IllegalArgumentException: key already claimed: background` | 同一 `BindingScope` 或 `UiSession` 节点下重复占用了 `"background"` | 协调唯一背景所有者；前景层可改用 `UiSession.bindRecipeForeground`（`"foreground"`）或不同 key |
| 找不到 `meguviz-drawable-lumen` 线上制品 | `:lumen` 尚未正式上线 Central（已纳入 `1.2.3` 6 模块 `centralBundle`） | 从仓库通过 `-Pmeguviz.profile=bridges` 构建（自动解析 Central `io.github.jichuo1:lumen-engine:1.6.6`，无需 JitPack） |

## 4. 安全回退方案

1. **按控件局部回退**：`RecipeDrawable` 与 `RecipeRipples` 产物均为标准 `android.graphics.drawable.Drawable`/`RippleDrawable`；`BindingScope.close()` / `SlotBinding.close()` 仅清除本库安装的实例，不破坏宿主之后设置的背景，可逐控件回退。
2. **版本回退**：若仅消费纯基础能力退回 `1.0.0`，须同时去掉 `1.2.0` 新增的 `DrawingRecipe.of`、`withStroke`、`withMetrics`、`RecipeDrawable.forView`、`FlightCache`、`StateMatcherCache`、`MainThreadPoster`、`BitmapWeigher`、`BindingScope.claim` 及全部 `[1.2.3]` API；三座已上 Central 的桥接制品自 `1.2.0` 起发布，无 `1.0.0` 线上桥接制品。
