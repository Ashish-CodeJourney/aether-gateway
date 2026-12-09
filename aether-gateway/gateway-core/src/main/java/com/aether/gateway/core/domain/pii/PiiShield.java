package com.aether.gateway.core.domain.pii;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.EmbeddingRequest;
import com.aether.gateway.core.domain.ToolCall;

import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Stream;

public final class PiiShield {

    private PiiShield() {
    }

    public static PiiScreening<ChatCompletionRequest> screen(ChatCompletionRequest request, PiiPolicy policy) {
        return screen(request, policy, PiiShield::chatTexts, (original, redacted) -> rebuildChat(original, redacted.iterator()));
    }

    public static PiiScreening<EmbeddingRequest> screen(EmbeddingRequest request, PiiPolicy policy) {
        return screen(request, policy, EmbeddingRequest::inputs,
                (original, redacted) -> new EmbeddingRequest(original.model(), redacted, original.dimensions()));
    }

    private interface Rebuild<T> {
        T apply(T original, List<String> redactedTexts);
    }

    private static <T> PiiScreening<T> screen(T request, PiiPolicy policy, Function<T, List<String>> texts, Rebuild<T> rebuild) {
        if (!policy.active()) {
            return new PiiScreening.Passed<>(request, PiiVault.EMPTY, Map.of());
        }
        Redaction redaction = PiiRedactor.redact(texts.apply(request), policy.categories());
        if (!redaction.found()) {
            return new PiiScreening.Passed<>(request, PiiVault.EMPTY, Map.of());
        }
        return switch (policy.mode()) {
            case BLOCK -> new PiiScreening.Blocked<>(redaction.detections());
            case MASK -> new PiiScreening.Passed<>(rebuild.apply(request, redaction.texts()), PiiVault.EMPTY, redaction.detections());
            case REDACT, OFF -> new PiiScreening.Passed<>(rebuild.apply(request, redaction.texts()), redaction.vault(), redaction.detections());
        };
    }

    private static List<String> chatTexts(ChatCompletionRequest request) {
        return request.messages().stream()
                .flatMap(message -> Stream.concat(
                        Stream.of(message.content()),
                        message.toolCalls().stream().map(ToolCall::argumentsJson)))
                .toList();
    }

    private static ChatCompletionRequest rebuildChat(ChatCompletionRequest original, Iterator<String> redacted) {
        List<ChatMessage> messages = original.messages().stream()
                .map(message -> rebuildMessage(message, redacted))
                .toList();
        return new ChatCompletionRequest(
                original.model(), messages, original.stream(), original.temperature(), original.tools(), original.toolChoice())
                .withAttribution(original.attribution())
                .withToolResultFlags(original.toolResultFlags());
    }

    private static ChatMessage rebuildMessage(ChatMessage message, Iterator<String> redacted) {
        String content = redacted.next();
        List<ToolCall> toolCalls = message.toolCalls().stream()
                .map(call -> new ToolCall(call.id(), call.type(), call.functionName(), redacted.next()))
                .toList();
        return new ChatMessage(message.role(), content, toolCalls, message.toolCallId()).withAttachments(message.attachments());
    }
}
