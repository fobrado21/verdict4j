# verdict4j

*Is your prompt change better than a coin flip?*

You rewrote a prompt, moved to a cheaper model, or your provider shipped a new version. Is the feature better now, worse, or about the same? LLMs answer differently on every run, so trying a few examples or comparing two averages won't tell you.

verdict4j runs the same cases before and after the change, several times each, and compares every case with itself. You get one of three answers:

- **better**: the change helped, and the data is clear about it
- **worse**: the change hurt, and the data is clear about it
- **can't tell yet**: the difference could be noise, so you need more cases

"Clear" means a 95% confidence interval for the change that sits entirely on one side of zero.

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
```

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

Calls run one at a time for now, so a test with 40 cases makes 400 calls in a row. The SDK retries timeouts, rate limits and server errors twice; a call that still fails stops the comparison rather than counting as a wrong answer. Give the client more retries for long runs: `OpenAiModel.of(OpenAIOkHttpClient.builder().fromEnv().maxRetries(5).build(), "your-model")`.

A version doesn't have to be a prompt. `@Baseline` and `@Candidate` can return a model, or your whole pipeline; the `@Cases` method takes whatever they return.

### Without JUnit

```java
ExperimentResult result = Experiment.of(cases)
        .compare(current, changed, (c, reply) -> check(reply.run(c.input())).contains(c.expected("orderNumber")));
System.out.println(result.summary());
```

## Setup

verdict4j isn't on Maven Central yet. Until it is, build it with `./mvnw install` and use version `0.1.0-SNAPSHOT`:

```xml
<dependencyManagement>
  <dependencies>
    <dependency>
      <groupId>io.github.fobrado21</groupId>
      <artifactId>verdict4j-bom</artifactId>
      <version>0.1.0-SNAPSHOT</version>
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

For OpenAI, add `verdict4j-openai` as well.

It needs Java 17 or newer and JUnit 5.10 or newer, JUnit 6 included. The core has no dependencies, and the extension uses the JUnit you already have. `verdict4j-openai` brings the OpenAI SDK (5.4) into your tests only; if your project already uses SDK 3.x to 5.x, it keeps its own.

## Status

Early days. Done: case files, repeated runs, exact checks, the paired comparison, the JUnit extension and an OpenAI provider. Next: parallel calls, a Markdown report, then an AI judge and cost and latency per answer.

## Building

You need JDK 17 or newer. Releases are built with JDK 25.

```
./mvnw verify
```

## License

Apache-2.0, see [LICENSE](LICENSE).
