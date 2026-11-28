# 应用状态机索引

从持久化字段、条件更新、版本与指针、批处理结果、Vue 页面及异步回调追踪状态。表中箭头表示典型路径；条件和异常分支以链接中的写入点为准。相同的页面加载、弹窗及表单模式按行为合并。只读投影单列，便于定位“数据库状态正确但页面动作错误”的问题。

## 发布与物化

| 对象 | 事件、状态及约束 | 规则入口 |
| --- | --- | --- |
| 发布单与审批绑定 | 生成后按策略进入 READY 或 PENDING_APPROVAL；审批决定会释放、驳回或撤销绑定单。导出、自动执行、撤销各有状态条件。同一批次可共享审批 ID。 | [发布服务](../backend/src/main/java/com/datamodeling/publish/service/PublishAndAuditService.java)、[审批绑定 SQL](../backend/src/main/resources/mapper/publish/PubPublishPlanMapper.xml) |
| 人工发布 | READY → EXPORTED → VERIFIED_SUCCEEDED、VERIFIED_STALE 或 VERIFY_FAILED；失败后可再核验。结构符合仍可能因指针或映射已变化而过期。核验分支已有显式领域实现。 | [PublishStateMachine](../backend/src/main/java/com/datamodeling/publish/domain/PublishStateMachine.java) |
| 自动执行 | READY → PREFLIGHT_FAILED 或 EXECUTING；后续依执行结果和采集进入 SUCCEEDED、VERIFIED_STALE、PARTIAL_FAILED 或 EXECUTION_UNKNOWN。按环境策略、角色和风险确认控制入口。 | [AutoExecuteService](../backend/src/main/java/com/datamodeling/publish/service/AutoExecuteService.java) |
| 单条 DDL | PENDING → RUNNING → SUCCEEDED、FAILED 或 UNKNOWN；中止后的未执行语句可标 SKIPPED。发布单和语句各自有终态。 | [执行循环](../backend/src/main/java/com/datamodeling/publish/service/AutoExecuteService.java)、[语句 Mapper](../backend/src/main/resources/mapper/publish/PubPublishStatementMapper.xml) |
| 物理目标执行锁 | 无锁 → ACTIVE → 释放或 QUARANTINED；租约失效触发隔离，人工核查目标并重采后释放。持锁人的身份影响其后续操作。 | [锁查询与续租](../backend/src/main/resources/mapper/publish/PubTargetLockMapper.xml)、[恢复任务](../backend/src/main/java/com/datamodeling/publish/service/AutoExecuteService.java) |
| 物理目标归属 | 首次认领后绑定模型，后续同模型核验、其他模型冲突。此归属与一次执行的租约分别存储。 | [ModelingService](../backend/src/main/java/com/datamodeling/modeling/service/ModelingService.java) |
| 续单与回滚 | 部分失败或结果未知的单在锁清理后可创建子单。回滚选定历史版本并创建新的发布单，原单保留。 | [建单入口](../backend/src/main/java/com/datamodeling/publish/service/PublishAndAuditService.java)、[模型详情](../frontend/src/views/modeling/ModelDetailView.vue) |
| 环境部署指针 | 未部署 → 首次部署 → 按 revision 和映射版本推进；元数据同步与显式回滚各有资格检查。同一模型在不同环境有独立指针。 | [指针服务](../backend/src/main/java/com/datamodeling/publish/service/DeploymentPointerService.java)、[条件更新](../backend/src/main/resources/mapper/publish/PubEnvDeploymentMapper.xml) |
| 环境映射 | 未配置 → 已配置 → 变更后 mapping_version 递增；旧单冻结当时的环境、数据源和物理目标。 | [环境服务](../backend/src/main/java/com/datamodeling/iam/service/EnvironmentService.java)、[映射 SQL](../backend/src/main/resources/mapper/iam/EnvDbMappingMapper.xml) |
| 批次展示与操作回执 | 批次从各单派生执行中、待审批、待核验、就绪、失败、部分失败、撤销或完成；一项批量操作的成功、跳过、过期或失败是本次调用结果。 | [批次聚合](../backend/src/main/java/com/datamodeling/publish/service/PublishQueryService.java)、[发布页面](../frontend/src/views/publish/PublishView.vue) |
| 实时采集、预览、稽核 | 采集可得到存在、不存在或未知；预览逐表输出 HAS_CHANGES、NO_CHANGES 或 ERROR。稽核结合部署记录和冻结目标，产生 NOT_DEPLOYED、NONE、DRIFTED、TARGET_DROPPED 或 UNKNOWN。每次重新采集可得出不同结论。 | [采集](../backend/src/main/java/com/datamodeling/engine/mysql/Mysql8JdbcIntrospector.java)、[预览](../backend/src/main/java/com/datamodeling/publish/service/MaterializePreviewService.java)、[稽核](../backend/src/main/java/com/datamodeling/publish/service/ComplianceAuditService.java) |

## 标准、模型与身份

| 对象 | 事件、状态及约束 | 规则入口 |
| --- | --- | --- |
| 审批申请 | PENDING → APPROVED、REJECTED 或 CANCELLED。标准审批绑定草稿版本，通过后可在发布时消费为 CONSUMED；发布单审批通过绑定器驱动发布单状态。 | [审批服务](../backend/src/main/java/com/datamodeling/iam/service/GovernanceAndUserService.java)、[标准绑定器](../backend/src/main/java/com/datamodeling/standards/service/StandardApprovalBinder.java)、[发布绑定器](../backend/src/main/java/com/datamodeling/publish/service/PublishApprovalBinder.java) |
| 数据元、码表 | 主记录 ACTIVE / DEPRECATED，与有版本锁的草稿、不可变发布版本并存。保存、定版、废弃和审批消费是不同操作。 | [数据元](../backend/src/main/java/com/datamodeling/standards/service/DataElementService.java)、[码表](../backend/src/main/java/com/datamodeling/standards/service/CodeSetService.java) |
| 词根 | 创建、编辑及单独更新状态；默认 PUBLISHED。服务支持状态字符串，兼容已有记录时应保留未知值。 | [词根服务](../backend/src/main/java/com/datamodeling/standards/service/WordRootAndClassificationService.java) |
| 模型草稿、版本与索引 | 新草稿、存在未发布改动、与最新版本一致由内容及版本共同判断。保存依赖 lockVersion，定版生成不可变快照。字段、索引跟随模型草稿与快照；DDL_CHANGE / METADATA_ONLY 描述两版之间的变更。 | [建模服务](../backend/src/main/java/com/datamodeling/modeling/service/ModelingService.java)、[索引存储](../backend/src/main/resources/db/migration/V7__secondary_indexes.sql) |
| 逆向纳管与和解 | 未纳管目标可被认领并生成模型；和解将线上差异写入草稿，保留绑定信息，以 OK / NEEDS_REVIEW 标记字段。草稿来源与字段复核结果独立。 | [逆向纳管](../backend/src/main/java/com/datamodeling/modeling/service/ReverseAndRelationService.java)、[和解](../backend/src/main/java/com/datamodeling/publish/service/ReconciliationService.java) |
| 标准升级 | 绑定历史版本 → 分析影响 → 按无损、兼容放宽或破坏性决定定版、更新草稿或跳过；还取决于草稿是否已有改动及操作者权限。 | [升级规则](../backend/src/main/java/com/datamodeling/standards/service/StandardUpgradeService.java) |
| Excel 导入 | 每个对象经校验和冲突策略后新增、覆盖、跳过或失败；可选定版，整份文件允许部分成功。 | [模型导入](../backend/src/main/java/com/datamodeling/modeling/service/ModelExcelImportService.java)、[标准导入](../backend/src/main/java/com/datamodeling/standards/service/StandardExcelImportService.java) |
| 登录与会话 | 未登录 → 建立会话 → 有效、过期或注销。浏览器持有 token、用户资料加载完成、后端接受会话是三个不同条件。 | [会话查询](../backend/src/main/resources/mapper/iam/IamSessionMapper.xml)、[浏览器会话](../frontend/src/stores/auth.ts)、[路由守卫](../frontend/src/router/index.ts) |
| 工作空间及成员资格 | 授予、变更或移除成员角色；选择工作空间后刷新有效角色，页面按空间重新挂载。后端按请求重新确定身份与权限。 | [工作空间](../backend/src/main/java/com/datamodeling/iam/service/WorkspaceService.java)、[鉴权](../backend/src/main/java/com/datamodeling/iam/api/AuthFilter.java)、[布局](../frontend/src/layouts/MainLayout.vue) |
| 基础记录与事件 | 租户、用户、模型主表有状态字段，ACTIVE 参与部分读取校验；不能仅凭字段推断禁用、恢复或归档流程。Outbox 写入 PENDING 并有重试计数字段，当前代码中可追踪到生产端；审计日志为追加记录。 | [数据库定义](../backend/src/main/resources/db/migration/V1__init_core_schema.sql)、[登录服务](../backend/src/main/java/com/datamodeling/iam/service/AuthService.java)、[审计与 Outbox](../backend/src/main/java/com/datamodeling/common/AuditAndOutboxWriter.java) |

## 页面与异步交互

| 交互 | 状态和用户可见的事件 | 入口 |
| --- | --- | --- |
| 物化向导 | 选表、预览进行中、可提交、预览失败、确认中、提交中、回执；预选表直接预览。关闭或切换工作空间会结束当前交互。 | [状态与事件](../frontend/src/components/materializeWorkflow.ts)、[界面](../frontend/src/components/MaterializeWizardDialog.vue)、[竞态测试](../frontend/tests/materializeWorkflow.test.mjs) |
| 发布操作 | 展开批次 → 查看摘要或校验后取得 SQL → 下载/复制；批量核验、撤销、续单分别经历确认、请求和逐项结果。 | [PublishView](../frontend/src/views/publish/PublishView.vue) |
| Excel 抽屉 | 无文件 → 已选文件 → 导入中 → 回执；替换文件或重开会清除结果。下载模板有独立请求状态。 | [ExcelImportDrawer](../frontend/src/components/ExcelImportDrawer.vue) |
| 模型设计与详情 | 列表、创建/编辑、逆向表单；草稿与发布版本切换，保存冲突、定版、部署推进、回滚确认；关系图另有拖拽开始、移动、释放。 | [建模页](../frontend/src/views/modeling/ModelingView.vue)、[模型详情](../frontend/src/views/modeling/ModelDetailView.vue)、[关系图](../frontend/src/components/DomainRelationGraph.vue) |
| 标准与治理页面 | 码表的列表/表单、数据元的草稿/历史/影响分析、标准升级选择与结果；审批申请、决定与撤回各有对话框、提交和刷新；成员编辑以当前工作空间为上下文。 | [码表](../frontend/src/views/standards/CodeSetsView.vue)、[数据元](../frontend/src/views/standards/DataElementDetailView.vue)、[审批](../frontend/src/views/governance/ApprovalsView.vue)、[成员](../frontend/src/views/governance/UsersView.vue) |
| 配置、稽核与通用页面 | 数据源连接测试、环境及映射编辑、单表/批量稽核；列表读取、搜索过滤、详情展开、编辑/取消、提交中及错误反馈由各页本地状态表达。主题域选择和导航树的展开态只影响当前视图。 | [环境配置](../frontend/src/views/settings/EnvironmentsView.vue)、[稽核页面](../frontend/src/views/audit/AuditView.vue)、[其余页面](../frontend/src/views) |

## 物化向导的可执行约束

1. 每次比对立即清除上次预览。只有当前请求的结果可以显示，且返回的环境必须与请求一致。
2. 只有 ready 能开始确认。确认期间不接受第二次提交；取消确认保留原预览。提交期间禁止切换环境或调整选表。
3. 回执属于发起提交的窗口会话。关闭窗口不会撤销已经发送的服务端操作；晚到的结果不能覆盖新窗口。
4. 前端状态只约束此窗口；审批、并发控制、目标核验和最终执行结果仍由后端负责。

在 frontend 目录使用 Node 22.6+ 运行 `pnpm test`，再用 `pnpm run build` 检查组件与真实接口类型。变更服务端流程时，从对应的 Mapper 条件和 [后端回归测试](../backend/src/test/java/com/datamodeling) 同时核对成功、拒绝、重试三条路径。
