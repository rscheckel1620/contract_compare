# API 接入

基础路径 `/api/v1`。管理员在“应用接入”中创建独立应用及密钥。密钥只完整显示一次；服务端只保存摘要。业务请求使用 `Authorization: Bearer <API_KEY>`。应用与用户、其他应用之间均隔离；管理员身份不隐含读取他人合同的权限。

浏览器会话接口使用 Cookie 与 CSRF，应用密钥接口不使用浏览器会话。密钥只能调用授权的业务路径，不能调用账号、管理员或配置接口。

## 完成一次比对

以下环境变量由调用方安全设置，示例不写入真实密钥：

```bash
BASE_URL=https://contracts.example.com
# API_KEY 从安全配置注入
curl -H "Authorization: Bearer $API_KEY" -F 'file=@baseline.docx' "$BASE_URL/api/v1/files"
curl -H "Authorization: Bearer $API_KEY" -F 'file=@revision.pdf' "$BASE_URL/api/v1/files"
```

上传返回 `id`、文件名、格式、大小及 SHA-256。拿到双方 ID 后创建异步任务：

```bash
curl -H "Authorization: Bearer $API_KEY" \
  -H 'Content-Type: application/json' -H 'Idempotency-Key: order-2026-001-v1' \
  -d '{"leftFileId":"LEFT_ID","rightFileId":"RIGHT_ID","mode":"CONTENT","name":"合同第二轮","leftExtractionMode":"AUTO","rightExtractionMode":"AUTO"}' \
  "$BASE_URL/api/v1/comparisons"
```

响应为 `202`，含任务 ID 和 `Location`。每 2–10 秒查询 `GET /comparisons/{id}`，直到 `SUCCEEDED`、`FAILED` 或 `CANCELED`。创建请求使用同一幂等键重试；内容变化必须换键，否则返回 `409 IDEMPOTENCY_CONFLICT`。删除后的幂等重放返回原任务墓碑，不重建任务。

TXT 默认严格按 UTF-8 解码。创建任务时可分别传入 `leftTextEncoding`、`rightTextEncoding`：`UTF-8`、`UTF-16`（带 BOM）、`UTF-16LE`、`UTF-16BE` 或 `GB18030`（兼容 GBK）。不进行猜测或乱码替换；解码失败返回异步 `INVALID_ENCODING`。

创建任务同时支持以下**显式忽略选项**（遵循严谨核对原则，全部默认关闭，不传时保持历史行为和 v1 幂等指纹不变）：

| 字段 | 类型 | 默认值 | 说明 |
| --- | --- | --- | --- |
| `ignoreHeadersFooters` | boolean | `false` | 忽略页眉页脚。Word（DOCX/DOC）按结构精确排除；PDF / 扫描件 OCR 按页边位置与跨页重复（及独立页码条）保守排除，结果列于 `layoutItems`（`HEADER_FOOTER`）。 |
| `ignoreFootnotes` | boolean | `false` | 忽略 Word 脚注与尾注，结果列于 `layoutItems`（`FOOTNOTE_ENDNOTE`）。 |
| `ignoreFullHalfWidth` | boolean | `false` | 忽略全角/半角差异（如 `，`/`,`、`（`/`(`、`１`/`1`、`Ａ`/`A`），返回结果仍保留原始字符展示。 |
| `ignorePunctuation` | boolean | `false` | 忽略标点符号差异；**仍严格保留 `%`、`‰`、`￥`、`$`、`€`、`£`、`§` 等比率与货币符号**。 |
| `ignoreCase` | boolean | `false` | 忽略英文字母大小写，返回结果仍保留原始大小写。 |
| `ignorePatterns` | string | `""` | 自定义忽略规则，换行分隔（最多 20 条、单条不超过 120 字符、总长不超过 1000 字符）。普通文本按字面匹配，`/正则/` 按正则匹配（禁止匹配空串）；规则非法时返回 `400 INVALID_IGNORE_RULES`。命中整行或行内片段均列于 `layoutItems`（`IGNORED_RULE`）。 |

编码选择、双方提取方式及上述忽略选项均保存在任务 `configuration` 快照中，也写入 HTML 报告。任何非默认选项均参与幂等请求校验（同 `Idempotency-Key` 修改选项将返回 `409 IDEMPOTENCY_CONFLICT`）。

成功后 `GET /comparisons/{id}/result?limit=200` 获取结果。`nextCursor` 非空时将它 URL 编码后传给 `cursor` 参数；每页最多 1,000 个块，不能将第一页当作完整结果。`GET /comparisons/{id}/differences` 仅返回差异，支持 `type=INSERT|DELETE|REPLACE`。

## 文件、任务与报告

| 操作 | 路径 | 权限 |
| --- | --- | --- |
| 上传 | `POST /files` | `files:write` |
| 元数据、原件 | `GET /files/{id}`、`GET /files/{id}/content` | `files:read` |
| Word 页面预览 | `GET /files/{id}/preview` | `files:read` |
| 创建、取消任务 | `POST /comparisons`、`POST /comparisons/{id}/cancel` | `comparisons:write` |
| 列表、状态、结果、差异 | `GET /comparisons...` | `comparisons:read` |
| 历史筛选分页 | `GET /comparisons/history?query=...&status=SUCCEEDED&page=1&size=30` | `comparisons:read` |
| 重命名 | `PATCH /comparisons/{id}`，正文 `{"name":"新名称"}` | `comparisons:write` |
| 创建 HTML / JSON 报告 | `POST /comparisons/{id}/reports`，正文 `{"format":"HTML"}` | `comparisons:write` |
| 报告状态、下载 | `GET /reports/{id}`、`GET /reports/{id}/content` | `reports:read` |
| 删除文件或任务 | `DELETE /files/{id}`、`DELETE /comparisons/{id}` | `resources:delete` |

原件通过安全检查前返回 `409 FILE_NOT_READY`；不会绕过扫描直接下载。原件支持 Range；Word 和 TXT 作为附件下载，保留原始字节，避免把非 UTF-8 的 TXT 错标为 UTF-8。仍被有效任务引用的文件不能单独删除。报告异步生成，状态为 `READY` 后下载；失败后可再次请求生成。

`GET /files/{id}/preview` 仅接受 DOC／DOCX，返回 `application/pdf` 与 `Cache-Control: no-store`。服务在本地临时目录生成页面预览并在转换后立即清除临时文件，不修改原件、不写入对象存储；API 进程内维护有界 LRU 内存缓存（默认最多 12 份 / 48 MiB / 15 分钟 TTL），每次命中前均重新校验文件归属、扫描状态、删除及到期状态，管理员不能读取他人的预览。客户端应完整读取一次并在当前核对视图内复用，避免每切换一个差异都重新转换。转换可能重算自动域，字体及分页不保证与用户本机 Word 完全一致。最多 200 页；忙碌时返回 `503`，格式不适用返回 `415`，无法预览返回 `422`。

任务执行状态与生命周期分别使用 `status` 和 `lifecycle`。到期或删除后立即拒绝正文读取；在线对象在后台清理。离线下载副本由调用方管理。

历史筛选支持 `from`（含）和 `until`（不含），均为带时区的 ISO 8601 时间；返回 `items`、`page`、`pageSize`、`total`，每页最大 100。旧列表接口默认只返回最近 100 条，完整历史请使用分页接口。

## 结果约定

推荐 `mode=CONTENT`，与工作台新建任务的默认模式一致：全文内容对齐，忽略中文排版空白与自动折行，保留英文词间空格、大小写、数字、否定词及标点。`STRICT` 和 `IGNORE_WHITESPACE` 继续保留历史行为。修改模式需要创建新任务，旧结果不会自动重算。

- `rows` 按双方对齐后的阅读顺序返回，类型为 `EQUAL`、`INSERT`、`DELETE`、`REPLACE`。
- 内容模式的 `rows` 是展示区域，不代表原文行或段落。修改区域已包含邻近上下文；`summary` 统计修改区域，`spans` 标记区域内真正改变的字符。
- 不存在的一侧为 `null`；每侧包含稳定 `blockId`、提取行号、规范化 `text`、原始 `originalText`、字符 `spans` 及 `source`。
- 字符区间是 Unicode 码点的零基、左闭右开索引；不是 JavaScript UTF-16 下标。`originalOffsets` 提供规范化边界到原始码点边界的映射。
- `source.page` 从 1 开始，Word / TXT 不适用时为 0；`polygon` 为原始页面坐标归一化到 `[0,1]` 的点。新 PDF 数字文本定位到文字行区域，旧结果可能只有页定位，不能将行区域误作精确字形框。
- `sourceRanges` 保留同一展示区域的全部来源，区间对应 `originalText` 的 Unicode 码点。`source` 优先指向实际变化位置，供旧客户端兼容使用。
- `layoutItems` 单独返回不计入正文差异的附加核对项，包含左右侧、完整文字、来源和原因：默认可能包含 `PAGE_NUMBER`（确认的页码）与 `HIDDEN_TEXT`（Word 隐藏文字）；启用相应忽略选项后，还会返回 `HEADER_FOOTER`（已忽略页眉页脚）、`FOOTNOTE_ENDNOTE`（已忽略脚注/尾注）与 `IGNORED_RULE`（自定义规则忽略的整行或行内片段），在 `CONTENT`、`STRICT`、`IGNORE_WHITESPACE` 三种模式下均按需返回。客户端应展示这些项目；正文无差异不代表隐藏或被忽略内容一致。旧结果可能没有此字段。
- OCR 置信度和警告独立于文字差异。结果不表示原件的签名、印章、版式或法律效力一致。
- 新结果包含双方解析器版本及 `leftModelHashes` / `rightModelHashes`，记录实际 OCR 模型归档的 SHA-256；旧结果可能没有这些字段，数字文本侧为空对象。

默认读取 60 次／分钟、写入 20 次／分钟、未完成任务 5 个，可按应用配置。限额在同机 API 副本间共享。`429` 带 `Retry-After`；超限后不要立即循环重试。

统一错误返回 `code`、`message`、`requestId` 和 `retryable`。常见 HTTP 状态：401 凭据无效，403 范围不足，404 不存在或不属当前主体，409 状态或幂等冲突，413 超限制，415 格式不符，422 无法处理，429 超限，503 依赖暂不可用。异步解析失败通过任务字段返回，查询任务本身仍为 200。

交互式 OpenAPI 文档位于 `/api/swagger`，需浏览器登录。部署中的 `/api/docs` 返回自动生成的描述文件。

## Java 与 TypeScript 示例

[Java / Spring RestClient 示例](../examples/ContractCompareExample.java) 可加入已有 Java 21 / Spring Boot 项目，依赖 Spring Web 与 Jackson JSON 转换器。[TypeScript / Node.js 示例](../examples/compare.ts) 使用 Node 原生 Fetch、FormData 和随机数，不把应用密钥放入浏览器代码。

两者从环境读取 `CONTRACT_API_KEY`、`CONTRACT_BASE_URL`，接收两侧文件路径，演示上传、幂等创建、轮询和完整结果分页。调用方应按业务需要补充 429 的 `Retry-After` 等待、503 重试和结果存储；重试创建必须使用原幂等键，不能每次生成新键。
