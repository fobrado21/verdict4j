# verdict4j

[![Maven Central](https://img.shields.io/maven-metadata/v?metadataUrl=https%3A%2F%2Frepo1.maven.org%2Fmaven2%2Fio%2Fgithub%2Ffobrado21%2Fverdict4j-core%2Fmaven-metadata.xml&label=Maven%20Central)](https://central.sonatype.com/artifact/io.github.fobrado21/verdict4j-core)
[![CI](https://github.com/fobrado21/verdict4j/actions/workflows/ci.yml/badge.svg)](https://github.com/fobrado21/verdict4j/actions/workflows/ci.yml)
[![License](https://img.shields.io/badge/license-Apache--2.0-blue)](LICENSE)

*Is your prompt change better than a coin flip?*

You rewrote a prompt, moved to a cheaper model, or your provider shipped a new version. Is the feature better now, worse, or about the same? LLMs answer differently on every run, so trying a few examples or comparing two averages won't tell you.

verdict4j runs the same cases before and after the change, several times each, and compares every case with itself. You get one of three answers:

- **better**: the change helped, and the data is clear about it
- **worse**: the change hurt, and the data is clear about it
- **can't tell yet**: the difference could be noise, so you need more cases

"Clear" means a 95% confidence interval for the change that sits entirely on one side of zero.

It's a Java library for teams that ship features on an LLM, with Spring AI, LangChain4j or a plain SDK. Comparisons run as JUnit tests, or from plain Java. It's on Maven Central; [Setup](#setup) shows the two dependencies.

**Where it fits.** Evaluators score answers: the Spring AI evaluators, Dokimos, or promptfoo in JavaScript. verdict4j answers the question that comes after a change: between two versions, is the difference real or noise? Anything that can fail an answer can be its check, an evaluator included.

## Quick start

Write your cases, one JSON object per line, in `src/test/resources/cases/support.jsonl`:

```
{"id": "order-1", "input": "Where is order 4101?", "expected": {"orderNumber": "4101"}}
{"id": "order-2", "input": "Has order 4102 shipped yet?", "expected": {"orderNumber": "4102"}}
```

At least 10 cases; 40 or more gives a sharper answer. With few cases the 95% runs a little loose: with no real change, a "better" or "worse" verdict comes up about 1 time in 10 with 10 cases, and about 1 time in 16 with 40.

Then a test. `@Baseline` returns what you have today, `@Candidate` the change, and the `@Cases` method checks one answer:

```java
import static io.github.fobrado21.verdict4j.Checks.check;

class SupportReplyTest {

    static final Model MODEL = ...; // your model

    @Baseline
    static PromptUnderTest current() {
        return PromptUnderTest.fromResource("prompts/support-v1.txt", MODEL);
    }

    @Candidate
    static PromptUnderTest changed() {
        return PromptUnderTest.fromResource("prompts/support-v2.txt", MODEL);
    }

    @Cases("cases/support.jsonl")
    void repeatsTheOrderNumber(Case c, PromptUnderTest reply) {
        check(reply.run(c.input())).contains(c.expected("orderNumber"));
    }
}
```

Every case runs 5 times on each version, and the test prints:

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

The new prompt is better, and its longer instructions cost a fifth more per answer. The cost lines appear once you give the model its price; these come from the sample's stand-in models and their made-up prices.

If no case varied between runs, as happens with a model that answers the same way every time, a note says that 1 run per case would have given the same result for fewer calls.

A Markdown report of every comparison in the run goes to `target/verdict4j/report.md` (under Gradle `build/verdict4j/report.md`, from 0.4.0, not yet released): an overview table, then each comparison with its cases. Under "worse" it lists the cases the change broke. From 0.4.0 (not yet released), under "better" it lists the cases the change fixed, and the case tables give the first reason each side failed, not just the candidate's. Whatever the model wrote is shown as code, so an answer can't add a link, an image, HTML or a GitHub mention to the page. Set `verdict4j.report.file` in `src/test/resources/junit-platform.properties` to move it, or to an empty value to turn it off. Without JUnit, `MarkdownReport.render(results)` gives the same text.

From 0.3.0, the report also lists the comparisons that stopped before a verdict (a failed model call, say) with the error, and those that were skipped with the reason.

The report covers one test JVM. Maven and Gradle use one by default, but with Surefire's `forkCount` above 1 or `reuseForks=false`, each JVM rewrites the file and only the last one's comparisons are left in it. From 0.3.0, each comparison also leaves a results file in `target/verdict4j/results` (`build/verdict4j/results` under Gradle), which [the Maven plugin](#one-report-for-the-whole-build-and-a-gate-from-030) gathers into one report; set `verdict4j.results.dir` to move them, or to an empty value to turn them off.

By default the verdict is reported and the test passes. `@Cases(value = "...", failOn = Verdict.WORSE)` makes a confident regression fail it. Expect the occasional false alarm: with no real change and 40 cases, about 1 test in 30 still comes out "worse".

[samples/support-reply](samples/support-reply) is a complete project that runs without an API key, on stand-in models.

### Checks

`check(answer)` has `contains`, `containsIgnoringCase`, `doesNotContain`, `matches`, `containsPattern`, `isValidJson` and `hasJsonField("/order/status", "shipped")`. A failed check fails that run, and so does an assertion from AssertJ or JUnit, so you can use those too.

### A model is one method

`Model` takes a system prompt and a user message and returns the reply, so any client fits:

```java
Model model = request -> ModelResponse.of(
        yourClient.reply(request.systemPrompt(), request.userMessage()));
```

### OpenAI, or a model on your own machine

`verdict4j-openai` gives you a `Model` on the official OpenAI Java SDK:

```java
Model model = OpenAiModel.fromEnv("your-model");          // reads OPENAI_API_KEY
Model cooler = model.withSettings(p -> p.temperature(0.2)); // compare settings too
```

It uses the Chat Completions API, which OpenAI-compatible servers speak as well. Set `OPENAI_BASE_URL` (for Ollama, `http://localhost:11434/v1`) and `OPENAI_API_KEY` to any value, and the runs cost nothing.

Real calls cost money, so make those tests opt-in, and they're skipped otherwise:

```java
@BeforeEach
void needsAKey() {
    assumeTrue(System.getenv("OPENAI_API_KEY") != null, "no OpenAI key");
}
```

Good to know:

- Calls run one at a time unless you ask for more: `@Cases(value = "...", concurrency = 8)`, or `Experiment.withConcurrency(8)`. The verdict is the same either way.
  - With more than one, your `@Cases` method runs on verdict4j's threads, several at once. It mustn't change shared state, and anything tied to the test's thread (a transaction, a security context, logging MDC) isn't there.
  - More calls at once hit rate limits sooner, so raise `maxRetries` along with it.
  - How much faster it gets depends on the server. A local Ollama handles one request per model at a time unless `OLLAMA_NUM_PARALLEL` says otherwise (the default is 1, except on Apple's MLX backend). Each slot needs memory: on a 4 GB GPU, 4 slots pushed a 3B model partly onto the CPU and slowed every call, while 2 slots kept it on the GPU and ran 400 calls in 155 s instead of 236 s.
- The SDK retries timeouts, rate limits and server errors twice. A call that still fails stops the comparison, rather than counting as a wrong answer. Its default timeout is 10 minutes per call, so for long runs give the client more retries and less patience: `OpenAiModel.of(OpenAIOkHttpClient.builder().fromEnv().maxRetries(5).timeout(Duration.ofMinutes(2)).build(), "your-model")`.
- An empty reply or a refusal is an answer: checks fail it, and the run scores 0. So does an answer cut off by a token limit, if the check needed the missing part.

A version doesn't have to be a prompt. `@Baseline` and `@Candidate` can return a model, or your whole pipeline; the `@Cases` method takes whatever they return.

### With Spring AI or LangChain4j

When your app talks to the model through a framework, a version is the framework's object, built twice. This is from a field trial on Spring's pet clinic chatbot, whose system prompt Spring AI reads from a file:

```java
@SpringBootTest
class ChatbotPromptTest {

    @Autowired ObjectProvider<ChatClient.Builder> builders;
    @Autowired ChatMemory chatMemory;
    @Autowired PetclinicTools tools;

    @Baseline
    ChatClient current() {
        return chatbot(PromptFile.read("prompts/system.st"));    // PromptFile: from 0.4.0, not yet released
    }

    @Candidate
    ChatClient looksItUp() {
        return chatbot(PromptFile.read("prompts/system.st") + "\nCall the tool that lists the owners, and answer only from it.");
    }

    @Cases(value = "cases/owners.jsonl", runs = 2)
    void answersFromTheClinicsData(Case c, ChatClient chatbot) {
        String answer = chatbot.prompt().user(c.input())
                .advisors(a -> a.param(ChatMemory.CONVERSATION_ID, UUID.randomUUID().toString()))
                .call().content();
        check(answer).containsIgnoringCase(c.expected("answer"));
    }

    // As the app builds its chatbot, with the system prompt given.
    private ChatClient chatbot(String system) {
        return builders.getObject()
                .defaultAdvisors(MessageChatMemoryAdvisor.builder(chatMemory).build())
                .defaultSystem(system)
                .defaultTools(tools)
                .build();
    }
}
```

- When the framework reads the prompt itself, from a file or an annotation, read it in the version method and give it to the builder, as above. `PromptFile.read` (from 0.4.0, not yet released) reads a UTF-8 file from the classpath, `src/main/resources` included; with it, a test can also [compare the file with a git branch](#compared-with-a-git-branch-from-030). With LangChain4j, declare the service interface again without its `@SystemMessage`, and pass the text to `AiServices.builder(...).systemMessageProvider(id -> prompt)`, with the text read before, not inside the lambda.
- Give every run a conversation of its own. Chat memory would otherwise carry one run's answer into the next, and the runs wouldn't be independent.
- A streamed answer is one run once it's whole, so wait for it:

  ```java
  CompletableFuture<String> answer = new CompletableFuture<>();
  assistant.chat(UUID.randomUUID(), c.input())
          .onPartialResponse(token -> { })
          .onCompleteResponse(response -> answer.complete(response.aiMessage().text()))
          .onError(answer::completeExceptionally)
          .start();
  check(answer.get(5, TimeUnit.MINUTES)).containsIgnoringCase(c.expected("answer"));
  ```

- Version methods can use injected beans; with `concurrency` above 1, mind that runs leave the test's thread.
- The framework may retry where verdict4j doesn't. Spring AI retries a failed call up to 10 times, with waits growing to 3 minutes: with the model server down, a comparison stopped only after 22 minutes. Give the runs [a limit](#a-call-that-never-returns-from-040-not-yet-released), or fewer retries in the framework's settings for tests.
- Not yet: the response cache keeps only answers to calls through `PromptUnderTest`, so it doesn't reach a framework's own calls. Tokens, cost and latency do from 0.4.0, with [Spring AI](#tokens-cost-and-latency-with-spring-ai-from-040-not-yet-released) and [LangChain4j](#tokens-cost-and-latency-with-langchain4j-from-040-not-yet-released).

### Tokens, cost and latency with Spring AI (from 0.4.0, not yet released)

Add `verdict4j-spring-ai` and import it into the test. Every `ChatModel` bean is measured, also the one inside the app's own `ChatClient`, so a test that calls the app's service needs nothing else:

```xml
<dependency>
  <groupId>io.github.fobrado21</groupId>
  <artifactId>verdict4j-spring-ai</artifactId>
  <scope>test</scope>
</dependency>
```

```java
@SpringBootTest(properties = {"verdict4j.price.input=0.15", "verdict4j.price.output=0.60"})
@Import(MeteredChatModels.class)
class ClassificationTest { ... }
```

A field trial on a Spring AI classifier, on a local model through Ollama, with no price set:

```
latency    159 ms -> 122 ms per answer, -23%, 95% interval -75% to +5%
tokens in  46 -> 92 per answer, +101%
tokens out 3.3 -> 3.4 per answer, +5%, 95% interval -2% to +13%
```

Ollama's own counts for the same 240 calls averaged 45.6 and 91.6 tokens in, 3.26 and 3.43 out. On a chatbot whose answers each took two model calls (a tool call, then the reply), verdict4j's 4058 and 4109 tokens in per answer matched Ollama's 4058.0 and 4109.4.

- The price is in dollars per million tokens, as on the provider's pricing page; without it there's no cost line. Set both or neither.
- The model keeps its class (it's a subclass proxy), so code that asks for an `OllamaChatModel` still gets one. Outside a comparison it works as it always does.
- Without Spring wiring: `MeteredChatModels.of(chatModel)`, or `of(chatModel, price)`.
- Measured: every `call(Prompt)`, which is how a `ChatClient` calls its model, tool calls included. A stream, or a call through another entry point such as `call(String)`, can't be measured yet: the run it's in reads as "not measured" rather than cheaper than it was. So does a call made on a thread no run is bound to.
- Spring AI reports a count the provider didn't send as 0. A call always reads at least one token, so 0 tokens in reads as unknown, never free.
- It runs on Spring AI 1.0 to 2.1, with the app's own Spring AI.

### Tokens, cost and latency with LangChain4j (from 0.4.0, not yet released)

Add `verdict4j-langchain4j`, and give its listener to the model, as LangChain4j's own observability is given. The model keeps its class:

```xml
<dependency>
  <groupId>io.github.fobrado21</groupId>
  <artifactId>verdict4j-langchain4j</artifactId>
  <scope>test</scope>
</dependency>
```

```java
ChatModel model = OllamaChatModel.builder()
        ...
        .listeners(List.of(MeteredChatModels.listener()))
        .build();
```

With LangChain4j's Spring Boot starters (OpenAI's and Ollama's were checked), make it a bean in the test, and they give it to the models they build:

```java
@TestConfiguration
static class Metering {
    @Bean
    ChatModelListener verdict4j() {
        return MeteredChatModels.listener();
    }
}
```

A streaming model with tools needs one more step: wrap the model you give `AiServices`. The tool loop makes its next call from the model's callback thread, and the wrapper ties that call to its run:

```java
AiServices.builder(Assistant.class)
        .streamingChatModel(MeteredChatModels.of(streamingChatModel))
        ...
```

A field trial on Spring's pet clinic chatbot for LangChain4j, on a local model through Ollama: streamed answers, tools and retrieval, two runs at a time, the listener given by the Spring Boot starter, and the wrapper:

```
latency    27.23 s -> 26.29 s per answer, -3%, 95% interval -16% to +8%
tokens in  3491 -> 3522 per answer, +0.9%, 95% interval -3.3% to +5.1%
tokens out 37 -> 35 per answer, -4%, 95% interval -21% to +11%
```

Ollama's own counts for the same 234 calls came to 3490.8 and 3521.7 tokens in per answer, 37.05 and 35.45 out. Each answer took two calls or more: the app's own query router, then the reply, after a round trip for a tool whenever the model asked for one.

On another app, whose service keeps its model in a field of the provider's own class and calls `chat(String)`, the listener on the model's builder was all it took. Its "step by step" prompt against its "focused" one: quality can't tell (94.2% → 95.8%), but 118 -> 374 tokens out per answer (+218%) and 3.68 s -> 11.89 s (+223%). Ollama's counts for its 240 calls: 127.05 and 132.05 tokens in, 117.65 and 374.2 out.

- With a price: `MeteredChatModels.listener(Price.usdPerMillionTokens(0.15, 0.60))`, in dollars per million tokens, as on the provider's pricing page. Without one there's no cost line.
- Measured: every call the model tells its listeners about, which is every call through `chat(...)`, `chat(String)` and a tool loop's included, streamed or not. The token counts are the provider's own; a count it didn't send leaves the run's tokens unknown, never 0.
- A call on a thread no run is bound to, a call that fails, and a stream still going when its run ends leave the run "not measured" rather than cheaper.
- Only models with the listener are measured: a call to one without it isn't seen at all, and its run looks cheaper. Give it to every model the app's calls go through, such as a second model for a router or a summary. The starters' bean does that for the models they build.
- The wrapper is a `StreamingChatModel`, not the provider's class. On a model without the listener it measures the calls itself (`of(model, price)` for a cost); with both, each call still counts once.
- It runs on LangChain4j 1.0 to 1.25, with the app's own LangChain4j.

### A call that never returns (from 0.4.0, not yet released)

verdict4j doesn't retry, and it waits as long as a call takes. A request that hangs, such as one to a server still waiting for bytes that never come over a client with no read timeout, holds the comparison and the build with it. Give every run a limit in `src/test/resources/junit-platform.properties`:

```
verdict4j.run.timeout=5 m
```

- A run that takes longer stops the comparison with an error that names the run. It never counts as a failed run, which would make the slower side look worse, so set the limit well above your slowest run: it's for hangs, not speed.
- At concurrency 1 the run is on the test's own thread, which verdict4j interrupts. Java's `HttpClient`, a retry's wait, most blocking waits and `verdict4j-openai`'s models give way, but a call that ignores interrupts holds on until it returns.
- Above 1, the comparison stops within seconds even then, and a call still going is left to end on its own thread.
- A request that was waiting is abandoned, not cancelled: the server may still be working on it, until it answers or the client's own timeout ends it. That's on a daemon thread, so it can't keep your JVM alive.
- The value is a whole number and `ms`, `s`, `m` or `h`. Without JUnit: `Experiment.withRunTimeout(Duration.ofMinutes(5))`.
- JUnit's own `@Timeout` on the `@Cases` method limits the whole comparison instead.
- A timeout on the client is still worth having: it's what ends the call itself.

### Cost and latency (from 0.2.0)

Give a model its price, from your provider's pricing page; verdict4j ships no price list, since prices change:

```java
static final Model MODEL = OpenAiModel.fromEnv("your-model")
        .withPrice(Price.usdPerMillionTokens(0.15, 0.60));   // dollars per million tokens in, out
```

Every answer then counts its time, tokens and cost, and the summary compares them. This is the sample's prompt change on a small local model through Ollama, with a made-up price:

```
latency    531 ms -> 656 ms per answer, +23%, 95% interval +9% to +37%
tokens in  48 -> 66 per answer, +38%
tokens out 21 -> 28 per answer, +32%, 95% interval +21% to +44%
cost       $0.000020 -> $0.000026 per answer, +34%, 95% interval +27% to +42%
spent      $0.0092 on 400 answers
```

The new prompt was better, and it also cost a third more per answer. Good to know:

- Only calls through `PromptUnderTest.run`, on the run's own thread, are counted. A judge's calls never land on a version's bill.
- Unknown is never 0. If some runs didn't report a figure (a server that sends no token counts, a model without a price), the summary says how many and compares nothing for it.
- Below 1 ms an "answer" is in-process code, not a model call, so latency isn't shown.
- With several runs at a time, latency includes any wait at the server; a note says so.
- With the response cache, `spent` counts only new calls; a `cache` line says how many answers it gave.
- These intervals run a little loose. On simulated data a bit more skewed than the real latency measured, with no real change, about 1 comparison in 13 still shows a change at 40 cases, and 1 in 18 at 200. When a few cases cost far more than the rest, it gets worse. There's no verdict on cost or latency, and nothing fails on them.

### Several metrics, one set of calls (from 0.2.0)

Each `@Cases` method is one metric. Within a test run, a second method over the same versions takes the first one's answers instead of asking the model again, so three metrics cost one set of calls:

```
cache      all 400 answers came from the cache
```

- Each side, case, run and call keeps its own answer. The two sides never share one, even when they're the same version, and repeated runs stay independent.
- The model is told apart by `equals`, which for most models means the same object. Keep it in a `static final` field; a model built anew in each method is simply asked again.
- A cached answer keeps the time, tokens and cost it was recorded with, since they describe the version. The price is applied after the cache, so a new price needs no new calls.
- A failed call keeps nothing. An empty answer or a refusal is an answer, and it's kept.
- By default the cache lasts one test run, in memory; the next section keeps it on disk. Turn it off with `verdict4j.cache=off` in `src/test/resources/junit-platform.properties`. Without JUnit, `Experiment.withCache(ResponseCache.inMemory())` shares one between comparisons.

### Answers kept on disk (from 0.2.0)

Keep the answers between test runs, and a run pays only for what isn't kept yet: a changed candidate, more runs, or the calls a failure cut off. Give each model a name that says what answers, and turn the cache on in `src/test/resources/junit-platform.properties`:

```java
static final Model MODEL = OpenAiModel.fromEnv("gpt-4o-mini-2024-07-18")
        .withSettings(p -> p.temperature(1.0))
        .named("gpt-4o-mini-2024-07-18, temperature 1");
```

```
verdict4j.cache=disk
verdict4j.cache.dir=.verdict4j/cache
```

The second line is the default. Rewrite the candidate's prompt and run again: the baseline comes from disk, and only the candidate is asked. This is the sample's prompt change on a small local model, run a second time with one more line in the candidate's prompt:

```
spent      $0.0022 on 80 answers
cache      80 of 160 answers came from the cache, the oldest from 2026-12-16
latency    not measured: 80 of 160 runs replayed answers from an earlier session, and times from different sessions can't be compared
```

- The name is all the cache knows of a model. Change it whenever the model or a setting changes, or the cache will replay the old answers. A dated model version is safer than an alias the provider moves to new versions; the `cache` line gives the day of the oldest answer it replayed.
- A model without a name is kept in memory only, and the `cache` line says how many answers weren't saved.
- Latency is compared only between answers asked in the same session: last week's server load says nothing about today's. Tokens and cost are compared as usual. A full replay of one earlier run shows the latency it measured; once a comparison's answers span two sessions (a kept baseline, a resumed run, added runs), its latency stays "not measured" until you run it once with `-Dverdict4j.cache=off`, or delete its files.
- A kept baseline is one draw of the model's noise, and every candidate compared with it shares that draw. With no real change, about 1 kept baseline in 10 calls a winner for 1 candidate in 5 or more, nearly always in the same direction. If several candidates all come out "better" against the same kept answers, delete the baseline's files (`baseline-*.json`) and run again.
- Nothing expires: delete files, or the whole directory, to ask again. Each side's files start with its name, so the two sides never share an answer. Every prompt you try leaves its candidate's files behind; `candidate-*.json` is always safe to delete.
- Each file holds one answer, with its prompt and input, in plain text. A new directory gets a `.gitignore`, so git leaves it out; delete that file to commit the answers.
- Several test JVMs can share the directory (Surefire's `forkCount`, say). Two of them asking for the same answer at the same moment both call, and the last one saved is kept: on that first run, two metrics split across JVMs can see different answers.
- A judge's calls aren't kept yet, so a rerun pays for its scores again.
- Without JUnit: `Experiment.withCache(ResponseCache.onDisk(Path.of(".verdict4j/cache")))`.

### Scores instead of pass or fail (from 0.2.0)

Some qualities are a number, not a yes or no: a 1–5 rating of tone, say. Add a `Score` parameter and record one number per run; the comparison is then of average scores:

```java
@Cases("cases/support.jsonl")
void tone(Case c, PromptUnderTest reply, Score score) {
    score.record(rateTone(reply.run(c.input())));   // 1 to 5, higher is better
}
```

- The method still returns `void`. JUnit never runs a test method that returns a value: 5.10 skips it without a word, 6 warns.
- Record exactly one finite number per run. A run that records none or two stops the comparison, and so does a failed check: in a scored run it can't count as a score.
- Higher is better. Record a measure where lower is better negated.
- The summary shows each side's average score and the change in the score's own units, with the same verdict. If every run on both sides scored the same, a warning says the scorer probably isn't telling answers apart.
- Without JUnit: `Experiment.of(cases).compareScores(current, changed, (c, reply) -> rateTone(reply.run(c.input())))`.

### A blind judge (from 0.2.0)

For qualities an exact check can't see, a `Judge` asks a model to score each answer from 1 to 5 against your rubric:

```java
static final Judge TONE = Judge.of(JUDGE_MODEL, "The reply is polite and repeats the order number.");

@Cases("cases/support.jsonl")
void tone(Case c, PromptUnderTest reply, Score score) {
    score.record(TONE.score(c.input(), reply.run(c.input())));
}
```

- It's blind: it sees the rubric, the question and the answer, never which version wrote it. The answer is given to it as data to grade, not instructions, though a model can still be swayed by what an answer says.
- Its reply must end with a whole number from 1 to 5, as in `Score: 4`. Anything else stops the comparison and quotes the reply: an unreadable reply can't become a score.
- The first run of every case is scored twice, on both sides, and the summary says how often the two scores matched: `judge      gave the same score twice on 34 of 40 answers (85%); 160 calls`. That's how consistent the judge is, not whether it's right.
- Its calls are reported on that line, with their cost when the judge's model has a price, and never on a version's bill.
- A judge on the same local GPU as the versions makes the server swap models between calls; give it its own server or a hosted model for long runs.

### Compared with a git branch (from 0.3.0)

Leave out `@Baseline`, and a test compares its `@Candidate` with itself as it was on a git branch: the prompt files it reads through `PromptUnderTest.fromResource`, or `PromptFile.read` (from 0.4.0), are taken from that branch, and everything else stays as it is. The same check scores the old prompt and the new one, in one paired run.

```java
class SupportReplyTest {

    @Candidate
    static PromptUnderTest current() {
        return PromptUnderTest.fromResource("prompts/support.txt", MODEL);
    }

    @Cases("cases/support.jsonl")
    void repeatsTheOrderNumber(Case c, PromptUnderTest reply) {
        check(reply.run(c.input())).contains(c.expected("orderNumber"));
    }
}
```

```
# src/test/resources/junit-platform.properties: locally, your edit against the last commit
verdict4j.baseline.ref=HEAD
```

```
./mvnw verify -Dverdict4j.baseline.ref=origin/main    # in CI, the pull request's base branch: see below
```

```
verdict4j: SupportReplyTest.repeatsTheOrderNumber, baseline from origin/main at 6f763d6
  40 cases, 5 runs each
  baseline   59.5% of runs passed
  candidate  94.0% of runs passed
```

- If no file the candidate reads changed since the branch, the test is skipped and makes no call, so a pull request that doesn't touch a prompt costs nothing and can't raise a false alarm.
- A prompt file that's new since the branch has nothing to compare with, so its test is skipped too.
- The files come from where your branch left the base branch, so changes made on the base branch since then aren't counted as yours. In a pull request's merge commit, which is what CI checks out, that's the base branch's latest commit.
- In CI, the [GitHub actions below](#on-a-pull-request-from-030) find the base for you. By hand: a pull request's checkout is the merge commit GitHub made, one commit deep. With `fetch-depth: 2`, `-Dverdict4j.baseline.ref=HEAD^1` is the base branch as that merge commit has it. Fetching the branch by name (`git fetch --depth 1 origin main:refs/remotes/origin/main`; plain `git fetch origin main` doesn't make `origin/main` in such a clone) gets its latest commit, which may have moved on: a prompt edited there since would count as yours, reversed. A ref the clone hasn't got fails before any call, and says so.
- Without `verdict4j.baseline.ref`, a test with no `@Baseline` is a configuration error that names both fixes.
- Read the prompt inside the `@Candidate` method. One read beforehand and kept in a field would be the same text in both versions, so that's refused rather than run.
- With Spring AI or LangChain4j (from 0.4.0, not yet released), read the prompt file with `PromptFile.read` inside the `@Candidate` method and build the framework's object with the text, as in [the recipe above](#with-spring-ai-or-langchain4j):

  ```java
  @Candidate
  ChatClient current() {
      return chatbot(PromptFile.read("prompts/system.st"));    // the app's src/main/resources/prompts/system.st
  }
  ```

  verdict4j can't tell whether the text is used. A candidate that reads the file and then returns the app's own `ChatClient` bean, which the framework built with today's prompt, compares that prompt with itself: build the object from the text.
- Only files read through `PromptUnderTest.fromResource` or `PromptFile.read` come from the branch. A change in code, such as a new model in Java, or a prompt in an annotation or a Java string, needs `@Baseline` and `@Candidate`, as before.
- Files are found in `src/test/resources`, then `src/main/resources`, relative to the current directory. Set `verdict4j.resource.dirs` if yours are elsewhere, and `verdict4j.baseline.dir` if tests don't run from the module's directory.
- Without JUnit: `GitBaseline.of("origin/main").versions(() -> current())` gives both versions, and which files changed.

### One report for the whole build, and a gate (from 0.3.0)

With Surefire's `forkCount` above 1, each test JVM writes its own report. The Maven plugin gathers them all into one, and can fail the build on the verdicts you choose:

```xml
<build>
  <plugins>
    <plugin>
      <groupId>io.github.fobrado21</groupId>
      <artifactId>verdict4j-maven-plugin</artifactId>
      <!-- The same version as verdict4j's: the BOM can't set it, since a BOM sets no plugin versions. -->
      <version>0.3.0</version>
      <executions>
        <execution>
          <goals>
            <goal>prepare</goal>
            <goal>report</goal>
          </goals>
        </execution>
      </executions>
      <configuration>
        <failOn>worse</failOn>
      </configuration>
    </plugin>
  </plugins>
</build>
```

The sample's three comparisons, run in two test JVMs:

```
[INFO] --- verdict4j:0.3.0:report (default) @ support-reply-sample ---
[INFO] JsonReplyTest.repliesWithJsonForTheRightOrder: better: 56.5% -> 96.5% of runs passed, +40.0 points, 95% interval +33.0 to +47.0
[INFO] ModelSwitchTest.repeatsTheOrderNumber: can't tell yet: 92.5% -> 89.0% of runs passed, -3.5 points, 95% interval -10.0 to +2.5
[INFO] SupportReplyTest.repeatsTheOrderNumber: better: 59.5% -> 94.0% of runs passed, +34.5 points, 95% interval +27.0 to +41.5
[INFO] Report written to /work/support-reply/target/verdict4j/report.md
```

- `prepare` clears what earlier builds left when the build starts, so a test renamed since, or left out with `-Dtest`, isn't counted. `report` runs after the tests (`verify`): one `target/verdict4j/report.md` with every JVM's comparisons, including those that were skipped or stopped before a verdict, and a line for each in the log. Beside it, `summary.md` has just the overview, short enough for a pull request comment.
- `failOn` takes `worse`, `cant_tell` or `better`, comma-separated, also as `-Dverdict4j.failOn=worse`. The report is written first. Once it's set, a comparison that stopped (a failed model call, say) fails the build too. Without it, verdicts are reported, not enforced, as in JUnit.
- Don't also put `failOn` on `@Cases` for the same purpose: a failed test stops Maven before `verify`, so the report goal doesn't run. `mvn verdict4j:report` afterwards still writes the report, from the results files.
- The tests and the plugin must look in the same place. Both default to `target/verdict4j/results` under the module. If you move it, use `-Dverdict4j.results.dir=...`, which both read; a line in `junit-platform.properties` reaches only the tests. With `failOn` set and no results found, the plugin warns instead of passing quietly.
- The gate runs at `verify`, so in CI run `./mvnw verify`, not `test`.
- In a multi-module build, put `failOn` only in the modules that have comparisons: a module with other tests but none of them warns that `failOn` has nothing to check.
- It needs Maven 3.9 or newer.

How often the gate goes red with no real change, measured on the fake model (2,000 simulated builds, five seeds):

| Comparisons that read a changed prompt | 40 cases | 200 cases |
|---|---|---|
| 1 | 3–4% | 2–3% |
| 5 | 11–16% | 10–13% |
| 10 | 18–29% | 16–24% |

- A pull request that changes no prompt can't go red: with a baseline from git, unchanged comparisons are skipped. Comparisons with an explicit `@Baseline` run every time, so each can still raise the occasional false alarm.
- The range covers checks that look at unrelated things in an answer (the high end) and checks that partly agree.
- Set `verdict4j.level=0.99` (in `junit-platform.properties`, or `-D`) for stronger evidence from every comparison: 10 comparisons then go red 4–8% of the time instead of 16–29%. The cost is real changes caught less often: a 10-point drop on 40 cases is called "worse" 41% of the time instead of 64%, a 5-point drop on 200 cases 50% instead of 74%. No setting catches everything: at the usual level, a 5-point drop on 40 cases comes out "worse" only 23% of the time.

### On a pull request (from 0.3.0)

Two GitHub actions, around your own build: one finds what to compare with, the other posts the verdicts on the pull request.

```yaml
name: verdict4j
on: pull_request
permissions:
  contents: read
  pull-requests: write
concurrency:
  group: verdict4j-${{ github.event.pull_request.number }}
  cancel-in-progress: true
jobs:
  compare:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@v7
      - uses: actions/setup-java@v6
        with:
          distribution: temurin
          java-version: '21'
      - id: baseline
        uses: fobrado21/verdict4j/actions/baseline@v0.3.0
      - run: ./mvnw -B verify -Dverdict4j.baseline.ref="$REF"
        env:
          REF: ${{ steps.baseline.outputs.ref }}
          OPENAI_API_KEY: ${{ secrets.OPENAI_API_KEY }}
      - if: always()
        uses: fobrado21/verdict4j/actions/report@v0.3.0
```

- `baseline` points `origin/<base branch>` at the base branch as the pull request's merge commit has it, not at its latest commit, which may have moved on since: an edit made there would count as yours, reversed. It works with the default checkout, one commit deep.
- `report` puts every module's report in the job summary, and the verdicts, from the plugin's `summary.md`, in one comment, updated on each push. If the build stopped at a failed test, it runs `verdict4j:report` first, so the comparisons that finished, and those that stopped, are still there; give it, in `maven:`, any `-P` or `-D` flags your build needs to read the POM.
- A pull request on which nothing was compared or stopped (every comparison skipped, because no prompt changed and none has an explicit `@Baseline`) gets no comment. An earlier comment is still updated, so its verdicts never outlive the change they were about. The step's `comment` output says what happened: `posted`, `updated`, `none` or `refused`.
- A pull request from a fork gets a token that can't comment and no secrets, so no API key. The report action says it couldn't comment, and the report is in the job summary; make real-model tests skip without a key (`assumeTrue`). Don't switch to `pull_request_target` to get around it: that runs the pull request's code with your secrets.
- `pull-requests: write` is the only permission the comment needs.
- Several jobs on one pull request, such as a matrix, each need their own `key:` on the report action, or they replace each other's comment.
- The report action needs the GitHub CLI, which every GitHub-hosted runner has. The actions are tested on Linux runners. Their version is verdict4j's release tag. With a personal token in `github-token`, the action finds its earlier comment by the token's user.

### Without JUnit

```java
ExperimentResult result = Experiment.of(cases)
        .compare(current, changed, (c, reply) -> check(reply.run(c.input())).contains(c.expected("orderNumber")));
System.out.println(result.summary());
```

## Setup

verdict4j is on Maven Central. Import the BOM once, then add the modules you need without a version:

```xml
<dependencyManagement>
  <dependencies>
    <dependency>
      <groupId>io.github.fobrado21</groupId>
      <artifactId>verdict4j-bom</artifactId>
      <version>0.3.0</version>
      <type>pom</type>
      <scope>import</scope>
    </dependency>
  </dependencies>
</dependencyManagement>

<dependencies>
  <dependency>
    <groupId>io.github.fobrado21</groupId>
    <artifactId>verdict4j-junit</artifactId>
    <scope>test</scope>
  </dependency>
</dependencies>
```

For OpenAI, add `verdict4j-openai` and the OpenAI SDK, unless your project already has the SDK (directly, or through Spring AI, say):

```xml
<dependency>
  <groupId>io.github.fobrado21</groupId>
  <artifactId>verdict4j-openai</artifactId>
  <scope>test</scope>
</dependency>
<dependency>
  <groupId>com.openai</groupId>
  <artifactId>openai-java</artifactId>
  <version>5.4.0</version>
  <scope>test</scope>
</dependency>
```

With Gradle:

```groovy
dependencies {
    testImplementation platform('io.github.fobrado21:verdict4j-bom:0.3.0')
    testImplementation 'io.github.fobrado21:verdict4j-junit'
}
```

It needs Java 17 or newer and JUnit 5.10 or newer, JUnit 6 included. verdict4j never changes the versions your application runs with: the core has no dependencies, and the extension and the OpenAI provider use the JUnit and the SDK you already have. The provider runs on OpenAI SDK 3.x to 5.x.

What it does in your build:

- It acts only on `@Cases` methods; every other test runs as it did.
- It writes only under `target/verdict4j` (`build/verdict4j` under Gradle, from 0.4.0, not yet released), and in `.verdict4j/cache` once you turn the disk cache on, which gets a `.gitignore`.
- Its threads are daemons, so none can keep the build's JVM alive. A call abandoned after a run timeout finishes on its own thread.
- It fails a test for a verdict you listed in `failOn`, every run failing on both sides, a run that couldn't happen (a failed call, or one past `verdict4j.run.timeout`), or a mistake in its setup. A report or a results file it can't write is a warning, and so is everything else that's only its own bookkeeping.
- The Maven plugin fails a build only when you set `failOn`, or when it can't set itself up: a `failOn` it can't read, or a results directory it can't clear. Without `failOn`, results it can't use or a report it can't write are a warning (from 0.4.0, not yet released).

The Maven plugin is declared on its own, with the same version: see [One report for the whole build](#one-report-for-the-whole-build-and-a-gate-from-030).

## Roadmap

- **0.1.0, released:** case files, repeated runs (in parallel if you like), exact checks, the paired comparison and its verdict, the JUnit extension, a Markdown report, a fake model and an OpenAI provider.
- **0.2.0, released:** tokens, latency and cost per answer, each with an interval; a response cache, in memory for one test run or on disk between runs, so the baseline isn't paid for twice; scores instead of pass or fail; a blind AI judge for qualities like tone, with a check of how consistent the judge is.
- **0.3.0, released:** a prompt compared with itself on the pull request's base branch, skipped when it didn't change; a Maven plugin that gathers every test JVM's results into one report and can fail the build on the verdicts you choose; GitHub actions that post the verdicts on the pull request.
- **0.4.0, not yet released:** tokens, cost and latency of a Spring AI or LangChain4j app's own model calls; the prompt file such an app reads compared with the base branch; a time limit per run; Gradle builds' output under `build/`, and both sides' failure reasons in the report.
- **Next, smarter runs:** how many more cases would settle a "can't tell yet"; stopping early once the answer is clear; a budget cap.
- **Reach:** more providers, the response cache for framework apps, a Gradle plugin.
- **History:** quality, cost and latency over time, on a static dashboard.

## Building

You need JDK 17 or newer. Releases are built with JDK 25.

```
./mvnw verify
```

`verify` also compares the public API with the last release, which it downloads from Maven Central, and fails on a change that would break code built against it. To build offline, add `-Djapicmp.skip`.

How a release reaches Maven Central is in [RELEASING.md](RELEASING.md).

## License

Apache-2.0, see [LICENSE](LICENSE).
