package example;

import io.github.fobrado21.verdict4j.Case;
import io.github.fobrado21.verdict4j.junit.Baseline;
import io.github.fobrado21.verdict4j.junit.Candidate;
import io.github.fobrado21.verdict4j.junit.Cases;
import io.github.fobrado21.verdict4j.Verdict;

class WorseTest {

    @Baseline
    static String before() {
        return "old";
    }

    @Candidate
    static String after() {
        return "new";
    }

    @Cases(value = "cases/orders.jsonl", runs = 2, failOn = Verdict.WORSE)
    void answers(Case c, String version) {
        if (version.equals("new")) {
            throw new AssertionError("the new version doesn't repeat the order number");
        }
    }
}
