package com.aether.gateway.core.domain;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** Issue #112: template-aware cache keys for a stable system prompt with variable slots. */
class TemplateCacheKeyTest {

    private static ChatCompletionRequest rendered(String system, String user) {
        return new ChatCompletionRequest("mock", List.of(new ChatMessage("system", system), new ChatMessage("user", user)), false);
    }

    private static ChatCompletionRequest registered(String name, int version, Map<String, String> variables) {
        return rendered("You are a support bot for Acme.", "Order " + variables.getOrDefault("order", ""))
                .withCacheTemplate(CacheTemplate.registered(name, version, variables));
    }

    @Test
    void sameTemplateAndVariablesShareAnExactKeyEvenWhenTheRenderedWhitespaceDiffers() {
        var a = rendered("You are   a support\n\nbot.", "Order 42").withCacheTemplate(CacheTemplate.registered("support", 3, Map.of("order", "42")));
        var b = rendered("You are a support bot.", "Order\t42 ").withCacheTemplate(CacheTemplate.registered("support", 3, Map.of("order", "42")));

        assertThat(CacheKey.exactHash(a)).isEqualTo(CacheKey.exactHash(b));
    }

    @Test
    void changingTheTemplateVersionIsADifferentKeyEvenForIdenticalText() {
        assertThat(CacheKey.exactHash(registered("support", 3, Map.of("order", "42"))))
                .isNotEqualTo(CacheKey.exactHash(registered("support", 4, Map.of("order", "42"))));
    }

    @Test
    void differentVariableValuesNeverShareAKey() {
        assertThat(CacheKey.exactHash(registered("support", 3, Map.of("order", "42"))))
                .isNotEqualTo(CacheKey.exactHash(registered("support", 3, Map.of("order", "43"))));
    }

    @Test
    void differentTemplateNamesNeverShareAKey() {
        assertThat(CacheKey.exactHash(registered("support", 3, Map.of("order", "42"))))
                .isNotEqualTo(CacheKey.exactHash(registered("sales", 3, Map.of("order", "42"))));
    }

    @Test
    void variableValueWhitespaceAndOrderAreNormalised() {
        var ordered = new LinkedHashMap<String, String>();
        ordered.put("order", " 42 ");
        ordered.put("name", "Ann   Lee");
        var reversed = new LinkedHashMap<String, String>();
        reversed.put("name", "Ann Lee");
        reversed.put("order", "42");

        assertThat(CacheKey.exactHash(registered("support", 3, ordered))).isEqualTo(CacheKey.exactHash(registered("support", 3, reversed)));
    }

    @Test
    void theSameValueUnderADifferentVariableNameIsADifferentKey() {
        assertThat(CacheKey.exactHash(registered("support", 3, Map.of("order", "42"))))
                .isNotEqualTo(CacheKey.exactHash(registered("support", 3, Map.of("ticket", "42"))));
    }

    @Test
    void valuesThatOnlyDifferByDelimitersNeverShareAKey() {
        assertThat(CacheKey.exactHash(registered("support", 3, Map.of("a", "1;b=2"))))
                .isNotEqualTo(CacheKey.exactHash(registered("support", 3, Map.of("a", "1", "b", "2"))));
    }

    @Test
    void requestParametersAreStillPartOfTheKey() {
        var request = registered("support", 3, Map.of("order", "42"));

        assertThat(CacheKey.exactHash(request)).isNotEqualTo(CacheKey.exactHash(request.withModel("other")));
    }

    @Test
    void aTemplatedKeyDiffersFromTheUntemplatedKeyForTheSameText() {
        var plain = rendered("You are a support bot.", "Order 42");

        assertThat(CacheKey.exactHash(plain))
                .isNotEqualTo(CacheKey.exactHash(plain.withCacheTemplate(CacheTemplate.registered("support", 3, Map.of("order", "42")))));
    }

    @Test
    void semanticTextOfARegisteredPromptIsOnlyItsVariables() {
        var request = registered("support", 3, Map.of("order", "42", "name", "Ann"));

        assertThat(CacheKey.semanticText(request)).isEqualTo("name. Ann. order. 42");
    }

    @Test
    void slotTokensBindEachVariablesFactsToItsSlot() {
        var forward = registered("trip", 1, Map.of("from", "Paris", "to", "London"));
        var swapped = registered("trip", 1, Map.of("from", "London", "to", "Paris"));
        var paraphrased = registered("trip", 1, Map.of("from", "the city of Paris", "to", "London"));

        assertThat(CacheKey.slotTokens(forward)).isNotEqualTo(CacheKey.slotTokens(swapped));
        assertThat(CacheKey.slotTokens(forward)).isEqualTo(CacheKey.slotTokens(paraphrased));
        assertThat(CacheKey.slotTokens(forward)).noneMatch(token -> token.contains(","));
        assertThat(CacheKey.slotTokens(rendered("a", "b"))).isEmpty();
    }

    @Test
    void semanticTextOfAnUntemplatedRequestIsEveryMessage() {
        assertThat(CacheKey.semanticText(rendered("Be brief.", "What is 2+2?"))).isEqualTo("Be brief.. What is 2+2?");
    }

    @Test
    void templateTokenIdentifiesTemplateAndVersionWithoutCommas() {
        var v3 = CacheKey.templateToken(registered("support,bot", 3, Map.of()));
        var v4 = CacheKey.templateToken(registered("support,bot", 4, Map.of()));

        assertThat(v3).isPresent();
        assertThat(v3.get()).doesNotContain(",");
        assertThat(v3).isNotEqualTo(v4);
        assertThat(CacheKey.templateToken(rendered("a", "b"))).isEmpty();
    }

    @Test
    void aSystemPromptTemplateEmbedsOnlyTheNonSystemTurns() {
        var request = rendered("You are a long support template.", "Where is order 42?").withCacheTemplate(CacheTemplate.SYSTEM_PROMPT);

        assertThat(CacheKey.semanticText(request)).isEqualTo("Where is order 42?");
    }

    @Test
    void aSystemPromptTemplateIsIdentifiedByItsNormalisedSystemText() {
        var a = rendered("You are  a bot.", "Hi").withCacheTemplate(CacheTemplate.SYSTEM_PROMPT);
        var b = rendered("You are a bot.", "Hi").withCacheTemplate(CacheTemplate.SYSTEM_PROMPT);
        var edited = rendered("You are a cat.", "Hi").withCacheTemplate(CacheTemplate.SYSTEM_PROMPT);

        assertThat(CacheKey.templateToken(a)).isEqualTo(CacheKey.templateToken(b));
        assertThat(CacheKey.templateToken(a)).isNotEqualTo(CacheKey.templateToken(edited));
        assertThat(CacheKey.exactHash(a)).isEqualTo(CacheKey.exactHash(b));
        assertThat(CacheKey.exactHash(a)).isNotEqualTo(CacheKey.exactHash(edited));
    }

    @Test
    void aSystemPromptTemplateStillKeysOnTheUserTurn() {
        assertThat(CacheKey.exactHash(rendered("Bot.", "Order 42").withCacheTemplate(CacheTemplate.SYSTEM_PROMPT)))
                .isNotEqualTo(CacheKey.exactHash(rendered("Bot.", "Order 43").withCacheTemplate(CacheTemplate.SYSTEM_PROMPT)));
    }

    @Test
    void routingAndAttributionKeepTheTemplate() {
        var request = registered("support", 3, Map.of("order", "42"));

        assertThat(request.withModel("x").cacheTemplate()).isEqualTo(request.cacheTemplate());
        assertThat(request.withAttribution(new RequestAttribution("c", "f")).cacheTemplate()).isEqualTo(request.cacheTemplate());
        assertThat(request.withToolResultFlags(List.of("rule")).cacheTemplate()).isEqualTo(request.cacheTemplate());
        assertThat(request.withToolResultFlags(List.of("rule")).withCacheTemplate(null).toolResultFlags()).containsExactly("rule");
    }
}
