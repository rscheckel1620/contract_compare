<div align="center">

# Enterprise Contract Compare

**Self-Hosted Contract Comparison & Review Workbench for Legal, Procurement, and Compliance Teams**

Cross-format alignment across Word / PDF / Scanned OCR / Images / TXT · Desktop-grade side-by-side review · Explicit opt-in ignore rules · OpenAPI integration

[简体中文](README.md) | **English**

[![License](https://img.shields.io/badge/License-MITNC--1.0-087c78.svg)](LICENSE)
[![Java](https://img.shields.io/badge/JDK-21-orange.svg)](backend/pom.xml)
[![Vue](https://img.shields.io/badge/Vue-3.5%20%2B%20TypeScript-42b883.svg)](frontend/package.json)
[![Docker Compose](https://img.shields.io/badge/Docker%20Compose-v2-2496ed.svg)](compose.yaml)
[![GHCR](https://img.shields.io/badge/GHCR-Prebuilt%20Images-181717.svg)](#option-1-quick-start-with-prebuilt-ghcr-images-recommended)

[Features](#key-features) · [Screenshots](#screenshots) · [Ignore Options](#explicit-opt-in-ignore-rules) · [Quick Start](#quick-start) · [Architecture](#system-architecture) · [REST API](#rest-api--openapi-integration) · [Development](#local-development--testing)

</div>

---

## Overview

**Enterprise Contract Compare** is a fully self-hosted contract comparison and review platform built for private intranet and air-gapped environments. Designed for real-world multi-round revisions and cross-format checks (such as comparing a finalized Word draft against a signed or scanned PDF), it solves line-wrap reflow noise, CJK glyph-spacing false positives, header/footer clutter, long-document lag, and source-page verification—delivering a desktop-grade (**Beyond Compare–like**) browser workflow alongside enterprise access isolation and full auditability.

## Key Features

- **Cross-Format Parsing & 100% Offline OCR**
  - Supports `DOCX`, `DOC`, `PDF` (digital, scanned, and hybrid), `PNG`, `JPG/JPEG`, and `TXT` (with explicit `UTF-8` / `UTF-16` / `GB18030` decoding). Up to 50 MiB per file, 200 PDF pages (up to 100 OCR pages).
  - Powered by local **PaddleOCR 3.8.0 + PP-OCRv6** (unified 50-language model: `small` default for CPU; one-command **NVIDIA GPU + `medium` flagship/server edition** with `server`/`max` config aliases) and **PP-LCNet** 4-way page orientation correction. Zero external cloud OCR calls.
  - Legacy `.doc` files are normalized into `.docx` via an isolated internal LibreOffice service to preserve automatic numbering and tables; Word Tracked Changes are explicitly detected and rejected so unaccepted revisions are never silently compared.
- **Full-Text Content-Flow Alignment**
  - Default `CONTENT` mode uses a custom **24-character unique anchor chain + bounded Myers diff** across the full Unicode content stream, eliminating cascade false positives caused by Word/PDF line wraps and CJK spacing.
  - Strict legal safety by default: **numbers, amounts, dates, percent signs, negation words, punctuation, English casing, and Latin word boundaries are never silently ignored**; no silent truncation.
  - Also supports `STRICT` (line-by-line exact diff) and `IGNORE_WHITESPACE` modes.
- **Desktop-Grade (Beyond Compare Style) Review Workbench**
  - **Full-viewport layout**: collapsible history sidebar (`Ctrl+B`), resizable split panes, synchronized or independent scrolling, virtual scrolling for long contracts, natural paragraph restoration, and visible whitespace indicators.
  - **Fast navigation & review tracking**: dockable **Diff Outline** (mark each change as Confirmed / Flagged with review notes), right-hand **Global Minimap**, bottom **Character-Level Alignment Inspector**, in-page find with match jumping, moved-paragraph hints, and one-click **Copy Markdown Diff / Flagged Checklist**.
  - **Low-friction workflow**: drop 2 files at once, **Paste-to-Compare**, plus one-click **Swap & Re-compare**, **Switch Mode & Re-compare**, and **Drag-to-Replace Single Side** directly on the result screen.
- **Dual-Pane Original Source Review**
  - Click any highlighted change to inspect both original PDFs or on-demand Word page previews (backed by an access-checked bounded LRU cache and concurrent Office conversion) side by side.
  - Automatically jumps to the exact page and draws accurate highlight boxes (with zero-width gap carets on the counterpart side for pure insertions/deletions so unrelated text is never highlighted), deterministic neighbor-context disambiguation for repeated clauses, continuous scroll, synced zoom, and OCR polygon overlays.
- **Explicit Opt-In Ignore Rules with Full Audit Trail**
  - Optional toggles (all **OFF by default**): **Ignore Headers & Footers**, **Ignore Footnotes & Endnotes**, **Ignore Full/Half-Width Differences**, **Ignore Punctuation** (strictly preserving `%` and currency symbols), **Ignore English Case**, and **Custom Ignore Rules** (literal text or `/regex/` for watermarks, confidential stamps, print timestamps, or document IDs).
  - Every excluded structural item or rule match is transparently listed in the **Supplements & Audit Drawer** (with page jump links) and exported offline HTML reports.
- **Enterprise Security, Auth & Operations**
  - Private deployment, **ClamAV** antivirus scanning, strict per-user and per-application resource isolation (even admins cannot read other users' contracts).
  - Local user management (forced password change on first login, login throttling) and enterprise **OIDC** SSO (pre-authorized subjects or group allowlists).
  - Dedicated API Applications (Bearer API keys, scoped permissions, key rotation/revocation, rate limits, `Idempotency-Key` enforcement) and interactive OpenAPI/Swagger docs.
  - Self-contained offline **HTML / JSON report** export, configurable retention with background physical deletion, and consistent backup & deletion-replay restore tooling.

---

## Screenshots

### 1. Side-by-Side Diff Workbench (Outline · Natural Paragraphs · Minimap · Alignment Inspector)

![Side-by-Side Diff Workbench](docs/screenshots/02-diff-workbench.png)

### 2. Dual-Pane Original Source Review (Continuous PDF / Word Pages · Exact Highlight Boxes)

![Dual-Pane Original Source Review](docs/screenshots/04-source-review.png)

### 3. New Comparison & Explicit Ignore Rules (Built-in Watermark / Timestamp / ID Presets)

![New Comparison and Ignore Rules](docs/screenshots/01-new-comparison.png)

### 4. Supplements & Audit Drawer (Transparent Disclosure of Ignored Headers, Footers & Rules)

![Supplements and Audit Drawer](docs/screenshots/03-supplements-drawer.png)

---

## Explicit Opt-In Ignore Rules

All ignore options are **disabled by default** to guarantee rigorous contract verification. They can be set when creating a task or toggled directly on the result bar via the **Ignore Options** popover (reusing already-uploaded files without re-uploading):

| Option | API Field | Behavior & Safety Guarantee |
| --- | --- | --- |
| Ignore Headers & Footers | `ignoreHeadersFooters` | Exact XML structural exclusion for Word (`DOCX`/`DOC`); conservative margin + multi-page repetition detection for PDF / OCR scans. All excluded items are disclosed in `layoutItems`. |
| Ignore Footnotes & Endnotes | `ignoreFootnotes` | Excludes Word footnotes and endnotes from body diff and lists them separately for review. |
| Ignore Full/Half-Width | `ignoreFullHalfWidth` | Treats full-width and half-width punctuation, digits, and letters as equivalent (e.g. `，` vs `,`, `（` vs `(`, `１` vs `1`) while displaying each file's authentic characters. |
| Ignore Punctuation | `ignorePunctuation` | Focuses on substantive wording and numbers while **strictly protecting `%`, `‰`, `￥`, `$`, `€`, `£`, and `§`**. |
| Ignore English Case | `ignoreCase` | Treats `USD` and `usd` as equal while preserving original casing in the display. |
| Custom Ignore Rules | `ignorePatterns` | Newline-separated (up to 20 rules); supports plain literal text and `/regex/` (with presets for watermarks, drafts, timestamps, and contract IDs). Every match is recorded in `layoutItems`. |

---

## Quick Start

### Prerequisites

- **Platform**: Linux / macOS / Windows with Docker Engine or Docker Desktop + Compose v2 (`x86_64`)
- **Recommended Resources**: 8 vCPU, 16 GiB RAM, 20 GiB free disk space (scale accordingly for multi-replica deployments)

### Option 1: Quick Start with Prebuilt GHCR Images (Recommended)

Skip local JDK / Node.js compilation and OCR model downloads by pulling prebuilt images from GHCR:

```bash
git clone https://github.com/rscheckel1620/contract_compare.git
cd contract_compare
```

**Linux / macOS:**

```bash
bash deploy.sh --ghcr
```

**Windows PowerShell:**

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File .\deploy.ps1 -UseGhcr
```

Or run Docker Compose directly (copy `.env.example` to `.env` and fill in strong random secrets first):

```bash
docker compose -f compose.yaml -f compose.ghcr.yaml pull
docker compose -f compose.yaml -f compose.ghcr.yaml up -d --no-build --wait
```

#### Prebuilt GHCR Images

| Service | Image | Description |
| --- | --- | --- |
| `api` / `worker` / `init` | `ghcr.io/rscheckel1620/contract-compare-api:0.1.0` | Spring Boot API, async diff worker, and Flyway DB migrator |
| `gateway` | `ghcr.io/rscheckel1620/contract-compare-web:0.1.0` | Nginx gateway and Vue 3 SPA bundle (with local PDF.js assets) |
| `ocr` | `ghcr.io/rscheckel1620/contract-compare-ocr:0.1.0` | Offline PaddleOCR 3.8 + PP-OCRv6 (`small`) & orientation service |
| `ocr-gateway` | `ghcr.io/rscheckel1620/contract-compare-ocr-gateway:0.1.0` | Internal OCR reverse proxy |

> Override `IMAGE_TAG=latest` (defaults to `0.1.0`) if desired. Base infrastructure images (`mysql:8.4`, `seaweedfs:4.48`, `clamav:1.5.4`, `gotenberg:8.38.1`) are pulled automatically via `compose.yaml`.

### Option 2: Build from Source (CPU Mode)

```bash
# Linux / macOS (default PP-OCRv6 small)
bash deploy.sh

# Windows PowerShell
powershell -NoProfile -ExecutionPolicy Bypass -File .\deploy.ps1
```

### Option 3: NVIDIA GPU Acceleration + PP-OCRv6 Medium (Server / Flagship Edition)

> **Note**: PP-OCRv6 officially organizes its models into `tiny` (1.5M), `small` (7.7M, CPU default), and **`medium` (34.5M, the highest-accuracy server tier replacing PP-OCRv5 server)**. Configuration also accepts `server` and `max` as aliases for `medium`.

On hosts with an NVIDIA GPU (NVIDIA driver + NVIDIA Container Toolkit installed), enable GPU acceleration with `PP-OCRv6_medium` (`det2048` resolution, batch size `16`) in one command:

```bash
# Linux / macOS
bash deploy.sh --gpu

# Windows PowerShell
powershell -NoProfile -ExecutionPolicy Bypass -File .\deploy.ps1 -Gpu
```

Set `OCR_CUDA_CHANNEL=cu118` or `cu129` (default `cu126` for CUDA 12.x) if needed, or `OCR_DEVICE=auto` to fall back gracefully to CPU when no GPU is present. See [compose.gpu.yaml](compose.gpu.yaml) and [Deployment Guide](docs/DEPLOYMENT.md) for full details.

### First Login & Quick Demo

1. Open <http://localhost:18120> (binds to loopback by default; configure HTTPS and `PUBLIC_URL` before exposing externally—see [docs/DEPLOYMENT.md](docs/DEPLOYMENT.md)).
2. The deploy script automatically generates a local `.env` file:
   - Initial username: `admin`
   - Initial password: check `BOOTSTRAP_PASSWORD` inside `.env` (**password change is required on first login**).
3. Try it immediately using the synthetic sample files [baseline.txt](examples/contracts/baseline.txt) and [revised.txt](examples/contracts/revised.txt).

---

## Keyboard Shortcuts

| Shortcut | Action |
| --- | --- |
| `F7` / `Alt + ↓` / `j` | Jump to next difference |
| `Shift + F7` / `Alt + ↑` / `k` | Jump to previous difference |
| `Space` | Toggle current difference Confirmed / Pending |
| `Ctrl + F` | Find text across both panes (`Enter` / `Shift+Enter` to jump matches) |
| `Ctrl + O` | Open dual-pane Original Source Review |
| `Ctrl + D` | Toggle left Diff Outline panel |
| `Ctrl + I` | Toggle bottom Alignment Inspector panel |
| `Ctrl + B` | Collapse / expand history sidebar |
| `?` | Show keyboard shortcuts reference |

---

## System Architecture

```mermaid
flowchart LR
    Browser["Web Workbench<br/>Vue 3 + Element Plus + PDF.js"] --> Gateway["Gateway (Nginx)"]
    Client["External Systems / API Clients"] --> Gateway
    Gateway --> API["API Service<br/>Spring Boot / JDK 21"]
    API --> MySQL[("MySQL 8.4<br/>Tasks / Sessions / Audit")]
    API --> S3[("SeaweedFS<br/>S3 Object Storage")]
    API -.->|"DOC/DOCX Page Preview"| Office["Local Office Service<br/>LibreOffice (Internal Net)"]
    Worker["Async Worker<br/>Extract / Align / Reports"] --> MySQL
    Worker --> S3
    Worker --> ClamAV["ClamAV Antivirus"]
    Worker --> Office
    Worker --> OCRGW["OCR Gateway"] --> OCR["PaddleOCR Service<br/>PP-OCRv6 + Orientation"]
```

---

## REST API & OpenAPI Integration

Administrators can create scoped API Applications with Bearer keys under **API Integration** to embed contract comparison into CLM, OA, or procurement approval pipelines:

- Base URL: `/api/v1`
- Interactive Swagger UI: `/api/swagger` (OpenAPI spec JSON: `/api/docs`)
- API Reference: [docs/API.md](docs/API.md)
- Ready-to-run client examples: [TypeScript / Node.js](examples/compare.ts) · [Java / Spring RestClient](examples/ContractCompareExample.java)

```bash
# 1. Upload baseline and revised documents
curl -H "Authorization: Bearer $API_KEY" -F 'file=@baseline.docx' "$BASE_URL/api/v1/files"
curl -H "Authorization: Bearer $API_KEY" -F 'file=@revision.pdf'  "$BASE_URL/api/v1/files"

# 2. Create an async comparison task (idempotent, with optional ignore rules)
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

## Project Structure

```text
├── backend/           # Spring Boot 4 / JDK 21 API, async worker, diff engine, Flyway migrations
├── frontend/          # Vue 3 + TypeScript + Element Plus + PDF.js workbench
├── ocr/               # Offline PaddleOCR 3.8 + PP-OCRv6 service (CPU & GPU Dockerfiles + model lockfile)
├── office/            # Isolated internal LibreOffice conversion & preview service
├── ops/               # Consistent backup, deletion export, and isolated restore tooling
├── examples/          # Java & TypeScript API integration examples and synthetic sample texts
├── tests/             # Python unit tests for OCR geometry & restore safety gates
├── docs/              # Architecture, API, content comparison, deployment & testing docs
├── compose.yaml       # Full service orchestration (default CPU build)
├── compose.gpu.yaml   # NVIDIA GPU + PP-OCRv6 Medium override
├── compose.ghcr.yaml  # Prebuilt GHCR image override
├── deploy.sh / deploy.ps1  # One-command Linux / macOS / Windows deployment scripts
```

---

## Local Development & Testing

```bash
# Backend unit tests & build (requires JDK 21)
cd backend && ./mvnw verify

# Frontend unit tests, type-check & production build (requires Node.js >= 24.15)
cd frontend && npm ci && npm test && npm run build

# Python unit tests for OCR geometry & restore safety gates (requires Python 3.12+)
python -m unittest discover -s tests -v
```

Or build the backend container directly (executes the full Java test suite during build):

```bash
docker build -t contract-compare/api:0.1.0 -f backend/Dockerfile .
```

See [docs/TESTING.md](docs/TESTING.md) for the unit testing guide.

---

## Documentation

- [API Integration & Reference (Chinese)](docs/API.md)
- [Content-Flow Comparison & Source Alignment Design (Chinese)](docs/CONTENT_COMPARISON.md)
- [System Architecture (Chinese)](docs/ARCHITECTURE.md)
- [Production Deployment, HTTPS, OIDC & Backup/Restore (Chinese)](docs/DEPLOYMENT.md)
- [Testing Guide (Chinese)](docs/TESTING.md)
- [Third-Party Components & Model Licenses](THIRD_PARTY_NOTICES.md)

---

## Security & Disclaimer

- Text comparison assists human reviewers in locating textual changes and **does not verify seals, handwritten signatures, visual layout fidelity, or legal validity**. Always review the original documents before execution.
- Never commit `.env`, `.local/`, confidential contracts, or database/storage backups to version control.

## License

This project's source code is licensed under the **[MIT + NO CLAUDE License (MITNC-1.0)](LICENSE)** (`SPDX-License-Identifier: LicenseRef-MITNC-1.0`). Third-party software, OCR models, and base container images retain their respective upstream licenses; see [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
