# FlightCache：共享、有界、单飞的结果缓存

`io.github.jichuo1.meguviz.drawable.cache.FlightCache`（位于 `meguviz-drawable-core:1.2.0`）将昂贵、纯计算、可跨所有者共享的结果（如背景 tile）交由后台工作线程生产，同时确保：绘制路径无锁只读内存、同键并发只生产一次、过期或取消的结果不送达无关所有者，且条目、权重与在途飞行数均有明确上限。Android 侧配套的 `MainThreadPoster`（共享静态主线程 `Handler` 投递）与 `BitmapWeigher`（按分配字节计重，已回收返回 `0`）位于 `meguviz-drawable-android:1.2.0`。

> **双轨说明**：`FlightCache` 核心能力已包含于 Maven Central `1.2.0`；`clear()`、`trimToWeight(long)` 及下述无锁热读 / `Ticket` 合并 `Sub` 单对象优化位于当前 `main`（将在下一发布版本上线 Central）。

## 核心契约

| 能力 | 行为 |
| --- | --- |
| 查找无锁零分配 | `[main]` 基于 `ConcurrentHashMap` + Dekker 延迟 LRU 触摸栈 + 预缓存 `readyTicket` / 共享静态拒绝 `Ticket`：`peek(key)`、`request` 命中（`READY`）与拒收（`REJECTED_*`）路径均**无锁（命中/关闭）且零堆分配（`0.000 B/call`）**，可直接用于绘制线程 |
| 极简合并订阅 | `[main]` `Ticket` 与内部订阅节点合二为一（单对象侵入式双向链表，`40 B/call`），`cancel()` 为 `O(1)` 断链 |
| 同键单飞 | 并发请求同一缺失键时，先到者的 `Producer` 在锁外运行一次，结果入缓存并交付所有仍关注该键的订阅者；因此相等的键必须对应等价输入 |
| owner 线程与代际校验 | 订阅者回调经 `OwnerPoster` 在所有者线程触发，并在回调前再次核对 `Subscriber.isCurrent()`；`Ticket.cancel()` 在所有者线程返回后保证不再触发回调 |
| 放弃任务不积压 | 尚在排队的飞行失去全部订阅者后，轮到执行时直接丢弃（`ThreadPoolExecutor` 立即移出队列），到达上限时最先让位，同键新请求可将其复活；已运行中的飞行允许完成并缓存（开启 `abandonRunning` 后可通过 `Cancellation` 提前退出） |
| 显式有界与主动裁剪 | 条目数（`maxEntries`）、总权重（`maxWeight`）与并发飞行数（`maxFlights`）均受限制；飞行超限返回 `REJECTED_CAPACITY`。`[main/下版]` 提供 `trimToWeight(long maxWeight)` 与 `clear()`，可在 `onTrimMemory` 时按 LRU 原地裁剪缓存（以 `EvictionReason.CAPACITY` 通知监听器）而**不关闭缓存、不取消在途飞行** |
| 失败不缓存 | `Producer` 抛出异常或返回 `null` 时，所有等待者收到 `onFailed`，结果不入缓存，后续请求可重新生产 |
| 不自动回收资源 | 淘汰条目时不自动调用 `recycle()`（被淘汰的 Bitmap 可能仍在屏幕上显示）；需要释放资源时请通过 `EvictionListener` 在确认空闲后处理 |
| 同步精确导出 | `computeNow(key, producer)` 在调用线程直接生产并缓存，不排队等待线程池；尚在排队的同键飞行直接复用该结果完成 |
| 可观测统计 | `stats()` 提供命中（条带化 `AtomicLongArray` 聚合）、未命中、合并、生产、失败、淘汰、拒绝、放弃、取消、投递与代际丢弃计数；`version()` 仅在有新值实际入缓存时递增 |
| 超重值处理 | 单条结果权重大于 `maxWeight` 时仍正常交付给调用者与订阅者，但**不进入缓存**、不触发 `CAPACITY` 淘汰、不计 `produced` 也不递增 `version()`；需监听每次交付应通过 `Subscriber.onReady` |
| 重复发布收敛 | 若运行中飞行被 `computeNow` 抢先写入同键，后完成的飞行沿用缓存中已有引用，不触发 `REPLACED` 淘汰、不重复加 `version()`，保证订阅者拿到同一引用 |

`Producer` 必须纯且线程安全，产出的值发布后须保持不可变。调用 `close()` 会清空缓存、阻止排队任务执行，并在运行中生产者的 `Cancellation` 上标记取消。

## 典型替换示例（共享背景缓存 + `onTrimMemory` 裁剪）

将原有的“全局静态 `LruCache` + 各自维护 `working` 标志 + 内存压力加锁重建缓存”替换为 `FlightCache`：

```kotlin
// 进程内共享实例；Key 同原有配置键（config、night、width、band）
val tiles = FlightCache.builder<Key, Bitmap>(worker, MainThreadPoster())
    .maxWeight(24L * 1024 * 1024).weigher(BitmapWeigher.INSTANCE)
    .maxEntries(64).maxFlights(8).build()

// 绘制路径：无锁 0 B 只读缓存；未命中时提交异步请求，不在绘制线程渲染
val bitmap = tiles.peek(key)
if (bitmap == null && tickets[key] == null) {
    tickets[key] = tiles.request(key, FlightCache.Producer { k, _ -> render(k) }, sceneSubscriber(key)).also {
        if (it.status() == FlightCache.Status.READY) ready[key] = it.value() // 命中无回调，必须当场取值
    }
}
// 视口变化：取消不再需要的 tile 并释放票据引用
for ((k, t) in tickets) if (k !in wanted) t.cancel()

// 系统低内存压力 [main/下版]：原地按权重裁剪或清空，切勿加锁 close() + 重建实例
// tiles.trimToWeight(8L * 1024 * 1024) // 轻度压力
// tiles.clear()                          // 重度压力
```

- 交互绘制的软件路径若未命中，应使用占位底色并提交异步生产；需要精确导出图像时使用 `computeNow`。
- 若业务需要感知包括超重值在内的每一次结果交付，应依赖 `Subscriber.onReady` 回调或计数，不可仅轮询 `version()`。
- 单个界面的分离只 `cancel` 自己持有的 `Ticket`，不影响其他界面等待同一键的在途飞行；取消或收到回调后应及时释放 `Ticket` 引用。

## 通用异步准备组合

将上述模型与 `BindingScope` 结合的最小无宿主示例已固化为 `core/src/test/java/io/github/jichuo1/meguviz/drawable/core/AsyncPreparationContractTest.java`：

```kotlin
// 所有者线程：stamp 控制同 slot 最新请求有效
val stamp = scope.begin(key)
val ticket = cache.request(key, producer, object : Subscriber<V> {
    override fun isCurrent() = current[key] === submission
    override fun onReady(value: V) { scope.commit(stamp, value, installer, releaser) }
    override fun onFailed(failure: Throwable) { failures.add(...) }
})
when (ticket.status()) {
    READY -> scope.commit(stamp, ticket.value(), installer, releaser) // 命中不回调，须同步安装
    REJECTED_CAPACITY, REJECTED_CLOSED -> { /* 记录状态，由宿主择机重试 */ }
}
```

关键注意事项：
- 同 key 替换提交时，先 `request` 注册新订阅（保留已有在途飞行）再 `cancel()` 旧票据。
- `releaser` 仅在结果未能安装时被调用，此时 `FlightCache` 仍可能持有同一实例并供其他订阅者读取，因此 `releaser` 绝不可销毁共享值 `V`（缓存侧资源释放应统一放在 `EvictionListener`）。
- `Ticket.cancel()` 与 `scope.close()` 只解除订阅关系，缓存生命周期由 `FlightCache.close()` 独立控制。

## 执行器失败回滚、锁粒度与引用释放

- **执行器失败回滚**：`request` 提交任务到 `workers.execute(task)` 时，若抛出 `RejectedExecutionException` 则回滚飞行并返回共享 `REJECTED_CAPACITY` 票据；若自定义执行器抛出其他 `RuntimeException` 或 `Error`，在完成飞行回滚（移除映射、通知已合并订阅者 `onFailed`）后原样重抛，避免残留死飞行卡住后续同键请求（见 `FlightCacheContractTest.executorFailureIsNotARefusal`）。
- **无锁热读与投递容错**：缓存命中通过 `ConcurrentHashMap.get` 读取并向无锁 `pendingHead` 压入访问记录（仅在淘汰或 `trimToWeight` 持写锁时排空合并到侵入式 LRU 链表），命中计数走 8-stripe `AtomicLongArray` 避免共享计数器争用；投递时的 `owner.post` 与淘汰时的 `onEvicted` 捕获 `Throwable` 并计入失败统计而不阻塞后续订阅者。
- **票据引用清理**：完成、取消、投递失败与关闭时立即断开 `Ticket` 的 `subscriber`/`flight`/`prevOrValue`/`next` 与 `Flight.producer`/`ownerCache` 引用，详见 [FLIGHT_RETENTION.md](FLIGHT_RETENTION.md)。

## 适用范围与验证说明

- 宿主 JVM 契约测试 `FlightCacheContractTest`、`CoreOptimizationContractTest`、`TicketRetentionContractTest` 与 `AsyncPreparationContractTest` 均已通过（含 `:core:contractStress` 447,300 项全量语料）；单台 API 34 模拟器早期验证了真实线程池、主 Looper 与 `BitmapWeigher` 字节上限淘汰。
- 宿主 JVM 静默分配探针（`benchmark/FlightCacheAllocationProbe.java`，OpenJDK `17.0.21.1` Linux `amd64`，协议与数据见 [PERFORMANCE_GUIDE.md](PERFORMANCE_GUIDE.md)）测得 `default` 与 `-XX:-DoEscapeAnalysis` 双视图一致：**命中 `0.000 B/次`、加入 `40.000 B/次`、拒绝 `0.000 B/次`、`peek` `0.000 B/次`**。上述分配数字反映宿主 HotSpot JVM 局部开销，不构成真机帧耗或 ART 性能结论。
