# Phase 0 规格：MySQL 8.0 引擎可比属性、规范化与差异风险矩阵

> 本文档为 Phase 0 准入门禁的可执行规格，锁定首个目标引擎 **MySQL 8.0（InnoDB，目标版本 8.0.17+）** 的采集状态判定、标识符与类型/默认值规范化、可比属性矩阵、双维风险判定规则及验收测试样例。
> 核心不变量：**`planDiff`（差异规划）、`schema_hash`（结构指纹）与 `verify`（人工核验）必须消费同一份 `CanonicalTableSchema` 投影**。

---

## 1. 目标身份与标识符规范化

### 1.1 实例与目标键
- **物理实例身份**：`env_physical_instance.engine_type = MYSQL`，`instance_key = lower(host) + ":" + port`。
- **大小写敏感模式探测**：配置数据源连接探活时，读取 `SELECT @@lower_case_table_names` 存入 `env_physical_instance.case_sensitivity_mode`：
  - `0`（典型 Linux）：库名与表名区分大小写，保留原始大小写；
  - `1` 或 `2`（典型 Windows / macOS）：库名与表名比较时统一转小写。
  - **列名与索引名**：MySQL 8.0 中列名与索引名始终大小写不敏感，规范化时统一转为 `lowercase`。
- **规范化目标键（`canonical_target_key`）**：`mysql://{norm_db}/{norm_table}`。
- **DDL 标识符转义**：生成的所有 DDL 统一使用反引号包裹（`` `db`.`table` ``、`` `col` ``），标识符内部的反引号转义为双反引号。

---

## 2. 元数据采集契约与三态判定

采集通道：JDBC 查询 `INFORMATION_SCHEMA.SCHEMATA`、`INFORMATION_SCHEMA.TABLES`、`INFORMATION_SCHEMA.COLUMNS`、`INFORMATION_SCHEMA.STATISTICS` 及 `SELECT VERSION(), @@lower_case_table_names`。

> **关键防坑**：MySQL 中当账号对目标库无元数据访问权限时，`INFORMATION_SCHEMA.TABLES` 返回 0 行，表面上与“表不存在”相同。严禁直接将 0 行判为 `TARGET_NOT_EXISTS`！

| 采集结果状态 | 判定条件 | 允许的后续动作 |
| :--- | :--- | :--- |
| **`EXISTS`** | 目标库在 `SCHEMATA` 可见、`TABLES` 返回 `TABLE_TYPE = 'BASE TABLE'`、且 `COLUMNS` 与 `STATISTICS` 均完整可读 | 参与差异比对、指纹计算、人工核验与稽核 |
| **`TARGET_NOT_EXISTS`** | 目标库在 `SCHEMATA` 中可见、`TABLES` 返回 0 行，且能确认当前账号具有该库范围或全局 `SELECT` 权限 | 仅允许作为首次 `CREATE TABLE` 发布单的合法基线；稽核已部署表时记为 `TARGET_DROPPED` |
| **`INTROSPECTION_UNKNOWN`** | 满足任一情况：① 连接超时/认证失败；② 目标库不可见，或表不可见且无法确认账号有库范围/全局 `SELECT`；③ 目标对象存在但为 `VIEW` 或非 `InnoDB` 受管表；④ `COLUMNS` / `STATISTICS` 查询异常或返回空列集 | **立即阻断**发布单生成、自动执行与核验确认；稽核记为 `UNKNOWN`（绝不判为一致） |

当前权限检查仅识别账号直接获得的 `SELECT` 权限；若权限仅通过角色授予，也会保守地返回 `UNKNOWN`。

---

## 3. 标准逻辑类型映射与往返规范化

### 3.1 数据元逻辑类型 → MySQL 8.0 物理类型映射

| 数据元逻辑类型 | 默认 MySQL 8.0 物理类型 | `CanonicalTableSchema` 规范化输出 | 说明 |
| :--- | :--- | :--- | :--- |
| `STRING(n)` | `varchar(n)` | `varchar(n)` | `n` 为字符数（默认 `utf8mb4`） |
| `TEXT` | `text` / `mediumtext` / `longtext` | `text` / `mediumtext` / `longtext` | 不带长度 |
| `INT` | `int` | `int` | 忽略 8.0.17+ 已废弃的显示宽度（如 `int(11)` → `int`） |
| `BIGINT` | `bigint` | `bigint` | 同上（`bigint(20)` → `bigint`） |
| `SMALLINT` / `TINYINT` | `smallint` / `tinyint` | `smallint` / `tinyint` | 除 `tinyint(1)` 视作布尔外，其余去显示宽度 |
| `BOOLEAN` | `tinyint(1)` | `tinyint(1)` | MySQL `BOOL`/`BOOLEAN` 实际落库为 `tinyint(1)` |
| `DECIMAL(p,s)` | `decimal(p,s)` | `decimal(p,s)` | 省略精度时按 MySQL 默认规范化为 `decimal(10,0)`；`NUMERIC`/`DEC` 归一为 `decimal` |
| `DOUBLE` / `FLOAT` | `double` / `float` | `double` / `float` | 不推荐用于金额，建模校验提示 |
| `DATE` | `date` | `date` | 无精度 |
| `DATETIME(fsp)` | `datetime` / `datetime(fsp)` | `fsp=0` → `datetime`；`fsp>0` → `datetime(fsp)` | 消除 `datetime(0)` 与 `datetime` 差异 |
| `TIMESTAMP(fsp)` | `timestamp` / `timestamp(fsp)` | `fsp=0` → `timestamp`；`fsp>0` → `timestamp(fsp)` | 同上 |
| `JSON` | `json` | `json` | MySQL 8.0 原生 JSON |
| `VARBINARY(n)` | `varbinary(n)` | `varbinary(n)` | 字节长度 |

### 3.2 关键往返规范化规则（消除误报）
1. **Unsigned 标记**：统一提取为独立布尔属性 `unsigned: true/false`（从 `COLUMN_TYPE` 中解析）。
2. **字符集与排序规则继承消除**：MySQL `INFORMATION_SCHEMA.COLUMNS` 会把表默认字符集填充到每个字符串列上。规范化时，若列的 `(charset, collation)` 与表默认 `(table_charset, table_collation)` 一致，则列的覆写字符集归为 `INHERITED`（`null`），仅当列显式指定了不同于表的字符集时才记录。
3. **默认值（`COLUMN_DEFAULT`）规范化**：
   - 无默认值与可空列 `DEFAULT NULL`：在 `INFORMATION_SCHEMA.COLUMNS` 中 `COLUMN_DEFAULT` 均为 SQL `NULL`。规范化为 `default_kind: NONE | LITERAL | EXPRESSION`：
     - 可空列且 `COLUMN_DEFAULT IS NULL` 且无 `DEFAULT_GENERATED` → `default_kind = NONE`（因为 MySQL 可空列隐式默认 `NULL`）；
     - 表达式默认值（`EXTRA` 含 `DEFAULT_GENERATED`，如 `CURRENT_TIMESTAMP` / `current_timestamp()`）→ 统一去括号并转大写为 `CURRENT_TIMESTAMP`（带精度时保留如 `CURRENT_TIMESTAMP(3)`）；
     - 数值字面量默认值（如 `DECIMAL(10,2)` 的 `'0'` 与 `'0.00'`）→ 按列 `scale` 格式化为统一十进制字符串（`'0.00'`）；
     - `TEXT` / `BLOB` / `JSON` 字面量默认值禁止在表单中填写（MySQL 8.0 语法不支持）。
4. **`ON UPDATE CURRENT_TIMESTAMP`**：从 `EXTRA` 中提取为独立布尔/精度属性 `on_update_current_timestamp`，纳入 `COMPARE_AND_DDL`。

---

## 4. MySQL 8.0 可比属性矩阵

| 作用域 | 属性 | 是否生成 DDL | 是否参与 `schema_hash` | 是否阻断人工核验 | 稽核差异提示级别 | 备注 |
| :--- | :--- | :---: | :---: | :---: | :--- | :--- |
| **表级** | `table_name`（规范化后） | ✅ | ✅ | ✅ | `ERROR` | 标识目标表 |
| **表级** | `engine`（默认 `InnoDB`） | ✅ | ✅ | ✅ | `ERROR` | Phase 1 仅受管 `InnoDB` |
| **表级** | `table_charset` / `table_collation` | ✅ | ✅ | ✅ | `ERROR` | 默认 `utf8mb4` / `utf8mb4_0900_ai_ci`（可按实例默认配置） |
| **表级** | `db_comment`（表物理注释） | ✅ | ❌ | ❌ | `WARN` | 生成 `COMMENT` DDL，差异仅告警不阻断核验 |
| **表级** | `biz_description`（平台业务说明） | ❌ | ❌ | ❌ | 无 | 纯平台文档，属 `METADATA_ONLY` |
| **表级** | `auto_increment` 当前值 / `row_format` / 统计信息 | ❌ | ❌ | ❌ | 忽略（`UNMANAGED`） | 运行态属性，平台不纳管 |
| **列级** | `col_name`（lowercase） | ✅ | ✅ | ✅ | `ERROR` | 列集合按规范化列名排序后计算指纹 |
| **列级** | `canonical_type`（含长度/精度/标度） | ✅ | ✅ | ✅ | `ERROR` | 按第 3 节规范化后比对 |
| **列级** | `unsigned` | ✅ | ✅ | ✅ | `ERROR` | 仅数值类型 |
| **列级** | `nullable` | ✅ | ✅ | ✅ | `ERROR` | 主键列强制 `NOT NULL` |
| **列级** | `default_kind` + `default_value` | ✅ | ✅ | ✅ | `ERROR` | 按 3.2 节规范化 |
| **列级** | `auto_increment`（列级自增属性） | ✅ | ✅ | ✅ | `ERROR` | 布尔属性（非当前计数值） |
| **列级** | `on_update_current_timestamp` | ✅ | ✅ | ✅ | `ERROR` | 仅 `datetime/timestamp` |
| **列级** | `col_charset` / `col_collation`（非继承时） | ✅ | ✅ | ✅ | `ERROR` | 与表默认一致时归一化为 `INHERITED` |
| **列级** | `db_comment`（列物理注释） | ✅ | ❌ | ❌ | `WARN` | 生成 `COMMENT` DDL，差异仅告警不阻断核验 |
| **列级** | `biz_description`（平台业务说明） | ❌ | ❌ | ❌ | 无 | 纯平台文档 |
| **列级** | `col_order`（列物理顺序） | 建表时生效 | ❌ | ❌ | `INFO` | 列顺序不同不阻断核验，不因仅顺序差异生成重建 DDL |
| **约束/索引** | `primary_key`（有序主键值列列表） | ✅ | ✅ | ✅ | `ERROR` | 顺序敏感（`(a,b) != (b,a)`） |
| **约束/索引** | `secondary_indexes`（索引名、是否唯一、有序索引列及前缀长度） | 方言支持 / V1 建模暂未开放 | ✅ | ✅ | `ERROR` | 方言层已实现 B-Tree 索引 Diff；当前 V1 建模界面尚未提供二级索引编辑，为防误删存量索引，凡采集到任意二级索引（含 B-Tree、FULLTEXT、SPATIAL 及函数索引）的线上表均保守阻断生成物化单，待建模索引管理上线后放开 |
| **约束/索引** | 数据库物理外键（`FOREIGN KEY`） | ❌ | ❌ | ❌ | `WARN`（发现存量外键时提示） | 数仓表默认不生成物理外键，表间关联仅存于 `mdl_table_relation` |

> **V1 表级引擎/字符集边界**：V1 建模表默认统一采用 `InnoDB + utf8mb4 + utf8mb4_0900_ai_ci`，暂不在模型层开放自定义表引擎或字符集修改，故不生成表级 `ENGINE/CHARSET/COLLATE` 变更 DDL；采集到非 `InnoDB` 物理表时返回 `INTROSPECTION_UNKNOWN` 阻断受管发布。

> **`schema_hash` 计算契约**：仅序列化上表中「参与 `schema_hash` = ✅」的字段，按确定性 JSON 规范化（列按 `col_name` 字典序排列、二级索引按 `index_name` 字典序排列、键名固定顺序）后计算 SHA-256。

---

## 5. 差异类型、DDL 规则与双维风险判定矩阵

> 说明：MySQL 8.0 中**数据不丢失 ≠ 无运行风险**。以下将 **数据破坏风险（`data_risk`）** 与 **运行影响（`runtime_impact`）** 独立判定。

| 变更类型 | 生成的 MySQL 8.0 DDL | `data_risk` | `runtime_impact` | 说明与 MySQL 8.0 特性依据 |
| :--- | :--- | :--- | :--- | :--- |
| 新建表 | `CREATE TABLE ... ENGINE=InnoDB ...` | `NONE` | `LOW` | 仅在 `TARGET_NOT_EXISTS` 时允许 |
| 仅修改表/列 `db_comment` | `ALTER TABLE ... COMMENT='...'` / `MODIFY COLUMN ...` | `NONE` | `LOW` | 元数据变更（`INPLACE`，极短 MDL） |
| 新增可空列（表尾） | `ALTER TABLE ... ADD COLUMN ... NULL` | `NONE` | `LOW` | MySQL 8.0 支持 `ALGORITHM=INSTANT` |
| 新增非空列（带默认值，表尾） | `ALTER TABLE ... ADD COLUMN ... NOT NULL DEFAULT ...` | `NONE` | `LOW` | MySQL 8.0 支持 `ALGORITHM=INSTANT` |
| 新增非空列（无默认值） | `ALTER TABLE ... ADD COLUMN ... NOT NULL` | `BREAKING` | `MEDIUM` | 目标表非空时可能写入零值或严格模式报错 |
| 放宽 `VARCHAR` 长度（**未跨越 255 字节边界**） | `ALTER TABLE ... MODIFY COLUMN ...` | `NONE` | `LOW` | 如 `utf8mb4` 下 `VARCHAR(64) → VARCHAR(128)`，`INPLACE` 仅改元数据 |
| 放宽 `VARCHAR` 长度（**跨越 255 字节边界**） | `ALTER TABLE ... MODIFY COLUMN ...` | `NONE` | `HIGH_LOCK_OR_REBUILD` | 如 `utf8mb4` 下 `VARCHAR(32) → VARCHAR(100)`（96B→400B，长度前缀从 1B 变 2B），触发 `ALGORITHM=COPY` 整表拷贝 |
| 缩窄长度/精度（如 `VARCHAR(100)→(50)`、`DECIMAL(18,4)→(18,2)`） | `ALTER TABLE ... MODIFY COLUMN ...` | `BREAKING` | `HIGH_LOCK_OR_REBUILD` | 存在数据截断风险且需重建表 |
| 类型兼容拓宽（如 `INT → BIGINT`） | `ALTER TABLE ... MODIFY COLUMN ...` | `LOW` | `HIGH_LOCK_OR_REBUILD` | 无损但 MySQL 需重建表拷贝数据 |
| 类型不兼容变更（如 `VARCHAR → INT`） | `ALTER TABLE ... MODIFY COLUMN ...` | `BREAKING` | `HIGH_LOCK_OR_REBUILD` | 存在转换失败/静默截断风险 + 整表拷贝 |
| `NULL → NOT NULL` | `ALTER TABLE ... MODIFY COLUMN ... NOT NULL` | `BREAKING` | `HIGH_LOCK_OR_REBUILD` | 若线上存在 `NULL` 值直接失败，且通常需重建表 |
| `NOT NULL → NULL` | `ALTER TABLE ... MODIFY COLUMN ... NULL` | `NONE` | `HIGH_LOCK_OR_REBUILD` | 虽不丢数据但通常会触发表重建 |
| 修改列默认值 | `ALTER TABLE ... ALTER COLUMN ... SET DEFAULT ...` | `NONE` | `LOW` | `INSTANT` 仅改 `.sdi` 元数据，不影响存量行 |
| 删除列 | `ALTER TABLE ... DROP COLUMN ...` | `BREAKING` | `MEDIUM` | 永久丢数据（8.0.29+ 可 `INSTANT` 但仍属高危数据破坏） |
| 新增普通/唯一二级索引 | `ALTER TABLE ... ADD [UNIQUE] INDEX ...` | `LOW`（唯一索引若存量重复则报错） | `MEDIUM` / `HIGH_LOCK_OR_REBUILD` | `INPLACE` 构建索引但在大表上耗时高、占 IO/临时空间；表行数/体积超阈值（如 >100万行或 >1GB）自动升格为 `HIGH_LOCK_OR_REBUILD` |
| 删除二级索引 | `ALTER TABLE ... DROP INDEX ...` | `NONE` | `LOW` | 元数据操作（注意可能影响线上查询性能，提示告警） |
| 修改主键（`DROP/ADD PRIMARY KEY`） | `ALTER TABLE ... DROP PRIMARY KEY, ADD PRIMARY KEY (...)` | `BREAKING` | `HIGH_LOCK_OR_REBUILD` | InnoDB 聚簇索引整表重建，极高锁与 IO 风险 |

> **表规模上下文修正**：采集时同步读取 `INFORMATION_SCHEMA.TABLES.TABLE_ROWS` 与 `DATA_LENGTH` 作为参考规模；当单表估算行数 > 1,000,000 或数据体积 > 1 GB 时，凡非 `INSTANT` 的结构变更均自动将 `runtime_impact` 上调至 `HIGH_LOCK_OR_REBUILD` 并附带规模提示。

---

## 6. Phase 0 必过验收测试样例集

在冻结核心库表并启动 Phase 1 全面开发前，以下 6 组测试必须全部有明确预期并可通过技术验证（PoC / 单元测试）：

1. **跨环境纯元数据变更隔离**：
   - 前置：表 `dwd_trd_order` 在 Dev 部署 V2，在 Prod 部署 V1，Test 未部署。
   - 操作：基于 V2 仅修改 `biz_description` 发布 V3（`METADATA_ONLY`）。
   - 预期：仅 Dev 允许通过元数据同步记录推进至 V3；Prod 因 `V1.schema_hash != V3.schema_hash` 禁止推进；Test 保持未部署状态。
2. **人工发布单乱序核验与映射变更**：
   - 前置：同一环境先后导出发布单 P1（V1）与 P2（V2）。P2 先执行并核验成功（`deployment_revision` 0→1）。
   - 操作：随后对 P1 点击核验；另测导出 P3 后修改 `env_db_mapping`（`mapping_version` 1→2）再核验 P3。
   - 预期：P1 与 P3 均不得覆盖最新环境部署指针，记录核验事实并转入 `VERIFIED_STALE`。
3. **采集三态区分**：
   - 用无权限账号查询存在表 → 返回 `INTROSPECTION_UNKNOWN`（阻断生成发布单与核验）；
   - 用有权限账号查询不存在表 → 返回 `TARGET_NOT_EXISTS`（允许生成 `CREATE TABLE`）；
   - 目标对象为 `VIEW` → 返回 `INTROSPECTION_UNKNOWN`。
4. **改名后历史快照还原**：
   - 发布模型 V1（表名 `t_a`，引用数据元 V1 名称 `订单金额`）→ 修改模型表名为 `t_b`、数据元名为 `交易金额` 并发布 V2。
   - 预期：读取历史快照 V1 仍完整还原 `t_a` 与 `订单金额`，不受主表最新值污染。
5. **MySQL 8.0 往返规范化一致性**：
   - 构造包含 `INT(11)`、`BOOLEAN`、`DECIMAL(10,2) DEFAULT 0`、`VARCHAR(64)`（继承 `utf8mb4`）、`DATETIME(0) DEFAULT CURRENT_TIMESTAMP`、表/列 `COMMENT`、组合主键与二级索引的模型表 → 生成 DDL → 在真实 MySQL 8.0 执行 → 重新采集规范化。
   - 预期：`live_schema_hash == target_model_schema_hash`，无任何假差异告警。
6. **MySQL 8.0 255 字节边界双维风险验证**：
   - `utf8mb4` 下 `VARCHAR(32) → VARCHAR(100)` 识别为 `data_risk = NONE` 且 `runtime_impact = HIGH_LOCK_OR_REBUILD`；
   - `utf8mb4` 下 `VARCHAR(64) → VARCHAR(128)` 识别为 `data_risk = NONE` 且 `runtime_impact = LOW`。
