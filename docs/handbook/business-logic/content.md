# Content 内容业务逻辑

内容域是主社区链路的核心 owner，拥有帖子、评论、分类、标签、收藏、订阅、举报和内容治理状态。它还负责把内容变更转成事件，驱动搜索、通知、成长任务、奖励和社交清理。

## Owner / SSOT

- content owns 帖子、评论、回复、分类、标签、帖子标签关系、收藏关系、分类订阅关系、举报记录和内容治理动作。
- user owns 作者账号、处罚状态和角色。
- social owns 点赞、关注和拉黑关系。
- search owns Elasticsearch 索引读模型。
- notice owns 站内通知读模型。
- growth/wallet owns 任务进度、奖励和余额事实。

## 入口

HTTP：

- `GET /api/feed/global`
- `GET /api/boards/{boardId}/feed`
- `GET /api/feed/follow`
- `POST /api/posts`
- `POST /api/posts/batch-summary`
- `GET /api/posts/{postId}`
- `PUT /api/posts/{postId}`
- `DELETE /api/posts/{postId}`
- `POST /api/posts/{postId}/delete`
- `POST /api/posts/{postId}/top`
- `POST /api/posts/{postId}/wonderful`
- `GET /api/posts/{postId}/comments`
- `POST /api/posts/{postId}/comments`
- `PUT /api/posts/{postId}/comments/{commentId}`
- `GET /api/posts/{postId}/comments/{commentId}/replies`
- `GET /api/categories`
- `GET /api/subscriptions/categories`
- `GET /api/tags/hot`
- `GET /api/tags/suggest`
- `PUT /api/posts/{postId}/bookmark`
- `DELETE /api/posts/{postId}/bookmark`
- `GET /api/bookmarks`
- `POST /api/reports`
- `GET /api/moderation/reports`
- `POST /api/moderation/actions`
- `GET /api/moderation/actions`
- `POST /api/posts/media/upload-sessions`
- `POST /api/posts/media/{assetId}/upload`

事件/内部：

- 帖子写用例通过 `PostIntegrationEventPublisher` 发布事件；评论写用例由 `CommentApplicationService` 直接调用 `ContentEventPublisher`。两条路径都把 contract event 与 owner 主事实同事务写入 `eventbus.content`。
- `ContentEventKafkaOutboxHandler` 发布 `content.events`，Search、Notice、Growth、Wallet reward、Hot feed 和 Social deletion cleanup 的 Kafka listener 分别进入各自同域 ApplicationService。
- 内容删除只提交 content 主事实和 owner event；social 通过 `content.events` 异步清理失效点赞关系。

## 数据流

内容域是社区主写路径的事件源，核心数据流如下：

1. 读帖：全局/版块/关注 feed 分别从 `FeedController` 进入 `FeedReadApplicationService` / `FollowFeedReadApplicationService`；详情和批量摘要从 `PostController` 进入 `PostReadApplicationService`。content 以帖子主事实为准，不从 search 或 notice 反查。
2. 发帖：`PostPublishingApplicationService.create(...)` 用 `IdempotencyGuard` 包住写操作，先回源 user 判断能否发言，再写帖子元信息、正文 blocks、媒体引用 desired state 和 tag 关系。写入后通过 `PostIntegrationEventPublisher` 把 contract event 写入 owner outbox，由 Kafka 驱动 Search、Notice、Growth、Wallet reward 和 Hot feed 下游投影。
3. 媒体：帖子媒体先在 content 保存 draft asset，再通过 OSS upload session 完成 blob 上传。发帖或改帖时只允许使用当前用户已上传且类型匹配的 asset；主事务把引用写成 pending 并同事务 enqueue command，OSS bind/release 在 outbox handler 中执行。
4. 评论：`CommentApplicationService` 校验帖子、目标评论、作者发言资格和拉黑关系后写 `comment`，同步更新帖子评论数并发布评论事件；奖励、成长任务和通知由 `content.events` consumer 异步追平。
5. 删除和治理：作者删除、治理删除和帖子下线都改变 content 主事实，再发布事件让 search 删除或更新 ES 文档、notice 生成治理通知、social listener 清理失效实体上的点赞关系。

## 帖子读取

feed HTTP 列表使用 opaque cursor：`FeedReadApplicationService` 读全局/版块热流，`FollowFeedReadApplicationService` 读关注流。`PostReadApplicationService` 负责详情、批量摘要和 owner query 所需的帖子读模型装配：

1. `listPosts(...)` 只通过 content owner query contract 供跨域组装使用，不对应已退役的 `GET /api/posts` 列表路由。
2. owner query 可按 `order`、`categoryId`、`tag` 和订阅条件组装摘要。
3. feed 的排序与分页语义以 `FeedReadApplicationService` 返回的 rank version 和 opaque cursor 为准。
4. 读出帖子后批量加载最新评论活动、标签和正文 blocks。
5. 摘要装配不把点赞状态放在 content 主事实里。
6. 摘要 `preview` 从 blocks 投影生成，不读取旧正文内容字段。
7. `getPostDetail(...)` 读取帖子详情、正文 blocks、媒体资源、标签、点赞数、当前用户点赞状态、收藏状态。
8. 帖子详情返回 `blocks`，正文由 `paragraph`、`code`、`image`、`video`、`file` 组成。
9. 媒体 block 会带出可展示的媒体视图；视频允许以处理中状态展示。
10. `listPostsByUser(...)` 用于用户主页最近帖子。
11. `listPostsByIds(...)` 用于批量摘要；HTTP request DTO 和 ApplicationService 都显式限制为最多 `200` 个 post ID，绕过 HTTP 的内部调用也不能放大查询。

匿名用户可读公开帖子，但订阅流和收藏状态需要当前用户。

### Feed、缓存与降级

全局和版块 hot feed 的读取顺序：

1. `FeedReadApplicationService` 解码 opaque cursor，把 page size 约束在 `1..50`，并拒绝游标中越过服务端页码/大小上限的伪造值。生产 Redis 投影按 `type + score + createTime + postId` 完整总序做 lex keyset 读取，后续页使用上一页边界，不使用 `page * limit` offset。
2. 每个投影页携带 scope epoch。只有 epoch 稳定、存在一行 lookahead 且版本化 summary 的 `id/type/score/createTime` 与完整投影逐项一致时，application 才直接返回且不查询 repository；opaque cursor 同时携带完整边界与 epoch。页间投影发生写入或删除时，epoch 不匹配会 fail closed 到 SQL keyset 回源。
3. 投影没有 lookahead 只说明到达当前缓存尾，不代表 owner 数据结束；该页必须用同一边界回源确认。cache miss、Redis 异常、坏成员或 summary 排序元组不一致同样进入跨节点 `HotPathSingleFlight`。同一 scope/page/size/boundary 只有一个请求回源，其他请求返回空的 degraded-safe 页面并记录 `singleflight_busy`，避免并发打满 repository。
4. `content.feed.latest-fallback-enabled=true` 时，leader 从 content repository 按同一完整 hot order 做一行 lookahead，best-effort 回填 feed 和 summary cache；关闭 fallback 时 miss 返回空页。
5. Redis 读取、rank version、回填失败不会把缓存当主事实；路径记录 `hit`、`fallback`、`empty`、`degraded` 或 `singleflight_busy` 指标。

关注流由 `FollowFeedReadApplicationService` 处理：必须登录，最多向 social 查询 `200` 个 followee，以 `createTime + postId` 游标读取最近可见帖子；页面缓存不是关注关系或帖子事实。

帖子详情缓存只保存帖子壳（正文、标题、分类、标签等），详情读取在 shell 上叠加权威 counter 与当前查看者点赞/收藏状态。因此点赞、评论创建/编辑/删除都不淘汰 detail shell；只有帖子正文编辑/治理变更和删除才失效或 terminal fence detail。feed 投影与 after-commit callback 都只清理 global 和受影响板块，分类迁移同时清理旧、新板块，不再扫描全部分类 fan-out。

`CacheTtlPolicy` 对 summary、detail、comment page 和 follow page 使用稳定抖动：以 cache key 的 CRC32 在 `0..ttlJitterSeconds` 取偏移并加到基础 TTL，同一个 key 的 TTL 可重复，批量 key 不会同刻过期。当前代码默认基础 TTL 分别为 `300s`、`300s`、`120s`、`60s`，jitter 为 `60s`；非正基础 TTL 收敛到 `1s`。

### 热度、预热与 Counter

`PostHotFeedProjectionKafkaListener` 识别 post publish/update/delete、comment create/delete 和 post like create/remove。已识别事件必须有 event ID、发生时间和正数 owner version；这些事件只表示“当前热度可能变化”，不携带可累加的 score 权重。listener 只把 `PostDeleted` 标记为 terminal deletion，其他 post/comment/like 事件均为普通重算信号；它明确忽略派生的 `PostScoreUpdated`，避免 score 投影回吃自身事件。`PostHotFeedProjectionApplicationService` 按 source event ID 去重并用每帖锁串行化。新 Post event 与携带 `postAggregateVersion` 的 comment event 共享 `post` lane，并按 Post aggregate version 判旧；legacy Post、legacy comment 和 social lane 不把时间戳版本当作水位，以免时钟回拨误杀后续信号。普通事件始终回源当前帖子和点赞事实后再更新：

```text
weight = (wonderful ? 75 : 0)
       + max(commentCount, 0) * 10
       + max(likeCount, 0) * 2
score  = log10(max(weight, 1)) + daysSince(2014-08-01 UTC)
       + (top ? 1_000_000 : 0)
```

terminal deletion 不等待帖子删除状态对当前数据库读取可见，也不读取帖子、点赞数或重算 score；guard 接受后直接从 feed、summary 和 detail projection 移除帖子。feed 删除只覆盖 global 和受影响板块（事件 payload board / 当前 board），由调用方枚举旧/新板块，不扫描全部 category。每个 sink 在删除时同时写 7 天 fence；保护窗口内，即使一个旧普通投影已通过 guard `CURRENT`、lease 随后过期，它的 feed upsert、summary put 和 detail put 仍会在 sink 内被原子拒绝。普通 cache 淘汰不会创建或清除 terminal fence。

即使删除事件 version 小于 post lane 已提交 version，它仍可提交 tombstone，同时 version 保持两者最大值；7 天 tombstone 随后压制保护窗口内的普通投影，重复删除按 event/tombstone 幂等返回。任一 sink fence 写入异常都会传播，application 在 `finally` abort guard attempt，且不会注册 after-transaction commit；只有全部 sink fence 成功后才允许提交 guard tombstone。超过 7 天的 replay 必须先回源 owner 当前事实并重建投影，不能直接恢复旧 cache writer。

普通事件读到已删除帖子时也会从 feed、summary 和 detail cache 移除；普通帖和加精帖都会以当前活跃 Post aggregate version 做 CAS 更新 DB score。成功写入原子递增 `score_version`，并在同一个短事务写 `PostScoreUpdated` outbox；随后才在事务外更新 counter cache、global/board hot feed，并淘汰旧 summary/detail。版本已变化或帖子已删除时，score CAS 失败并让事件重试，不会继续写旧缓存。projection guard 只在业务事务提交后 commit，回滚或异常时 abort；commit 若失去 lease 会抛错，交给 Kafka retry / `.dlq`，不能在 tombstone 未落盘时静默确认事件。Redis key 的 Cluster hash tag、TTL 和升级约束见 [数据与存储](../data-and-storage.md#redis)。

`HotPathPrewarmApplicationService` 在 single-flight 锁内从 content 当前事实预热全局及前 N 个版块的 hot feed、summary 和 detail。代码默认每次 `2` 页、每页 `20`、最多 `20` 个版块、锁 TTL `30s`；`HotPathPrewarmJob` 默认每 `60s` 调用一次，重复节点由 single-flight 收敛。

`PostCounterApplicationService` 把浏览、点赞、评论、收藏和 score 作为派生 counter 读取模型。Redis 首次缺失时以 `post_counter_snapshot` 恢复浏览基线，并从各 owner 重建点赞、评论、收藏和 score；持久基线读取失败时，本次请求可以用当前可读事实临时降级，但不得把零值写成已初始化基线，也不得记录依赖该基线的新浏览，后续请求会重新恢复。初始化在 Lua 内清理旧 overlay，避免把已包含新事实的 owner 基线重复叠加；若 `initialized` 或任一 `base*` 字段损坏，Lua 会先原子隔离尚未 flush 的浏览 delta，基线恢复成功后再叠加，不能因修复缓存而丢失新浏览。同一 `postId + viewerKey` 默认 `86400s` 内只增加一次浏览，viewer 去重、浏览增量和 dirty revision 在同一 Lua 脚本完成；其他 owner 写路径只标记 dirty，读取和 flush 回源权威事实，不会被乱序绝对值覆盖。counter/dirty queue 按帖子分成 32 个 Cluster slot；每个 slot 内的清理按读取 revision 做 fencing，MySQL 的 `flush_revision` 又用 CAS 拒绝多实例迟到的旧快照。flush 每批限制在 `1..500`，使用 fail-closed 快照读取：Redis 或任一 owner 事实读取失败时不执行 upsert，也不确认 dirty marker；全部读取和 upsert 成功后才确认，期间出现的新写入仍会保留。dirty 扫描先给各分片公平配额，再把未使用额度重新分给仍活跃的分片；不可解析的 UUID 或 revision score 会从队头删除并继续补位，避免热点分片和坏成员让批次长期欠载。`PostCounterSnapshotFlushJob` 默认启用、每 `30s` 运行，默认 batch `200`；失败只记录并留待下轮重试。v2 与旧 writer 不能滚动混跑，发布前必须停止旧流量，具体 key 与 legacy dirty 排空协议见 [数据与存储](../data-and-storage.md#redis)。

## 发帖

`PostPublishingApplicationService.create(...)` 是发帖写路径：

1. controller 读取当前用户、`Idempotency-Key` 和请求体。
2. application 使用 `IdempotencyGuard.executeRequired("content:create_post", userId, key, ...)` 包裹真实写操作。
3. `ModerationGuard.assertCanSpeak(userId)` 同步回源 user owner 判断是否可发言。
4. 校验分类存在。
5. 校验并规范化正文 blocks，标题、段落、代码、说明文本做 HTML 转义和敏感词处理。
6. `PostPublishingDomainService.createDraft(...)` 只生成帖子元信息草稿。
7. `PostRepository.create(...)` 写入帖子元信息。
8. 校验媒体资源归属、类型和上传状态，并把被 blocks 引用的媒体资源绑定到帖子。
9. `PostContentBlockRepository.replaceBlocks(...)` 写入有序正文 blocks。
10. `TagContentRepository.bindTagsToPost(...)` 绑定标签。
11. `PostIntegrationEventPublisher` 从 owner 当前事实组装 `PostPublished` contract event，并在同一事务写入 outbox。
12. content contract event 进入 Kafka 后，驱动 Search、Notice、Wallet reward、Growth 和 Hot feed 投影异步追平。
13. `PostHotFeedProjectionApplicationService` 收到该 owner event 后回源帖子/点赞当前状态，重算 score 并更新缓存与 hot feed。
14. 写业务事件日志。

幂等语义按 operation + userId + key 去重；发帖指纹包含 title、categoryId、tags 和 blocks。同 key 且指纹相同时返回首次结果，指纹不同时返回 replay conflict。

帖子写接口只接收 block payload。项目尚未部署，没有历史帖子数据，当前实现不保留正文格式迁移路径。

## 帖子媒体上传

`PostMediaApplicationService` 负责帖子正文 block 引用的图片、视频和附件上传会话。

Prepare upload：

1. controller 从登录态解析 actor。
2. `prepareUpload(...)` 校验文件名、content type、媒体类型和文件大小。
3. 文件名 trim 后不能为空，不能超过 255，不能包含 `..`、`/`、`\` 或 null 字符。
4. 支持的 MIME：`image/png`、`image/jpeg`、`image/webp`、`image/gif`、`video/mp4`、`video/webm`、`application/pdf`、`application/zip`。
5. 如果请求显式传 `mediaKind`，必须与 content type 推断出的 `IMAGE`、`VIDEO` 或 `FILE` 一致。
6. 大小限制：图片 10MiB，视频 100MiB，文件 50MiB。
7. application 创建 `PostMediaAsset` draft，生命周期为 `DRAFT`，上传状态为 `PREPARED`，视频状态初始为 `NONE`。
8. 通过 `PostMediaStoragePort.prepareUpload(...)` 创建 OSS 上传会话。
9. OSS 返回的 assetId、objectId、versionId 和 uploadId 必须可回填到 draft，否则视为内部签发失败。
10. draft 持久化后返回上传指令。

Complete upload：

1. `POST /api/posts/media/{assetId}/upload` 传 `uploadId` 和 multipart `file`。
2. application 校验 actor、assetId、uploadId 和文件内容。
3. 只能完成自己的媒体资源，且 upload session、content type 和 content length 必须与 prepare 记录一致。
4. asset 必须仍处于 `DRAFT/PREPARED`；application 以当前 `uploadOperationVersion` 条件 claim，进入 `COMPLETING` 并递增版本。
5. 通过 `PostMediaStoragePort.completeUpload(...)` 在数据库事务外完成 OSS 上传。
6. OSS complete 必须返回 versionId；content 在新事务内以 claimed version 写入 canonical metadata，状态变为 `OBJECT_COMPLETED`。
7. 最后再以同一 operation version 将状态推进到 `COMPLETED`；已完成请求幂等返回。

上传状态机为 `PREPARED -> COMPLETING -> OBJECT_COMPLETED -> COMPLETED`，终态还包括 `FAILED`。`uploadOperationVersion` 防止旧 complete 或 recovery 覆盖新 claim。

`PostMediaUploadRecoveryJob` 扫描长期停留在 `COMPLETING/OBJECT_COMPLETED` 的 asset：`OBJECT_COMPLETED` 只需补最后一次状态提交；`COMPLETING` 会查询 OSS canonical metadata，未知结果重置为 `PREPARED` 供重试，远端不存在标为 `FAILED`，远端已完成则补写 metadata 并推进到 `COMPLETED`。Nacos seed 默认启用，batch `50`、stale `300s`、delay `60s`。

绑定到帖子：

1. 发帖 / 改帖时，`PostPublishingApplicationService` 从正文 blocks 收集 media asset id。
2. 每个媒体资源必须属于当前用户、上传已完成、类型与 block 类型一致。
3. 新引用在 content 主事务内写 `BIND_PENDING`，移除或删帖写 `RELEASE_PENDING`；每次 desired-state 变化递增 `referenceOperationVersion`。
4. 同一事务通过 `OutboxPostMediaReferenceCommandPublisher` enqueue `command.content.post-media-reference`。确定性 event ID 为 `content-media-reference:<assetId>:<operationVersion>:<operation>`。
5. `PostMediaReferenceOutboxHandler` 在主事务之后调用 `PostMediaReferenceApplicationService`。handler 先比较 command version；旧版本直接 no-op，然后在事务外执行 OSS bind/release，并在新事务内以同一 version 标记 `BOUND/RELEASED`。
6. 完整引用状态机为 `UNBOUND -> BIND_PENDING -> BOUND -> RELEASE_PENDING -> RELEASED`；新的 release 可以覆盖尚未完成的 bind，版本 fencing 防止迟到 bind 回写。
7. 帖子详情读取 blocks 时，把媒体 asset 投影为展示视图；视频允许展示处理中状态。

`PostMediaReferenceReconciliationJob` 分页扫描引用状态：pending command 会重新发布；`BOUND` 但帖子已删除时按 `deleted_post` 调度 release，远端引用缺失时按 `remote_missing` 调度 bind repair，`RELEASED` 但远端仍 active 时按 `remote_active` 调度 release repair。相同确定性 event ID 已存在时，publisher 只会把 `DEAD` row 原位重排为 `PENDING`；新建或重排真正成功后才记录 `scheduled`。Nacos seed 默认启用，batch `50`、delay `300s`。

## 改帖和删帖

编辑帖子：

1. 校验用户可发言。
2. 校验分类存在。
3. 读取帖子快照。
4. `PostPublishingDomainService.assertEditableByAuthor(...)` 校验作者和状态。
5. 校验并清洗新的正文 blocks。
6. 以快照中的 `aggregate_version` CAS 更新标题、分类和 `update_time`，成功后聚合版本递增一次；冲突时整个事务回滚。
7. 绑定新增媒体资源。
8. 替换正文 blocks。
9. 释放已从正文移除的媒体资源引用。
10. 替换标签。
11. `PostIntegrationEventPublisher` 以成功写入后的聚合版本在当前事务写 `PostUpdated` contract event outbox。
12. 事务提交后在请求线程立即淘汰本域 feed（global + 旧/新板块）、summary / detail cache；`PostUpdated` 事件携带 previousCategoryId 经 `content.events` 触发 hot-feed 投影重算和同样范围的失败追平。

作者删除：

1. 读取帖子快照。
2. 校验作者和可删除状态。
3. 以快照中的 `aggregate_version` CAS 软删除帖子并递增聚合版本；并发编辑或治理获胜时返回冲突。
4. `PostMediaReferenceScheduler` 在当前事务把未完成媒体引用推进到 `RELEASE_PENDING` 并写 durable command。
5. `PostIntegrationEventPublisher` 在当前事务写 `PostDeleted` contract event outbox。
6. `PostDeleted` owner event 经 `content.events` 触发 social deletion cleanup。
7. 事务提交后立即从本域 hot feed 和读缓存移除帖子并写 7 天 sink fence；`PostDeleted` 事件随后经 `content.events` 追平投影并提交 7 天 projection tombstone，不依赖 Kafka 回环才开始本域失效。

治理删除由 `PostModerationApplicationService.deleteByModeration(...)` 处理，面向管理员/版主，并走同样的内容下线和事件扩散语义。

## 评论和回复

`CommentApplicationService.create(...)` 是评论写路径：

1. controller 读取当前用户、`Idempotency-Key`、路由 `postId` 和请求体。
2. application 先做参数校验，再用 `IdempotencyGuard` 包裹写入。
3. 真实写入放入显式事务模板，避免幂等外层事务污染。
4. 校验用户可发言。
5. 回源读取帖子。
6. `CommentDomainService.resolveCreateTarget(...)` 解析评论目标：
   - 对帖子评论：目标是帖子作者。
   - 对评论回复：目标评论必须 active，且归属当前帖子。
7. 如果评论者和目标用户存在拉黑关系，拒绝评论。
8. 文本清洗和敏感词处理。
9. 以 `status != 2` 条件增加帖子评论数；条件失败时立即终止，封住评论创建与删帖竞态。
10. 写入评论；计数或评论写入任一步失败都会回滚整个事务。
11. `ContentEventPublisher` 将 `CommentCreated` contract event 与评论主事实同事务写入 `eventbus.content`。
12. owner outbox handler 发布 `content.events`，Notice、Growth 和 Wallet reward listener 进入各自 ApplicationService；失败走 Kafka retry / `.dlq`。
13. 评论事件经 `content.events` 触发 hot-feed 投影重算。

评论编辑：

- 只能作者编辑。
- 评论必须 active。
- 路由帖子必须与真实帖子归属一致。
- 编辑窗口由 domain service 控制，当前为创建后 15 分钟内。
- 编辑后更新内容、更新时间和编辑次数。

评论删除：

- 删除根评论时先在独立短事务中写入 tombstone，立即阻断新回复；已有回复按固定批量在独立事务中删除。任一批失败后，重试同一删除命令会从剩余活跃回复继续，不会重新扣减已完成批次的计数。
- 批处理查询使用 `idx_comment_root_cleanup(root_comment_id,status,create_time,id)`，避免热门评论树形成无界锁集合或动态超长 SQL。
- 后台 reconciliation 每轮最多扫描 `content.comment-thread-cleanup.batch-size` 个 root，每个 root 最多执行 `max-batches-per-root` 个回复批次；达到预算后以一次只读探测区分恰好完成和仍有剩余，未完成的 root 标记为 deferred 并继续处理后续 root。单 root 失败日志同时记录 root ID 和异常堆栈，下轮仍可重试。

- 作者删除校验作者和路由帖子。
- 治理删除校验治理动作。
- 删除是软删除，并包含 active descendant replies。
- 按实际从可见变删除的数量递减帖子评论数。
- 对每条被删评论发布删除事件。
- 被删评论的点赞由 `content.events -> SocialContentDeletionKafkaListener` 异步清理，并由 social reconciliation 追平。

### 评论排序与游标

`GET /api/posts/{postId}/comments` 支持 `sort=latest|earliest|hot`（缺省 `latest`，未知取值返回 `400`）；回复列表恒定按时间正序，不带排序参数：

- `latest` / `earliest`：`CommentContentRepository.listRootCommentsAfter(...)` 以 SQL keyset 实现（`idx_comment_post_root`），id tie-break 保证同秒评论稳定排序，探针行（`size+1`）决定 `nextCursor` 是否存在。
- `hot`：点赞数优先、时间倒序、id 倒序。每页固定取该帖最新的 `200` 条根评论作为候选窗口（不带时间边界，翻页游标不缩小窗口），通过 social owner query `SocialLikeQueryApi.counts(COMMENT, ids)` 批量取评论点赞数并在内存重排；翻页游标携带 `(likeCount, createTime, commentId)` 三元组，续页保留严格小于该 rank 的候选。固定窗口保证翻页不漏行：同一候选集反复重排、只由 rank 游标推进；更旧的评论不参与热度视图（超出窗口即不进 hot 排序）。social 读取失败时降级为按时间排序，不让评论读取失败。
- 游标 payload 是版本化 opaque 结构（v2），根评论游标携带 `sort` scope，跨排序 / 跨帖 / 跨 kind 的游标一律按 `400 invalid argument` 拒绝，客户端不能把一种排序的 `nextCursor` 用于另一种排序。
- 首页（空 cursor）按 `(postId, sort, size)` 维度缓存于 `CommentPageCache`（Redis key `comment:root-page:v4:*`），评论写入 / 编辑 / 删除后整帖驱逐；深链 `commentId` / `replyId` 依赖逐页加载定位，与排序无耦合——前端在目标不在当前页时按当前排序继续加载更多。

## 分类、标签、收藏、订阅

分类：

- `CategoryApplicationService.listCategories()` 返回分类列表。
- application 只做 domain model 到 `CategoryApplicationService.CategoryResult` 的转换。
- 返回字段包括 id、name、description、position 和 postCount。
- 分类排序、过滤和计数口径由 `CategoryContentRepository` 实现决定；controller 不直接访问 repository。
- 发帖和改帖必须校验分类存在。
- 分类是内容组织主事实，不由用户域持有。

标签：

- `TagApplicationService.listHotTags(limit)` 返回热门标签。
- `suggestTags(q, limit)` 按输入建议标签。
- application 只做 `HotTag` 到 `TagApplicationService.HotTagResult(name, useCount)` 的转换。
- limit、关键词规范化和结果排序由 `TagContentRepository` 承担。
- 发帖绑定标签，改帖替换标签。

收藏：

- `BookmarkApplicationService.add(userId, postId)` 收藏帖子。
- `remove(...)` 取消收藏。
- `listBookmarkedPostSummaries(...)` 回源帖子摘要。
- 收藏写事务先用 `SELECT ... FOR UPDATE` 锁定仍处于非删除状态的帖子，再使用 `INSERT ... SELECT` 在写入语句内二次校验；它与帖子删除串行化，删除提交后到达的收藏不会落入关系表。重复收藏仍按幂等成功处理，帖子不存在或已删除则返回 `POST_NOT_FOUND`。
- 收藏关系和 `post_bookmark_counter_reconciliation` revision 在同一事务提交；重复收藏或重复取消也会推进 revision。事务提交后再尝试标记 Redis dirty，避免数据库回滚时产生派生读模型副作用。
- Redis dirty 标记失败不会丢失修复工作。counter job 先扫描持久 reconciliation token，标记 Redis dirty，并把收藏 owner 的绝对计数与 `post_counter_snapshot` 对比；只有两者一致时才按扫描 revision CAS 清除 pending。失败 token 会按 revision CAS 移到队尾，避免固定失败前缀饿死后续帖子；并发新收藏会推进 revision，旧 worker 不能确认新任务。
- 收藏是用户对帖子的读偏好，不改变帖子主事实。

订阅：

- `listSubscribedCategoryIds(...)` 返回用户订阅分类。
- 订阅流要求登录态，当前运行面只保留订阅列表读取。

## 举报和审核

举报：

1. 用户提交目标类型、目标 ID、原因和详情。
2. content 校验目标存在。
3. 写举报记录。
4. 返回举报 ID。

审核：

1. 管理员/版主查询举报列表。
2. `ModerationApplicationService.takeAction(...)` 根据 action、reason、duration 决策。
3. `ModerationDecisionDomainService` 解析具体治理动作。
4. 可能执行内容下线、用户处罚、举报状态更新和动作记录。
5. 用户处罚携带 `actorUserId` 通过 user owner action 更新，最终角色层级授权由 user owner 判定。
6. 治理结果可投影通知。

帖子置顶/加精/管理删除由 `PostModerationApplicationService` 处理，要求 actor 拥有治理权限。

## 内容事件和投影

本地 domain events：

- content 当前没有本地 Spring event bridge。帖子和评论都在 owner ApplicationService 的主事务内直接写 contract event outbox。

contract events：

- `PostIntegrationEventPublisher` 从帖子 owner 当前事实组装 `content.contracts.event` 并直接写 outbox port。
- `CommentApplicationService` 从评论 owner 当前事实组装 `content.contracts.event` 并直接写 outbox port。

下游：

- 发帖、评论、治理等 content contract event 在 owner transaction 写入 `eventbus.content`，由 owner handler 发布到 `content.events`。
- Search、Notice、Growth、Wallet reward、Hot feed 和 Social deletion cleanup 分别从 `content.events` 的 Kafka listener 进入本域 ApplicationService。
- Search 回源 content 当前状态决定 upsert/delete ES；搜索正文从 blocks 投影生成。
- `SocialContentDeletionKafkaListener` 在收到帖子/评论删除 contract event 后进入 social `LikeApplicationService` 清理点赞关系；content 不同步调用 social。

帖子 hot-feed 和社交派生刷新：

- `PostHotFeedProjectionKafkaListener` 消费 `content.events` / `social.events`，只把已识别目标事件交给 `PostHotFeedProjectionApplicationService`。
- `PostHotFeedProjectionApplicationService` 按 source event ID 去重并以每帖锁串行化；只有 Post aggregate lane 使用单调版本，legacy/comment/social lane 回源当前 post / like 状态重算。
- 只有 `entityType=POST` 时才会提取 postId；优先用 payload.postId，缺失时回退到 payload.entityId。
- 提取到 postId 后更新 score、summary/detail cache 和 global/board hot feed；失败进入 Kafka retry / `.dlq`，不回滚已提交的 owner 事务。

## Owner Entity Resolution

`ContentEntityResolutionApplicationService.resolve(entityType, entityId)` 是 content owner 暴露给外域的实体归属解析用例。它只支持 `POST` 和 `COMMENT`：

- `POST`：读取帖子主事实，返回帖子作者和帖子 id。
- `COMMENT`：允许读取已删除评论行以解析关系，但目标评论自身必须 active；随后沿评论父链向上追溯到根帖子，最多 12 跳。父评论缺失、非 active、链路不是 `POST/COMMENT`、或超过跳数都会返回无法解析。
- 解析到根帖子后会再次读取帖子主事实，确保帖子存在；返回评论作者和根帖子 id。

这个用例用于点赞、通知、成长等外域判断目标 owner 和根内容，不把 comment/post repository 暴露给外域，也不把 content 内部 domain model 作为跨域协作模型。

## 失败和一致性

- 发帖和评论是 HTTP 幂等写。
- 媒体上传 prepare / complete 当前不走 HTTP Idempotency-Key；重复 complete 受 asset lifecycle 约束。
- 通知、搜索、评论奖励、成长任务和 hot-feed 都通过 owner Kafka consumer retry / `.dlq` 追平；ES 和这些读模型都不是内容主事实。
- 点赞清理是 Kafka-backed 最终一致消费；失败进入 retry / `.dlq`，并由 social reconciliation 扫描遗留点赞，不回滚已提交删除。
- 用户处罚和拉黑关系需要同步回源 owner 判断。
- 删除/下线都是软删除和事件扩散，不物理删除主事实行。
- 媒体 prepare/complete 失败会阻断对应上传动作；reference 主事务只保证 desired state 与 outbox command 原子提交，远端失败由 outbox retry/DEAD 和 reconciliation 追平。

## 关键代码

- `content.controller.PostController`
- `content.controller.PostMediaController`
- `content.controller.CategoryController`
- `content.controller.TagController`
- `content.controller.BookmarkController`
- `content.controller.SubscriptionController`
- `content.controller.ReportController`
- `content.controller.ModerationController`
- `content.application.PostPublishingApplicationService`
- `content.application.PostIntegrationEventPublisher`
- `content.application.PostMediaApplicationService`
- `content.application.PostMediaUploadRecoveryApplicationService`
- `content.application.PostMediaReferenceApplicationService`
- `content.application.PostMediaReferenceScheduler`
- `content.application.PostMediaReferenceReconciliationApplicationService`
- `content.application.PostReadApplicationService`
- `content.application.CommentApplicationService`
- `content.application.CommentReadApplicationService`
- `content.application.BookmarkApplicationService`
- `content.application.SubscriptionApplicationService`（分类订阅纯读入口）
- `content.application.ReportApplicationService`
- `content.application.ModerationApplicationService`
- `content.application.PostModerationApplicationService`
- `content.application.FeedReadApplicationService`
- `content.application.FollowFeedReadApplicationService`
- `content.application.PostHotFeedProjectionApplicationService`
- `content.application.FeedReadApplicationService`
- `content.application.FollowFeedReadApplicationService`
- `content.application.HotPathPrewarmApplicationService`
- `content.application.PostCounterApplicationService`
- `content.application.CacheTtlPolicy`
- `content.application.ContentEntityResolutionApplicationService`
- `content.domain.service.PostHotnessDomainService`
- `content.domain.service.*`
- `content.infrastructure.event.*`
- `content.infrastructure.job.PostMediaUploadRecoveryJob`
- `content.infrastructure.job.PostMediaReferenceReconciliationJob`
- `content.contracts.event.*`
