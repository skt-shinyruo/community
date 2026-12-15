# 测试策略

本文档是仓库测试层级、常用命令、关键测试套件和文档变更验证的 SSOT。架构规则见 [architecture.md](architecture.md)，可靠性机制见 [reliability.md](reliability.md)，本地启动命令见 [local-development.md](local-development.md)。

## 测试层级

| 层级 | 目标 | 代表位置 |
| --- | --- | --- |
| 后端单元 / slice / 集成测试 | 验证 domain、application、adapter、controller、infra 行为。 | `backend/**/src/test/java/**/*.java` |
| 架构守卫 | 防止 DDD 分层、事务边界、DTO / domain / infra 依赖退化。 | `backend/community-app/src/test/java/com/nowcoder/community/app/arch` |
| 数据库 schema 契约 | 验证唯一业务 schema、必要引用数据、最小权限、Compose 初始化/复制依赖和 MySQL-only reset。 | `deploy/tests/contracts/database/`、相关模块 MySQL 契约测试 |
| Compose 拓扑契约 | 验证 infra/single/cluster Stack 隔离、single/cluster 服务形态、Elasticsearch 版本、Kafka listener、宿主机端口和生成 env 最小权限。 | `deploy/tests/contracts/compose/` |
| 前端单元 / 组件测试 | 验证路由、session、HTTP interceptor、状态纯函数、Vue 组件交互。 | `frontend/src/**/*.test.js` |
| 压测套件结构测试 | 验证 k6 profile、运行器、共享库、场景和文档入口。 | `tests/k6/tests/*.test.mjs` |
| 工具测试 | 验证本地工具的 env、API contract、job、planner、batch delete。 | `tools/**/test/*.mjs` |
| 构建验证 | 确认 Maven / Vite 可编译和打包。 | `mvn package`、`npm run build` |
| 文档变更验证 | 捕获 Markdown 中尾随空白、坏 patch、明显格式问题。 | `git diff --check -- docs README.md frontend/README.md backend/README.md deploy/README.md tools` |

## 什么时候跑哪些测试

| 变更类型 | 最小验证 | 扩展验证 |
| --- | --- | --- |
| 只改 handbook / README | `git diff --check -- docs README.md frontend/README.md backend/README.md deploy/README.md tools` | 视内容引用的命令，抽样运行相关测试。 |
| 后端业务逻辑 | 定向 `mvn test -pl <module> -Dtest=<TestName>` | `cd backend && mvn verify` |
| 后端架构规则 / 包结构 | 对应 ArchUnit 测试 | `cd backend && mvn test -pl :community-app -am -Dtest='*ArchTest' -Dsurefire.failIfNoSpecifiedTests=false` 和全量后端测试 |
| schema / Compose 依赖 | 三个 schema 契约和 `reset_mysql_contract.sh` | 可用 Docker 时运行各 owner MySQL/Testcontainers 契约和 clean topology smoke |
| 幂等 / outbox / scheduler / saga | 定向可靠性测试 | `cd backend && mvn verify`，必要时本地 compose 演练 |
| 前端路由 / session / HTTP / store / 页面状态 | 定向 Vitest 文件 | `cd frontend && npm run lint && npm run typecheck && npm run test:coverage && npm run build` |
| 前端构建相关 | `cd frontend && npm run build` | 前端完整质量命令 |
| 前端依赖更新 | `cd frontend && npm audit --omit=dev --audit-level=moderate` | 前述审计 + 前端完整质量命令 |
| tests/k6 压测脚本 | `cd tests/k6 && npm run lint && npm run typecheck && npm test` | 在本地 cluster 启动后运行 `npm run smoke`，再按目标运行 profile。 |
| tools/mock-data-studio | 定向 `npm --prefix tools/mock-data-studio test -- <files>` | `npm --prefix tools/mock-data-studio run lint && npm --prefix tools/mock-data-studio run typecheck` + 全量 mock-data-studio 测试 |
| tools/mock-data-studio 依赖更新 | `npm --prefix tools/mock-data-studio audit --omit=dev --audit-level=moderate` | 前述审计 + lint / typecheck + 全量 mock-data-studio 测试 |

四个 JS 包（frontend、tests/playwright-single、tests/k6、tools/mock-data-studio）的 `package.json` 依赖统一使用 `^` 范围，不精确钉版；确定性由各包 lockfile 经 `npm ci` 保证（含 mock-data-studio Docker 镜像构建）。新增依赖遵循同一策略。

## 后端测试

从 `backend/` 执行：

```bash
cd backend
mvn verify
```

`mvn test` 只执行 Surefire 单元/集成测试；仓库完整门禁必须使用 `mvn verify`，以同时执行 Failsafe 管理的集成测试。定向 `-Dtest` 拼错会失败，不能通过全局 `failIfNoSpecifiedTests=false` 静默变绿。

打包 community-app：

```bash
cd backend
mvn -q -DskipTests -pl :community-app -am package
```

定向测试示例：

```bash
cd backend
mvn test -pl :community-app -Dtest=PostPublishingApplicationServiceTest
mvn test -pl :community-app -Dtest=MarketWalletActionProcessorApplicationServiceTest
mvn test -pl :community-app -Dtest=OutboxWorkerRetryTest
mvn test -pl :community-app -Dtest=IdempotencyGuardSerializationFailureTest
```

如果测试依赖 Testcontainers、Docker、MySQL、Redis、Kafka 或 Elasticsearch，本地环境不可用时不要把失败误判为代码失败。先确认错误是环境连接失败还是断言失败。
`ElasticsearchStackCompatibilityTest` 使用 Maven 实际解析的 Java Client 版本启动同版本临时 Elasticsearch，
验证真实 `cluster.health` 协议；Compose 契约组中的 `elasticsearch_stack_contract.sh` 再保证镜像与该版本一致。

### 共享 Testcontainers 与测试数据隔离

同镜像容器按测试套件共享，测试类不再各自声明 `@Container`：

- MySQL：`community-test-support` 的 `SharedMySqlContainer` 只启动一个 `mysql:8.0` 容器；各 suite 通过独立 schema 隔离（`community_drive_space`、`community_subject_contract`、`community_oss`、`im_core`），不共享表。
- Redis：`SharedRedisContainer` 只启动一个 `redis:7-alpine` 容器；每次取 template 都带唯一 `test:<class>:<nonce>:` key 前缀，不依赖全局 `FLUSHDB`。
- Elasticsearch：`SharedElasticsearchContainer` 只启动一个与 Maven 解析 Java Client 同版本的容器，测试通过固定别名清理并准备自己的索引。

CI 的 `Repository Quality / Backend reactor` 设置 `TESTCONTAINERS_REUSE_ENABLE=true`，同一个 PR 的单个后端 reactor 内 MySQL 容器跨 Maven 模块 JVM 复用，任务结束统一清理残留 Testcontainers 容器。本地默认不开启 reuse 时容器随当前测试 JVM 退出被回收；需要跨模块复用时显式导出 `TESTCONTAINERS_REUSE_ENABLE=true`。新增 Testcontainers 集成测试应复用上述共享容器与隔离方式，而不是重新拉取同镜像容器。

## 架构守卫测试

ArchUnit 测试位于：

```text
backend/community-app/src/test/java/com/nowcoder/community/app/arch
```

核心职责：

- `ControllerBoundaryArchTest`：controller 只能作为 HTTP inbound adapter。
- `DddLayeringArchTest`：业务域必须遵守轻量领域分层的依赖边界。
- `DomainBoundaryArchTest`：domain 不依赖 controller、application、infrastructure、MyBatis、HTTP DTO 或 owner API。
- `InfraBoundaryArchTest`：infrastructure 不泄漏到 domain。
- `ListenerBoundaryArchTest`：listener / handler / enqueuer 回到同域 application boundary。
- `TransactionBoundaryArchTest`：事务边界属于 application service。
- `DtoBoundaryArchTest`：HTTP DTO 不进入 domain。

修改 backend 架构规则或包边界时，必须同步：

```bash
cd backend
mvn test -pl :community-app -am -Dtest='*ArchTest' -Dsurefire.failIfNoSpecifiedTests=false
```

PR CI 只运行一次后端 reactor：`quality.yml` 的 `Backend reactor` 执行 `mvn verify`，其中 Surefire 已包含全部 `*ArchTest`，因此独立的架构 workflow 已移除，不为守卫测试重复构建或重复执行 reactor。ArchUnit 违规仍会直接使该 job 失败。

## 可靠性关键测试

高风险机制应优先补回归测试，再改实现。

| 机制 | 代表测试 |
| --- | --- |
| HTTP 幂等 | `common-idempotency/src/test/java/.../IdempotencyGuardFingerprintTest.java`、`IdempotencyGuardStoreFailureTest.java`、`backend/community-app/src/test/java/.../IdempotencyGuardSerializationFailureTest.java` |
| Outbox | `backend/community-app/src/test/java/com/nowcoder/community/infra/outbox/OutboxWorkerRetryTest.java`、`JdbcOutboxEventStoreTest.java`、`OutboxWorkerSchedulerTest.java` |
| Search projection | `SearchPostProjectionApplicationServiceTest.java`、`SearchPostProjectionKafkaListenerTest.java` |
| Canonical owner consumers | `TaskProgressEventBackboneKafkaListenerTest.java`、`WalletRewardKafkaListenerTest.java`、`NoticeProjectionKafkaListenerTest.java`、`PostHotFeedProjectionKafkaListenerTest.java` |
| Analytics capture | `AnalyticsRequestCaptureApplicationServiceTest.java`、`AnalyticsRequestCaptureFilterTest.java`、`AnalyticsRequestKafkaListenerTest.java` |
| Content media recovery | `PostMediaUploadReliabilityContractTest.java`、`PostMediaUploadTransactionBoundaryTest.java`、`PostMediaReferenceApplicationServiceTest.java`、`PostMediaReferenceReconciliationApplicationServiceTest.java` |
| Social deletion cleanup | `SocialContentDeletionKafkaListenerTest.java`、`LikeCleanupReconciliationApplicationServiceTest.java` |
| OSS upload claim recovery | `community-oss/src/test/java/.../ObjectUploadReliabilityContractTest.java` |
| Feed/cache/counter | `FeedReadApplicationServiceTest.java`、`CacheTtlPolicyTest.java`、`HotPathPrewarmApplicationServiceTest.java`、`PostCounterApplicationServiceTest.java` |
| Projection governance | `ProjectionOpsControllerTest.java`、`OutboxProjectionLagAdapterTest.java` |
| IM policy projection | `ImPolicyProjectionApplicationServiceTest.java`、`JdbcImPolicyProjectionOutboxAdapterTest.java` |
| Market wallet saga | `MarketWalletAction*Test.java`、`MarketWalletActionSchedulerConfigTest.java` |
| IM command / event | `community-im/im-core/src/test/java/...`、`community-im/im-realtime/src/test/java/...` |
| Gateway WS / HTTP edge | `community-gateway/src/test/java/.../HttpRoutingIntegrationTest.java`、`GatewayImEdgeRouteIntegrationTest.java` |

新增幂等、outbox、补偿、single-flight、pending 状态机或资金动作时，至少要覆盖：

1. 首次成功。
2. 重放成功或冲突。
3. 并发 / processing 状态。
4. 下游失败后的重试或补偿。
5. 坏 payload / 不支持版本进入明确失败路径。

## 数据库 Schema 验证

验证唯一业务 schema、runtime DML 账号、初始化依赖和 MySQL-only reset：

```bash
./deploy/tests/run-contracts.sh database compose
```

相关 Testcontainers 契约从 `backend/` 执行，需要可用的 Docker：

```bash
cd backend
mvn test -pl :community-app -Dtest='CommunityBootstrapScriptTest,DriveSchemaResourceTest'
mvn test -pl :community-oss -Dtest='OssSchemaResourceTest,OssUploadCurrentSchemaContractTest,ObjectUploadPrepareMySqlConcurrencyContractTest'
mvn test -pl :im-core -Dtest=ImCoreMySqlCurrentSchemaRepositoryContractTest
```

这些测试应覆盖三个固定 schema、最终列/索引、必要引用行、唯一 schema 无 evolution DDL 或开发用户、runtime 账号仅有 DML 权限、空卷初始化、cluster 复制依赖，以及 reset 只删除明确命名的 MySQL volumes。

## 前端测试

从 `frontend/` 执行：

```bash
cd frontend
npm run lint
npm run typecheck
npm test
npm run test:coverage
npm run build
```

`npm run typecheck` 同时运行全量 Vue SFC/模板检查（`vue-tsc -p jsconfig.json`），以及
`tsc -p jsconfig.checked.json` 对 `src/**/*.js` 与 `vite.config.js` 的全量 `checkJs` 检查
（include 为 `src/**/*.js`、`src/**/*.d.ts`，`exclude` 必须保持为空；`.vue` 模块由
`src/jsconfig-shims.d.ts` 声明为松散类型，模板检查归属 `check:vue`）。存量类型债已清零：
任何 JS 文件出现新类型错误都应即修复，不允许把文件重新加回 `exclude`。
`npm run test:coverage` 除全局阈值外，还对拆分后的关键 Drive / PostDetail 工作流设置按文件阈值，防止
高覆盖旧模块掩盖关键流程覆盖率退化。

定向测试示例：

```bash
cd frontend
npm test -- src/router/index.test.js src/router/authGuard.test.js src/router/navigation.test.js
npm test -- src/auth/session.test.js src/api/http.test.js src/api/imCoreHttp.test.js
npm test -- src/im/imRealtimeClient.test.js
npm test -- src/views/postsViewState.test.js src/views/postDetailState.test.js
npm test -- src/views/conversationDetailState.test.js src/views/ConversationDetailView.test.js src/views/ConversationsView.test.js
npm test -- src/views/marketState.test.js src/views/walletState.test.js
npm test -- src/components/ui/UiModal.test.js src/components/ui/UiModalConfirm.test.js src/components/ui/UiSkeleton.test.js src/components/ui/loading-states.test.js
```

`frontend/vite.config.js` 已将 Vitest 默认环境设为 `jsdom`，组件与视图测试不再重复写 `// @vitest-environment jsdom`；只有必须跑在 Node 环境的测试文件才显式声明 `// @vitest-environment node`。

前端测试分工：

- `router/*.test.js`：路由注册、导航权限、posts query 语义。
- `auth/session.test.js`：refresh、`me` 拉取、single-flight、anonymous / error 状态。
- `api/*.test.js`：axios interceptor、endpoint 解析、Result unwrap、幂等 key 缓存。
- `im/imRealtimeClient.test.js`：session bootstrap、WS connect ticket、重连和发送消息。
- `stores/*.test.js`：UI 偏好（主题三态、密度、侧边栏）等 Pinia store 行为。
- `styles/*.test.js`：设计令牌与全局样式静态守卫（令牌值、对比度、`var()` 引用、`data-theme` 覆盖、z-index、reduced-motion、原语内部类视图登记、非零字距登记、手写 `<svg>` 零允许）。
- `components/ui/loading-states.test.js`：加载态静态守卫（裸「加载中」零允许、UiState 限定 empty / error / development、加载可访问名称统一由 UiSkeleton 提供）。
- `views/*State.test.js`：复杂页面纯状态转换。
- `views/*View.test.js` / `components/**/*.test.js`：Vue 组件交互和用户可见状态。

复杂页面逻辑优先写纯函数测试。只有必须验证渲染、事件绑定或组件生命周期时，才写组件测试。

## single Playwright 本地 E2E

独立浏览器验收套件位于：

```text
tests/playwright-single
```

它面向已经启动的 `single` 拓扑，默认访问 `http://localhost:12881` 和
`http://localhost:12880`。Playwright `globalSetup` 每次运行通过 UI 登录一次 `aaa` / `bbb` / `admin`，把 refresh cookie 与 session hint 写入被 git 忽略的 `.auth/*.json`；smoke/regression/visual 用例复用这些 storage state，并在每个测试结束时回写轮换后的 refresh token，不再由每个 spec 重复走 UI 登录。只有认证用例本身（`00-smoke` 的 UI 登录、`01-auth` 的登录/退出）保留 UI 登录路径。常用命令：

```bash
./deploy/deployment.sh up --stack single --no-observability -- --wait --wait-timeout 120
npm --prefix tests/playwright-single install
npm --prefix tests/playwright-single run lint
npm --prefix tests/playwright-single run typecheck
npm --prefix tests/playwright-single run test:smoke
npm --prefix tests/playwright-single run test:regression
npm --prefix tests/playwright-single run test:visual

`test` 是 `test:regression` 的别名。所有产品用例都使用成功语义；统一 fixture
会审计 API 4xx/5xx、浏览器页面错误和应用控制台错误，除明确的匿名认证探针和
后台授权断言外，发现任一错误都会使测试失败。

`test:visual` 是独立的 `@visual` 套件，不参与 `@smoke` / `@regression` 筛选。
固定矩阵在 1440×900、compact 密度下运行 Chromium light 的 18 个页面状态，
并为登录、Posts、PostDetail、Settings 增加 dark project，共提交 22 张 PNG。
CI 固定 Ubuntu 24.04、lockfile Chromium 和 Noto CJK；基线只允许通过
`test:visual -- --update-snapshots` 有意更新并审查 PNG diff，默认截图阈值不放宽。

状态会变化的用例会创建带时间戳的本地测试数据。当前套件不自动清空
single 数据库、Redis、对象存储或 Elasticsearch。

## Observability Governance

Run these from the repository root after changing observability docs, contracts, Collector config, Logback JSON fields, or metric dimensions:

```bash
./deploy/tests/run-contracts.sh config
```

## Mock Data Studio 测试

从仓库根目录执行：

```bash
npm --prefix tools/mock-data-studio run lint
npm --prefix tools/mock-data-studio run typecheck
npm --prefix tools/mock-data-studio test
```

定向示例：

```bash
npm --prefix tools/mock-data-studio test -- \
  test/env.test.mjs \
  test/cli.test.mjs \
  test/planner.test.mjs \
  test/delete-batch-service.test.mjs
```

修改 `tools/mock-data-studio` 的生成逻辑时，优先补：

- env 解析。
- CLI 参数和同步批次状态。
- planner target / deficit 计算。
- batch repository / delete 顺序。
- community API 或 domain generator 的字段语义。

## 文档验证

只改 Markdown 或 README 时，最小验证：

```bash
git diff --check -- docs README.md frontend/README.md backend/README.md deploy/README.md tools
```

如果文档新增命令示例，优先执行不会破坏本地状态的命令，例如：

```bash
cd frontend
npm test -- src/router/authGuard.test.js
```

不要为了验证文档示例执行 destructive 命令，例如删除 volume、清空数据库或强制重建索引，除非任务明确要求且已经确认影响范围。

## 测试写法要求

- 每个 bugfix 优先补能复现原问题的测试。
- 每个新业务规则至少覆盖成功路径、拒绝路径和边界输入。
- 架构迁移同时补 ArchUnit 或更新现有 ArchUnit 断言。
- 前端异步测试避免任意长 timeout，优先等待明确事件、Promise 或 DOM 状态。
- 测试数据使用最小必要字段，避免复制生产 DTO 全量字段。
- 不要用 snapshot 掩盖行为断言；只有稳定、低噪声 UI 结构才使用 snapshot。
