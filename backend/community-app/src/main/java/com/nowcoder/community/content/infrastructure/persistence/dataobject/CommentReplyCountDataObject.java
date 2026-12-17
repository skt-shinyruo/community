package com.nowcoder.community.content.infrastructure.persistence.dataobject;

import java.util.UUID;

public class CommentReplyCountDataObject {

    private UUID rootCommentId;
    private int replyCount;

    public UUID getRootCommentId() {
        return rootCommentId;
    }

    public void setRootCommentId(UUID rootCommentId) {
        this.rootCommentId = rootCommentId;
    }

    public int getReplyCount() {
        return replyCount;
    }

    public void setReplyCount(int replyCount) {
        this.replyCount = replyCount;
    }
}
