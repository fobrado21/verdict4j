package check;

import static io.github.fobrado21.verdict4j.Checks.check;

import io.github.fobrado21.verdict4j.Case;
import io.github.fobrado21.verdict4j.PromptUnderTest;
import io.github.fobrado21.verdict4j.fake.FakeModel;
import io.github.fobrado21.verdict4j.junit.Baseline;
import io.github.fobrado21.verdict4j.junit.Candidate;
import io.github.fobrado21.verdict4j.junit.Cases;

/** An explicit baseline: compared on every run, whatever the pull request changed. */
class ModelSwitchTest {

    @Baseline
    static PromptUnderTest current() {
        return PromptUnderTest.of("Answer the customer.", FakeModel.of(21, 0.92));
    }

    @Candidate
    static PromptUnderTest smaller() {
        return PromptUnderTest.of("Answer the customer.", FakeModel.of(22, 0.90));
    }

    @Cases("cases/orders.jsonl")
    void repeatsTheOrderNumber(Case c, PromptUnderTest reply) {
        check(reply.run(c.input())).contains(FakeModel.RIGHT);
    }
}
