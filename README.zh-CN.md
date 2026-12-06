# LedgerSplice

[English](README.md) · **简体中文**

LedgerSplice 是一个核对支付账本与银行清算账单的 Java 服务。服务自动发现已封账的批次，记录逐笔差异，并提供工作台查看证据和导出 CSV。PostgreSQL 保存原始输入、对账结果和重试状态。

## 快速开始

在仓库根目录运行命令，需要 Docker Compose v2、POSIX shell 和 OpenSSL。

```sh
./ledger demo
```

打开[演示工作台](http://127.0.0.1:8090)，用账号 `operator` 和 `.local/demo.env` 中的 `OPERATOR_PASSWORD` 登录。选择 `demo-v1` 查看内置合成样例。工作台默认使用英文，切换后的语言会保存。

日常接账运行 `./ledger daily`，打开[日常工作台](http://127.0.0.1:8091)，使用 `.local/daily.env` 中的密码登录。将已封账的批次投递到 `inbox/<datasetId>/`。[接账与运维](docs/operations.zh-CN.md)

## 系统架构

![文件和 Stripe 打款明细进入收件目录。LedgerSplice 对账后把结果写入 PostgreSQL，并提供工作台、API 和 CSV 导出。](docs/figures/architecture.zh-CN.svg)

服务基于 Spring Boot，支持限制在途任务数的虚拟线程。[架构与恢复机制](docs/architecture.zh-CN.md)

## 文档

- [运维手册](docs/operations.zh-CN.md)涵盖文件协议、银行网关、重试、HTTP 接口和备份。
- [Stripe Sandbox](docs/stripe-sandbox.zh-CN.md)介绍内置样例和测试账号接入。
- [验收记录](docs/acceptance.zh-CN.md)提供端到端检查与复跑步骤。
- [性能报告](docs/load-study.zh-CN.md)提供负载曲线、并发方式对照和 JFR 记录。

## 构建与测试

使用 JDK 21+、Docker 和 Python 3.11+ 运行 `./mvnw verify`。GitHub Actions 在 Java 21 和 25 上验证，应用镜像使用 Java 25。[CI](https://github.com/Mike-Animal-Counseling/ledger-splice/actions/workflows/verify.yml) · [贡献指南](CONTRIBUTING.zh-CN.md)

## 许可与安全

LedgerSplice 采用 [MIT 许可证](LICENSE)。Maven Wrapper 保留其 [Apache License 2.0](licenses/maven-wrapper-LICENSE.txt) 和[第三方声明](licenses/maven-wrapper-NOTICE.txt)。[安全报告](SECURITY.zh-CN.md)
