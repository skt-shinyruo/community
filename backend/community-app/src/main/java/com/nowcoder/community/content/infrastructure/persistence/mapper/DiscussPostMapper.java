package com.nowcoder.community.content.infrastructure.persistence.mapper;

// 帖子数据访问层：负责帖子查询与状态/计数等更新操作。
import com.nowcoder.community.content.domain.model.DiscussPost;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;
import java.util.Date;
import java.util.UUID;

@Mapper
public interface DiscussPostMapper {

    List<DiscussPost> selectDiscussPosts(
            @Param("userId") UUID userId,
            @Param("categoryId") UUID categoryId,
            @Param("categoryIds") java.util.List<UUID> categoryIds,
            @Param("tag") String tag,
            @Param("offset") int offset,
            @Param("limit") int limit,
            @Param("orderMode") int orderMode
    );

    List<DiscussPost> selectHotPostsAfter(
            @Param("beforeType") int beforeType,
            @Param("beforeScore") double beforeScore,
            @Param("beforeCreateTime") Date beforeCreateTime,
            @Param("beforePostId") UUID beforePostId,
            @Param("limit") int limit,
            @Param("categoryId") UUID categoryId
    );

    List<DiscussPost> selectDiscussPostsByIds(@Param("postIds") List<UUID> postIds);

    List<DiscussPost> selectDiscussPostsByIdsAllowDeleted(@Param("postIds") List<UUID> postIds);

    List<DiscussPost> selectRecentVisiblePostsByAuthorIds(@Param("authorIds") List<UUID> authorIds, @Param("limit") int limit);

    List<DiscussPost> selectRecentVisiblePostsByAuthorIdsBefore(
            @Param("authorIds") List<UUID> authorIds,
            @Param("beforeCreateTime") Date beforeCreateTime,
            @Param("beforePostId") UUID beforePostId,
            @Param("limit") int limit
    );

    /**
     * 供内部重建索引等后台任务使用：按主键游标向后扫描帖子，避免 offset 分页在大表上的性能问题。
     */
    List<DiscussPost> selectDiscussPostsAfterId(@Param("afterId") UUID afterId, @Param("limit") int limit);

    int insertDiscussPost(DiscussPost discussPost);

    DiscussPost selectDiscussPostById(UUID id);

    int incrementActiveCommentCount(@Param("id") UUID id, @Param("delta") int delta);

    int updateScoreIfVersion(
            @Param("id") UUID id,
            @Param("score") double score,
            @Param("expectedVersion") long expectedVersion
    );

    int updatePostMetaIfVersion(
            @Param("id") UUID id,
            @Param("title") String title,
            @Param("categoryId") UUID categoryId,
            @Param("updateTime") java.util.Date updateTime,
            @Param("expectedVersion") long expectedVersion
    );

    int updateTypeIfVersion(
            @Param("id") UUID id,
            @Param("type") int type,
            @Param("updateTime") java.util.Date updateTime,
            @Param("expectedVersion") long expectedVersion
    );

    int updateStatusIfVersion(
            @Param("id") UUID id,
            @Param("status") int status,
            @Param("updateTime") java.util.Date updateTime,
            @Param("expectedVersion") long expectedVersion
    );

    int updateModerationDeleteMetaIfVersion(
            @Param("id") UUID id,
            @Param("status") int status,
            @Param("deletedBy") UUID deletedBy,
            @Param("deletedReason") String deletedReason,
            @Param("deletedTime") java.util.Date deletedTime,
            @Param("expectedVersion") long expectedVersion,
            @Param("expectedAuthorUserId") UUID expectedAuthorUserId
    );
}
