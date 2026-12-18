package example;

import io.github.fobrado21.verdict4j.Case;
import io.github.fobrado21.verdict4j.junit.Baseline;
import io.github.fobrado21.verdict4j.junit.Candidate;
import io.github.fobrado21.verdict4j.junit.Cases;
import org.junit.jupiter.api.Assumptions;

class SkippedTest {

    @Baseline
    static String before() {
        return "old";
    }

    @Candidate
    static String after() {
        return "new";
    }

    @Cases(value = "cases/orders.jsonl", runs = 2)
    void answers(Case c, String version) {
        Assumptions.assumeTrue(false, "no API key");
    }
}
