# 发布到 Maven Central

## 制品发布状态（双轨口径）

| 制品 | Central 已发布版本 | Central 状态 | 当前 `main`（下一版本预备）说明 |
| --- | --- | --- | --- |
| `meguviz-drawable-core` | `1.0.0`、`1.2.0` | **已发布**（`1.2.0` 纳入 `meguviz-bom:1.2.0`） | `main` 增量：`DrawingRecipe.of(s,f,st)`、`ShapeSpec.uniformRadius/radiusAt`、`CornerRadii.normalizeInto`、`FlightCache.clear/trimToWeight` 及无锁/40 B `Ticket`/3 层 `StateMatcher`/`EpochSnapshot` 优化 |
| `meguviz-drawable-android` | `1.0.0`、`1.2.0` | **已发布**（`1.2.0` 纳入 `meguviz-bom:1.2.0`） | `main` 增量：`RecipeRipples`、`ViewSlots.setBackgroundPreservingPadding` 与 `RecipeDrawable` 惰性/零数组优化 |
| `meguviz-drawable-compose` | `1.2.0` | **已发布**（纳入 `meguviz-bom:1.2.0`） | `main` 增量：`RecipePainter` 极端几何安全守卫；工具链升至 Kotlin `2.5.0`（metadata `2.5.0`） |
| `meguviz-drawable-meguviz-android` | `1.2.0` | **已发布**（纳入 `meguviz-bom:1.2.0`） | 零公开 ABI 变更；`main` 内部落地同纪元共享 `BindingLease` 与双槽无锁 `PostedWork` 池 |
| `meguviz-drawable-meguviz-ui` | `1.2.0` | **已发布**（纳入 `meguviz-bom:1.2.0`） | `main` 增量：`FOREGROUND_PROPERTY`、`RecipeForeground`、`UiSession.bindRecipeForeground` 与复合密度追踪 |
| `meguviz-drawable-lumen` | — | **未入 Central（仅源码构建）** | 已切至 Maven Central `io.github.jichuo1:lumen-engine:1.6.6`（零 JitPack）；当前未入 `centralBundle` 仅因 `againstPublished=true` 对齐 Central `1.0.0` 基础库，而 `:lumen` 依赖 `core 1.2.0` 新增的 `BindingScope.claim`（见根 `build.gradle.kts`） |

> **版本规则**：Maven Central 已发布的版本不可修改或覆盖（`1.1.0` 从未发布，已被 `1.2.0` 取代）。当前 `main` 上新增的公开 API 与字节变化必须递增各子模块 `build.gradle.kts` 中的版本号（例如 `1.2.1` 或 `1.3.0`，同步决定下一版 `:lumen` 是否改以 `1.2.0+` 基础库进入 Central 打包），再生成新的上传包。

## 生成后续发布上传包（示例：`1.2.1+` / `1.3.0+`）

前提：JDK `17`、Android SDK `37`、可访问 `google()` 与 `mavenCentral()` 的网络环境（无需 JitPack）、系统 `gpg` 配置发布密钥且公钥已上传 keyserver。签名口令由 `gpg-agent` 弹窗询问，禁止写入构建参数。

```bash
bash gradlew -Pmeguviz.profile=bridges -Pmeguviz.sign=true -Pmeguviz.againstPublished=true centralBundle
python3 tools/verify_central_bundle.py build/central/meguviz-drawable-bridges-<版本>-central-bundle.zip --check-unpublished
```

- `-Pmeguviz.againstPublished=true` 强制桥接模块针对 Central 上已发布的基础库构建，避免误引用工作树未发布 API；缺少该参数或 `-Pmeguviz.sign=true` 时 `centralBundle` 会拒绝运行。
- 若字节未变，Gradle 会将签名任务标为 `UP-TO-DATE`；需要强制重签时，先清理 `gpg-agent` 缓存并加上 `--rerun` 执行签名任务。
- 校验脚本 `tools/verify_central_bundle.py` 会检查 `.asc`、`md5/sha1/sha256/sha512`、POM 必填字段与源码/Javadoc JAR；`--check-unpublished` 会向 Central 查询确认新版本尚未存在（不校验命名空间归属与公钥服务端同步）。
- 打包前同时执行 `python3 tools/verify_candidate_licenses.py` 与 `python3 tools/check_abi_superset.py`，确认双许可声明（`AGPLNC-3.0-Strict` / `Apache 2.0-NC`）与 `1.0.0`/`1.2.0` ABI 超集兼容。

## 上传与核对

在 Central Portal 的 Publish 页面选择 `User Managed` 上传 zip，确认检查通过后手动点击 Publish。

## 适用范围与验证说明

- 打包上传前须在干净构建环境中复现制品字节（`.gitattributes` 已固定打包源码换行符），并核对 `docs/abi/<版本>/` 及独立消费夹具（`fixtures/consumer`、`fixtures/provider`）。
- 版本号不代表全矩阵设备门禁均已通过；各模块实际的兼容、设备验证范围见 [STATUS.md](STATUS.md) 与 [VERIFICATION.md](VERIFICATION.md)。
