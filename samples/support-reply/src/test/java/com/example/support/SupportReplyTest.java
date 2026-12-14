package com.example.support;

import static io.github.fobrado21.verdict4j.Checks.check;

import io.github.fobrado21.verdict4j.Case;
import io.github.fobrado21.verdict4j.PromptUnderTest;
import io.github.fobrado21.verdict4j.Verdict;
import io.github.fobrado21.verdict4j.junit.Baseline;
import io.github.fobrado21.verdict4j.junit.Candidate;
import io.github.fobrado21.verdict4j.junit.Cases;

/** A prompt change: does asking the assistant to repeat the order number make it do so more often? */
class SupportReplyTest {

    @Baseline
    static PromptUnderTest currentPrompt() {
        return PromptUnderTest.fromResource("prompts/support-v1.txt", StandInModels.supportAssistant());
    }

    @Candidate
    static PromptUnderTest newPrompt() {
        return PromptUnderTest.fromResource("prompts/support-v2.txt", StandInModels.supportAssistant());
    }

    // This one insists on a confident improvement. By default the verdict is only reported.
    @Cases(value = "cases/orders.jsonl", failOn = {Verdict.WORSE, Verdict.CANT_TELL})
    void repeatsTheOrderNumber(Case c, PromptUnderTest reply) {
        check(reply.run(c.input())).contains(c.expected("orderNumber"));
    }
}
