# 测试指南

本项目内置后端、前端与运维脚本的自动化单元测试，全部使用纯合成输入，不依赖外部网络或真实合同文档。

## 后端单元测试（Java / JUnit 5）

需要 JDK 21：

```bash
cd backend
./mvnw verify
```

或直接通过 Docker 构建（构建阶段会自动执行完整单元测试）：

```bash
docker build -t contract-compare/api:0.1.0 -f backend/Dockerfile .
```

测试覆盖：
- `ContentDiffEngineTest` / `DiffEngineTest`：跨换行重排、中文间距、金额/日期/否定词/标点、英文词界、重复条款、Unicode 映射、跨页来源与复杂度预算回退
- `CompareOptionsTest`：忽略页眉页脚、脚注/尾注、全半角、标点（保留 `%` 与货币符号）、大小写及自定义字面/正则忽略规则
- `ExtractorTest` / `WordContentTest` / `LegacyDocTest`：DOCX/DOC/PDF/TXT 提取、自动编号、隐藏文字、页码字段、修订记录拦截与加密 PDF 拒绝
- `PreviewServiceTest` / `OrphanReconcilerTest`：原文预览权限前置校验、临时文件清理与孤儿对象回收

## 前端单元测试与构建检查（Vitest / TypeScript）

需要 Node.js >= 24.15：

```bash
cd frontend
npm ci
npm test
npm run build
```

测试覆盖：
- `tests/diff.test.ts`：差异过滤、修改区域跳转、统计汇总与忽略选项展示逻辑
- `tests/preview.test.ts`：原文定位匹配、重复条款候选与上下文消歧
- `tests/source-pdf.test.ts`：PDF 页面渲染取消、画布释放时序与高亮坐标计算

## 运维与 OCR 几何单元测试（Python）

需要 Python 3.12+（`test_ocr_geometry.py` 需要 `numpy`）：

```bash
python -m unittest discover -s tests -v
```

测试覆盖：
- `tests/test_ocr_geometry.py`：四方向（0°/90°/180°/270°）OCR 检测框坐标逆映射校验
- `tests/test_deletion_inventory.py`：恢复前删除清单结构、来源项目、时间与资源 ID 校验
- `tests/test_restore_gate.py`：事务重放失败时阻断应用启动命令生成的安全保护

## 接口集成示例

项目在 `examples/` 目录下提供合成演示文本（`examples/contracts/baseline.txt`、`revised.txt`）以及 Java 与 TypeScript 接入示例，可在本地部署就绪后按 [API 文档](API.md) 进行端到端接口联调。
