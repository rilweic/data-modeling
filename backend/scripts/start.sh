#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
APP_HOME="$(cd "${SCRIPT_DIR}/.." && pwd)"
APP_NAME="data-modeling-backend"
MAIN_CLASS="com.datamodeling.DataModelingApplication"
PID_FILE="${APP_HOME}/run/${APP_NAME}.pid"
LOG_DIR="${APP_HOME}/logs"
LOG_FILE="${LOG_DIR}/${APP_NAME}.log"
MODE="${1:-background}"

mkdir -p "${APP_HOME}/run" "${LOG_DIR}"

if [ -f "${PID_FILE}" ]; then
  EXISTING_PID="$(cat "${PID_FILE}")"
  if kill -0 "${EXISTING_PID}" 2>/dev/null; then
    echo "${APP_NAME} is already running (PID: ${EXISTING_PID})"
    exit 0
  else
    rm -f "${PID_FILE}"
  fi
fi

JAVA_BIN="${JAVA_HOME:+${JAVA_HOME}/bin/}java"
JAVA_OPTS="${JAVA_OPTS:--Xms256m -Xmx512m}"
CLASSPATH="${APP_HOME}/app/${APP_NAME}.jar:${APP_HOME}/lib/*"

if [ "${MODE}" = "foreground" ]; then
  echo "Starting ${APP_NAME} (Thin JAR, foreground)..."
  echo $$ > "${PID_FILE}"
  exec "${JAVA_BIN}" ${JAVA_OPTS} \
    -cp "${CLASSPATH}" \
    "${MAIN_CLASS}" \
    --spring.config.additional-location="file:${APP_HOME}/config/"
fi

echo "Starting ${APP_NAME} (Thin JAR)..."
nohup "${JAVA_BIN}" ${JAVA_OPTS} \
  -cp "${CLASSPATH}" \
  "${MAIN_CLASS}" \
  --spring.config.additional-location="file:${APP_HOME}/config/" \
  >> "${LOG_FILE}" 2>&1 &

NEW_PID=$!
echo "${NEW_PID}" > "${PID_FILE}"
echo "${APP_NAME} started (PID: ${NEW_PID}), logs: ${LOG_FILE}"
