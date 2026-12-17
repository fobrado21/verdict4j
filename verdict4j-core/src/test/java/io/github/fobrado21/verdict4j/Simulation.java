package io.github.fobrado21.verdict4j;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * Seeded fake data for the calibration tests. Every case gets its own difficulty and every run
 * adds noise on top, which is roughly how real LLM output behaves.
 *
 * <p>Uses {@link Random} because the spec fixes its algorithm, so the data is the same on every JDK.
 */
final class Simulation {

    /** One simulated dataset: a baseline and a candidate score per case. */
    record Dataset(double[] baseline, double[] candidate) {}

    private Simulation() {}

    /**
     * Pass/fail checks. Each case passes at its own rate, drawn from [minRate, maxRate], and the
     * candidate passes at that rate plus {@code shift}. A case's score is the share of runs that passed.
     */
    static Dataset passFail(Random random, int cases, int runs, double minRate, double maxRate, double shift) {
        if (minRate + shift < 0 || maxRate + shift > 1) {
            throw new IllegalArgumentException("shifted pass rates must stay within [0, 1]");
        }
        double[] baseline = new double[cases];
        double[] candidate = new double[cases];
        for (int i = 0; i < cases; i++) {
            double rate = minRate + (maxRate - minRate) * random.nextDouble();
            baseline[i] = shareOfRunsPassed(random, runs, rate);
            candidate[i] = shareOfRunsPassed(random, runs, rate + shift);
        }
        return new Dataset(baseline, candidate);
    }

    /**
     * Scores on a 1-5 style scale. Each case has its own mean (some inputs are just harder), each
     * run adds noise, and the candidate adds {@code shift} to every case.
     */
    static Dataset scores(Random random, int cases, int runs, double shift) {
        double[] baseline = new double[cases];
        double[] candidate = new double[cases];
        for (int i = 0; i < cases; i++) {
            double caseMean = 3.5 + 0.6 * random.nextGaussian();
            baseline[i] = meanOfRuns(random, runs, caseMean);
            candidate[i] = meanOfRuns(random, runs, caseMean + shift);
        }
        return new Dataset(baseline, candidate);
    }

    /**
     * Costs or latencies, always positive and skewed, with a few cases far above the rest. Each
     * case's typical value is log-normal with sigma 1 (one case in 20 is about 5 times the median),
     * each run varies around it by sigma 0.3, and 1 run in 50 is 5 times higher, as when a server
     * stalls. The candidate multiplies every case by {@code factor}.
     */
    static Dataset heavySkew(Random random, int cases, int runs, double factor) {
        return skewed(random, cases, runs, factor, 1.0, 0.3, 0.02, 5);
    }

    /** Like {@link #heavySkew}, milder: cases spread by sigma 0.5, runs by 0.2, 1 run in 100 3 times higher. */
    static Dataset moderateSkew(Random random, int cases, int runs, double factor) {
        return skewed(random, cases, runs, factor, 0.5, 0.2, 0.01, 3);
    }

    private static Dataset skewed(Random random, int cases, int runs, double factor,
            double caseSigma, double runSigma, double stallRate, double stall) {
        double[] baseline = new double[cases];
        double[] candidate = new double[cases];
        for (int i = 0; i < cases; i++) {
            double typical = Math.exp(caseSigma * random.nextGaussian());
            baseline[i] = meanOfSkewedRuns(random, runs, typical, runSigma, stallRate, stall);
            candidate[i] = meanOfSkewedRuns(random, runs, typical * factor, runSigma, stallRate, stall);
        }
        return new Dataset(baseline, candidate);
    }

    private static double meanOfSkewedRuns(Random random, int runs, double typical,
            double runSigma, double stallRate, double stall) {
        double sum = 0;
        for (int run = 0; run < runs; run++) {
            double factor = random.nextDouble() < stallRate ? stall : 1;
            sum += typical * Math.exp(runSigma * random.nextGaussian()) * factor;
        }
        return sum / runs;
    }

    /**
     * Judge-like scores with no change: whole numbers from 1 to 5, piled near the top. Each case has
     * its own quality (some answers are just better), each run adds noise, and scores are rounded
     * and capped, so there are ties and a ceiling. Scored through {@link Experiment#compareScores};
     * each side has its own noise.
     */
    static Dataset wholeScoresThroughExperiment(Random random, int cases, int runs) {
        double[] quality = new double[cases];
        List<Case> caseList = new ArrayList<>();
        for (int i = 0; i < cases; i++) {
            quality[i] = 4.2 + 0.6 * random.nextGaussian();
            caseList.add(Case.of(String.valueOf(i), "", Map.of()));
        }
        Random baselineNoise = new Random(random.nextLong());
        Random candidateNoise = new Random(random.nextLong());
        // The comparison's own interval isn't used here, so keep it cheap.
        ExperimentResult result = Experiment.of(caseList).withRuns(runs)
                .withBootstrap(new PairedBootstrap().withResamples(1_000))
                .compareScores("baseline", "candidate", (c, side) -> {
                    Random noise = side.equals("baseline") ? baselineNoise : candidateNoise;
                    double score = Math.round(quality[Integer.parseInt(c.id())] + 0.8 * noise.nextGaussian());
                    return Math.max(1, Math.min(5, score));
                });
        double[] baseline = result.cases().stream().mapToDouble(CaseResult::baselineMean).toArray();
        double[] candidate = result.cases().stream().mapToDouble(CaseResult::candidateMean).toArray();
        return new Dataset(baseline, candidate);
    }

    /**
     * A judged comparison with no change. Each case's answers have a quality around the case's own
     * (some questions are harder), which varies by run; a fake judge reads it, adds noise of its own,
     * and replies like a model ("...\nScore: 4"), so Judge's prompt, parser and second scoring all
     * run. Each side has its own answer noise.
     */
    static Dataset judgedThroughExperiment(Random random, int cases, int runs) {
        double[] quality = new double[cases];
        List<Case> caseList = new ArrayList<>();
        for (int i = 0; i < cases; i++) {
            quality[i] = 4.2 + 0.6 * random.nextGaussian();
            caseList.add(Case.of(String.valueOf(i), String.valueOf(i), Map.of()));
        }
        Random baselineNoise = new Random(random.nextLong());
        Random candidateNoise = new Random(random.nextLong());
        Random judgeNoise = new Random(random.nextLong());
        Model judgeModel = request -> {
            String answer = request.userMessage().substring(request.userMessage().lastIndexOf('\n') + 1);
            double seen = Double.parseDouble(answer.substring("quality ".length())) + 0.4 * judgeNoise.nextGaussian();
            return ModelResponse.of("The answer is mostly right.\nScore: " + Math.max(1, Math.min(5, Math.round(seen))));
        };
        Judge judge = Judge.of(judgeModel, "The answer is right and complete.");
        PromptUnderTest baseline = PromptUnderTest.of("", request -> ModelResponse.of("quality "
                + (quality[Integer.parseInt(request.userMessage())] + 0.5 * baselineNoise.nextGaussian())));
        PromptUnderTest candidate = PromptUnderTest.of("", request -> ModelResponse.of("quality "
                + (quality[Integer.parseInt(request.userMessage())] + 0.5 * candidateNoise.nextGaussian())));
        ExperimentResult result = Experiment.of(caseList).withRuns(runs)
                .withBootstrap(new PairedBootstrap().withResamples(1_000))
                .compareScores(baseline, candidate, (c, version) -> judge.score(c.input(), version.run(c.input())));
        double[] baselineMeans = result.cases().stream().mapToDouble(CaseResult::baselineMean).toArray();
        double[] candidateMeans = result.cases().stream().mapToDouble(CaseResult::candidateMean).toArray();
        return new Dataset(baselineMeans, candidateMeans);
    }

    private static double shareOfRunsPassed(Random random, int runs, double rate) {
        int passed = 0;
        for (int run = 0; run < runs; run++) {
            if (random.nextDouble() < rate) {
                passed++;
            }
        }
        return (double) passed / runs;
    }

    private static double meanOfRuns(Random random, int runs, double caseMean) {
        double sum = 0;
        for (int run = 0; run < runs; run++) {
            sum += caseMean + 0.5 * random.nextGaussian();
        }
        return sum / runs;
    }
}
