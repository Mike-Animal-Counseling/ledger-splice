# 系统架构

[English](architecture.md) · **简体中文**

LedgerSplice 以商户、账期和封账后的版本为一次对账边界。Spring Boot 服务在同一进程内接账、计算和提供运营工作台。PostgreSQL 保存业务结果以及跨进程恢复所需的状态。

![文件和 Stripe 打款明细进入收件目录。LedgerSplice 对账后把结果写入 PostgreSQL，并提供工作台、API 和 CSV 导出。](figures/architecture.zh-CN.svg)

实线表示从输入到结果的数据流，虚线表示可选的银行 HTTPS 请求与响应。Stripe 导入器通过文件接入，并用独立的平台账本核对打款净额。工作台与 API 由同一个 Spring Boot 进程提供。[Graphviz 源文件](figures/architecture.zh-CN.dot)

## 从封账到结果

1. 上游确定 `asOf`，提交带有来源行数、覆盖水位和 SHA-256 的清单。Stripe 导入器先读取一个自动打款批次的全部页，验证明细净额总和，再原子发布目录。日常服务只读收件目录。
2. `Intake` 轮询目录，`DeliveryExecutor` 根据部署配置投递任务。在途工作数达到上限时，执行器等待一个任务结束后才读取下个目录。并发单位是独立批次；单个批次的金额和分类规则在三种模式下相同。
3. 文件接入直接读取两侧字节。远程银行模式先由 PostgreSQL 分配限时所有权，再在事务外进行 HTTP 请求。429 的冷却时间在实例间共享。只有仍持有效租约的工作者能够提交。
4. `FeedReader` 检查字节摘要、行数、范围、事件一致性和可见时间。`Matching` 按交易键关联两侧，选择最新平台版本，给出主分类、迟到标志及计算依据。金额差等于平台毛额减银行净额再减手续费。
5. `RunStore` 在同一事务中写入三个原始输入、运行元数据和逐笔结果。工作台按批次读取已提交结果，操作员可以筛选异常、导出 CSV，或对远程接入任务执行取消和重新接入。

## 状态与恢复

| 情形 | 可见状态和后续动作 |
|---|---|
| 缺少文件或任一侧水位不足 | 投递显示 `WAITING`，下一轮扫描重新检查 |
| 银行请求可重试 | 银行任务从 `FETCHING` 进入 `RETRY`，到达下次可用时间后重新领取 |
| 所有者在处理时退出 | 新进程等待租约到期，同一版本可重新领取；旧令牌不能发布 |
| 不可恢复错误或耗尽预算 | 银行任务进入 `FAILED`，投递显示 `REJECTED`；操作员可在修复后重试 |
| 操作员取消 | 银行任务进入 `CANCELLED`，在途响应丧失提交资格 |
| 完整成功 | 银行任务进入 `DONE`，投递显示 `COMPLETED`，结果对读者同时可见 |
| 数据库连接耗尽 | 调用在池的获取时限内失败，扫描器下次重新尝试；事务尚未提交的批次不会出现在结果列表 |

重放时，服务比较投递 ID 与清单哈希。原版本的重投复用既有结果，更正使用新 ID 保留两个快照。对账分类是一份不可变的审计记录；目前的取消和重试针对账单接入任务。默认运行面向单团队、一个可信网关。[执行与存储决策](decisions/0001-reconciliation.zh-CN.md) · [接入契约与运维](operations.zh-CN.md)

## 对账规则与输入限制

同一来源的相同事件折叠为一条记录。同一事件 ID 出现冲突时，整次投递被拒绝。平台侧采用快照截止时间前可见的最高版本。对双方业务键取并集，依次判定重复、缺平台记录、状态冲突、待结算或缺银行记录、币种冲突、金额差异和匹配。超过到期时间的已结算记录会标记迟到。金额使用整数最小货币单位，差额保留任意精度。

每份 CSV 最多 20,000 行、8 MiB。结算日历支持渠道时区、结算截止时间和节假日。顺序执行、固定线程池和受限虚拟线程采用同一套对账规则。[结算日历](operations.zh-CN.md#结算日历) · [性能实验](load-study.zh-CN.md)

## 开发者入口

| 关注点 | 实现 |
|---|---|
| 批次调度与上限 | [Intake](../src/main/java/io/ledgersplice/Intake.java)、[DeliveryExecutor](../src/main/java/io/ledgersplice/DeliveryExecutor.java) |
| 租约、重试和冷却 | [BankJobs](../src/main/java/io/ledgersplice/BankJobs.java)、[BankClient](../src/main/java/io/ledgersplice/BankClient.java) |
| 业务规则与原子发布 | [Matching](../src/main/java/io/ledgersplice/Matching.java)、[RunStore](../src/main/java/io/ledgersplice/RunStore.java) |
| 运营界面与 API | [页面](../src/main/resources/templates)、[API](../src/main/java/io/ledgersplice/Api.java) |
| 同库 SQL 对照 | [FULL JOIN 基线](../src/main/resources/sql/baseline.sql) |
