<div align="center">

# 企业版合同比对 · Contract Compare

**面向企业法务、采购与风控团队的私有化部署合同智能比对工作台**

支持 Word / PDF / 扫描件 OCR / 图片 / TXT 跨格式精准对齐、桌面级双栏核对体验、显式可控忽略规则与独立 OpenAPI 集成

**简体中文** | [English](README_EN.md)

[![License](https://img.shields.io/badge/License-MITNC--1.0-087c78.svg)](LICENSE)
[![Java](https://img.shields.io/badge/JDK-21-orange.svg)](backend/pom.xml)
[![Vue](https://img.shields.io/badge/Vue-3.5%20%2B%20TypeScript-42b883.svg)](frontend/package.json)
[![Docker Compose](https://img.shields.io/badge/Docker%20Compose-v2-2496ed.svg)](compose.yaml)
[![GHCR](https://img.shields.io/badge/GHCR-Prebuilt%20Images-181717.svg)](#方式一使用-ghcr-预构建镜像一键启动推荐)

[核心特性](#核心特性) · [界面预览](#界面预览) · [快速开始](#快速开始) · [忽略选项](#显式可控的忽略规则) · [系统架构](#系统架构) · [API 集成](#rest-api-与-openapi-集成) · [开发与测试](#本地开发与测试)

</div>

---

## 项目简介

**企业版合同比对（Contract Compare）** 是一套可完全部署在企业内网（支持离线隔离环境）的合同文本比对与审阅系统。针对合同在多轮修订与跨格式流转（如 Word 定稿 vs 签署版 PDF / 扫描件）过程中常见的**折行重排、中文字间距、页眉页脚干扰、长文档卡顿与原文溯源困难**等痛点，提供接近桌面级工具（Beyond Compare）的高效网页端审阅体验，并兼顾法务合规所需的安全隔离、透明留痕与可审计性。

## 核心特性

- **跨格式全覆盖与本地离线 OCR**
  - 支持 `DOCX`、`DOC`、`PDF`（电子版 / 扫描件 / 图文混合）、`PNG`、`JPG/JPEG`、`TXT`（支持 `UTF-8` / `UTF-16` / `GB18030` 显式编码），单文件最大 50 MiB，PDF 最多 200 页（其中 OCR 最多 100 页）。
  - 内置 **PaddleOCR 3.8.0 + PP-OCRv6**（50 语种统一模型，CPU 默认 `small` 轻量高精版；配备 NVIDIA GPU 时可一键切换 **GPU + `medium` 服务端旗舰版**，配置兼容 `server` / `max` 别名）与 **PP-LCNet** 四方向页面校正模型，全程在本地容器运行，不调用任何外部云端 OCR 接口。
  - 旧版 `.doc` 经本地隔离 Office 服务结构化转换为 `.docx` 后提取，完整保留自动编号与表格结构；内置 Word 修订记录（Tracked Changes）检测与拦截。
- **全文内容流精准对齐**
  - 默认 `CONTENT` 全文内容比对模式使用自研 **24 字符唯一锚点链 + 有界 Myers 算法**，跨换行、跨段落对齐全文，彻底消除 Word 与 PDF 排版折行差异造成的级联误报。
  - 遵循严谨核对原则：**默认严格保留金额、数字、日期、百分号、否定词、标点、大小写及英文词间空格**，绝不静默截断或省略文字。
  - 同时保留 `STRICT`（严格逐行比对）与 `IGNORE_WHITESPACE`（忽略行内空白）模式。
- **桌面级（Beyond Compare 风格）双栏审阅工作台**
  - **全屏沉浸布局**：支持可折叠侧边栏（`Ctrl+B`）、可调双栏宽度、同步/独立滚动、虚拟滚动（万字长合同流畅不卡顿）、自然段落还原与空白字符显形。
  - **高效导航与审阅标注**：内置可停靠**差异目录**（支持逐条标记「已确认」「存疑」与审阅备注）、右侧**全局差异鸟瞰图（Minimap）**、底部**单处细节逐字对齐面板**、栏内查找与匹配跳转、搬移段落智能提示，以及一键复制 Markdown 差异/待复核清单。
  - **极速工作流**：支持双文件同时拖放、**粘贴文本即比**、结果页**一键交换重比 / 切换模式重比 / 拖入单侧文件替换重比**。
- **双栏原文核对与精确高亮定位**
  - 点击任意差异即可打开双栏原文视图，PDF 原件与 Word 实时渲染页面（带受访问校验保护的有界 LRU 缓存与并发转换）并排呈现。
  - 自动定位对应页并绘制精确差异高亮框（删除/新增对应侧使用零宽插入竖标，不误标无关正文），支持多处重复条款的上下文消歧、连续滚轮翻页、联动缩放与扫描件 OCR 区域叠加。
- **显式可控的忽略规则与透明留痕**
  - 支持按需开启**忽略页眉页脚、忽略脚注/尾注、忽略全半角差异、忽略标点符号（强保护 `%` 及货币符号）、忽略英文大小写、自定义忽略规则（字面量与 `/正则/`）**。
  - 所有被忽略的结构项与规则命中片段均完整收录在「附加核对信息」抽屉及离线 HTML 报告中，支持跳转原页复核。
- **企业级安全、权限与运维能力**
  - 私有化部署、上传文件 **ClamAV** 病毒扫描、按账号/应用严格资源隔离（管理员亦不可越权读取他人合同）。
  - 支持本地账号管理（首次登录强制改密、登录限流）与企业 **OIDC** 统一身份认证。
  - 独立 API 应用接入（Bearer Token、细粒度 Scope 授权、密钥轮换/撤销、限流、幂等键保护），自动生成交互式 OpenAPI/Swagger 文档。
  - 支持离线单文件 **HTML / JSON 报告**导出、自动保留期限与后台物理清理、一致性冷备与删除清单重放恢复。

---

## 界面预览

### 1. 双栏比对工作台（差异目录 · 自然段落 · 鸟瞰图 · 细节逐字对齐）

![双栏比对工作台](docs/screenshots/02-diff-workbench.png)

### 2. 双栏原文核对视图（PDF / Word 连续翻页 · 精确差异定位框）

![双栏原文核对视图](docs/screenshots/04-source-review.png)

### 3. 新建比对与显式忽略规则配置（支持自定义水印 / 文号 / 时间正则）

![新建比对与忽略选项](docs/screenshots/01-new-comparison.png)

### 4. 附加核对信息抽屉（已忽略页眉页脚、规则命中与隐藏文字透明留痕）

![附加核对信息抽屉](docs/screenshots/03-supplements-drawer.png)

---

## 显式可控的忽略规则

所有忽略选项**默认全部关闭**，可在「新建比对」页预设，也可在「比对结果」页顶栏通过 **「忽略选项」** 浮层一键调整并复用已上传文件重新比对：

| 选项 | API 字段 | 行为与安全保障 |
| --- | --- | --- |
| 忽略页眉页脚 | `ignoreHeadersFooters` | Word（DOCX/DOC）基于 XML 结构精确排除；PDF/扫描件基于页边位置与跨页重复规则保守排除，全部列于附加信息 |
| 忽略脚注与尾注 | `ignoreFootnotes` | 排除 Word 脚注与尾注，单独归类以便核查 |
| 忽略全角 / 半角差异 | `ignoreFullHalfWidth` | 将 `，`/`,`、`（`/`(`、`１`/`1`、`Ａ`/`A` 等视为一致，展示时仍保留原文档真实字符 |
| 忽略标点符号 | `ignorePunctuation` | 聚焦实质文字变化；**强制保留 `%`、`‰`、`￥`、`$`、`€`、`£`、`§` 等关键比率与货币符号** |
| 忽略英文大小写 | `ignoreCase` | 如 `USD` 与 `usd` 视为一致，仍保留原文大小写展示 |
| 自定义忽略规则 | `ignorePatterns` | 换行分隔（最多 20 条），支持字面文本与 `/正则/`，内置水印、草稿、打印时间、合同编号模板，命中项全量留痕 |

---

## 快速开始

### 环境要求

- **操作系统**：Linux / macOS / Windows（Docker Engine 或 Docker Desktop + Compose v2，`x86_64` 架构）
- **推荐配置**：8 核 CPU、16 GiB 内存、20 GiB 可用磁盘空间（多副本部署需按需增加资源）

### 方式一：使用 GHCR 预构建镜像一键启动（推荐）

无需本地安装 JDK / Node.js，也无需漫长编译和下载 OCR 模型，直接拉取预构建镜像启动：

```bash
git clone https://github.com/rscheckel1620/contract_compare.git
cd contract_compare
```

**Linux / macOS：**

```bash
bash deploy.sh --ghcr
```

**Windows PowerShell：**

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File .\deploy.ps1 -UseGhcr
```

或使用原生 `docker compose` 命令（需先复制 `.env.example` 为 `.env` 并填写强随机密码）：

```bash
docker compose -f compose.yaml -f compose.ghcr.yaml pull
docker compose -f compose.yaml -f compose.ghcr.yaml up -d --no-build --wait
```

#### 预构建镜像清单（GHCR）

| 服务 | 镜像地址 | 说明 |
| --- | --- | --- |
| `api` / `worker` / `init` | `ghcr.io/rscheckel1620/contract-compare-api:0.1.0` | Spring Boot 核心服务、异步比对 Worker 与数据库迁移 |
| `gateway` | `ghcr.io/rscheckel1620/contract-compare-web:0.1.0` | Nginx 网关与 Vue 3 前端静态站点（含本地 PDF.js 资源） |
| `ocr` | `ghcr.io/rscheckel1620/contract-compare-ocr:0.1.0` | 本地离线 PaddleOCR 3.8 + PP-OCRv6 与页面方向检测服务（已内置模型） |
| `ocr-gateway` | `ghcr.io/rscheckel1620/contract-compare-ocr-gateway:0.1.0` | OCR 内部负载均衡网关 |

> 可通过环境变量 `IMAGE_TAG=latest`（默认 `0.1.0`）切换镜像版本。基础依赖组件（`mysql:8.4`、`seaweedfs:4.48`、`clamav:1.5.4`、`gotenberg:8.38.1`）由 `compose.yaml` 自动拉取。

### 方式二：从源码本地构建启动

```bash
# Linux / macOS（CPU 模式，默认 PP-OCRv6 small）
bash deploy.sh

# Windows PowerShell（CPU 模式）
powershell -NoProfile -ExecutionPolicy Bypass -File .\deploy.ps1
```

### 方式三：NVIDIA GPU 加速 + PP-OCRv6 服务端旗舰版（Medium / Server）

> **说明**：PP-OCRv6 官方将三档规格命名为 `tiny`（1.5M）、`small`（7.7M，CPU 默认）和 `medium`（34.5M，服务端最高精度旗舰版，对应原 v5 的 server 档位，精度大幅超越 PP-OCRv5 server；配置中同时兼容 `server` / `max` 别名）。

若部署现场配备 NVIDIA GPU（已安装驱动与 NVIDIA Container Toolkit），一行命令即可启用 GPU 加速 + `PP-OCRv6_medium` 旗舰模型（检测分辨率自动提升至 `2048`、识别批大小 `16`）：

```bash
# Linux / macOS
bash deploy.sh --gpu

# Windows PowerShell
powershell -NoProfile -ExecutionPolicy Bypass -File .\deploy.ps1 -Gpu
```

如需适配不同 CUDA 版本（默认 `cu126` 兼容 CUDA 12.x），构建前可通过环境变量指定 `OCR_CUDA_CHANNEL=cu118` 或 `cu129`；也可设置 `OCR_DEVICE=auto`（无可用 GPU 时自动回退 CPU）。详细参数见 [compose.gpu.yaml](compose.gpu.yaml) 与 [部署与维护文档](docs/DEPLOYMENT.md)。

### 首次访问与快速试用

1. 浏览器访问：<http://localhost:18120>（默认仅监听本机回环地址，对外开放请先配置 HTTPS 与 `PUBLIC_URL`，详见 [部署与维护文档](docs/DEPLOYMENT.md)）。
2. 首次部署脚本会自动生成本地 `.env` 文件：
   - 初始管理员账号：`admin`
   - 初始随机密码：查看 `.env` 中的 `BOOTSTRAP_PASSWORD`（**首次登录必须修改密码**）。
3. 快速体验：上传仓库自带的合成演示文件 [baseline.txt](examples/contracts/baseline.txt) 与 [revised.txt](examples/contracts/revised.txt)，即可立即体验新增、修改、删除高亮与离线报告导出。

---

## 工作台快捷键

| 快捷键 | 功能 |
| --- | --- |
| `F7` / `Alt + ↓` / `j` | 跳转下一处差异 |
| `Shift + F7` / `Alt + ↑` / `k` | 跳转上一处差异 |
| `Space` | 切换当前差异「已确认 / 待核对」状态 |
| `Ctrl + F` | 在两侧文档中查找文字（`Enter` / `Shift+Enter` 跳转匹配） |
| `Ctrl + O` | 打开 / 切换双栏原文核对视图 |
| `Ctrl + D` | 展开 / 收起左侧差异目录 |
| `Ctrl + I` | 展开 / 收起底部细节对齐面板 |
| `Ctrl + B` | 收起 / 展开历史记录侧边栏（扩大对比视野） |
| `?` | 打开快捷键帮助面板 |

---

## 系统架构

```mermaid
flowchart LR
    Browser["浏览器工作台<br/>Vue 3 + Element Plus + PDF.js"] --> Gateway["Gateway (Nginx)"]
    Client["业务系统 / API 客户端"] --> Gateway
    Gateway --> API["API 服务<br/>Spring Boot / JDK 21"]
    API --> MySQL[("MySQL 8.4<br/>任务 / 会话 / 审计")]
    API --> S3[("SeaweedFS<br/>S3 对象存储")]
    API -.->|"DOC/DOCX 页面预览"| Office["本地 Office 服务<br/>LibreOffice (隔离内网)"]
    Worker["异步 Worker<br/>提取 / 对齐 / 报告"] --> MySQL
    Worker --> S3
    Worker --> ClamAV["ClamAV 病毒扫描"]
    Worker --> Office
    Worker --> OCRGW["OCR 网关"] --> OCR["PaddleOCR 服务<br/>PP-OCRv6 + 方向分类"]
```

---

## REST API 与 OpenAPI 集成

管理员可在工作台「应用接入」中创建独立 API 应用与 Bearer 密钥，支持通过 HTTP 接口集成至 OA、法务 CLM 或审批流系统：

- 接口基础路径：`/api/v1`
- 交互式 OpenAPI 文档：`/api/swagger`（OpenAPI JSON：`/api/docs`）
- 完整接入指南与错误码说明：[API 接入文档](docs/API.md)
- 开箱即用示例代码：[TypeScript / Node.js 示例](examples/compare.ts) · [Java / Spring RestClient 示例](examples/ContractCompareExample.java)

```bash
# 1. 上传基准与待审文档
curl -H "Authorization: Bearer $API_KEY" -F 'file=@baseline.docx' "$BASE_URL/api/v1/files"
curl -H "Authorization: Bearer $API_KEY" -F 'file=@revision.pdf'  "$BASE_URL/api/v1/files"

# 2. 创建比对任务（支持幂等键与可选忽略规则）
curl -H "Authorization: Bearer $API_KEY" \
  -H 'Content-Type: application/json' \
  -H 'Idempotency-Key: contract-2026-001-v1' \
  -d '{
    "leftFileId": "LEFT_ID",
    "rightFileId": "RIGHT_ID",
    "mode": "CONTENT",
    "ignoreHeadersFooters": true,
    "ignoreFullHalfWidth": true
  }' \
  "$BASE_URL/api/v1/comparisons"
```

---

## 项目目录结构

```text
├── backend/       # Spring Boot 4 / JDK 21 后端（业务 API、异步 Worker、内容比对引擎、Flyway 迁移）
├── frontend/      # Vue 3 + TypeScript + Element Plus + PDF.js 前端工作台
├── ocr/           # 本地离线 PaddleOCR 推理服务与模型锁文件
├── office/        # 隔离内网 LibreOffice 文档转换与页面预览服务
├── ops/           # 一致性冷备、删除清单导出与隔离恢复工具
├── examples/      # Java 与 TypeScript API 集成示例及合成演示文本
├── tests/         # OCR 坐标映射与备份恢复保护单元测试
├── docs/          # 架构、API、内容比对设计、部署运维与测试指南文档
├── compose.yaml       # 完整服务编排（CPU 默认模式）
├── compose.gpu.yaml   # NVIDIA GPU + PP-OCRv6 Medium（服务端旗舰版）覆写编排
├── compose.ghcr.yaml  # GHCR 预构建镜像覆写编排
├── deploy.sh / deploy.ps1  # Linux / macOS / Windows 一键部署脚本
```

---

## 本地开发与测试

```bash
# 后端单元测试与构建（需要 JDK 21）
cd backend && ./mvnw verify

# 前端单元测试、类型检查与构建（需要 Node.js >= 24.15）
cd frontend && npm ci && npm test && npm run build

# 运维与 OCR 几何单元测试（需要 Python 3.12+）
python -m unittest discover -s tests -v
```

也可以直接通过 Docker 构建并自动执行全部 Java 单元测试：

```bash
docker build -t contract-compare/api:0.1.0 -f backend/Dockerfile .
```

更多单元测试说明详见 [测试指南](docs/TESTING.md)。

---

## 文档索引

- [API 接入与接口规范](docs/API.md)
- [全文内容比对与原文定位设计](docs/CONTENT_COMPARISON.md)
- [系统架构说明](docs/ARCHITECTURE.md)
- [生产部署、HTTPS、OIDC 与备份恢复](docs/DEPLOYMENT.md)
- [测试指南](docs/TESTING.md)
- [第三方开源组件与模型许可清单](THIRD_PARTY_NOTICES.md)

---

## 安全与免责声明

- 文字比对结果用于辅助定位文档文本变化，**不覆盖印章、手写签名、复杂浮动排版及法律效力判断**，正式签署前请结合原件完成人工复核。
- 请勿将 `.env`、`.local/`、真实合同文档或数据备份提交至任何版本控制系统。

## 开源许可

本项目源码采用 [MIT + NO CLAUDE License (MITNC-1.0)](LICENSE)（SPDX: `LicenseRef-MITNC-1.0`）协议开源。第三方软件、OCR 模型与基础容器镜像保留各自原开源许可，详见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。
