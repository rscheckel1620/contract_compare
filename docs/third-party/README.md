# 实际依赖清单

由 `ops/inventory.py` 从容器构建产物和依赖锁文件离线生成，保留软件包内的许可证原文、NOTICE、版本与可用的上游元数据：

| 范围 | 数量 | 清单 |
| --- | --- | --- |
| Java 打包运行依赖 | 160 个 JAR | [java/inventory.json](java/inventory.json) |
| OCR Python 安装环境 | 63 个 distribution | [python/inventory.json](python/inventory.json) |
| 删除记录运维镜像 | 5 个 distribution（含 pip） | [maintenance/inventory.json](maintenance/inventory.json) |
| npm 完整锁文件 | 211 个包，包含开发与平台可选依赖 | [npm/inventory.json](npm/inventory.json) |

`notices/` 中的文本来自相应发行包，不能用项目自身的 `MITNC-1.0` 许可证替代。Java 清单还保留依赖 JAR 的 SHA-256；npm 保留锁文件完整性摘要。OCR 模型与锁文件另见 [`ocr/models.lock.json`](../../ocr/models.lock.json) 与 [`ocr/requirements.lock.txt`](../../ocr/requirements.lock.txt)。系统镜像内的操作系统包、数据库、ClamAV 病毒库和工具链不在上述依赖清单范围内。

这些是自动收集的元数据，不表示已完成全部许可证兼容性或漏洞审计。GPL/LGPL、EPL/EDL 等组件的分发义务需要结合实际打包和使用方式复核。

发现一项具体元数据差异：`spring-session-core`、`spring-session-jdbc` 4.1.1 的 POM 使用 “Broadcom Foundation License” 名称，但实际 JAR 内的 LICENSE 是 Apache-2.0，Spring Session 官方文档也声明 Apache-2.0。清单保留两份证据并标记 `metadataReviewRequired`，供分发审核参考。[官方许可说明](https://docs.spring.io/spring-session/reference/index.html)、[发行 POM](https://central.sonatype.com/artifact/org.springframework.session/spring-session-jdbc/4.1.1)。

如需重新生成清单，可使用 `ops/inventory.py` 对目标构建环境运行离线采集。
