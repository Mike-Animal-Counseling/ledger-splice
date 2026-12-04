# 并发、背压与 JVM 实验

[English](load-study.md) · **简体中文**

同一套远程账单下，吞吐最先受到银行响应时长和允许在途数的限制。把工作移到已经解析好的内存记录后，每核能完成的匹配数和字符串构造成本变得可测。本文分别给出 HTTP、CPU、数据库和虚拟线程运行时四类实验。业务正确性另有逐键验收。[验收记录](acceptance.zh-CN.md)

## 实验环境与测量边界

Debian 13，AMD EPYC 9V74，容器 CPU 配额等于 2 核，内存上限 8 GiB。JVM 为 OpenJDK 21.0.13 和 Temurin 25.0.5.1。HTTP 客户端与 Mock Bank 在同一主机，JVM 堆上限 256 MiB，使用 JFR profile。CPU 匹配实验使用 384 MiB 固定堆、Linux CPU 亲和性和相应 JVM 处理器数。PostgreSQL 17 连接池实验在独立 Testcontainers 实例运行。

I/O 曲线使用 `8c0efe6` 的业务实现；匹配器优化与资源实验见 `4e398ad`。所有吞吐均为墙钟时间测得的完成数。正式轮次之前有预热，固定池和虚拟线程使用相同的在途预算。小样本的 P99 近似本轮最大值。公开数据集为合成数据，主机共用、JIT、GC 和采样均会引入波动。目标商户的生产 SLA 应单独测量。

## 银行延迟曲线

每轮 8 个独立批次，每批 12 个业务键。1 轮预热，3 轮测量，策略顺序轮换。下表为批次/秒中位数。图中的阴影表示三轮的最小值到最大值。每次响应均完成 HTTP、CSV 校验与匹配，再与预期逐笔比较；计时不含数据库提交。

| 固定延迟 | JDK 21 顺序 | JDK 21 固定池 | JDK 21 虚拟线程 | JDK 25 顺序 | JDK 25 固定池 | JDK 25 虚拟线程 |
|---|---:|---:|---:|---:|---:|---:|
| 10 ms | 68.25 | 200.78 | 207.59 | 71.66 | 208.76 | 214.31 |
| 50 ms | 17.73 | 65.67 | 65.98 | 17.85 | 67.00 | 66.43 |
| 200 ms | 4.76 | 19.02 | 19.00 | 4.82 | 18.92 | 19.05 |
| 2,000 ms | 0.50 | 1.98 | 1.99 | 0.50 | 1.99 | 1.99 |

![相同在途预算下，两个 JDK 的三种策略随银行延迟增加而下降的吞吐曲线](figures/io-latency.png)

在 2 秒延迟下，四个在途请求的理论上限约为每秒两批，两个并行策略均接近这个上限。切换线程模型带来的差异小于调整并行度带来的差异。原始记录含逐轮任务 P50/P95/P99、处理器时间、堆用量、GC 时间、错误数和结果摘要。另一次 200 ms、并发 4 的复测读取 Linux VmHWM，Java 21 / 25 的进程峰值 RSS 分别为 156.0 / 156.1 MiB；采样时已用堆的最大值分别为 68.2 / 51.4 MiB。[延迟曲线原始记录](../benchmarks/results/release/io.jsonl) · [内存复测](../benchmarks/results/release/memory.jsonl)

### 固定池大小与虚拟线程在途数

保持 Java 25、200 ms、8 批、3 轮、两核配额不变，逐次调整固定池大小和虚拟线程在途数，两者取相同值。

| 允许在途数 | 1 | 2 | 4 | 8 |
|---|---:|---:|---:|---:|
| 固定池，批次/秒 | 4.75 | 9.64 | 19.14 | 36.59 |
| 虚拟线程，批次/秒 | 4.80 | 9.38 | 19.21 | 37.52 |

每轮最多只有八个批次，八个名额刚好能让整轮一次投递。在更高并发下的内存和线程成本不在这组测量范围。[各配置逐轮记录](../benchmarks/results/release/worker-sweep.jsonl)

### 银行限流与首次请求延迟

用生产 HTTP 客户端访问 2 个并发名额、固定延迟 100 ms 的本地银行。Java 25 虚拟线程每轮投递 16 个批次，预热一次后测五轮，每轮交换两种配置的执行顺序。在途数为 8 时，80 次首次尝试中有 66 次收到 HTTP 429；在途数为 2 时，80 次全部成功。逐轮首次请求 P99 的中位数分别为 1,135.1 ms 与 110.7 ms。前者包括本机监听及连接排队，两组均不包含生产重试等待；单独的集成测试验证 Retry-After 和共享冷却。[首次尝试原始记录](../benchmarks/results/release/bank-pressure.jsonl)

## 数据库连接不够时

在 HikariCP 中预建 2 条连接，获取时限 250 ms。每个请求在 PostgreSQL 执行 `pg_sleep(0.15)` 模拟持有连接的慢查询，校验返回的任务 ID。对 2 和 8 个在途任务各测 5 轮，每轮 16 次，交替运行并在每轮结束后验证还能取得有效连接。

| 在途数 | 超时 / 获取次数 | 获取等待 P95 中位数 | 每秒成功数中位数 |
|---|---:|---:|---:|
| 8 | 40 / 80 | 251.41 ms | 13.17 |
| 2 | 0 / 80 | 0.11 ms | 13.05 |

收紧准入把等待移到执行器读取下一个任务之前，避免占满连接获取队列。每秒成功数基本持平，拒绝数实际下降。本实验故意选取短时限放大现象。日常服务默认池上限为 6、获取时限 5 秒，HTTP 等待期间不会占用数据库连接。另一个集成测试占满真实服务的连接池，检查失败期间没有半成品、释放连接后再次扫描只生成一个批次。[原始连接池数据](../benchmarks/results/release/pool.json)

## CPU 匹配热点与改动回归

对种子 41 生成的 10,000 键账单，在计时前解析 CSV 并核对独立预期。每轮用相同输入执行 16 次完整匹配；计时含生成解释文字和等待所有工作结束。每种策略预热 3 轮，测量 5 轮。通过 `taskset` 分别限于 1 或 2 个逻辑 CPU。每个计时轮之后再核对完整结果，两版四组配置的输出摘要完全相同。

| 可用 CPU | 匹配器 | 顺序 | 固定池 | 虚拟线程 |
|---|---|---:|---:|---:|
| 1 | 原版 | 616.3 | 617.4 | 565.3 |
| 1 | 改动后 | 880.1 | 1,014.6 | 1,050.2 |
| 2 | 原版 | 918.9 | 1,376.1 | 1,375.7 |
| 2 | 改动后 | 1,181.2 | 2,047.2 | 2,166.7 |

单位为千业务键/秒的中位数，仅适用于内存匹配。结果保留了分配、编译和垃圾回收开销。原版双核录制的 432 个匹配调用栈采样中，97 个经过 `Formatter`，111 个经过流处理。查看匹配代码可见，已匹配的每一笔都解析格式字符串，只有一个平台候选版本时也要建流并过滤。改动后直接拼接明确的整数证据字段，对零个或一个候选版本走直接路径，多版本仍按最高版本及并列规则处理。改动后 313 个匹配栈采样中，经过 `Formatter` 的为 0，经过流处理的为 69。栈分类可重叠；只比较采样数不能换算绝对耗时。双核顺序中位吞吐从 918.9 提升到 1,181.2 千键/秒。树结构和分组仍占用 CPU。[全部匹配采样](../benchmarks/results/release/cpu.jsonl) · [栈计数](../benchmarks/results/release/cpu-stacks.json) · [可打开的 JFR 录制](../benchmarks/results/release/profiles)

## Java 21 与 25 的 carrier pinning

专门的运行时实验限定一个 carrier，在 8 个虚拟线程各自独立的锁内阻塞 50 ms。相互独立的锁排除了多个任务竞争同一把锁的影响。每组预热 1 轮，测量 3 轮；事件数包含预热，阈值 1 ms。

| JDK | 锁 | 三轮耗时中位数 | VirtualThreadPinned 事件 |
|---|---|---:|---:|
| 21 | synchronized | 402.9 ms | 32 |
| 21 | ReentrantLock | 51.0 ms | 0 |
| 25 | synchronized | 50.7 ms | 0 |
| 25 | ReentrantLock | 51.8 ms | 0 |

Java 21 的事件栈落在持有 monitor 时的 `Thread.sleep`。Java 25 同一代码在一次等待周期左右结束，符合 JEP 491 对 monitor 的改进。银行 HTTP 工作负载的早期录制中两版均未观察到 pinning。此受控复现说明其触发条件，不能用来解释所有远程对账延迟。[JEP 491](https://openjdk.org/jeps/491) · [各轮数值](../benchmarks/results/release/pin.json) · [事件录制](../benchmarks/results/release/profiles/pin21.jfr)

![从 Java 21 JFR 录制抽取的首个 VirtualThreadPinned 事件和业务调用栈](figures/jfr-pinned.png)

## 复现

以下命令在仓库根目录运行。CPU 实验需要 Linux、至少两个可用逻辑 CPU、Python 3、Docker 和两个 JDK。编译使用 JDK 25。请为 PostgreSQL Testcontainers 预留本地镜像和临时卷空间。

```sh
export JDK25=/path/to/jdk25
export JAVA21=/path/to/jdk21/bin/java
export JAVA_HOME="$JDK25"
export PATH="$JAVA_HOME/bin:$PATH"
python3 benchmarks/matrix.py target/curve --java "$JAVA21" "$JDK25/bin/java"
for cap in 1 2 4 8; do
  python3 benchmarks/matrix.py target/sweep --java "$JDK25/bin/java" --delays 200 --concurrency "$cap"
done
benchmarks/resources.sh target/resource-study
JAVA_BIN="$JDK25/bin/java" benchmarks/bank-pressure.sh target/bank-pressure.jsonl
jfr view hot-methods target/resource-study/cpu-original-2.jfr
jfr print --events jdk.VirtualThreadPinned target/resource-study/pin-21-monitor.jfr
```

`resources.sh` 从 Git 提交 `8c0efe6` 编译原匹配器，与当前版共用相同驱动、测试输入和 JVM 参数。需要包含该提交的历史记录。对照 SQL 的导入与执行范围、原始 50 ms 五轮基线和 JFR 等待栈另见[早期实验报告](performance.zh-CN.md)。
