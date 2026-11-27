# Java Spring Boot 开发规范

## 1. 适用范围与基本原则

本规范适用于常规 Java Spring Boot 企业级后端项目，同时约束人工开发、AI 代码生成、代码审查及存量代码重构。参考阿里巴巴 Java 开发手册及 Spring 工程实践，以下为项目级约定，并非全部为阿里巴巴原文要求。

- **必须**：强制执行；违反时应整改。
- **推荐**：默认采用，存在合理例外时说明原因。
- **按需**：根据实际复杂度选择，不强制引入。

遵循单一职责、高内聚低耦合、单向依赖、最小必要修改、简单实用原则。优先保证正确性、安全性、稳定性和兼容性，避免过度设计。不得为满足形式上的分层增加无实际价值的接口、对象或中间层。

## 2. 应用分层规范

| 层级 | 职责 | 使用要求 |
| --- | --- | --- |
| Controller | 接口接入、参数校验、响应适配 | HTTP 接口必需 |
| Service | 业务规则、流程编排、事务管理 | 业务处理必需 |
| Manager | 可复用业务能力、复杂数据操作、缓存协调 | 按需 |
| Mapper / Repository | 数据访问和持久化 | 按需 |
| Client | 外部系统接口及第三方服务适配 | 按需 |
| Infrastructure | 中间件及基础设施访问封装 | 按需 |
| Converter | 对象转换 | 按需 |
| Model | 数据模型及业务对象 | 按需 |
| Common / Config | 公共能力及框架配置 | 按需 |

### 2.1 依赖关系

```mermaid
flowchart TD
    C[Controller] --> S[Service]
    S --> M[Manager 可选]
    S --> D[Mapper / Repository]
    M --> D
    S --> E[Client / Infrastructure]
    M --> E
    D --> DB[(数据库)]
    E --> X[外部系统 / 中间件]
```

- 必须保持单向依赖，禁止下层反向依赖上层，禁止循环依赖。
- Controller 不得直接访问 Mapper、Repository、Manager、Client 或中间件。
- 简单 CRUD 允许 Service 直接调用 Mapper，不强制增加 Manager。
- 跨业务模块调用应通过目标模块公开的业务接口或 Service，不得直接访问其 Mapper。
- Converter、Model、Common 不得反向依赖具体业务流程；公共模块不得依赖业务模块。

### 2.2 Controller 层

- 负责 REST API 定义、请求参数接收、基础格式校验、请求上下文获取、接口权限声明和响应封装。
- 调用 Service 完成业务操作，按需将结果转换为响应对象。
- 不得包含复杂业务判断、数据库操作、远程调用、事务管理或直接操作 Redis、MinIO、Elasticsearch 等组件。
- 不得直接使用数据库实体接收前端请求或作为新接口响应。
- 不得重复编写通用异常捕获和响应封装逻辑。

### 2.3 Service 层

- 负责业务规则、业务合法性校验、状态流转、完整业务流程编排、业务权限与数据权限、事务边界。
- 可以调用 Manager、Mapper、Repository、Client 及基础设施组件。
- 不得依赖 Controller、HttpServletRequest、HttpServletResponse 等 Web 专用对象；必要上下文通过明确参数或上下文组件传递。
- 不得返回 Result、AjaxResult、ResponseEntity 等 Web 专用响应包装对象。
- 不得混入底层网络通信、文件协议等基础设施实现细节。
- Service 接口与实现类分离按需采用；已有统一约定应保持一致，不为无抽象价值的单一实现强行创建接口。

### 2.4 Manager 层

- 封装多个业务场景复用的处理能力、复杂数据操作、缓存协调及第三方服务的通用业务适配。
- 可以组合多个 Mapper 或 Client，但不得反向调用 Service。
- 不负责 HTTP 适配，不应成为所有业务逻辑的集中存放位置。
- 禁止将 Service 方法原样转发到 Manager 以凑齐分层。
- 完整业务流程由 Service 负责，可复用处理能力由 Manager 负责。

### 2.5 Mapper / Repository 层

- MyBatis / MyBatis-Plus 使用 Mapper；Spring Data JPA 使用 Repository。同类职责不重复设置 DAO、Mapper、Repository。
- 负责增删改查、SQL 映射、批量操作、分页、聚合统计及持久化。
- 不得承担跨步骤业务流程、接口响应处理或调用上层组件。
- 使用参数绑定防止 SQL 注入；动态表名、排序字段等必须使用白名单。
- 复杂 SQL 推荐通过 Mapper XML 管理；复杂查询条件使用 Query 对象。
- 避免 N+1 查询、循环逐条访问数据库及无边界大数据量查询。
- MyBatis-Plus 的 BaseMapper、IService 等能力可以合理使用，但不得破坏业务层边界。

### 2.6 Client 与 Infrastructure

- Client 封装 OpenFeign、HTTP、RPC、第三方 SDK、外部 AI 服务等调用。
- Infrastructure 封装 Redis、MinIO、Elasticsearch、消息队列等基础组件操作。
- 统一管理连接、认证、超时及外部通信异常；外部数据模型与内部业务模型按需隔离。
- 根据实际需要实现重试、熔断和降级；非幂等操作不得盲目重试。
- 禁止在 Controller 中直接调用，禁止将底层协议处理散落在业务代码中。

### 2.7 Converter 层

- 负责 Request、DTO、BO、DO、VO 及外部对象之间的转换。
- 简单转换使用显式字段赋值；大量重复转换可采用项目已有 MapStruct 等工具。
- 不推荐无差别使用反射式属性复制；敏感字段、金额、时间、状态须明确处理。
- 禁止在 Converter 中访问数据库、远程服务或编写业务规则。
- 不为无需转换的对象强行创建 Converter。

## 3. 数据模型规范

| 类型 | 职责 | 示例 |
| --- | --- | --- |
| DO / Entity | 数据库持久化映射 | UserDO / UserEntity |
| Request | HTTP 请求参数 | UserCreateRequest |
| DTO | 层间、模块间数据传输 | UserDTO |
| BO | 复杂业务处理对象 | UserBO |
| VO | 接口展示及响应数据 | UserVO |
| Query | 查询条件及分页参数 | UserQuery |

- DO 与 Entity 选择一种命名风格；持久化对象包含必要 ORM 注解，不承担接口校验与展示逻辑。
- Request 根据新增、修改等场景定义，使用 Bean Validation 校验，禁止直接绑定数据库实体造成越权字段赋值。
- DTO 不依赖 HTTP 协议和 ORM 映射；BO 仅在复杂业务场景使用。
- VO 按接口需求组织字段，不得暴露密码、密钥、Token 或无关内部字段。
- Query 明确分页、排序及过滤条件，限制最大分页大小，校验排序白名单。
- 不强制每个功能同时具备所有类型；在保证接口与持久化模型隔离的前提下减少重复对象。
- 禁止大量使用无明确类型的 Map 替代业务对象。
- 存量接口涉及对象调整时，必须保持序列化字段、类型、空值和日期格式兼容。

## 4. 项目包结构规范

中大型项目推荐按业务模块分包，模块内部再进行技术分层；小型项目可以保留全局技术分层。

```text
com.example.project
├── ProjectApplication.java
├── common
│   ├── constant
│   ├── enums
│   ├── exception
│   ├── result
│   ├── annotation
│   └── util
├── config
├── infrastructure
│   ├── cache
│   ├── storage
│   ├── search
│   └── messaging
├── security
├── web
│   ├── filter
│   ├── interceptor
│   └── handler
└── modules
    ├── user
    │   ├── controller
    │   ├── service
    │   │   └── impl
    │   ├── manager
    │   ├── mapper
    │   ├── converter
    │   ├── client
    │   ├── enums
    │   └── model
    │       ├── entity
    │       ├── request
    │       ├── query
    │       ├── dto
    │       ├── bo
    │       └── vo
    └── document
        ├── controller
        ├── service
        ├── mapper
        └── model
```

```text
src/main/resources
├── mapper
│   ├── user
│   └── document
├── application.yml
├── application-dev.yml
├── application-test.yml
└── logback-spring.xml
```

- 同一业务模块代码集中管理，明确跨模块访问边界。
- 业务专属代码、枚举、常量及转换器归属对应业务模块。
- common 仅存放真正跨模块通用的基础能力，不得成为杂项代码堆积目录。
- 目录仅在实际需要时创建，不创建空目录。
- 不得未经评估拆分 Maven 模块或微服务；已有成熟结构优先保持一致。

## 5. 命名规范

### 5.1 类命名

| 类型 | 示例 |
| --- | --- |
| Controller | UserController |
| Service / 实现 | UserService / UserServiceImpl |
| Manager | UserManager |
| Mapper / Repository | UserMapper / UserRepository |
| Client | StorageClient |
| Converter | UserConverter |
| 配置 | RedisConfig |
| 异常 | BusinessException |
| 枚举 | UserStatusEnum |
| 工具 | DateUtils |
| 事件 / 监听 | UserCreatedEvent / UserCreatedListener |
| 定时任务 | DataSyncJob |

### 5.2 方法命名

| 操作 | 推荐命名 |
| --- | --- |
| 获取单个对象 | getUserById |
| 查找可能不存在的对象 | findUserByUsername |
| 获取列表 | listUsers |
| 分页 | pageUsers |
| 统计 | countUsers |
| 新增 | createUser |
| 修改 | updateUser |
| 删除 | deleteUser / removeUser |
| 判断存在 | existsByUsername |
| 状态判断 | isEnabled / hasPermission |
| 校验 | validateUserStatus / checkPermission |
| 转换 | toUserVO / convertToDTO |
| 同步 | syncUserData |

具有明确业务语义的操作优先采用 publishDocument、approveApplication、cancelOrder 等名称，避免 handleData、processInfo、doSomething 等模糊命名。

### 5.3 通用要求

- 类名 UpperCamelCase，方法和变量 lowerCamelCase，常量大写下划线，包名小写。
- 禁止拼音与英文混合、无意义缩写及数字后缀。
- Boolean 属性注意 JavaBean、ORM 和序列化兼容性，避免产生意外字段名。
- 对外字段不得仅因内部命名优化而修改。

## 6. 依赖注入

- 优先构造器注入，依赖字段尽可能使用 final；项目使用 Lombok 时可采用 `@RequiredArgsConstructor`。
- 不推荐字段级 `@Autowired`，禁止通过静态变量持有 Spring Bean。
- 禁止通过开启循环依赖配置掩盖架构问题。
- 单个类依赖过多时，应检查职责是否合理，而非机械拆分类。

## 7. 事务管理

- 事务原则上位于 Service 完整业务操作入口，Controller 不得管理数据库事务。
- 多个写操作存在原子性要求时应明确事务边界、传播行为与回滚条件。
- 注意 Spring 代理机制、自调用、异常捕获及受检异常对事务生效和回滚的影响。
- 禁止吞掉异常造成错误提交；不得无差别为全部查询添加事务。
- 避免在数据库事务内执行长时间远程调用、大文件传输等操作。
- 本地事务不能保证 Redis、MinIO、消息队列或远程系统一致性；按需采用幂等、补偿、可靠消息等机制。
- 不得未经验证调整存量事务边界及执行顺序。

## 8. 异常处理

- 通过 `@RestControllerAdvice`、`@ExceptionHandler` 统一处理 Web 异常。
- 按需定义 BusinessException、ResourceNotFoundException、ExternalServiceException 等异常。
- Service 使用明确业务异常表达业务失败；Controller 不重复捕获业务异常。
- 数据访问异常优先利用 Spring 已有异常转换机制。
- 禁止空 catch、吞异常后返回成功；包装异常时保留原始 cause。
- 同一异常在适当边界完整记录一次，避免多层重复日志。
- 统一错误码和可理解的错误信息，不向客户端泄露异常堆栈、SQL 或内部服务器信息。
- 存量接口错误码、HTTP 状态码及响应结构不得擅自改变。

## 9. 接口、参数校验及安全

- 统一 REST API、HTTP 方法、响应结构、错误码和分页规范。
- 使用与项目版本匹配的 Bean Validation（javax 或 jakarta）进行基础格式校验，业务合法性在 Service 校验。
- 服务端必须执行身份认证、资源归属、租户隔离及数据权限校验，不得仅依赖前端。
- 不得信任客户端传入的用户身份、权限或租户标识。
- 对上传文件、路径、外部 URL、动态 SQL 等输入实施必要的安全校验。
- 敏感操作根据业务需要实施幂等、审计及并发控制。
- 不重复定义含义相同的响应、分页及错误码类。
- 未经授权不得改变已有 API 路径、请求参数、响应字段、状态码或鉴权方式。

## 10. 日志规范

- 统一 SLF4J，使用参数化日志，禁止 `System.out.println` 和 `printStackTrace` 输出业务日志。
- 合理使用 DEBUG、INFO、WARN、ERROR。
- 关键操作记录必要业务标识及结果；外部调用记录必要耗时及失败信息。
- 禁止循环大量打印无意义日志，禁止记录密码、密钥、Token 及未经脱敏的敏感数据。
- 禁止无差别打印完整请求响应；保留现有 TraceId、RequestId 等追踪机制。

## 11. 配置管理

- 禁止在业务代码硬编码环境地址、端口、账号、密码及环境相关路径。
- 按环境管理配置，结构化配置优先使用 `@ConfigurationProperties`，避免分散的大量 `@Value`。
- 保留项目已有 Nacos 等配置中心加载方式、启动引导配置及配置优先级。
- 敏感配置通过环境变量、密钥管理或既有安全机制提供，不提交真实凭证。
- 不得未经评估修改中间件连接参数、超时、线程池及配置加载顺序。

## 12. 通用编码规范

### 12.1 类和方法

- 单一职责，按业务语义拆分复杂方法，合理使用提前返回减少嵌套。
- 避免超长方法、超大型类及过多方法参数；必要时使用参数对象。
- 避免重复代码，但不为少量重复进行过度抽象。
- 优先使用 JDK 和项目已有成熟工具，不随意增加依赖。
- 明确 null、空集合、边界值及异常输入的处理语义。
- 遵循项目 JDK 版本，不使用不兼容语法或 API。

### 12.2 常量和枚举

- 禁止散落有业务含义的魔法值；固定业务状态、类型优先使用枚举。
- 业务常量归属对应模块，全局通用常量归属 common。
- 避免超大型 Constants 类；枚举重构不得改变已有持久化编码和接口取值。

### 12.3 工具类

- 提供无状态、可复用的通用能力，不包含具体业务逻辑。
- 不访问数据库及远程服务；需要 Spring Bean 的能力应定义为合适组件。
- 不将职责不明的代码统一放入 Utils。

### 12.4 注释

- 公共接口、复杂业务规则及重要约束应有必要 JavaDoc 或注释。
- 注释解释设计原因、边界条件和业务约束，不重复描述代码。
- 修改代码同步更新注释，删除确认失效的注释及历史注释代码。
- 不得编造无法确认的业务规则。

### 12.5 线程及资源

- 线程池统一管理，明确用途、容量、队列、拒绝策略和异常处理。
- 避免随意创建线程；异步任务注意上下文传播和资源释放。
- 对 AutoCloseable 资源优先使用 try-with-resources。
- 不得未经评估将同步业务改为异步业务。

## 13. 数据库及性能

- 避免 N+1、循环逐条查询及不必要字段读取，按需使用批量查询。
- 大数据量操作采用有边界的分页、分批或流式处理，控制批量写入规模。
- 金额及高精度数值采用 BigDecimal 等适当类型，明确精度及舍入方式。
- 注意空值、时间、时区、数据库方言及排序稳定性。
- 缓存应明确有效期、失效机制和一致性要求。
- 性能优化应基于测量或明确证据，不擅自引入新中间件。
- 未经授权不得修改表结构、索引、字段类型或数据含义。

## 14. 设计模式及架构选择

按实际需求采用策略、工厂、模板方法、适配器、责任链或事件机制。简单 CRUD 不引入多余 Facade、Manager、Factory、Strategy 等层级；不强制引入 DDD、CQRS、事件溯源、六边形架构或微服务。优先选择能清晰解决当前问题的最简单方案。

## 15. 测试及代码质量

- 新增或变更核心业务规则时，应补充相应测试，覆盖正常、异常、边界及权限场景。
- 存量重构优先利用已有测试或建立行为基线，确保重构前后结果一致。
- 根据项目实际情况采用单元测试、接口测试和集成测试；外部依赖可通过测试替身或隔离测试环境验证。
- 编译、静态检查及测试遵循项目现有 Maven / Gradle 配置。
- 不得通过删除测试、弱化断言、跳过失败测试等方式掩盖问题。
- 无法验证的项目必须标明未验证及原因，不得宣称测试通过。

## 16. AI 开发及重构执行规范

### 16.1 修改前分析

先阅读项目说明、构建文件、模块结构及相关代码，识别 JDK、Spring Boot、Spring Cloud、ORM 版本，以及配置、认证授权、事务、外部依赖、异步任务和测试情况。检查 Git 工作区，保护用户已有修改。

对于系统性重构，先梳理现状、问题、目标结构、影响范围、风险、验证方式及实施顺序；不在未理解业务的情况下直接大规模改写。

问题按优先级划分：

| 优先级 | 定义 |
| --- | --- |
| P0 | 正确性、安全性、稳定性问题 |
| P1 | 分层违规、职责混乱、循环依赖等架构问题 |
| P2 | 命名、重复代码、目录及可维护性问题 |
| P3 | 可选优化及扩展建议 |

### 16.2 实施要求

- 新功能遵循本规范，并兼顾现有项目约定；存量问题按任务范围逐步治理。
- 系统性重构先输出方案，取得确认后按业务模块实施；普通小范围开发无需机械执行完整方案审批流程。
- 优先修复严重问题及错误依赖关系，每次修改控制在合理范围。
- 同步检查 import、Bean 注册、Mapper 扫描、XML namespace、配置、反射、序列化、任务注册及资源引用。
- 仅删除确认无实际使用的代码，考虑框架动态调用等非显式引用。
- 不覆盖用户未提交修改，不修改无关文件，不擅自执行破坏性 Git 操作。
- 对无法确认的业务逻辑说明疑问，不自行猜测或改变行为。

### 16.3 验收清单

- [ ] 编译通过，现有测试及相关新增测试通过。
- [ ] 具备环境时验证应用启动和 Spring Bean 注册。
- [ ] API、业务行为、数据库操作及事务语义保持预期。
- [ ] 权限认证、租户隔离、数据权限未被削弱。
- [ ] 外部服务、中间件、定时任务及异步任务行为正常。
- [ ] 无新增循环依赖、违规跨层调用及敏感信息泄露。
- [ ] 未引入无实际价值的抽象、层级或依赖。
- [ ] 无法验证的事项已说明原因和风险。

### 16.4 输出要求

完成开发或重构后，说明主要变更、涉及文件、架构或行为影响、实际执行的验证命令及结果、未验证事项与遗留风险。系统性重构还应提供前后结构差异、问题整改清单及后续建议。

## 17. 重构红线

未经明确授权，不得：

1. 改变原有业务规则、业务流程及功能范围。
2. 修改对外接口协议、响应语义及数据库结构或数据含义。
3. 删除原有业务功能，或削弱认证授权及数据权限。
4. 升级 JDK、Spring Boot、Spring Cloud 等核心框架版本。
5. 引入新的数据库、中间件、外部服务或重大依赖。
6. 拆分微服务或强制引入复杂架构。
7. 为满足形式创建大量无实际用途的接口、中间层及数据对象。
8. 将具体业务逻辑集中到公共模块或工具类。
9. 执行生产环境数据修改、删除及其他破坏性操作。
10. 虚构编译、测试、启动或接口验证结果。

确需突破上述限制时，单独说明原因、方案、影响、风险及验证方式，获得授权后实施。

## 18. 参考资料

- [阿里巴巴 Java 开发规范相关资料（Alibaba p3c）](https://github.com/alibaba/p3c)
- [Spring Boot 官方文档](https://docs.spring.io/spring-boot/)
- [Spring Framework 官方文档](https://docs.spring.io/spring-framework/reference/)

> 本规范以项目实际技术栈和版本为基础执行。最终目标是使代码职责明确、结构清晰、易读、易测、易维护，而不是增加代码层级和文件数量。
