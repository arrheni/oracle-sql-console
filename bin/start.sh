#!/usr/bin/env bash
set -euo pipefail

APP_HOME="$(cd "$(dirname "$0")/.." && pwd)"
cd "$APP_HOME"
if [ ! -d classes ]; then
  echo "[ERROR] 请先执行 bin/build.sh" >&2
  exit 1
fi
if [ ! -f config/app.properties ]; then
  echo "[ERROR] 请先复制 config/app.properties.example 为 app.properties" >&2
  exit 1
fi

# 正式环境使用 JDK 8；若临时用 JDK 9+ 运行，需要显式开放 jdk.httpserver 模块
JAVA_VER="$(java -version 2>&1 | head -1 | sed -n 's/.*version "\([0-9][0-9]*\).*/\1/p')"
MODULE_ARGS=""
if [ "$JAVA_VER" != "1" ] && [ "$JAVA_VER" -ge 9 ] 2>/dev/null; then
  MODULE_ARGS="--add-modules jdk.httpserver"
fi

# shellcheck disable=SC2086
exec java $MODULE_ARGS \
     -Dapp.home="$APP_HOME" \
     -Dfile.encoding=UTF-8 \
     -cp "classes:lib/ojdbc8.jar:config" \
     com.intra.sqlconsole.Main
