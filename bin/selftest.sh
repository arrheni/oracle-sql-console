#!/usr/bin/env bash
# 离线自测：SQL 闸门 / JSON / 密码散列 / 连接池借还，不连接数据库
set -euo pipefail
APP_HOME="$(cd "$(dirname "$0")/.." && pwd)"
cd "$APP_HOME"
mkdir -p classes
javac -encoding UTF-8 -cp classes -d classes tools/SelfTest.java tools/PoolTest.java
java -cp classes SelfTest
java -cp classes PoolTest
