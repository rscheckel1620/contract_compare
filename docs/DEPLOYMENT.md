# 部署与维护

适用于同一台 Linux x86_64 服务器或 Docker Desktop。默认 Compose 使用 MySQL 8.4、SeaweedFS S3、ClamAV、Java API/Worker、本地 Office 转换服务、PaddleOCR CPU 服务和 Nginx；不需要 Redis、消息队列或多机编排。

## 首次部署

准备至少 8 核、16 GiB 可用内存和 20 GiB 空闲磁盘。内存是整个部署的资源预算，不能用宿主机总内存代替 Docker 可用内存。已有其他容器时，应额外预留空间。OCR 每个副本限制 2 GiB、2 CPU，Worker 1 GiB、2 CPU。

在仓库根目录运行 `bash deploy.sh` 或 `powershell -NoProfile -ExecutionPolicy Bypass -File .\deploy.ps1`。脚本生成随机 `.env`，构建镜像、启动依赖、执行 Flyway 迁移并等待健康检查。首次下载依赖、OCR 模型和病毒库可能较慢。

## GPU 加速与 PP-OCRv6 服务端旗舰版（Medium）

PP-OCRv6 官方提供 `tiny`（1.5M）、`small`（7.7M，CPU 默认）与 `medium`（34.5M，服务端最高精度旗舰版，对应原 v5 的 server 档位，配置中兼容别名 `server` / `max`）三档模型。若部署环境配备 NVIDIA GPU（已安装 NVIDIA 驱动与 NVIDIA Container Toolkit），可直接启用 GPU 加速并切换至 `PP-OCRv6_medium`：

```bash
# Linux / macOS
bash deploy.sh --gpu

# Windows PowerShell
powershell -NoProfile -ExecutionPolicy Bypass -File .\deploy.ps1 -Gpu
```

或使用原生 Compose 命令：

```bash
docker compose -f compose.yaml -f compose.gpu.yaml up -d --build --wait
```

- 默认使用 `paddlepaddle-gpu==3.3.1`（`cu126` 渠道，兼容 CUDA 12.x；旧版 CUDA 11.8 可设置 `OCR_CUDA_CHANNEL=cu118`，Blackwell 可设置 `cu129`），检测分辨率默认提升至 `2048`、识别批大小提升至 `16`，并预留 4 GiB 内存。
- 支持环境变量 `OCR_DEVICE=gpu:0`（默认）、`gpu:1` 或 `auto`（无可用 GPU 时自动回退 CPU）。
- 无 GPU 但具备高配多核 CPU 时，也可仅在 `.env` 中设置 `OCR_MODEL_TIER=medium`（或 `server` / `max`）再运行常规 `bash deploy.sh` 启用最高精度模型。
- 实际生效的模型规格与运行设备会通过 `GET /health` 暴露，并自动记录到任务结果与离线 HTML 报告的 `parserVersion` 字段中。

旧版 DOC 解析和 DOC／DOCX 原文页面预览依赖 `office` 服务，使用固定摘要的 Gotenberg 镜像内 LibreOffice；额外限制 1.5 GiB 内存、2 CPU、`OFFICE_CONCURRENCY=2`。部署目录须包含 `office/server.py`，此文件只读挂载到容器。服务仅连接 `office-internal` 内部网络，由 API／Worker 访问，不开放主机端口。更新脚本后重新创建 `office` 容器；仅重启 Worker 不会加载新的服务代码。预览不写入数据库或对象存储，API 进程内提供受访问校验保护的有界 LRU 内存缓存。详见 [内容比对设计](CONTENT_COMPARISON.md)。

默认入口为 `http://localhost:18120`，只绑定回环地址。账号 `admin` 使用 `.env` 中的 `BOOTSTRAP_PASSWORD`，首次登录必须改密。保管 `.env`；后续重新运行部署脚本不会覆盖它，也不会重置已有管理员。

`CONFIG_ENCRYPTION_KEY` 是 32 字节随机值的 64 位十六进制表示，用于加密 OIDC Client Secret。备份时必须保存该密钥。不能只换环境变量来轮换：旧密文将无法解密，应在维护窗口重设 OIDC 配置。数据库密码与 S3 凭据也不能只修改 `.env`，须同时更新对应服务中的凭据。

## HTTPS 入口

生产访问需使用由组织认可 CA 签发的证书，将证书链和私钥放在 `.local/tls/fullchain.pem` 与 `.local/tls/privkey.pem`。限制私钥文件权限，并在 `.env` 设置：

```dotenv
PUBLIC_URL=https://contracts.example.com
COOKIE_SECURE=true
ALLOW_HTTP_OIDC=false
```

随后启动示例 TLS 入口：

```bash
docker compose -f compose.yaml -f compose.tls.yaml up -d --build --wait
```

示例仅开放 HTTPS 443，不开放公网 HTTP。原回环 HTTP 入口仍可用于本机健康检查；启用 Secure Cookie 后登录应统一使用 HTTPS。也可复用组织已有的反向代理，将流量转发到回环端口，并保留外部 Host。不要把 MySQL、S3、OCR 或 ClamAV 端口直接映射到公网。

证书续期后重新加载 TLS 容器：`docker compose -f compose.yaml -f compose.tls.yaml exec tls nginx -s reload`。本仓库不自动申请证书。

## 同机多副本

分别调整 `.env` 中的 `API_REPLICAS`、`WORKER_REPLICAS`、`OCR_REPLICAS` 并重跑部署脚本，或显式运行：

```bash
docker compose up -d --no-build --wait --scale api=2 --scale worker=2 --scale ocr=2
```

Nginx 使用 Docker DNS 解析当前副本；会话、幂等、API 限流、任务租约和发布令牌存储在 MySQL。每个 Worker 同时处理一个比对任务。OCR 同时请求数由副本数限制；不要通过无限增加 Worker 来代替排队。

部署脚本会在 API 就绪后重建入口，清除旧容器地址缓存。手工重建 API 后也可运行 `docker compose up -d --no-build --no-deps --force-recreate --wait gateway`。该步骤会短暂中断入口连接；当前部署流程不承诺零停机更新。

API/Worker 连接池各最多 8 个连接；MySQL 默认最多 80 个连接。增加副本时同步复核数据库连接数、内存、磁盘和 CPU。入口、数据库和对象存储仍是单实例，同机扩容不提供机器故障高可用。

## 统一身份与 API 接入

在管理员“系统管理 → 统一身份”配置 Issuer、Client ID 和 Secret。回调地址为 `PUBLIC_URL/login/oauth2/code/organization`，应在身份提供方精确登记。客户端需支持 Authorization Code、PKCE S256、openid profile email。

默认仅允许预授权的 `(issuer, subject)` 登录；也可选择组白名单，精确匹配指定声明中的组名。邮箱相同不会合并账号。OIDC 用户停用后即失效，密码重置由身份提供方处理。保留一个可用本地管理员便于维护。

“测试连接”只验证发现文档可访问，不能代替一次真实登录。保存配置会使已有 OIDC 会话失效。`ALLOW_HTTP_OIDC=true` 仅用于隔离的本机测试身份服务。

外部业务系统使用“应用接入”创建的 Bearer Key。应用具有独立文件归属、权限范围、配额和速率限制；浏览器用户凭据与应用凭据不能互换。接入步骤见 [API 文档](API.md)。

## 保留、删除与故障处理

新任务默认保留 30 天；管理员修改策略只影响之后创建的任务。未关联有效任务的上传文件在 24 小时后清理；审计默认保留 180 天。主动删除和到期会立即阻止读取原件、结果和报告。

物理删除异步执行，通常保留 **25 分钟处理宽限期**，用于等待旧 Worker 的 20 分钟硬处理时限结束，避免停止中的进程再次写入。清理包含对象历史版本和删除标记；失败每 5 分钟重试。“系统管理”可见待清理数和重试数。已下载文件、备份和外部存储快照不受在线删除控制，须按组织的独立策略到期销毁。

Worker 使用 60 秒租约、10 秒心跳；失败可重试至 3 次。过期租约由可用 Worker 回收，发布结果时检查领取令牌。排队超过 30 分钟或处理超过 20 分钟会结束任务，避免永久运行。恢复速度受底层服务可用性和资源负载影响。

```bash
docker compose ps
docker compose logs --tail 100 api worker ocr scanner
```

管理员状态页检查 MySQL、S3、病毒扫描与 OCR。不要把包含凭据的 `.env`、容器环境或真实合同用于问题反馈。日志使用任务 ID 和错误类别定位，界面不返回内部堆栈。

## 升级与回退

1. 在测试部署验证目标版本的镜像、迁移和实际文件链路，记录镜像摘要和 `ocr/models.lock.json`。
2. 暂停入口并等待在途任务完成；备份数据库、对象存储、配置密钥和旧镜像。
3. 使用新源码/镜像运行部署脚本。`init` 容器只执行一次迁移；运行中的 API/Worker 不执行迁移。
4. 检查健康、管理员登录、上传、比对、报告和权限隔离，再开放入口。

Flyway 已执行的迁移文件不可修改。出现兼容性问题时，优先修复后前进；需要回退数据库结构时，应恢复升级前的**整套一致备份**，不能只换旧镜像。恢复会回到备份时点，之后的数据需另行处置。

## 备份与恢复

项目提供 `python ops/backup.py <备份目录>`，在仓库根目录执行。它只操作当前 Compose 项目：记录正在运行的服务，暂时停止这些服务，归档 MySQL、对象存储和 ClamAV 命名卷，复制 `.env`，记录镜像与校验和，然后恢复原来运行的服务。备份需要维护窗口，目标目录必须为空；应将整个目录加密存放到独立介质。

恢复工具为 `python ops/restore.py <备份目录> --project <新的隔离项目名> --deletions <最新删除清单.json>`，只允许恢复到尚不存在的命名卷。它校验删除清单的来源、时间、安装标识与每个资源的归属，先仅启动恢复数据库，在同一事务中重放任务、文件与报告的删除状态并重新安排对象清理，成功后才输出完整服务启动命令。旧任务的幂等记录继续保留。失败时应用保持停止，不会覆盖当前环境。

删除清单必须来自原部署，独立于待恢复备份保管。先在联网准备机执行 `docker compose build deletion-export`，离线环境需额外保存并加载 `contract-compare/maintenance:0.1.0`。原部署运行 `docker compose up --no-deps deletion-export`，将清单写入 `.local/recovery/deletions.json`；设置 `RESTORE_DIRECTORY` 可改为独立的受控挂载目录。非默认项目还须设置 `RESTORE_SOURCE_PROJECT` 为真实 Compose 项目名。清单仅包含资源与归属 ID，不含正文、文件名或口令，但仍应限制访问。

导出使用一致性快照，覆盖范围截至 `exportedAt`，不能覆盖之后的删除。恢复切换前应暂停原环境写入并再次导出；灾难恢复时应提供独立保存且覆盖恢复窗口的最新记录。工具能拒绝早于备份或属于其他部署的清单，但不能凭本地文件证明其为全局最新版本。没有足够新且可信的删除记录时，不应开放旧数据；不能用备份自带的旧删除状态冒充增量重放。定期导出与独立保存的作业须由运维配置。

先在隔离网络和不同入口端口验证恢复：用户与应用归属、删除记录、报告、OIDC 密钥解密、待处理任务和模型版本均需复核。验证前不要把恢复出来的旧数据开放给用户；恢复后 Worker 会重新执行到期处理。删除重放只应在数据库单独运行的恢复环境执行，勿在业务运行期间手动启动 `deletion-replay`。

建议至少每日备份并在正式上线前完成恢复演练。备份包含合同及密钥，应有独立访问权限、保留期限和销毁记录。

另提供 `compose.archive.yaml` 与 `ops/volume_archive.py`，通过显式挂载数据卷进行无网络归档；必须先停写并使用空恢复卷。请在目标运维环境按实际权限验证备份与恢复流程。

## 无公网运行

联网准备机须预先构建全部项目镜像，下载所有基础镜像、OCR 模型和最新病毒库。使用 `docker image save -o images.tar ...` 导出 Compose 中的镜像，离线机使用 `docker image load -i images.tar` 导入，并恢复预置的 ClamAV 数据卷。镜像已包含前端资源、Python 依赖与模型；核心处理不从 CDN 下载字体或脚本。

离线环境使用 `docker compose up -d --no-build --pull never --wait`。未预置病毒库时 ClamAV 无法就绪，系统会拒绝绕过安全扫描。病毒库需要通过受控渠道定期更新；OIDC 仍需能够访问组织配置的身份服务。开发构建缓存不是正式离线交付包，交付时须提供镜像摘要与校验清单。
