package io.github.fobrado21.verdict4j.junit;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks the method that returns the baseline: the version the candidate is compared against,
 * usually what runs in production today. Static or not, with no parameters. Each test class with
 * {@link Cases} methods needs exactly one.
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface Baseline {}
