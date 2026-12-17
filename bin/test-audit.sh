#!/usr/bin/env bash
# 离线链路测试：伪 JDBC 驱动 + 真实 HTTP 请求，不连接任何 Oracle。
# 覆盖 静态资源/版本头 -> 登录(含 401) -> 执行 DML -> SELECT 分页查询 -> /api/logs 可见 -> 管理员审计/用户/统计。
set -euo pipefail
APP_HOME="$(cd "$(dirname "$0")/.." && pwd)"
cd "$APP_HOME"

if [ ! -d classes/com/intra/sqlconsole ]; then
  echo "[ERROR] 未找到编译产物，请先执行 bin/build.sh" >&2
  exit 1
fi

javac -encoding UTF-8 -cp classes -d classes tools/HttpAuditTest.java
java -cp classes HttpAuditTest
