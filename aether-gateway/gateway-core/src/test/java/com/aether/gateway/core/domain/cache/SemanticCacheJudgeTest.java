package com.aether.gateway.core.domain.cache;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class SemanticCacheJudgeTest {

    private static final ChatCompletionRequest REQUEST =
            new ChatCompletionRequest("chat", List.of(new ChatMessage("user", "What is the capital of Austria?")), false);

    private static SemanticCacheJudge answering(SemanticCacheJudge.Client client) {
        return new SemanticCacheJudge("judge", Duration.ofMillis(200), client);
    }

    @Test
    void aYesConfirmsTheCachedAnswer() {
        assertThat(answering(q -> "Yes.").judge(REQUEST, "Vienna")).isEqualTo(SemanticCacheJudge.Verdict.CONFIRMED);
    }

    @Test
    void aNoRejectsTheCachedAnswer() {
        assertThat(answering(q -> "no").judge(REQUEST, "Paris")).isEqualTo(SemanticCacheJudge.Verdict.REJECTED);
    }

    @Test
    void anAnswerThatIsNeitherYesNorNoRejects() {
        assertThat(answering(q -> "maybe, yes or no").judge(REQUEST, "Vienna")).isEqualTo(SemanticCacheJudge.Verdict.REJECTED);
        assertThat(answering(q -> null).judge(REQUEST, "Vienna")).isEqualTo(SemanticCacheJudge.Verdict.REJECTED);
    }

    @Test
    void asksTheJudgeRouteAboutTheNewQuestionAndTheCachedAnswerWithoutStreaming() {
        var asked = new AtomicReference<ChatCompletionRequest>();

        answering(q -> {
            asked.set(q);
            return "yes";
        }).judge(REQUEST, "Vienna");

        assertThat(asked.get().model()).isEqualTo("judge");
        assertThat(asked.get().stream()).isFalse();
        assertThat(asked.get().messages().getLast().content())
                .contains("What is the capital of Austria?").contains("Vienna");
    }

    @Test
    void aFailingJudgeFailsClosed() {
        assertThat(answering(q -> {
            throw new IllegalStateException("provider down");
        }).judge(REQUEST, "Vienna")).isEqualTo(SemanticCacheJudge.Verdict.ERROR);
    }

    @Test
    void aJudgeSlowerThanItsTimeoutFailsClosedWithinTheTimeout() {
        long started = System.nanoTime();

        SemanticCacheJudge.Verdict verdict = answering(q -> {
            try {
                Thread.sleep(5_000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return "yes";
        }).judge(REQUEST, "Vienna");

        assertThat(verdict).isEqualTo(SemanticCacheJudge.Verdict.TIMEOUT);
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(2));
    }

    @Test
    void onlyAConfirmedVerdictServesTheCachedAnswer() {
        assertThat(SemanticCacheJudge.Verdict.CONFIRMED.serves()).isTrue();
        assertThat(SemanticCacheJudge.Verdict.REJECTED.serves()).isFalse();
        assertThat(SemanticCacheJudge.Verdict.TIMEOUT.serves()).isFalse();
        assertThat(SemanticCacheJudge.Verdict.ERROR.serves()).isFalse();
    }
}
