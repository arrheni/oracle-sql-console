# Oracle 数据补录控制台（内网离线版）

面向内网 RHEL 环境的 Oracle 11g 数据补录工具：浏览器提交 INSERT / UPDATE / DELETE 脚本，服务端在单事务中执行、失败回滚，并把每一次执行（含被前端/服务端阻断的尝试）完整记入 Oracle 审计表。管理员可管理用户、查看所有人的 SQL 与执行统计。

## 一、核心约束与技术决策

| 约束 | 决策 |
|---|---|
| 内网无外网、只有 RHEL 源 | 后端零第三方依赖，只用 JDK + `com.sun.net.httpserver`；`javac` 直接编译，无 Maven/Node/npm |
| 目标 Java 为 OpenJDK 8 | RHEL **7 / 8** 官方源均提供 `java-1.8.0-openjdk-devel`，无需外网或第三方仓库 |
| 已有 `ojdbc8.jar` | 放在 `lib/ojdbc8.jar`，启动时校验存在；不依赖外网下载 |
| 执行目标有多个数据库 | 元数据库（用户/审计）+ 多个目标连接池；用户在执行台下拉选择，审计记录 `DB_NAME` |
| Oracle 11g | SQL 分页用 `ROWNUM` 兼容写法；不使用 12c+ 特性 |
| 前端也要在无网环境运行 | 所有 CSS/JS 本地托管，无 CDN、无外部字体 |

> **驱动版本要求**：`ojdbc8` 中的 “8” 指最低运行时 JDK 8（JDBC 4.2），不是数据库版本。本项目是 **JDK 8 + Oracle 11g**，推荐 **Oracle 19c 的 `ojdbc8.jar`（19.x，如 19.25.0.0）**——19.x 驱动与 Oracle 11.2.0.4 的互操作认证为 Yes，且完全支持 JDK 8。`ojdbc11.jar` 需要 JDK 11+，本项目不使用。详见 `lib/README.txt`。

## 二、功能

- 登录认证：PBKDF2-SHA256 密码散列 + httpOnly / SameSite=Strict 会话 Cookie，会话重启失效
- 角色：`USER` 执行补录并查看自己的历史；`ADMIN` 额外可管理用户、查看全部审计与统计
- SQL 执行：**用户在下拉框选择目标数据库**；多语句在该目标库单事务执行，语句级超时，失败整体回滚
- **SELECT 查询**：只读通道执行，结果按页返回（列名 + 类型 + 行数组），界面呈现为结果网格，支持上一页/下一页
  - 默认每页 200 行，单页上限 2000 行（`query.page.size` / `query.max.rows`），不会把大表整表拉回浏览器
  - 只取当前页 + 1 行判断是否还有更多，不执行 `COUNT(*)`，大表也不会被全表扫描
  - `SELECT ... FOR UPDATE`（会加锁）、`SELECT ... INTO`（PL/SQL 赋值语法）一律阻断
  - 查询与补录语句不能混在一次提交里，需分开执行
- 多库审计：每条记录带 `DB_NAME`，自己/管理员都可按库筛选；维护账号与审计表集中在元数据库
- 双重阻断：**前端即时预检 + 服务端强制校验**
  - 仅允许 SELECT / INSERT / UPDATE / DELETE
  - UPDATE / DELETE 必须带 WHERE
  - 阻断 `WHERE 1=1`、`'a'='a'`、`1<>2` 等恒真条件：只检查 WHERE 条件本身，
    SET / VALUES 里的 `1=1`、`'a'='a'` 是待写入的数据，不会误伤；SELECT 里的 1=1 也不阻断
  - 字符串字面量与注释中的内容不会伪装成 WHERE / 分号绕过
  - 长度 8000 字符、单次最多 20 条语句
  - **行数阈值**：单次提交中 UPDATE / DELETE 变更超过 `exec.max.affected.rows`（默认 50）行即阻断并整体回滚；按「单条语句」与「本次提交累计」双重判定，拆成多条小语句同样会被拦下；审计记为 `BLOCKED`（INSERT 不受此限制）
- 审计：用户、时间、完整 SQL、类型、状态、行数、错误信息、来源 IP、requestId、耗时；支持按用户/状态/类型/日期/关键字筛选与分页（SELECT 同样留痕，`行数` 列为返回行数）
- **导出 CSV**：执行台与审计页都能按当前筛选条件导出 CSV（含完整 SQL 原文、UTF-8 BOM、公式注入防护），单次上限 `audit.export.max.rows`
- 界面：响应式控制台（深色品牌栏 / SQL 编辑器状态栏 / 语句逐条预检 / **查询结果网格（列类型、行号、NULL 灰显、翻页）** / 筛选表格 / 统计卡片），全部资源本地托管
  - **宽屏优先**：主区最大 1760px，右侧规则栏固定 340–380px；审计表格自带表头吸顶与内部滚动
  - **长 SQL 显示**：审计列表的 SQL 列最多显示 3 行（悬停看前 800 字符预览），点「查看」打开加宽弹窗看全文，弹窗内可滚动并一键复制 SQL
  - **SQL 语法高亮**：编辑器（叠加层实现，光标与高亮逐字符对齐）、预检语句列表、审计单元格、详情弹窗统一高亮关键字 / 函数 / 字符串 / 数字 / 注释 / 绑定变量
  - **SQL 格式化**：一键把关键字大写、子句换行、`AND`/`OR` 缩进、长列表按逗号折行；只重排空白、不改写任何实义内容，
    格式化后自动做 token 序列自检，不一致就原样返回；可一键撤销（`Ctrl+Shift+F`）
  - **暗色模式**：右上角切换，选择记在 localStorage，未选择时跟随系统 `prefers-color-scheme`；语法高亮与徽标配色随主题切换
  - 体验细节：`Ctrl+Enter` 执行、Tab 缩进、筛选回车查询与重置、每页条数可选、慢语句（≥5 秒）标红、失败/阻断行左侧色条、表格斑马纹、加载态与空态图标
- 执行统计：支持 **本周 / 本月 / 本年 / 自定义** 四个时间维度，含汇总卡片、执行趋势柱状图（按天或按月分桶）、按语句类型分布；按用户 / 按数据库改为 **Top N 排行 + 占比条 + 「其他」折叠**，条目再多也不会把页面撑成长表格
- 运维接口：`/health`、`/ready`；结构化 JSON 日志；SIGTERM 优雅关闭

## 三、目录结构

```
oracle-sql-console/
├── bin/build.sh          离线编译
├── bin/start.sh          启动入口（systemd 调用）
├── bin/selftest.sh       不连库的规则/序列化自测
├── bin/test-audit.sh     伪 JDBC 驱动 + 真实 HTTP 的审计链路测试（不连 Oracle）
├── config/app.properties.example
├── lib/ojdbc8.jar        需自行放入（唯一外部依赖）
├── sql/001_init.sql      Oracle 建表/索引/序列/初始管理员（可重复执行）
├── sql/002_multidb.sql   旧库升级：新增 DB_NAME 与 RUNNING 状态
├── src/                  Java 源码（feature-first）
├── tools/                后端离线自测与审计链路测试源码
├── tests/                前端离线测试 + 可选浏览器端到端测试
├── webroot/              前端静态资源（本地 CSS/JS，无 CDN）
└── README.md
```

## 四、部署步骤（RHEL 7 / RHEL 8）

### 1. 安装 JDK 8

```bash
# RHEL 7
sudo yum install -y java-1.8.0-openjdk java-1.8.0-openjdk-devel
# RHEL 8
sudo dnf install -y java-1.8.0-openjdk java-1.8.0-openjdk-devel

java -version   # 应显示 openjdk version "1.8.0_xxx"
javac -version  # 应显示 javac 1.8.0_xxx
```

`bin/build.sh` 会校验 `javac` 必须为 JDK 8，避免误用高版本 JDK 生成 JDK 8 无法加载的字节码。

### 2. 放置程序与驱动

```bash
sudo mkdir -p /opt/oracle-dml-console
sudo cp -r oracle-sql-console/* /opt/oracle-dml-console/
# 把已有的 ojdbc8.jar 放到 lib/（不要从外网下载）
sudo cp /path/to/ojdbc8.jar /opt/oracle-dml-console/lib/ojdbc8.jar
sudo chmod 600 /opt/oracle-dml-console/lib/ojdbc8.jar
```

### 3. 创建 Oracle 应用账号并初始化

用 DBA 账号执行（示例，按实际业务表调整授权范围）：

```sql
CREATE USER DMLCONSOLE IDENTIFIED BY "强密码";
GRANT CONNECT, RESOURCE TO DMLCONSOLE;
ALTER USER DMLCONSOLE QUOTA UNLIMITED ON USERS;
-- 仅授予需要补录的业务表权限，禁止 DDL 和 DROP ANY TABLE
GRANT SELECT, INSERT, UPDATE, DELETE ON BUSINESS_SCHEMA.SOME_TABLE TO DMLCONSOLE;
```

用应用账号执行初始化脚本（含中文显示名，建议设置字符集避免乱码）：

```bash
export NLS_LANG=AMERICAN_AMERICA.AL32UTF8
sqlplus DMLCONSOLE/强密码@//127.0.0.1:1521/orcl @/opt/oracle-dml-console/sql/001_init.sql
```

默认管理员：`admin / Admin@123456`。**首次登录后立即通过右上角「修改密码」自助改密。**

已有旧版本审计表需要升级时（新增 `DB_NAME` 与 `RUNNING` 状态），执行：

```bash
sqlplus DMLCONSOLE/强密码@//127.0.0.1:1521/orcl @/opt/oracle-dml-console/sql/002_multidb.sql
```

**升级到当前版本还必须执行一次**（登录审计表 `APP_LOGIN_LOG` + 审计归档表 `APP_EXEC_LOG_ARCHIVE`，
脚本可重复执行）：

```bash
sqlplus DMLCONSOLE/强密码@//127.0.0.1:1521/orcl @/opt/oracle-dml-console/sql/003_security_retention.sql
```

不执行 `003` 时，登录会因为写 `APP_LOGIN_LOG` 失败而无法留痕（登录本身仍可用，审计写入失败只打 WARN），
归档任务会持续报错——启动日志里能看到 `audit_retention_failed`。

新环境只需执行 `001_init.sql`（已包含 `002`/`003` 的全部对象），无需执行升级脚本。

### 4. 配置

```bash
cd /opt/oracle-dml-console
sudo cp config/app.properties.example config/app.properties
sudo vi config/app.properties
```

`db.*` 是**元数据库**（用户表与审计表所在库），必须配置。多目标库示例：

```properties
databases=ORCL,HRPROD
target.ORCL.label=生产库 ORCL
target.ORCL.url=jdbc:oracle:thin:@//10.0.0.11:1521/orcl
target.ORCL.user=DML_RUNNER
target.ORCL.password=CHANGE_ME
target.HRPROD.label=HR 生产库
target.HRPROD.url=jdbc:oracle:thin:@//10.0.0.12:1521/hrprod
target.HRPROD.user=DML_RUNNER
target.HRPROD.password=CHANGE_ME
target.pool.size=8
```

不配置 `databases` 时自动使用 `db.*` 作为唯一目标（名称 `default`），与旧版行为一致。任何配置项都可用 `APP_` 前缀环境变量覆盖（如 `APP_TARGET_ORCL_PASSWORD`），**即使文件中没有写出该键也能生效**，避免明文口令落盘；配置文件带 UTF-8 BOM（Windows 工具常见）也会被自动兼容。每个目标库的应用账号只需对应业务表的 DML 权限，无需建应用表。`db.connect.timeout.ms` / `db.read.timeout.ms` 控制 JDBC 网络超时，默认 5000 / 10000 毫秒。

### 5. 编译与启动

```bash
cd /opt/oracle-dml-console
bash bin/selftest.sh     # 可选：不连库验证 SQL 阻断规则
bash bin/build.sh
bash bin/start.sh
curl http://127.0.0.1:8080/health
curl http://127.0.0.1:8080/ready    # 验证 Oracle 连通性
```

### 6. 注册 systemd 服务

创建 `/etc/systemd/system/dml-console.service`：

```ini
[Unit]
Description=Oracle DML Console
After=network-online.target

[Service]
Type=simple
User=dmlconsole
Group=dmlconsole
WorkingDirectory=/opt/oracle-dml-console
ExecStart=/opt/oracle-dml-console/bin/start.sh
ExecReload=/bin/kill -HUP $MAINPID
KillSignal=SIGTERM
TimeoutStopSec=20
Restart=on-failure
RestartSec=5

[Install]
WantedBy=multi-user.target
```

```bash
sudo useradd -r -s /sbin/nologin dmlconsole
sudo chown -R dmlconsole:dmlconsole /opt/oracle-dml-console
sudo chmod +x /opt/oracle-dml-console/bin/*.sh
sudo chmod 750 /opt/oracle-dml-console/bin /opt/oracle-dml-console/config
sudo chmod 640 /opt/oracle-dml-console/config/app.properties
sudo systemctl daemon-reload
sudo systemctl enable --now dml-console
sudo systemctl status dml-console
journalctl -u dml-console -f
```

### 7. 网络与 SELinux

```bash
sudo firewall-cmd --permanent --add-port=8080/tcp
sudo firewall-cmd --reload
```

日志为标准 JSON 行，输出到 systemd journal；如需集中采集可配置 journald 转发。

## 五、接口清单

| 方法 | 路径 | 权限 | 说明 |
|---|---|---|---|
| POST | `/api/auth/login` | 公开 | 登录，下发会话 Cookie |
| POST | `/api/auth/logout` | 用户 | 退出 |
| POST | `/api/auth/change-password` | 用户 | 自助改密：校验旧口令与新口令强度，成功后失效该用户全部会话并要求重新登录 |
| GET | `/api/auth/me` | 用户 | 当前身份 |
| GET | `/api/databases` | 用户 | 可选目标库列表、默认值与查询分页参数（`queryPageSize` / `queryMaxRows`） |
| POST | `/api/execute` | 用户 | 执行 SQL，body: `{ "db": "ORCL", "sql": "...", "page": 1, "pageSize": 200 }`；`page/pageSize` 仅对 SELECT 生效；成功时返回 `logId`（审计主键） |
| GET | `/api/logs` | 用户 | 自己的执行记录，返回 `{ "total": n, "rows": [ … ] }` |
| GET | `/api/logs/export` | 用户 | 自己的执行记录导出 CSV（筛选参数与 `/api/logs` 一致，含完整 `SQL_TEXT`） |
| GET | `/api/logs/{id}` | 用户/管理员 | 单条完整 SQL（越权返回 403） |
| GET | `/api/admin/users` | 管理员 | 用户列表 |
| POST | `/api/admin/users` | 管理员 | 新建用户 |
| PUT | `/api/admin/users/{name}` | 管理员 | 改角色/显示名/启停 |
| POST | `/api/admin/users/{name}/password` | 管理员 | 重置密码 |
| DELETE | `/api/admin/users/{name}` | 管理员 | 禁用用户（保留审计） |
| GET | `/api/admin/logs` | 管理员 | **所有用户执行过的 SQL** |
| GET | `/api/admin/logs/export` | 管理员 | 全量审计导出 CSV（含完整 `SQL_TEXT`） |
| GET | `/api/admin/archive/logs` | 管理员 | 归档记录查询（筛选参数同 `/api/admin/logs`，另支持 `logId=N` 精确查找） |
| GET | `/api/admin/stats` | 管理员 | 执行统计；支持 `range=week\|month\|year\|custom`（自定义配 `from`/`to`）与 `top=N` |
| POST | `/api/admin/maintenance/archive` | 管理员 | 手动触发一次审计归档；`?days=N` 可临时覆盖保留天数（0 表示全部归档），返回 `{cutoff, archived, batches, truncated}` |
| GET | `/health` / `/ready` | 公开 | 存活/数据库就绪 |

所有写操作要求请求头 `X-Requested-With: XMLHttpRequest`（前端自动附带），用于 CSRF 防护。
所有响应都带 `X-App-Version` / `X-App-Built-At` 头，`/health` 里也有 `version`、`builtAt`，升级后可直接确认线上跑的是哪个包。

SELECT 的返回结构（`kind=QUERY`）：

```json
{
  "status": "SUCCESS",
  "kind": "QUERY",
  "database": "ORCL", "databaseLabel": "生产库 ORCL",
  "columns": [{ "name": "ORDER_NO", "type": "NUMBER" }, { "name": "STATUS", "type": "VARCHAR2" }],
  "rows": [[1001, "OPEN"], [1002, null]],
  "rowCount": 2, "hasMore": true, "page": 1, "pageSize": 200,
  "affectedRows": 0, "durationMs": 14, "requestId": "…", "logId": 123
}
```

`rows` 是数组而不是对象，避免 join 出现同名列时互相覆盖；`columns` 给出列名与 Oracle 类型名。`NULL` 以 `null` 原样返回，由界面灰显为 `(NULL)`。

### 导出 CSV

`/api/logs/export` 与 `/api/admin/logs/export` 复用列表的筛选参数（`username`/`status`/`type`/`db`/`from`/`to`/`keyword`），
一次性返回 `text/csv` 附件，列包含**完整 SQL 原文**（`SQL_TEXT`，不是 4000 字节预览）。要点：

- 带 UTF-8 BOM，Excel 直接打开不乱码；所有字段加引号，SQL 里的逗号/换行不会串列；
- 文本列做公式注入防护：以 `=` `+` `-` `@` 开头的单元格前置单引号，Excel 当纯文本处理；
- 单次最多导出 `audit.export.max.rows`（默认 5000）行，超出静默截断，缩小筛选范围后重新导出；
- 导出动作本身写一条 `logs_exported` 日志（含范围、筛选条件与行数）。

## 六、安全说明与已知限制

- 应用账号仅授予必要业务表的 DML 与 SELECT 权限；不执行 DDL，SQL 白名单只允许 SELECT/INSERT/UPDATE/DELETE。
- 前端阻断只是体验优化，**服务端 SqlGuard 才是安全边界**；即使绕过前端也无法提交无 WHERE 语句。
- 会话只存内存，重启即失效；多实例部署需改用共享会话或粘性会话（当前版本为单机设计）。
- **账号状态实时生效**：每个请求都会回查数据库确认账号是否仍启用、角色是否已变更
  （`security.session.recheck.seconds`，默认 30 秒窗口内复用上次结果）；管理员通过接口
  禁用账号 / 改角色 / 重置口令时，会立即失效该用户的全部会话，不受窗口影响。
  绕过接口直接改 `APP_USERS` 的情况最多延迟一个窗口。回查失败（数据库不可用）时按拒绝处理。
- **登录防爆破**：同一「用户名 + 来源 IP」连续失败达到 `security.login.max.failures`（默认 5）
  后锁定 `security.login.lock.minutes`（默认 10 分钟），锁定期间即使口令正确也返回 429 `LOGIN_LOCKED`。
  计数在内存里，重启清零；每一次登录尝试（成功 / 失败 / 被锁定）都写入 `APP_LOGIN_LOG`，
  真实失败原因只进审计与日志，接口统一返回「用户名或密码错误」以避免账号枚举。
- **来源 IP 可信边界**：默认忽略 `X-Forwarded-For`，一律用 TCP 远端地址，防止伪造 IP 绕过登录
  锁定或污染审计。仅当部署在反向代理之后时配置 `security.trusted.proxies`（逗号分隔，支持 CIDR），
  此时才采信 XFF，且从右往左取第一个非代理地址；直连来源不在名单内时整条链都不可信。
- **审计保留**：`audit.retention.*` 定期把过期记录**搬迁**到 `APP_EXEC_LOG_ARCHIVE`
  （默认保留 180 天，每 24 小时跑一次，每批 500 条）。归档不是删除，完整 SQL 原文仍在归档表里可查，
  只是热表（列表 / 统计 / 筛选）保持小体积。
  - 管理后台新增「归档记录」标签页，可按记录 ID / 用户 / 库 / 状态 / 类型 / 时间 / 关键字查询归档数据；
  - `/api/logs/{id}` 在热表未命中时自动回退归档表，所以归档记录点「查看」不会再 404，详情里带 `archived=true` 标记。
- 单库场景下审计与 DML 同事务；**多库场景下 DML 在目标库事务中执行、审计写元数据库，采用“审计先行”**：先写 `RUNNING` 记录（写失败则拒绝执行），事务结束后回填 `SUCCESS`/`FAILED`。跨库无法使用单一本地事务，这是已知限制；被阻断的尝试单独记为 `BLOCKED`。
- 不提供 DDL、存储过程调用与 `SELECT ... FOR UPDATE`；这是补录 + 查询工具，不是通用 SQL 客户端。
- 查询翻页是**重新执行同一条 SQL 并取下一页**，不是数据库游标；两次翻页之间数据可能变化，需要严格一致请自行加 `ORDER BY` 或用 `ROWNUM` 限定。
- 默认通过 HTTP 提供访问，建议在内网用 Nginx 终止 TLS 后反代，并把 `security.cookie.secure` 设为 `true`。
- 密码散列固定 120000 次 PBKDF2-SHA256；修改初始管理员密码后，`sql/001_init.sql` 重复执行不会覆盖已有账号。

## 七、故障排查

| 现象 | 排查 |
|---|---|
| 启动报 `元数据库配置缺失或为空: db.url` | 配置文件已找到但 `db.*` 没读到。**即使只配多目标库也必须配置 `db.*`**（可指向其中一个库），见下方排查 |
| 启动报 `配置项缺失: target.XXX.url` | `databases=XXX` 中声明了目标库，但缺少对应的 `target.XXX.url/user/password` |
| `exec java` 后一直没输出、像卡住 | 新版本启动会逐行打印 `[启动 ...]` 阶段日志，先看停在哪个阶段；启动时不再连接数据库，若 `/health` 正常而 `/ready` 报错，说明是 Oracle 网络/账号问题 |
| 执行几次后 `/api/logs` 报 `数据库连接池繁忙` | 旧版归还连接时未释放信号量，已修复；升级后**必须重启服务**清空旧进程状态。仍紧张时调大 `db.pool.size` / `target.pool.size` |
| 执行成功（HTTP 200、有 `sql_executed` 日志）但页面「我的执行记录 / 审计」一直显示“暂无记录” | 旧版把分页对象序列化成了字符串，前端取不到 `rows`；审计其实已经落库。**升级本版并重启**即可，执行成功提示会带「审计记录 #ID」。自查：`curl -b 'DSC_SESSION=…' http://127.0.0.1:8080/api/logs` 的响应应以 `{` 开头；或 `SELECT COUNT(*) FROM APP_EXEC_LOG;` 确认有数据 |
| 不确定线上跑的是不是新包 | `curl -s http://127.0.0.1:8080/health` 会返回 `version` / `builtAt`，响应头也带 `X-App-Version`；启动日志里有一行 `started` 含同样的字段。版本没变说明进程没重启或解压到了别的目录 |
| 登录日志里出现一条 401 `UNAUTHORIZED` | 口令错误或账号被禁用，属于正常拦截（PBE 校验耗时约 200-300ms）。若同账号随后登录成功即无需处理；持续失败请让管理员确认 `APP_USERS.IS_ENABLED` 与密码 |
| 查询结果只显示一页、看不到后面的行 | 默认每页 `query.page.size=200` 行；翻页会重新执行同一条 SQL 取下一页。需要一次看更多可加 `WHERE`/`ORDER BY`，或调大 `query.page.size`（上限 `query.max.rows`） |
| 查询报 `ORA-00933/ORA-00907` 等语法错 | 查询会被包进 `ROWNUM` 分页壳，末尾的 `--` 注释、非 SELECT 语句（如 `WITH ... SELECT` 之外的 DDL）、`FOR UPDATE` 都会导致包装失败或直接被阻断，请改用普通 `SELECT ... FROM ...` |
| 日志里出现 `"path":" /console.html"` 或静态资源 404 | 手输地址时把空格带进了 URL。新版本会 trim 路径并如实记录静态资源状态码（旧版把 404 记成 200，掩盖了问题） |
| 启动报 `无法连接 Oracle 数据库（...）` | 目标主机/端口不通或账号口令错误；调小 `db.connect.timeout.ms`，用 `nc -zv 主机 1521` 验证连通性 |
| 编译报 `当前 javac 不是 JDK 8` | 用 `java-1.8.0-openjdk-devel` 并确认 `javac -version` 为 1.8；不要用 JDK 11/17/21 编译 |
| 启动报 `UnsupportedClassVersionError` | 说明 classes 是更高版本 JDK 编译的，删除 `classes/` 后用 JDK 8 重新执行 `bin/build.sh` |
| 启动报 `未找到 Oracle JDBC 驱动` | 确认 `lib/ojdbc8.jar` 存在且 `db.driver.jar` 配置正确 |
| 启动报 `无法连接 Oracle` | 检查 `db.url`、监听、账号口令、`/ready` 返回信息 |
| 执行时报 ORA-01031 | 应用账号缺少业务表 DML 权限 |
| 执行/查询报 `IO 错误: Socket read timed out`，审计记 `FAILED` | socket 读超时（`db.read.timeout.ms`，旧默认 10000ms）小于语句级超时（`db.query.timeout.seconds`，默认 30s），数据库还没返回就被网络层掐断。**本版已做三处修复**：① 启动时自动把 `db.read.timeout.ms` 提升到「语句超时 + 5000ms」（日志会打印 `[WARN]`）；② 超时/断连后**丢弃该连接**（`Db.discard`），不再放回池里，避免下一个请求读到串味数据；③ 错误信息改为「等待数据库响应超时（N 秒）…」并给出可调配置项。升级后需重新编译并重启；大表操作仍建议缩小 WHERE 或分批 |
| 提交 SQL 后返回 500，日志出现 `audit_write_failed` + `ORA-24816: 在实际的 LONG 或 LOB 列之后提供了扩展的非 LONG 绑定数据` | 审计 INSERT 把 `SQL_TEXT`（CLOB）绑定排在中间，其后还有非 LONG 绑定参数，Oracle 直接拒绝整条语句——审计写不进去就按设计拒绝执行。已修复为把 `SQL_TEXT` 放到**最后一个绑定参数**（`ExecutionRepository#insertLog`）；升级后需重新编译并重启 |
| 前端提示缺少 CSRF 请求头 | 强制刷新页面，确认从本站入口访问 |
| 401 频繁 | 会话 TTL 到期或服务端重启，重新登录 |
| 登录返回 429 `LOGIN_LOCKED` | 同一「用户名 + 来源 IP」连续失败达到 `security.login.max.failures`（默认 5）被临时锁定，等 `security.login.lock.minutes`（默认 10 分钟）或换来源 IP；锁定记录在 `APP_LOGIN_LOG` 里可查。确认不是有人撞库后再调大阈值 |
| 禁用账号后该用户仍能执行 SQL | 旧版本会话只查内存，禁用后旧 token 在 TTL 内仍有效。**本版已修复**：每个请求回查账号状态，且管理员接口会立即失效该用户全部会话。若仍出现，确认服务已重新编译并重启（旧进程仍在用老代码） |
| 日志出现 `audit_retention_failed` | 归档任务失败：多数是 `APP_EXEC_LOG_ARCHIVE` 还没建（执行 `sql/003_security_retention.sql`），或应用账号没有归档表的 INSERT/DELETE 权限。定时任务不会因异常中断，修复后下次周期自动重试，也可手动调 `POST /api/admin/maintenance/archive` |
| 执行记录列表比预期少了很多 | 过期记录已被搬到 `APP_EXEC_LOG_ARCHIVE`（默认保留 180 天）。列表、统计、筛选只查热表；到管理后台「归档记录」标签页查询，或调大 `audit.retention.days` |

### 启动报 `db.url` 缺失的排查步骤

应用在启动时打印的日志里会给出 `configFile` 的实际路径（默认为 `$app.home/config/app.properties`）。在该路径上执行：

```bash
# 1. 确认文件存在且 db.* 三行都在、没有注释、值非空
grep -n '^db\.\|^databases=' /path/to/app.properties

# 2. 若只配置了 target.* 而漏了 db.*，补上（可指向任一目标库，用户表与审计表建在这里）
db.url=jdbc:oracle:thin:@//10.0.0.11:1521/orcl
db.user=DMLCONSOLE
db.password=CHANGE_ME

# 3. 若文件由 Windows 工具生成，检查是否有 BOM（启动时已自动兼容，旧包需手动去掉）
head -c 3 /path/to/app.properties | od -An -tx1   # 出现 ef bb bf 即为 BOM

# 4. 口令也可以不写进文件，用环境变量提供（新版本即使文件中没有该键也生效）
export APP_DB_URL='jdbc:oracle:thin:@//10.0.0.11:1521/orcl'
export APP_DB_USER=DMLCONSOLE
export APP_DB_PASSWORD='强密码'
```

修改后重启服务即可，无需重新编译。注意：`db.*` 是**元数据库**，即使执行目标全部在 `target.*` 中，也必须有一个库来存放用户表和审计表。

### 启动卡在 `exec java` 无输出的排查步骤

新版本启动时会依次打印这些阶段，能直接定位卡点：

```
[启动 ...] 开始加载配置
[启动 ...] 配置已加载: .../config/app.properties，目标库=[...]
[启动 ...] 初始化连接池（连接按需创建，不在启动时连接数据库）
[启动 ...] 连接池已初始化: [...]
[启动 ...] 创建 HTTP 服务
[启动 ...] HTTP 服务已监听 0.0.0.0:8080
```

- 若卡在“开始加载配置”：检查配置文件所在磁盘/NFS 是否无响应。
- 若卡在“初始化连接池”：通常是旧版本在启动时预建 8×库数量的连接，遇到不可达主机会长时间等待；**升级到本版本后已改为懒连接**，不再发生。
- 服务起来后 `curl /health` 应为 200；`curl /ready` 会逐个探测数据库，数据库不可达时返回错误并给出具体库名与连接串。
- 进一步确认网络与线程：

```bash
nc -zv 10.0.0.11 1521                 # 端口是否可达
jps -l                                # 找到 Main 的 PID
jstack <PID> | grep -A20 'main"'      # 看主线程停在哪个调用
```

可在 `app.properties` 中调小网络超时（默认连接 5 秒、读取 10 秒）：

```properties
db.connect.timeout.ms=3000
db.read.timeout.ms=6000
```

## 八、前端预览与测试

### 界面预览

以下截图来自真实浏览器（file:// 演示模式）实测，源文件在 `screenshots/`：

![登录页](screenshots/01-login.png)

![执行台](screenshots/02-console.png)

![管理后台统计](screenshots/05-admin-stats.png)

另有 `screenshots/03-admin-users.png`（用户管理）与 `screenshots/04-admin-audit.png`（全量审计筛选）。

### 静态预览（无需后端 / 数据库）

直接用浏览器打开 `webroot/index.html`（`file://` 协议），或在 WorkBuddy 右侧静态预览中打开，即可看到完整界面，并可用内置演示数据体验登录、选库、SQL 阻断、执行、审计筛选与统计。顶栏会显示黄色「演示模式」标记。**该模式只在 `file://` 与内置静态预览路径下启用**，真实 HTTP 部署不会注入任何演示数据。

### 离线测试（开发机执行，非部署依赖）

```bash
node tests/frontend-test.js     # 42 项：SQL 闸门、XSS 转义、演示 API、分页响应、生产模式隔离
node tests/query-guard-test.js  # 15 项：SELECT 放行、FOR UPDATE / INTO / 混提交阻断
bash bin/selftest.sh            # 31 项规则/序列化 + 1 项连接池借还回归（需 JDK 8）
bash bin/test-audit.sh          # 60 项：伪 JDBC 驱动 + 真实 HTTP，静态资源→登录→执行→查询分页→审计全链路（需 JDK 8）
```

`tests/e2e-browser.js` 是可选的浏览器端到端测试，需要开发机自备 `puppeteer-core` 与 Chromium/Edge，通过演示模式验证登录 → 阻断 → 执行 → 审计 → 统计的完整交互并输出截图；它不参与内网部署。
