package com.testpilot.web;

import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

final class WorkflowStream {
    private WorkflowStream() {}

    static SseEmitter start(Consumer<Channel> action) {
        var emitter = new SseEmitter(240_000L);
        var connected = new AtomicBoolean(true);
        emitter.onCompletion(() -> connected.set(false));
        emitter.onTimeout(() -> connected.set(false));
        emitter.onError(error -> connected.set(false));
        var channel = new Channel(emitter, connected);
        Thread.startVirtualThread(() -> {
            try {
                action.accept(channel);
            } catch (RuntimeException error) {
                String message;
                if (error instanceof org.springframework.web.server.ResponseStatusException response
                        && response.getReason() != null) {
                    message = response.getReason();
                } else if (error instanceof IllegalArgumentException
                        || error instanceof com.testpilot.workflow.RunCheckpoint.Conflict) {
                    message = error.getMessage();
                } else {
                    message = "操作失败，请查看服务端日志";
                }
                channel.send("workflow-error", Map.of("message", message == null ? "操作失败" : message));
                var log = org.slf4j.LoggerFactory
                        .getLogger(WorkflowStream.class);

                if (error instanceof
                        org.springframework.web.server.ResponseStatusException ex) {

                    log.error(
                            "Workflow error: status={}, reason={}",
                            ex.getStatusCode(),
                            ex.getReason(),
                            ex
                    );

                } else {
                    log.error("Workflow execution failed", error);
                }
            } finally {
                if (connected.get()) {
                    emitter.complete();
                }
            }
        });
        return emitter;
    }

    record Channel(SseEmitter emitter, AtomicBoolean connected) {
        void send(String event, Object data) {
            if (!connected.get()) {
                return;
            }
            try {
                emitter.send(SseEmitter.event().name(event).data(data, org.springframework.http.MediaType.APPLICATION_JSON));
            } catch (IOException | IllegalStateException error) {
                connected.set(false);
            }
        }
    }
}
