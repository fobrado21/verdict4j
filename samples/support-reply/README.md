# Sample: support replies

A small project that uses verdict4j the way yours would: its own `pom.xml` with no parent, the verdict4j BOM, and its own JUnit version (6.0.3). It runs on stand-in models, so it needs no API key and costs nothing.

## What it compares

| Test | The change | Verdict it prints |
|---|---|---|
| `SupportReplyTest` | A prompt that asks the assistant to repeat the order number | better |
| `JsonReplyTest` | A prompt that forbids markdown code fences around the JSON reply | better |
| `ModelSwitchTest` | A smaller, cheaper model with the same prompt | can't tell yet |

All three read the same 40 cases from `src/test/resources/cases/orders.jsonl`.

## Run it

verdict4j isn't on Maven Central yet, so install it first. From the repository root:

```
./mvnw install
./mvnw -f samples/support-reply/pom.xml test
```

Each test prints its verdict:

```
verdict4j: SupportReplyTest.repeatsTheOrderNumber
  40 cases, 5 runs each
  baseline   59.5% of runs passed
  candidate  94.0% of runs passed
  change     +34.5 points, 95% interval +27.0 to +41.5
  verdict    better
```

The same results, as Markdown with every case listed, land in `target/verdict4j/report.md`.

The stand-ins are seeded, so you get the same numbers every time. A real model gives slightly different numbers on every run; that's the point of the interval.

"Can't tell yet" for the model switch doesn't mean "safe to switch". Its interval runs from -10.0 to +2.5 points, so the smaller model could still be up to 10 points worse. More cases would narrow that.

## Use a real model

Replace the stand-ins in `StandInModels` with a real `Model`. For OpenAI, or an OpenAI-compatible server such as a local model, add `verdict4j-openai` and the OpenAI SDK (see the main README) and return:

```java
OpenAiModel.fromEnv("your-model")   // reads OPENAI_API_KEY, and OPENAI_BASE_URL if set
```

Any other client fits too: a `Model` is one method that gets a system prompt and a user message and returns the reply.

```java
Model model = request -> ModelResponse.of(
        yourClient.reply(request.systemPrompt(), request.userMessage()));
```

Real calls cost money. Each test here makes 40 cases × 5 runs × 2 versions = 400 calls.
