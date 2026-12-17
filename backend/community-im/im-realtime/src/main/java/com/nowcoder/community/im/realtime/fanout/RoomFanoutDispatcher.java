package com.nowcoder.community.im.realtime.fanout;

import com.nowcoder.community.im.common.command.RoomFanoutCommand;

import java.util.concurrent.CompletableFuture;

public interface RoomFanoutDispatcher {

    CompletableFuture<Void> dispatch(RoomFanoutCommand command);
}
