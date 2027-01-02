# FlightCache 票据引用清理设计

本文件记录 `core/.../cache/FlightCache.java` 在票据终态的强引用清理设计、边界条件与探针验证（初版随 `1.2.0` 发布，`1.2.3` 进一步将 `Ticket.owner` 改为 `volatile` 并在全部终态清零，彻底解除滞留票据对共享 `FlightCache` 的强引用钉住）。公开 API 与单飞语义保持不变；关闭前已入投递队列但尚未交付的结果在缓存关闭后丢弃并计入 `droppedStale`（由 `closeBeforeDrainDropsPostedDelivery` 断言）。

## 改动前引用链与内存滞留原因

历史初版引用链：

```text
Ticket → Sub → Flight → { producer (用户 Producer), key, task: Runnable }
                                  └── 捕获 FlightCache.this
Ticket → owner → cache
```

早先实现存在以下滞留点：`run()` 仅移除 `flights` 映射而不清空订阅节点到 `Flight` 的引用；`cancel()` 仅把订阅者移出列表而不清空 `flight`/`subscriber`；`close()` 与投递失败路径同理；`READY` / `REJECTED_*` 票据无取消能力却仍持有多余的 `owner` 引用；`1.2.0` 仍保留了 `STARTED`/`JOINED` 终态票据的 `final owner` 引用以维持 `cancelAfterRefusedDeliveryStillTrue` 契约，导致若调用方长期不丢弃终态票据仍会间接保活共享缓存。

## 现行实现与全终态解钉方案（当前 `1.2.3`）

1. **`Ticket` 与订阅节点合二为一（单对象侵入式链表）**：`STARTED` / `JOINED` 票据自身即侵入式双向链表节点（`prevOrValue` / `next` / `linked`），消除独立 `Sub` 对象；私有 `Flight<K, V>` 直接实现 `Cancellation, Runnable`（`task = this`），消除匿名 `Runnable` 闭包。
2. **`READY` / `REJECTED_*` 票据置空 `owner` 与共享复用**：`CacheEntry` 预缓存 `readyTicket`、`REJECTED_CAPACITY`/`REJECTED_CLOSED` 使用静态共享票据，其 `owner = null`、`subscription = null`（命中与拒收路径 `0 B` 分配且不保留缓存引用）。
3. **全部终态断开 `Ticket` 全部出边（含 `owner` 解钉）**：`Ticket.owner` 改为 `volatile FlightCache<?, V>`。在 `cancel()`、`deliver()`（正常交付及关闭/取消丢弃分支）、`close()`、执行器失败回滚、致命 `Error` 清理与投递被拒（`release`/`releaseAll`）路径中，于锁内将 `ticket.subscriber`、`ticket.flight`、`ticket.prevOrValue`、`ticket.next` 与 **`ticket.owner`** 全部置为 `null`。
4. **解钉后保留既有取消契约**：`Ticket.cancel()` 先读 `volatile currentOwner = this.owner`；非空时委托 `currentOwner.cancel(this)`；读到 `null` 时由于 `volatile` 建立了 happens-before，可准确观察到之前的 `cancelled`/`delivered` 写入——若两者均为 `false`（例如投递被 `OwnerPoster` 拒收但尚未被显式取消），在本地置 `cancelled = true` 并返回 `true`，在彻底解钉 `FlightCache` 的同时维持 `cancelAfterRefusedDeliveryStillTrue` 语义。
5. **全部终态断开 `Flight` 出边**：在 `run()`、执行器失败回滚、`computeNow` 取代、`close()` 与 `dropOneAbandoned()` 中清空 `flight.producer = null` 与 `flight.ownerCache = null`（`run()` 已在锁内将 `producer` 读入局部变量）。
6. **`deliver()` 增加 `closed` 校验**：若缓存在投递入队后关闭，执行 `deliver()` 时直接丢弃、置 `cancelled = true`、清空全部出边并计入 `droppedStale`。

注：`close()` 与 `computeNow()` 不立即清空 `flight.task`，以免与 `request()` 的锁外 `workers.execute` 产生竞态（`run()` 进入终态或发觉 `ownerCache == null` 时清 `flight.task = null`）；`ThreadPoolExecutor` 通过 `remove` 清理已取消任务，自定义执行器中的已终止任务则由执行器队列生命周期决定。

## JMM 可见性与探针验证

- `ticket.subscriber`、`ticket.flight`、`ticket.prevOrValue`、`ticket.next`、`ticket.owner` 与 `flight.producer` 的写入均在 `lock` 监视器保护下完成，`ticket.owner`、`flight.task` 与 `flight.ownerCache` 声明为 `volatile`。
- 探针 `benchmark/FlightRetentionProbe.java`（可通过 `bash benchmark/run-probes.sh --probe flightcache-retention` 复现）在 `1.2.3` 已升级为对**全部终态场景**同时断言 `owner == null`、`flight == null`、`subscriber == null`、`producer == null`（并通过有界 GC `WeakReference` 检查）：

| 场景 | 历史改前（基线 `9f7aee2`）GC 保留 | 当前 `1.2.3` 实测字段状态 | 当前 `1.2.3` GC 保留 |
| --- | --- | --- | --- |
| `started_complete` | `3/3` | `owner/flight/subscriber/prevOrValue/next = null`, `producer = null` | `0/3` |
| `joined_complete` | `3/3` | `owner/flight/subscriber/prevOrValue/next = null`, `producer = null` | `0/3` |
| `cancelled` | `3/3` | `owner/flight/subscriber/prevOrValue/next = null`, `producer = null` | `0/3` |
| `closed` | `2/2` | `owner/flight/subscriber/prevOrValue/next = null`, `producer = null` | `0/2` |
| `poster_refused` | `3/3` | `owner/flight/subscriber/prevOrValue/next = null`, `producer = null` | `0/3` |
| `ready` / `rejected_capacity` | `owner` 非空 | `owner = null`, `subscription = null` | — |

实测统计（OpenJDK `17.0.21.1` Linux `x86_64` 宿主 JVM）：7/7 场景 `owner_null = true`、`weak_total = 14`、`remaining_while_ticket_retained = 0`、`remaining_after_ticket_dropped = 0`、`violations = 0`（`RETENTION_PROBE_OK`）。

## 残余限制与适用范围说明

1. 自定义非 `ThreadPoolExecutor` 执行器的待执行队列中，已取消的 `task` 仍会停留在队列中直至出队执行或被丢弃。
2. `close()` 与已抽取未投递任务之间仍存在极窄竞态（若 `close()` 发生在 `deliver()` 通过 `closed` 检查之后、执行回调之前，该次回调仍可能触发）。
3. 尽管终态票据已解除对 `FlightCache` 的强引用，调用方在取消或收到回调后仍建议及时丢弃 `Ticket` 自身引用以减少小对象滞留。
4. 以上探针与 `TicketRetentionContractTest`、`CoreOptimizationContractTest`、`FlightCacheContractTest`（含 `:core:contractStress`）均运行于宿主 JVM，真机 ART 内存回收行为须在设备侧单独观测。
