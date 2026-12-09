package com.aether.gateway.core.domain.experiment;

import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class ShadowJudgeTest {

    @Test
    void readsTheFirstScoreBetweenOneAndTen() {
        assertThat(ShadowJudge.parseScore("8")).contains(8);
        assertThat(ShadowJudge.parseScore("Score: 10/10")).contains(10);
        assertThat(ShadowJudge.parseScore(" 1 ")).contains(1);
    }

    @Test
    void anAnswerWithoutAValidScoreIsUnscored() {
        assertThat(ShadowJudge.parseScore("great answer")).isEqualTo(Optional.empty());
        assertThat(ShadowJudge.parseScore("0")).isEmpty();
        assertThat(ShadowJudge.parseScore("11")).isEmpty();
        assertThat(ShadowJudge.parseScore(null)).isEmpty();
    }

    @Test
    void theQuestionShowsTheUserRequestAndBothAnswers() {
        var question = ShadowJudge.question("judge", "What is 2+2?", "4", "four");

        assertThat(question.model()).isEqualTo("judge");
        assertThat(question.messages().getFirst().role()).isEqualTo("system");
        assertThat(question.messages().getLast().content()).contains("What is 2+2?", "4", "four");
    }
}
