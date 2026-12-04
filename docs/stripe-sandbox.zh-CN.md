# 用 Stripe 沙箱核对商户结算

[English](stripe-sandbox.md) · **简体中文**

适配器读取一个自动打款批次及其全部余额明细，把它们与平台独立提供的账本放进 LedgerSplice 的收件目录。服务按原有扫描周期入库，工作台、API 和 CSV 都能查看结果。使用 Python 3.11+ 标准库。日常服务使用文件接入模式（`BANK_BASE_URL` 留空）。如果服务修改过 `INBOX_PATH`，请将同一宿主机目录传给导入命令的 `--inbox`。

## 无账号验收

在仓库目录执行以下命令。

```sh
./ledger stripe example
./ledger daily
```

工作台中打开 `stripe-example-po_Example`。样例的两页 JSON 由项目提供，在本地重放。两条平台记录在独立 CSV 中。预期 `ch_Example` 的总额为 10,000 美分，手续费 300，净额 9,700。`re_Example` 的总额和净额均为 −2,000。两笔各自的对账差额为零，打款金额为 7,700 美分。再次运行会核验已发布内容。可用 `--inbox` 指向临时目录单独检查输出。

## 使用自己的沙箱

1. 给导入进程设置环境变量 `STRIPE_TEST_KEY`。仅支持测试密钥，优先选择对 Payouts 和 Balance Transactions 有读权限的受限测试密钥。客户端仅向 `api.stripe.com` 发 GET 请求，固定使用 API 版本 `2024-06-20`，拒绝重定向。
2. 从该账户的沙箱选择一个已支付、自动打款、`reconciliation_status=completed` 的批次。需要有待核对的测试交易。手工创建的 payout 无法通过 Stripe 的 payout 过滤器还原组成交易。Stripe 的批次就绪事件名为 `payout.reconciliation_completed`。[Stripe 打款对账文档](https://docs.stripe.com/payouts/reconciliation)
3. 让平台针对这个 payout 导出已封账的 `platform.csv` 和 `request.json` 到同一个目录。两份文件的格式可参考 [平台侧样例](../adapters/stripe/example/request.json)。`platformSHA256` 和 `platformRows` 由上游导出时生成，行数不含表头。`businessDate` 是该 payout 的 UTC 预计到账日期，用作整个批次的会计日期，允许交易跨日。`asOf` 是平台声明的 UTC 截止时刻，须覆盖余额可用日期。适配器读取调用时 Stripe 返回的完成状态。
4. 在仓库目录执行以下命令。成功后日常服务将扫描并发布批次 `stripe-po_…`。相同数据可重复投递；同一 payout 若与已发布快照不符，命令返回错误并保留旧结果。

```sh
./ledger stripe import /path/to/sealed-platform-batch
```

平台账本应保留支付时拿到的 `ch_` 收款 ID 和每笔 `re_` 退款 ID。平台侧用独立行记录每笔已入账收款和退款，状态均为 `CAPTURED`，退款的 `gross_minor` 为负。平台缺少交易或金额录错时，工作台会给出缺失或差额。请使用项目原有表头；旧版账本继续使用原有的非负金额规则。

## 日常自动接入

上游先在暂存目录写完两份文件，再原子重命名成队列下的 `po_…/`。将下列命令接到现有作业调度器或平台封账后的回调。调度进程从环境获取测试密钥。

```sh
./ledger stripe sync /path/to/sealed-queue --inbox /path/to/ledger-inbox
```

每次扫描都会处理新的已封账目录，复核已入库目录对应的本地快照并跳过网络请求。待出账、分页失败和摘要冲突都会返回非零状态。可修复后再次扫描。收到 401、403 或 429 时停止本轮后续请求。成功批次的三份文件在同一文件系统内原子发布。队列由平台提供 payout ID；服务不主动遍历账户里全部历史交易。

## 对账口径

| Stripe 字段或类型 | 项目中的含义 |
|---|---|
| `charge`、`refund` | 用 `source` 作为业务键，保留原始正负号；同一收款的多次退款各有独立退款 ID。 |
| `amount`、`net`、`fee` | 单位为币种最小单位，每行核对 `amount = net + fee`，再用平台总额逐笔比较。 |
| `stripe_fee` | 独立费用行以余额交易 `txn_` ID 为业务键；平台可以单独记账核对。 |
| `available_on` | 用作 Stripe 余额可用时间。工作台的延迟标记按平台业务时间起算 24 小时；这只能衡量 Stripe 余额可用的时点。银行实际入账另需银行账单。 |
| `payout.balance_transaction` | 若分页中出现打款自身的对应扣款，核对 ID、来源及冲销金额后排除。其余明细净额之和必须等于打款额。 |

本版本支持 USD、EUR、GBP、CAD、AUD、JPY 的结算币金额。汇兑场景需平台提供结算币金额；不同申报币种会显示币种不匹配。争议、准备金、转账等未映射的类型会阻止整个批次发布，避免漏记部分金额。每批每侧最多 20,000 行、8 MiB。[Stripe 余额交易字段](https://docs.stripe.com/api/balance_transactions/object)
