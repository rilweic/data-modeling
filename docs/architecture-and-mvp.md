# 数仓建模与数据标准产品：系统架构、核心库表设计与 MVP 分期方案

> 本文档基于 [CONTEXT.md](../CONTEXT.md) 与 [ADR 0001–0004](./adr/)，明确系统架构边界、核心正确性/安全性规则、MySQL 8.0 核心库表设计与分期里程碑。文中每项能力均标注生效阶段（`[Phase 1]` / `[Phase 2]` / `[Phase 3]`）。

---

## 1. 系统总体架构

### 1.1 架构风格与技术选型

- **部署形态**：模块化单体（Modular Monolith），私有化 V1 仅需「后端服务 + 前端静态资源 + MySQL 8.0」即可交付，支持 SaaS 多租户与私有化部署。
- **前端**：Vue 3 + TypeScript + Ant Design Vue / Element Plus + AntV X6（关系画布，`[Phase 2]`）。
- **后端**：Java 17/21 + Spring Boot 3，内部按领域边界分模块，禁止跨模块直连对方内部表，通过模块服务接口与领域事件协作。
- **数据存储**：
  - **MySQL 8.0**：唯一事务真相源（Source of Truth）。
  - **Elasticsearch（可选/后置 `[V2]`）**：通过 `sys_outbox_event` 异步同步的只读检索副库，详见 [ADR-0004](./adr/0004-mysql-sot-pluggable-es-search.md)。

### 1.2 模块边界图

```mermaid
flowchart TB
    FE["Vue 3 Web 工作台\n(标准管理 / 建模表单与画布 / 发布与稽核看板)"]

    subgraph BE["Java Spring Boot 3 模块化单体"]
        IAM["IAM & Tenant\n租户 / 工作空间 / 两级 RBAC / 审批 / 审计日志"]
        STD["Data Standards\n词根 / 数据元(版本化) / 码表(版本化) / 分类分级"]
        MDL["Data Modeling\n主题域 / 分层 / 模型草稿与不可变快照 / 表间关联"]
        PUB["Publish & Audit\n发布单 / 目标串行锁 / 逆向纳管 / 落标稽核 / 双向和解"]
        ENG["Engine SPI & Connectors\n方言映射 / 可比属性投影 / DDL 差异与风险评估 / JDBC 采集"]
        SRCH["Search Port\n统一检索抽象 (V1: MySQL / V2: ES Projection)"]
    end

    DB[("MySQL 8.0\n元数据主库 + Outbox")]
    ES[("Elasticsearch\n(V2 可选检索副库)")]

    subgraph TARGET["目标数仓引擎"]
        T1["首个落地引擎 (Phase 1)"]
        T2["其余 V1 引擎: MySQL / PG / Doris (Phase 2)"]
        T3["Hive (V2)"]
    end

    FE --> IAM
    FE --> STD
    FE --> MDL
    FE --> PUB
    FE --> SRCH

    MDL --> STD
    PUB --> MDL
    PUB --> STD
    PUB --> ENG

    IAM --> DB
    STD --> DB
    MDL --> DB
    PUB --> DB
    SRCH --> DB
    DB -. "Outbox 异步同步 (V2)" .-> ES
    SRCH -. "按需启用" .-> ES

    ENG --> T1
    ENG --> T2
    ENG -.-> T3
```

### 1.3 引擎插件化接口与一致性投影契约（Engine SPI）

每个目标引擎（MySQL / PostgreSQL / Doris / 未来 Hive）实现统一的 `EngineDialect` SPI，核心原则是：**采集、差异规划、指纹计算与人工核验必须共享同一套「规范化可比结构模型（`CanonicalTableSchema`）」**，杜绝因关注属性不一致导致的漏报或反复误报。

1. **物理目标身份规范化（`normalizeTarget`）**：
   - 将 `(instance_key, catalog, schema, table_name)` 按引擎规则规范化为 `canonical_target_key`（例如 PostgreSQL 包含 `schema` 且未加引号标识符转小写；MySQL 依据实例 `lower_case_table_names` 规范化大小写；Doris 规范化 `catalog.db.table`）。
2. **可比属性分级**：每个引擎插件必须显式声明所有表/列属性的归类：
   - `COMPARE_AND_DDL`：同时参与 DDL 生成、结构指纹（`schema_hash`）与核验判定（如列名、规范化物理类型、长度精度、可空性、主键、默认值、关键引擎属性）。
   - `COMPARE_WARN_ONLY`：仅在差异与稽核中提示，不阻断核验（如表/列注释、非关键扩展参数）。
   - `UNMANAGED`：平台不管理，采集与核验均忽略（如 `AUTO_INCREMENT` 当前值、统计信息）。
3. **结构采集与状态区分（`introspectTable`）**：采集结果必须明确返回以下三种状态之一，**严禁将采集失败当作一致或不存在**：
   - `EXISTS`：完整读取并计算 `schema_hash`。
   - `TARGET_NOT_EXISTS`：明确确认目标表不存在（仅此时允许作为新建表 `CREATE TABLE` 的合法基线）。
   - `INTROSPECTION_UNKNOWN`：连接失败、权限不足或关键属性不可读取（直接阻断发布与核验，稽核标记为 `UNKNOWN`）。
4. **差异规划与双维风险评估（`planDiff`）**：
   - 为每条 DDL 同时评估两个独立维度：
     - **数据破坏风险（`data_risk`）**：`NONE / LOW / BREAKING`（如删表、删列、缩窄类型/精度、不兼容类型转换、Doris 需重建表的结构变更）。
     - **运行影响（`runtime_impact`）**：`LOW / MEDIUM / HIGH_LOCK_OR_REBUILD`（结合引擎特性、是否触发整表拷贝/锁等待、表预估规模等评估，例如大表新增索引或特定场景改列长度虽不丢数据但可能高锁表风险）。

---

## 2. 核心业务规则与安全机制

### 2.1 物理目标唯一归属与并发控制

1. **物理实例与规范化目标归属 `[Phase 1]`**：
   - 引入 `env_physical_instance`（物理实例实体，记录规范化连接标识如 `engine + host:port / cluster_id`），数据源连接挂载于物理实例之下。
   - 同一租户内，每个规范化目标 `(tenant_id, physical_instance_id, canonical_target_key)` 仅允许被**唯一一张 `模型表`** 纳管（通过 `mdl_table_target_lock` 唯一索引强约束），创建/修改环境映射或逆向纳管时均校验冲突。
   - **明确的能力边界**：若同一物理集群通过不同 VIP、代理地址或别名被人工录入为两个不同的 `env_physical_instance`，V1 无法 100% 自动识别别名等价性，系统在新增实例/绑定目标时仅做提示与人工确认，不声称已彻底杜绝跨别名冲突。
2. **目标级串行锁、租约续期与待核查隔离 `[Phase 1 契约 / Phase 2 自动执行启用]`**：
   - 平台内对同一 `canonical_target_key` 通过 `pub_target_lock` 实行**串行发布锁**（记录 `lock_owner_id`、`publish_plan_id`、`lock_state: ACTIVE | QUARANTINED` 与 `lease_expire_at`，执行期间心跳续期），确保同一时刻仅有一个平台发布单处于 `EXECUTING`。
   - **租约超时 / 未知态不自动放行**：DDL 执行可能长于租约或客户端断连后目标库仍在执行。若租约到期仍未收到终态，或发布单进入 `EXECUTION_UNKNOWN`，**禁止仅凭租约过期就释放锁放行下一发布单**；必须将 `pub_target_lock` 转为 `QUARANTINED（待核查）`，直到人工确认目标端前序操作已结束并重新采集最新结构后，方可解除隔离并创建新发布单。
   - **明确的能力边界**：平台锁只能协调本平台发起的发布；外部 DBA 或其他平台在「Pre-Flight 检查之后、DDL 执行之前」并发修改目标表的风险无法靠本平台彻底消除，生产环境仍需结合变更维护窗口与目标库权限收敛控制。

### 2.2 发布单不可变契约与状态机

每次 `正向发布` 生成一张 **发布单（`PublishPlan`）**。**任何进入终态的发布单严格不可变**；失败或结果未知后的恢复，必须先重新采集线上真实结构，再创建关联 `parent_plan_id` 的**新发布单**。

#### 发布单冻结的输入 `[Phase 1]`
- `model_table_id` + `model_version_no`（不可变模型快照版本）
- `environment_id` + `env_mapping_version`（生成发布单时的环境映射版本）+ `base_deployment_revision`（生成发布单时该环境部署记录的并发版本号，首次部署为 0）
- `physical_instance_id` + `datasource_id` + `canonical_target_key`
- `baseline_state`（`EXISTS` / `TARGET_NOT_EXISTS`）+ `baseline_snapshot_id` + `baseline_schema_hash`
- `statements`（有序 DDL 语句列表，每条冻结 `data_risk` 与 `runtime_impact`）
- `approval_id`（审批记录，开启审批时 `[Phase 3]`）

#### 发布单完整状态机

```mermaid
stateDiagram-v2
    [*] --> DRAFT: 生成差异与 DDL [P1]
    DRAFT --> CANCELLED: 撤销发布单 [P1]
    DRAFT --> PENDING_APPROVAL: 提交审批 [P3]
    DRAFT --> READY: 无需审批 [P1]
    PENDING_APPROVAL --> REJECTED: 审批驳回 [P3]
    PENDING_APPROVAL --> CANCELLED: 撤回审批 [P3]
    PENDING_APPROVAL --> READY: 审批通过 [P3]

    READY --> CANCELLED: 执行/导出前撤销 [P1]
    READY --> EXPORTED: 导出脚本 (人工执行模式) [P1]
    EXPORTED --> VERIFIED_SUCCEEDED: 核验通过且环境基线/映射未漂移 [P1]
    EXPORTED --> VERIFIED_STALE: 核验通过但环境部署基线或映射已变更 [P1]
    EXPORTED --> VERIFY_FAILED: 核验不通过 / 采集 UNKNOWN [P1]
    VERIFY_FAILED --> EXPORTED: 人工修正后再次核验 [P1]
    VERIFY_FAILED --> CANCELLED: 放弃本单 [P1]

    READY --> PREFLIGHT_FAILED: 执行前重采指纹 != baseline [P2]
    READY --> EXECUTING: 抢占目标锁且校检通过 [P2]
    EXECUTING --> SUCCEEDED: 全部语句成功且执行后核验通过 [P2]
    EXECUTING --> PARTIAL_FAILED: 某条语句明确报错中止 [P2]
    EXECUTING --> EXECUTION_UNKNOWN: 网络超时/进程异常 (锁转 QUARANTINED) [P2]
```

#### 关键安全规则
1. **人工执行核验与防旧单覆盖 `[Phase 1]`**：Phase 1 仅开放 `EXPORT_MANUAL` 模式（导出 DDL → 人工/DBA 执行 → 点击核验）。核验时实时重采目标表，只有当采集状态为 `EXISTS` 且 `live_schema_hash == target_model_schema_hash` 时才核验通过；更新 `pub_env_deployment` 指针时采用**条件更新**（校验当前 `deployment_revision == plan.base_deployment_revision` 且环境 `mapping_version == plan.env_mapping_version`）。若期间已有新单部署或环境映射已改，则保留核验事实并将本单记为 `VERIFIED_STALE`（**绝不覆盖较新指针**），提示用户重新确认或发起新单；有意回滚须作为显式回滚发布单记录。
2. **结果未知态（`EXECUTION_UNKNOWN`）处理 `[Phase 2]`**：网络超时、连接中断或服务重启时，DDL 可能已在目标端执行成功但未返回响应。平台**严禁自动重试**，必须将语句与发布单标记为 `EXECUTION_UNKNOWN` 并将目标锁置为 `QUARANTINED`；人工确认目标端操作已结束、重采结构并解除隔离后，再基于真实现状生成带 `parent_plan_id` 的新发布单。
3. **无假回滚假设 `[Phase 2]`**：MySQL / Doris DDL 隐式提交不支持跨语句回滚。每条语句独立落库状态（`PENDING / RUNNING / SUCCEEDED / FAILED / UNKNOWN / SKIPPED`），发生 `PARTIAL_FAILED` 后原发布单定格终态，通过新发布单增量补齐。
4. **高危操作与运行影响拦截 `[Phase 1 识别展示 / Phase 2 自动执行拦截]`**：
   - **Dev 环境**：`data_risk = BREAKING` 或 `runtime_impact = HIGH_LOCK_OR_REBUILD` 弹风险清单，二次确认后允许执行。
   - **Prod 环境**：默认对 `data_risk = BREAKING` 或 `runtime_impact = HIGH_LOCK_OR_REBUILD` 强制仅允许 `EXPORT_MANUAL` 模式（空间管理员可按策略配置）。

---

### 2.3 模型与标准的草稿/不可变快照分离规则

**模型与数据标准统一采用「可编辑草稿 + 不可变发布快照」双层模型**，杜绝历史版本随主表可变字段漂移：

- **工作草稿 `[Phase 1]`**：模型表（`mdl_table_draft` / `mdl_column_draft`）、数据元（`std_data_element_draft`）、码表（`std_code_set_draft` / `std_code_set_draft_item`）均在独立草稿表中编辑与暂存；废弃状态与废弃时间记录在可变主表上，不回改历史版本行。
- **完整不可变快照 `[Phase 1]`**：定版发布时一次性写入只增不改的快照表，必须包含**还原历史版本所需的全部属性**：
  - `mdl_table_version` 完整快照：`table_name`、`cn_name`、`subject_area_id`、`layer_id`、`table_type`、`logical_db_name`、`engine_type`、`biz_description`、`db_comment`、`engine_props_json`、`canonical_schema_hash`。
  - `std_data_element_version` 完整快照：`code`、`cn_name`、`en_name`、`subject_area_id` 及所有类型/码表/分类分级属性。
  - **表间关联（`mdl_table_relation`）边界**：V1 明确为当前态设计元数据（不随表版本做历史画布快照还原）。
- **区分「平台业务描述」与「数据库物理注释」`[Phase 1]`**：
  - `biz_description`（平台业务说明）：纯平台文档，修改不生成 DDL，属于 `METADATA_ONLY`。
  - `db_comment`（数据库表/列 `COMMENT`）：物理属性，是否生成 DDL、是否参与指纹与阻断核验，在 Phase 0 引擎属性矩阵中逐项显式声明，避免用户误以为改了描述就已同步到线上库注释。
- **纯元数据变更（`METADATA_ONLY`）的逐环境指针推进规则 `[Phase 1]`**：
  - 修改纯平台元数据定版后生成新版本号（`change_type = METADATA_ONLY`），**绝不自动批量推进所有环境指针**，也不得为从未部署的环境凭空创建已部署记录。
  - 必须**逐环境校验**：仅当某环境已有部署记录、当前已部署版本的 `canonical_schema_hash == 新版本 canonical_schema_hash`、且环境 `mapping_version` 未变时，才允许通过一次有审计记录的元数据同步操作将该环境指针推进至新版本；否则该环境仍需走正常发布或核验。

---

### 2.4 数据元 → 模型字段继承、覆盖与安全分级规则

#### 属性继承与覆盖矩阵 `[Phase 1]`

| 属性 | 规则级别 | 强约束分层（如 DWD/DIM/DWS） | 弱约束分层（如 ODS/ADS） |
| :--- | :--- | :--- | :--- |
| **逻辑类型** | `LOCKED_INHERIT` | 禁止覆盖，由引擎方言映射物理类型；必须修改须解绑数据元 | 允许覆盖，记落标告警 |
| **码表引用** | `LOCKED_INHERIT` | 强制继承数据元关联的 `码表` 及版本 | 允许替换/解除，记告警 |
| **长度 / 精度** | `OVERRIDABLE_WITH_REASON` | **禁止向窄覆盖**（100→50）；允许**向宽覆盖**（100→200），必填豁免原因并记审计日志 | 允许覆盖并提示偏差 |
| **字段英文名** | `OVERRIDABLE_WITH_REASON` | 默认继承标准英文名；允许加词根前后缀，强约束层校验各词段在词根库内 | 仅自动翻译推荐 |
| **字段中文名 / 描述** | `ADVISORY` | 默认带入，允许按当前表语境微调 | 默认带入，自由修改 |
| **可空性 / 默认值** | `ADVISORY` | 默认带入，允许按表场景覆盖（如维表主键 vs 事实表可选外键） | 默认带入，自由修改 |
| **数据分类分级** | `GOVERNANCE_EFFECTIVE` | 见下方专项合并规则 | 同左 |

#### 数据分类分级合并与时效规则
严格区分两个字段：
1. **历史锁定等级（`pinned_classification_id`）**：存在 `mdl_column_version` 中，记录发布当时所绑定的数据元版本对应的分类分级，永不修改。
2. **当前有效治理等级（`effective_classification`）**：治理视图与安全导出展示的最终等级，按高水位合并规则计算：
   - `effective_security_level = MAX(data_element.current_classification.level, column_local_classification.level)`
   - **上调**：数据元安全等级上调时，有效治理等级自动生效（无需重发物理 DDL）；若字段局部设了更高等级，也不会被数据元低等级覆盖。
   - **降级与分类变更**：数据元安全等级下调或分类变更必须经标准管理员确认并写入审计日志；若某字段存在局部更高等级覆写，降级不会自动抹除局部覆写。
   - **Phase 1 边界**：Phase 1 若仅在查询侧展示 `pinned_classification_id`（尚未上线实时有效等级视图与批量穿透同步），界面必须显式标注「当前展示为绑定版本快照等级」，避免误导安全合规结论。

#### 批量升级风险分级 `[Phase 3]`
- **元数据无损升级**（描述/注释变更）：支持批量生成 `METADATA_ONLY` 新模型版本，无需执行 DDL。
- **物理兼容升级**（长度放宽、码表新增枚举）：逐字段展示 Diff，支持分批勾选生成模型草稿。
- **物理破坏性升级**（类型变化、长度缩窄、码表删除枚举）：强制高亮阻断警告，**禁止批量盲升**，必须逐表审阅确认。

---

### 2.5 逆向纳管与双向和解（保护设计意图） `[Phase 2 纳管 / Phase 3 双向和解]`

- **以线上为准回写**：绝不直接覆盖已发布快照，而是创建/更新 `mdl_table_draft` 草稿及逐字段 Diff 审阅视图。
- **保护设计元数据**：匹配到的字段保留原 `data_element_id`、`data_element_version`、`subject_area_id`、`table_type` 与 `mdl_table_relation`；若线上物理类型偏离绑定数据元，标记为 `OVERRIDDEN_NEEDS_REVIEW`。
- **歧义变更处理**：数据库无法可靠区分「字段重命名」与「删旧加新」，统一标记 `NEEDS_REVIEW`，允许用户手动指定“旧列 → 新列”映射以延续数据元绑定。
- **线上表被删**：稽核标记 `TARGET_DROPPED`，提供「基于模型重新生成建表发布单」或「将模型表归档下线」两种明确动作。

---

### 2.6 多租户 RBAC、凭据安全与审计粒度

#### 两级 RBAC 权限矩阵 `[Phase 1]`

| 动作 / 资源 | 租户管理员 | 标准管理员 | 空间管理员 / 架构师 | 数仓开发 | 只读访客 |
| :--- | :---: | :---: | :---: | :---: | :---: |
| 租户成员、工作空间管理 | ✅ | ❌ | ❌ | ❌ | ❌ |
| 词根 / 数据元 / 码表 / 分类分级维护与发布 | ✅ | ✅ | 只读/提报 | 只读/提报 | 只读 |
| 物理实例、数据源凭据与逻辑环境配置 | ✅ | ❌ | ✅ | ❌ | ❌ |
| 查看数据源明文密码 | ❌（全员不可见） | ❌ | ❌ | ❌ | ❌ |
| 数仓分层与命名模板配置 | ✅ | ❌ | ✅ | 只读 | 只读 |
| 模型草稿设计、生成/导出 DDL、逆向纳管 `[P2]` | ✅ | ❌ | ✅ | ✅ | 只读 |
| 非受控环境（`DIRECT`，如 Dev/Test）核验 `[P1]` / 自动执行 `[P2]` | ✅ | ❌ | ✅ | ✅ | ❌ |
| 模型发布审批 `[P3]` & 受控环境（`CONTROLLED_*`，如 Prod/UAT）直连执行/核验 | ✅ | ❌ | ✅ | ❌（仅发起导出） | ❌ |
| 查看落标稽核报告与审计日志 | ✅ | ✅（标准维度） | ✅（本工作空间） | ✅（本工作空间） | ✅（脱敏） |

> **V1 RBAC 实现边界**：V1 默认单工作空间以账号全局角色授权，并由后端对所有数据源、环境映射、模型表与表间关联强制校验 `(tenant_id, workspace_id)` 归属隔离；多工作空间独立成员授权（`iam_member_role`）随多工作空间管理一并演进。

#### 凭据与审计边界
- **数据源凭据 `[Phase 1]`**：采用 AES-256-GCM 信封加密存储（主密钥由环境变量/外部 KMS 注入），API 永不回显明文；支持凭据轮换与连接探活。
- **审计日志保证范围 `[Phase 1]`**：`sys_audit_log` 在应用层仅允许 `INSERT/SELECT`（不提供更新/删除接口），私有化交付建议通过数据库账户权限隔离防止应用账号删改；需要防 DBA 篡改的高合规客户，需通过将日志实时外发至外部只读 SIEM / WORM 存储实现，文档不承诺单靠普通 MySQL 表防特权 DBA 篡改。

---

## 3. 核心库表设计（MySQL 8.0）

> 通用字段：业务表统一含 `id`、`tenant_id`、`created_by`、`created_at`、`updated_by`、`updated_at`。快照/版本表与终态发布单严格只增不改。

### 3.1 租户、实例与环境模块（`iam_` / `env_`）

| 表名 | 核心职责 | 关键字段与约束 |
| :--- | :--- | :--- |
| `iam_tenant` | 租户主表 | `id`, `code (UK)`, `name`, `status` |
| `iam_workspace` | 工作空间 | `id`, `tenant_id`, `code`, `name`, `approval_config_json`, `UK(tenant_id, code)` |
| `iam_member_role` | 两级 RBAC 授权 | `id`, `tenant_id`, `user_id`, `scope_type (TENANT/WORKSPACE)`, `scope_id`, `role_code` |
| `env_physical_instance` | 规范化物理实例身份 | `id`, `tenant_id`, `engine_type (MYSQL/POSTGRES/DORIS)`, `instance_key` (如归一化 `host:port` 或集群标识), `display_name`, `case_sensitivity_mode`, `UK(tenant_id, engine_type, instance_key)` |
| `env_datasource` | 数据源连接与加密凭据 | `id`, `tenant_id`, `workspace_id`, `physical_instance_id`, `name`, `host`, `port`, `username`, `encrypted_secret`, `key_version`, `extra_props_json` |
| `env_environment` | 工作空间逻辑环境槽位与物化管控策略 | `id`, `tenant_id`, `workspace_id`, `env_code (DEV/TEST/UAT/PROD)`, `env_name`, `sort_order`, `control_mode (DIRECT/CONTROLLED_EXPORT_ONLY/CONTROLLED_ALLOW_SAFE_DIRECT)`, `high_risk_policy`, `description`, `UK(workspace_id, env_code)` |
| `env_db_mapping` | 逻辑库 → 物理库/Schema 映射 | `id`, `tenant_id`, `workspace_id`, `environment_id`, `engine_type`, `logical_db_name`, `datasource_id`, `physical_catalog`, `physical_schema`, `mapping_version` (变更递增), `UK(environment_id, engine_type, logical_db_name)` |

### 3.2 数据标准模块（`std_` — 租户级，草稿与快照分离）

| 表名 | 核心职责 | 关键字段与约束 |
| :--- | :--- | :--- |
| `std_word_root` | 词根库 | `id`, `tenant_id`, `cn_name`, `en_abbr`, `en_full`, `status (DRAFT/PUBLISHED/DEPRECATED)`, `UK(tenant_id, en_abbr)` |
| `std_classification` | 数据分类分级树 | `id`, `tenant_id`, `parent_id`, `code`, `name`, `security_level (1..4)`, `UK(tenant_id, code)` |
| `std_code_set` | 码表主表（含生命周期状态） | `id`, `tenant_id`, `code`, `name`, `latest_version`, `status (ACTIVE/DEPRECATED)`, `deprecated_at`, `UK(tenant_id, code)` |
| `std_code_set_draft` | 码表可编辑草稿 | `id`, `tenant_id`, `code_set_id (UK)`, `name`, `change_summary`, `items_json`, `lock_version` |
| `std_code_set_version` | 码表不可变发布版本头 | `id`, `tenant_id`, `code_set_id`, `version_no`, `code`, `name`, `change_summary`, `published_at`, `UK(code_set_id, version_no)` |
| `std_code_set_item` | 码表不可变版本枚举项 | `id`, `tenant_id`, `code_set_version_id`, `item_code`, `item_label`, `sort_order`, `UK(code_set_version_id, item_code)` |
| `std_data_element` | 数据元主表（含生命周期状态） | `id`, `tenant_id`, `subject_area_id`, `code`, `cn_name`, `en_name`, `latest_version`, `current_classification_id`, `status (ACTIVE/DEPRECATED)`, `deprecated_at`, `UK(tenant_id, code)` |
| `std_data_element_draft` | 数据元可编辑草稿 | `id`, `tenant_id`, `data_element_id (UK)`, `subject_area_id`, `cn_name`, `en_name`, `logical_type`, `length_val`, `scale_val`, `nullable_default`, `default_value`, `code_set_id`, `code_set_version`, `classification_id`, `change_summary`, `lock_version` |
| `std_data_element_version` | 数据元不可变发布快照 | `id`, `tenant_id`, `data_element_id`, `version_no`, `code`, `cn_name`, `en_name`, `subject_area_id`, `logical_type`, `length_val`, `scale_val`, `nullable_default`, `default_value`, `code_set_id`, `code_set_version`, `classification_id`, `change_summary`, `published_at`, `UK(data_element_id, version_no)` |

### 3.3 数据建模模块（`mdl_` — 草稿与完整快照分离）

| 表名 | 核心职责 | 关键字段与约束 |
| :--- | :--- | :--- |
| `mdl_subject_area` | 主题域树 | `id`, `tenant_id`, `workspace_id`, `parent_id`, `code`, `name`, `owner_id` |
| `mdl_layer` | 可配置数仓分层 | `id`, `tenant_id`, `workspace_id`, `code`, `name`, `enforcement_level (STRICT/WARN)`, `naming_template`, `require_word_root`, `UK(workspace_id, code)` |
| `mdl_table` | 模型表主表 | `id`, `tenant_id`, `workspace_id`, `subject_area_id`, `layer_id`, `engine_type`, `logical_db_name`, `table_name`, `cn_name`, `table_type (NORMAL/DIM/FACT/WIDE)`, `latest_published_version`, `status (ACTIVE/ARCHIVED)`, `UK(workspace_id, engine_type, logical_db_name, table_name)` |
| `mdl_table_target_lock` | 物理目标单主归属锁 | `id`, `tenant_id`, `physical_instance_id`, `canonical_target_key`, `model_table_id`, `environment_id`, `UK(tenant_id, physical_instance_id, canonical_target_key)` |
| `mdl_table_draft` | 可编辑模型表草稿（1:1） | `id`, `tenant_id`, `model_table_id (UK)`, `base_version_no`, `subject_area_id`, `layer_id`, `table_name`, `cn_name`, `table_type`, `biz_description`, `db_comment`, `engine_props_json`, `draft_source (USER_EDIT/REVERSE_RECONCILE/STD_UPGRADE)`, `lock_version` |
| `mdl_column_draft` | 可编辑模型字段草稿 | `id`, `tenant_id`, `model_table_id`, `col_order`, `col_name`, `cn_name`, `physical_type`, `length_val`, `scale_val`, `nullable`, `is_pk`, `default_value`, `biz_description`, `db_comment`, `data_element_id`, `data_element_version`, `local_classification_id`, `override_flags_json`, `override_reason`, `review_state (OK/NEEDS_REVIEW)` |
| `mdl_table_version` | 不可变模型表完整发布快照 | `id`, `tenant_id`, `model_table_id`, `version_no`, `change_type (DDL_CHANGE/METADATA_ONLY)`, `subject_area_id`, `layer_id`, `engine_type`, `logical_db_name`, `table_name`, `cn_name`, `table_type`, `biz_description`, `db_comment`, `engine_props_json`, `canonical_schema_hash`, `published_at`, `UK(model_table_id, version_no)` |
| `mdl_column_version` | 不可变模型字段发布快照 | `id`, `tenant_id`, `model_table_version_id`, `col_order`, `col_name`, `cn_name`, `physical_type`, `length_val`, `scale_val`, `nullable`, `is_pk`, `default_value`, `biz_description`, `db_comment`, `data_element_id`, `data_element_version`, `pinned_classification_id`, `local_classification_id`, `override_flags_json`, `override_reason` |
| `mdl_table_relation` | 表间设计态关联（当前态，不按表版本快照） | `id`, `tenant_id`, `workspace_id`, `source_table_id`, `source_col_name`, `target_table_id`, `target_col_name`, `relation_type` |

### 3.4 发布、串行锁、稽核与基础设施模块（`pub_` / `aud_` / `sys_`）

| 表名 | 核心职责 | 关键字段与约束 |
| :--- | :--- | :--- |
| `pub_target_lock` | 目标级发布串行租约与隔离锁 | `id`, `tenant_id`, `physical_instance_id`, `canonical_target_key`, `publish_plan_id`, `lock_owner_id`, `lock_state (ACTIVE/QUARANTINED)`, `locked_at`, `lease_expire_at`, `quarantine_reason`, `UK(tenant_id, physical_instance_id, canonical_target_key)` |
| `pub_live_snapshot` | 线上物理表采集快照 | `id`, `tenant_id`, `physical_instance_id`, `datasource_id`, `canonical_target_key`, `introspect_state (EXISTS/TARGET_NOT_EXISTS/INTROSPECTION_UNKNOWN)`, `schema_hash`, `canonical_schema_json`, `error_msg`, `captured_at` |
| `pub_batch` | 模型物化批次（发布包） | `id`, `tenant_id`, `workspace_id`, `batch_no (UK)`, `environment_id`, `exec_mode (DIRECT_EXEC/EXPORT_MANUAL)`, `remark`, `created_by`, `created_at` |
| `pub_publish_plan` | 正向发布/物化单（终态不可变） | `id`, `tenant_id`, `workspace_id`, `batch_id`, `parent_plan_id`, `plan_type (NORMAL/ROLLBACK/METADATA_SYNC)`, `model_table_id`, `model_version_no`, `environment_id`, `env_mapping_version`, `base_deployment_revision`, `physical_instance_id`, `datasource_id`, `canonical_target_key`, `baseline_snapshot_id`, `baseline_schema_hash`, `max_data_risk`, `max_runtime_impact`, `exec_mode (EXPORT_MANUAL/DIRECT_EXEC)`, `status`, `approval_id` |
| `pub_publish_statement` | 发布单语句级追踪 | `id`, `tenant_id`, `publish_plan_id`, `seq_no`, `ddl_sql`, `data_risk`, `runtime_impact`, `status (PENDING/RUNNING/SUCCEEDED/FAILED/UNKNOWN/SKIPPED)`, `error_msg`, `executed_at`, `duration_ms` |
| `pub_env_deployment` | 各环境已发布指针（带并发版本号） | `id`, `tenant_id`, `model_table_id`, `environment_id`, `deployed_version_no`, `deployment_revision` (乐观锁递增), `last_publish_plan_id`, `deployed_at`, `UK(model_table_id, environment_id)` |
| `aud_compliance_report` | 落标稽核与漂移报告 | `id`, `tenant_id`, `workspace_id`, `model_table_id`, `environment_id`, `compliance_score`, `naming_ok`, `version_drift_count`, `schema_drift_status (NONE/DRIFTED/TARGET_DROPPED/UNKNOWN)`, `detail_json`, `audited_at` |
| `sys_audit_log` | 应用层只追加审计日志 | `id`, `tenant_id`, `workspace_id`, `actor_id`, `action`, `resource_type`, `resource_id`, `before_json`, `after_json`, `reason`, `created_at` |
| `sys_outbox_event` | 事务发件箱（V2 ES 同步） | `id`, `tenant_id`, `aggregate_type`, `aggregate_id`, `event_type`, `payload_json`, `status (PENDING/SENT/DEAD)`, `retry_count`, `created_at` |

---

## 4. MVP 分期演进路线图（基于验收门禁，而非拍脑袋工期）

> 具体日历周期取决于**团队人数、首个目标引擎选择（MySQL 与 Doris 的方言/差异复杂度不可直接等同）以及目标引擎版本**，建议在锁定首个引擎并完成引擎属性矩阵后再做研发估期。

### Phase 0（开工前置设计验证门禁，通过后再冻结库表）
在冻结核心库表并写业务代码前，先针对**首个落地引擎**产出可执行规格并跑通以下验证样例：
- 首个引擎的**可比属性清单与规范化规则**（逐项标明是否生成 DDL、是否参与指纹、是否阻断核验、是否显示告警）；
- **核心必过验收样例集**：
  1. 同一模型在 Dev 部署 V2、Prod 停留在 V1 时，基于 V2 产生 `METADATA_ONLY` 版本 V3，验证 Prod 指针不会被误推进且未部署环境不会产生虚假部署记录；
  2. 同一环境导出两张发布单后乱序核验，以及导出后修改环境映射，验证旧单进入 `VERIFIED_STALE` 不覆盖较新指针；
  3. 目标表不存在（`TARGET_NOT_EXISTS`）、权限不足或部分属性不可读（`INTROSPECTION_UNKNOWN`）分别返回正确状态，不误判一致；
  4. 发布后修改模型表名/中文名或数据元名称，仍可从快照表完整还原历史版本；
  5. 对首个引擎验证默认值、标识符大小写、数据库注释与类型规范化的往返一致性（生成 DDL → 执行 → 采集 → 指纹与目标快照一致）。

### Phase 1（核心单引擎垂直闭环 MVP）
- **验收标准（Exit Criteria）**：选定 **1 个主力引擎**，完整跑通「标准定义（词根/码表/分类分级/数据元不可变版本）→ 模型草稿绑定标准（含继承覆盖校验）→ 定版生成不可变模型快照 → 生成冻结输入与双维风险的 `PublishPlan` → 导出 DDL → 人工执行后实时核验通过 → 基础结构漂移与落标稽核」。
- **显式裁剪（不在 Phase 1）**：暂不做自动执行 DDL、暂不做复杂审批流、暂不做批量升级向导、暂不做关系画布与其余两个引擎。

### Phase 2（多引擎扩展 + 逆向冷启动 + Dev 受控自动执行）
- **验收标准**：
  - 补齐其余 V1 引擎插件（完整支持 **MySQL + PostgreSQL + Apache Doris**）；
  - 上线**逆向纳管**（含 `mdl_table_target_lock` 单主校验与数据元推荐）与 AntV X6 关系画布；
  - 开放 **按环境 `control_mode` 驱动的物化执行策略**：支持自定义逻辑环境（`DEV / TEST / UAT / PROD` 等）并配置是否启用「受控环境」（`DIRECT` 非受控直连 / `CONTROLLED_EXPORT_ONLY` 严格仅导出核验 / `CONTROLLED_ALLOW_SAFE_DIRECT` 受控允许安全变更直连）；物化前提供纯只读差异预览（不落单），确认后按 `pub_batch` 批次统一落单、执行或导出并支持整批核验；启用 `pub_target_lock` 串行锁、执行前/后双采集、语句级断点状态与 `QUARANTINED` 隔离恢复流（同步执行在语句边界续租，发送 DDL 时持有租约行锁；恢复任务跳过正在使用的行，将遗留过期锁转入人工核查）。

### Phase 3（企业级治理闭环与协作）
- **验收标准**：
  - **双向和解**（生成保护设计意图的草稿与 `NEEDS_REVIEW` 人工改名映射）；
  - **数据元批量升级向导**（无损/兼容/破坏性三级分类）+ 有效安全分级视图；
  - **轻量单级审批流**（工作空间可开关）+ 落标率趋势看板。

### V2 演进方向
- 新增 **Hive / Spark / Iceberg** 引擎方言（含 Kerberos）；
- 在验证 MySQL 检索上限后，按 [ADR-0004](./adr/0004-mysql-sot-pluggable-es-search.md) 契约挂载 **Elasticsearch** 检索副库，演进为企业级元数据资产目录；
- 外挂轻量指标体系模块。
