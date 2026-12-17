package com.nowcoder.community.content.infrastructure.persistence;

import com.nowcoder.community.common.exception.BusinessException;
import com.nowcoder.community.content.domain.repository.PostContentRepository;
import com.nowcoder.community.content.domain.model.Comment;
import com.nowcoder.community.content.infrastructure.persistence.dataobject.CommentDataObject;
import com.nowcoder.community.content.infrastructure.persistence.mapper.CommentMapper;
import org.junit.jupiter.api.Test;

import java.util.Date;
import java.util.List;
import java.util.UUID;

import static com.nowcoder.community.common.exception.CommonErrorCode.INVALID_ARGUMENT;
import static com.nowcoder.community.content.support.CommentTestBuilder.aComment;
import static com.nowcoder.community.support.TestUuids.uuid;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class CommentServiceTest {

    @Test
    void listRecentCommentsByUserShouldDelegateWithSafePagination() {
        CommentMapper commentMapper = mock(CommentMapper.class);
        PostContentRepository postContentPort = mock(PostContentRepository.class);
        MyBatisCommentContentRepository service = new MyBatisCommentContentRepository(commentMapper, postContentPort);
        UUID userId = uuid(7);
        CommentDataObject row = aComment().id(uuid(11)).userId(userId).buildDataObject();
        when(commentMapper.selectRecentCommentsByUser(userId, 5, 5)).thenReturn(List.of(row));

        List<Comment> rows = service.listRecentCommentsByUser(userId, 1, 5);

        assertThat(rows).extracting(Comment::getId).containsExactly(uuid(11));
        verify(commentMapper).selectRecentCommentsByUser(userId, 5, 5);
    }

    @Test
    void listRootCommentsAfterShouldPassBoundaryOrderAndClampFetchLimit() {
        CommentMapper commentMapper = mock(CommentMapper.class);
        PostContentRepository postContentPort = mock(PostContentRepository.class);
        MyBatisCommentContentRepository service = new MyBatisCommentContentRepository(commentMapper, postContentPort);
        UUID postId = uuid(301);
        Date boundaryTime = new Date(1_234L);
        UUID boundaryId = uuid(302);
        CommentDataObject row = aComment().id(uuid(303)).postId(postId).buildDataObject();
        when(commentMapper.selectRootCommentsAfter(postId, boundaryTime, boundaryId, 1, 200))
                .thenReturn(List.of(row));

        List<Comment> rows = service.listRootCommentsAfter(postId, boundaryTime, boundaryId, 1, 999);

        assertThat(rows).extracting(Comment::getId).containsExactly(uuid(303));
        verifyNoInteractions(postContentPort);
        verify(commentMapper).selectRootCommentsAfter(postId, boundaryTime, boundaryId, 1, 200);
    }

    @Test
    void listRootCommentsAfterShouldClampUnknownOrderToLatest() {
        CommentMapper commentMapper = mock(CommentMapper.class);
        PostContentRepository postContentPort = mock(PostContentRepository.class);
        MyBatisCommentContentRepository service = new MyBatisCommentContentRepository(commentMapper, postContentPort);
        UUID postId = uuid(304);
        when(commentMapper.selectRootCommentsAfter(postId, null, null, 0, 200)).thenReturn(List.of());

        service.listRootCommentsAfter(postId, null, null, 99, 999);

        verify(commentMapper).selectRootCommentsAfter(postId, null, null, 0, 200);
    }

    @Test
    void listRepliesAfterShouldAllowEmptyBoundaryAndClampFetchLimit() {
        CommentMapper commentMapper = mock(CommentMapper.class);
        PostContentRepository postContentPort = mock(PostContentRepository.class);
        MyBatisCommentContentRepository service = new MyBatisCommentContentRepository(commentMapper, postContentPort);
        UUID rootCommentId = uuid(401);
        CommentDataObject row = aComment()
                .id(uuid(402))
                .rootCommentId(rootCommentId)
                .parentCommentId(rootCommentId)
                .buildDataObject();
        when(commentMapper.selectRepliesAfter(rootCommentId, null, null, 1)).thenReturn(List.of(row));

        List<Comment> rows = service.listRepliesAfter(rootCommentId, null, null, 0);

        assertThat(rows).extracting(Comment::getId).containsExactly(uuid(402));
        verify(commentMapper).selectRepliesAfter(rootCommentId, null, null, 1);
    }

    @Test
    void keysetBoundaryTimeAndIdShouldBeBothPresentOrBothAbsent() {
        CommentMapper commentMapper = mock(CommentMapper.class);
        PostContentRepository postContentPort = mock(PostContentRepository.class);
        MyBatisCommentContentRepository service = new MyBatisCommentContentRepository(commentMapper, postContentPort);
        UUID postId = uuid(501);
        UUID rootCommentId = uuid(502);
        UUID boundaryId = uuid(503);
        Date boundaryTime = new Date(5_000L);

        assertInvalidBoundary(() -> service.listRootCommentsAfter(postId, boundaryTime, null, 0, 10));
        assertInvalidBoundary(() -> service.listRootCommentsAfter(postId, null, boundaryId, 0, 10));
        assertInvalidBoundary(() -> service.listRootCommentsAfter(postId, boundaryTime, null, 1, 10));
        assertInvalidBoundary(() -> service.listRepliesAfter(rootCommentId, boundaryTime, null, 10));
        assertInvalidBoundary(() -> service.listRepliesAfter(rootCommentId, null, boundaryId, 10));

        verifyNoInteractions(commentMapper);
    }

    private void assertInvalidBoundary(Runnable invocation) {
        assertThatThrownBy(invocation::run)
                .isInstanceOfSatisfying(BusinessException.class,
                        error -> assertThat(error.getErrorCode()).isEqualTo(INVALID_ARGUMENT));
    }
}
