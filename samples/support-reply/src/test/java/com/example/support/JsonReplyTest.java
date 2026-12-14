package com.example.support;

import static io.github.fobrado21.verdict4j.Checks.check;

import io.github.fobrado21.verdict4j.Case;
import io.github.fobrado21.verdict4j.PromptUnderTest;
import io.github.fobrado21.verdict4j.junit.Baseline;
import io.github.fobrado21.verdict4j.junit.Candidate;
import io.github.fobrado21.verdict4j.junit.Cases;

/**
 * A prompt fix for a format problem. Models like to wrap JSON in a markdown code block, and the code
 * that reads the reply then fails. Does saying "no code fences" help?
 */
class JsonReplyTest {

    @Baseline
    static PromptUnderTest currentPrompt() {
        return PromptUnderTest.fromResource("prompts/json-v1.txt", StandInModels.jsonAssistant());
    }

    @Candidate
    static PromptUnderTest newPrompt() {
        return PromptUnderTest.fromResource("prompts/json-v2.txt", StandInModels.jsonAssistant());
    }

    @Cases("cases/orders.jsonl")
    void repliesWithJsonForTheRightOrder(Case c, PromptUnderTest reply) {
        check(reply.run(c.input()))
                .isValidJson()
                .hasJsonField("/orderNumber", c.expected("orderNumber"));
    }
}
