package com.example.support;

import static io.github.fobrado21.verdict4j.Checks.check;

import io.github.fobrado21.verdict4j.Case;
import io.github.fobrado21.verdict4j.PromptUnderTest;
import io.github.fobrado21.verdict4j.Verdict;
import io.github.fobrado21.verdict4j.junit.Baseline;
import io.github.fobrado21.verdict4j.junit.Candidate;
import io.github.fobrado21.verdict4j.junit.Cases;

/**
 * A model switch: can a smaller, cheaper model take over without hurting the answers? The test
 * fails only if the smaller model is confidently worse.
 *
 * <p>The stand-ins differ by two points, too little for 40 cases to settle. Over 900 seed pairs
 * the verdict was "can't tell yet" about 7 times in 8 and "worse" about 1 time in 8 (the small
 * model really is a little worse); the seeds used here give the common outcome. With a real model
 * the answers vary from run to run in the same way, which is why verdict4j reports an interval and
 * not just two averages.
 *
 * <p>"Can't tell yet" doesn't mean "safe to switch": the interval it prints still allows a drop of
 * several points. More cases narrow it.
 */
class ModelSwitchTest {

    @Baseline
    static PromptUnderTest largeModel() {
        return PromptUnderTest.fromResource("prompts/support-v2.txt", StandInModels.largeModel());
    }

    @Candidate
    static PromptUnderTest smallModel() {
        return PromptUnderTest.fromResource("prompts/support-v2.txt", StandInModels.smallModel());
    }

    @Cases(value = "cases/orders.jsonl", failOn = Verdict.WORSE)
    void repeatsTheOrderNumber(Case c, PromptUnderTest reply) {
        check(reply.run(c.input())).contains(c.expected("orderNumber"));
    }
}
