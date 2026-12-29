#!/usr/bin/env bash
set -euo pipefail
cd -- "$(dirname -- "$0")"

use_gpu=false
use_ghcr=false
for arg in "$@"; do
  case "$arg" in
    --gpu) use_gpu=true ;;
    --ghcr) use_ghcr=true ;;
    *) echo "Unknown option: $arg (supported: --gpu, --ghcr)" >&2; exit 1 ;;
  esac
done

if [[ ! -f .env ]]; then
  command -v openssl >/dev/null || { echo 'OpenSSL is required to generate deployment secrets.' >&2; exit 1; }
  umask 077
  {
    printf 'HTTP_PORT=18120\nAPI_REPLICAS=1\nWORKER_REPLICAS=1\nOCR_REPLICAS=1\n'
    for key in DB_PASSWORD DB_ROOT_PASSWORD S3_ACCESS_KEY S3_SECRET_KEY BOOTSTRAP_PASSWORD; do
      printf '%s=%s\n' "$key" "$(openssl rand -hex 24)"
    done
    printf 'CONFIG_ENCRYPTION_KEY=%s\n' "$(openssl rand -hex 32)"
  } > .env
fi

http_port=$(sed -n 's/^HTTP_PORT=//p' .env | tr -d '\r'); http_port=${http_port:-18120}
api_replicas=$(sed -n 's/^API_REPLICAS=//p' .env | tr -d '\r')
worker_replicas=$(sed -n 's/^WORKER_REPLICAS=//p' .env | tr -d '\r')
ocr_replicas=$(sed -n 's/^OCR_REPLICAS=//p' .env | tr -d '\r'); ocr_replicas=${ocr_replicas:-1}
[[ "$api_replicas" =~ ^[1-9][0-9]*$ && "$worker_replicas" =~ ^[1-9][0-9]*$ && "$ocr_replicas" =~ ^[1-9][0-9]*$ ]] || { echo 'Invalid replica count.' >&2; exit 1; }

compose_args=()
if [[ -n "${COMPOSE_FILE:-}" ]]; then
  IFS=':' read -r -a existing_files <<< "$COMPOSE_FILE"
  for f in "${existing_files[@]}"; do compose_args+=(-f "$f"); done
else
  compose_args=(-f compose.yaml)
fi
if [[ "$use_gpu" == "true" ]]; then
  if ! command -v nvidia-smi >/dev/null 2>&1; then
    echo 'Warning: nvidia-smi not found on host; ensure NVIDIA driver & Container Toolkit are installed.' >&2
  fi
  compose_args+=(-f compose.gpu.yaml)
fi
if [[ "$use_ghcr" == "true" && -f compose.ghcr.yaml ]]; then
  compose_args+=(-f compose.ghcr.yaml)
fi

if [[ "$use_ghcr" == "true" && "$use_gpu" == "false" && -f compose.ghcr.yaml ]]; then
  docker compose "${compose_args[@]}" pull
  docker compose "${compose_args[@]}" up -d --no-build --wait --wait-timeout 600 --scale "api=$api_replicas" --scale "worker=$worker_replicas" --scale "ocr=$ocr_replicas"
else
  docker compose "${compose_args[@]}" up -d --build --wait --wait-timeout 600 --scale "api=$api_replicas" --scale "worker=$worker_replicas" --scale "ocr=$ocr_replicas"
fi
# Discard old upstream addresses after API containers receive new IPs.
docker compose "${compose_args[@]}" up -d --no-build --no-deps --force-recreate --wait gateway
echo "Contract Compare is ready. URL: http://localhost:${http_port}"
if [[ "$use_gpu" == "true" ]]; then
  echo 'OCR GPU mode enabled (PP-OCRv6 medium / server edition).'
fi
echo 'Initial account: admin. Read BOOTSTRAP_PASSWORD in .env locally; change it on first login.'
