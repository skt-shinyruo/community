package com.nowcoder.community.search.infrastructure.event;

import com.nowcoder.community.common.json.JacksonJsonCodec;
import com.nowcoder.community.content.contracts.event.CommentPayload;
import com.nowcoder.community.content.contracts.event.ContentContractEvent;
import com.nowcoder.community.content.contracts.event.ContentContractEventCodec;
import com.nowcoder.community.content.contracts.event.ContentEventTypes;
import com.nowcoder.community.content.contracts.event.PostPayload;
import com.nowcoder.community.content.contracts.event.PostScorePayload;
import com.nowcoder.community.content.infrastructure.event.JacksonContentContractEventCodec;
import com.nowcoder.community.search.application.SearchPostProjectionApplicationService;
import com.nowcoder.community.search.application.SearchPostProjectionApplicationService.ProjectPostCommand;
import com.nowcoder.community.search.application.SearchPostProjectionApplicationService.UpdatePostScoreCommand;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Instant;
import java.util.Map;

import static com.nowcoder.community.support.TestUuids.uuid;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

class SearchPostProjectionKafkaListenerTest {

    private final JacksonJsonCodec jsonCodec = new JacksonJsonCodec(JacksonJsonCodec.standardMapper());
    private final ContentContractEventCodec contractEventCodec = new JacksonContentContractEventCodec(jsonCodec);

    @Test
    void postUpdatedShouldDelegateToSearchProjectionApplication() {
        SearchPostProjectionApplicationService applicationService = mock(SearchPostProjectionApplicationService.class);
        SearchPostProjectionKafkaListener listener = new SearchPostProjectionKafkaListener(contractEventCodec, applicationService);
        PostPayload payload = new PostPayload(
                uuid(100), null, null, null, null, null, 0, 0, null, null, null, 0L, 0L);

        listener.onContentEvent(contentEvent("evt-post-updated", ContentEventTypes.POST_UPDATED, 42L, payload));

        ArgumentCaptor<ProjectPostCommand> captor = ArgumentCaptor.forClass(ProjectPostCommand.class);
        verify(applicationService).projectPost(captor.capture());
        assertThat(captor.getValue()).isEqualTo(new ProjectPostCommand(
                uuid(100),
                "evt-post-updated",
                42L
        ));
    }

    @Test
    void mapLikePostPayloadShouldConvertBeforeDelegation() {
        SearchPostProjectionApplicationService applicationService = mock(SearchPostProjectionApplicationService.class);
        SearchPostProjectionKafkaListener listener = new SearchPostProjectionKafkaListener(contractEventCodec, applicationService);

        listener.onContentEvent(contentEvent(
                "evt-post-map",
                ContentEventTypes.POST_UPDATED,
                43L,
                Map.of("postId", uuid(101).toString())
        ));

        ArgumentCaptor<ProjectPostCommand> captor = ArgumentCaptor.forClass(ProjectPostCommand.class);
        verify(applicationService).projectPost(captor.capture());
        assertThat(captor.getValue()).isEqualTo(new ProjectPostCommand(
                uuid(101),
                "evt-post-map",
                43L
        ));
    }

    @Test
    void postPublishedShouldDelegateToFullProjection() {
        SearchPostProjectionApplicationService applicationService = mock(SearchPostProjectionApplicationService.class);
        SearchPostProjectionKafkaListener listener = new SearchPostProjectionKafkaListener(contractEventCodec, applicationService);
        PostPayload payload = new PostPayload(
                uuid(100), null, null, null, null, null, 0, 0, null, null, null, 0L, 0L);

        listener.onContentEvent(contentEvent("evt-post-published", ContentEventTypes.POST_PUBLISHED, 7L, payload));

        verify(applicationService).projectPost(new ProjectPostCommand(uuid(100), "evt-post-published", 7L));
        verify(applicationService, org.mockito.Mockito.never()).updatePostScore(org.mockito.ArgumentMatchers.any());
    }

    @Test
    void postScoreUpdatedShouldUpdateOnlyScoreWithoutReloadingPost() {
        SearchPostProjectionApplicationService applicationService = mock(SearchPostProjectionApplicationService.class);
        SearchPostProjectionKafkaListener listener = new SearchPostProjectionKafkaListener(contractEventCodec, applicationService);

        listener.onContentEvent(contentEvent(
                "evt-score-9",
                ContentEventTypes.POST_SCORE_UPDATED,
                9L,
                new PostScorePayload(uuid(102), 42L, 9L, 17.5)
        ));

        verify(applicationService).updatePostScore(
                new UpdatePostScoreCommand(uuid(102), "evt-score-9", 42L, 9L, 17.5));
        verify(applicationService, org.mockito.Mockito.never()).projectPost(org.mockito.ArgumentMatchers.any());
    }

    @Test
    void postScoreUpdatedShouldRejectEnvelopeAndPayloadScoreVersionMismatch() {
        SearchPostProjectionApplicationService applicationService = mock(SearchPostProjectionApplicationService.class);
        SearchPostProjectionKafkaListener listener = new SearchPostProjectionKafkaListener(contractEventCodec, applicationService);

        assertThatThrownBy(() -> listener.onContentEvent(contentEvent(
                "evt-score-mismatch",
                ContentEventTypes.POST_SCORE_UPDATED,
                10L,
                new PostScorePayload(uuid(102), 42L, 9L, 17.5)
        )))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(ContentEventTypes.POST_SCORE_UPDATED);

        verifyNoInteractions(applicationService);
    }

    @Test
    void commentCreatedShouldBeIgnored() {
        SearchPostProjectionApplicationService applicationService = mock(SearchPostProjectionApplicationService.class);
        SearchPostProjectionKafkaListener listener = new SearchPostProjectionKafkaListener(contractEventCodec, applicationService);

        listener.onContentEvent(new ContentContractEvent(
                "evt-comment-created", null, null, ContentEventTypes.COMMENT_CREATED,
                java.time.Instant.EPOCH, 1L,
                jsonCodec.valueToTree(new CommentPayload(null, null, null, 0, null, null, null, null, 0L))));

        verifyNoInteractions(applicationService);
    }

    @Test
    void recognizedEventWithMissingPostIdShouldFailDelivery() {
        SearchPostProjectionApplicationService applicationService = mock(SearchPostProjectionApplicationService.class);
        SearchPostProjectionKafkaListener listener = new SearchPostProjectionKafkaListener(contractEventCodec, applicationService);

        assertThatThrownBy(() -> listener.onContentEvent(new ContentContractEvent(
                "evt-post-missing", null, null, ContentEventTypes.POST_UPDATED,
                Instant.EPOCH, 1L,
                jsonCodec.valueToTree(new PostPayload(
                        null, null, null, null, null, null, 0, 0, null, null, null, 0L, 0L)))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(ContentEventTypes.POST_UPDATED)
                .hasMessageContaining("evt-post-missing");

        verifyNoInteractions(applicationService);
    }

    @Test
    void recognizedEventWithInvalidSourceMetadataShouldFailDelivery() {
        SearchPostProjectionApplicationService applicationService = mock(SearchPostProjectionApplicationService.class);
        SearchPostProjectionKafkaListener listener = new SearchPostProjectionKafkaListener(contractEventCodec, applicationService);
        PostPayload payload = new PostPayload(
                uuid(100), null, null, null, null, null, 0, 0, null, null, null, 0L, 0L);

        assertThatThrownBy(() -> listener.onContentEvent(new ContentContractEvent(
                " ", null, null, ContentEventTypes.POST_DELETED, null, 0L, jsonCodec.valueToTree(payload))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(ContentEventTypes.POST_DELETED);

        verifyNoInteractions(applicationService);
    }

    private ContentContractEvent contentEvent(String eventId, String type, long version, Object payload) {
        return new ContentContractEvent(
                eventId,
                null,
                null,
                type,
                Instant.parse("2026-07-06T00:00:00Z"),
                version,
                jsonCodec.valueToTree(payload)
        );
    }
}
