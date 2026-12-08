package com.aether.gateway.core.domain;

/**
 * F5.6: a pessimistic total-token estimate (known prompt length plus a
 * configured worst-case output assumption), reserved against the
 * monthly budget before dispatch, per ADR-006. Output tokens are
 * genuinely unknown before the call completes; this estimate is
 * deliberately an overestimate, reconciled down afterward.
 */
public class TokenEstimator {

    /** Above the largest per-image charge of the supported providers (about 1,600 for Anthropic's maximum size). */
    public static final long TOKENS_PER_IMAGE = 1_600;
    /** Reserved per started 100 KB of a document, roughly a dense PDF page or two. */
    public static final long TOKENS_PER_DOCUMENT_CHUNK = 3_000;
    private static final long DOCUMENT_CHUNK_BYTES = 100_000;

    private final long assumedMaxOutputTokens;

    public TokenEstimator(long assumedMaxOutputTokens) {
        this.assumedMaxOutputTokens = assumedMaxOutputTokens;
    }

    public long estimatePessimisticTotal(ChatCompletionRequest request) {
        long promptTokens = request.messages().stream()
                .mapToLong(m -> Math.max(1, m.content().length() / 4) + attachmentTokens(m))
                .sum();
        long output = request.options().maxTokens() != null ? request.options().maxTokens() : assumedMaxOutputTokens;
        long reasoning = request.thinking() != null ? request.thinking().budgetTokens() : 0;
        return promptTokens + output + reasoning;
    }

    private static long attachmentTokens(ChatMessage message) {
        return message.attachments().stream().mapToLong(TokenEstimator::attachmentTokens).sum();
    }

    private static long attachmentTokens(Attachment attachment) {
        if (attachment.kind() == Attachment.Kind.IMAGE) {
            return TOKENS_PER_IMAGE;
        }
        long chunks = Math.max(1, (attachment.sizeBytes() + DOCUMENT_CHUNK_BYTES - 1) / DOCUMENT_CHUNK_BYTES);
        return chunks * TOKENS_PER_DOCUMENT_CHUNK;
    }
}
