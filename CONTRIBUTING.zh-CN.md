# 参与 LedgerSplice

[English](CONTRIBUTING.md) · **简体中文**

普通缺陷和功能建议可以提交到仓库 Issues。对账结果有误时，请附上提交号、JDK 版本、最小合成账单，以及预期和实际的逐笔分类或差额。涉及安全问题时请使用[安全报告说明](SECURITY.zh-CN.md)。

从 `main` 建立分支。修改业务规则时，请给出一笔能区分旧规则与新规则的交易，并检查重复投递后的结果。修改并发策略时，请记录相同数据、并发上限和运行环境下的对照结果。[实验方法](docs/load-study.zh-CN.md)

在仓库根目录运行与 CI 相同的检查。Java 集成测试需要 Docker；Stripe 适配器测试使用本地样例。

```sh
./mvnw verify
python3 -m unittest discover -s adapters/stripe/tests
python3 benchmarks/test_mock_bank.py
```

向 `main` 提交 PR，写明要解决的问题、行为变化和已运行的检查。示例和日志请用合成数据，并移除密钥、运营凭据及真实交易记录。
