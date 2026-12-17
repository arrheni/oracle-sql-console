把已有的 ojdbc8.jar 放在本目录，文件名为 ojdbc8.jar。

【版本要求】Oracle JDBC 19c 的 ojdbc8.jar（19.x，推荐 19.25.0.0 或更高）。

- 文件名中的 “8” 表示最低运行时 JDK 8（JDBC 4.2 规范），不是数据库版本；本项目使用 JDK 8，与之完全匹配。
- Oracle 官方互操作矩阵：19.x 驱动与 Oracle 11.2.0.4（11g）认证为 Yes。
- 19.x 在 JDK 8 下无需额外依赖 jar；JDK 11+ 才需要处理 javax.xml.bind（本项目不涉及）。
- 不要使用 ojdbc11.jar：它要求 JDK 11+，本项目 JDK 8 无法加载。
- 若只能拿到 12.x 的 ojdbc7.jar / ojdbc6.jar，同样可连 11g，但建议优先使用 19.x 的 ojdbc8.jar；换文件名后同步修改 config/app.properties 的 db.driver.jar。

【验证手头 jar 的版本】

  java -cp lib/ojdbc8.jar oracle.jdbc.OracleDriver
  unzip -p lib/ojdbc8.jar META-INF/MANIFEST.MF | grep -i version

第一行会打印类似 “Oracle JDBC driver version 19.25.0.0” 的版本号。

【获取方式】

该文件是本项目唯一无法从 RHEL 官方源获取的依赖。请从贵单位已有的 Oracle 客户端安装目录
（$ORACLE_HOME/jdbc/lib/）、内部软件仓库或 Oracle 安装介质中拷贝，不要从外网下载。
如需在可联网机器预取，Maven 坐标为 com.oracle.database.jdbc:ojdbc8:19.25.0.0。

若使用其他驱动文件名，请同步修改 config/app.properties 中的 db.driver.jar。
