# 工程状态

本页汇总 `MeguvizDrawable` 当前的模块发布状态、工具链基线、测试覆盖与已知未覆盖边界（历史验证记录见 [VERIFICATION.md](VERIFICATION.md)，打包与上传步骤见 [RELEASE.md](RELEASE.md)）。

## 发布状态与模块矩阵

| 模块 / 制品（`io.github.jichuo1.meguviz`） | 字节码 / minSdk | Maven Central 已发布基线 | 当前仓库 `1.2.3`（`main`）增量状态 |
| --- | --- | --- | --- |
| `meguviz-drawable-core` (`:core`) | Java 8 / JVM 8+（零依赖） | `1.2.0` 已发布（`meguviz-bom:1.2.0`） | 新增 `DrawingRecipe.of(s,f,st)`、`ShapeSpec.roundRect(4参)` / `uniformRadius` / `radiusAt`、`CornerRadii.normalizeInto`、`StateMatcherCache` 0 分配命中探测 + 精确计重 + `trimToWeight`、`FlightCache.clear/trimToWeight` + 致命 `Error` 传播 + 终态 `Ticket.owner` 解钉 + 排空缓冲缩容 + 无锁/40 B `Ticket`/3 层 `StateMatcher`/`EpochSnapshot`，内嵌 `META-INF/proguard/meguviz-drawable-core.pro` |
| `meguviz-drawable-android` (`:android`) | Java 8 / API 21（零 `kotlin-stdlib`） | `1.2.0` 已发布（`meguviz-bom:1.2.0`） | 新增 `RecipeRipples`（32 槽无锁 mask 缓存 + API 30+ 非对称 `Outline.setPath` + 透明 `STATEFUL_SOLID` 阴影修正）、`DrawableMemoryPolicies`、`ViewSlots.background(1参)` / `setBackgroundPreservingPadding`、`BitmapWeigher` API 34+ Ultra HDR `Gainmap` 计重、`RecipeDrawable` 17–64 IDs 自动晋升 `ConstantState` 共享 bitmask 匹配器与惰性/零数组快路径，内嵌 `consumer-rules.pro` |
| `meguviz-drawable-compose` (`:compose`) | Java 17 + Kotlin / API 23 | `1.2.0` 已发布（`meguviz-bom:1.2.0`） | 新增 `DrawableState.copy(...)` 与 128 项静态 `STATE_SET_TABLE`（`RecipePainter` 内部零分配读态）、非有限 DP 圆角 / 超宽描边 / 渐变端点坍塌安全跳过检查，显式声明 `kotlin-stdlib` |
| `meguviz-drawable-meguviz-android` (`:meguviz-android`) | Java 17 纯 Java / API 27 | `1.2.0` 已发布（`meguviz-bom:1.2.0`） | 新增 3 参 `MeguvizBinding.create(lifecycle, resources, mailbox)`、同代次共享 `BindingLease`、双槽无锁 `PostedWork` 池、`commit()` 直接双重校验、异常隔离加固与 `consumer-rules.pro` |
| `meguviz-drawable-meguviz-ui` (`:meguviz-ui`) | Java 17 + Kotlin / API 27 | `1.2.0` 已发布（`meguviz-bom:1.2.0`） | 新增 `FOREGROUND_PROPERTY`、`RecipeForeground`、`UiSession.bindRecipeForeground`、`submit()` `opticalInsets` 前置校验、共用 `RecipeSlotWriter`（单帧 `displayMetrics` 复用）与复合 `(densityDpi, density)` 追踪 |
| `meguviz-drawable-lumen` (`:lumen`) | Java 17 纯 Java / API 27 | 未入 Central（已纳入 `1.2.3` 6 模块 `centralBundle`） | 已切至 Maven Central `io.github.jichuo1:lumen-engine:1.6.6`（零 JitPack）；新增 `LumenSurfaceBridge.bindSource` + `LumenSurfaceEnhancements`、`LumenPrismBridge` 及终态句柄清理 |

> **版本号说明**：`1.0.0`（`core` / `android`）与 `1.2.0` 为 Central 历史不可变已发布基线（`1.1.0` 从未发布，`docs/abi/1.1.0` 仅作历史校验链保留）。当前仓库 6 个模块均已统一提升至 **`1.2.3`**（同步更新 `fixtures/` 与 `benchmark/page/` 候选版本，且 `centralBundle` 已切换为 6 模块全量打包），在 `1.2.3` 正式上线 Maven Central 前，跨仓上游桥接依赖仍锁定当前 Central 已发布基线（`meguviz-android-runtime:1.2.0`、`meguviz-ui-core:1.2.0`、`lumen-engine:1.6.6`）。

## 工具链、许可与 CI 基线

- **工具链（`1.2.3` / `main`）**：Gradle `9.9.4`、AGP `9.5.3`、Kotlin `2.5.0`（元数据 `2.5.0`，`1.2.3` Kotlin 消费方须 `2.4+`；已发布 Central `1.2.0` 制品由 Kotlin `2.4.21` / 元数据 `2.4.0` 编译，消费方 `2.3+`）、Compose BOM `2026.09.00`、`androidx-activity 1.13.0`、Maven Central `io.github.jichuo1:lumen-engine:1.6.6`；全仓零 JitPack，Java 字节码地板（Java 8 / Java 17）不变，纯 Java 模块保持零 `kotlin-stdlib` 依赖，`:core` / `:android` / `:meguviz-android` 内置 R8 消费者规则。
- **许可协议**：`AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict)` 与可选 `Apache 2.0-NC License` 双许可（`LicenseRef-AGPLNC-3.0-Strict OR LicenseRef-Apache-2.0-NC`），由 `.github/workflows/agplnc-compliance.yml` 与 `tools/verify_candidate_licenses.py` 强制校验。
- **自动化 CI（`.github/workflows/ci.yml`）**：覆盖 `host`（`check`、`:core:contractStress`、`benchmark/run-probes.sh --compile-only`、ABI 工具单测、`:core` 对 `1.0.0` ABI 超集检查）、`android`（构建/Lint/`androidTest` APK、staging 许可校验、`:android` 对 `1.0.0` ABI 超集检查、独立 `fixtures/consumer` 与 `fixtures/provider` Gradle Metadata/POM + R8 校验）、`bridges`（6 模块 `check`、`-Pmeguviz.againstPublished=true` 对 Central `1.0.0` 三桥检查、4 桥 `androidTest` APK、全制品许可校验）。另设手动触发的 API 21/22 模拟器工作流 `.github/workflows/api21-22.yml`。

## 已知未覆盖边界

- 自动化宿主测试、静态 ABI 检查与 JVM 性能探针不能替代真机硬件加速渲染、ART GC 与全版本矩阵验证。
- 尚未完整覆盖的组合包括：API 23–26 上的 Compose 桥、API 27–33 上的各桥接模块、Lumen `1.6.6` 新重载与 `LumenPrismBridge` 的多机型 GPU 实测、`R8` 混淆后的桥接端到端行为，以及真实业务页面的帧率与功耗表现；接入方升级时须在目标设备独立验收。
