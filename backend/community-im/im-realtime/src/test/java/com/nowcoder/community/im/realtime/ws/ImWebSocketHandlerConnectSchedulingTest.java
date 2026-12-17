package com.nowcoder.community.im.realtime.ws;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nowcoder.community.common.json.JacksonJsonCodec;
import com.nowcoder.community.common.security.jwt.JwtProperties;
import com.nowcoder.community.im.common.ws.ConnectFrame;
import com.nowcoder.community.im.realtime.frame.ImFrameCodec;
import com.nowcoder.community.im.realtime.frame.RealtimeFrameHandler;
import com.nowcoder.community.im.realtime.projection.MembershipProjectionService;
import com.nowcoder.community.im.realtime.projection.PolicyProjectionService;
import com.nowcoder.community.im.realtime.projection.ProjectionSyncCoordinator;
import com.nowcoder.community.im.realtime.service.ConnectionLifecycleService;
import com.nowcoder.community.im.realtime.service.MessageCommandIngressService;
import com.nowcoder.community.im.realtime.session.ConnectionSession;
import com.nowcoder.community.im.realtime.session.ImSessionProperties;
import com.nowcoder.community.im.ticket.ImSessionTicketProperties;
import com.nowcoder.community.im.ticket.SessionTicketCodec;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.web.reactive.socket.HandshakeInfo;
import org.springframework.web.reactive.socket.WebSocketMessage;
import org.springframework.web.reactive.socket.WebSocketSession;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ImWebSocketHandlerConnectSchedulingTest {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private static final String TICKET_SECRET = "ws-connect-scheduling-ticket-secret-distinct-32b";
    private static final String TICKET_ISSUER = "community-im-gateway";
    private static final String TICKET_AUDIENCE = "im-realtime";

    @Test
    void connectRunsOffCallerThreadAndSubsequentFrameWaitsForConnect() throws Exception {
        Sinks.Many<String> inbound = Sinks.many().unicast().onBackpressureBuffer();
        LinkedBlockingQueue<String> sentMessages = new LinkedBlockingQueue<>();
        WebSocketSession session = session(inbound, sentMessages);
        ConnectionLifecycleService lifecycle = mock(ConnectionLifecycleService.class);
        CountDownLatch connectStarted = new CountDownLatch(1);
        CountDownLatch releaseConnect = new CountDownLatch(1);
        AtomicReference<Thread> connectThread = new AtomicReference<>();
        doAnswer(invocation -> {
            connectThread.set(Thread.currentThread());
            connectStarted.countDown();
            if (!releaseConnect.await(2, TimeUnit.SECONDS)) {
                throw new IllegalStateException("timed out waiting to release connect");
            }
            ConnectionSession connection = invocation.getArgument(0);
            connection.bindSession(invocation.getArgument(1), invocation.getArgument(2), invocation.getArgument(3));
            return null;
        }).when(lifecycle).connect(any(), anyString(), any(), anyString());
        doAnswer(invocation -> {
            ConnectionSession connection = invocation.getArgument(0);
            connection.output().complete();
            return null;
        }).when(lifecycle).disconnect(any());

        SessionTicketCodec ticketCodec = ticketCodec();
        ImSessionProperties sessionProperties = sessionProperties();
        RealtimeFrameHandler frameHandler = frameHandler(ticketCodec, sessionProperties, lifecycle);
        ImWebSocketHandler handler = new ImWebSocketHandler(frameHandler, lifecycle, 256);
        handler.handle(session).subscribe();
        try {
            UUID userId = uuid(1);
            String ticket = ticketCodec.encode(
                    "sess-scheduling",
                    userId,
                    sessionProperties.getWorkerId(),
                    Instant.now().plusSeconds(120)
            );
            inbound.tryEmitNext(OBJECT_MAPPER.writeValueAsString(new ConnectFrame("connect", ticket)));

            assertThat(connectStarted.await(2, TimeUnit.SECONDS)).isTrue();
            inbound.tryEmitNext("{\"type\":\"ping\",\"schemaVersion\":1,\"sentAtEpochMillis\":1720000000999}");
        } finally {
            releaseConnect.countDown();
        }

        JsonNode connected = awaitNextFrame(sentMessages);
        assertThat(connected.path("type").asText()).isEqualTo("connected");
        assertThat(connected.path("sessionId").asText()).isEqualTo("sess-scheduling");
        JsonNode pong = awaitNextFrame(sentMessages);
        assertThat(pong.path("type").asText()).isEqualTo("pong");
        assertThat(pong.path("sentAtEpochMillis").asLong()).isEqualTo(1_720_000_000_999L);
        assertThat(connectThread.get()).isNotNull();
        assertThat(connectThread.get()).isNotSameAs(Thread.currentThread());
        assertThat(connectThread.get().getName()).startsWith("boundedElastic");

        inbound.tryEmitComplete();
    }

    @Test
    void disconnectCleanupRunsOffCallerThread() throws Exception {
        Sinks.Many<String> inbound = Sinks.many().unicast().onBackpressureBuffer();
        LinkedBlockingQueue<String> sentMessages = new LinkedBlockingQueue<>();
        WebSocketSession session = session(inbound, sentMessages);
        ConnectionLifecycleService lifecycle = mock(ConnectionLifecycleService.class);
        CountDownLatch disconnectCalled = new CountDownLatch(1);
        AtomicReference<Thread> disconnectThread = new AtomicReference<>();
        doAnswer(invocation -> {
            disconnectThread.set(Thread.currentThread());
            ConnectionSession connection = invocation.getArgument(0);
            connection.output().complete();
            disconnectCalled.countDown();
            return null;
        }).when(lifecycle).disconnect(any());
        RealtimeFrameHandler frameHandler = frameHandler(ticketCodec(), sessionProperties(), lifecycle);
        ImWebSocketHandler handler = new ImWebSocketHandler(frameHandler, lifecycle, 256);
        handler.handle(session).subscribe();

        inbound.tryEmitComplete();

        assertThat(disconnectCalled.await(2, TimeUnit.SECONDS)).isTrue();
        assertThat(disconnectThread.get()).isNotSameAs(Thread.currentThread());
        assertThat(disconnectThread.get().getName()).startsWith("boundedElastic");
    }

    private static RealtimeFrameHandler frameHandler(
            SessionTicketCodec ticketCodec,
            ImSessionProperties sessionProperties,
            ConnectionLifecycleService lifecycle
    ) {
        return new RealtimeFrameHandler(
                new ImFrameCodec(new JacksonJsonCodec(JacksonJsonCodec.standardMapper())),
                ticketCodec,
                sessionProperties,
                mock(ProjectionSyncCoordinator.class),
                mock(MembershipProjectionService.class),
                mock(PolicyProjectionService.class),
                mock(MessageCommandIngressService.class),
                lifecycle,
                10_000
        );
    }

    private static SessionTicketCodec ticketCodec() {
        JwtProperties serviceProperties = new JwtProperties();
        serviceProperties.setIssuer("community-test");
        serviceProperties.setServiceHmacSecret("ws-connect-scheduling-service-secret-at-least-32b");
        ImSessionTicketProperties ticketProperties = new ImSessionTicketProperties();
        ticketProperties.setHmacSecret(TICKET_SECRET);
        ticketProperties.setIssuer(TICKET_ISSUER);
        ticketProperties.setAudience(TICKET_AUDIENCE);
        return new SessionTicketCodec(
                ticketProperties,
                ticketProperties.secretKeyOrThrow(serviceProperties.getServiceHmacSecret())
        );
    }

    private static ImSessionProperties sessionProperties() {
        ImSessionProperties properties = new ImSessionProperties();
        properties.setWorkerId("worker-a");
        return properties;
    }

    private static WebSocketSession session(Sinks.Many<String> inbound, LinkedBlockingQueue<String> sentMessages) {
        WebSocketSession session = mock(WebSocketSession.class);
        when(session.getId()).thenReturn("ws-connect-scheduling");
        when(session.getHandshakeInfo()).thenReturn(new HandshakeInfo(
                URI.create("ws://localhost/ws"),
                new HttpHeaders(),
                Mono.<Principal>empty(),
                null
        ));
        when(session.bufferFactory()).thenReturn(new org.springframework.core.io.buffer.DefaultDataBufferFactory());
        when(session.textMessage(anyString())).thenAnswer(invocation ->
                new WebSocketMessage(
                        WebSocketMessage.Type.TEXT,
                        session.bufferFactory().wrap(invocation.getArgument(0, String.class).getBytes(StandardCharsets.UTF_8))
                ));
        when(session.receive()).thenReturn(inbound.asFlux()
                .map(text -> new WebSocketMessage(
                        WebSocketMessage.Type.TEXT,
                        session.bufferFactory().wrap(text.getBytes(StandardCharsets.UTF_8))
                )));
        when(session.send(any())).thenAnswer(invocation -> {
            @SuppressWarnings("unchecked")
            Flux<WebSocketMessage> outbound = invocation.getArgument(0, Flux.class);
            return outbound
                    .map(WebSocketMessage::getPayloadAsText)
                    .doOnNext(sentMessages::offer)
                    .then();
        });
        when(session.close()).thenReturn(Mono.empty());
        return session;
    }

    private static JsonNode awaitNextFrame(LinkedBlockingQueue<String> sentMessages) throws Exception {
        String message = sentMessages.poll(Duration.ofSeconds(5).toMillis(), TimeUnit.MILLISECONDS);
        if (message == null) {
            throw new AssertionError("Timed out waiting for websocket frame");
        }
        return OBJECT_MAPPER.readTree(message);
    }

    private static UUID uuid(long suffix) {
        return UUID.fromString("00000000-0000-7000-8000-" + String.format("%012x", suffix));
    }
}
