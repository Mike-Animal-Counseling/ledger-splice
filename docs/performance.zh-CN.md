# 本机银行 I/O 对照实验

[English](performance.md) · **简体中文**

扩展实验覆盖 10 ms 至 2 s 延迟、并发上限、CPU 亲和性、连接池饱和以及两个 JDK 的 pinning 复现。[新实验与原始记录](load-study.zh-CN.md)

同一份 12 键夹具通过本机 HTTP 服务提供，服务端对每次请求注入 50 ms 固定延迟。客户端走项目实际使用的 HTTP 客户端、CSV 校验、匹配器和批次执行器。每轮处理 24 个独立账单，每种策略预热一轮后正式测量五轮，并轮换执行顺序。固定池和虚拟线程均限制为四个在途批次。每个响应的逐笔结果都与固定基线一致。

| JDK | 策略 | 批次/秒中位数 | 五轮最小–最大 | 每轮任务 P95 的中位数 |
|---|---|---:|---:|---:|
| 21 | 顺序 | 18.25 | 17.30–18.67 | 57.25 ms |
| 21 | 固定池 | 70.99 | 68.76–73.09 | 57.86 ms |
| 21 | 虚拟线程 | 66.12 | 63.38–71.90 | 63.68 ms |
| 25 | 顺序 | 18.44 | 18.22–18.80 | 56.40 ms |
| 25 | 固定池 | 69.68 | 65.06–73.06 | 61.30 ms |
| 25 | 虚拟线程 | 70.99 | 63.52–73.82 | 59.59 ms |

被测代码版本为 `78c3ba2`。CPU 型号 AMD EPYC 9V74，容器 CPU 配额相当于 2 核，内存上限 8 GiB。客户端配置 256 MiB 堆、2 个可用处理器，两个 JVM 分别是 OpenJDK 21.0.13 和 Temurin 25.0.5.1。客户端和 Mock Bank 共用主机。原始逐轮采样含 CPU、GC、堆、P50/P95/P99、错误数和结果摘要。[Java 21 原始数据](../benchmarks/results/jdk21-50ms.jsonl) · [Java 25 原始数据](../benchmarks/results/jdk25-50ms.jsonl)

### 等待发生在哪里

Java 25 录制中有 1,514 个 ThreadPark 事件。按栈上最靠近采样点的项目方法归类，288 个落在 `BankClient.fetch`，76 个落在 `DeliveryExecutor.dispatch`。串行批次约每 54 ms 完成一次，与注入的 50 ms 银行延迟接近。将并行度提高到四后，两种线程模型都能重叠等待；在这台机器和这个并行度下，两者的五轮吞吐区间重叠。两份录制中的 VirtualThreadPinned 均为零。这里的采样不足以评价其他负载下的锁竞争或 JDK 版本优劣。

任务延迟从工作线程开始处理至匹配完成，吞吐按整轮墙钟时间计算。此实验排除了 PostgreSQL 提交、生产网络和真实银行限额。实际部署应把数据库写入、上游出账节奏、错误预算和排队时间一并纳入容量验收。

### 复现

```sh
python3 benchmarks/mock_bank.py --port 18088 --delay-ms 50
# 在另一终端，以项目支持的 JDK 编译测试类，可用 JAVA_BIN 选择运行 JVM。
JAVA_BIN=/path/to/jdk21/bin/java benchmarks/study.sh target/study21
JAVA_BIN=/path/to/jdk25/bin/java benchmarks/study.sh target/study25
jfr summary target/study25/io.jfr
jfr print --events jdk.ThreadPark --stack-depth 24 target/study25/io.jfr
```

可调节 `BATCHES`、`REPEATS` 和 `CONCURRENCY`。Mock Bank 支持固定延迟、带种子的抖动、前几次 429/503、Retry-After 和并发上限。故障注入用于恢复验收；性能运行器遇到错误会中止该轮。

同库对照在规范化快照上执行 PostgreSQL FULL JOIN。单独测量时应分别记录导入时间和查询时间。集成测试逐键比对 SQL 与 Java 的分类、差额和迟到标记；SQL 文件内的日历为 v1。[SQL 对照查询](../src/main/resources/sql/baseline.sql)

### 10,000 键的同库结果

使用种子 41 生成一个含 10,000 个业务键的 v1 账期，先预热一次，再在 PostgreSQL 17.12 上测量五轮。每轮建临时表并通过 JDBC 批量装入已校验记录，装入阶段中位数为 163.0 ms。FULL JOIN 匹配、排序并读回全部行的中位数为 52.5 ms。五轮的全部业务键、分类、差额及迟到标记都与 Java 结果一致。此计时范围从建表开始，不含输入文件读取、容器启动和生产批次写回。[五轮原始采样](../benchmarks/results/postgresql-10k.json)

```sh
python3 benchmarks/generate.py target/sql-10k --keys 10000 --seed 41
benchmarks/sql.sh target/sql-10k target/sql-10k-results.json
```
