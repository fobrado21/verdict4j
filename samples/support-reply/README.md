# Sample: support replies

A small project that uses verdict4j the way yours would: its own `pom.xml` with no parent, the verdict4j BOM, the Maven plugin, and its own JUnit version (6.0.3). It runs on stand-in models, so it needs no API key and costs nothing. They carry made-up prices, so each test also shows what its change would cost per answer.

## What it compares

| Test | The change | Verdict it prints |
|---|---|---|
| `SupportReplyTest` | A prompt that asks the assistant to repeat the order number | better |
| `JsonReplyTest` | A prompt that forbids markdown code fences around the JSON reply | better |
| `ModelSwitchTest` | A smaller, cheaper model with the same prompt | can't tell yet |

All three read the same 40 cases from `src/test/resources/cases/orders.jsonl`.

## Run it

It uses verdict4j 0.3.0 from Maven Central. From the repository root:

```
./mvnw -f samples/support-reply/pom.xml verify
```

Each test prints its verdict:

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

Then the Maven plugin logs a line for each comparison, and writes all three, as Markdown with every case listed, to `target/verdict4j/report.md`, and their overview to `summary.md`:

```
[INFO] --- verdict4j:0.3.0:report (default) @ support-reply-sample ---
[INFO] JsonReplyTest.repliesWithJsonForTheRightOrder: better: 56.5% -> 96.5% of runs passed, +40.0 points, 95% interval +33.0 to +47.0
[INFO] ModelSwitchTest.repeatsTheOrderNumber: can't tell yet: 92.5% -> 89.0% of runs passed, -3.5 points, 95% interval -10.0 to +2.5
[INFO] SupportReplyTest.repeatsTheOrderNumber: better: 59.5% -> 94.0% of runs passed, +34.5 points, 95% interval +27.0 to +41.5
```

`-Dverdict4j.failOn=worse` would fail the build on a "worse"; none of these is.

The stand-ins are seeded, so you get the same numbers every time. A real model gives slightly different numbers on every run; that's the point of the interval.

"Can't tell yet" for the model switch doesn't mean "safe to switch". Its interval runs from -10.0 to +2.5 points, so the smaller model could still be up to 10 points worse. More cases would narrow that. What switching would save is clear already:

```
  cost       $0.00018 -> $0.000018 per answer, -90%, 95% interval -91% to -89%
```

## Use a real model

Replace the stand-ins in `StandInModels` with a real `Model`. For OpenAI, or an OpenAI-compatible server such as a local model, add `verdict4j-openai` and the OpenAI SDK (see the main README) and return:

```java
OpenAiModel.fromEnv("your-model")   // reads OPENAI_API_KEY, and OPENAI_BASE_URL if set
        .withPrice(Price.usdPerMillionTokens(0.15, 0.60))   // your provider's price, in and out
```

Any other client fits too: a `Model` is one method that gets a system prompt and a user message and returns the reply.

```java
Model model = request -> ModelResponse.of(
        yourClient.reply(request.systemPrompt(), request.userMessage()));
```

Give it the token counts too, `ModelResponse.of(text, inputTokens, outputTokens)`, and `withPrice` turns them into a cost.

Real calls cost money. Each test here makes 40 cases × 5 runs × 2 versions = 400 calls, and its `spent` line says what they cost.
