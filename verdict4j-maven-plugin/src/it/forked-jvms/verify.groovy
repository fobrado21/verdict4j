def log = new File(basedir, 'build.log').text
def gathered = new File(basedir, 'target/verdict4j/gathered.md').text
def own = new File(basedir, 'target/verdict4j/report.md').text

// Every JVM's comparison, and nothing from the earlier build.
assert gathered.contains('| `BetterTest.answers` | 0.0% | 100.0% |')
assert gathered.contains('| `WorseTest.answers` | 100.0% | 0.0% |')
assert gathered.contains('| `SkippedTest.answers` | `Assumption failed: no API key` |')
assert !gathered.contains('GoneTest')
assert log.contains('Removed 1 results file of an earlier build')
assert log.contains('BetterTest.answers: better: 0.0% -> 100.0% of runs passed')
assert log.contains('WorseTest.answers: worse: 100.0% -> 0.0% of runs passed')

// Each JVM rewrote its own report.md with only what it ran: there were several.
def comparisonsInOwn = ['BetterTest', 'WorseTest', 'SkippedTest'].count { own.contains("`${it}.answers`") }
assert comparisonsInOwn == 1 : "the last JVM's own report should hold one comparison, not ${comparisonsInOwn}"
return true
