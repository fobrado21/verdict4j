# verdict4j

> *Is your prompt change better than a coin flip?*

Orientation for any Claude Code session on this project. Read this first. This file is public: it goes into the repo. Personal context lives in the session's private memory, never here.

## What this is

**verdict4j** is a Java library. It tells a team whether a change to an LLM feature is **really better, really worse, or not clear yet**, with evidence and with the cost.

LLMs give a different answer on every run, so two common checks prove nothing:
- **Trying a few examples.** You can be lucky.
- **Comparing two averages.** "4.10 before, 4.25 after" can be noise.

verdict4j runs the same cases before and after the change, repeats each run, and compares them statistically. It gives a verdict, and it shows what the change costs in money and latency.

**Who it is for:** Java teams that ship features built on LLMs, with Spring AI, LangChain4j or a plain SDK.

**When teams use it:**
1. **A prompt change:** "I rewrote it. Is it better or worse?"
2. **A model switch:** "Can we move to the cheaper model and keep the quality?" This saves the most money.
3. **A vendor update:** "The provider released a new model version. Did anything get worse?"
4. **A settings change:** temperature, reasoning on or off, more context.

**Positioning:** Tools that *evaluate* answers already exist: Dokimos, the Spring AI evaluators and promptfoo (JavaScript). verdict4j *decides between two versions*, and goes deep on that one job. It can work beside an evaluator.

## How it works

1. **Cases.** A dataset of real inputs (JSONL), versioned with the code.
2. **Repeated runs.** Each case runs N times on the baseline and N times on the candidate. This measures how much the model changes on its own.
3. **Checks:**
   - **Exact checks:** contains, matches, valid JSON, a field equals.
   - **An AI judge** with a rubric (a later phase). The judge is blind: it does not know which version wrote the answer.
4. **A paired comparison.** Each case is compared with itself, before and after, which removes most of the noise. The tool reports a confidence interval for the change ("between +2% and +8%"), not one number.
5. **The verdict:**
   - **better (confident):** the whole interval is above zero.
   - **worse (confident):** the whole interval is below zero.
   - **can't tell yet:** the interval crosses zero. A later phase also says how many more cases would settle it.
6. **The cost.** Tokens, money and latency, before and after.

### What a user writes (a design sketch, not a final API)

```java
@PromptTest(runs = 5)
class SupportReplyTest {

  @Prompt("prompts/support-reply.txt")
  PromptUnderTest reply;

  @Cases("cases/support.jsonl")
  void answersCorrectly(Case c) {
    var answer = reply.run(c.input());
    check(answer).contains(c.expected("orderNumber"));
  }
}
```

### What a user gets (a design sketch)

```
support-reply.txt   main → this branch
40 cases × 5 runs   model: <model id>

Order number correct   92% → 97%           ✅ better (confident)
Tone (1–5)             4.10 → 4.25         ⚪ can't tell yet
Cost per answer        $0.0021 → $0.0024   +14%
Latency (median)       1.8 s → 2.3 s       +0.5 s
```

## Decisions

| Decision | Value | Why |
|---|---|---|
| Language | Java | The users are Java teams. A JUnit extension and a Maven plugin run on the JVM. |
| Build JDK | 25 | The current LTS. |
| Bytecode target | **Java 17** (`maven.compiler.release=17`) | Many companies still run Java 17 or 21. A library that needs a newer Java cannot be used by them. Do not use APIs newer than 17 (no virtual threads). For parallel calls, use `java.net.http.HttpClient` async or an executor. |
| Build tool | Maven 3.10.3, pinned by the Maven wrapper (`mvnw`, with a checksum) | The usual tool with Spring. Users need no install. |
| CI | GitHub Actions, `./mvnw verify` on JDK 17 and 25, plus JDK 17 with Jackson 2.17.3 | 17 proves the code runs on the oldest Java we support; 25 is the release build. The Jackson job proves the oldest Jackson we support. |
| JSON | `jackson-core` 2.x, the streaming parser only, and core's only dependency. Core declares the newest version (`jackson.version`, now 2.23.1). The floor is **2.17.3**, what Spring Boot 3.3 managed, and CI tests it. | Strict, mature, with no dependencies and Java 8 bytecode. It is already in most users' projects: Spring Boot 3.5 manages 2.21.x, Boot 4.x still manages Jackson 2, and both official provider SDKs and LangChain4j depend on it. Rejected: `jackson-databind` (more than we need), Jackson 3 (a second Jackson for most users), Gson (lenient, and has a dependency), and our own parser (easy to get subtly wrong). |
| License | Apache-2.0 | Common for Java libraries, and it includes a patent grant. |
| Java package | `io.github.fobrado21.verdict4j` (also the `Automatic-Module-Name` of the core jar) | Matches the groupId. Every other module adds a suffix, e.g. `.fake` or `.openai`. Two jars must never share a package, because that breaks on the module path. |
| Modules | `verdict4j-core`, plus `verdict4j-fake` (a published fake model that depends on core) | Someone can try verdict4j without an API key. |
| Test framework (for users) | JUnit Jupiter (JUnit 5 and 6) | What Java teams use. |
| Hosting | None. $0 | It is a library: Maven Central, docs on GitHub Pages, runs in the user's own CI. |
| Maven groupId | `io.github.fobrado21` | Free, and verified through GitHub. Change it only if a domain is bought. |
| Open source | Yes, from the first commit | |

**Open decisions (ask the owner):**
- A small-sample correction for the interval: see the statistics rules below.
- Retries for failed model calls. Settle this before the first real provider. Today one failed call stops the comparison, so one timeout in 400 paid calls throws away the whole run. The official SDKs retry some errors on their own; check how when adding the provider.
- The first provider: the Anthropic official Java SDK, or the OpenAI official Java SDK. The OpenAI SDK can also reach local models through OpenAI-compatible servers.
- Where non-public code lives once the JUnit extension is its own module. Package-private (`RepeatedRuns`, `Scorer`) only works within core's package, so the shared code may need an `internal` package. Decide at the same time whether `CaseFile` stays public: the design sketch has users write `@Cases`, not call a loader.
- **Relocating (shading) `jackson-core` into core.** Settle this before the first provider module, which puts core and an SDK together. See the Jackson rule below.
  - For: users' Jackson is never touched.
  - Against: +600 KB, a shade setup, and we must release for every `jackson-core` security fix.
  - Not relocating means every release keeps `jackson.version` at or above what the SDKs ship.

## Architecture rules

- **The core stays light.** `verdict4j-core` has no Spring and no provider SDK. A library that brings large dependencies causes version conflicts in the user's project. Each dependency of the core needs a reason.
- **Jackson stays hidden.**
  - No Jackson type, exceptions included, appears in a public signature, so relocating or replacing it stays a build-only change.
  - Use only APIs that exist in the floor version (2.17.3). For example, `currentName()` (2.10+), not `getCurrentName()`.
  - **Maven's "nearest wins" rule:** in a plain Maven project with no BOM, core's `jackson-core` is closer than an SDK's, so it replaces the SDK's version. Even with core in test scope, it ends up on the compile classpath; this was checked with `anthropic-java` 3.21.0, where the shipped `jackson-core` moved from 2.19.4 to 2.23.1, under databind 2.19.4.
    - Jackson itself only recommends keeping versions consistent through `jackson-bom`; it promises nothing about mixing them.
    - One check passed: a databind 2.19.4 round-trip on core 2.23.1.
    - An older core under a newer databind is the riskier direction (untested). So core declares the newest version, and every release must keep `jackson.version` at or above what the provider SDKs ship.
    - Spring Boot users are not affected, because the BOM picks the version. Gradle keeps test dependencies out of production.
  - **The floor (2.17.3) is a judgment.** Every Spring Boot 3.x line is past open-source support, so it was chosen to cover Boot 3.3 and later.
    - Measured: core's tests also pass on 2.15.4 and 2.14.3 (Boot 3.0–3.2), except that one error message reports a column one higher.
    - Jackson's built-in nesting limit (`StreamReadConstraints`) arrived in 2.15. If the floor ever goes below that, the "valid JSON" check must cap the depth itself.
- **Case files** are JSON Lines, read by `CaseFile.read(InputStream, source)`. Finding files on disk or on the classpath belongs to the JUnit extension.
  - Format: one object per line, UTF-8 (a leading BOM and CRLF are fine), blank lines skipped.
  - Keys, in any order:
    - `id`: a required non-empty string, unique within the file.
    - `input`: a required string.
    - `expected`: an optional object whose values are strings, numbers or booleans.
  - Expected values are kept as the text written: "3.50" stays "3.50", and checks decide how to compare numbers. So `3` and `"3"` load as the same value, and so do `true` and `"true"`.
  - Strict on purpose: an unknown key, a key given twice, more than one object on a line, or invalid UTF-8 is an error that names the file and the line. A misspelt `expected` must never load silently. Jackson's location noise ("Source: REDACTED") is rewritten as a plain column.
  - Widening the format later keeps old files valid, for example letting `input` take an object or `expected` take nested values. The Java API would not stretch the same way: `Case.expected()` returns `Map<String, String>`, so nested values would need a new accessor.
  - The id is the case's identity. Phase 3 pairs cases across branches by id, never by line position.
- **Providers are separate modules** behind one small `Model` interface in the core, for example `verdict4j-anthropic` and `verdict4j-openai`. Use only official, documented SDKs and APIs.
  - The interface is `ModelResponse generate(ModelRequest)`, with one blocking call. A request holds a system prompt and one user message.
  - `ModelRequest` and `ModelResponse` are final classes built with `of(...)`, not records, so fields such as token counts can be added in Phase 2 without breaking providers already compiled against them.
  - Implementations must be thread-safe.
- **No unit test calls the network.**
- **A fake model** gives answers with controlled noise. It is `FakeModel` in the published module `verdict4j-fake` (package `io.github.fobrado21.verdict4j.fake`), so users can try verdict4j without an API key.
  - Each request has a pass rate, which plays the part of case difficulty.
  - An answer depends only on the seed, the request and how many times that request was asked, never on call order.
  - The baseline and candidate get different seeds, so their run noise is independent, and the same pass-rate function, so they share difficulty. One fake given two system prompts also gets independent noise. If the sides shared noise, a no-change comparison would almost never call a winner.
  - The public surface is only the `of(...)` factories and `generate`, because the module is published and that surface is a commitment. A golden test pins the answers for one seed, since examples will print them.
  - The fake depends on core, so **core's own tests must not use it**: Maven rejects a dependency cycle even in test scope. Core tests use lambdas (`Model` and `Scorer` are functional interfaces) and seeded `java.util.Random` noise. The fake is tested and calibrated in its own module, through public API only.
- **Repeated runs** (`RepeatedRuns`, package-private until the JUnit extension shows what users call):
  - Every case runs N times on each side, and the scores are averaged per case.
  - Runs alternate baseline, candidate, baseline, …, so drift during a session hits both sides alike.
  - The runner is sequential for now; it will get an executor when a real provider needs one.
  - **A failed run stops the whole comparison** (`RunFailedException`). It is never scored 0 and never dropped from one side only; either would bias the result. Retries are an open option.
- **Calls to real models are opt-in.** They run only with an explicit flag and a budget cap, and the API keys come from environment variables. Never commit a key.
- **The statistics are code that others will trust.**
  - Phase 1 uses a paired bootstrap over cases. It resamples whole cases and keeps the before and after of each case together. It reports a percentile 95% interval and uses a seeded random generator, so a run can be reproduced.
  - Validate the statistics by **calibration** over many seeded simulations, not by single examples.
    - **Zero change:** a 95% interval still gives a "confident" verdict about 5% of the time. That is correct behaviour, so a test that expects "can't tell" for one zero-change example would be flaky. Instead, simulate many datasets with no real change and check that the rate of confident verdicts is close to 5%.
    - **Large change:** the verdict is confident in nearly all simulations.
    - **Seeds:** the same seed always gives the same result.
  - How it is built (`PairedBootstrap`):
    - Defaults: 10,000 resamples, a 95% level and seed 42.
    - Percentiles use linear interpolation (R type 7, NumPy's default).
    - The differences are sorted before resampling, so the order of the cases does not change the result.
    - The random generator is our own SplitMix64, not a JDK class, so a seed gives the same numbers on every JDK. A golden test pins one exact interval, and CI runs it on 17 and 25. Changing that value breaks the reproduction of old results, so it needs a deliberate decision.
    - Verdicts use strict inequalities: an interval that only touches zero is "can't tell".
  - **The minimum is 10 cases** (`PairedBootstrap.MIN_CASES`, package-private while this is open).
    - A percentile interval runs narrow with few cases.
    - Measured with no real change, 2,000 simulations per run, five master seeds, and each simulation with its own bootstrap seed. This is the share of runs where a 95% interval called a winner:

      | Cases | Spread pass rates | Pass rates near 100% | 1–5 scores |
      |---|---|---|---|
      | 10 | 9.3–9.8% | 5.1–5.6% | 8.5–10.4% |
      | 20 | 6.8–8.0% | 5.8–7.1% | 7.1–8.2% |
      | 40 | 6.0–6.5% | 6.0–6.8% | 5.1–6.6% |
      | 200 | 4.8–5.2% | 4.6–5.4% | 4.5–6.2% |

    - An earlier single-seed run at 5 cases gave 13–16%, so fewer than 10 cases are refused.
    - Correcting for small samples (for example bootstrap-t, or an expanded percentile) is an open option.
  - The calibration tests:
    - The no-change and coverage tests use 200 cases, where 5% should hold. Their bands are about ±3 standard errors and were set before the results were seen. Every simulation gets its own bootstrap seed; one shared seed would give every dataset the same resampling plan.
    - On five master seeds, every check stayed in its band. Coverage was 93.8–95.6%. Big changes were called in the right direction at least 98.1% of the time, and never in the wrong direction.
    - Longer paths are calibrated too, on five master seeds each:
      - Seeded scorers, then `RepeatedRuns`, then the bootstrap (in core). With no change at 200 cases: 4.4–5.8%.
      - The fake model, then averaged runs, then the bootstrap (in `verdict4j-fake`). Two fakes with no change: 5.0–5.8%. One fake with two prompts: 5.3–6.0%.
      - On every path, a big gain at 40 cases was called better at least 99.4% of the time and never worse.
- **The public API stays small.** Everything not meant for users is package-private or in an `internal` package.

## Phases

| Phase | Scope |
|---|---|
| **1. Core** (now) | The case dataset (JSONL); repeated runs; exact checks; the paired bootstrap comparison and the verdict; a console and Markdown report; the JUnit extension; the fake model; one real provider. |
| 2. Judge + cost | The blind AI judge with a measure of its reliability (score the same answer twice); tokens, cost and latency; a response cache, so the baseline is not paid for twice. |
| 3. CI | A Maven plugin that takes the baseline from a git branch; a GitHub Action that posts the comparison on the pull request. |
| 4. Smart runs | Estimate how many cases settle an unclear result; stop early when the result is confident; a budget cap. |
| 5. Reach | More providers; adapters for Spring AI and LangChain4j; a Gradle plugin. |
| 6. History | Quality, cost and latency over time, on a static HTML dashboard. |

**Phase 1 is done when:**
- `./mvnw verify` passes on a clean machine with JDK 25.
- The jars target Java 17.
- A sample project in the repo runs a before/after comparison against the fake model and prints a verdict.
- The calibration tests for the statistics pass.
- The README explains the idea, a quick start and the verdict in plain words.

## How to work here

- **A test defines "done"** before the code. Tests ship with the change.
- **Code, comments, commits and docs are in English.**
- **Write like a person, and keep it short.** Comments explain why, not what the code already says. No filler in comments, commit messages or docs.
- When a decision is made, update this file in the same change.
