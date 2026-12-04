# 日常运行与恢复

[English](operations.md) · **简体中文**

一个实例面向同一运营团队和一个可信银行来源。独立商户团队应按访问边界分开部署。数据库保存原始账单和逐笔证据，备份、日志、密钥和数据保留期由运营方管理。

## 接入协议

文件模式使用 README 中的三份输入。HTTP 模式由上游将 `platform.csv` 和双方封账的 `manifest.json` 投递到收件目录。服务自动从配置的 `BANK_BASE_URL` 下获取 `statements/{datasetId}/bank.csv`，响应为完整的 UTF-8 CSV。发布方写入的 SHA-256 和行数绑定银行版本；发生更正时使用新的 datasetId。投递方应保留目录至批次完成。仅有银行侧单笔交易的情况通过双方业务键的并集识别。

真实渠道需要提供可映射到这个协议的导出或网关，并核定字段、时区、费额、清算状态和封账信号。URL 由部署方配置。可通过环境提供 Bearer token，客户端仅在 HTTPS 上发送。无凭据的本机回环 HTTP 可用于测试，跳转按终态错误处理。

| 变量 | 默认值 | 含义 |
|---|---|---|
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

## 备份演练

```sh
python3 ops/backup.py create .local/settlement.dump --mode daily
python3 ops/backup.py verify .local/settlement.dump --mode daily
```

创建阶段校验归档目录并以独占路径发布。验证阶段新建随机命名的独立数据库，在一个事务中恢复，逐批核对结果计数、原清单和双侧 CSV 哈希，随后释放临时库。执行前应预留一个完整副本的磁盘空间。按部署的 RPO/RTO 配置异机加密备份、保留和恢复权限。迁移前先完成备份演练，回退按已验证的旧版本镜像与备份配套执行。
