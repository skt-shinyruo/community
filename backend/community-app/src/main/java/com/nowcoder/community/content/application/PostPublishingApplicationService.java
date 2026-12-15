package com.nowcoder.community.content.application;

import com.nowcoder.community.common.exception.BusinessException;
import com.nowcoder.community.common.id.UuidV7Generator;
import com.nowcoder.community.common.idempotency.IdempotencyGuard;
import com.nowcoder.community.content.application.command.PostMediaReferenceCommand;
import com.nowcoder.community.content.domain.model.PostDraft;
import com.nowcoder.community.content.domain.model.PostContentBlock;
import com.nowcoder.community.content.domain.model.PostContentBlockCommandSpec;
import com.nowcoder.community.content.domain.model.PostMediaAsset;
import com.nowcoder.community.content.domain.model.PostMediaAssetLifecycle;
import com.nowcoder.community.content.domain.model.PostMediaKind;
import com.nowcoder.community.content.domain.model.PostMediaReferenceOperation;
import com.nowcoder.community.content.domain.model.PostMediaReferenceStatus;
import com.nowcoder.community.content.domain.model.PostSnapshot;
import com.nowcoder.community.content.domain.model.PostVideoState;
import com.nowcoder.community.content.domain.repository.CategoryContentRepository;
import com.nowcoder.community.content.domain.repository.PostContentBlockRepository;
import com.nowcoder.community.content.domain.repository.PostMediaAssetRepository;
import com.nowcoder.community.content.domain.repository.PostRepository;
import com.nowcoder.community.content.domain.repository.TagContentRepository;
import com.nowcoder.community.content.domain.service.PostContentBlockPolicy;
import com.nowcoder.community.content.domain.service.PostPublishingDomainService;
import com.nowcoder.community.content.exception.ContentErrorCode;
import com.nowcoder.community.common.idempotency.RequestFingerprint;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static com.nowcoder.community.common.exception.CommonErrorCode.FORBIDDEN;
import static com.nowcoder.community.common.exception.CommonErrorCode.INVALID_ARGUMENT;

@Service
public class PostPublishingApplicationService {

    private static final String CREATE_POST_IDEMPOTENCY_SCOPE = "content:create_post";

    private final ContentSanitizer sensitiveFilter;
    private final IdempotencyGuard idempotencyGuard;
    private final ContentTextCodec textCodec;
    private final PostBusinessEventLogger postBusinessEventLogger;
    private final UserModerationGuard moderationGuard;
    private final PostPublishingDomainService domainService;
    private final PostContentBlockPolicy blockPolicy;
    private final PostRepository postRepository;
    private final PostContentBlockRepository postContentBlockRepository;
    private final PostMediaAssetRepository postMediaAssetRepository;
    private final PostMediaReferenceCommandPublisher mediaReferenceCommandPublisher;
    private final CategoryContentRepository categoryRepository;
    private final TagContentRepository postTagRepository;
    private final PostIntegrationEventPublisher integrationEventPublisher;
    private final PostMediaReferenceScheduler mediaReferenceScheduler;
    private final Clock clock;
    private final UuidV7Generator idGenerator;

    public PostPublishingApplicationService(
            ContentSanitizer sensitiveFilter,
            IdempotencyGuard idempotencyGuard,
            ContentTextCodec textCodec,
            PostBusinessEventLogger postBusinessEventLogger,
            UserModerationGuard moderationGuard,
            PostPublishingDomainService domainService,
            PostContentBlockPolicy blockPolicy,
            PostRepository postRepository,
            PostContentBlockRepository postContentBlockRepository,
            PostMediaAssetRepository postMediaAssetRepository,
            PostMediaReferenceCommandPublisher mediaReferenceCommandPublisher,
            CategoryContentRepository categoryRepository,
            TagContentRepository postTagRepository,
            PostIntegrationEventPublisher integrationEventPublisher,
            PostMediaReferenceScheduler mediaReferenceScheduler,
            Clock clock,
            UuidV7Generator idGenerator
    ) {
        this.sensitiveFilter = Objects.requireNonNull(sensitiveFilter, "sensitiveFilter");
        this.idempotencyGuard = Objects.requireNonNull(idempotencyGuard, "idempotencyGuard");
        this.textCodec = Objects.requireNonNull(textCodec, "textCodec");
        this.postBusinessEventLogger = Objects.requireNonNull(postBusinessEventLogger, "postBusinessEventLogger");
        this.moderationGuard = Objects.requireNonNull(moderationGuard, "moderationGuard");
        this.domainService = Objects.requireNonNull(domainService, "domainService");
        this.blockPolicy = Objects.requireNonNull(blockPolicy, "blockPolicy");
        this.postRepository = Objects.requireNonNull(postRepository, "postRepository");
        this.postContentBlockRepository = Objects.requireNonNull(
                postContentBlockRepository, "postContentBlockRepository");
        this.postMediaAssetRepository = Objects.requireNonNull(postMediaAssetRepository, "postMediaAssetRepository");
        this.mediaReferenceCommandPublisher = Objects.requireNonNull(
                mediaReferenceCommandPublisher, "mediaReferenceCommandPublisher");
        this.categoryRepository = Objects.requireNonNull(categoryRepository, "categoryRepository");
        this.postTagRepository = Objects.requireNonNull(postTagRepository, "postTagRepository");
        this.integrationEventPublisher = Objects.requireNonNull(integrationEventPublisher, "integrationEventPublisher");
        this.mediaReferenceScheduler = Objects.requireNonNull(mediaReferenceScheduler, "mediaReferenceScheduler");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.idGenerator = Objects.requireNonNull(idGenerator, "idGenerator");
    }

    @Transactional
    public PostCreateResult create(String idempotencyKey, CreatePostCommand command) {
        Objects.requireNonNull(command, "command must not be null");
        UUID userId = command.userId();
        String requestHash = createPostRequestHash(command);
        return idempotencyGuard.executeRequired(
                CREATE_POST_IDEMPOTENCY_SCOPE,
                userId,
                idempotencyKey,
                requestHash,
                ContentErrorCode.REQUEST_REPLAY_CONFLICT,
                PostCreateResult.class,
                () -> {
            moderationGuard.assertCanSpeak(userId);
            categoryRepository.assertExists(command.categoryId());
            List<PostContentBlockCommand> blocks = sanitizeBlocks(blockPolicy.validateAndNormalize(command.blocks()));
            PostDraft draft = domainService.createDraft(userId, sanitize(command.title()), command.categoryId());
            UUID postId = postRepository.create(draft);
            bindMediaAssets(userId, postId, blocks, now());
            postContentBlockRepository.replaceBlocks(postId, toDomainBlocks(postId, blocks));
            postTagRepository.bindTagsToPost(postId, command.tags());
            integrationEventPublisher.postPublished(postId);
            postBusinessEventLogger.postCreate(userId, command.categoryId(), postId);
            return new PostCreateResult(postId);
        });
    }

    @Transactional
    public void updatePost(UUID userId, UUID postId, String title, UUID categoryId, List<String> tags, List<PostContentBlockCommand> blocks) {
        moderationGuard.assertCanSpeak(userId);
        categoryRepository.assertExists(categoryId);
        PostSnapshot post = postRepository.getRequiredSnapshot(postId);
        Date now = now();
        domainService.assertEditableByAuthor(post, userId, now);
        List<PostContentBlockCommand> normalizedBlocks = sanitizeBlocks(blockPolicy.validateAndNormalize(blocks));
        List<UUID> keepAssetIds = mediaAssetIds(normalizedBlocks);
        postRepository.updatePostMeta(postId, sanitize(title), categoryId, now, post.aggregateVersion());
        bindMediaAssets(userId, postId, normalizedBlocks, now);
        postContentBlockRepository.replaceBlocks(postId, toDomainBlocks(postId, normalizedBlocks));
        releaseRemovedMediaAssets(userId, postId, keepAssetIds, now);
        postTagRepository.replaceTagsForPost(postId, tags);
        integrationEventPublisher.postUpdated(postId, post.categoryId());
        postBusinessEventLogger.postUpdate(userId, categoryId, postId);
    }

    @Transactional
    public void deleteByAuthor(UUID userId, UUID postId) {
        PostSnapshot post = postRepository.getRequiredSnapshot(postId);
        domainService.assertDeletableByAuthor(post, userId);
        boolean changed = postRepository.markDeletedByAuthor(postId, userId, now(), post.aggregateVersion());
        if (!changed) {
            return;
        }
        mediaReferenceScheduler.scheduleReleaseForDeletedPost(postId);
        integrationEventPublisher.postDeleted(postId);
        postBusinessEventLogger.postDeleteByAuthor(userId, postId);
    }

    private String sanitize(String value) {
        String trimmed = value == null ? "" : value.trim();
        String filtered = sensitiveFilter.filter(textCodec.escapeOnWrite(trimmed));
        return filtered == null ? "" : filtered;
    }

    private List<PostContentBlockCommand> sanitizeBlocks(List<PostContentBlockCommand> blocks) {
        return blocks.stream()
                .map(block -> new PostContentBlockCommand(
                        block.type(),
                        sanitize(block.text()),
                        block.assetId(),
                        block.language(),
                        sanitize(block.caption()),
                        block.displayName(),
                        block.metadata()
                ))
                .toList();
    }

    private String createPostRequestHash(CreatePostCommand command) {
        List<PostContentBlockCommand> blockCommands = command.blocks() == null ? List.of() : command.blocks();
        List<String> tagValues = command.tags() == null ? List.of() : command.tags();
        String blocks = blockCommands.stream()
                .map(this::canonicalBlock)
                .collect(Collectors.joining(","));
        String tags = tagValues.stream()
                .map(this::canonicalValue)
                .collect(Collectors.joining(","));
        String canonical = "content:create_post"
                + "|title=" + canonicalValue(command.title())
                + "|categoryId=" + canonicalValue(command.categoryId())
                + "|tags=[" + tags + "]"
                + "|blocks=[" + blocks + "]";
        return RequestFingerprint.sha256(canonical);
    }

    private String canonicalBlock(PostContentBlockCommand block) {
        return "type=" + canonicalValue(block.type())
                + ";text=" + canonicalValue(block.text())
                + ";assetId=" + canonicalValue(block.assetId())
                + ";language=" + canonicalValue(block.language())
                + ";caption=" + canonicalValue(block.caption())
                + ";displayName=" + canonicalValue(block.displayName())
                + ";metadata=" + canonicalMetadata(block.metadata());
    }

    private String canonicalMetadata(Map<String, Object> metadata) {
        if (metadata == null) {
            return "<null>";
        }
        return metadata.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .map(entry -> canonicalValue(entry.getKey()) + "=" + canonicalValue(entry.getValue()))
                .collect(Collectors.joining(",", "{", "}"));
    }

    private String canonicalValue(Object value) {
        return value == null ? "<null>" : String.valueOf(value);
    }

    private List<PostContentBlock> toDomainBlocks(UUID postId, List<PostContentBlockCommand> blocks) {
        return IntStream.range(0, blocks.size())
                .mapToObj(index -> {
                    PostContentBlockCommand block = blocks.get(index);
                    return new PostContentBlock(
                        null,
                        postId,
                        index,
                        block.type(),
                        block.text(),
                        block.assetId(),
                        block.language(),
                        block.caption(),
                        block.displayName(),
                        block.metadata()
                    );
                })
                .toList();
    }

    private void bindMediaAssets(UUID userId, UUID postId, List<PostContentBlockCommand> blocks, Date now) {
        List<UUID> assetIds = mediaAssetIds(blocks);
        if (assetIds.isEmpty()) {
            return;
        }
        Map<UUID, PostMediaAsset> assetsById = postMediaAssetRepository.listByIds(assetIds).stream()
                .collect(Collectors.toMap(PostMediaAsset::id, Function.identity(), (left, right) -> left));
        Set<UUID> newlyBoundAssetIds = new HashSet<>();
        for (PostContentBlockCommand block : blocks) {
            if (block.assetId() == null) {
                continue;
            }
            if (!newlyBoundAssetIds.add(block.assetId())) {
                throw new BusinessException(INVALID_ARGUMENT, "媒体资源不能重复使用");
            }
            PostMediaAsset asset = assetsById.get(block.assetId());
            validateMediaAsset(userId, postId, block, asset);
            if (asset.referenceStatus() == PostMediaReferenceStatus.BOUND
                    || asset.referenceStatus() == PostMediaReferenceStatus.BIND_PENDING) {
                continue;
            }
            UUID referenceId = idGenerator.next();
            long operationVersion = postMediaAssetRepository.requestBind(
                    asset.id(),
                    postId,
                    referenceId,
                    "video".equals(block.type()) ? PostVideoState.PENDING_TRANSCODE : PostVideoState.NONE,
                    now
            );
            mediaReferenceCommandPublisher.publish(new PostMediaReferenceCommand(
                    asset.id(),
                    PostMediaReferenceOperation.BIND,
                    operationVersion,
                    userId
            ));
        }
    }

    private void releaseRemovedMediaAssets(UUID userId, UUID postId, List<UUID> keepAssetIds, Date now) {
        Set<UUID> keepAssetIdSet = Set.copyOf(keepAssetIds);
        List<PostMediaAsset> removedAssets = postMediaAssetRepository.listByPostId(postId).stream()
                .filter(asset -> asset.referenceStatus()
                        == PostMediaReferenceStatus.BOUND
                        || asset.referenceStatus()
                        == PostMediaReferenceStatus.BIND_PENDING)
                .filter(asset -> !keepAssetIdSet.contains(asset.id()))
                .toList();
        removedAssets.forEach(asset -> {
            long operationVersion = postMediaAssetRepository.requestRelease(asset.id(), now);
            mediaReferenceCommandPublisher.publish(new PostMediaReferenceCommand(
                    asset.id(),
                    PostMediaReferenceOperation.RELEASE,
                    operationVersion,
                    userId
            ));
        });
    }

    private void validateMediaAsset(UUID userId, UUID postId, PostContentBlockCommand block, PostMediaAsset asset) {
        if (asset == null) {
            throw new BusinessException(INVALID_ARGUMENT, "媒体资源不存在");
        }
        if (!userId.equals(asset.ownerUserId())) {
            throw new BusinessException(FORBIDDEN, "只能使用自己的媒体资源");
        }
        if (asset.lifecycle() != PostMediaAssetLifecycle.UPLOADED && asset.lifecycle() != PostMediaAssetLifecycle.BOUND) {
            throw new BusinessException(INVALID_ARGUMENT, "媒体资源尚未上传完成");
        }
        if (asset.postId() != null && !asset.postId().equals(postId)) {
            throw new BusinessException(INVALID_ARGUMENT, "媒体资源已被其他帖子使用");
        }
        PostMediaKind expectedKind = switch (block.type().toLowerCase(Locale.ROOT)) {
            case "image" -> PostMediaKind.IMAGE;
            case "video" -> PostMediaKind.VIDEO;
            case "file" -> PostMediaKind.FILE;
            default -> null;
        };
        if (expectedKind != null && asset.mediaKind() != expectedKind) {
            throw new BusinessException(INVALID_ARGUMENT, "媒体类型与内容块不匹配");
        }
    }

    private List<UUID> mediaAssetIds(List<PostContentBlockCommand> blocks) {
        return blocks.stream()
                .map(PostContentBlockCommand::assetId)
                .filter(id -> id != null)
                .distinct()
                .toList();
    }

    private Date now() {
        return Date.from(clock.instant());
    }

    public record CreatePostCommand(
            UUID userId,
            String title,
            UUID categoryId,
            List<String> tags,
            List<PostContentBlockCommand> blocks
    ) {
        public CreatePostCommand {
            tags = tags == null ? List.of() : List.copyOf(tags);
            blocks = blocks == null ? List.of() : List.copyOf(blocks);
        }
    }

    public record PostContentBlockCommand(
            String type,
            String text,
            UUID assetId,
            String language,
            String caption,
            String displayName,
            Map<String, Object> metadata
    ) implements PostContentBlockCommandSpec<PostContentBlockCommand> {

        public PostContentBlockCommand {
            metadata = metadata == null
                    ? Map.of()
                    : Collections.unmodifiableMap(new LinkedHashMap<>(metadata));
        }

        @Override
        public PostContentBlockCommand normalized(
                String type,
                String text,
                UUID assetId,
                String language,
                String caption,
                String displayName,
                Map<String, Object> metadata
        ) {
            return new PostContentBlockCommand(type, text, assetId, language, caption, displayName, metadata);
        }
    }

    public record PostCreateResult(UUID postId) {
    }
}
