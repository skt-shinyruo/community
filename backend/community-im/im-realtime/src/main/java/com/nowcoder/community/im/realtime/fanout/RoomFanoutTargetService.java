package com.nowcoder.community.im.realtime.fanout;

import com.nowcoder.community.im.common.command.RoomFanoutCommand;
import com.nowcoder.community.im.realtime.push.RoomFanoutCoalescer;
import com.nowcoder.community.im.realtime.session.ImSessionProperties;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Applies room fanout commands targeted at the local worker.
 *
 * <p>The source-event cache suppresses process-local duplicates only. Across process restarts,
 * room/sequence max coalescing in {@link RoomFanoutCoalescer} provides state idempotency.</p>
 */
@Service
public class RoomFanoutTargetService {

    private static final int MAX_RECENT_SOURCE_EVENTS = 100_000;

    private final RoomFanoutCoalescer roomFanoutCoalescer;
    private final String localWorkerId;
    private final Object acceptedSourceEventsLock = new Object();
    private final Map<String, Boolean> acceptedSourceEventIds = new LinkedHashMap<>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) {
            return size() > MAX_RECENT_SOURCE_EVENTS;
        }
    };

    public RoomFanoutTargetService(
            RoomFanoutCoalescer roomFanoutCoalescer,
            ImSessionProperties sessionProperties
    ) {
        this.roomFanoutCoalescer = roomFanoutCoalescer;
        this.localWorkerId = normalize(sessionProperties == null ? null : sessionProperties.getWorkerId(), "local");
    }

    public RoomFanoutTargetResult apply(RoomFanoutCommand command) {
        if (!isValid(command)) {
            return RoomFanoutTargetResult.INVALID;
        }
        String targetWorkerId = normalize(command.targetWorkerId(), "");
        if (!localWorkerId.equals(targetWorkerId)) {
            return RoomFanoutTargetResult.WRONG_TARGET;
        }
        String sourceEventId = command.sourceEventId().trim();
        synchronized (acceptedSourceEventsLock) {
            if (acceptedSourceEventIds.putIfAbsent(sourceEventId, Boolean.TRUE) != null) {
                return RoomFanoutTargetResult.DUPLICATE;
            }
        }
        try {
            roomFanoutCoalescer.markRoomUpdated(command.roomId(), command.lastSeq());
        } catch (RuntimeException e) {
            synchronized (acceptedSourceEventsLock) {
                acceptedSourceEventIds.remove(sourceEventId);
            }
            throw e;
        }
        return RoomFanoutTargetResult.ACCEPTED;
    }

    private static boolean isValid(RoomFanoutCommand command) {
        return command != null
                && StringUtils.hasText(command.targetWorkerId())
                && command.roomId() != null
                && command.lastSeq() > 0
                && StringUtils.hasText(command.sourceEventId());
    }

    private static String normalize(String value, String fallback) {
        return StringUtils.hasText(value) ? value.trim() : fallback;
    }

}
