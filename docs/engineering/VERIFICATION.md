# 验证记录

本文按时间顺序记录 `MeguvizDrawable` 从早期基线至 `1.2.0` 及后续 Round 1 / Round 2 演进期间在宿主 JVM、独立消费夹具及部分模拟器/真机上的实际校验结果。（注：下文中历史阶段提及的 `1.2.0` 模块，除 `meguviz-drawable-lumen` 之外现均已正式发布至 Maven Central；第 5 节记录的 `main` 工作树演进将于下一递增版本发布。）

## 1. 基线与早期扩展验证（2026-10-28）

- **宿主基线**：提交 `4c5dd54`（JDK 17、当时 Gradle Wrapper `9.8.2`）运行 `gradlew --offline --no-daemon check --rerun-tasks` 退出码 `0`，`CoreContractTest` 通过 `20,018` 项检查；构建脚本禁用空跑的默认 `test` 任务，由 `check` 显式挂载 `:core:contractTest`。
- **扩展核心与 Android Profile**：宿主通过 `20,058` 项检查（涵盖状态匹配、防御复制、参数隔离与绑定所有权）；`-Pmeguviz.profile=android check` 编译与 Lint 通过；API 37 单设备通过 `29` 项软件 Canvas 与状态隔离 instrumentation 检查。
- **局部性能试验**：对重复相同状态的 `setState` 短路优化，在单台 API 37 debug 构建（7 个独立 PID × 12 组交替配对 × 每组 50 万次）中，各进程单次调用中位数由 `100.829–151.185 ns` 降至 `7.976–11.967 ns`（降幅 `91.63%–92.10%`）；宿主 JVM 10 进程实验查表相比直接匹配中位降幅 `68.487%`（表载荷 `1,024 B`）。

### 设备验证复现命令

```bash
# 构建测试 APK（需配置 Android SDK 37）：
bash gradlew --no-daemon -Pmeguviz.profile=android :android:assembleDebugAndroidTest

# 在目标设备执行：
adb -s <device> shell am instrument -w -r io.github.jichuo1.meguviz.drawable.contracttest/io.github.jichuo1.meguviz.drawable.android.test.ContractInstrumentation
```

性能基准模式可在组件名前追加 `-e mode benchmark`，多进程独立采集并保留各自 PID 与原始输出。

## 2. 发布候选、`0.1.0-dev.*` 与 `1.0.0` 基线（2026-10-28）

- **`0.1.0-dev.1`**：API 34 模拟器与 API 37 真机各通过 `52` 项软件 Canvas 合同；`fixtures/consumer` 验证 Gradle metadata / POM 解析与 `R8` 构建，确认未自动注入 Kotlin 标准库（core JAR SHA-256 `280635cf5e23b9c82be44195bdb8c2dcbb493b388e6071b63bd8f3de132f373e`；Android AAR SHA-256 `bce48e151df9ac37f591080a2dc625d39d106fe553ffbcb40db6454411304272`）。
- **`0.1.0-dev.2`**：引入实验性闭合多边形 provider（`22` 项宿主合同、独立 `ProviderContract` 与 `R8` 构建）；API 21/22 云端模拟器（提交 `48999e0`）通过 `52` 项软件合同与独立 provider 合同；API 37 硬件加速窗口 PixelCopy 逐像素对照 4 组场景（渐变 `6,084` 像素、不对称圆角 `6,400` 像素、`checked`/`selected` 各 `6,400` 像素）与平台参考一致（core JAR `51b17b45e0397b5b322b1382bb73e42bb7e7a91199e538eb79e31031a352c9ba`；Android AAR `48ad5815a27ea0e2844a5bc50cdc869d3a6963ea17735a5db47e28353be6424f`）。
- **`0.1.0-dev.3` / `dev.4` 与 BIL 依赖退出**：`dev.3` 增加无 tint/滤镜时的 `ConstantState` 支持（API 37 通过 `22` 项协议、`52` 项软件与 `60` 项硬件合同；API 21/22 提交 `9965c3c` 迁移前历史 CI run `40688326056` 通过；Android AAR `8335d055955304e1dab311a505a236860a5d849ec48db05e0a9970c2ef07260f`）。BIL 旧依赖移除见历史归档 [integration/bil/README.md](../../integration/bil/README.md)（PR #39 合入 `Advanced` 后 [CI 通过](https://github.com/jichuo1/Bilibili_Innocent_Lab/actions/runs/40688542546)，unitTest `4,116` 项通过、`1` 跳过、`0` 失败）。`dev.4` 新增 `OwnedDrawableWrapper`（API 21/22 历史矩阵 run `40692606779` 各通过 `36` 项包装器合同，API 34 通过 `37` 项）。独立页对比实验（`benchmark/page/CONFIRMATION.md`，API 37 约 120 Hz R8，64 View × 30 对 AB/BA）p95 帧耗差中位数 `-0.0758 ms`（95% 重采样区间 `[-0.5091, +0.0168] ms`），满足 0.5 ms 非劣化判据。
- **绑定所有权与 `1.0.0` Central 发布**：补充 `SlotBinding`、`BindingScope`、`ViewSlots`、`ViewLifecycleBinder` 与 SPI `ShapeProviderConformance`（宿主 `20,221` 项通过，API 34 `binding` `29` 项通过）。随后发布 `core`（SHA-256 `6115921e7289196c084e2d82185a71f448716e75c0d9bfe42c1987e9fba53a37`）与 `android`（`e9a74e017fcf0e46cee7593694aea639d316339a03b84a47d4e51baec6c4b0ac`）`1.0.0` 到 Maven Central，独立 `ProviderContract` 增至 `38` 项并在 API 34 通过。

## 3. 桥接模块与 `FlightCache` 演进（2026-10-29 至 2026-11-05）

- **四座桥接模块与可复现构建**：`-Pmeguviz.profile=bridges check` 覆盖全部 6 模块；单台 API 34 模拟器通过 Compose `89` 项（含 PixelCopy）、MeguvizAndroid `17` 项、Lumen 桥早期 `45` 项、MeguvizUI `58` 项与基础库合同，并完成关键逻辑变异检验。`.gitattributes` 将打包源码换行固定为 `LF`，全新 `git clone` 构建出逐字节一致制品。
- **`FlightCache` 与票据保留/状态表编译**：完成惰性分配清理、执行器异常回滚、`StateMatcher.prepare` / `StateMatcherCache` 与票据终态清理（[FLIGHT_RETENTION.md](FLIGHT_RETENTION.md)），并把日常默认 `check` 精简为覆盖独特等价类的快速入口，全量随机/穷举大语料移入显式 `:core:contractStress`。

## 4. 联合改进早期轮次与便捷 API 补充（2026-11-08 至 2026-11-11）

- **2026-11-08 审计归档（`perf/joint-r1`，已合入 `main`）**：审计发现与修复见历史归档 [AUDIT_JOINT_R1.md](AUDIT_JOINT_R1.md)（`D-01`~`D-04`）。`docs/abi/1.2.0/core-api.*` 相对 `1.1.0` 仅新增签名，`LegacyCoreClient` 在新 JAR 上运行通过；原始 CSV 存档于 `docs/engineering/evidence/runs/`。
- **便捷一行调用（`2026-11-11`）**：新增 `RecipeDrawable.forView(view, recipe)` 与 `MeguvizBinding.create(lifecycle, resources)`；Xiaomi `2210132C`（API 33）真机通过 `contracts` 模式（`CONTRACT PASS checks=79`，含 `forView` 6 项检查）。

## 5. Round 1 & Round 2 性能突破、边界加固与工具链对齐（2026-12-29，当前 `main`）

- **工具链与依赖对齐**：Gradle `9.9.4`、AGP `9.5.3`、Kotlin `2.5.0`、`androidx-activity 1.13.0`、Maven Central `io.github.jichuo1:lumen-engine:1.6.6`（零 JitPack，Java 8 / Java 17 字节码基线不变）。CI（`.github/workflows/ci.yml`）新增 `:core:contractStress` 与跨平台 `bash benchmark/run-probes.sh --compile-only`；`tools/run-api-contracts.sh:49` 已将过时硬编码 `checks=52` 放宽为正整数匹配 `^CONTRACT PASS checks=[1-9][0-9]*$`。
- **全量宿主与构建门禁（JDK 17）**：
  - `bash gradlew -Pmeguviz.profile=bridges --no-daemon check :core:contractStress publishCandidatePublicationToStagingRepository` 全通过（`CoreContractTest` 148 项默认 / 447,300 项 stress、`StateMatcherCacheContractTest`、`MeguvizBindingTest` 含多线程并发压测、`RecipeRipplesTest`、`RecipeForegroundUnitTest`、`LumenSurfaceBridgeTest`、`LumenPrismBridgeTest`、全部 6 模块 Lint 与 Dokka）；
  - `-Pmeguviz.againstPublished=true` 对 Central `1.0.0` 基线的 `:compose` / `:meguviz-android` / `:meguviz-ui` `check` 全通过；
  - 5 个 Android 模块 `assembleDebugAndroidTest` APK 构建通过；
  - 独立消费夹具 `fixtures/consumer`（Gradle Metadata & POM）与 `fixtures/provider`（Gradle Metadata & POM）含 R8 构建全通过；
  - `tools/check_abi_superset.py` 全 6 模块相对 `docs/abi/1.0.0/*` 与 `:core` 相对 `docs/abi/1.2.0/core-api.txt` 均通过；`tools/verify_candidate_licenses.py` 12/12 通过；4 个纯 Java 模块 staged POM 零 `kotlin-stdlib` 泄漏。
- **静默宿主 JVM 基准**：见 [PERFORMANCE_GUIDE.md](PERFORMANCE_GUIDE.md)（`FlightCacheAllocationProbe` `0 / 40 / 0 B`、`FlightRetentionProbe` `0/14 violations=0`、`StateMatcherProbe` `pilot8 6.12×` / `budgetFallback 181.9×`、`BindingPostAllocationProbe` `0 / 64 / 185.3 B default & 208.0 B raw`）。
- **自适应后端与 R8 规则增量覆盖（`1.2.3`）**：新增 `:core` `META-INF/proguard/meguviz-drawable-core.pro`、`:android` `consumer-rules.pro` 与 `:meguviz-android` `consumer-rules.pro`；补充 `AndroidWave2ContractTest`、`compose` 单元测试、`CoreOptimizationContractTest` 与 `FlightRetentionProbe` 终态 `owner == null` 断言；独立消费夹具 `fixtures/consumer` 已扩展至在 R8 混淆且零 `kotlin-stdlib` 约束下端到端覆盖 `ShapeSpec.roundRect(4参)`、`ViewSlots.background(1参)`、`RecipeRipples`、`OwnedDrawableWrapper`、`FlightCache`、`BitmapWeigher` 与 `DrawableMemoryPolicies`；根 `centralBundle` 调整为全 6 模块（含 `:lumen`）一致版本打包。

## 适用范围与验证说明

- 文档中所列 SHA-256 校验值、检查条目数与局部基准耗时均严格绑定当时的源码提交与受测环境（宿主 HotSpot JVM、单台模拟器或特定测试机），产品源码变更后须重新生成并重验。
- 未覆盖完整矩阵的组合包括：API 23–26 下的 Compose 桥、API 27–33 下的桥接模块、Lumen `1.6.6` 新重载与 `LumenPrismBridge` 多机型真机 GPU 差异、`R8` 混淆后的桥接端到端行为与真实业务页面帧率，这些场景须在对应接入方工程与真机矩阵中独立验收。
