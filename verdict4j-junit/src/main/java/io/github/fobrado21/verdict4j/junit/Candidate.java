package io.github.fobrado21.verdict4j.junit;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks the method that returns the candidate: the changed version you want a verdict on. Static
 * or not, with no parameters. Each test class with {@link Cases} methods needs exactly one.
 *
 * <p>Without a {@link Baseline}, and with the JUnit configuration parameter
 * {@code verdict4j.baseline.ref} set to a git ref such as {@code origin/main}, this method is called
 * twice: once as it is, and once with every file it reads through {@code PromptFile.read} or
 * {@code PromptUnderTest.fromResource} taken from that ref, which gives the baseline. If none of
 * those files changed since the ref, the test is skipped and makes no call. Read them inside this
 * method: a prompt read beforehand and kept in a field, or read only when the version is called,
 * is the same text in both versions.
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface Candidate {}
