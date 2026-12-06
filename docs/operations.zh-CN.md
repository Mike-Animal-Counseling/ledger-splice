# 日常运行与恢复

[English](operations.md) · **简体中文**

一个实例面向同一运营团队和一个可信银行来源。独立商户团队应按访问边界分开部署。数据库保存原始账单和逐笔证据，备份、日志、密钥和数据保留期由运营方管理。

## 启动日常服务

在仓库根目录运行 `./ledger daily`，需要 Docker Compose v2、POSIX shell 和 OpenSSL。打开[工作台](http://127.0.0.1:8091)，用账号 `operator` 和 `.local/daily.env` 中的 `OPERATOR_PASSWORD` 登录。用 `./ledger daily status` 查看服务，`./ledger daily logs` 查看日志，`./ledger daily stop` 停止服务并保留数据库。演示和日常模式各有一套凭据及数据卷。首次构建会下载 Maven 依赖和 Java 镜像。

Compose 将工作台绑定在本机，PostgreSQL 留在内部网络，应用通过非超级用户角色连接。对团队开放前，按部署环境配置 TLS、操作员身份、密钥轮换、备份、保留周期和告警。

## 接入协议

将每个封账快照投递到 `inbox/<datasetId>/`。目录名须与全局唯一的批次 ID 一致。文件模式接收 `platform.csv`、`bank.csv` 和 `manifest.json`。先写临时文件再原子重命名，最后发布清单。容器 UID 10001 需要目录遍历和读取权限，真实账单用专用组或 ACL 授权。

清单声明双方行数、SHA-256、完整性、覆盖截止时间、时区、金额精度和规则版本。零行封账也须提交带表头的 CSV 和零行清单。未到齐时显示 `WAITING`。校验失败时显示 `REJECTED`，之后的扫描可以重新检查。对账完成后可移出投递目录，PostgreSQL 会保留快照及结果。更正账单按新批次 ID 投递。[输入样例](../src/main/resources/demo-v1)

HTTP 模式由上游投递 `platform.csv` 和双方封账的 `manifest.json`。服务从 `BANK_BASE_URL` 下获取 `statements/{datasetId}/bank.csv`，响应为完整的 UTF-8 CSV。清单的 SHA-256 和行数绑定银行版本。投递目录须保留至处理完成。

真实渠道需要提供可映射到这个协议的导出或网关，并核定字段、时区、费额、清算状态和封账信号。URL 由部署方配置。可通过环境提供 Bearer token，客户端仅在 HTTPS 上发送。无凭据的本机回环 HTTP 可用于测试，跳转按终态错误处理。

| 变量 | 默认值 | 含义 |
|---|---|---|
| `INBOX_PATH` | `./inbox` | 只读挂载到服务内的主机目录 |
| `BANK_BASE_URL`、`BANK_TOKEN` | 空 | 每个部署对应一个银行来源；URL 为空时读文件 |
| `LEDGER_STRATEGY` | SEQUENTIAL | SEQUENTIAL、FIXED 或 VIRTUAL；调度单位是一个封账批次 |
| `LEDGER_CONCURRENCY` | 2 | 单实例最多同时处理 1–8 个批次；容量随批次行数与可用堆内存实测 |
| `BANK_TIMEOUT_SECONDS` | 10 | 包括接收响应体的单次请求时限 |
| `BANK_MAX_ATTEMPTS` | 5 | 自动拉取总尝试数，重启后继续计数 |
| `BANK_DEADLINE_SECONDS` | 900 | 从首次领取起的总期限 |
| `BANK_LEASE_SECONDS` | 请求时限 + 60 秒 | 覆盖获取、校验和匹配；必须长于单次超时 |
| `POLL_MS` | 15000 | 一轮扫描完成至下一轮的间隔 |

未发布或暂时不可用的 HTTP 404、408、429、500、502、503、504 以及网络错误在预算内退避重试。下次允许时间落盘，调度器在之后的扫描考虑该批次。429 同时写入该部署共享的银行冷却窗口，已在途请求可以自行完成。上游超长等待最多记录约一天，本批次无法在期限内完成时进入 FAILED。

接入详情会显示银行任务状态和尝试次数。工作台支持取消正在拉取或等待中的任务，也支持恢复 FAILED 或 CANCELLED 的原版本。操作通过已认证会话和 Spring Security CSRF 表单提交。重新接入会重建尝试预算；历史状态转换保存在 `bank_job_event`。每次领取获得新的所有权标识，迟到的旧响应无法提交。数据库事务同时提交原始输入、结果、审计事件与成功状态。进程在事务前退出后，可在租约到期时重新拉取。

## 结算日历

原清单 schemaVersion 1 采用 UTC 交易时间加 24 小时。schemaVersion 2 可指定渠道版本、IANA 时区及工作日截止点。以下字段与原有快照、币种、双侧清单字段合并使用。

```json
{
  "schemaVersion": 2,
  "scope": {"merchantId": "shop-a", "businessDate": "2026-03-06", "timezone": "America/New_York"},
  "calendarVersion": "partner-us-2026-v1",
  "settlementCalendar": {
    "validFrom": "2026-01-01", "validThrough": "2026-12-31",
    "businessDays": 1, "cutoff": "17:00:00", "holidays": ["2026-03-09"]
  }
}
```

示例节假日是合成数据。计算从交易当地日期的次日起数，跳过周六、周日和清单内假日。截止时刻按该日的当地时区转换为 UTC。夏令时重叠采用较早偏移，跳时采用 Java 的前移规则。超出日历有效范围的计算会拒绝投递。

## 观测与排障

- `GET /actuator/health/readiness` 检查服务、数据库与收件目录。公网入口需要 TLS，管理端点和数据库应置于受控网络。
- `GET /actuator/prometheus` 需要运营凭据。采集 `ledger_intake_waiting`、`ledger_intake_rejected`、`ledger_intake_oldest_wait_seconds` 和 `ledger_intake_sample_timestamp_seconds`。最老等待时间从最近一次状态或原因变更开始计算。若采样时间停止推进，应先检查数据库及采集器。
- `ledger_bank_request_seconds_*` 按 success / error 记录请求数量和耗时。结合 HikariCP、JVM 和 HTTP 指标定位瓶颈。告警阈值需结合出账 SLA 和实测流量设定。
- 账期整批从未投递时，由上游封账排期监控发现。出现 WAITING 先核对覆盖水位和源文件，REJECTED 检查校验和与字段；修复渠道配置后通过工作台重试。审计接口 `GET /api/v1/ingestions/{id}/events?page=0` 返回最新的 50 个银行事件。
- 完成批次可按分类导出 RFC 4180 CSV。导出使用游标分批读取，文本列对电子表格公式起始字符做了处理。金额差额保持数值。

## 工作台和 API

| 入口 | 用途 |
|---|---|
| `GET /`、`GET /runs/{id}` | 工作台、最近投递和逐笔证据 |
| `GET /api/v1/ingestions`、`GET /api/v1/runs` | 投递与批次列表，页码从 0 开始，每页 50 条 |
| `GET /api/v1/runs/{id}` | 快照信息和各分类总数 |
| `GET /api/v1/runs/{id}/items?category=AMOUNT_MISMATCH&page=0` | 逐笔结果分页，可按分类筛选 |
| `GET /api/v1/runs/{id}/report.csv` | CSV 导出，可按分类筛选 |
| `GET /api/v1/ingestions/{id}/events` | 银行接入尝试、取消和恢复记录 |
| `GET /actuator/health/readiness` | 服务、数据库和收件目录的就绪状态 |
| `GET /actuator/metrics`、`GET /actuator/prometheus` | 需认证的 JVM、HTTP 与数据库连接池指标 |

工作台会保存语言选择。JSON API 和 CSV 导出使用英文字段名和分类代码。

## 备份演练

```sh
python3 ops/backup.py create .local/settlement.dump --mode daily
python3 ops/backup.py verify .local/settlement.dump --mode daily
```

创建阶段校验归档目录并以独占路径发布。验证阶段新建随机命名的独立数据库，在一个事务中恢复，逐批核对结果计数、原清单和双侧 CSV 哈希，随后释放临时库。执行前应预留一个完整副本的磁盘空间。按部署的 RPO/RTO 配置异机加密备份、保留和恢复权限。迁移前先完成备份演练，回退按已验证的旧版本镜像与备份配套执行。
