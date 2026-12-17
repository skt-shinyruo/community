package com.nowcoder.community.notice.infrastructure.persistence;

import com.nowcoder.community.notice.domain.model.NoticeRecord;
import com.nowcoder.community.notice.domain.model.NoticeTopicSummary;
import com.nowcoder.community.notice.domain.repository.NoticeRepository;
import com.nowcoder.community.notice.domain.service.NoticeDomainService;
import com.nowcoder.community.notice.infrastructure.persistence.dataobject.NoticeTopicSummaryDataObject;
import com.nowcoder.community.notice.infrastructure.persistence.mapper.NoticeMapper;
import org.springframework.stereotype.Repository;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Repository
public class MyBatisNoticeRepository implements NoticeRepository {

    private final NoticeMapper noticeMapper;

    public MyBatisNoticeRepository(NoticeMapper noticeMapper) {
        this.noticeMapper = noticeMapper;
    }

    @Override
    public int insert(NoticeRecord notice) {
        return noticeMapper.insertNotice(notice);
    }

    @Override
    public List<NoticeRecord> findByUserAndTopic(UUID userId, String topic, int offset, int limit) {
        return new ArrayList<>(noticeMapper.selectNotices(userId, topic, offset, limit));
    }

    @Override
    public int count(UUID userId, String topic) {
        return noticeMapper.selectNoticeCount(userId, topic);
    }

    @Override
    public int unreadCount(UUID userId, String topic) {
        return noticeMapper.selectNoticeUnreadCount(userId, topic);
    }

    @Override
    public List<NoticeTopicSummary> summarizeByUserAndTopics(UUID userId, List<String> topics) {
        if (topics == null || topics.isEmpty()) {
            return List.of();
        }
        Map<String, NoticeTopicSummaryDataObject> countsByTopic = new LinkedHashMap<>();
        for (NoticeTopicSummaryDataObject row : noticeMapper.selectTopicSummaryCounts(userId, topics)) {
            if (row != null && row.getTopic() != null) {
                countsByTopic.put(row.getTopic(), row);
            }
        }
        List<NoticeTopicSummary> summaries = new ArrayList<>(countsByTopic.size());
        for (String topic : topics) {
            NoticeTopicSummaryDataObject row = countsByTopic.get(topic);
            if (row == null || row.getNoticeCount() <= 0) {
                continue;
            }
            List<NoticeRecord> latest = noticeMapper.selectNotices(userId, topic, 0, 1);
            if (latest != null && !latest.isEmpty()) {
                summaries.add(row.toDomainSummary(latest.get(0)));
            }
        }
        return summaries;
    }

    @Override
    public int markUnreadAsRead(UUID userId, List<UUID> ids) {
        return noticeMapper.updateNoticesStatusForRecipient(
                ids, NoticeDomainService.STATUS_UNREAD, NoticeDomainService.STATUS_READ, userId);
    }

    @Override
    public int markTopicUnreadAsRead(UUID userId, String topic) {
        return noticeMapper.updateTopicNoticesStatusForRecipient(
                userId, topic, NoticeDomainService.STATUS_UNREAD, NoticeDomainService.STATUS_READ);
    }

    @Override
    public int revokeLikeNotice(UUID recipientUserId, String relationKey, int revokedStatus) {
        return noticeMapper.revokeLikeNotice(
                recipientUserId,
                com.nowcoder.community.notice.domain.model.NoticeTopic.LIKE,
                com.nowcoder.community.social.contracts.event.SocialEventTypes.LIKE_CREATED,
                relationKey,
                NoticeDomainService.STATUS_UNREAD,
                NoticeDomainService.STATUS_READ,
                revokedStatus
        );
    }
}
