# 第三方组件与模型

本项目复用以下开源实现。项目的 MITNC-1.0 许可不改变第三方软件、模型、数据库和容器内系统包的许可。再分发时保留各组件自带的 LICENSE、NOTICE 和源码获取说明。

| 组件 | 当前固定版本 | 用途 | 上游许可与来源 |
| --- | --- | --- | --- |
| Spring Boot / Spring Security | 4.1.1 / Boot 管理版本 | Web、鉴权、会话、OIDC、健康检查 | [Apache-2.0 / Spring](https://github.com/spring-projects/spring-boot) |
| Apache POI | 5.5.1 | DOCX / DOC 提取 | [Apache-2.0 / 官方发布](https://poi.apache.org/download.html) |
| Apache PDFBox | 3.0.8 | PDF 提取、图片检测、渲染 | [Apache-2.0 / 官方发布](https://pdfbox.apache.org/download.html) |
| java-diff-utils | 4.17 | 历史严格／行内空白模式；默认内容对齐使用本项目实现 | [Apache-2.0 / 上游](https://github.com/java-diff-utils/java-diff-utils) |
| Gotenberg 镜像 / LibreOffice | 8.38.1，镜像摘要固定于 compose.yaml | 使用镜像内 LibreOffice 将旧版 DOC 转为 DOCX；不启动 Gotenberg API | [Gotenberg MIT](https://github.com/gotenberg/gotenberg/blob/v8.38.1/LICENSE)、[LibreOffice MPL-2.0 及内含组件许可](https://www.libreoffice.org/licenses/)；镜像内各系统包许可继续保留 |
| AWS SDK for Java v2 | 2.55.15 | S3 兼容接口 | [Apache-2.0 / 上游](https://github.com/aws/aws-sdk-java-v2) |
| Vue / Element Plus / Pinia | 见 package-lock.json | 浏览器工作台 | [Vue MIT](https://github.com/vuejs/core/blob/main/LICENSE)、[Element Plus MIT](https://github.com/element-plus/element-plus/blob/dev/LICENSE)、[Pinia MIT](https://github.com/vuejs/pinia/blob/v3/LICENSE) |
| TypeScript / Vite / Vitest / Playwright | 见 package-lock.json | 构建、类型与测试 | 保留各 npm 包的 LICENSE；TypeScript、Playwright 为 Apache-2.0，Vite、Vitest 为 MIT |
| PaddlePaddle / PaddleOCR | 3.3.1 / 3.8.0 | CPU / GPU OCR 推理（GPU 模式使用 `paddlepaddle-gpu==3.3.1`） | [PaddlePaddle Apache-2.0](https://github.com/PaddlePaddle/Paddle)、[PaddleOCR Apache-2.0](https://github.com/PaddlePaddle/PaddleOCR) |
| PP-OCRv6 det / rec（CPU 默认 `small`，GPU 默认 `medium` 旗舰版） | 官方 paddle3.0.0 推理模型 | 50 语种统一检测及识别（PPLCNetV4 / RepLKFPN / LightSVTR） | [PP-OCRv6 官方文档](https://github.com/PaddlePaddle/PaddleOCR/blob/main/docs/version3.x/algorithm/PP-OCRv6/PP-OCRv6.md)；URL 与 SHA-256 见 `ocr/models.lock.json` |
| PP-LCNet_x1_0_doc_ori | 官方 paddle3.0.0 推理模型，约 7 MB | 0/90/180/270 度页面方向分类 | [PaddleOCR 官方模型说明](https://github.com/PaddlePaddle/PaddleOCR/blob/main/docs/version3.x/module_usage/doc_img_orientation_classification.en.md)；URL 与 SHA-256 见 `ocr/models.lock.json` |
| PDF.js / pdfjs-dist | 6.4.299 | 浏览器 PDF 页面渲染与识别区域叠加 | [Mozilla PDF.js，Apache-2.0](https://github.com/mozilla/pdf.js)；字体映射与解码资源随站点本地部署 |
| SeaweedFS | 4.48 | 默认 S3 兼容存储 | [Apache-2.0 / 上游](https://github.com/seaweedfs/seaweedfs) |
| ClamAV | 1.5.4 | 恶意内容扫描 | [GPL-2.0 / 上游许可说明](https://docs.clamav.net/manual/Installing.html) |
| MySQL Community | 8.4 | 业务数据库 | [MySQL 许可说明](https://www.mysql.com/about/legal/licensing/)；服务器与连接器分别遵循其发行包许可 |
| Eclipse Temurin / Nginx / Python | Dockerfile 指定版本 | 容器运行环境 | 分别保留镜像内 OpenJDK、Nginx、Python 与系统包许可 |
| Keycloak | 26.6.3，仅测试 profile | OIDC 集成验收 | [Apache-2.0 / 上游](https://github.com/keycloak/keycloak) |

Java 的完整依赖树由 Maven 生成；前端精确依赖见 `frontend/package-lock.json`。OCR 镜像内 `/models/python-lock.txt` 保存实际安装版本，`/models/manifest.json` 保存官方模型下载 URL 与 SHA-256。正式发布时应将这些清单与镜像摘要一并归档，并对完整传递依赖执行许可证及漏洞检查。

当前已归档 [实际依赖清单及许可证原文](docs/third-party/README.md)：160 个 Java 运行 JAR、63 个 OCR Python 包及 211 个 npm 锁定包。清单保留 Spring Session 4.1.1 的 POM 与包内许可证差异，作为明确的发布复核项。

删除记录导出与恢复工具另使用 PyMySQL、cryptography、cffi、pycparser，版本固定在 `ops/requirements.maintenance.txt`；运维镜像的 5 个 Python 包（含 pip）及 7 份许可文件单独归档于 `docs/third-party/maintenance/`。

模型在镜像构建时下载，运行时显式指定本地路径；没有调用公网 OCR 服务。前端使用系统字体，不加载外部字体或图片。

Maven Wrapper 脚本来自 Apache Maven Wrapper 的标准发行形式，保留其文件头许可证。本项目未复制相邻项目的业务代码或凭据。
