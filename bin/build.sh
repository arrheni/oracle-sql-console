#!/usr/bin/env bash
# 离线构建：只依赖 JDK 8 与 lib/ojdbc8.jar
set -euo pipefail

APP_HOME="$(cd "$(dirname "$0")/.." && pwd)"
cd "$APP_HOME"

if ! command -v javac >/dev/null 2>&1; then
  echo "[ERROR] 未找到 javac，请先安装 OpenJDK 8 开发包（RHEL: java-1.8.0-openjdk-devel）" >&2
  exit 1
fi

# 必须用 JDK 8 编译：使用更高版本 JDK 会生成 JDK 8 无法加载的字节码
JAVAC_VER="$(javac -version 2>&1 | head -1 | sed -n 's/.*javac \([0-9][0-9]*\).*/\1/p')"
if [ "$JAVAC_VER" != "1" ]; then
  echo "[ERROR] 当前 javac 不是 JDK 8（检测到的主版本：$JAVAC_VER）。请切换到 JDK 8 后重试。" >&2
  exit 1
fi

if [ ! -f lib/ojdbc8.jar ]; then
  echo "[ERROR] 缺少 $APP_HOME/lib/ojdbc8.jar，请把 ojdbc8.jar 放到 lib 目录" >&2
  exit 1
fi

rm -rf classes
mkdir -p classes
find src -name '*.java' -print > classes/sources.list

javac -encoding UTF-8 \
      -cp lib/ojdbc8.jar \
      -d classes @classes/sources.list

rm -f classes/sources.list

# 写入构建标识：启动日志、/health 与响应头 X-App-Version 都会带上，
# 升级后可直接确认线上运行的是新包而不是残留的旧 process/旧 classes。
APP_VERSION="${APP_VERSION:-1.2.0}"
BUILT_AT="$(date '+%Y-%m-%dT%H:%M:%S%z')"
{
  echo "version=$APP_VERSION"
  echo "builtAt=$BUILT_AT"
} > classes/build-info.properties

echo "[OK] 编译完成（JDK 8 字节码）：$APP_HOME/classes"
echo "[OK] 构建版本：$APP_VERSION（$BUILT_AT）"
