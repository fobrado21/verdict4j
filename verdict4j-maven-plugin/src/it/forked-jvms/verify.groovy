def log = new File(basedir, 'build.log').text
def gathered = new File(basedir, 'target/verdict4j/gathered.md').text
def own = new File(basedir, 'target/verdict4j/report.md').text

// Every JVM's comparison, and nothing from the earlier build.
assert gathered.contains('| `BetterTest.answers` | 0.0% | 100.0% |')
assert gathered.contains('| `WorseTest.answers` | 100.0% | 0.0% |')
assert gathered.contains('| `SkippedTest.answers` | `Assumption failed: no API key` |')
assert !gathered.contains('GoneTest')

// The summary beside it: the same overview, no sections.
def summary = new File(basedir, 'target/verdict4j/summary.md').text
assert summary.startsWith('| Comparison |')
assert summary.contains('| `WorseTest.answers` | 100.0% | 0.0% |')
assert !summary.contains('\n## ')
assert log.contains('Removed 1 results file of an earlier build')
assert log.contains('BetterTest.answers: better: 0.0% -> 100.0% of runs passed')
assert log.contains('WorseTest.answers: worse: 100.0% -> 0.0% of runs passed')

// Each JVM rewrote its own report.md with only what it ran, so it misses some: there were several.
// Not "exactly one": two JVMs writing it at once can leave a mix.
def comparisonsInOwn = ['BetterTest', 'WorseTest', 'SkippedTest'].count { own.contains("`${it}.answers`") }
assert comparisonsInOwn < 3 : "one JVM's own report holds all ${comparisonsInOwn} comparisons: the tests didn't fork"
return true
