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

### What a user writes (the real API)

```java
class SupportReplyTest {

  static final Model MODEL = FakeModel.of(1, 0.9); // or a real provider

  @Baseline
  static PromptUnderTest before() { return PromptUnderTest.fromResource("prompts/support-v1.txt", MODEL); }

  @Candidate
  static PromptUnderTest after() { return PromptUnderTest.fromResource("prompts/support-v2.txt", MODEL); }

  @Cases("cases/support.jsonl")            // runs = 5 by default
  void answersWithTheOrderNumber(Case c, PromptUnderTest reply) {
    check(reply.run(c.input())).contains(c.expected("orderNumber"));
  }
}
```

- Without JUnit, the same comparison is `Experiment.of(cases).compare(before(), after(), (c, reply) -> ...)`.
- **One method is one metric.** From 0.2.0, the methods of one test run share a response cache, so a second metric over the same versions makes no calls (see the cache rules below). In 0.1.0 each method ran both sides again.

### What a user gets (today)

The sample's prompt change, on stand-in models with made-up prices (0.3.0, the same as 0.2.0):

```
verdict4j: SupportReplyTest.repeatsTheOrderNumber
  40 cases, 5 runs each
  baseline   59.5% of runs passed
  candidate  94.0% of runs passed
  change     +34.5 points, 95% interval +27.0 to +41.5
  verdict    better
  tokens in  40 -> 62 per answer, +57%, 95% interval +57% to +58%
  tokens out 18 -> 18 per answer, +0.0%
  cost       $0.00022 -> $0.00027 per answer, +20%
  spent      $0.098 on 400 answers
```

Plus a Markdown report of the whole run, latency with a real model, a `cache` line when answers were replayed, and with a judge, how consistent it was. From 0.3.0: a prompt compared with itself on the pull request's base branch, one report across test JVMs with a line per comparison in the build log, a gate on the verdicts you choose, and the verdicts in a pull request comment.

## Decisions

| Decision | Value | Why |
|---|---|---|
| Language | Java | The users are Java teams. A JUnit extension and a Maven plugin run on the JVM. |
| Build JDK | 25 | The current LTS. |
| Bytecode target | **Java 17** (`maven.compiler.release=17`) | Many companies still run Java 17 or 21. A library that needs a newer Java cannot be used by them. Do not use APIs newer than 17 (no virtual threads). For parallel calls, use `java.net.http.HttpClient` async or an executor. |
| Build tool | Maven 3.10.3, pinned by the Maven wrapper (`mvnw`, with a checksum) | The usual tool with Spring. Users need no install. |
| CI | GitHub Actions: `./mvnw install`, the OpenAI module's tests rerun on another SDK without recompiling, then the sample on the version just built (its POM names the last release), in two test JVMs with `failOn=worse` for the Maven plugin the sample declares. A second workflow, Actions, runs the GitHub actions on pull requests that touch them or what they read (see their rules). Jobs: JDK 17 with JUnit 5.10.5 and OpenAI SDK 3.0.0; JDK 25 with JUnit 5.10.5 and SDK 5.4.0; JDK 25 with JUnit 6.1.3 and SDK 5.4.0. | 17 proves the code runs on the oldest Java we support; 25 is the release build. The JUnit and SDK versions prove the oldest and the newest we support. |
| JUnit | The floor is **5.10.5** (what Spring Boot 3.3 manages), set by `junit.version`. Everything compiles and tests against it, so the extension can't use newer API; CI also runs on JUnit 6. `verdict4j-junit` has `junit-jupiter-api` as `provided`. | Anyone using the extension already has JUnit, so we never change its version. Checked: a consumer on JUnit 5.11.4 with no BOM keeps 5.11.4. Also checked: a Spring Boot 4.1.3 project on Java 25 (JUnit 6.0.3, Jackson 3) runs a `@Cases` test inside `@SpringBootTest`, with the model as an injected bean. The floor is a judgment, matching the Spring Boot 3.3+ line drawn before. Don't raise `junit.version` casually. |
| Dependencies | **`verdict4j-core` has zero runtime dependencies.** An enforcer rule (`bannedDependencies` in core's POM) fails the build if one appears. | A test library must not change the user's production classpath. With `jackson-core` as a dependency it did: in a plain Maven project, even from test scope, it replaced an SDK's `jackson-core` 2.19.4 with 2.23.1 (measured). |
| JSON | Our own strict parser (`Json`, package-private in core). `jackson-core` is a test-only dependency, used to cross-check it. | Our need is small and the grammar never changes. Big libraries keep third-party code off the user's classpath by relocating it inside their own jar (checked in the jars): JUnit Params (a CSV reader), ArchUnit (Guava, ASM), Testcontainers (Jackson, Guava, BouncyCastle) and the AWS SDK (jackson-core). We reach the same goal by writing one small parser instead. The cost: its bugs and security fixes are ours. Relocating Jackson would have cost a shade setup for a multi-release jar, a shipped jar the reactor tests don't run, and a release for every Jackson security fix. Rejected as well: a plain `jackson-core` dependency (the classpath problem above), Jackson 3 and Gson. |
| License | Apache-2.0 | Common for Java libraries, and it includes a patent grant. |
| Java package | `io.github.fobrado21.verdict4j` (also the `Automatic-Module-Name` of the core jar) | Matches the groupId. Every other module adds a suffix, e.g. `.fake` or `.openai`. Two jars must never share a package, because that breaks on the module path. |
| Modules | `verdict4j-bom`, `verdict4j-core`, `verdict4j-fake` (a published fake model), `verdict4j-junit` (the JUnit Jupiter extension), `verdict4j-openai` (the first provider) and `verdict4j-maven-plugin` (from 0.3.0). The last four depend on core. | The fake lets someone try verdict4j without an API key. |
| First provider | **OpenAI**, through the official OpenAI Java SDK (decided by the owner on 2026-12-14). Anthropic comes next, as its own module. | It also reaches OpenAI-compatible servers, local models included, so real runs can cost nothing. |
| Retries | **verdict4j doesn't retry** (decided by the owner on 2026-12-14). A provider relies on its SDK's retries, and a call that still fails stops the comparison. The docs show client settings for long runs: more retries and a 2-minute timeout. | The OpenAI SDK retries twice by default, with backoff, on timeouts, connection errors and HTTP 408, 409, 429 and 5xx; its default timeout is 1 minute to connect and 10 minutes per request (both read from its bytecode). A second retry layer would multiply waits. The cost: once the SDK gives up, every paid call so far is lost. With the disk cache (`verdict4j.cache=disk`, from 0.2.0), a rerun costs only the calls that never finished, except a judge's, which aren't kept yet; the in-memory cache lasts a single test run. |
| Setup for users | Import `verdict4j-bom` once, then add modules without versions | As JUnit, Jackson and Testcontainers do. The BOM has no parent, so importing it brings none of our own versions (such as JUnit) into the user's build. |
| Non-API code | Package-private while only one module uses it. If another verdict4j module needs it, it goes into `io.github.fobrado21.verdict4j.internal`: public, but with no compatibility promise and left out of the Javadoc. Code there can't reach the core package's package-private parts, so `internal.Results` is a front: `ResultFiles` in the core package registers itself with it as it loads (`Class.forName` makes sure it has), as the JDK's `SharedSecrets` do. | Users only see what they should use, and modules can still share code. The first shared code, results files, needs `Json` and the report's rendering; moving those into `internal` would have made them public for the sake of one class. |
| Baseline in CI | **The base branch's files, in one run** (decided by the owner on 2026-12-16). A test with a `@Candidate` and no `@Baseline` is compared with itself built from the prompt files at a git ref (`verdict4j.baseline.ref`); a comparison whose files didn't change is skipped. Rejected: two full runs, one per branch, paired by case id. | The same check scores both sides, in one paired, interleaved run that the calibration already covers. In two runs a pull request that loosens a check reads "better", latency across the runs can't be compared, and each stored base result is a kept baseline with its clustered false calls. Skipping unchanged comparisons means a pull request that doesn't touch a prompt costs nothing and can't raise a false alarm. The cost: a change in code, not in files, needs an explicit `@Baseline`. No precedent decided it: promptfoo's action evaluates only the current checkout, size-limit-action rebuilds the base in the same job, github-action-benchmark compares with results stored from main and has no pull request support (read 2026-12-16). |
| Phase 3 scope | **The GitHub Action lives in this repository; a Maven plugin is built in Phase 3** (both decided by the owner on 2026-12-16; we had recommended deferring the plugin). | The Action is versioned and tested with the library, at the cost of no Marketplace listing, which needs an action at the root of its own repository. The plugin gathers every test JVM's results into one report and gives a build-wide gate; the baseline itself doesn't need it. |
| Verdict in JUnit | **Reported, not enforced, by default** (`@Cases(failOn = {})`, decided by the owner on 2026-12-13). `failOn = Verdict.WORSE` opts in. | With no real change, about 1 method in 30 at 40 cases still comes out "worse". With 20 such methods, about 45% of unchanged CI runs would go red, and a rerun often passes. The cost: by default, no regression turns the build red, and the verdict is only in the log. The build-wide gate is the Maven plugin's `failOn` (next row). |
| The Maven plugin's gate | **Off unless `failOn` names verdicts**, as in JUnit (decided by the owner on 2026-12-17, shown the measurement below); a run-wide `verdict4j.level` for teams with many comparisons. | Measured before it was promised (see the plugin's rules): a prompt change with no real effect, read by 10 comparisons, turns the build red 16–29% of the time at the 95% level, 4–8% at 99%. A pull request that changes no prompt can't go red, since unchanged comparisons are skipped. On by default, a team adding the plugin for its report would get those false alarms without having asked. |
| Core without JUnit | Core's API (`Experiment`, `CaseFile`, `Checks`, `Model`, …) works on its own. The JUnit extension is a thin layer over `Experiment`. | Teams on TestNG, Spock or a plain `main` can use it too. |
| Test framework (for users) | JUnit Jupiter (JUnit 5 and 6) | What Java teams use. |
| API compatibility | From 0.1.0 on, `japicmp-maven-plugin` compares each jar's public API with the release named by `verdict4j.api.baseline` (downloaded from Maven Central) and fails `verify` on any binary or source incompatible change. Packages named `internal` are left out. | Users upgrade a library without recompiling their tests. Adding is fine (a new default method on `Model` passed); breaking fails with the element and the kind of change (making `PromptUnderTest.systemPrompt()` package-private gave `METHOD_LESS_ACCESSIBLE`). The `internal` exclusion was proven on a throwaway project: a removed internal method passed, a removed public one still failed. `Comparison` and `ConfidenceInterval` are public records, so their components are frozen; new results go on new accessors of the final classes. A deliberate break needs the owner's decision first, then an `<exclude>` for that element with the reason. |
| Releases | Maven Central through the Central Portal (`central-publishing-maven-plugin`), from the Release workflow, run by hand from a tag. It uploads with `autoPublish=false`, so the owner clicks Publish on the Portal. Steps in `RELEASING.md`. | A Central release can never be changed or removed, so a person looks before it's public. The workflow refuses a snapshot or a tag that doesn't name the POMs' version. Run on Linux: on Windows the plugin zips the bundle with backslash paths (seen in the dry run). |
| Signing | `maven-gpg-plugin` with the pure-Java `bc` signer and `bestPractices`, reading `MAVEN_GPG_KEY` and `MAVEN_GPG_PASSPHRASE` from repository secrets. One primary key that signs, no subkeys. | No GnuPG in CI, and a passphrase in a POM or settings.xml fails the build. Central verifies only against a primary key. No key or token ever passes through a Claude session: the owner makes them and stores them as secrets. |
| Hosting | None. $0 | It is a library: Maven Central, docs on GitHub Pages, runs in the user's own CI. |
| Maven groupId | `io.github.fobrado21` | Free, and verified through GitHub. Change it only if a domain is bought. |
| Open source | Yes, from the first commit | |
| A guest in the user's build | **verdict4j fails a test or a build only for what the user asked it to judge, or a setup mistake; trouble with its own bookkeeping is a warning.** A test fails for a verdict in `failOn`, every run failing, a run that couldn't happen, or a configuration mistake. A report, results file or cache file that can't be written, or a results entry that can't be built, never changes a test's outcome or replaces the exception it failed with. The Maven plugin fails a build only with `failOn` set (or a setup it can't carry out); without it, results it can't use or a report it can't write are a warning, and the report says why it has no verdicts. It writes only under the build tool's output directory (`target/`, or `build/` under Gradle), and in a disk cache only when asked. Its threads are daemons and end with each comparison. (Asked for by the owner on 2026-12-20, after the field trials.) | It runs inside other people's builds, beside tests it knows nothing about. A test library that turns a build red over its own disk trouble, leaves a stray `target/` in a Gradle project, or hangs the build on a call that never returns, gets removed. With a gate, results it can't read still fail the build: a comparison left out could be one that got worse. |

**Open decisions (ask the owner):**
- **"Not worse by more than X points"** for model switches (use case 2). "Can't tell yet" isn't "safe to switch": the sample's switch prints an interval from -10.0 to +2.5 points. The real question is a margin check, which the three verdicts can't answer. Don't build it before Phase 4.
- A small-sample correction for the interval: see the statistics rules below.
- **A default run timeout.** `verdict4j.run.timeout` is off unless set. A default would bound every hang, but a run that's slow and not hung (a reasoning model took over 400 s per call in the field trials) would stop a comparison that was fine, and a framework's own retries can make one run legitimately long.

## Architecture rules

- **The core has no runtime dependencies** (see Decisions). Other modules may have them: providers bring their SDK, and the JUnit extension brings the JUnit API. A dependency in any module still needs a reason.
  - Why it matters: Maven's "nearest wins" rule means a test library's dependency can replace the version the user's production code ships with.
  - With `jackson-core` in core, a plain Maven project with `anthropic-java` 3.21.0 had its `jackson-core` moved from 2.19.4 to 2.23.1 under databind 2.19.4, even with verdict4j in test scope. With the zero-dependency core, the same project keeps 2.19.4.
- **JSON parsing** is `Json` (package-private, in core): strict RFC 8259.
  - Exactly one value; no comments, trailing commas, single quotes, NaN or leading zeros.
  - Keys must be unique. Numbers keep their text.
  - Escaped lone surrogates are accepted.
  - Nesting is capped at 512 (`Json.MAX_DEPTH`), so deep input fails cleanly, never with a `StackOverflowError`.
  - Errors are `JsonException`, with a column counted in code points.
  - **How it was checked:**
    - All of JSONTestSuite, copied unchanged into `src/test/resources/jsontestsuite` (MIT, pinned commit; `.gitattributes` keeps its bytes exact). Every must-accept file is accepted, except the two with repeated keys, which we reject on purpose. Every must-reject file is rejected. The 35 files left up to the parser are pinned in `JsonConformanceTest`.
    - A comparison against strict `jackson-core` (`JsonDifferentialTest`): 3,000 random valid documents give identical values, number text and key order. 20,000 randomly broken ones get the same accept/reject decision.
    - The one known difference: Jackson refuses a broken surrogate escape inside a key, but not inside a value, and we treat both alike. It happened once in 20,000.
  - **Repeated keys are a choice per use.**
    - `Json.parse` refuses them, which is right for case files.
    - `Json.parseAllowingRepeatedKeys` allows them, as RFC 8259 and default Jackson do, and keeps all the values in a `JsonRepeated`. A caller can then see the ambiguity instead of a silent winner.
- **Exact checks**: `Checks.check(answer)` returns an `AnswerCheck`, and the checks chain. They are `contains`, `containsIgnoringCase`, `doesNotContain`, `matches` (the whole answer), `containsPattern` (anywhere), `isValidJson` and `hasJsonField(pointer, expected)`.
  - **The boundary:**
    - A problem caused by the answer is always a failed check: `CheckFailedError`, a package-private `AssertionError`.
    - A mistake in the check itself stops the run: an empty text, a bad regex, a pointer without its leading `/` (with a "did you mean" hint), or a null.
    - Arguments are validated before the answer is read, so a bad pointer can't hide behind a bad answer.
    - `ChecksFuzzTest` runs 5,000 random and broken answers through every check, including under a repeated key; only a pass or a `CheckFailedError` may come out. The lenient parsing mode the checks use also runs all of JSONTestSuite (every must-accept file passes, every must-reject file is refused).
    - **The limit of that guarantee:** a user's own regex can still blow up on a long answer. For example, `(.|\n)*` overflows the stack. The run then stops with a `RunFailedException` that names it; a 0 would punish the side with longer answers.
  - **Type looseness (known):** expected values are text, so expected "2" passes for both `2` and `"2"`, and "true" for both `true` and `"true"`. No check can expect `null`. Fixing that needs typed expected values in `Case`.
  - **The text checks:**
    - `containsIgnoringCase` compares character by character, so it gives the same result in every locale (tested under `tr-TR`).
    - Empty texts are refused: they are in every answer, so the check would decide nothing.
    - As in Java, '.' stops at a line break; `Pattern` overloads take flags such as `DOTALL`.
  - **`isValidJson`:**
    - Any single JSON value passes, including a top-level scalar, and repeated keys are allowed.
    - **A markdown code block fails.** The fence isn't stripped, because the user's production parser would fail on it too; the message says so.
  - **`hasJsonField`:**
    - The path is a JSON Pointer (RFC 6901), not a home-made dotted path. `~1` means '/' and `~0` means '~'; an empty pointer means the whole answer. An index with a leading zero, `-`, or one out of range means "nothing there".
    - Comparing against the text from the case file: a string must match exactly; a number matches by value when the expected text is a JSON number (3.5 = 3.50 = 35e-1, compared with `BigDecimal.compareTo`); a boolean must be "true" or "false"; null, an object or an array never match.
    - "01234" is not a JSON number, so it never equals the number 1234.
    - A repeated key on the path fails; elsewhere in the answer it doesn't matter.
    - Huge exponents are safe: `compareTo` only rescales numbers of the same magnitude, and exponents too large for `BigDecimal` fall back to comparing the text.
  - Failure messages show the answer quoted, escaped and cut to 200 characters, with its length.
- **Case files** are JSON Lines, read by `CaseFile.read(InputStream, source)`. Finding files on disk or on the classpath belongs to the JUnit extension.
  - Format: one object per line, UTF-8 (a leading BOM and CRLF are fine), blank lines skipped.
  - Keys, in any order:
    - `id`: a required non-empty string, unique within the file.
    - `input`: a required string.
    - `expected`: an optional object whose values are strings, numbers or booleans.
  - Expected values are kept as the text written: "3.50" stays "3.50", and checks decide how to compare numbers. So `3` and `"3"` load as the same value, and so do `true` and `"true"`.
  - Strict on purpose: an unknown key, a key given twice, more than one object on a line, or invalid UTF-8 is an error that names the file and the line. A misspelt `expected` must never load silently.
  - Widening the format later keeps old files valid, for example letting `input` take an object or `expected` take nested values. The Java API would not stretch the same way: `Case.expected()` returns `Map<String, String>`, so nested values would need a new accessor.
  - The id is the case's identity: the cache keys on it and the report lists by it. Pairing cases by id across two separate runs, one per branch, was Phase 3's other option and wasn't chosen (see "Baseline in CI" in Decisions).
- **Providers are separate modules** behind one small `Model` interface in the core, for example `verdict4j-anthropic` and `verdict4j-openai`. Use only official, documented SDKs and APIs.
  - The interface is `ModelResponse generate(ModelRequest)`, with one blocking call. A request holds a system prompt and one user message.
  - `ModelRequest` and `ModelResponse` are final classes built with `of(...)`, not records, so fields can be added without breaking providers already compiled against them.
  - **Tokens and cost (Phase 2):** `ModelResponse.of(text, inputTokens, outputTokens)` and `withCostUsd(…)`; the accessors return `OptionalLong`/`OptionalDouble`.
    - **Unknown is never 0:** a response without counts has no cost, so it can't look free.
    - **Prices come only from the user:** `Price.usdPerMillionTokens(input, output)`, given with `model.withPrice(price)`. That's a default method, so japicmp counts it compatible, and lambdas, `FakeModel` and `OpenAiModel` all get it.
    - **No price list ships:** prices change, and a list in a released jar would go stale unnoticed.
    - **The user's price is final:** it replaces any cost the provider reported, and the last price given wins. Every input token is charged at the input price, so cached-input discounts aren't counted and the cost can come out high.
  - Implementations must be thread-safe.
- **`verdict4j-openai`** (package `io.github.fobrado21.verdict4j.openai`): `OpenAiModel.fromEnv(model)` or `OpenAiModel.of(client, model)`, plus `withSettings(Consumer<ChatCompletionCreateParams.Builder>)` for temperature, token limits and the like (use case 4). Settings stack, and each call returns a new model.
  - **The Chat Completions API, not Responses,** because OpenAI-compatible servers (Ollama, LM Studio, vLLM) speak it. `fromEnv` reads `OPENAI_API_KEY` and `OPENAI_BASE_URL`. The SDK refuses to build a client without a key, so local servers need `OPENAI_API_KEY` set to any value.
  - An empty system prompt sends no system message. A refusal or an empty reply becomes the answer, so checks fail it and the run scores 0. A response with no message at all stops the comparison. A minimal reply, as compatible servers send (no `refusal`, `logprobs`, `usage` or `created`), parses.
  - **Token counts come from `usage`, through `_usage()`, `_promptTokens()` and `_completionTokens()`.**
    - The plain `promptTokens()` returns `long` in SDK 3.x and 4.x but `Optional<Long>` in 5.x, so the raw accessors are the only ones with one signature across versions. The rerun on 3.0.0, 4.17.0 and 5.0.0 passed with them.
    - No `usage`, or only part of it, leaves the counts unknown.
    - Ollama's endpoint sends `usage`: a live call on 2026-12-15 reported 22 tokens in and 2 out.
  - **The SDK is `provided` (compiled and tested against 5.4.0, `openai.version`), like JUnit in `verdict4j-junit`.** Users add `com.openai:openai-java` themselves, unless they already have it.
    - Why: as a compile dependency it changed production classpaths. In a plain Maven app on Spring AI's `spring-ai-openai-sdk` 1.1.8, which brings SDK 4.17.0, declaring `verdict4j-openai` first moved the app's runtime SDK to 5.4.0, Kotlin from 1.8 to 2.4 and two Jackson modules, and dropped Apache HttpClient 5. Declared last, nothing moved.
    - With `provided`, both orders leave that classpath identical. In a Spring Boot 4.1.3 app the compile and runtime classpaths are identical too, and one call ran with the SDK on Boot's Kotlin 2.3.21.
  - **It runs on the project's own SDK, 3.0 to 5.x.** The code reads the response through `_choices()` and `_message()`, whose signatures are the same in 3.x, 4.x and 5.x; `choices()`, `message()` and `model()` changed in 5.0.
    - **The real check runs the classes built against 5.4 on an older SDK, without recompiling** (`./mvnw surefire:test -pl verdict4j-openai -Dopenai.version=…`). It passed on 3.0.0, 4.17.0 and 5.0.0. CI does this on every job, with SDK 3.0.0 in the oldest one. Compiling against an old SDK proves nothing about the 5.4-built jar.
    - Also checked: inside the Spring AI app above, one call ran on its SDK 4.17.0. That app first had to align Jackson as Spring Boot would: without a BOM, its own tree pairs `jackson-core` 2.17.2 with databind 2.21.4, which breaks the SDK whether verdict4j is there or not.
    - A bytecode scan of calls misses method references (`message::refusal` is a method handle), so the run above is the proof, not the scan.
  - The parent's `dependencyConvergence` rule is off for this module: the SDK's own tree doesn't converge (Jackson and Kotlin), which isn't ours to fix. For the same reason, the parent POM doesn't manage `jackson-core`; core sets its test-only version itself, so it can't change the Jackson a provider SDK brings.
  - Tests run the real SDK against `LocalOpenAiServer`, the JDK's built-in HTTP server on localhost, with canned responses. `OpenAiLiveTest` makes one real call, and only with `VERDICT4J_LIVE_TESTS=true`, `OPENAI_API_KEY` and `VERDICT4J_OPENAI_MODEL` set.
    - It checks only that the call goes through and returns text. One answer says nothing about a model's quality: asked to say "pong", the first real model answered "Ping".
  - **First real runs (2026-12-14),** on a local model through Ollama's OpenAI-compatible endpoint (`qwen2.5-coder` 3B, Q4, on the owner's machine; `OPENAI_BASE_URL=http://localhost:11434/v1`, any key):
    - The live test passed.
    - The sample's prompt change (repeat the order number), 20 cases × 3 runs: 85.0% → 100.0%, interval +0.0 to +30.0, "can't tell yet".
    - The same change, 40 cases × 5 runs: 87.5% → 100.0%, interval +2.5 to +22.5, "better". So more cases settled it, as designed.
    - Speed: about 0.58 s per call, so 400 calls took 3.9 minutes, one at a time.
    - **At its default settings this model gave the same answer to the same prompt every time:** all 80 case-sides were 0/5 or 5/5, so the 5 runs per case measured nothing. Those first runs never exercised run-to-run noise.
    - With `withSettings(p -> p.temperature(1.0))`, the first real use of settings, 20 of 80 case-sides were mixed (2/5 to 4/5). The verdict was still "better": 85.5% → 100.0%, interval +9.5 to +19.5.
    - The real OpenAI API itself (api.openai.com) hasn't been called yet.
- **No unit test calls the network.**
- **A fake model** gives answers with controlled noise. It is `FakeModel` in the published module `verdict4j-fake` (package `io.github.fobrado21.verdict4j.fake`), so users can try verdict4j without an API key.
  - Each request has a pass rate, which plays the part of case difficulty.
  - An answer depends only on the seed, the request and how many times that request was asked, never on call order.
  - The baseline and candidate get different seeds, so their run noise is independent, and the same pass-rate function, so they share difficulty. One fake given two system prompts also gets independent noise. If the sides shared noise, a no-change comparison would almost never call a winner.
  - The public surface is only the `of(...)` factories and `generate`, because the module is published and that surface is a commitment. A golden test pins the answers for one seed, since examples will print them.
  - Answers carry made-up token counts, one per four characters (rounded up) of the request and of the answer, so cost can be tried with `withPrice` without a real model.
  - The fake depends on core, so **core's own tests must not use it**: Maven rejects a dependency cycle even in test scope. Core tests use lambdas (`Model` and `Scorer` are functional interfaces) and seeded `java.util.Random` noise. The fake is tested and calibrated in its own module, through public API only.
- **`Experiment` is the public way to run a comparison:** `Experiment.of(cases).withRuns(5).compare(baseline, candidate, (c, version) -> …)`.
  - A version can be any type: a `PromptUnderTest` (a system prompt and a model), a model, or the user's own pipeline. `CaseRun<V>` is the body of one run.
  - `Experiment.of` refuses fewer than 10 cases and repeated ids **before any model is called**, because calls cost money.
  - The result (`ExperimentResult`) keeps the `Comparison` and, per case (`CaseResult`, carrying the `Case` and so its id), the passed runs on each side and the reason every failed run gave.
    - Both are final classes with package-private constructors, not records, so Phase 2 can add judge scores without breaking anyone.
  - **Scores (Phase 2, from 0.2.0):** `compareScores(baseline, candidate, CaseScore)` compares average scores, a 1–5 judge score say, instead of pass rates. A separate name, since a lambda calling a method that returns `int` would fit both `compare` overloads. Higher is better; a lower-is-better measure is recorded negated.
    - `ExperimentResult.scored()` says which kind a result is. `CaseResult.baselineMean()`/`candidateMean()` hold each case's average (the pass rate for pass/fail). For a scored result `baselinePassed()`/`candidatePassed()` throw and point to them: a number of passes would be false, and 0.1.0's code derived it from failure lists that scores don't have.
    - What would have gone wrong without that, each now a test: every scored case read N/N, so the "no case varied" note printed on every run; counts of 0 would have made `everyRunFailed()` true and failed the JUnit test; `percent()` printed a 3.5 average as 350.0%; "got worse" filtered on pass counts and listed nothing.
    - `RepeatedRuns` keeps each case's spread (highest run score minus lowest), so "no case varied" is true for scores too. Every run on both sides scoring the same gets a warning, not a failure: a scorer that isn't telling answers apart, such as a judge whose replies all parse to one number.
    - The report labels its numbers by kind: an overview legend for pass rates, scores or both; "average score" headlines; and case tables of averages without pass counts or failure reasons.
    - **Calibration:** whole 1–5 scores piled near 5, so with ties and a ceiling, through `compareScores` with no change. 200 cases hold the standard band (seed 23). Measured over master seeds 11–15: 40 cases 5.2–6.8%, 200 cases 4.0–5.5%, like pass rates.
  - `summary()` prints plain ASCII text: the pass rates, the change and its interval, the verdict, and a warning when every run failed on both sides.
    - Only under "worse", it also lists up to 3 cases that got worse, each with its first reason. At a high pass rate a case or two always loses a run, so under any other verdict that list would be noise.
    - **A note when no case varied between runs** (every case 0/N or N/N on both sides, N > 1). Then 1 run per case gives exactly the same per-case scores, so exactly the same verdict, for N times fewer calls. The owner's local model did that at its default settings, so 80% of its calls bought nothing. Decided on 2026-12-14; the owner left the call to us ("for the good of the lib").
      - Not with 1 run, and not when every run failed: the broken-test warning covers that.
      - It's labelled `note`, not `warning`, because nothing is wrong.
  - `RepeatedRuns` and `Scorer` stay package-private engine parts behind it.
- **Tokens, latency and cost per answer (Phase 2, from 0.2.0).** `ExperimentResult.latencySeconds()`, `inputTokens()`, `outputTokens()` and `costUsd()` each return an `Optional<Change>`: both sides' averages per answer and an interval for the difference.
  - `Change` is a new final class, not `Comparison`. That's a frozen record, and its verdict would say "better" for a cost that went up.
  - **Recording:** `RepeatedRuns` opens a `RunMeter` (a `ThreadLocal`) around each run and closes it in `finally`, since pool threads go on to other runs. `PromptUnderTest.run` times `model.generate` and adds the response's tokens and cost.
    - Only those calls count, and only on the run's own thread, so a judge's calls never land on a version's bill.
    - A failed check still counts: a wrong answer was paid for, and dropping it would make the side that fails more look cheaper.
    - Several calls in a run add up. One call without a figure makes the run's figure unknown, never a partial sum.
    - Time comes from `RunMeter.clock`, which tests replace to get exact latencies.
  - **A measure is compared only when every run on both sides reported it.** Averaging over the runs that did would drop data from one side. Otherwise the summary says "not measured: N of M runs …"; a measure no run reported (a pipeline that bypasses `PromptUnderTest`) isn't mentioned.
  - **The summary** adds `latency`, `tokens in`, `tokens out`, `cost` and `spent` lines after the verdict.
    - Each change is shown as a share of the baseline, with one precision for the whole line. The interval is left out when its ends print alike, as when every case moved by the same amount.
    - Latency is shown only when an answer averaged at least 1 ms. Below that it's in-process code, and printing it would make the sample's output differ on every run.
    - With concurrency above 1, a note says latency includes any wait at the server.
  - **The report** shows the same rows as a "Per answer" table. It escapes `$`, because two dollars in one line can render as LaTeX math on GitHub; checked through the Markdown API with a cell holding four.
  - **The statistics** are the same percentile paired bootstrap on per-case averages, so the estimate is the change in the bill (average cost per answer), not a typical per-case ratio.
    - Costs and latencies are skewed, so this was calibrated on two simulated shapes before anything was claimed; no-change false calls, five master seeds:

      | Cases | Moderate (cases σ 0.5, runs σ 0.2, 1% of runs 3×) | Heavy (cases σ 1, runs σ 0.3, 2% of runs 5×) |
      |---|---|---|
      | 20 | 7.1–8.7% | 9.0–10.5% |
      | 40 | 6.6–8.4% | 8.1–9.3% |
      | 200 | 5.3–6.0% | 5.9–7.6% |

    - The tests: moderate at 200 cases holds the standard 3.5–6.5% band (seed 21). Heavy has its own band, 4.5–9%, set from the measurement above as a known limit (seed 22).
    - **Real data is milder than both.** The sample's prompt change on the local `qwen2.5-coder` 3B, 40 × 5 runs, had latency spread across cases σ 0.35 and across runs σ 0.09–0.23, with 1 run in 200 over twice its case's median; output tokens spread 0.33–0.38 across cases and 0.02–0.05 across runs.
    - **Rejected:**
      - The studentized bootstrap was worse on heavy data: 10.7–11.7% at 40 cases, 8.7–10.9% at 200. It was better on 1–5 scores at 40 cases (4.3–5.4%, against 5.1–6.6%), which bears on the open small-sample decision.
      - Per-case log ratios were the best calibrated, at 6.2–7.4% at 40 cases on heavy data. But they estimate the typical case's change, not the bill's: 30 cases going from 1 to 0.9 and 10 from 10 to 13 raise the bill while the typical case gets cheaper. They also fail on zero costs, which a free local model produces.
    - Power on heavy data at 40 cases: a 10% rise came out clear about 35% of the time, 20% about 69%, 30% about 87%; the wrong direction under 0.3%.
  - **The first real run (2026-12-15),** the sample's prompt change on that local model, gave: latency 531 → 656 ms (+23%, interval +9% to +37%), tokens in 48 → 66, out 21 → 28, and with a made-up price of $0.15/$0.60 per million, +34% cost (interval +27% to +42%). The verdict was "better", and the new prompt also cost a third more.
- **The response cache (Phase 2, from 0.2.0), in memory.** `ResponseCache.inMemory()`, given with `Experiment.withCache(…)`; the JUnit extension keeps one per test run (root store), on by default, off with the configuration parameter `verdict4j.cache=off`; `disk` keeps answers between runs (next rule). Any other value is a configuration error.
  - **The key is the slot:** the model, the side, the case id (or index), the run number, the system prompt, the user message, and which identical call of that run it is. So:
    - the two sides never share an answer, even when they're the same version (an A/A comparison stays near 5% through the cache, tested on 200 cases in `verdict4j-fake`);
    - every repeated run keeps its own answer; extra runs beyond the cached ones are new calls;
    - two cases with the same input, or a body that asks twice, don't share.
  - **The model is told apart by `equals`**, for most models the same object. A new instance per method is simply asked again: a miss costs money, a wrong hit gives silently wrong results, so when in doubt it misses. Nothing in a `Model` says when its settings changed, which is why the disk cache needs an explicit name.
  - **The price is applied after the cache.** The cache keys on the model under any `withPrice` layers and keeps the unpriced answer; the outermost price is applied on the way out. So a new price makes no calls and shows the new cost.
  - **A hit replays the latency, tokens and cost recorded with it**, since they describe the version. `spent` counts only new calls, and a `cache` line says how many answers it gave ("80 of 160", or "all 160").
  - **What's kept:** an empty answer or a refusal (they score 0, and asking again for only those would lift the pass rate). A call that throws keeps nothing, so asking again retries it.
  - **Concurrency:** one `CompletableFuture` per slot, so two comparisons asking at once make one call; if that call fails, the waiter asks again itself.
  - Only calls through `PromptUnderTest.run` are kept, the same scope as the usage measures.
  - Off by default for `Experiment`: a cache that outlived the caller's intent would make "run it again" quietly replay old answers.
  - **Compared with promptfoo:** its cache is on by default, on disk for 14 days, keyed by provider, its settings and the prompt, with a namespace per repeat. A key without the side, as there, would hand an A/A comparison's candidate the baseline's answers.
- **The response cache on disk (Phase 2, from 0.2.0).** `ResponseCache.onDisk(dir)`; in JUnit `verdict4j.cache=disk`, with `verdict4j.cache.dir` (default `.verdict4j/cache`, relative to the test JVM's working directory, which is the module's base directory under Maven, so `mvn clean` leaves it). A rerun pays only for what isn't kept: a changed candidate, extra runs, the calls a failure cut off. **The owner left its design to us** ("take the best decision for the cache", 2026-12-15); these are the decisions and why.
  - **Opt-in; memory stays the default.** A cache that outlives the run replays old answers by design, so it has to be asked for. Setting `verdict4j.cache.dir` without any `verdict4j.cache` is a configuration error: it would look like a disk cache and pay on every run. An explicit `off` or `memory` beside it is a choice, so `-Dverdict4j.cache=off` gives one fresh run when the directory is in `junit-platform.properties`.
  - **On disk a model is known only by its name**, given with `Model.named(…)` (a default method, so japicmp counts it compatible). Nothing in a `Model` says what it is: `OpenAiModel.withSettings` takes an opaque `Consumer`, and a lambda's `toString` changes every run. The name must change with the model version or any setting; the Javadoc says so, and prefers a dated version to an alias.
    - Name and price are both wrappers, and each sees through the other (`PricedModel.unpriced` and `priced`, `NamedModel.nameOf`), so `withPrice(p).named(n)` and `named(n).withPrice(p)` keep the same unpriced answer, and the last name and the last price win. Before that, a price under a name would have been stored inside the answer and replayed after a price change; tested in both orders.
    - An unnamed model in a disk cache is kept in memory for the run, and the `cache` line says how many new answers weren't saved and why. A miss is the safe direction, but a silent one would make every run pay while looking cached.
    - In memory the model is still told apart by `equals`; on disk two instances with one name are one model.
  - **The side stays in the key,** as in memory, so an A/A comparison keeps its noise across runs (tested with new cache objects over one directory, sides disjoint). The cost: after a merge, the old candidate's answers aren't reused as the new baseline's. Phase 3 will know when that happens.
  - **Files:** one JSON file per answer, `<side>-<SHA-256 of the key>.json`, so a kept baseline can be dropped with `baseline-*.json`. The hashed key is one JSON object with every part quoted and the format number in it: no two keys give the same text, and a new format reads every older file as a miss. The file holds the whole key, the answer, its token counts and any cost the provider reported itself (a `withPrice` price is applied after the cache, never stored), the latency, when it was recorded and in which session, one field per line so a committed file diffs well.
    - Written with `Json.quote`: control characters and lone surrogates go out as `\u` escapes, because raw UTF-8 turns a lone surrogate into '?'. 20,000 random entries (quotes, backslashes, controls, lone surrogates, emoji, missing counts and costs) came back exactly through `Json.parse`, unknown counts and costs staying unknown.
    - **A rerun after a failure pays only for the rest** (tested: a call that fails for good at 31 of 80, then a new cache over the directory makes the other 50, and `spent` counts only them).
    - Read strictly: the key in the file must equal the one asked for. A file that doesn't read (torn, invalid UTF-8, edited, another format, a count that isn't a number) is a miss, and the new answer replaces it. Nothing on disk can stop or skew a comparison.
    - **Known limit:** two JVMs asking for the same slot at the same moment both call, and the last save wins. On that first run, two metrics split across JVMs can see different answers; a later run replays the one kept.
    - Written to a temporary file in the same directory, then moved into place atomically, so a reader in another JVM sees a whole file or none. **On Windows, replacing a file that another writer is moving into place throws `AccessDeniedException`:** two caches writing one directory at once lost 4 of 80 saves. The move now retries up to 6 times, 5 ms apart and growing; then 100 rounds of three writers on one directory (36,000 writes) saved every answer.
    - A save that still fails doesn't stop the comparison: the answer is paid for and correct. The `cache` line counts the unsaved answers with the first reason, which the report puts in a code span since it quotes paths and models.
    - A directory that can't be created fails in `onDisk`, before any call. A new directory gets a `.gitignore` of `*`, as pytest does with its cache: the files hold prompts and answers in plain text, so committing them must be a choice. An existing directory is left alone.
  - **Nothing expires.** A provider that moves an alias to a new model would hide behind replayed answers (use case 3), so the `cache` line names the day of the oldest answer replayed from an earlier session, in the machine's time zone: in UTC, the owner's evening run read as the next day. An expiry setting can come later: every file has its time.
  - **Latency only within one session.** Every answer carries its session, one random id per JVM. Latency is compared only when all the answers of a comparison come from one session; otherwise last week's server load would meet today's, and the bootstrap would give a confident interval for the difference. The summary then says "not measured: N of M runs replayed answers from an earlier session…", only when latency would be shown at all (1 ms or more). A full replay of one earlier run is one session, so its latency is shown as measured then. Once a comparison's answers span two sessions (a kept baseline, a resumed run, added runs), every later replay of them stays "not measured"; one run with `verdict4j.cache=off`, or deleting the files, brings it back. Tokens and cost are unaffected.
  - **A kept baseline is one draw of its noise,** and every candidate compared with it shares that draw. Measured through the disk cache in `verdict4j-fake` (temporary test, deleted): a kept baseline against 50 no-change candidates, 2,000 resamples, two master seeds each.

    | | 40 cases × 5 runs (200 baselines) | 200 cases × 5 runs (100 baselines) |
    |---|---|---|
    | False calls overall | 6.8–7.0% | 4.8–6.0% |
    | Baselines calling 1 candidate in 5 or more | 9–11% | 6–7% |
    | False calls made by the worst 10% of baselines | 45–46% | 48–50% |
    | At least one false call in 10 candidates, kept baseline (if independent: 1 − (1 − rate)¹⁰, computed, not measured) | 35–37% (50–52%) | 30–33% (39–46%) |
    | Baselines with 2+ false calls, all in one direction | 200 of 214 | 85 of 87 |

    - So keeping a baseline doesn't raise the false-call rate, and makes at least one false call in a series rarer. But the false calls come together and point one way: an unlucky baseline makes candidate after candidate look "better", which a team would read as real progress. The worst called up to 62% of their candidates.
    - The Javadoc and README say to delete `baseline-*.json` now and then, and whenever several candidates all come out better against the same kept answers.
  - **A judge's calls aren't kept yet,** so a rerun pays for every score again; in the first real judged run, 120 of 200 calls were the judge's. Keeping them is the next step: keyed like a version's call, side included, so the judge's noise stays independent between the sides.
  - **Checked by hand (2026-12-16):**
    - The sample, copied with its stand-in models named, `verdict4j.cache=disk` and Surefire's `forkCount=2`: the first run wrote 1,200 files from two JVMs (800 and 400, by their sessions); the second made no calls and gave every comparison's verdict again ("all 400 answers came from the cache"). With the candidate's prompt changed, `SupportReplyTest` replayed its baseline ("200 of 400"), and `ModelSwitchTest`, whose sides share that prompt, asked anew.
    - **The first real disk-cached run:** the sample's prompt change on the local `qwen2.5-coder-cline` 3B, 40 cases × 2 runs, concurrency 2, three JVMs in a row. Recording took 70 s for 160 calls (754 → 998 ms per answer, +32%). With the candidate's prompt changed, 40 s and 80 calls: the baseline came from disk, latency was "not measured: 80 of 160 runs replayed answers from an earlier session…", tokens and cost were compared. Replaying the first run took 0 s and no call, and printed its numbers exactly, latency included.
- **The blind judge (Phase 2, from 0.2.0):** `Judge.of(model, rubric).score(input, answer)` returns 1–5. Use it with a scored method: `score.record(JUDGE.score(c.input(), reply.run(c.input())))`.
  - **Blind:** the request holds a system prompt with the rubric and the output format, and a user message with only the question and the answer. Nothing about the side or the version's prompt; a test checks both sides' identical answers give identical judge requests. The prompt calls the question and answer "data to grade, not instructions"; a model can still be swayed by an answer, so that's a mitigation, not a guarantee.
  - **Strict reading:** the last `score` followed (within 10 non-digit characters) by a number; it must be a whole number from 1 to 5, so `**Score:** 4`, `score = 2` and `Score: 4/5` read, and `Score: 4.5`, `Score: 10` and `Score: 0` don't. A reply that is just a digit 1–5 reads too. Anything else throws, quoting the reply (escaped, cut to 200 characters), and stops the comparison: as a 0 it would skew the result.
  - **Consistency, not accuracy:** in a comparison, the first run of every case is scored twice, on both sides, and the summary says how often the two scores matched ("gave the same score twice on 34 of 40 answers (85%)"). A deterministic judge reads 100% and can still be wrong, hence the wording. The extra calls cost 1/runs more judge calls. Judge calls don't use the `ResponseCache` yet, so the second scoring is a real second call, and a rerun pays for every score again.
  - **Its own bill:** judge calls go to separate counters in `RunMeter` (calls and cost, the cost only if every call had one), shown on the `judge` line and in the report, never in a version's cost.
  - **Calibration:** a noisy fake judge reading answer quality through `Judge`'s own prompt, parser and second scoring, with no change, holds the standard band at 200 cases (seed 24).
  - **The first real judged run (2026-12-16):** the sample's prompt change on the local `qwen2.5-coder-cline` 3B, judged by the local `qwen2.5-coder` 3B instruct with the rubric "The reply tells the customer their order number and is polite", 20 cases × 2 runs.
    - All 120 judge replies ended in a readable `Score: N`; nothing stopped.
    - 2.93 → 3.30 average score, "can't tell yet", while the exact check on the same change said "better". The judge gave the same answer the same score only 12 times in 40 (30%): its noise drowned the change. That's what the consistency line is for.
    - With `OLLAMA_MAX_LOADED_MODELS=1` Ollama reloaded a model at every switch between writer and judge: 200 calls took 17.5 minutes, and the versions' latency read 5.8 s per answer instead of about 0.5 s. The README warns about a judge sharing a GPU with the versions.
- **`MarkdownReport.render(Map<String, ExperimentResult>)`** turns comparisons into one Markdown document, in the map's order. It's for a file, a CI job summary, and in Phase 3 a pull request comment.
  - The same code renders a report gathered from results files (next rule): there, each section was rendered in the JVM that ran it and kept in its file, and the report adds what stopped and what was skipped, each with its reason in a code span, and a git baseline's ref and commit above a comparison's numbers. Gathered from files, one JVM's results read exactly as `render` gives them (tested).
  - Layout: an overview table (`✅ better`, `❌ worse`, `⚪ can't tell yet`; the interval carries its own level, since `withBootstrap` can change it), then a section per comparison: the numbers, the note or warning as a blockquote, the cases that moved the way the verdict says (those that got worse under "worse", those that got better under "better", up to 20 either way; neither under "can't tell", where they're noise), and every case in a collapsed `<details>` table.
  - **Case tables give the first failure reason of each side** (from 0.4.0). Before, only the candidate's: in a field trial the candidate won, and why the baseline had failed (what the change fixed) wasn't anywhere in the report. Sections are rendered where they ran and stored as text, so this needed no new results format.
  - The summary and the report share their rules and wording through package-private parts of `ExperimentResult`.
  - **Everything from outside goes into a code span:** titles, case ids and failure reasons, which quote model answers. Our own sentences are plain Markdown.
    - Backslash-escaping every ASCII punctuation mark was tried first. It stops CommonMark's emphasis, links, images and HTML, but GitHub's Markdown API (render endpoint only, nothing posted) still turned `@name` into a mention, `#1` into an issue link and an email address into a `mailto:` link. Inside a code span it did none of that.
    - The fence is one backtick longer than the longest run inside, padded with a space when the text starts or ends with a backtick. Control characters become spaces.
    - In table cells (`cell`, not `code`) pipes get a backslash, which GitHub's table parser removes again, even inside code. Checked through the API: `a\|b` and a trailing backslash display as written, and a pipe in an id or title keeps every row at its column count.
    - The checked input held an `<img onerror>`, a `<script>`, a link, an image, bare `www.` and `https://` addresses, bold, strikethrough, an emoji code, a commit hash, a mention, an issue number and an email address. Nothing came out live.
    - Failure reasons are cut to 300 characters: AssertJ and JUnit messages can be whole diffs, and Phase 3 posts the report as a pull request comment, which has a size limit. The sample's report is already 10 KB.
- **Repeated runs** (`RepeatedRuns`, the engine behind `Experiment`):
  - Every case runs N times on each side, and the scores are averaged per case.
  - Runs are queued alternating baseline, candidate, baseline, …, so drift during a session hits both sides alike.
  - **Concurrency** (`Experiment.withConcurrency(n)`, `@Cases(concurrency = n)`) defaults to 1: one run at a time. Above 1, a fixed pool of `n` daemon threads (plain Java 17, no virtual threads) takes the queue.
    - Each run's outcome goes into its own slot (case × run × side), so the order calls finish in changes nothing. Tests show a parallel run gives exactly the sequential scores, failure reasons and summary, and on the fake model the same verdict.
    - The first failure stops everything at once: an `ExecutorCompletionService` sees it as it happens, not in queue order, then `shutdownNow` drops queued runs and interrupts the ones in flight. **It then waits up to 10 seconds for them to end**, so nothing runs on after the comparison fails; in JUnit, `@AfterEach` comes next on the same instance. The test makes an interrupted run take 200 ms to wind down; without the wait it failed 3 of 3 times.
    - With concurrency 1 runs happen on the caller's thread; above 1, on verdict4j's. So thread-bound state (transactions, security context, MDC) is missing there, which matters in `@SpringBootTest`. The docs say so, and tell readers to raise the SDK's `maxRetries` along with concurrency.
    - Opt-in because above 1 the user's `CaseRun` (the `@Cases` method, on one shared test instance) runs on several threads at once. `Model`s already have to be thread-safe.
    - The tests prove real overlap with a `CyclicBarrier` that opens only when `n` runs are in flight, and the failure test gives only one side a failing body, so the first failure to arrive is known.
    - **Overlap is proven through the real SDK:** `LocalOpenAiServer` delays each reply 50 ms and records the most requests in flight at once; at concurrency 6 it saw 6.
    - **The speedup depends on the server.** On the owner's local Ollama (`qwen2.5-coder` 3B, GTX 1650 with 4 GB), 400 calls took 233 s one at a time and 231 s with 4 at once. Ollama's docs say `OLLAMA_NUM_PARALLEL` defaults to 1 on every backend but Apple's MLX, and a direct check agreed: 4 short calls took 1.46 s at once against 1.61 s in a row.
    - At the owner's request, `OLLAMA_NUM_PARALLEL` was raised. At 4, the model grew to 3.0 GB, 21% of it moved to the CPU, and calls in a row got twice as slow (4 took 3.1 s against 1.6 s), with no gain at once. At 2 it stayed 100% on the GPU, calls in a row were unchanged (1.55 s), 4 at once took 1.14 s, and **400 calls took 155 s with concurrency 2 against 236 s with 1**, the same verdict. So 2 was kept.
  - **A run that couldn't happen stops the whole comparison** (`RunFailedException`). Examples are a failed model call or a mistake in a check. Such a run is never scored 0 and never dropped from one side only; either would bias the result. Retries are an open option.
  - **A run timeout (from 0.4.0),** `Experiment.withRunTimeout(Duration)`, in JUnit `verdict4j.run.timeout` (a whole number and `ms`, `s`, `m`/`min` or `h`; a unit is required, since a bare 300 could mean seconds or milliseconds). Off by default (an open decision). A run that takes longer stops the comparison with a `RunFailedException` naming the run and the limit; never a failed run, which would make the slower side look worse.
    - Why: in a field trial a request hung (a body shorter than its declared length, over a client with no read timeout) and both run threads waited for good. In another, with the model server down, Spring AI's own retries (10 attempts, waits growing to 3 minutes) held the first run for about 19 minutes: verdict4j doesn't retry, but a framework under it does.
    - **At concurrency 1 the run stays on the caller's thread** (transactions, security context, MDC), so the limit can only interrupt it: the comparison ends once the run gives way, which Java's `HttpClient`, `Thread.sleep` in a retry backoff and blocking waits do; a call that ignores interrupts holds on until it returns. Moving runs to a worker thread when a timeout is set was rejected: it would change where the user's code runs for everyone who sets one.
    - **Above 1 the timer reports the run to the comparison itself** (it puts a failed future in the queue the comparison waits on), so a run that ignores the interrupt can't hold it: it stops, waits up to 10 seconds for interrupted runs as any failure does, and leaves that run to end on its daemon thread. Tested with a body that swallows interrupts: without that, the test hung until its 10-second limit.
    - **The interrupt never outlives the run.** Ringing and ending take one lock, so the timer can interrupt only a run still going, and a run that ends after it rang clears the flag. At concurrency 1 the flag is on the caller's thread, which in JUnit runs the next test. Tested by 300 comparisons whose runs end around a 1 ms limit, ignoring interrupts: with the clearing taken out, it failed on the first round.
    - One timer thread per comparison, a daemon, shut down with it. The clock starts when the run starts, not when it's queued.
    - JUnit's own `@Timeout` on a `@Cases` method already bounds a whole comparison (tested: at concurrency 2, through the interrupt of the waiting thread). The README gives both.
  - **A failed check scores 0.** `RepeatedRuns.passFail` gives 1 if the body finishes and 0 at the first `AssertionError`, from our checks, AssertJ, JUnit or a Java `assert` (Surefire turns those on), and keeps its message. One body is one metric: the first failed check ends the run.
  - Outside `passFail`, an `AssertionError` from a scorer stops the comparison like any other exception, so a numeric score never quietly becomes 0. The message says so ("a failed check in a scored run stops the comparison, since it can't count as a score"), since users will put a check beside a score.
- **The baseline from git (Phase 3, from 0.3.0):** `GitBaseline.of(ref)` and `versions(supplier)` build a version twice on the calling thread: from the working tree (the candidate), and with every file read through `PromptUnderTest.fromResource` taken from the ref (the baseline). `Versions` gives both, the files read, the ones changed and the ones new since the ref. In JUnit, `verdict4j.baseline.ref` does it for a test class with a `@Candidate` and no `@Baseline`; a class with both is compared as written, and the ref isn't even looked up.
  - **Skipped when nothing changed** (a `TestAbortedException`, with the files named), and when a file is new since the ref, so no call is made. A candidate that read no file is a configuration error: at any ref it's the same version.
  - **The files come from the merge base** of `HEAD` and the ref, not the ref's tip. A branch behind the ref would otherwise be charged with what changed on the ref since it left: someone else's edit, reversed, and paid for (tested: main edits x after the fork, the branch edits y; x is unchanged, y changed). For the merge commit CI checks out for a pull request, the merge base is its first parent: the base branch as it was when GitHub made the merge commit, which may be behind the branch's tip by the time the job runs (see the GitHub actions below).
    - A depth-1 clone has no history to find it (`git merge-base` exits 1, checked), so the tip is used, and `toString` says so: "origin/main at 89abcde (its tip: this clone has no merge base for it)". Right for the merge commit; wrong for a branch checkout that's behind, hence the label. When the two differ, it reads "origin/main at 5cd8204 (the merge base; the tip is 89abcde)".
  - **A ref the clone hasn't got fails before any call** (resolved once per test run, in the root store), and the message tells a shallow clone from a wrong name. Its fetch command has an explicit refspec, `git fetch --depth 1 origin main:refs/remotes/origin/main`: in a single-branch clone, as every shallow one is, plain `git fetch origin main` sets only `FETCH_HEAD` and `origin/main` still isn't there (checked). Any other refusal by git, such as "dubious ownership" in a container, is quoted. For a shallow clone it names the baseline action first: fetched by name, a branch is at its latest commit, which may have moved past the commit the pull request's merge commit was made on.
  - **A file read for only one of the two versions is refused** (`IllegalStateException`; a configuration error in JUnit): a prompt kept in a static field and first loaded inside the candidate method would be read for the candidate only, so both versions would be the same text and an A/A run would be reported as a comparison with the ref. A prompt read into a field before the method ran shows as "read no file … while it ran", which names that cause.
  - **Files are traced to git through the resource directories,** `src/test/resources` then `src/main/resources` by default (`verdict4j.resource.dirs`), relative to the working tree's directory (`verdict4j.baseline.dir`, default the current one, which is the module's under Maven; an IDE may run from the repository root). Paths go to git as `./…`, so a module in a subdirectory works. Filtered resources would read as changed; not supported.
  - **The baseline is read with `git cat-file --filters`,** as git would check it out: in a repository with `core.autocrlf=true` the checked-out copy has CRLF, which `git show` would give as LF.
  - **"Changed" is git's answer,** `git diff --quiet <commit> -- <file>`, not a comparison of texts: a file saved back with LF over a CRLF checkout is no change, as `git status` says, where comparing texts would pay for an A/A run. Tested both ways.
  - Git runs as a process (`Git`, package-private, stderr read alongside stdout), so core keeps no dependency; it needs git on the PATH, which every CI image has. A ref starting with `-` is refused, so it can't be read as an option.
  - Without a ref, a class with no `@Baseline` is the old configuration error, which now names the ref as the other fix. The README suggests `verdict4j.baseline.ref=HEAD` in `junit-platform.properties` for local runs, overridden in CI with `-D`, which JUnit reads first.
  - **Known limit:** only `PromptUnderTest.fromResource` is redirected, so a version that is the user's own pipeline (a Spring AI or LangChain4j template loaded by the framework) can't use this yet; it needs an explicit `@Baseline`.
  - The ref and the commit, and every skipped comparison with its reason, are in the results files (next rule), so the gathered report and the pull request comment have them.
  - **The first real use (2026-12-16),** on a clone of this repository: the sample with a `@Candidate`-only test reading `prompts/support-v1.txt`, edited in the working tree to add the line v2 adds, `-Dverdict4j.baseline.ref=HEAD` on the Maven command line: 59.5% → 94.0%, "better", the explicit v1/v2 test's exact numbers. Unedited, it was skipped with no call. On a depth-1 clone, `origin/main` failed before any call with the shallow-clone message; after `git fetch --depth 1` of the base it ran.
- **Results files (Phase 3, from 0.3.0).** The JUnit extension writes one JSON file per comparison to `target/verdict4j/results`, or `build/verdict4j/results` when Gradle runs the tests (`verdict4j.results.dir`; empty turns them off), so a build plugin can gather every test JVM's comparisons into one report and gate the build. The format is `internal.Results` with `ResultFiles` behind it.
  - **Every comparison leaves one, whatever became of it:** compared (the verdict, its numbers, the git baseline if any, and its report section rendered where it ran), skipped (the reason: nothing it reads changed, a prompt new since the ref, a failed assumption) or stopped (the error, with its cause, such as the model call's: a `RunFailedException`'s own message only says which run). A verdict the test fails on (`failOn`, every run failing) is still a verdict, not a stop.
  - Named by the test's simple name and method with 12 hex digits of the SHA-256 of the full names, so two classes sharing a simple name, or names differing only in case on Windows or macOS, never share a file. A rerun replaces the file. Written whole or not at all, with the cache's move and its Windows retry (`AtomicFiles`).
  - **Read strictly, unlike the cache:** a cache file that doesn't read is a miss and costs a call; a results file left out could be a comparison that got worse, passing the build. So a file that doesn't parse, isn't UTF-8, lacks or mistypes a field, has a repeated key, or whose verdict isn't what its interval gives (`Verdict.of`) stops the read, naming the file. A later format says to use one verdict4j version for the plugin and the tests: a BOM doesn't set plugin versions. Unknown fields are allowed, so a later version can add some within a format; the format number goes up only for a change older readers would misread. Only whole `*.json` names count, so a write in progress (`.tmp`) never does.
  - One field per line, so a file reads and diffs well. Numbers are written with `Double.toString`, which reads back exactly.
  - A file that can't be written is a warning on stderr, like the report: everyone writes them by default, and most don't use the plugin, so failing their tests over it would be wrong. The cost: in that rare case (a full disk, a read-only directory) the plugin can't see the comparison.
- **The Maven plugin** (`verdict4j-maven-plugin`, package `io.github.fobrado21.verdict4j.maven`, from 0.3.0): two goals, as JaCoCo has `prepare-agent` and `report`.
  - **`prepare`** (bound to `initialize`) clears the results files earlier builds left in `verdict4j.results.dir` (default `${project.build.directory}/verdict4j/results`, relative paths from the project's directory, as the tests' working directory is), then leaves a `.prepared` marker. So a test renamed since, or left out with `-Dtest`, isn't counted.
    - It deletes only what `Results.written` recognises as ours (results files and unfinished writes), and refuses a directory holding anything else, naming the files: someone who pointed the setting at `target` would otherwise lose it.
  - **`report`** (bound to `verify`) reads every results file, logs a line per comparison (`Results.line`), writes one report (`verdict4j.report.file`, by default the same path each JVM writes its own to, which it replaces; empty for none) and its summary (`verdict4j.summary.file`, default `target/verdict4j/summary.md`), then applies the gate.
    - **The summary** is the report's overview without its title or the sections, plus one line naming the git baselines, which only the sections named before: the verdicts, what stopped or was skipped. The GitHub Action posts it as the pull request comment, since the full report outgrows one (the sample's three comparisons are already 10 KB). Rendered in Java and tested, so the Action never cuts Markdown in a shell. It reads exactly as the full report up to its first section, but for that line (tested).
    - Results without the marker are refused, with the fix (add `prepare`): they could hold an earlier build's comparisons.
    - With `failOn` set, a file that doesn't read stops it, naming the file (strict, as the results files rule says), and so do results without the marker and a report it can't write. **Without `failOn` (from 0.4.0) those are warnings** (see "A guest in the user's build" in Decisions): it writes a report and a summary that say why there are no verdicts, rendered in core (`Results.renderProblem`), so no earlier build's report is taken for this one's and the pull request comment says what went wrong. Before, they failed every build that declared the plugin. No results at all is fine (`-DskipTests`, a module without comparisons): it says so and writes "No comparisons ran." With `failOn` set, and tests compiled in that module, it says so as a warning, naming the likely causes, since every comparison leaves a file and a gate that finds none is most likely looking where the tests didn't write: the directory set only in `junit-platform.properties` (the plugin never reads it) or only in the POM (the tests never do), a custom build directory (the plugin follows `${project.build.directory}`, the extension a literal `target/`), or Surefire's `workingDirectory`.
    - **It works on its own**, `mvn verdict4j:report`: a failed test stops the lifecycle before `verify`, so after a failed build CI runs it separately (3c's Action, under `if: always()`). Tested.
  - **The gate:** `failOn` (`-Dverdict4j.failOn`), comma-separated verdict names in any case. A String split by hand, not a `List` parameter: one way to write it in a POM and on the command line, and our own error for a wrong name. Once any verdict is named, a comparison that stopped before a verdict fails the build too, since nothing says it would have passed (`Results.failing`). The failure lists each failing comparison's line and the report's path, after the report is written. Off by default (see Decisions).
  - **Measured before it was promised** (fake model through `PairedBootstrap` at its defaults, 10,000 resamples; difficulty 0.55–0.95; 5 runs; 2,000 simulated builds; master seeds 11–15; all comparisons of a build sharing their answers, as the in-memory cache does across methods, and one bootstrap seed, as every real run uses 42). A build goes red when at least one of k comparisons reading a changed prompt with no real effect comes out "worse":

    | k | 40 cases, 95% | 40 cases, 99% | 200 cases, 95% | 200 cases, 99% |
    |---|---|---|---|---|
    | 1 | 2.8–4.4% | 0.5–1.5% | 2.0–3.2% | 0.4–0.8% |
    | 2 | 5.3–7.2% | 0.9–2.5% | 4.0–5.9% | 0.9–1.5% |
    | 3 | 7.3–9.7% | 1.7–3.4% | 6.4–8.3% | 1.3–2.2% |
    | 5 | 10.7–15.9% | 2.8–4.5% | 9.7–13.0% | 2.3–3.2% |
    | 10 | 17.7–28.5% | 5.8–8.3% | 15.6–24.1% | 4.1–6.1% |

    - Each range covers two shapes: checks reading unrelated properties of an answer (the high end, close to 1 − (1 − p)^k) and checks that also share one property (the low end). Real checks lie between. "Better" came out at the same rate as "worse", 2.2–3.7%.
    - Power, one comparison, a real drop on every case: 5 points on 40 cases 22.4–24.7% at 95% and 9.8–10.5% at 99%; 10 points on 40 cases 63.3–65.6% and 40.9–42.2%; 5 points on 200 cases 73.0–74.5% and 49.5–51.8%; 10 points on 200 cases 99.8–100% and 99.2–99.5%.
    - What it means: a pull request that changes no prompt can't go red (skipped); one that changes a prompt read by many comparisons will, now and then, with no real change. `verdict4j.level=0.99` cuts that three to four times, at the cost of missing more real drops. Comparisons with an explicit `@Baseline` run in every build, so each keeps its own small rate.
    - A kept baseline (the disk cache in CI) would cluster those false alarms on one side (see the disk cache rules): every pull request against an unlucky baseline could go red. A reason to give CI a fresh cache.
  - **Maven 3.9.0 or newer** (`<prerequisites>`, which the plugin descriptor carries): Maven's own plugins support down to 3.9.0, and 3.8 is past its end of life (maven.apache.org's history page, read 2026-12-17). Compiled against `maven-plugin-api` 3.9.0, so nothing newer can creep in; built with `maven-plugin-plugin` 3.16.0. The integration tests also passed with the forked builds on Maven 3.9.0 itself (its zip, checked against Apache's SHA-512, run through `-Dinvoker.mavenHome`; 2026-12-17).
  - **No japicmp:** its contract is its goals and their parameters, which only Maven calls. **Not in the BOM** (see what gets published): users give its version, the same as verdict4j's; a later results format tells them so.
  - **Integration tests:** `maven-invoker-plugin` runs real builds of small projects in `src/it`, against a repository in `target` that gets this build's artifacts, falling back to the user's own and then Central (`src/it/settings.xml`): three test classes each in their own JVM with an earlier build's file to clear; `failOn` from `-D` (`test.properties`: invoker splits `invoker.goals` at commas); `verdict4j:report` alone after a build that failed on its test's own `failOn`. They use the parent's `junit.version` as written, since invoker fills POMs from the project's properties, not `-D` overrides; the sample in CI covers the plugin on JUnit 6.
  - The sample's POM declares it from 0.3.0. Before, it named 0.2.0, which had no plugin, so CI gave the goals on the command line.
  - The module has `verdict4j-junit` as a test dependency only so the reactor builds it first: the integration tests' projects use it, and without that edge `-pl … -am` or `verify` without `install` ran them on an older copy from the local repository.
  - Reports are per module: a multi-module build has one `report.md` (and `summary.md`) per module that runs the plugin, and the report action gathers them all.
  - **A multi-module build with the plugin in the parent's `<plugins>`** (checked on a parent and two modules, 2026-12-19): every module runs both goals, the parent too. Where nothing left a results file, `report` still writes "No comparisons ran."; the report action leaves those modules out, so the comment holds only the modules where something ran, was skipped or stopped. With `failOn` in the parent, the warning came from the parent and from a module with ordinary tests but no comparisons. It now needs compiled tests (`${project.build.testOutputDirectory}`), which a parent POM never has; the other module still warns, since the plugin can't tell it from a misplaced results directory, and the README says to put `failOn` only in the modules with comparisons.
- **The GitHub actions** (`actions/baseline` and `actions/report`, from 0.3.0; used as `fobrado21/verdict4j/actions/baseline@v0.3.0`): composite actions, bash scripts beside each `action.yml`. Two, around the user's own build step, because a composite action can't have a post step, so it couldn't run "after the build, always" while wrapping it; and the user keeps their build command, its secrets and its setup. Not at the repository's root: there are two, and their folders say which is which.
  - **`baseline`** (before the build) outputs the ref for `-Dverdict4j.baseline.ref`, `origin/<base branch>`, and points it at the right commit. On a pull request the default checkout is the merge commit GitHub made, one commit deep. Its first parent is the base branch as it was then; the branch's tip now may have moved on, and a prompt edited there since would count as the pull request's change, reversed: the mistake 3a fixed for a branch that's behind, back through the fetch. So when the run is for a pull request's merge ref (`GITHUB_REF` is `refs/pull/*/merge`), the base asked for is that pull request's (`GITHUB_BASE_REF`), and `HEAD` is `GITHUB_SHA` with two parents, it fetches `HEAD` two levels deep (so git also finds that parent as the merge base, and the label reads "origin/main at abc1234" with no fallback note) and sets `refs/remotes/origin/<base>` to the first parent. Anything else (a pushed branch whose tip merged `main` in also has two parents, but its first is the branch's own previous commit; or another base than the pull request's): the branch fetched by name with the explicit refspec, and in a shallow clone a warning that changes made on the base since would count. It logs `HEAD`'s parents beside the event's `pull_request.base.sha`. Not a pull request: an empty ref and a notice.
  - **`report`** (after the build, `if: always()`) never changes the job's result; the build's step does that.
    - Where the plugin's `prepare` left its marker but there's no `summary.md`, or one older than the marker or a results file, the build stopped before `verify` (a failed test): it runs `verdict4j:report` for that module. Told by the summary, which only the plugin writes; `report.md` is also each test JVM's own, written just before its last results file, so their times could tie. The goal runs as `-N -f module/pom.xml verdict4j:report`, with `./mvnw` if the directory has one, else `mvn`, or the `maven` input, which takes any `-P` or `-D` the POM needs, since the goal doesn't see the build's flags. Its exit code is ignored: with `failOn` in the POM it fails after writing.
    - Every module's `report.md` goes to the job summary (a step holds 1 MiB; if they don't fit, their summaries do). The comment is a header (a hidden `<!-- verdict4j:<key> -->` marker, the head commit, a link to the run) and each module's `summary.md`, under 60,000 bytes (a comment holds 65,536 characters, and a character is at least a byte); longer, a short one pointing at the run. Nothing is cut in the shell.
    - **One comment per pull request and key, updated in place:** found by its marker among comments by a bot, or by the token's own user when the token can say who that is (a personal one; the workflow's token can't), paginated, so a person's comment that quotes the marker is never edited. A new one only when something was compared or stopped (from the results files): a pull request that touches no prompt gets none. An existing one is always updated, so its verdicts never outlive a push that undid the change. `key` tells apart several jobs, such as a matrix.
    - The step's `comment` output says what happened: `posted`, `updated`, `none` or `refused`.
    - **A token that can't comment** (a fork's pull request, no `pull-requests: write`, Dependabot) gives a notice and exit 0; the report is in the job summary. The actions never recommend `pull_request_target`, which would run a fork's code with the repository's secrets. It needs `gh` (every GitHub-hosted runner has it), with `GH_TOKEN` set from the `github-token` input.
  - **No input or event field is pasted into a script:** everything reaches the scripts through `env`, and the comment body goes to `gh` as a file. Module paths are shown in code spans with backticks replaced.
  - **Tests:** `actions/test/run.sh` (bash, run by the Actions workflow) checks the baseline on real repositories (an `origin` whose base branch moved after the merge commit, cloned one commit deep: `origin/main` lands on the first parent and is the merge base; the fallback warns) (and that a pushed merge commit, or another base than the pull request's, takes the fallback), and the report with stand-ins for `gh` and Maven: a new comment, an update, no new comment when everything was skipped and an update when one exists, a stopped comparison, a refused token (its notice at the start of a line), a personal token's login, no pull request, comments off, a missing or an earlier build's summary, several modules, a too-long body, another key, no report, and the `comment` output each time.
  - **The real run:** the Actions workflow runs both actions on `.github/action-test` (a project set up as a user's, with the plugin and stand-in models): once as the pull request has it, checking that the baseline label names the merge commit's first parent, then with the prompt edited and compared with `HEAD`, checking it comes out "better", then with a build that stops at the tests (`-Dverdict4j.level=2`), checking the report action ran the report goal and its summary lists both comparisons as stopped. It posts a real comment on the pull request, and checks the action says it posted or updated it. A second job with a read-only token checks the report action stays green and says `refused`.
    - **Only on pull requests that touch what it tests** (a `paths:` filter, the owner's choice on 2026-12-19), since it comments on every pull request it runs on: `actions/**`, `.github/**`, the plugin, and the core files behind what the actions read (`internal/`, `ResultFiles`, `MarkdownReport`, `GitBaseline`). `main` requires no checks, so a skipped workflow blocks no merge; a required check would need this revisited.
  - **The first real run (2026-12-17, PR #20), the first `actions/checkout` run of any of this:** `HEAD` was the merge commit `d3d7b58`, its parents `7ff0c66` (`main`) and `0ef27cf` (the pull request's head), and the event's `pull_request.base.sha` was the same `7ff0c66`. `origin/main` was pinned there, and the label read "origin/main at 7ff0c66" with no fallback note. **`pull-requests: write` alone was enough to comment** (GitHub's docs don't say which permission the issue-comment endpoints need). The read-only token's POST got HTTP 403 "Resource not accessible by integration" (its GET of the comments worked, the repository being public), and the job stayed green. The comment, read back and rendered through GitHub's Markdown API (nothing posted), showed its table and linked the commit. Two fixes came from it: `gh` prints the 403's response on stdout, which pushed the notice off the start of its line, where GitHub reads workflow commands; and a blank line now separates the header from the table, which GitHub didn't need but other renderers do. Later runs on the same pull request updated that one comment in place (the `comment` output read `updated`), and a build stopped at the tests (`-Dverdict4j.level=2`) had its report goal run by the action, whose summary listed both comparisons as stopped, with the reason.
- **The sample project** (`samples/support-reply`) is built like an outside project, and CI builds it after `./mvnw install`.
  - It has no parent, imports `verdict4j-bom`, and uses its own JUnit (6.0.3), so it is also the first real check of the BOM and of the floor-compiled extension running on JUnit 6. It is not a reactor module: Maven 3 can't import a BOM from the same reactor.
  - It shows three comparisons on 40 cases: a prompt change and a JSON format fix (both "better"), and a model switch ("can't tell yet").
  - From 0.3.0 it declares the Maven plugin, so `verify` ends with a line per comparison and one report. CI runs it in two test JVMs with `failOn=worse`, and the job summary shows the gathered report.
  - From 0.2.0 its stand-ins carry made-up prices ($2 and $8 per million tokens in and out for today's model, a tenth for the smaller one), so every summary has cost lines: the prompt change is better and 20% dearer, the model switch can't tell on quality and is 90% cheaper. The verdicts are the same as on 0.1.0: the fake's answers didn't change, only their token counts were added.
  - **Its stand-in models are seeded, so its verdicts are fixed.**
    - The model switch (93% vs 91%) came out "worse" about 1 time in 8: 113 of 900 seed pairs, split across small seeds (9.7%), seeds from one million (15.3%) and random 64-bit seeds (12.7%). The rates are flat within noise, so small seeds have no weakness.
    - The first seeds tried (3 and 4, then 5/6 and 7/8) all came out "worse", which was luck.
    - Before changing the seeds, the fake model was checked: over 400 seed pairs it averaged 92.96% and 90.89%, with a median gap of -2.0 points.
    - The seeds now used (9 and 10) give the common outcome, and the test's comment says so.
  - The README numbers come from running the sample. Nothing checks them, so refresh them if the fake model or the summary changes.
- **The JUnit extension** (`verdict4j-junit`, package `io.github.fobrado21.verdict4j.junit`):
  - Public surface: `@Cases("cases/x.jsonl")` on a method `(Case c, V version)`, with `runs`, `concurrency` and `failOn`, plus one `@Baseline` and one `@Candidate` method returning the versions (static or not, no parameters). The extension class itself is package-private.
  - **A scored method takes a third parameter, `Score`, and records one finite number per run** (from 0.2.0). A test method can't return its score: checked with JUnit's test kit, a `@Cases` method returning `double` never ran on 5.10.5 (no message at all) or 6.1.3 (a discovery warning, "must not return a value. It will not be executed"). Recording none or twice stops the comparison and names the case.
  - **How it works:** `@Cases` is meta-annotated with `@Test` and `@ExtendWith`. The extension's `InvocationInterceptor` skips JUnit's own call of the method and runs `Experiment`, calling the method once per case, run and version through `ReflectionSupport.invokeMethod`. That unwraps exceptions, so a failed check arrives as an `AssertionError`, and it works on package-private classes. Parameters are resolved as placeholder nulls for the skipped call.
    - So the whole comparison is **one test entry**. `@BeforeEach` runs once around all the runs, and every run shares one test instance.
  - Case files are found on the test classpath from its root: `cases/x.jsonl` is `src/test/resources/cases/x.jsonl`.
  - **What fails the test:**
    - Only the verdicts listed in `@Cases(failOn = …)`. The default is none, so the verdict is reported, not enforced; see "Verdict in JUnit" in Decisions. `failOn = Verdict.WORSE` opts in; `{WORSE, CANT_TELL}` demands a confident gain.
    - Always: every run failing on both sides. That is a broken test, which would otherwise read as "can't tell" forever.
    - Configuration mistakes are `ExtensionConfigurationException`s with a fix in the message: a missing case file, fewer than 10 cases, a missing or repeated `@Baseline`/`@Candidate`, or a version of the wrong type. A wrong method signature is a `ParameterResolutionException`.
  - **A failed assumption skips the test, wherever it is.** In the method, `@BeforeEach` or a version method: real-model tests are opt-in, typically with `assumeTrue(apiKey != null)`. Inside the method it arrives wrapped in a `RunFailedException`, which the extension unwraps.
  - Output: the summary is printed to stdout (prefixed `verdict4j: Class.method`) and published as a JUnit report entry under the key `verdict4j`.
  - One `ResponseCache` per test run, in the root store like the report, unless `verdict4j.cache=off`. With `verdict4j.cache=disk` it keeps its files in `verdict4j.cache.dir` (default `.verdict4j/cache`). A directory set with no `verdict4j.cache` at all, or one that can't be created, is an `ExtensionConfigurationException`, the second before any call.
  - `verdict4j.level` sets every comparison's interval level for the run (a `PairedBootstrap` with that level; 0.95 by default). Anything but a number strictly between 0 and 1 is an `ExtensionConfigurationException` that suggests 0.99. One level for the run, not per method: it's a policy for a build's gate.
  - **One Markdown report per test run** (`RunReport`, kept in the root context's store, which lives exactly one run). It goes to `target/verdict4j/report.md`; the JUnit configuration parameter `verdict4j.report.file` moves it, and an empty value turns it off.
    - **Under Gradle (from 0.4.0) the defaults are `build/verdict4j/report.md` and `build/verdict4j/results`**, chosen when the system property `org.gradle.test.worker` is set, which Gradle sets in its test JVMs (checked on Gradle 9.9; the working directory is the module's, as under Maven). In a field trial on a Gradle project, 0.3.0 left a stray `target/verdict4j` that the project's `.gitignore` doesn't cover. An IDE that runs a Gradle project's tests itself, without Gradle, still gets `target`.
    - Everything about recording a comparison (building its entry, which renders its section, then the report and the results file) is guarded: a failure there, a `LinkageError` from mismatched verdict4j jars included, is a warning on stderr, so it can't fail a comparison that worked or replace the exception a test failed with.
    - Rewritten after each comparison, sorted by title, so it is complete whenever the run stops and the same whatever order tests ran in. Titles are `SimpleClass.method`, or the full class name when two classes share a simple name.
    - A report that can't be written prints a warning and never fails the test.
    - **It covers one test JVM.** With Surefire's `forkCount=2` or `reuseForks=false`, the sample's report kept 1 of its 3 comparisons: each JVM rewrote the file. Merging inside the extension would need to tell another JVM of this run from a file left by an earlier run, which it can't. The Maven plugin knows where a build starts, so it gathers every JVM's results files into one report.
    - From 0.3.0 it lists comparisons that stopped (`RunFailedException`, a configuration mistake) and those that were skipped (nothing they read changed, a failed assumption), each with its reason. Before, a stopped comparison was left out, so a report could look clean beside a failed test.
    - CI appends the sample's report to the GitHub Actions job summary (in the JUnit 6 job), so each run shows one.
  - Tests use JUnit's `EngineTestKit` on nested fixture classes, which Surefire doesn't discover by itself; each test asserts its fixture's test actually started.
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
    - Correcting for small samples (for example bootstrap-t, or an expanded percentile) is an open option. Evidence so far: bootstrap-t held 4.3–5.4% on 1–5 scores at 40 cases, but did worse than the percentile interval on heavy-tailed costs (see the cost and latency rules above).
  - The calibration tests:
    - The no-change and coverage tests use 200 cases, where 5% should hold. Their bands are about ±3 standard errors and were set before the results were seen. Every simulation gets its own bootstrap seed; one shared seed would give every dataset the same resampling plan.
    - On five master seeds, every check stayed in its band. Coverage was 93.8–95.6%. Big changes were called in the right direction at least 98.1% of the time, and never in the wrong direction.
    - Longer paths are calibrated too, on five master seeds each:
      - Seeded scorers, then `RepeatedRuns`, then the bootstrap (in core). With no change at 200 cases: 4.4–5.8%.
      - The fake model, then averaged runs, then the bootstrap (in `verdict4j-fake`). Two fakes with no change: 5.0–5.8%. One fake with two prompts: 5.3–6.0%.
      - On every path, a big gain at 40 cases was called better at least 99.4% of the time and never worse.
- **The public API stays small.** Everything not meant for users is package-private or in an `internal` package.
- **What gets published**, set up in the parent POM (and repeated in the BOM's, which has no parent):
  - Seven POMs (the parent too, since the modules name it) and a jar, sources and Javadoc for core, fake, junit, openai and the Maven plugin: 22 files, each signed (18 before 0.3.0).
  - Sources and Javadoc are built in every build, not only at release, so CI catches a broken Javadoc comment on JDK 17 and 25. Javadoc runs every doclint check but `missing` (an `@param` that repeats the name says nothing) and fails on any warning: a broken `{@link}` fails the build. It leaves out `*.internal` packages.
  - Maven appends a module's name to an inherited `<url>` and `<scm>` URLs, so core's POM pointed at `github.com/fobrado21/verdict4j/verdict4j-core`. The `child.*.inherit.append.path="false"` attributes on the parent stop it; published URLs can't be fixed later.
  - `BomTest` (in core, since the BOM has no code) fails the build when the BOM's version differs from the parent's or it doesn't manage every module but itself, in the parent's order. Both failures were seen before it was trusted. The Maven plugin is left out on purpose: importing a BOM sets dependency versions, never plugin versions, so listing it would only look as if it did.
  - **The dry run (2026-12-15):** the repo copied and set to 0.1.0, signed with a throwaway key made in the session's scratchpad, `deploy -Prelease -DskipUpload=true -Dmaven.install.skip=true`. The bundle held the 18 files above, each with a signature and MD5, SHA-1, SHA-256 and SHA-512. `gpg --verify` passed on all 18, the 72 checksums matched, the Javadoc jar had only public API, and the classes were Java 17 (major 61). Nothing was uploaded.
  - **The second dry run (2026-12-19),** for 0.3.0 and the new `maven-plugin` packaging, the same way, with every test and the plugin's integration builds inside `deploy -Prelease`: the bundle held the 22 files above, each signed and with four checksums; all 22 signatures verified and all 88 checksums matched. The plugin's jar carries its descriptor (`prepare` at `initialize`, `report` at `verify`, Maven 3.9.0, Java 17), its Javadoc only the two goals, and its POM `maven-plugin` packaging with the prerequisite. Core's jar holds `internal.Results` and its Javadoc leaves `internal` out. Every class checked is Java 17 (major 61). The bundle was zipped with backslashes, as on Windows before; the release runs on Linux.

## Phases

| Phase | Scope |
|---|---|
| **1. Core** (done: 0.1.0) | The case dataset (JSONL); repeated runs; exact checks; the paired bootstrap comparison and the verdict; a console and Markdown report; the JUnit extension; the fake model; one real provider. |
| **2. Judge + cost** (done: 0.2.0) | The blind AI judge with a measure of its reliability (score the same answer twice); tokens, cost and latency; a response cache, so the baseline is not paid for twice. |
| **3. CI** (done: 0.3.0) | The baseline from a git branch (the base branch's files, in one run); a Maven plugin that gathers every test JVM's results into one report and gates the build; GitHub actions, in this repository, that find the base and post the verdicts on the pull request. |
| **4. Smart runs** (next; see the field trials below) | Estimate how many cases settle an unclear result; stop early when the result is confident; a budget cap. |
| 5. Reach | More providers; adapters for Spring AI and LangChain4j; a Gradle plugin. |
| 6. History | Quality, cost and latency over time, on a static HTML dashboard. |

**Field trials (2026-12-20).** 0.3.0 was tried on five open-source apps with an LLM feature, on a local Ollama: two Spring pet clinic chatbots (Spring AI, LangChain4j), LangChain4j's customer-support example, Microsoft's LangChain4j course and a Spring AI text classifier built with Gradle. Each needed one test dependency, one test class and one case file, with no version conflict anywhere (Spring Boot 3.5 to 4.1, JUnit 5.12 to 6, Java 17 to 25). Verdicts: can't tell, better, worse, better, better, each explainable from the failure reasons. Findings:
- **In five of five, every call went through Spring AI or LangChain4j,** so tokens, cost, latency, the response cache and the baseline from git reached none of them. That argues for the Phase 5 adapters before or beside Phase 4, whose budget cap needs cost measured at all.
- Fixed in 0.4.0: Gradle's output directory, the baseline's failure reasons in the report, a run timeout, the plugin failing ungated builds over its own trouble, and README recipes for framework objects as versions, a conversation id per run, streamed answers and Gradle.

**Releases:** `main` is at `0.4.0-SNAPSHOT`, and `verdict4j.api.baseline` is `0.3.0`. Steps in `RELEASING.md`.
- **0.3.0**, all of Phase 3: the baseline from a git branch, results files, the Maven plugin with its gate, and the GitHub actions. Published to Maven Central on 2026-12-19 (the owner's time; about 05:50 UTC on the 20th), tag `v0.3.0` on `42407d0`. Its release pull request also declared the plugin in the sample's POM, which couldn't happen sooner: the sample's POM named 0.2.0, which had no plugin.
  - The workflow took 1 minute 42 seconds, the plugin's three integration builds included, and the Portal validated the upload, the first of a `maven-plugin` artifact and of a bundle zipped on Linux.
  - Maven Central served all 22 files and their signatures by the time the owner reported Publish, and its metadata named 0.3.0 the latest release. Each signature was good against the owner's key, by its full fingerprint, and each SHA-1 matched.
  - The sample, built from an empty local repository, ran on 0.3.0 from Central, its plugin resolved from Central as a plugin, and gave its README's verdicts and costs.
  - The tag holds both GitHub actions. The README's workflow as written, with `@v0.3.0`, hasn't run yet: the Actions workflow runs them from the checkout (`./actions/…`).
- **0.2.0**, all of Phase 2: tokens, latency and cost; the response cache in memory and on disk; scores; the blind judge. Published to Maven Central on 2026-12-16 (the owner's time; 02:4x UTC on the 17th), tag `v0.2.0` on `22a654c`. Its release PR also priced the sample's stand-ins, which couldn't happen sooner: the sample's POM named 0.1.0, which has no `Price`.
  - The workflow took 56 s and the Portal validated the upload 5 s after it. Maven Central served all 18 files by the time the owner reported Publish; each signature was good against the owner's key and each SHA-1 matched. The sample, built from an empty local repository, ran on 0.2.0 from Central and gave its README's verdicts and costs.
  - The run warned that setup-java v6 deprecates `server-username` and `server-password`; its `action.yml` calls them aliases of `server-username-env-var` and `server-password-env-var`, which the workflow now uses. The next release is the first to run with them.
- **Next, not a blocker:** keep a judge's calls in the response cache.
- **0.1.0**, the first and all of Phase 1, plus parallel calls. Published to Maven Central on 2026-12-15 (the owner's time; 03:2x UTC on the 16th), tag `v0.1.0` on `6ad3605`.
- What the first real release showed:
  - Signing up to the Portal with GitHub granted `io.github.fobrado21` with no extra step.
  - A mistyped fingerprint made `gh secret set` store an empty `MAVEN_GPG_KEY` and still report success; `RELEASING.md` now guards the export.
  - keyserver.ubuntu.com served the new key on some requests only for about 10 minutes (3 of 10, then 11 of 20), then on all of them.
  - The Portal validated the first upload, with the POM metadata inherited from the parent. The workflow took 48 s to build, test, sign and upload.
  - Maven Central served all 18 files within 10 minutes of Publish, each signature valid against the owner's key. The sample, built as an outside project with nothing local to fall back on, then ran on 0.1.0 from Central and gave its usual verdicts.

## How to work here

- **A test defines "done"** before the code. Tests ship with the change.
- **Changes go through pull requests.** Work on a branch, open a PR with a clear description, and let CI pass on it. The owner reviews and merges; prefer "Create a merge commit", so each commit stays in the history.
- **Code, comments, commits and docs are in English.**
- **Write like a person, and keep it short.** Comments explain why, not what the code already says. No filler in comments, commit messages or docs.
- When a decision is made, update this file in the same change.
