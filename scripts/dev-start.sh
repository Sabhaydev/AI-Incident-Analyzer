#!/usr/bin/env bash
# Starts the AI service, backend and frontend for local development (no Docker needed). Ctrl+C stops all three.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
trap 'kill 0' EXIT

cd "$ROOT/ai-service"
if [ ! -d .venv ]; then python3 -m venv .venv && .venv/bin/pip install -q -r requirements.txt; fi
PY=.venv/bin/python; [ -x "$PY" ] || PY=.venv/Scripts/python
"$PY" -m uvicorn app.main:app --port 8000 &

(cd "$ROOT/backend" && mvn -q spring-boot:run) &

cd "$ROOT/frontend"
[ -d node_modules ] || npm install --no-audit --no-fund
npx ng serve --port 4200 &

echo "Open http://localhost:4200 (backend :8080, AI service :8000)"
wait
