package com.nowcoder.community.content.infrastructure.persistence;

import com.nowcoder.community.content.application.ContentFeedPolicyProperties;
import com.nowcoder.community.content.domain.model.PostCounterSnapshot;
import com.nowcoder.community.content.domain.repository.PostCounterSnapshotRepository;
import com.nowcoder.community.content.infrastructure.persistence.dataobject.PostCounterSnapshotDataObject;
import com.nowcoder.community.content.infrastructure.persistence.mapper.PostCounterSnapshotMapper;
import org.springframework.stereotype.Repository;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Repository
public class MyBatisPostCounterSnapshotRepository implements PostCounterSnapshotRepository {

    private final PostCounterSnapshotMapper postCounterSnapshotMapper;
    private final ContentFeedPolicyProperties policyProperties;

    public MyBatisPostCounterSnapshotRepository(
            PostCounterSnapshotMapper postCounterSnapshotMapper,
            ContentFeedPolicyProperties policyProperties
    ) {
        this.postCounterSnapshotMapper = postCounterSnapshotMapper;
        this.policyProperties = policyProperties;
    }

    @Override
    public PostCounterSnapshot findByPostId(UUID postId) {
        if (postId == null) {
            return null;
        }
        return postCounterSnapshotMapper.selectByPostId(postId);
    }

    @Override
    public void upsertBatch(List<PostCounterSnapshot> snapshots) {
        if (snapshots == null || snapshots.isEmpty()) {
            return;
        }
        List<PostCounterSnapshotDataObject> rows = new ArrayList<>(snapshots.size());
        for (PostCounterSnapshot snapshot : snapshots) {
            if (snapshot == null || snapshot.postId() == null || snapshot.revision() <= 0L) {
                continue;
            }
            PostCounterSnapshotDataObject row = new PostCounterSnapshotDataObject();
            row.setPostId(snapshot.postId());
            row.setViewCount(Math.max(0L, snapshot.viewCount()));
            row.setLikeCount(Math.max(0L, snapshot.likeCount()));
            row.setCommentCount(Math.max(0L, snapshot.commentCount()));
            row.setBookmarkCount(Math.max(0L, snapshot.bookmarkCount()));
            row.setScore(snapshot.score());
            row.setRevision(snapshot.revision());
            rows.add(row);
        }
        if (rows.isEmpty()) {
            return;
        }
        postCounterSnapshotMapper.upsertCounterSnapshots(rows);
        postCounterSnapshotMapper.upsertScoreSnapshots(rows, policyProperties.getHotRankVersion());
    }

    @Override
    public void upsert(
            UUID postId,
            long viewCount,
            long likeCount,
            long commentCount,
            long bookmarkCount,
            double score,
            long revision
    ) {
        if (postId == null || revision <= 0L) {
            return;
        }
        postCounterSnapshotMapper.upsertCounterSnapshot(
                postId,
                Math.max(0L, viewCount),
                Math.max(0L, likeCount),
                Math.max(0L, commentCount),
                Math.max(0L, bookmarkCount),
                revision
        );
        postCounterSnapshotMapper.upsertScoreSnapshot(
                postId,
                score,
                policyProperties.getHotRankVersion(),
                revision
        );
    }
}
