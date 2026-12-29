# FlightCache 票据引用清理设计

本文件记录 `core/.../cache/FlightCache.java` 在票据终态的强引用清理设计、边界条件与探针验证（初版随 `1.2.0` 发布，当前 `main` 在将订阅节点合并入 `Ticket` 本体后仍严格维持全部零泄漏不变量）。公开 API 与单飞语义保持不变；关闭前已入投递队列但尚未交付的结果在缓存关闭后丢弃并计入 `droppedStale`（由 `closeBeforeDrainDropsPostedDelivery` 断言）。

本设计属于**部分保留削减（partial retention reduction）**：`STARTED` / `JOINED` 票据在存续期仍需通过 `owner` 引用支持 `cancel()`（含投递被拒后 `cancel()` 仍返 `true` 的既定契约），因此终态后长期持有未丢弃的 `Ticket` 仍会经 `owner` 间接保留共享缓存本身；调用方在取消或收到回调后仍应及时释放票据引用。

## 改动前引用链与内存滞留原因

历史初版引用链：

```text
Ticket → Sub → Flight → { producer (用户 Producer), key, task: Runnable }
                                  └── 捕获 FlightCache.this
Ticket → owner → cache
```

改动前存在以下滞留点：`run()` 仅移除 `flights` 映射而不清空订阅节点到 `Flight` 的引用；`cancel()` 仅把订阅者移出列表而不清空 `flight`/`subscriber`；`close()` 与投递失败路径同理；`READY` / `REJECTED_*` 票据无取消能力却仍持有多余的 `owner` 引用。

## 现行实现与清理方案（当前 `main`）

1. **`Ticket` 与订阅节点合二为一（单对象侵入式链表）**：`STARTED` / `JOINED` 票据自身即侵入式双向链表节点（`prevOrValue` / `next` / `linked`），消除独立 `Sub` 对象；私有 `Flight<K, V>` 直接实现 `Cancellation, Runnable`（`task = this`），消除匿名 `Runnable` 闭包。
2. **`READY` / `REJECTED_*` 票据置空 `owner` 与共享复用**：`CacheEntry` 预缓存 `readyTicket`、`REJECTED_CAPACITY`/`REJECTED_CLOSED` 使用静态共享票据，其 `owner = null`、`subscription = null`（命中与拒收路径 `0 B` 分配且绝不保留缓存引用）。
3. **全部终态彻底断开 `Ticket` 出边**：在 `cancel()`、`deliver()` 的 `finally`、`close()`、执行器失败回滚与投递失败路径中，于锁内将 `ticket.subscriber`、`ticket.flight`、`ticket.prevOrValue` 与 `ticket.next` 全部置为 `null`（绝不滞留双向链表邻居、用户订阅者或 `Flight`）；`deliver()` 在锁内将 `subscriber` 读入局部变量后在锁外回调。
4. **全部终态断开 `Flight` 出边**：在 `run()`、执行器失败回滚、`computeNow` 取代、`close()` 与 `dropOneAbandoned()` 中清空 `flight.producer = null` 与 `flight.ownerCache = null`（`run()` 已在锁内将 `producer` 读入局部变量）。
5. **`deliver()` 增加 `closed` 校验**：若缓存在投递入队后关闭，执行 `deliver()` 时直接丢弃并计入 `droppedStale`。

注：`close()` 与 `computeNow()` 不立即清空 `flight.task`，以免与 `request()` 的锁外 `workers.execute` 产生竞态（`run()` 进入终态或发觉 `ownerCache == null` 时清 `flight.task = null`）；`ThreadPoolExecutor` 通过 `remove` 清理已取消任务，自定义执行器中的已终止任务则由执行器队列生命周期决定。

## JMM 可见性与探针证据

- `ticket.subscriber`、`ticket.flight`、`ticket.prevOrValue`、`ticket.next` 与 `flight.producer` 的全部读写均在 `lock` 监视器保护下完成，具有明确的同步先后序；`flight.task` 与 `flight.ownerCache` 保持 `volatile`。
- 探针 `benchmark/FlightRetentionProbe.java`（可通过 `bash benchmark/run-probes.sh --probe flightcache-retention` 复现，通过反射检查字段及有界 GC `WeakReference`）测得：

| 场景 | 历史改前（基线 `9f7aee2`）GC 保留 | 当前 `main` 字段状态 | 当前 `main` GC 保留 |
| --- | --- | --- | --- |
| `started_complete` | `3/3` | `flight/subscriber/prevOrValue/next = null`, `producer = null` | `0/3` |
| `joined_complete` | `3/3` | `flight/subscriber/prevOrValue/next = null`, `producer = null` | `0/3` |
| `cancelled` | `3/3` | `flight/subscriber/prevOrValue/next = null`, `producer = null` | `0/3` |
| `closed` | `2/2` | `flight/subscriber/prevOrValue/next = null`, `producer = null` | `0/2` |
| `poster_refused` | `3/3` | `flight/subscriber/prevOrValue/next = null`, `producer = null` | `0/3` |
| `ready` / `rejected_capacity` | `owner` 非空 | `owner = null`, `subscription = null` | — |

实测统计：`weak_total = 14`、`remaining_while_ticket_retained = 0`、`remaining_after_ticket_dropped = 0`、`violations = 0`（`RETENTION_PROBE_OK`）。

## 残余限制与适用范围说明

1. `STARTED` / `JOINED` 终态票据仍持有 `owner`（用于守住 `cancelAfterRefusedDeliveryStillTrue` 等既有契约），若调用方长期不释放该 `Ticket` 对象本身，仍会间接保留共享缓存。
2. 自定义非 `ThreadPoolExecutor` 执行器的待执行队列中，已取消的 `task` 仍会停留在队列中直至出队执行或被丢弃。
3. `close()` 与已抽取未投递任务之间仍存在极窄竞态（若 `close()` 发生在 `deliver()` 通过 `closed` 检查之后、执行回调之前，该次回调仍可能触发）。
4. 以上探针与 `TicketRetentionContractTest`、`FlightCacheContractTest`（含 `:core:contractStress`）均运行于宿主 JVM，真机 ART 内存回收行为须在设备侧单独观测。
