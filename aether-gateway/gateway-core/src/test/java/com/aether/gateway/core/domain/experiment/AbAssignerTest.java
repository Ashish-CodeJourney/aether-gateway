package com.aether.gateway.core.domain.experiment;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AbAssignerTest {

    private static AbPolicy policy(int controlWeight, int candidateWeight, AbStickiness stickiness) {
        return new AbPolicy(List.of(
                new AbArm("control", "chat-v1", controlWeight),
                new AbArm("candidate", "chat-v2", candidateWeight)), stickiness);
    }

    @Test
    void theSameStickyValueAlwaysGetsTheSameArm() {
        AbPolicy split = policy(50, 50, AbStickiness.KEY);

        AbArm first = AbAssigner.assign(split, "chat", "key-123");

        IntStream.range(0, 20).forEach(i -> assertThat(AbAssigner.assign(split, "chat", "key-123")).isEqualTo(first));
    }

    @Test
    void trafficIsSplitRoughlyByWeight() {
        AbPolicy split = policy(90, 10, AbStickiness.KEY);

        Map<String, Long> counts = IntStream.range(0, 10_000)
                .mapToObj(i -> AbAssigner.assign(split, "chat", "key-" + i).name())
                .collect(Collectors.groupingBy(Function.identity(), Collectors.counting()));

        assertThat(counts.get("candidate")).isBetween(800L, 1200L);
        assertThat(counts.get("control")).isBetween(8800L, 9200L);
    }

    @Test
    void aZeroWeightArmNeverReceivesTraffic() {
        AbPolicy split = policy(100, 0, AbStickiness.KEY);

        assertThat(IntStream.range(0, 1000).mapToObj(i -> AbAssigner.assign(split, "chat", "k" + i).name()))
                .containsOnly("control");
    }

    @Test
    void differentRoutesShuffleTheSameValueIndependently() {
        AbPolicy split = policy(50, 50, AbStickiness.KEY);

        long differing = IntStream.range(0, 1000)
                .filter(i -> !AbAssigner.assign(split, "chat", "k" + i).equals(AbAssigner.assign(split, "summarise", "k" + i)))
                .count();

        assertThat(differing).isBetween(350L, 650L);
    }

    @Test
    void sessionStickinessPrefersTheSessionAndFallsBackToTheKey() {
        assertThat(AbStickiness.SESSION.stickyValue(Optional.of("sess-1"), "key-1")).isEqualTo("session:sess-1");
        assertThat(AbStickiness.SESSION.stickyValue(Optional.empty(), "key-1")).isEqualTo("key:key-1");
        assertThat(AbStickiness.KEY.stickyValue(Optional.of("sess-1"), "key-1")).isEqualTo("key:key-1");
    }

    @Test
    void aPolicyNeedsTwoArmsWithUniqueNamesAndSomeWeight() {
        assertThatThrownBy(() -> new AbPolicy(List.of(new AbArm("a", "r1", 1)), AbStickiness.KEY))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AbPolicy(List.of(new AbArm("a", "r1", 1), new AbArm("a", "r2", 1)), AbStickiness.KEY))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> policy(0, 0, AbStickiness.KEY)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AbArm("a", "r1", -1)).isInstanceOf(IllegalArgumentException.class);
    }
}
