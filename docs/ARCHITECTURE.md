# 合同文件比对系统架构设计

版本：V1.0  
依据：[产品需求文档](PRD.md)及单机 Docker Compose 部署约束

## 1 架构结论

采用模块化单体：一套 Java 后端代码、一个后端镜像，以 API 和 Worker 两种角色启动；独立部署 PaddleOCR 推理服务。Vue 前端构建为静态文件，由 Nginx 提供访问和反向代理。MySQL 同时保存业务数据、会话和持久化任务；S3 兼容对象存储保存原件与处理产物。

横向扩展仅指同一台服务器内增加 API、Worker、OCR 容器副本。首版不设计跨服务器、自动弹性伸缩或存储集群。MySQL、对象存储和 Nginx 默认各一个实例；整台服务器故障时，多个应用副本不能提供主机级高可用。

除既定技术栈外，必须补齐的能力包括：文档解析、差异计算、Python OCR 运行时、任务恢复、登录会话共享、原文位置映射、数据库迁移，以及入口代理。大部分通过依赖库和现有 MySQL 实现，无需另起基础设施。

## 2 组件选择

| 层次 | 首版选择 | 作用与边界 |
| --- | --- | --- |
| 前端 | Vue 3、TypeScript、Vite、Vue Router、Pinia、Element Plus | 页面、后台管理及双栏只读比对；Node.js 仅用于构建 |
| 入口 | Nginx | 静态资源、TLS、API 负载均衡及内部 OCR 转发 |
| 后端 | JDK 21、Spring Boot、Spring MVC | API 与 Worker 共用代码、镜像及业务规则，按启动角色装配 |
| 数据访问 | Spring JDBC／JdbcClient、HikariCP | 明确控制任务领取、幂等及配额事务，避免额外 ORM 抽象 |
| 数据库 | MySQL 8.4 LTS、InnoDB、utf8mb4 | MySQL 8 系列中的建议版本线；单实例，不启用读写分离 |
| 迁移 | Flyway，含对应 MySQL 支持模块 | 维护版本化 DDL，通过一次性初始化任务执行 |
| 身份 | Spring Security、OAuth2 Client、Spring Session JDBC | 本地登录、OIDC、共享会话及权限控制 |
| 对象访问 | AWS SDK for Java v2 S3 客户端，封装 StorageService | 统一上传、读取、范围读取、列举及删除；实际后端验证兼容性 |
| 文档解析 | Apache POI、Apache PDFBox 3、显式文本解码器 | DOC/DOCX、PDF、TXT 分别处理；OCR 覆盖图片与扫描内容 |
| 差异计算 | Java 差异引擎；java-diff-utils 为底层算法候选 | 自行实现段落对齐、文本规范化与位置映射，库不替代完整业务引擎 |
| OCR | Python、FastAPI、PaddleOCR 小模型 | 内部 HTTP 服务、固定模型、CPU 默认；独立资源限制 |
| API 文档 | springdoc-openapi | 提供 OpenAPI 3.1 描述，兼容性随 Spring Boot 版本验证 |
| 运维 | Actuator、结构化日志、Docker healthcheck | 健康状态、运行指标、故障定位；日志禁止记录合同正文 |
| 上传检查 | ClamAV 或已有恶意文件扫描服务 | 对应 PRD 的文件检查要求；默认部署方案提供一个扫描服务 |

版本线建议采用 JDK 21 + Spring Boot 4 + 匹配的 springdoc 3；建立骨架时锁定经过集成测试的具体补丁版本。MySQL 8.4 属于 LTS 系列。[Spring Boot 系统要求](https://docs.spring.io/spring-boot/system-requirements.html)、[springdoc 兼容矩阵](https://springdoc.org/#what-is-the-compatibility-matrix-of-springdoc-openapi-with-spring-boot)、[MySQL LTS 说明](https://dev.mysql.com/doc/refman/8.4/en/mysql-releases.html)

首版组件集合不包含 Redis、RabbitMQ、Kafka、Elasticsearch、Spring Cloud、注册中心或独立配置中心。会话、任务领取和小规模共享计数使用 MySQL；任务进度使用轮询；前端无常驻 Node 服务；已有 OIDC 身份提供方直接接入，项目不默认附带身份平台。

## 3 部署拓扑与服务职责

```mermaid
flowchart TB
    User[浏览器及外部业务系统] --> GW[Nginx 与 Vue 静态资源]
    GW --> API[API 容器 1 到 N]
    API --> DB[(MySQL 单实例)]
    API --> Store[(S3 兼容对象存储)]
    Worker[Worker 容器 1 到 M] --> DB
    Worker --> Store
    Worker --> Scan[文件扫描服务]
    Worker --> OCRProxy[Nginx 内部 OCR 入口]
    OCRProxy --> OCR[OCR 容器 1 到 K]
    API --> IdP[可选 OIDC 身份提供方]
```

图中 Nginx 对外入口与内部 OCR 入口是同一个容器的不同监听端口，不是两个必需部署组件。

| Compose 服务名 | 默认副本 | 可扩容 | 职责 |
| --- | --- | --- | --- |
| `gateway` | 1 | 首版不扩 | 对外仅暴露 HTTP/HTTPS；提供前端、API 转发和私有 OCR 入口 |
| `api` | 1 | 是 | 登录、上传、权限、创建任务、查询、预览与下载；不执行重型解析 |
| `worker` | 1 | 是 | 从数据库领取任务，扫描、解析、OCR 编排、比对、报告和清理 |
| `ocr` | 1 | 是 | 持有模型，识别单页或有界小批量图片，返回文字、框和分数 |
| `mysql` | 1 | 否 | 单个持久化数据库实例 |
| `objectstore` | 1 | 否 | 默认提供本机 S3 兼容存储；也可配置已有 S3/OBS 服务 |
| `scanner` | 1 | 首版不扩 | 扫描文件流，维护病毒特征库；不直接暴露公网 |
| `init` | 一次性 | 否 | 数据库迁移、存储初始化、首个管理员初始化，成功后退出 |

API 与 Worker 使用同一个镜像，通过 `APP_ROLE=api/worker/init` 切换。Worker 不提供用户业务入口，解析器放在 Worker 侧并设置资源限制；用户文件导致 Worker 内存耗尽时，不应连带杀死 API。

扫描服务是既有 PRD 的要求，不属于可默默省略的组件。默认可使用 ClamAV 的常驻扫描进程，避免每次扫描重新加载签名库；签名库需要在线更新或支持离线导入。无法扫描时任务在检查阶段失败，不继续解析。[ClamAV 扫描文档](https://docs.clamav.net/manual/Usage/Scanning.html)

## 4 单机多副本扩展

### 4.1 扩容对象与收益

- **API**：增加并发请求处理能力，容器重启时可由其他副本继续服务。共享会话，无需粘性会话。
- **Worker**：增加同时处理的合同任务数量。默认每副本一个重型任务槽位，总并行任务数约为副本数。
- **OCR**：增加同时识别的页面数。默认每副本一个模型进程、一个推理槽位，避免每个容器内再无限增开进程。

扩容主要提升多任务吞吐，不承诺单份合同线性加速。单个任务内部首版按有界顺序处理页面；当 CPU、磁盘或数据库已饱和时，增加副本可能降低性能。

### 4.2 Compose 扩容约束

1. `api`、`worker`、`ocr` 不设置固定 `container_name`，不绑定固定宿主机端口；仅 `gateway` 发布入口端口。
2. API 和 OCR 使用 Compose 服务名发现副本，Nginx 动态更新上游地址。不能仅在启动时解析一次 DNS，扩容验收必须检查新副本实际收到流量。
3. 所有 API 共享同一个数据库、S3 桶、会话及配置密钥；配置与镜像版本保持一致。
4. Worker 的本地磁盘仅保存本次任务临时文件，任何其他副本都可从数据库和 S3 恢复任务。
5. 扩容时分别限制 CPU、内存、临时磁盘和数据库连接数；重型任务数不得超过部署时测得的资源预算。

Compose 的 `--scale` 支持增加服务副本；设置 `container_name` 会限制该服务扩展到一个容器以上。[Compose 命令说明](https://docs.docker.com/reference/cli/docker/compose/up/)、[Compose 服务配置](https://docs.docker.com/reference/compose-file/services/#container_name)

以下为架构设计阶段约定的部署命令。当前已提供镜像构建文件与 Compose 实现；实际启动和维护命令以 [部署指南](DEPLOYMENT.md) 为准：

```bash
# 已完成首次配置后的启动
docker compose up -d --wait

# 单机扩容示例，执行前检查服务器资源余量
docker compose up -d --wait --scale api=2 --scale worker=2 --scale ocr=2

# 恢复到各一个副本
docker compose up -d --wait --scale api=1 --scale worker=1 --scale ocr=1
```

正式交付还需提供 `deploy.sh`，把密码生成、首次配置、依赖初始化、启动与健康检查封装成一条命令。单次 `--scale` 不视为永久部署配置；脚本须将副本数写入部署配置，后续启动和升级沿用该配置。脚本重复执行不得覆盖已有密码、重建数据库或重置管理员。

### 4.3 入口与服务发现

选用支持开源动态 upstream DNS 的 Nginx 版本，并锁定补丁版本。示意配置如下：

```nginx
resolver 127.0.0.11 valid=5s ipv6=off;
upstream api_pool {
    zone api_pool 64k;
    least_conn;
    server api:8080 resolve;
}
upstream ocr_pool {
    zone ocr_pool 64k;
    least_conn;
    server ocr:8000 resolve;
}
```

该片段只描述 Docker 网络内的动态发现，不是完整可部署配置。`resolve` 需要共享内存 zone 和 resolver；相关开源支持自 Nginx 1.27.3 起可用。[Nginx upstream 文档](https://nginx.org/en/docs/http/ngx_http_upstream_module.html#server)

公开监听端口只转发前端和 API；内部 OCR 监听端口不发布到宿主机，仍校验内部服务凭据。Docker DNS 与服务名用于容器通信。[Compose 网络说明](https://docs.docker.com/compose/how-tos/networking/)

Docker 的健康状态不等于 Nginx 自动摘除。Nginx 需要配置连接错误与适当 5xx 的被动失败处理；不盲目重放文件上传等非幂等请求。新副本须完成就绪初始化后开始监听业务端口；扩缩容期间仍须由客户端按接口幂等规则重试。首版不承诺无损滚动发布。

## 5 多实例状态管理

### 5.1 登录、权限与 OIDC

采用 Spring Session JDBC，将浏览器会话保存在 MySQL。客户端仅持有安全 Cookie；任意 API 副本均能读取登录态。Spring Session 提供基于 JDBC 的会话存储能力。[Spring Session JDBC](https://docs.spring.io/spring-session/reference/configuration/jdbc.html)

OIDC 授权请求、`state`、`nonce` 和 PKCE 关联状态必须保存在共享会话，不保存在单实例 Map。统一配置外部访问地址及回调地址，并只信任入口代理生成的转发头，避免不同副本生成不同回调地址。

用户记录包含 `security_version` 和停用状态；会话保存登录时版本，每次受保护请求校验数据库当前状态。停用、密码重置和权限回收递增版本并删除会话，使所有副本一致失效。API Key 使用独立鉴权链，逐请求校验应用状态、有效期、权限范围和资源归属。

OIDC 配置密钥使用部署级密钥加密后存储；所有 API 使用相同解密密钥，密钥与数据分开备份。数据库中的配置变更带版本号，API 不允许无限期缓存旧配置。

### 5.2 持久化任务领取

任务队列使用 MySQL 表，Worker 在短事务内选择到期可执行工作并领取：

```sql
SELECT id
FROM background_job
WHERE status = 'READY' AND available_at <= CURRENT_TIMESTAMP(6)
ORDER BY available_at, id
LIMIT 1
FOR UPDATE SKIP LOCKED;
```

同一事务中写入执行者、租约截止时间、执行次数和递增的 `attempt_token`，随后提交，再执行扫描／解析／OCR。文件下载、推理及对象写入均在数据库事务之外完成，不能长时间持有领取锁。

MySQL 官方明确将 `SKIP LOCKED` 列为适用于队列式表减少锁争用的机制；它不用于要求一致视图的普通业务读取。[MySQL 锁定读](https://dev.mysql.com/doc/refman/8.4/en/innodb-locking-reads.html)

暂定每 10 秒续租、租期 60 秒，参数通过故障测试调整。续租线程与重型解析分开。租约过期后可重新领取，但每次结果发布必须校验：当前执行者、`attempt_token`、未过期租约、任务未取消、资源生命周期有效。

该模型允许故障后的重复计算，但只允许当前有效执行提交一次结果，不宣称“计算恰好一次”。旧 Worker 恢复后即使完成计算，也不得覆盖新结果。

### 5.3 幂等、配额与后台清理

- 创建任务时对 `(主体, 接口, 幂等键)` 建唯一约束，保存请求摘要和任务 ID。重复请求优先返回既有结果，不重复扣额度。
- 同一主体的未完成任务配额，通过锁定主体配额记录再创建任务的事务保证；终态转换释放额度，并有对账任务修复异常计数。
- API 限流暂用 MySQL 原子计数，按应用、操作类别及对齐的分钟窗口计数；所有副本共享总限额，不按副本放大。需明确分钟边界的突发特征，后续若需要平滑限流再升级实现。
- 删除、报告、扫描和到期清理共用 `background_job`，以任务类型区分。定期产生的工作通过唯一业务键去重，多个 Worker 扫描时仍只产生一份。
- 管理扫描和心跳采用轻量调度线程；重型处理采用受限执行器。清理任务保留调度机会，不能在 OCR 队列积压时长期饿死。

## 6 文档处理与差异数据

### 6.1 处理流水线

上传并存入隔离区域 → 文件扫描 → 按格式提取 → 必要时 PDF 渲染／OCR → 构建统一文档块 → 规范化及位置映射 → 段落对齐 → 块内字符差异 → 保存结果与索引 → 发布任务成功。

API 只做上传大小、基本格式和权限校验；恶意内容扫描和深度解析由 Worker 完成。尚未扫描通过的原件不可下载或预览；用户可先提交比对任务，任务在文件检查阶段等待扫描结果。文件扫描状态与任务执行状态分开管理。

DOC/DOCX 使用 POI，PDF 使用 PDFBox 提取文字及坐标并按需渲染，TXT 根据确认的编码解码。每种格式实现 `DocumentExtractor`，输出同一内部协议；该接口不对外泄露具体解析库类。

PDFBox 3 的读取与缓存接口需要按其版本使用，并为大文件设置临时磁盘及内存上限。[PDFBox 3 迁移文档](https://pdfbox.apache.org/3.0/migration.html)

### 6.2 统一中间模型

每个 `DocumentBlock` 至少包含：

- 稳定块 ID、阅读顺序、段落／表格／页眉等类型。
- 原始提取文字、规范化文字，以及规范化偏移到原文偏移的映射。
- 页码或段落／单元格路径、对应原页面坐标及定位精度。
- 文字来源 `TEXT/OCR`、置信度、解析警告及覆盖状态。

内容模式与两种历史模式分别有固定版本。Unicode 码点区间与 Java／JavaScript UTF-16 索引显式转换；坐标统一回到未纠偏原页面，前端按缩放比例绘制。

默认内容模式先形成完整 Unicode 内容流，再用唯一连续文字锚点、单调链和有界 Myers 编辑对齐。原文块只保留来源信息，不约束匹配。完成字符编辑计算后才生成展示区域；复杂度超限区域完整标记并提示。旧的块对齐仅供历史模式兼容。实现、来源映射与 Office 隔离服务见 [内容比对设计](CONTENT_COMPARISON.md)。

底层算法库仅负责序列差异；条款对齐、Word/PDF 抽取、OCR、来源映射和风险提示属于本项目逻辑。前端只渲染后端权威结果，API、页面与导出报告共用同一结果集，不各自再算一遍 diff。

### 6.3 OCR 服务边界

OCR 接收内部文件流及方向等参数，返回文本、检测框、识别分数和模型版本；不接收用户指定的任意 URL，不持有数据库或对象存储凭据。Worker 负责上传页图、续租、记录结果和调用失败处理。

每个 OCR 副本仅装载一个固定模型实例，预置模型文件，完成加载后才就绪。服务端推理并发默认 1，等待队列有界，容量不足返回可重试的忙碌状态；Worker 采用退避重试，并受任务总超时限制。

缩容时停止接收新推理，等待有界时长后退出；中断的页面由 Worker 安全重试。Worker 处理任务取消时停止派发后续页面；已在执行的单页推理可结束但不得发布已取消任务结果。超时后需可终止失控推理进程，不能仅取消 HTTP 等待而永久占用推理槽位。

### 6.4 前端实现取舍

比对区域采用 Vue 只读组件，渲染对齐块、字符片段和占位区；长文虚拟化，双方同步滚动按块锚点定位。管理页面使用通用组件库。

图片与 PDF 原文核对优先使用后端按页生成的预览图，前端叠加坐标框，避免第一版同时维护两套 PDF 文字提取逻辑。预览按页缓存到 S3；原始 PDF 仍可授权下载。DOC/DOCX 首版定位至结构化段落或表格，按 PRD 不承诺 Word 版式复刻。

Monaco Editor、在线 Office 服务和 LibreOffice 转换不列为首版运行依赖。后续若明确要求 Word 原版式预览，再评估转换服务、字体包及兼容性成本。

## 7 数据持久化与一致性

### 7.1 主要表与索引

| 表或表组 | 关键用途与约束 |
| --- | --- |
| `app_user`、`external_identity` | 用户状态和角色；OIDC 的 `(issuer, subject)` 唯一，大小写按协议处理 |
| `api_application`、`api_credential` | 应用、凭据摘要、权限、到期及撤销状态 |
| Spring Session 表 | 共享登录和 OIDC 过程会话 |
| `stored_file`、`task_file_ref` | 文件归属、对象键、哈希、检查状态、引用关系；不跨主体复用 |
| `comparison_task` | 用户可见任务、模式、状态、生命周期、统计与有效结果指针 |
| `background_job` | 工作类型、领取状态、租约、执行 token、错误及重试时间 |
| `idempotency_record` | 主体／接口／幂等键唯一及请求摘要 |
| `report`、`artifact_manifest` | 报告状态、结果清单、对象键、数量和校验摘要 |
| `subject_quota`、`rate_window` | 跨副本共享配额和限流 |
| `system_setting`、`audit_event` | 带版本的配置及不含合同正文的审计 |

队列索引覆盖 `(status, available_at, id)`，过期租约索引覆盖 `(status, lease_until)`；任务查询索引以主体及创建时间为主。文件 ID 和任务 ID 使用不可猜测标识，但标识不可猜测不能替代权限检查。

`comparison_task` 为对外业务状态，`background_job` 为内部执行状态。例如内部重试时业务任务仍为处理中，不暴露来回跳变的执行器细节；终态、配额释放及任务墓碑在同一数据库事务中更新。

### 7.2 大结果存储与分页

原件、提取结果、预览图、差异内容和报告存 S3；MySQL 只存管理元数据及对象清单。结果按有界块分片，并保存稳定序号、差异类型及数量索引。API 可据清单读取必要分片，按差异类型筛选时有确定分页规则，禁止每翻一页都下载整个大 JSON 再从头扫描。

分片按未压缩字节数和条目数双重限制；单个超长段落也允许内部拆片并保留逻辑块 ID 和偏移。大段内容仍可按需读取，不由页面首屏一次加载全部文字。

对象键包含主体、任务、执行尝试及产物类型，例如 `subjects/{id}/tasks/{id}/attempts/{token}/...`。对象名与用户文件名分开，API 返回的文件名不参与路径拼接。

### 7.3 MySQL 与 S3 的一致性

不采用跨数据库与对象存储的分布式事务，使用“对象先写入、数据库指针后发布”：

1. 写入本次执行专属对象与清单，验证上传成功、大小和应用计算的摘要。
2. 在短数据库事务中检查租约、执行 token、取消标记及生命周期；全部满足才写入有效清单指针并发布成功。
3. 对象写成功但数据库提交失败时，对象暂为孤儿，由后续清理处理；不得向用户返回成功。
4. 任务删除先在数据库阻断访问，再异步删除对象。旧执行不得恢复有效指针；其晚到对象由执行前缀与重复清理回收。

清理仅在相关执行租约已失效、最长调用时限已过后回收未发布对象，避免误删还在生成的结果。MySQL 短暂不可用时工作执行不得跳过发布校验，租约失效的结果只能丢弃。

## 8 对象存储选择

业务面只依赖经过验证的 S3 操作集合：上传、下载、范围读取、元数据、列举、删除，以及部署启用版本控制时的版本清理。不把 S3 的 ETag 一概当作文件 MD5，文件完整性使用应用计算的 SHA-256。

为实现无需外部云账号的一键部署，建议默认 Compose 集成一个单节点 SeaweedFS S3 服务，作为参考实现；正式锁定镜像前验证本项目全部对象操作。官方提供单节点 `weed mini` 及 Docker 运行方式。[SeaweedFS 官方仓库](https://github.com/seaweedfs/seaweedfs)

已有 S3 或 OBS 时通过部署配置切换 endpoint、region、bucket、访问凭据和寻址方式，关闭本地 `objectstore` 服务。如果“OBS”指华为云 OBS，应按实际区域 endpoint 和签名配置验证，不能只改域名就宣称全面兼容。[华为云 OBS V4 签名说明](https://support.huaweicloud.com/obs_faq/obs_faq_0274.html)

默认不启用对象版本控制，简化保留和删除；通过备份保证恢复能力。接入已开启版本控制的外部桶时，必须实现全部版本清理，不能只写删除标记。正式选型需通过上传、中文文件名、范围读取、并发访问、删除重试和备份恢复测试。

## 9 一键部署与运行管理

### 9.1 初始化与配置

交付 `compose.yaml`、固定版本镜像清单、`.env.example`、初始化工具及 `deploy.sh`。首次脚本生成随机数据库密码、S3 密钥、内部服务凭据和管理员临时密码；敏感配置置于受限权限文件，不写入仓库或公共日志。后续执行复用已有配置。

启动顺序为：持久化服务健康 → `init` 完成迁移和桶初始化 → API、扫描器与 OCR 就绪 → Worker 开始领任务 → 入口验收。管理员初始化须在数据库中具备一次性保护，不因 API 副本增加重复创建或重置。

Flyway 统一管理应用、会话等表；API 和 Worker 不自行执行竞争性迁移。升级时使用明确的迁移步骤，失败阻止新版本启动。[Spring Boot 数据初始化说明](https://docs.spring.io/spring-boot/how-to/data-initialization.html)

默认生产入口为 HTTPS：可接入已有证书，或由部署脚本生成受控内网自签证书并提示安装信任。证书域名及 OIDC 外部回调地址必须一致；公网证书获取不作为离线部署的前置条件。

### 9.2 持久卷与网络

持久卷仅用于 MySQL 数据、对象存储数据、扫描签名库及部署配置。OCR 模型可内置镜像或只读挂载；临时解析目录按任务隔离、限制容量并在终态清理。

API、数据库、存储、扫描器、OCR 均不默认发布宿主机端口；仅入口对外开放。OCR 无数据库和存储凭据；业务服务使用最小权限账号，数据库迁移账号与日常运行账号分离。容器使用非 root 用户，不挂载 Docker Socket，不执行文档中的宏或远程资源。

本地存储目录不能因 `docker compose down` 丢失；部署文档明确说明删除卷是破坏性操作。备份写入单独目标，不能只放在与业务数据相同的故障磁盘上。

### 9.3 资源、升级与恢复

默认每个 API 一个受限连接池、每个 Worker 一个重型槽位、每个 OCR 一个推理槽位。数据库最大连接预算至少覆盖 `API副本数×API池上限 + Worker副本数×Worker池上限 + 初始化及管理预留`，扩容脚本检查该预算。

资源容量以实测为准。PRD 的 8 核、16 GiB 基准仍作为技术验证起点，加入扫描器和本地对象存储后必须按实际全栈测量；不足时降低并发或调整部署建议，不沿用未验证的容量承诺。CPU 密集处理使用受限线程池，Java 虚拟线程不提升 OCR 或 diff 的实际算力。

Worker 收到停止信号后停止领新任务，在宽限期内结束当前工作；来不及完成则释放或等待租约回收。Compose 可能在超时后终止容器，因此必须依靠幂等和执行 token 恢复，不能依赖优雅退出总能成功。

首版升级允许维护窗口：停止接收新任务 → 排空或恢复可重试任务 → 备份 → 执行迁移 → 更新镜像 → 健康与功能校验。回退应用镜像不等于回退数据库结构，迁移应优先使用兼容的增加式变更。数据库与对象备份须以共同恢复点核验，并重放删除记录。

## 10 代码组织建议

```text
backend/                 Java 后端单一工程
  src/main/java/.../
    identity/            本地账号、OIDC、会话、应用凭据
    document/            文件、扫描状态、解析协议与来源映射
    comparison/          比对规则、算法、任务及结果
    job/                 领取、租约、重试、恢复和清理
    report/              HTML 与 JSON 导出
    storage/             S3 适配
    admin/               配置、配额与审计
  src/main/resources/db/migration/
  src/test/
frontend/                Vue 应用
ocr-service/             Python OCR 服务及固定模型配置
deploy/                  Nginx、镜像构建及部署辅助配置
tests/fixtures/          合成／脱敏样本与标注
docs/                    PRD、架构、部署及 API 文档
compose.yaml             最终交付的默认编排文件
deploy.sh                最终交付的一键部署入口
```

以上为设计阶段目录草案，实际目录映射见第 12 节。测试重点为真实格式提取、重复条款对齐、Unicode 映射、原图定位及多副本故障恢复。

## 11 架构验收与实施顺序

| 验收项 | 通过标准 |
| --- | --- |
| 全新环境部署 | 配置就绪后一条命令拉起；迁移、桶、管理员初始化可重复执行且不覆盖已有数据 |
| API 扩容 | 由 1 增至 2，登录请求和 OIDC 回调落到不同副本仍正常，权限停用全局生效 |
| Worker 扩容 | 由 1 增至 2，两项任务可并行；同一任务无重复发布，主体配额不翻倍 |
| OCR 扩容 | 新副本被发现并接到识别请求，模型内存受限，忙碌时有界退避 |
| Worker 崩溃 | 强制停止执行中的副本，租约回收后恢复；旧执行恢复无法覆盖新结果 |
| 缩容与取消 | 中断推理可重试；已取消／已删除任务不重新成功，临时及晚到对象被回收 |
| 幂等与限流 | 并发请求进入不同 API 副本仍只创建一个任务，限流计数共享 |
| 数据一致性 | S3 写入成功但数据库提交失败不会发布成功；孤儿对象可清理 |
| 初始化及升级 | 多副本不会重复迁移；升级保留用户、会话策略、任务、配置及存储数据 |
| 单机容量 | 测量扩容前后吞吐、延迟、CPU、内存、磁盘和连接数，确定实际可用副本上限 |

实施顺序建议：先完成 TXT 与 DOCX 的端到端比对及最小 Compose 环境，再验证 MySQL 任务租约和 API 多副本，随后接入 PDF、OCR 与原文定位，最后完成权限、报告、清理和完整故障验收。已有 PRD 的 P0 验收范围保持有效。

## 12 当前实现对应关系

当前实现保持上述同机扩容边界，目录与部分内部表结构采用更简洁的落地方式：

- Java 代码位于 `backend/src/main/java/org/contractcompare/`。身份、管理和运维接口归入 `identity/`，报告与保留逻辑归入 `comparison/`；异步执行与回收位于 `job/`。
- 比对的领取、租约、令牌和阶段耗时直接放在 `comparison_task`；报告与物理回收分别使用 `report`、`cleanup_job`。同一比较事务内更新业务状态与发布令牌，避免维护重复状态。
- OCR 服务位于 `ocr/`；网关配置与 Dockerfile 跟随各服务，TLS、备份恢复及清单工具位于 `ops/`。
- OCR 使用固定推理线程创建并调用 PP-OCRv6（CPU 默认 `small`，GPU 模式切换至 `medium` 服务端旗舰版），避免模型在短生命周期请求线程之间复用；HTTP 健康检查仍可并发响应。识别使用原图裁剪，结果坐标映射回上传原图。
- 文件与结果存放在 `subjects/{owner}/...` 前缀。按任务删除采用 25 分钟宽限，覆盖 20 分钟执行硬限；清理包括版本与删除标记。孤儿扫描使用数据库租约和持久化分页游标，只回收超过 24 小时且无数据库引用的受管对象键。
- 数据库迁移位于 `backend/src/main/resources/db/migration/`，只有 `init` 角色执行。API 与 Worker 共用同一镜像，OCR 模型与依赖通过锁定清单校验。
- 恢复工具只先启动新的恢复数据库，校验并重放独立保存的最新删除清单，成功后才生成完整服务启动命令。清单导出与独立保管作业仍需运维配置。
- 结果保留提取文字、规范化映射、来源页/区域、解析器版本与实际模型 SHA-256；任务保存提取方式和 TXT 编码，HTML/JSON 报告随任务保留。

单元测试运行方式见 [测试指南](TESTING.md)。
