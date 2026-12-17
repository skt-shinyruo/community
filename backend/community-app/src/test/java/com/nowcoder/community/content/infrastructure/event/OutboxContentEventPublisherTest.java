package com.nowcoder.community.content.infrastructure.event;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nowcoder.community.common.json.JacksonJsonCodec;
import com.nowcoder.community.common.json.JsonCodecException;
import com.nowcoder.community.common.outbox.JdbcOutboxEventStore;
import com.nowcoder.community.content.application.ContentEventDispatchApplicationService;
import com.nowcoder.community.content.application.ContentEventPublisher;
import com.nowcoder.community.content.application.ContentIntegrationEventDispatcher;
import com.nowcoder.community.content.application.ModerationNoticePublisher;
import com.nowcoder.community.content.application.ContentEventDispatchApplicationService.DispatchContentEventCommand;
import com.nowcoder.community.content.contracts.event.ContentContractEvent;
import com.nowcoder.community.content.contracts.event.ContentContractEventCodec;
import com.nowcoder.community.content.contracts.event.CommentPayload;
import com.nowcoder.community.content.contracts.event.ContentEventTypes;
import com.nowcoder.community.content.contracts.event.ContentTypedEvent;
import com.nowcoder.community.content.contracts.event.ModerationPayload;
import com.nowcoder.community.content.contracts.event.PostPayload;
import com.nowcoder.community.content.contracts.event.PostScorePayload;
import com.nowcoder.community.content.domain.model.ModerationActionRecord;
import com.nowcoder.community.content.domain.model.ModerationTarget;
import com.nowcoder.community.content.domain.model.ReportSnapshot;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Instant;
import java.util.Date;
import java.util.UUID;
import java.util.List;

import static com.nowcoder.community.support.TestUuids.uuid;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

class OutboxContentEventPublisherTest {

    private static final String TOPIC = "custom.eventbus.content";

    @Test
    void publisherShouldImplementCanonicalOwnerPort() {
        assertThat(OutboxContentEventPublisher.class.getInterfaces())
                .containsExactlyInAnyOrder(ContentEventPublisher.class, ModerationNoticePublisher.class);
    }

    @Test
    void moderationNoticeShouldMapDomainInputsIntoTheExistingContentEventEnvelope() throws Exception {
        JacksonJsonCodec jsonCodec = new JacksonJsonCodec(JacksonJsonCodec.standardMapper());
        JdbcOutboxEventStore store = mock(JdbcOutboxEventStore.class);
        OutboxContentEventPublisher publisher = publisher(
                new JacksonContentContractEventCodec(jsonCodec), store, TOPIC
        );
        UUID reportId = uuid(711);
        UUID actorId = uuid(712);
        UUID targetId = uuid(713);
        UUID recipientId = uuid(714);
        Instant createdAt = Instant.parse("2026-07-09T12:00:00Z");

        Instant beforePublish = Instant.now();
        publisher.publish(
                new ReportSnapshot(reportId, uuid(715), 2, targetId, "reason", "detail", 1, Date.from(createdAt)),
                new ModerationActionRecord(
                        uuid(716), reportId, actorId, "HIDE", "policy", 3600, Date.from(createdAt)
                ),
                new ModerationTarget(2, targetId, recipientId),
                "comment",
                recipientId
        );
        Instant afterPublish = Instant.now();

        ArgumentCaptor<String> eventIdCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> payloadCaptor = ArgumentCaptor.forClass(String.class);
        verify(store).enqueue(eventIdCaptor.capture(), eq(TOPIC), eq(recipientId.toString()), payloadCaptor.capture());
        assertThat(eventIdCaptor.getValue()).startsWith("ce:moderation:");
        ContentContractEvent event = jsonCodec.fromJson(payloadCaptor.getValue(), ContentContractEvent.class);
        ModerationPayload payload = ((ContentTypedEvent.ModerationActionApplied)
                new JacksonContentContractEventCodec(jsonCodec).decode(event)).payload();
        assertThat(event.aggregateId()).isEqualTo(recipientId);
        assertThat(event.aggregateType()).isEqualTo("user");
        assertThat(event.type()).isEqualTo(ContentEventTypes.MODERATION_ACTION_APPLIED);
        assertThat(payload.reportId()).isEqualTo(reportId);
        assertThat(payload.kind()).isEqualTo("comment");
        assertThat(payload.toUserId()).isEqualTo(recipientId);
        assertThat(payload.actorUserId()).isEqualTo(actorId);
        assertThat(payload.targetType()).isEqualTo(2);
        assertThat(payload.targetId()).isEqualTo(targetId);
        assertThat(payload.action()).isEqualTo("HIDE");
        assertThat(payload.reason()).isEqualTo("policy");
        assertThat(payload.durationSeconds()).isEqualTo(3600);
        assertThat(payload.createTime()).isBetween(beforePublish, afterPublish);
    }

    @Test
    void postPublishedShouldWriteContentContractEnvelopeToOutbox() throws Exception {
        ObjectMapper objectMapper = JacksonJsonCodec.standardMapper();
        JdbcOutboxEventStore store = mock(JdbcOutboxEventStore.class);
        UUID postId = uuid(101);
        OutboxContentEventPublisher publisher = publisher(
                new JacksonContentContractEventCodec(new JacksonJsonCodec(JacksonJsonCodec.standardMapper())),
                store,
                TOPIC
        );

        PostPayload payload = new PostPayload(
                postId, null, null, null, null, null, 0, 0,
                Instant.EPOCH, null, null, 0L, 1L);

        publisher.publishPostPublished(payload);

        ArgumentCaptor<String> payloadCaptor = ArgumentCaptor.forClass(String.class);
        verify(store).enqueue(
                eq("content:PostPublished:" + postId),
                eq(TOPIC),
                eq(postId.toString()),
                payloadCaptor.capture()
        );
        JsonNode json = objectMapper.readTree(payloadCaptor.getValue());
        assertThat(json.path("eventId").asText()).isEqualTo("content:PostPublished:" + postId);
        assertThat(json.path("type").asText()).isEqualTo(ContentEventTypes.POST_PUBLISHED);
        assertThat(json.path("version").asLong()).isEqualTo(1L);
        assertThat(json.path("payload").path("postId").asText()).isEqualTo(postId.toString());
        assertThat(json.path("payload").path("aggregateVersion").asLong()).isEqualTo(1L);
    }

    @Test
    void publishPostPublishedShouldSerializeBackboneMetadata() {
        JacksonJsonCodec jsonCodec = new JacksonJsonCodec(JacksonJsonCodec.standardMapper());
        JdbcOutboxEventStore store = mock(JdbcOutboxEventStore.class);
        OutboxContentEventPublisher publisher = publisher(
                new JacksonContentContractEventCodec(jsonCodec), store, "eventbus.content");
        UUID postId = UUID.randomUUID();
        PostPayload payload = new PostPayload(
                postId, null, null, null, null, null, 0, 0,
                Instant.parse("2026-07-06T08:00:00Z"), null, null, 0L, 7L);

        publisher.publishPostPublished(payload);

        ArgumentCaptor<String> payloadCaptor = ArgumentCaptor.forClass(String.class);
        verify(store).enqueue(eq("content:PostPublished:" + postId), eq("eventbus.content"), eq(postId.toString()), payloadCaptor.capture());
        ContentContractEvent event = jsonCodec.fromJson(payloadCaptor.getValue(), ContentContractEvent.class);
        assertThat(event.aggregateId()).isEqualTo(postId);
        assertThat(event.aggregateType()).isEqualTo("post");
        assertThat(event.occurredAt()).isEqualTo(Instant.parse("2026-07-06T08:00:00Z"));
        assertThat(event.version()).isEqualTo(7L);
    }

    @Test
    void postDeletedShouldUseDeletionTimeAndAggregateVersion() {
        JacksonJsonCodec jsonCodec = new JacksonJsonCodec(JacksonJsonCodec.standardMapper());
        JdbcOutboxEventStore store = mock(JdbcOutboxEventStore.class);
        OutboxContentEventPublisher publisher = publisher(
                new JacksonContentContractEventCodec(jsonCodec),
                store,
                TOPIC
        );
        UUID postId = uuid(613);
        Instant deletedAt = Instant.parse("2026-07-20T12:34:56Z");
        PostPayload payload = new PostPayload(
                postId, null, null, null, null, null, 0, 0,
                Instant.parse("2026-07-18T08:00:00Z"), deletedAt, null, 0L, 9L);

        publisher.publishPostDeleted(payload);

        ArgumentCaptor<String> payloadCaptor = ArgumentCaptor.forClass(String.class);
        verify(store).enqueue(
                eq("content:PostDeleted:" + postId),
                eq(TOPIC),
                eq(postId.toString()),
                payloadCaptor.capture()
        );
        ContentContractEvent event = jsonCodec.fromJson(payloadCaptor.getValue(), ContentContractEvent.class);
        assertThat(event.eventId()).isEqualTo("content:PostDeleted:" + postId);
        assertThat(event.occurredAt()).isEqualTo(deletedAt);
        assertThat(event.version()).isEqualTo(9L);
    }

    @Test
    void postScoreUpdatedShouldWriteDeterministicVersionedOwnerFact() {
        JacksonJsonCodec jsonCodec = new JacksonJsonCodec(JacksonJsonCodec.standardMapper());
        JdbcOutboxEventStore store = mock(JdbcOutboxEventStore.class);
        OutboxContentEventPublisher publisher = publisher(
                new JacksonContentContractEventCodec(jsonCodec),
                store,
                TOPIC
        );
        UUID postId = uuid(614);

        publisher.publishPostScoreUpdated(new PostScorePayload(postId, 12L, 4L, 18.25));

        ArgumentCaptor<String> payloadCaptor = ArgumentCaptor.forClass(String.class);
        verify(store).enqueue(
                eq("content:PostScoreUpdated:" + postId + ":4"),
                eq(TOPIC),
                eq(postId.toString()),
                payloadCaptor.capture()
        );
        ContentContractEvent event = jsonCodec.fromJson(payloadCaptor.getValue(), ContentContractEvent.class);
        assertThat(event.aggregateId()).isEqualTo(postId);
        assertThat(event.aggregateType()).isEqualTo("post");
        assertThat(event.type()).isEqualTo(ContentEventTypes.POST_SCORE_UPDATED);
        assertThat(event.version()).isEqualTo(4L);
        ContentTypedEvent.PostScoreUpdated decoded =
                (ContentTypedEvent.PostScoreUpdated) new JacksonContentContractEventCodec(jsonCodec).decode(event);
        assertThat(decoded.payload()).isEqualTo(new PostScorePayload(postId, 12L, 4L, 18.25));
    }

    @Test
    void contentEventbusPayloadShouldCarryOwnerFactFieldsForP2Projections() throws Exception {
        ObjectMapper objectMapper = JacksonJsonCodec.standardMapper();
        JdbcOutboxEventStore store = mock(JdbcOutboxEventStore.class);
        OutboxContentEventPublisher publisher = publisher(
                new JacksonContentContractEventCodec(new JacksonJsonCodec(JacksonJsonCodec.standardMapper())),
                store,
                "eventbus.content"
        );
        UUID postId = uuid(701);
        UUID postAuthorId = uuid(7);
        UUID categoryId = uuid(3);
        UUID commentId = uuid(702);
        UUID commenterId = uuid(8);
        UUID targetUserId = uuid(9);
        PostPayload postPayload = new PostPayload(
                postId, postAuthorId, categoryId, List.of("java", "reliability"),
                "P2 post", "source content", 0, 0, Instant.EPOCH, Instant.EPOCH, 1.5, 0L, 1L);
        CommentPayload commentPayload = new CommentPayload(
                commentId, postId, commenterId, 1, postId, targetUserId,
                "comment body", Instant.EPOCH, 0L);

        publisher.publishPostPublished(postPayload);
        publisher.publishCommentCreated(commentPayload);

        ArgumentCaptor<String> payloadCaptor = ArgumentCaptor.forClass(String.class);
        verify(store, times(2)).enqueue(org.mockito.ArgumentMatchers.anyString(), eq("eventbus.content"), org.mockito.ArgumentMatchers.anyString(), payloadCaptor.capture());
        JsonNode postEvent = objectMapper.readTree(payloadCaptor.getAllValues().get(0));
        JsonNode commentEvent = objectMapper.readTree(payloadCaptor.getAllValues().get(1));
        assertThat(postEvent.path("eventId").asText()).isEqualTo("content:PostPublished:" + postId);
        assertThat(postEvent.path("aggregateId").asText()).isEqualTo(postId.toString());
        assertThat(postEvent.path("aggregateType").asText()).isEqualTo("post");
        assertThat(postEvent.path("type").asText()).isEqualTo(ContentEventTypes.POST_PUBLISHED);
        assertThat(postEvent.path("version").asLong()).isPositive();
        assertThat(postEvent.path("payload").path("postId").asText()).isEqualTo(postId.toString());
        assertThat(postEvent.path("payload").path("userId").asText()).isEqualTo(postAuthorId.toString());
        assertThat(postEvent.path("payload").path("categoryId").asText()).isEqualTo(categoryId.toString());
        assertThat(postEvent.path("payload").path("tags")).hasSize(2);
        assertThat(postEvent.path("payload").path("tags").get(0).asText()).isEqualTo("java");
        assertThat(postEvent.path("payload").path("tags").get(1).asText()).isEqualTo("reliability");
        assertThat(postEvent.path("payload").path("title").asText()).isEqualTo("P2 post");
        assertThat(postEvent.path("payload").path("content").asText()).isEqualTo("source content");
        assertThat(postEvent.path("payload").path("status").asInt()).isZero();
        assertThat(postEvent.path("payload").path("score").asDouble()).isEqualTo(1.5);
        assertThat(commentEvent.path("eventId").asText()).isEqualTo("content:CommentCreated:" + commentId);
        assertThat(commentEvent.path("aggregateId").asText()).isEqualTo(commentId.toString());
        assertThat(commentEvent.path("aggregateType").asText()).isEqualTo("comment");
        assertThat(commentEvent.path("type").asText()).isEqualTo(ContentEventTypes.COMMENT_CREATED);
        assertThat(commentEvent.path("version").asLong()).isPositive();
        assertThat(commentEvent.path("payload").path("commentId").asText()).isEqualTo(commentId.toString());
        assertThat(commentEvent.path("payload").path("postId").asText()).isEqualTo(postId.toString());
        assertThat(commentEvent.path("payload").path("userId").asText()).isEqualTo(commenterId.toString());
        assertThat(commentEvent.path("payload").path("targetUserId").asText()).isEqualTo(targetUserId.toString());
        assertThat(commentEvent.path("payload").path("content").asText()).isEqualTo("comment body");
    }

    @Test
    void publishPostPublishedShouldRejectMissingSourceTimestamp() {
        JdbcOutboxEventStore store = mock(JdbcOutboxEventStore.class);
        UUID postId = uuid(612);
        OutboxContentEventPublisher publisher = publisher(
                new JacksonContentContractEventCodec(new JacksonJsonCodec(JacksonJsonCodec.standardMapper())),
                store,
                TOPIC
        );
        PostPayload payload = new PostPayload(
                postId, null, null, null, null, null, 0, 0, null, null, null, 0L, 1L);

        assertThatThrownBy(() -> publisher.publishPostPublished(payload))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("content event source occurredAt missing");

        verifyNoInteractions(store);
    }

    @Test
    void publishCommentsDeletedShouldBatchEnqueueTheSamePerCommentContractEvents() throws Exception {
        JacksonJsonCodec jsonCodec = new JacksonJsonCodec(JacksonJsonCodec.standardMapper());
        JdbcOutboxEventStore store = mock(JdbcOutboxEventStore.class);
        OutboxContentEventPublisher publisher = publisher(
                new JacksonContentContractEventCodec(jsonCodec), store, TOPIC);
        UUID addedId = uuid(621);
        UUID removedId = uuid(622);
        UUID postId = uuid(623);
        Instant at = Instant.parse("2026-07-20T12:00:00Z");
        List<CommentPayload> payloads = List.of(
                new CommentPayload(addedId, postId, uuid(624), 1, postId, null, null, at, 3L),
                new CommentPayload(removedId, postId, uuid(625), 2, addedId, null, null, at, 3L)
        );

        publisher.publishCommentsDeleted(payloads);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<JdbcOutboxEventStore.OutboxEventDraft>> captor = ArgumentCaptor.forClass(List.class);
        verify(store).enqueueBatch(captor.capture());
        verify(store, org.mockito.Mockito.never()).enqueue(
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString()
        );
        List<JdbcOutboxEventStore.OutboxEventDraft> drafts = captor.getValue();
        assertThat(drafts).extracting(JdbcOutboxEventStore.OutboxEventDraft::eventId)
                .containsExactly("content:CommentDeleted:" + addedId, "content:CommentDeleted:" + removedId);
        assertThat(drafts).extracting(JdbcOutboxEventStore.OutboxEventDraft::eventKey)
                .containsExactly(addedId.toString(), removedId.toString());
        assertThat(drafts).extracting(JdbcOutboxEventStore.OutboxEventDraft::topic)
                .containsOnly(TOPIC);
        ContentContractEvent first = jsonCodec.fromJson(drafts.get(0).payload(), ContentContractEvent.class);
        assertThat(first.type()).isEqualTo(ContentEventTypes.COMMENT_DELETED);
        assertThat(((ContentTypedEvent.CommentDeleted) new JacksonContentContractEventCodec(jsonCodec).decode(first))
                .payload().commentId()).isEqualTo(addedId);
    }

    @Test
    void publishedContentOutboxPayloadsShouldDispatchAsTypedKafkaContractEvents() {
        JacksonJsonCodec jsonCodec = new JacksonJsonCodec(JacksonJsonCodec.standardMapper());
        JdbcOutboxEventStore store = mock(JdbcOutboxEventStore.class);
        ContentIntegrationEventDispatcher dispatcher = mock(ContentIntegrationEventDispatcher.class);
        UUID publishedPostId = uuid(606);
        UUID updatedPostId = uuid(607);
        UUID deletedPostId = uuid(608);
        UUID createdCommentId = uuid(609);
        UUID deletedCommentId = uuid(610);
        UUID moderatedUserId = uuid(611);
        ContentContractEventCodec contractEventCodec = new JacksonContentContractEventCodec(jsonCodec);
        OutboxContentEventPublisher publisher = publisher(contractEventCodec, store, TOPIC);
        ContentEventDispatchApplicationService dispatchService =
                new ContentEventDispatchApplicationService(contractEventCodec, dispatcher);

        publisher.publishPostPublished(postPayload(publishedPostId));
        publisher.publishPostUpdated(postPayload(updatedPostId));
        publisher.publishPostDeleted(postPayload(deletedPostId));
        publisher.publishCommentCreated(commentPayload(createdCommentId));
        publisher.publishCommentDeleted(commentPayload(deletedCommentId));
        publisher.publishModerationActionApplied(moderationPayload(moderatedUserId));

        ArgumentCaptor<String> eventIdCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> keyCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> payloadCaptor = ArgumentCaptor.forClass(String.class);
        verify(store, times(6)).enqueue(
                eventIdCaptor.capture(),
                eq(TOPIC),
                keyCaptor.capture(),
                payloadCaptor.capture()
        );
        for (int i = 0; i < payloadCaptor.getAllValues().size(); i++) {
            dispatchService.dispatch(new DispatchContentEventCommand(
                    keyCaptor.getAllValues().get(i),
                    payloadCaptor.getAllValues().get(i)
            ));
        }

        ArgumentCaptor<String> dispatchedKeyCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<ContentContractEvent> eventCaptor = ArgumentCaptor.forClass(ContentContractEvent.class);
        verify(dispatcher, times(6)).dispatch(dispatchedKeyCaptor.capture(), eventCaptor.capture());
        assertThat(dispatchedKeyCaptor.getAllValues()).containsExactlyElementsOf(keyCaptor.getAllValues());
        assertThat(eventCaptor.getAllValues())
                .extracting(ContentContractEvent::eventId)
                .containsExactlyElementsOf(eventIdCaptor.getAllValues());
        assertThat(eventCaptor.getAllValues())
                .extracting(ContentContractEvent::type)
                .containsExactly(
                        ContentEventTypes.POST_PUBLISHED,
                        ContentEventTypes.POST_UPDATED,
                        ContentEventTypes.POST_DELETED,
                        ContentEventTypes.COMMENT_CREATED,
                        ContentEventTypes.COMMENT_DELETED,
                        ContentEventTypes.MODERATION_ACTION_APPLIED
                );
        assertThat(((ContentTypedEvent.PostPublished) contractEventCodec.decode(
                eventCaptor.getAllValues().get(0))).payload().postId()).isEqualTo(publishedPostId);
        assertThat(((ContentTypedEvent.PostUpdated) contractEventCodec.decode(
                eventCaptor.getAllValues().get(1))).payload().postId()).isEqualTo(updatedPostId);
        assertThat(((ContentTypedEvent.PostDeleted) contractEventCodec.decode(
                eventCaptor.getAllValues().get(2))).payload().postId()).isEqualTo(deletedPostId);
        assertThat(((ContentTypedEvent.CommentCreated) contractEventCodec.decode(
                eventCaptor.getAllValues().get(3))).payload().commentId()).isEqualTo(createdCommentId);
        assertThat(((ContentTypedEvent.CommentDeleted) contractEventCodec.decode(
                eventCaptor.getAllValues().get(4))).payload().commentId()).isEqualTo(deletedCommentId);
        assertThat(((ContentTypedEvent.ModerationActionApplied) contractEventCodec.decode(
                eventCaptor.getAllValues().get(5))).payload().toUserId()).isEqualTo(moderatedUserId);
    }

    @Test
    void commentCreatedShouldUseStableCommentEventIdAndKey() throws Exception {
        ObjectMapper objectMapper = JacksonJsonCodec.standardMapper();
        JdbcOutboxEventStore store = mock(JdbcOutboxEventStore.class);
        UUID commentId = uuid(202);
        OutboxContentEventPublisher publisher = publisher(
                new JacksonContentContractEventCodec(new JacksonJsonCodec(JacksonJsonCodec.standardMapper())),
                store,
                TOPIC
        );

        CommentPayload payload = new CommentPayload(
                commentId, null, null, 0, null, null, null, Instant.EPOCH, 0L);

        publisher.publishCommentCreated(payload);

        ArgumentCaptor<String> payloadCaptor = ArgumentCaptor.forClass(String.class);
        verify(store).enqueue(
                eq("content:CommentCreated:" + commentId),
                eq(TOPIC),
                eq(commentId.toString()),
                payloadCaptor.capture()
        );
        JsonNode json = objectMapper.readTree(payloadCaptor.getValue());
        assertThat(json.path("eventId").asText()).isEqualTo("content:CommentCreated:" + commentId);
        assertThat(json.path("type").asText()).isEqualTo(ContentEventTypes.COMMENT_CREATED);
        assertThat(json.path("payload").path("commentId").asText()).isEqualTo(commentId.toString());
    }

    @Test
    void eventsWithoutRequiredKeysShouldNotEnqueue() {
        JdbcOutboxEventStore store = mock(JdbcOutboxEventStore.class);
        OutboxContentEventPublisher publisher = publisher(
                new JacksonContentContractEventCodec(new JacksonJsonCodec(JacksonJsonCodec.standardMapper())),
                store,
                TOPIC
        );

        publisher.publishPostPublished(null);
        publisher.publishPostPublished(new PostPayload(
                null, null, null, null, null, null, 0, 0, null, null, null, 0L, 0L));
        publisher.publishPostScoreUpdated(null);
        publisher.publishCommentCreated(new CommentPayload(
                null, null, null, 0, null, null, null, null, 0L));
        publisher.publishModerationActionApplied(new ModerationPayload(
                null, null, null, null, null, null, null, null, null, null));

        verifyNoInteractions(store);
    }

    @Test
    void postUpdatedAndModerationEventsShouldUseShortUuidV7EventIds() throws Exception {
        ObjectMapper objectMapper = JacksonJsonCodec.standardMapper();
        JdbcOutboxEventStore store = mock(JdbcOutboxEventStore.class);
        UUID postId = uuid(303);
        UUID toUserId = uuid(404);
        OutboxContentEventPublisher publisher = publisher(
                new JacksonContentContractEventCodec(new JacksonJsonCodec(JacksonJsonCodec.standardMapper())),
                store,
                TOPIC
        );

        publisher.publishPostUpdated(postPayload(postId));
        publisher.publishModerationActionApplied(moderationPayload(toUserId));

        ArgumentCaptor<String> eventIdCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> keyCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> payloadCaptor = ArgumentCaptor.forClass(String.class);
        verify(store, times(2)).enqueue(
                eventIdCaptor.capture(),
                eq(TOPIC),
                keyCaptor.capture(),
                payloadCaptor.capture()
        );
        List<String> eventIds = eventIdCaptor.getAllValues();
        assertThat(eventIds.get(0)).startsWith("ce:post:updated:");
        assertThat(eventIds.get(0).length()).isLessThanOrEqualTo(64);
        assertThat(eventIds.get(1)).startsWith("ce:moderation:");
        assertThat(eventIds.get(1).length()).isLessThanOrEqualTo(64);
        assertThat(keyCaptor.getAllValues()).containsExactly(postId.toString(), toUserId.toString());
        assertThat(objectMapper.readTree(payloadCaptor.getAllValues().get(0)).path("eventId").asText())
                .isEqualTo(eventIds.get(0));
        assertThat(objectMapper.readTree(payloadCaptor.getAllValues().get(1)).path("eventId").asText())
                .isEqualTo(eventIds.get(1));
    }

    @Test
    void serializationFailureShouldThrowRetryVisibleException() {
        JdbcOutboxEventStore store = mock(JdbcOutboxEventStore.class);
        ContentContractEventCodec failingContractEventCodec = mock(ContentContractEventCodec.class);
        org.mockito.Mockito.when(failingContractEventCodec.serialize(org.mockito.ArgumentMatchers.any()))
                .thenThrow(new JsonCodecException("boom", new RuntimeException("boom")));
        OutboxContentEventPublisher publisher =
                publisher(failingContractEventCodec, store, TOPIC);
        PostPayload payload = new PostPayload(
                uuid(505), null, null, null, null, null, 0, 0,
                Instant.EPOCH, null, null, 0L, 1L);

        assertThatThrownBy(() -> publisher.publishPostPublished(payload))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("content event outbox payload serialization failed");
        verifyNoInteractions(store);
    }

    private static PostPayload postPayload(UUID postId) {
        return new PostPayload(
                postId, null, null, null, null, null, 0, 0,
                Instant.EPOCH, Instant.EPOCH, null, 0L, 1L);
    }

    private static CommentPayload commentPayload(UUID commentId) {
        return new CommentPayload(commentId, null, null, 0, null, null, null, Instant.EPOCH, 0L);
    }

    private static ModerationPayload moderationPayload(UUID toUserId) {
        return new ModerationPayload(
                null, null, toUserId, null, null, null, null, null, null, Instant.EPOCH);
    }

    private static OutboxContentEventPublisher publisher(
            ContentContractEventCodec contractEventCodec,
            JdbcOutboxEventStore store,
            String topic
    ) {
        return new OutboxContentEventPublisher(
                contractEventCodec,
                store,
                topic,
                new com.nowcoder.community.common.id.UuidV7Generator(),
                java.time.Clock.systemUTC()
        );
    }
}
