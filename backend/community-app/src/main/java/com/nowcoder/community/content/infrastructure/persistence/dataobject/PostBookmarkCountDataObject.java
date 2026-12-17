package com.nowcoder.community.content.infrastructure.persistence.dataobject;

import java.util.UUID;

public class PostBookmarkCountDataObject {

    private UUID postId;
    private long bookmarkCount;

    public UUID getPostId() {
        return postId;
    }

    public void setPostId(UUID postId) {
        this.postId = postId;
    }

    public long getBookmarkCount() {
        return bookmarkCount;
    }

    public void setBookmarkCount(long bookmarkCount) {
        this.bookmarkCount = bookmarkCount;
    }
}
