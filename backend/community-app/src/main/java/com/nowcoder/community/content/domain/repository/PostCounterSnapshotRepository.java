package com.nowcoder.community.content.domain.repository;

import com.nowcoder.community.content.domain.model.PostCounterSnapshot;

import java.util.List;
import java.util.UUID;

public interface PostCounterSnapshotRepository {

    PostCounterSnapshot findByPostId(UUID postId);

    void upsert(
            UUID postId,
            long viewCount,
            long likeCount,
            long commentCount,
            long bookmarkCount,
            double score,
            long revision
    );

    default void upsertBatch(List<PostCounterSnapshot> snapshots) {
        if (snapshots == null) {
            return;
        }
        for (PostCounterSnapshot snapshot : snapshots) {
            if (snapshot == null || snapshot.postId() == null || snapshot.revision() <= 0L) {
                continue;
            }
            upsert(
                    snapshot.postId(),
                    snapshot.viewCount(),
                    snapshot.likeCount(),
                    snapshot.commentCount(),
                    snapshot.bookmarkCount(),
                    snapshot.score(),
                    snapshot.revision()
            );
        }
    }
}
