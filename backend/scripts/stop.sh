#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
APP_HOME="$(cd "${SCRIPT_DIR}/.." && pwd)"
APP_NAME="data-modeling-backend"
PID_FILE="${APP_HOME}/run/${APP_NAME}.pid"

if [ ! -f "${PID_FILE}" ]; then
  echo "${APP_NAME} is not running (no PID file found)."
  exit 0
fi

PID="$(cat "${PID_FILE}")"
if ! kill -0 "${PID}" 2>/dev/null; then
  echo "${APP_NAME} is not running (stale PID ${PID}). Cleaning up."
  rm -f "${PID_FILE}"
  exit 0
fi

echo "Stopping ${APP_NAME} (PID: ${PID})..."
kill "${PID}"
for _ in $(seq 1 30); do
  if ! kill -0 "${PID}" 2>/dev/null; then
    rm -f "${PID_FILE}"
    echo "${APP_NAME} stopped."
    exit 0
  fi
  sleep 0.5
done

echo "Force killing ${APP_NAME} (PID: ${PID})..."
kill -9 "${PID}" 2>/dev/null || true
rm -f "${PID_FILE}"
echo "${APP_NAME} force stopped."
