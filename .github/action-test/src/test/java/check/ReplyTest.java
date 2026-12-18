package check;

import static io.github.fobrado21.verdict4j.Checks.check;

import io.github.fobrado21.verdict4j.Case;
import io.github.fobrado21.verdict4j.Model;
import io.github.fobrado21.verdict4j.PromptUnderTest;
import io.github.fobrado21.verdict4j.fake.FakeModel;
import io.github.fobrado21.verdict4j.junit.Candidate;
import io.github.fobrado21.verdict4j.junit.Cases;

/**
 * No baseline: the prompt is compared with itself on the pull request's base branch. Skipped when
 * the pull request doesn't change it; the workflow also edits it, so the comparison runs.
 */
class ReplyTest {

    // A stand-in that repeats the order number more often when the prompt asks for it.
    static final Model MODEL = FakeModel.of(11, request -> request.systemPrompt().contains("order number") ? 0.95 : 0.6);

    @Candidate
    static PromptUnderTest current() {
        return PromptUnderTest.fromResource("prompts/reply.txt", MODEL);
    }

    @Cases("cases/orders.jsonl")
    void repeatsTheOrderNumber(Case c, PromptUnderTest reply) {
        check(reply.run(c.input())).contains(FakeModel.RIGHT);
    }
}
