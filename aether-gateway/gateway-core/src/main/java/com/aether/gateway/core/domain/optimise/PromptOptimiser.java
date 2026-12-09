package com.aether.gateway.core.domain.optimise;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.GenerationOptions;
import com.aether.gateway.core.domain.optimise.OptimisedRequest.AppliedOptimisation;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Issue #113: opt-in request rewrites that cut cost without changing meaning.
 * Steps run in a fixed order: output_cap, whitespace, dedupe_system,
 * compact_tool_schemas. With every step off the request is returned as the
 * same instance, so nothing downstream can tell the optimiser ran.
 */
public final class PromptOptimiser {

    public static final String OUTPUT_CAP = "output_cap";
    public static final String WHITESPACE = "whitespace";
    public static final String DEDUPE_SYSTEM = "dedupe_system";
    public static final String COMPACT_TOOL_SCHEMAS = "compact_tool_schemas";

    private static final Pattern HORIZONTAL_RUN = Pattern.compile("[ \\t]+");
    private static final String FENCE = "```";

    private final ToolSchemaCompactor compactor;

    public PromptOptimiser(ToolSchemaCompactor compactor) {
        this.compactor = compactor;
    }

    public OptimisedRequest optimise(ChatCompletionRequest request, OptimisationSettings settings) {
        if (settings == null || settings.isOff()) {
            return new OptimisedRequest(request, List.of());
        }
        List<AppliedOptimisation> applied = new ArrayList<>();
        ChatCompletionRequest current = request;
        if (settings.outputCap() != null && current.options().maxTokens() == null) {
            current = withMaxTokens(current, settings.outputCap());
            applied.add(new AppliedOptimisation(OUTPUT_CAP, 0));
        }
        if (settings.whitespace()) {
            current = record(applied, WHITESPACE, current, collapseWhitespace(current));
        }
        if (settings.dedupeSystem()) {
            current = record(applied, DEDUPE_SYSTEM, current, dedupeSystem(current));
        }
        if (settings.compactToolSchemasAboveBytes() != null) {
            current = record(applied, COMPACT_TOOL_SCHEMAS, current, compactTools(current, settings.compactToolSchemasAboveBytes()));
        }
        return new OptimisedRequest(current, applied);
    }

    private static ChatCompletionRequest record(
            List<AppliedOptimisation> applied, String step, ChatCompletionRequest before, ChatCompletionRequest after) {
        if (after.equals(before)) {
            return before;
        }
        long savedChars = size(before) - size(after);
        applied.add(new AppliedOptimisation(step, Math.max(0, Math.ceilDiv(savedChars, 4))));
        return after;
    }

    private static long size(ChatCompletionRequest request) {
        return request.messages().stream().mapToLong(m -> m.content().length()).sum()
                + request.tools().stream().mapToLong(String::length).sum();
    }

    private static ChatCompletionRequest withMaxTokens(ChatCompletionRequest request, int maxTokens) {
        GenerationOptions o = request.options();
        return copy(request, request.messages(), request.tools(), new GenerationOptions(maxTokens, o.stop(), o.topP(), o.topK(), o.seed()));
    }

    private static ChatCompletionRequest copy(
            ChatCompletionRequest r, List<ChatMessage> messages, List<String> tools, GenerationOptions options) {
        return new ChatCompletionRequest(r.model(), messages, r.stream(), r.temperature(), tools, r.toolChoice(), r.thinking(),
                options, r.responseFormat(), r.attribution(), r.toolResultFlags(), r.cacheTemplate());
    }

    private static ChatCompletionRequest collapseWhitespace(ChatCompletionRequest request) {
        List<ChatMessage> messages = request.messages().stream()
                .map(m -> "tool".equals(m.role()) ? m : withContent(m, collapse(m.content())))
                .toList();
        return copy(request, messages, request.tools(), request.options());
    }

    private static ChatMessage withContent(ChatMessage m, String content) {
        return content.equals(m.content())
                ? m
                : new ChatMessage(m.role(), content, m.toolCalls(), m.toolCallId(), m.cacheControl(), m.thinkingBlocks(), m.attachments());
    }

    /** Collapses whitespace runs outside code fences, keeping each line's indentation and at most one blank line in a row. */
    static String collapse(String text) {
        String[] lines = text.split("\n", -1);
        List<String> out = new ArrayList<>(lines.length);
        boolean inFence = false;
        boolean previousBlank = false;
        for (String line : lines) {
            boolean fenceLine = line.stripLeading().startsWith(FENCE);
            if (inFence || fenceLine) {
                out.add(line);
                inFence = fenceLine != inFence;
                previousBlank = false;
                continue;
            }
            String cleaned = clean(line);
            if (cleaned.isEmpty() && previousBlank) {
                continue;
            }
            out.add(cleaned);
            previousBlank = cleaned.isEmpty();
        }
        return String.join("\n", out);
    }

    private static String clean(String line) {
        String body = line.stripLeading();
        String indent = line.substring(0, line.length() - body.length());
        String collapsed = HORIZONTAL_RUN.matcher(body).replaceAll(" ").stripTrailing();
        return collapsed.isEmpty() ? "" : indent + collapsed;
    }

    private static ChatCompletionRequest dedupeSystem(ChatCompletionRequest request) {
        Set<ChatMessage> seen = new HashSet<>();
        List<ChatMessage> messages = request.messages().stream()
                .filter(m -> !"system".equals(m.role()) || seen.add(m))
                .toList();
        return copy(request, messages, request.tools(), request.options());
    }

    private ChatCompletionRequest compactTools(ChatCompletionRequest request, int aboveBytes) {
        List<String> tools = request.tools().stream()
                .map(tool -> tool.length() > aboveBytes ? compactor.compact(tool) : tool)
                .toList();
        return copy(request, request.messages(), tools, request.options());
    }
}
