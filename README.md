# Data Modeling & Standards（企业级数仓建模与数据标准治理平台）

面向中大型企业数据团队的数仓建模与数据标准治理平台，将**基础数据标准（词根、数据元、码表、分类分级）**与**物理表建模、正向 DDL 物化发布、逆向纳管及落标稽核**闭环整合，帮助团队在设计态即贯彻标准并可控落地到多套物理数据库环境。

---

## 核心功能

### 1. 数据标准体系（租户级统一治理）
- **词根库（Word Roots）**
  - 支持租户级自定义分类目录、拖拽/按钮排序与删除分类自动迁移。
  - 完整生命周期闭环：`DRAFT（草稿） → PUBLISHED（已发布） → DEPRECATED（已废弃）`，支持草稿删除、批量发布、服务端分页与多维筛选。
  - 租户内中文名、英文简称、英文全称全局去重校验，支持 Excel 模板下载与批量导入。
  - 逐段中文分词翻译引擎：优先组合英文全称，英文简称作为备选，未命中片段支持在编辑抽屉内就地快速补录词根。
- **数据元（Data Elements）**
  - 支持归属主题域、逻辑类型与长度/精度、默认值、关联码表、安全分类分级，以及租户级编码/中文名/英文名唯一性校验。
  - 不可变版本快照（`v1, v2, ...`）与草稿差异对比，支持下游引用模型表的影响面分级分析（`METADATA_LOSSLESS` / `COMPATIBLE_WIDEN` / `BREAKING_MANUAL_ONLY`）与一键批量升级。
  - 支持批量发布、Excel 导入与废弃状态管控。
- **码表管理（Code Sets）**
  - 支持多级树形码表目录、版本化快照发布、批量发布、Excel 导入，以及草稿/已发布数据元反向引用追踪。
- **数据分类分级（Classifications）**
  - 支持多级业务分类与安全敏感等级（`L1 ~ L4`）配置，自动沿数据元透传至绑定该数据元的模型字段。

### 2. 数仓模型设计（工作空间级聚焦建模）
- **主题域与数仓分层**：支持多级树形主题域目录，以及可配置的数仓分层（`ODS / DWD / DIM / DWS / ADS`），每层独立定义标准约束级别与表命名模板。
- **物理表设计与数据元绑定**
  - 模型字段通过**独立数据元选择弹窗**（左侧主题域树 + 搜索/类型筛选/分页）绑定已发布数据元，自动继承英文名、中文名、物理类型、长度/精度与非空约束。
  - 实时检测标准继承状态：禁止缩窄标准长度、放宽长度/精度需填写豁免原因，支持发现新版本后一键同步。
  - 支持 B-Tree 二级索引（普通/唯一、复合列顺序与前缀长度）、表间关联关系画布（ER 视图）、Excel 批量导入及存量物理表**逆向纳管**（自动按英文名匹配数据元）。
- **模型定版快照**：保存草稿并定版为不可变表结构快照，自动区分结构变更（`DDL_CHANGE`）与元数据变更。

### 3. 模型物化与发布（正向 DDL 闭环）
- **逻辑环境与物理库映射**：支持多逻辑环境（如 `DEV / TEST / PROD`）、多数据源加密管理（AES-256-GCM 信封加密）及逻辑库到物理 Schema 的映射。
- **差异预览与批次物化（`pub_batch`）**：基于线上真实物理表结构进行只读 DDL 差异比对与大表风险提示；非受控环境支持直连执行，受控环境支持审批后导出 DDL 交外部执行并回检核验。

### 4. 落标稽核与平台治理
- **落标与漂移稽核**：围绕命名规范、数据元一致性、版本漂移与结构漂移执行合规扫描与评分，针对结构漂移支持**双向和解**（以模型为准正向对齐，或以线上为准回写模型草稿）。
- **安全与权限治理**：多租户、多工作空间 RBAC 角色权限控制、审批中心与全链路安全审计日志。

---

## 技术栈

| 层级 | 技术选型 |
| --- | --- |
| **后端** | Java 17 · Spring Boot 3.4.3 · MyBatis-Plus 3.5.10.1 · Flyway · MySQL 8.x · Apache POI 5.2.5 · Lombok |
| **前端** | Vue 3.5 · TypeScript 5.7 · Element Plus 2.9 · Pinia 3 · Vue Router 4 · Vite 6 |
| **打包部署** | Thin-JAR 分离打包（`app/` + `lib/` + `config/` + `bin/`） |

---

## 目录结构

```text
data-modeling/
├── backend/                          # Spring Boot 后端服务
│   ├── scripts/                      # Thin-JAR 启停脚本（start.sh / stop.sh）
│   └── src/
│       ├── main/java/com/datamodeling/
│       │   ├── common/               # 公共上下文、异常、RBAC、加密与审计
│       │   ├── config/               # MyBatis-Plus 分页与全局配置
│       │   ├── engine/               # MySQL 8 方言映射与 DDL 差异引擎
│       │   ├── iam/                  # 租户、工作空间、认证、数据源与审批
│       │   ├── modeling/             # 主题域、分层、模型表、索引、关系与逆向纳管
│       │   ├── publish/              # 模型物化、批次发布与落标稽核
│       │   └── standards/            # 词根、词根分类、数据元、码表、分类分级与导入
│       └── main/resources/
│           ├── db/migration/         # Flyway 数据库迁移脚本（V1 ~ V11）
│           └── mapper/               # MyBatis XML 映射文件
├── frontend/                         # Vue 3 + TypeScript 前端应用
│   ├── src/
│   │   ├── api/                      # REST API 客户端封装
│   │   ├── components/               # 目录树、数据元选择弹窗、词根翻译助手、物化向导等
│   │   ├── layouts/                  # 主布局与导航
│   │   ├── router/                   # 路由与鉴权守卫
│   │   ├── stores/                   # Pinia 状态管理
│   │   └── views/                    # 概览、数据标准、模型设计、物化发布、稽核与治理页面
│   └── tests/                        # 前端工具单测
├── docs/                             # 架构设计、状态机、方言矩阵、ADR 与开发规范
├── CONTEXT.md                        # 项目领域术语表（Ubiquitous Language）
├── AGENTS.md                         # 工程协作规范
└── docker-compose.yml                # 本地 MySQL 元数据库与目标库编排
```

---

## 快速开始

### 环境要求
- **JDK**: 17+
- **Maven**: 3.9+
- **Node.js**: 20+
- **MySQL**: 8.0+（或 Docker）

### 1. 启动 MySQL 数据库

可使用根目录的 `docker-compose.yml` 一键拉起元数据库（端口 `3307`）与开发目标库（端口 `3308`）：

```bash
docker compose up -d
```

> 若使用本地已有 MySQL 实例，可通过环境变量 `DB_URL`、`DB_USERNAME`、`DB_PASSWORD` 指定连接（默认配置见 `backend/src/main/resources/application.yml`）。

### 2. 编译并启动后端服务（Thin-JAR）

```bash
# 编译打包并运行全量测试
mvn -f backend/pom.xml clean package
```

构建产物位于 `backend/target/dist/`：

```text
backend/target/dist/
├── app/data-modeling-backend.jar     # 应用 Thin JAR
├── lib/                              # 运行时依赖
├── config/application.yml            # 外部化配置
└── bin/{start.sh,stop.sh}            # 启停脚本
```

本地开发模式启动（首次初始化管理员账号时通过 `DM_INIT_ADMIN_PASSWORD` 注入初始密码）：

```bash
export DB_URL="jdbc:mysql://localhost:3307/data_modeling_meta?createDatabaseIfNotExist=true&useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true&useSSL=false"
export DB_USERNAME="dm_app"
export DB_PASSWORD="dm_app_password"
export DM_INIT_ADMIN_PASSWORD="ChangeMe_Dev123!"

SPRING_PROFILES_ACTIVE=dev bash backend/target/dist/bin/start.sh foreground
```

> 后端默认监听 `http://localhost:8080`，启动时 Flyway 会自动执行 `V1 ~ V11` 建表与基础种子数据迁移。  
> **生产环境注意事项**：必须显式注入 32 字节 Base64 主密钥 `DM_MASTER_KEY_BASE64` 与至少 12 位强初始密码 `DM_INIT_ADMIN_PASSWORD`，切勿启用 `dev` profile 或开发回退密钥。

### 3. 启动前端开发服务

```bash
cd frontend
npm install
npm run dev
```

浏览器访问 `http://localhost:5173`，使用初始化的 `admin` 账号登录即可体验完整流程。

---

## 构建与测试

```bash
# 后端：全量单测、集成测试与 Thin-JAR 打包
mvn -f backend/pom.xml clean package

# 前端：TypeScript 类型检查与生产构建
npm --prefix frontend run build

# 前端：工具函数单元测试
npm --prefix frontend run test
```

---

## 相关文档

- [领域术语表（CONTEXT.md）](CONTEXT.md)
- [整体架构与 MVP 设计](docs/architecture-and-mvp.md)
- [应用状态机与页面交互索引](docs/state-machines.md)
- [Java Spring Boot 开发规范](docs/standards/java-development-standard.md)
- [MySQL 8 方言映射矩阵](docs/specs/mysql-8-dialect-matrix.md)
- 架构决策记录（ADR）：
  - [ADR-0001: GUI 与数据库作为唯一事实源](docs/adr/0001-gui-db-source-of-truth.md)
  - [ADR-0002: 直接物理表建模](docs/adr/0002-direct-physical-table-modeling.md)
  - [ADR-0003: 锁定版本的标准引用](docs/adr/0003-pinned-version-standard-references.md)
  - [ADR-0004: MySQL 作为事实源与可插拔检索架构](docs/adr/0004-mysql-sot-pluggable-es-search.md)
