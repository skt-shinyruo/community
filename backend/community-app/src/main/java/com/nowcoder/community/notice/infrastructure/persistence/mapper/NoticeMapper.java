package com.nowcoder.community.notice.infrastructure.persistence.mapper;

import com.nowcoder.community.notice.domain.model.NoticeRecord;
import com.nowcoder.community.notice.infrastructure.persistence.dataobject.NoticeTopicSummaryDataObject;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

@Mapper
@Repository
public interface NoticeMapper {

    int insertNotice(NoticeRecord notice);

    List<NoticeRecord> selectNotices(@Param("userId") UUID userId, @Param("topic") String topic, @Param("offset") int offset, @Param("limit") int limit);

    int selectNoticeCount(@Param("userId") UUID userId, @Param("topic") String topic);

    int selectNoticeUnreadCount(@Param("userId") UUID userId, @Param("topic") String topic);

    List<NoticeTopicSummaryDataObject> selectTopicSummaryCounts(
            @Param("userId") UUID userId,
            @Param("topics") List<String> topics
    );

    int updateNoticesStatusForRecipient(
            @Param("ids") List<UUID> ids,
            @Param("unreadStatus") int unreadStatus,
            @Param("readStatus") int readStatus,
            @Param("userId") UUID userId
    );

    int updateTopicNoticesStatusForRecipient(
            @Param("userId") UUID userId,
            @Param("topic") String topic,
            @Param("unreadStatus") int unreadStatus,
            @Param("readStatus") int readStatus
    );

    int revokeLikeNotice(
            @Param("recipientUserId") UUID recipientUserId,
            @Param("topic") String topic,
            @Param("sourceEventType") String sourceEventType,
            @Param("sourceRelationKey") String sourceRelationKey,
            @Param("activeStatus") int activeStatus,
            @Param("readStatus") int readStatus,
            @Param("revokedStatus") int revokedStatus
    );
}
