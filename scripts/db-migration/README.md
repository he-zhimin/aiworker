# 数据库表名迁移：`mate_*` → `aiworker_*`

这是品牌重命名（mate → aiworker）的一次性离线迁移脚本，**不是** Flyway 迁移。
新版本启动前，已有数据库必须执行一次，否则应用会找不到表。

## 执行步骤

1. **停止应用**（`scripts\stop.bat`），确保没有连接占用数据库。
2. **备份数据库**（原始 H2 文件或 MySQL / Kingbase 全量备份）。
3. 按数据库类型执行对应脚本：

   | 数据库 | 脚本 |
   | --- | --- |
   | H2（桌面/开发内置库） | `rename-db-tables-h2.sql` |
   | KingbaseES / PostgreSQL 兼容 | `rename-db-tables-kingbase.sql` |
   | MySQL 8.x | `rename-db-tables-mysql.sql` |

4. **修复 Flyway 校验**。重命名提交改写了历史迁移脚本，Flyway 记录的
   checksum 会与新脚本不一致，启动前需要执行一次 repair：

   ```bash
   # 示例：按实际 Flyway 配置执行
   flyway -url=<url> -user=<user> -password=<password> repair
   ```

   也可以使用应用启动时的 repair 开关（如已配置）。

5. 启动新版本，确认服务正常。

## 验证

迁移完成后，数据库中不应再有 `mate_` 前缀的表：

```sql
-- MySQL
SELECT table_name FROM information_schema.tables
WHERE table_schema = DATABASE() AND table_name LIKE 'mate\_%';

-- H2 / Kingbase / PostgreSQL
SELECT table_name FROM information_schema.tables
WHERE table_name LIKE 'mate\_%';
```

查询结果应为空。

## 说明

- 脚本只做表名/索引名重命名与 wiki 页面标记替换，不修改业务数据。
- H2 / Kingbase 脚本使用 `IF EXISTS`，重复执行不会报错；
  MySQL 脚本逐表检查 `information_schema`，同样可安全重复执行。
- 新安装（空库）无需执行这些脚本，直接启动新版本即可。