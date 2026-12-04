# LedgerSplice

[English](README.md) · **简体中文**

LedgerSplice 把平台账本与银行清算账单按商户、账期及固定水位对账。收到完整输入后自动生成批次，操作员可以通过中英文工作台或 JSON API 查看每笔差异和计算依据。

**项目实测**　Java 25、本机银行固定 200 ms 延迟、8 个批次、3 轮中位数：顺序 4.82 批/秒，四线程固定池 18.92，四个在途虚拟线程 19.05。已在 10,000 个合成交易键上核对逐笔分类、金额差和迟到标志。[负载曲线、JFR 和实验条件](docs/load-study.zh-CN.md)

## 系统架构

![LedgerSplice 系统架构：文件与 Stripe 输入、受限并发的 Java 服务、银行 HTTP、PostgreSQL 和运营工作台](docs/figures/architecture.zh-CN.svg)

后台按批次拉取并匹配；运营人员在工作台查看证据、导出差异、恢复失败的银行任务。银行网络请求在数据库事务外执行，提交时校验租约，避免重启后重复发布。[架构说明与状态流转](docs/architecture.zh-CN.md) · [架构决策记录](docs/decisions/0001-reconciliation.zh-CN.md)

## 启动

需要 Docker Compose v2、POSIX shell 和 OpenSSL。Stripe 导入命令和完整验收还需 Python 3.11+。首次构建会下载 Maven 依赖及 Java 镜像。

| 用途 | 命令 | 本机工作台 | 输入 |
|---|---|---|---|
| 演示 | `./ledger demo` | http://127.0.0.1:8090 | 自动读取内置合成账单 |
| 日常 | `./ledger daily` | http://127.0.0.1:8091 | 每 15 秒扫描只读挂载的 `inbox/` |

工作台默认使用英语。点击页头的 **简体中文** 或 **English** 可以切换，浏览器会记住选择。API 和 CSV 保持原有的英文枚举和字段。

登录名为 `operator`，密码在首次启动生成的 `.local/demo.env` 或 `.local/daily.env` 的 `OPERATOR_PASSWORD` 中。两种模式各自使用 PostgreSQL 数据卷和凭据。`./ledger daily status` 查看健康状态，`./ledger daily logs` 查看接入日志，`./ledger daily stop` 停止服务并保留数据。日常模式使用 `INBOX_PATH` 可指定其他目录，使用 `POLL_MS` 可调整轮询间隔。

演示启动后打开首个 `demo-v1` 批次。12 个业务键中有 5 笔匹配，另外 7 种主分类各 1 笔。筛选 `AMOUNT_MISMATCH`，交易 T04 的毛额为 10,000，银行净额 9,600，手续费 300，差额为 100 个最小货币单位。T09 是同一事件重投，T05 是不同清算记录重复入账。

## 日常账单如何进入系统

由上游导出器或文件同步作业把账单投递到 `inbox/<datasetId>/`。每个目录对应一个商户的一个账期版本。目录名与清单 ID 必须一致，在服务内全局唯一。服务自动完成校验、匹配与提交。支持双侧文件投递，也支持平台清单触发后自动从银行 HTTPS 接口拉取账单。具体银行需要提供匹配该契约的网关或导出。

1. 写入 `platform.csv` 和 `bank.csv`。先写临时文件再原子重命名，最后以同样方式发布 `manifest.json`。目录与文件需要让容器 UID 10001 具备遍历和只读权限。真实账单使用目录 ACL 或专用组来授予读取权限。
2. 清单声明双方行数、SHA-256、完整性、覆盖截止时间、时区、金额精度和规则。只有两侧都就绪才开始匹配。未到齐显示 `WAITING`，格式或校验失败显示 `REJECTED`，下次轮询会重新检查。零行封账须提交只有表头的 CSV 及对应的零行清单。
3. 已提交的输入版本固定。更正账单请使用新目录及新 `datasetId`。事务原子保存输入字节、快照与逐笔结果。进程中途退出后下次扫描可重试；多个实例竞争相同版本时由 PostgreSQL 唯一约束保证只产生一个批次。
4. 核对完成后可将已提交目录移出轮询目录，数据库继续保存审计记录。接入记录保存各投递最近一次可观察状态。

使用合成文件试验日常路径，可执行以下命令。

```sh
mkdir -p inbox/demo-v1
install -m 644 src/main/resources/demo-v1/platform.csv inbox/demo-v1/platform.csv
install -m 644 src/main/resources/demo-v1/manifest.json inbox/demo-v1/manifest.json
# 此时页面显示等待银行文件，再交付银行账单。
install -m 644 src/main/resources/demo-v1/bank.csv inbox/demo-v1/bank.csv
```

[完整示例清单和 CSV](src/main/resources/demo-v1) · [逐笔验收答案](src/test/resources/expected.csv)

## 规则及容量

同一来源的相同事件 ID 和相同内容折叠；同 ID 冲突使整次投递被拒绝。平台侧取快照基准时间之前可见的最高版本。两侧业务键取并集，依次判定重复、缺平台、状态冲突、待结算或缺银行、币种冲突、金额差异和匹配。已结算记录超过到期时刻加上迟到标记。金额以整数最小货币单位解析，差额使用任意精度整数。

每份 CSV 最多 20,000 行、8 MiB。清单 v1 使用 UTC 加 24 小时，v2 可指定渠道工作日、结算截止时间、时区和节假日。批次可以顺序执行，也可使用固定线程池或虚拟线程；在途批次数可配置。每个批次的结果与原始输入在同一数据库事务提交。拆分清算、实际渠道的字段映射和组织身份系统需按上线场景确认。[远程接入、重试和工作日历配置](docs/operations.zh-CN.md)

已在 Java 21 和 25 运行可复现的同机 HTTP 实验，并对照 PostgreSQL 同库匹配结果。完整记录包含样本数、吞吐范围和 JFR 等待事件。[性能实验与原始数据](docs/performance.zh-CN.md)

## 查询与运维

| 入口 | 用途 |
|---|---|
| `GET /`、`GET /runs/{id}` | 批次、最近接入、分类筛选、金额及证据 |
| `GET /api/v1/ingestions`、`GET /api/v1/runs` | 分页列表，页码从 0 开始，每页 50 条 |
| `GET /api/v1/runs/{id}` | 运行信息、各分类总数 |
| `GET /api/v1/runs/{id}/items?category=AMOUNT_MISMATCH&page=0` | 逐笔结果，可选分类 |
| `GET /actuator/health/readiness` | 进程、数据库及收件目录的就绪探针 |
| `GET /api/v1/runs/{id}/report.csv` | 可按分类过滤的逐笔 CSV 导出 |
| `GET /api/v1/ingestions/{id}/events` | 银行接入尝试、取消和恢复历史 |
| `GET /actuator/metrics`、`GET /actuator/prometheus` | 已认证的 JVM、HTTP 与连接池指标 |

Compose 只发布本机应用端口，数据库留在内部网络，应用使用非超级用户角色。对团队开放时在入口终止 TLS，并按部署环境配置身份管理、密钥轮换、备份、保留周期及告警。监控就绪探针、接入状态和超预期未到达的账期；整个账期完全未投递时需要由上游排期或外部监控发现。

使用 `python3 ops/backup.py create .local/settlement.dump` 创建日常库私有备份，使用 `python3 ops/backup.py verify .local/settlement.dump` 在独立临时库中还原并核对账单哈希和逐批结果数。[维护与恢复手册](docs/operations.zh-CN.md)

## 开发和验证

Java 25 为主运行环境，构建产物兼容 Java 21。Spring Boot 4、PostgreSQL 17、Flyway 与 JDBC。运行完整验证需要 JDK 21+ 和可用的 Docker daemon。

```sh
./mvnw verify
python3 -m unittest discover -s adapters/stripe/tests
python3 benchmarks/test_mock_bank.py
```

单元测试逐行对照固定验收答案。Testcontainers 集成测试使用 PostgreSQL 验证完整与空账单、并发重投、等待补齐、事务回滚、重新发布更正版以及带认证的 HTTP / HTML 入口。

启动脚本发现本机 JDK 21+ 时会用 Maven Wrapper 从源码构建，再打包运行镜像。只有 Docker 时由多阶段镜像完成编译。可在开发机或 CI 先执行 `./mvnw verify`，再通过 `LEDGER_BUILD_TARGET=prebuilt ./ledger demo` 把已验证的 JAR 打包到同一 Java 25 运行镜像。

快速验证银行断连和限流可直接运行 `python3 benchmarks/test_mock_bank.py`，约两秒结束。小型 HTTP 压测可运行 `python3 benchmarks/matrix.py target/quick --java "$JAVA_HOME/bin/java" --delays 50 --batches 4 --repeats 2`，生成逐轮 JSONL 和 JFR。

[交付验收记录与复跑步骤](docs/acceptance.zh-CN.md)

## Stripe Sandbox 商户结算

运行 `./ledger stripe example` 和 `./ledger daily` 可用随仓库提供的两页样例核对收款、手续费与退款。用自己的测试账号时，`./ledger stripe import` 可拉取指定打款批次，`./ledger stripe sync` 可接入平台的封账队列。[沙箱接入与核对口径](docs/stripe-sandbox.zh-CN.md)


## 贡献与许可

本项目的原创代码及文档以 MIT 许可证发布。使用、修改和分发时请保留版权与许可声明。[MIT License](LICENSE) · [贡献指南](CONTRIBUTING.zh-CN.md) · [安全报告](SECURITY.zh-CN.md)

随仓库分发的 Maven Wrapper 脚本沿用 Apache License 2.0。第三方运行依赖按各自许可证分发。[Wrapper 许可](licenses/maven-wrapper-LICENSE.txt) · [第三方声明](licenses/maven-wrapper-NOTICE.txt)
