# 发布到 Maven Central

## 制品发布状态

| 制品 | Central 已发布版本 | Central 状态 | 当前仓库 `1.2.3`（`main`）说明 |
| --- | --- | --- | --- |
| `meguviz-drawable-core` | `1.0.0`、`1.2.0` | **已发布**（`1.2.0` 纳入 `meguviz-bom:1.2.0`） | `1.2.3` 增量：`DrawingRecipe.of(s,f,st)`、`ShapeSpec.roundRect(4参)` / `uniformRadius` / `radiusAt`、`CornerRadii.normalizeInto`、`StateMatcherCache` 0 分配命中探测 + 精确计重 + `trimToWeight`、`FlightCache.clear/trimToWeight` + 致命 `Error` 传播 + 终态 `Ticket.owner` 解钉 + 排空缓冲缩容 + 无锁/40 B `Ticket`/3 层 `StateMatcher`/`EpochSnapshot`，以及 `META-INF/proguard/meguviz-drawable-core.pro` |
| `meguviz-drawable-android` | `1.0.0`、`1.2.0` | **已发布**（`1.2.0` 纳入 `meguviz-bom:1.2.0`） | `1.2.3` 增量：`RecipeRipples`（32 槽无锁 mask 缓存 + API 30+ 非对称 `Outline.setPath` + 透明 `STATEFUL_SOLID` 阴影修正）、`RecipeDrawable` 17–64 IDs 自动晋升 `ConstantState` 共享 bitmask 匹配器、`BitmapWeigher` API 34+ Ultra HDR `Gainmap` 计重、`DrawableMemoryPolicies`、`ViewSlots.background(1参)` / `setBackgroundPreservingPadding`，以及 `consumer-rules.pro` |
| `meguviz-drawable-compose` | `1.2.0` | **已发布**（纳入 `meguviz-bom:1.2.0`） | `1.2.3` 增量：`DrawableState.copy(...)` 与 128 项静态 `STATE_SET_TABLE`、`RecipePainter` 极端几何安全检查；工具链升至 Kotlin `2.5.0`（metadata `2.5.0`）并显式声明 `kotlin-stdlib` |
| `meguviz-drawable-meguviz-android` | `1.2.0` | **已发布**（纳入 `meguviz-bom:1.2.0`） | `1.2.3` 增量：3 参 `MeguvizBinding.create(lifecycle, resources, mailbox)`、同代次共享 `BindingLease`、双槽无锁 `PostedWork` 池、`consumer-rules.pro` |
| `meguviz-drawable-meguviz-ui` | `1.2.0` | **已发布**（纳入 `meguviz-bom:1.2.0`） | `1.2.3` 增量：`FOREGROUND_PROPERTY`、`RecipeForeground`、`UiSession.bindRecipeForeground`、`submit()` `opticalInsets` 前置校验、共用 `RecipeSlotWriter` 与复合密度追踪 |
| `meguviz-drawable-lumen` | — | **未入 Central（已纳入 `1.2.3` 6 模块 `centralBundle`）** | 已切至 Maven Central `io.github.jichuo1:lumen-engine:1.6.6`（零 JitPack）；新增 `LumenSurfaceBridge.bindSource` + `LumenSurfaceEnhancements` 与 `LumenPrismBridge` |

> **版本规则**：Maven Central 已发布的版本不可修改或覆盖（`1.1.0` 从未发布，已被 `1.2.0` 取代）。当前仓库 6 个子模块均已统一提升至不可变版本 **`1.2.3`**，根 `build.gradle.kts` 的 `centralBundle` 已切换为打包全部 6 个工作树模块（版本号一致检查）。

## 生成发布上传包（`1.2.3`）

前提：JDK `17`、Android SDK `37`、可访问 `google()` 与 `mavenCentral()` 的网络环境（无需 JitPack）、系统 `gpg` 配置发布密钥且公钥已上传 keyserver。签名口令由 `gpg-agent` 弹窗询问，不可写入构建参数。

```bash
# 1. 生成全 6 模块 Maven Central 发布上传包（不要传 -Pmeguviz.againstPublished=true）
bash gradlew -Pmeguviz.profile=bridges -Pmeguviz.sign=true centralBundle
python3 tools/verify_central_bundle.py build/central/meguviz-drawable-<版本>-central-bundle.zip --check-unpublished

# 2. CI 向后兼容检查（针对已发布的 1.0.0 基础库验证三座 Central 桥接）
bash gradlew -Pmeguviz.profile=bridges -Pmeguviz.againstPublished=true :compose:check :meguviz-android:check :meguviz-ui:check
```

- `centralBundle` 将全部 6 个工作树模块一起打包并校验版本号一致，缺少 `-Pmeguviz.profile=bridges`、缺少 `-Pmeguviz.sign=true` 或误传 `-Pmeguviz.againstPublished=true` 时任务会拒绝执行。
- `-Pmeguviz.againstPublished=true` 仅用于 CI 对已发布 `1.0.0` 基础库的向后兼容验证，不用于打包 `centralBundle`。
- 若字节未变，Gradle 会将签名任务标为 `UP-TO-DATE`；需要强制重签时，先清理 `gpg-agent` 缓存并加上 `--rerun` 执行签名任务。
- 校验脚本 `tools/verify_central_bundle.py` 会检查 `.asc`、`md5/sha1/sha256/sha512`、POM 必填字段与源码/Javadoc JAR；`--check-unpublished` 会向 Central 查询确认新版本尚未存在（不校验命名空间归属与公钥服务端同步）。
- 打包前同时执行 `python3 tools/verify_candidate_licenses.py` 与 `python3 tools/check_abi_superset.py`，确认双许可声明（`AGPLNC-3.0-Strict` / `Apache 2.0-NC`）与 `1.0.0`/`1.2.0` ABI 超集兼容。

## 上传与核对

在 Central Portal 的 Publish 页面选择 `User Managed` 上传 zip，确认检查通过后手动点击 Publish。

## 适用范围与验证说明

- 打包上传前须在干净构建环境中复现制品字节（`.gitattributes` 已固定打包源码换行符），并核对 `docs/abi/<版本>/` 及独立消费夹具（`fixtures/consumer`、`fixtures/provider`）。
- 版本号不代表全矩阵设备门禁均已通过；各模块实际的兼容、设备验证范围见 [STATUS.md](STATUS.md) 与 [VERIFICATION.md](VERIFICATION.md)。
