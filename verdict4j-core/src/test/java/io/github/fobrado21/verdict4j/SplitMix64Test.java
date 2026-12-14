package io.github.fobrado21.verdict4j;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class SplitMix64Test {

    @Test
    void matchesThePublishedFirstValueForSeedZero() {
        assertEquals(0xE220A8397B1DCDAFL, new SplitMix64(0).nextLong());
    }

    // SplittableRandom runs the same algorithm today, which makes it a handy cross-check.
    // If a future JDK changes it, delete this test; the published value above still holds.
    @ParameterizedTest
    @ValueSource(longs = {0, 1, 42, -1, Long.MIN_VALUE, Long.MAX_VALUE})
    void producesTheSameStreamAsSplittableRandom(long seed) {
        SplitMix64 ours = new SplitMix64(seed);
        SplittableRandom jdk = new SplittableRandom(seed);
        for (int i = 0; i < 1_000; i++) {
            assertEquals(jdk.nextLong(), ours.nextLong(), "value " + i);
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2, 7, 40, 1 << 20, Integer.MAX_VALUE})
    void nextIntStaysInRange(int bound) {
        SplitMix64 random = new SplitMix64(7);
        for (int i = 0; i < 10_000; i++) {
            int value = random.nextInt(bound);
            assertTrue(value >= 0 && value < bound, () -> value + " is outside [0, " + bound + ")");
        }
    }

    @Test
    void nextIntIsRoughlyUniform() {
        SplitMix64 random = new SplitMix64(11);
        int[] counts = new int[10];
        for (int i = 0; i < 100_000; i++) {
            counts[random.nextInt(10)]++;
        }
        // Expect 10,000 per bucket; 500 either way is more than five standard deviations.
        for (int bucket = 0; bucket < counts.length; bucket++) {
            int count = counts[bucket];
            assertTrue(Math.abs(count - 10_000) < 500, "bucket " + bucket + " got " + count);
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1})
    void rejectsBoundsBelowOne(int bound) {
        assertThrows(IllegalArgumentException.class, () -> new SplitMix64(1).nextInt(bound));
    }
}
