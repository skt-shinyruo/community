package com.nowcoder.community.search.application;

import com.nowcoder.community.content.api.model.PostScanView;
import com.nowcoder.community.content.api.query.PostScanQueryApi;
import com.nowcoder.community.search.application.SearchApplicationService.DeleteIndexedPostCommand;
import com.nowcoder.community.search.application.SearchApplicationService.UpdateIndexedPostScoreCommand;
import com.nowcoder.community.search.application.SearchPostProjectionApplicationService.ProjectPostCommand;
import com.nowcoder.community.search.application.SearchPostProjectionApplicationService.UpdatePostScoreCommand;
import com.nowcoder.community.search.application.command.SyncPostProjectionCommand;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Instant;
import java.util.List;

import static com.nowcoder.community.support.TestUuids.uuid;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class SearchPostProjectionApplicationServiceTest {

    @Test
    void projectPostShouldRejectNullCommand() {
        PostScanQueryApi postScanQueryApi = mock(PostScanQueryApi.class);
        SearchApplicationService searchApplicationService = mock(SearchApplicationService.class);
        SearchPostProjectionApplicationService service =
                new SearchPostProjectionApplicationService(postScanQueryApi, searchApplicationService, new SearchPolicyProperties());

        assertThatThrownBy(() -> service.projectPost(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("command must not be null");
    }

    @Test
    void projectPostShouldIgnoreNullPostId() {
        PostScanQueryApi postScanQueryApi = mock(PostScanQueryApi.class);
        SearchApplicationService searchApplicationService = mock(SearchApplicationService.class);
        SearchPostProjectionApplicationService service =
                new SearchPostProjectionApplicationService(postScanQueryApi, searchApplicationService, new SearchPolicyProperties());

        service.projectPost(new ProjectPostCommand(null, "src", 1L));

        verifyNoInteractions(postScanQueryApi, searchApplicationService);
    }

    @Test
    void projectPostShouldRejectInvalidSourceMetadata() {
        PostScanQueryApi postScanQueryApi = mock(PostScanQueryApi.class);
        SearchApplicationService searchApplicationService = mock(SearchApplicationService.class);
        SearchPostProjectionApplicationService service =
                new SearchPostProjectionApplicationService(postScanQueryApi, searchApplicationService, new SearchPolicyProperties());

        assertThatThrownBy(() -> service.projectPost(new ProjectPostCommand(uuid(101), " ", 1L)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("source metadata");
        assertThatThrownBy(() -> service.projectPost(new ProjectPostCommand(uuid(101), "source", 0L)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("source metadata");
        verifyNoInteractions(postScanQueryApi, searchApplicationService);
    }

    @Test
    void projectPostShouldSkipWhenProjectionDisabled() {
        PostScanQueryApi postScanQueryApi = mock(PostScanQueryApi.class);
        SearchApplicationService searchApplicationService = mock(SearchApplicationService.class);
        SearchPolicyProperties policyProperties = new SearchPolicyProperties();
        policyProperties.setProjectionEnabled(false);
        SearchPostProjectionApplicationService service =
                new SearchPostProjectionApplicationService(postScanQueryApi, searchApplicationService, policyProperties);

        service.projectPost(new ProjectPostCommand(uuid(101), "src-disabled", 1L));

        verifyNoInteractions(postScanQueryApi, searchApplicationService);
    }

    @Test
    void updatePostScoreShouldUpdateOnlyScoreWithoutReadingPostProjection() {
        PostScanQueryApi postScanQueryApi = mock(PostScanQueryApi.class);
        SearchApplicationService searchApplicationService = mock(SearchApplicationService.class);
        SearchPostProjectionApplicationService service =
                new SearchPostProjectionApplicationService(postScanQueryApi, searchApplicationService, new SearchPolicyProperties());

        service.updatePostScore(new UpdatePostScoreCommand(uuid(101), "src-score", 7L, 3L, 17.5));

        verifyNoInteractions(postScanQueryApi);
        verify(searchApplicationService).updatePostScore(
                new UpdateIndexedPostScoreCommand(uuid(101), 7L, 3L, 17.5));
        verify(searchApplicationService, never()).syncPostProjection(org.mockito.ArgumentMatchers.any());
        verify(searchApplicationService, never()).deletePost(org.mockito.ArgumentMatchers.any());
    }

    @Test
    void updatePostScoreShouldSkipWhenProjectionDisabled() {
        PostScanQueryApi postScanQueryApi = mock(PostScanQueryApi.class);
        SearchApplicationService searchApplicationService = mock(SearchApplicationService.class);
        SearchPolicyProperties policyProperties = new SearchPolicyProperties();
        policyProperties.setProjectionEnabled(false);
        SearchPostProjectionApplicationService service =
                new SearchPostProjectionApplicationService(postScanQueryApi, searchApplicationService, policyProperties);

        service.updatePostScore(new UpdatePostScoreCommand(uuid(101), "src-score", 7L, 3L, 17.5));

        verifyNoInteractions(postScanQueryApi, searchApplicationService);
    }

    @Test
    void updatePostScoreShouldRejectInvalidMetadata() {
        PostScanQueryApi postScanQueryApi = mock(PostScanQueryApi.class);
        SearchApplicationService searchApplicationService = mock(SearchApplicationService.class);
        SearchPostProjectionApplicationService service =
                new SearchPostProjectionApplicationService(postScanQueryApi, searchApplicationService, new SearchPolicyProperties());

        assertThatThrownBy(() -> service.updatePostScore(
                new UpdatePostScoreCommand(uuid(101), " ", 7L, 3L, 17.5)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("source metadata");
        assertThatThrownBy(() -> service.updatePostScore(
                new UpdatePostScoreCommand(uuid(101), "src", 0L, 3L, 17.5)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("source metadata");
        assertThatThrownBy(() -> service.updatePostScore(
                new UpdatePostScoreCommand(uuid(101), "src", 7L, 0L, 17.5)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("score projection");
        verifyNoInteractions(postScanQueryApi, searchApplicationService);
    }

    @Test
    void projectPostShouldDeleteWhenProjectionNoLongerExists() {
        PostScanQueryApi postScanQueryApi = mock(PostScanQueryApi.class);
        SearchApplicationService searchApplicationService = mock(SearchApplicationService.class);
        SearchPostProjectionApplicationService service =
                new SearchPostProjectionApplicationService(postScanQueryApi, searchApplicationService, new SearchPolicyProperties());

        when(postScanQueryApi.getPostProjectionAllowDeleted(uuid(101))).thenReturn(null);

        service.projectPost(new ProjectPostCommand(uuid(101), "src-s3", 3L));

        verify(searchApplicationService).deletePost(new DeleteIndexedPostCommand(uuid(101), 3L));
        verify(searchApplicationService, never()).syncPostProjection(org.mockito.ArgumentMatchers.any());
    }

    @Test
    void projectPostShouldSyncCurrentProjectionWhenPostExists() {
        PostScanQueryApi postScanQueryApi = mock(PostScanQueryApi.class);
        SearchApplicationService searchApplicationService = mock(SearchApplicationService.class);
        SearchPostProjectionApplicationService service =
                new SearchPostProjectionApplicationService(postScanQueryApi, searchApplicationService, new SearchPolicyProperties());

        PostScanView.PostProjectionView doc = new PostScanView.PostProjectionView(
                uuid(101),
                uuid(7),
                uuid(3),
                List.of("java"),
                "title",
                "content",
                0,
                0,
                7L,
                3L,
                Instant.parse("2026-03-28T00:00:00Z"),
                1.5
        );
        when(postScanQueryApi.getPostProjectionAllowDeleted(uuid(101))).thenReturn(doc);

        service.projectPost(new ProjectPostCommand(uuid(101), "src-s1", 1L));

        ArgumentCaptor<SyncPostProjectionCommand> captor = ArgumentCaptor.forClass(SyncPostProjectionCommand.class);
        verify(searchApplicationService).syncPostProjection(captor.capture());
        verify(searchApplicationService, never()).deletePost(org.mockito.ArgumentMatchers.any());
        assertThat(captor.getValue().postId()).isEqualTo(uuid(101));
        assertThat(captor.getValue().userId()).isEqualTo(uuid(7));
        assertThat(captor.getValue().categoryId()).isEqualTo(uuid(3));
        assertThat(captor.getValue().tags()).containsExactly("java");
        assertThat(captor.getValue().title()).isEqualTo("title");
        assertThat(captor.getValue().content()).isEqualTo("content");
        assertThat(captor.getValue().status()).isEqualTo(0);
        assertThat(captor.getValue().aggregateVersion()).isEqualTo(7L);
    }

    @Test
    void repeatedPostUpdatesShouldSyncLatestContentProjection() {
        PostScanQueryApi postScanQueryApi = mock(PostScanQueryApi.class);
        SearchApplicationService searchApplicationService = mock(SearchApplicationService.class);
        SearchPostProjectionApplicationService service =
                new SearchPostProjectionApplicationService(postScanQueryApi, searchApplicationService, new SearchPolicyProperties());

        when(postScanQueryApi.getPostProjectionAllowDeleted(uuid(201)))
                .thenReturn(postProjection(uuid(201), "old title", "old content", 1L, 1.0))
                .thenReturn(postProjection(uuid(201), "latest title", "latest content", 2L, 2.0));

        service.projectPost(new ProjectPostCommand(uuid(201), "evt-update-1", 1L));
        service.projectPost(new ProjectPostCommand(uuid(201), "evt-update-2", 2L));

        ArgumentCaptor<SyncPostProjectionCommand> captor = ArgumentCaptor.forClass(SyncPostProjectionCommand.class);
        verify(searchApplicationService, times(2)).syncPostProjection(captor.capture());
        verify(searchApplicationService, never()).deletePost(org.mockito.ArgumentMatchers.any());
        assertThat(captor.getAllValues())
                .extracting(SyncPostProjectionCommand::title)
                .containsExactly("old title", "latest title");
        assertThat(captor.getAllValues().get(1).content()).isEqualTo("latest content");
        assertThat(captor.getAllValues().get(1).score()).isEqualTo(2.0);
        assertThat(captor.getAllValues())
                .extracting(SyncPostProjectionCommand::aggregateVersion)
                .containsExactly(1L, 2L);
    }

    @Test
    void repeatedPostDeletesShouldLeaveIndexDeletedWhenProjectionIsMissing() {
        PostScanQueryApi postScanQueryApi = mock(PostScanQueryApi.class);
        SearchApplicationService searchApplicationService = mock(SearchApplicationService.class);
        SearchPostProjectionApplicationService service =
                new SearchPostProjectionApplicationService(postScanQueryApi, searchApplicationService, new SearchPolicyProperties());

        when(postScanQueryApi.getPostProjectionAllowDeleted(uuid(202))).thenReturn(null);

        service.projectPost(new ProjectPostCommand(uuid(202), "evt-delete-1", 1L));
        service.projectPost(new ProjectPostCommand(uuid(202), "evt-delete-2", 2L));

        ArgumentCaptor<DeleteIndexedPostCommand> captor = ArgumentCaptor.forClass(DeleteIndexedPostCommand.class);
        verify(searchApplicationService, times(2)).deletePost(captor.capture());
        verify(searchApplicationService, never()).syncPostProjection(org.mockito.ArgumentMatchers.any());
        assertThat(captor.getAllValues())
                .extracting(DeleteIndexedPostCommand::postId)
                .containsExactly(uuid(202), uuid(202));
        assertThat(captor.getAllValues())
                .extracting(DeleteIndexedPostCommand::aggregateVersion)
                .containsExactly(1L, 2L);
    }

    @Test
    void updateThenDeleteShouldEndDeletedWhenContentProjectionDisappears() {
        PostScanQueryApi postScanQueryApi = mock(PostScanQueryApi.class);
        SearchApplicationService searchApplicationService = mock(SearchApplicationService.class);
        SearchPostProjectionApplicationService service =
                new SearchPostProjectionApplicationService(postScanQueryApi, searchApplicationService, new SearchPolicyProperties());

        when(postScanQueryApi.getPostProjectionAllowDeleted(uuid(203)))
                .thenReturn(postProjection(uuid(203), "visible title", "visible content", 1L, 1.0))
                .thenReturn(null)
                .thenReturn(null);

        service.projectPost(new ProjectPostCommand(uuid(203), "evt-update", 1L));
        service.projectPost(new ProjectPostCommand(uuid(203), "evt-delete-1", 2L));
        service.projectPost(new ProjectPostCommand(uuid(203), "evt-delete-2", 3L));

        ArgumentCaptor<SyncPostProjectionCommand> syncCaptor = ArgumentCaptor.forClass(SyncPostProjectionCommand.class);
        ArgumentCaptor<DeleteIndexedPostCommand> deleteCaptor = ArgumentCaptor.forClass(DeleteIndexedPostCommand.class);
        verify(searchApplicationService).syncPostProjection(syncCaptor.capture());
        verify(searchApplicationService, times(2)).deletePost(deleteCaptor.capture());
        assertThat(syncCaptor.getValue().postId()).isEqualTo(uuid(203));
        assertThat(deleteCaptor.getAllValues())
                .extracting(DeleteIndexedPostCommand::postId)
                .containsExactly(uuid(203), uuid(203));
        assertThat(deleteCaptor.getAllValues())
                .extracting(DeleteIndexedPostCommand::aggregateVersion)
                .containsExactly(2L, 3L);
    }

    @Test
    void deleteThenUpdateShouldEndSyncedWhenContentProjectionExistsAgain() {
        PostScanQueryApi postScanQueryApi = mock(PostScanQueryApi.class);
        SearchApplicationService searchApplicationService = mock(SearchApplicationService.class);
        SearchPostProjectionApplicationService service =
                new SearchPostProjectionApplicationService(postScanQueryApi, searchApplicationService, new SearchPolicyProperties());

        when(postScanQueryApi.getPostProjectionAllowDeleted(uuid(204)))
                .thenReturn(null)
                .thenReturn(postProjection(uuid(204), "restored title", "restored content", 2L, 3.0))
                .thenReturn(postProjection(uuid(204), "restored title", "restored content", 3L, 3.0));

        service.projectPost(new ProjectPostCommand(uuid(204), "evt-delete", 1L));
        service.projectPost(new ProjectPostCommand(uuid(204), "evt-update-1", 2L));
        service.projectPost(new ProjectPostCommand(uuid(204), "evt-update-2", 3L));

        ArgumentCaptor<SyncPostProjectionCommand> syncCaptor = ArgumentCaptor.forClass(SyncPostProjectionCommand.class);
        verify(searchApplicationService).deletePost(new DeleteIndexedPostCommand(uuid(204), 1L));
        verify(searchApplicationService, times(2)).syncPostProjection(syncCaptor.capture());
        assertThat(syncCaptor.getAllValues())
                .extracting(SyncPostProjectionCommand::title)
                .containsExactly("restored title", "restored title");
        assertThat(syncCaptor.getAllValues().get(1).postId()).isEqualTo(uuid(204));
        assertThat(syncCaptor.getAllValues())
                .extracting(SyncPostProjectionCommand::aggregateVersion)
                .containsExactly(2L, 3L);
    }

    @Test
    void replayedOldEventShouldNotReviveDeletedPost() {
        PostScanQueryApi postScanQueryApi = mock(PostScanQueryApi.class);
        SearchApplicationService searchApplicationService = mock(SearchApplicationService.class);
        SearchPostProjectionApplicationService service =
                new SearchPostProjectionApplicationService(postScanQueryApi, searchApplicationService, new SearchPolicyProperties());
        java.util.UUID postId = uuid(205);

        when(postScanQueryApi.getPostProjectionAllowDeleted(postId))
                .thenReturn(postProjection(postId, "visible title", "visible content", 2L, 3.0))
                .thenReturn(null);

        service.projectPost(new ProjectPostCommand(postId, "evt-current-create", 2L));
        service.projectPost(new ProjectPostCommand(postId, "evt-old-create-replayed", 1L));

        verify(searchApplicationService).syncPostProjection(org.mockito.ArgumentMatchers.any());
        verify(searchApplicationService).deletePost(new DeleteIndexedPostCommand(postId, 1L));
    }

    private static PostScanView.PostProjectionView postProjection(
            java.util.UUID postId,
            String title,
            String content,
            long aggregateVersion,
            double score
    ) {
        return new PostScanView.PostProjectionView(
                postId,
                uuid(7),
                uuid(3),
                List.of("java"),
                title,
                content,
                0,
                0,
                aggregateVersion,
                3L,
                Instant.parse("2026-03-28T00:00:00Z"),
                score
        );
    }
}
