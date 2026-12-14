# verdict4j

*Is your prompt change better than a coin flip?*

You rewrote a prompt, moved to a cheaper model, or your provider shipped a new version. Is the feature better now, worse, or about the same? LLMs answer differently on every run, so trying a few examples or comparing two averages won't tell you.

verdict4j runs the same cases before and after the change, several times each, and compares every case with itself. You get one of three answers:

- **better**: the change helped, and the data is clear about it
- **worse**: the change hurt, and the data is clear about it
- **can't tell yet**: the difference could be noise, so you need more cases

Later versions will also show what the change costs in tokens, money and latency.

## Status

Early days, nothing is published yet. The first milestone is the core: case files, repeated runs, exact checks, the paired comparison and a JUnit extension.

## Building

You need JDK 17 or newer. Releases are built with JDK 25.

```
./mvnw verify
```

## License

Apache-2.0, see [LICENSE](LICENSE).
