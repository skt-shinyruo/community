package com.nowcoder.community.content.application;

import com.nowcoder.community.content.contracts.event.PostPayload;
import com.nowcoder.community.content.domain.model.DiscussPost;
import com.nowcoder.community.content.domain.model.PostContentBlock;
import com.nowcoder.community.content.domain.repository.PostContentBlockRepository;
import com.nowcoder.community.content.domain.repository.PostContentRepository;
import com.nowcoder.community.content.domain.repository.TagContentRepository;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.UUID;

/**
 * PostPayload 组装器（SSOT）：统一从权威数据源构造对外事件 payload，避免多处拼装导致字段漂移。
 */
@Component
public class ContentPostPayloadAssembler {

    private final PostContentRepository postContentPort;
    private final PostContentBlockRepository postContentBlockRepository;
    private final TagContentRepository tagContentPort;
    private final PostContentBlockTextProjector postContentBlockTextProjector;
    private final ContentTextCodec textCodec;

    public ContentPostPayloadAssembler(
            PostContentRepository postContentPort,
            PostContentBlockRepository postContentBlockRepository,
            TagContentRepository tagContentPort,
            PostContentBlockTextProjector postContentBlockTextProjector,
            ContentTextCodec textCodec
    ) {
        this.postContentPort = postContentPort;
        this.postContentBlockRepository = postContentBlockRepository;
        this.tagContentPort = tagContentPort;
        this.postContentBlockTextProjector = postContentBlockTextProjector;
        this.textCodec = textCodec;
    }

    public PostPayload assemble(UUID postId) {
        return assemble(postId, null);
    }

    public PostPayload assemble(UUID postId, UUID previousCategoryId) {
        DiscussPost post = postContentPort.getByIdAllowDeleted(postId);
        List<String> tags = tagContentPort.getTagsByPostIds(List.of(postId)).getOrDefault(postId, List.of());
        List<PostContentBlock> blocks = postContentBlockRepository.listByPostId(postId);
        return assemble(post, tags, blocks, previousCategoryId);
    }

    public PostPayload assemble(DiscussPost post, List<String> tags, List<PostContentBlock> blocks) {
        return assemble(post, tags, blocks, null);
    }

    public PostPayload assemble(
            DiscussPost post,
            List<String> tags,
            List<PostContentBlock> blocks,
            UUID previousCategoryId
    ) {
        if (post == null || post.getId() == null) {
            throw new IllegalArgumentException("post 为空或非法");
        }
        return new PostPayload(
                post.getId(),
                post.getUserId(),
                post.getCategoryId(),
                tags == null ? List.of() : tags,
                textCodec.decodeOnRead(post.getTitle()),
                textCodec.decodeOnRead(postContentBlockTextProjector.fullText(blocks)),
                post.getType(),
                post.getStatus(),
                post.getCreateTime() == null ? null : post.getCreateTime().toInstant(),
                post.getUpdateTime() == null ? null : post.getUpdateTime().toInstant(),
                post.getScore(),
                post.getScoreVersion(),
                post.getAggregateVersion(),
                previousCategoryId
        );
    }
}
