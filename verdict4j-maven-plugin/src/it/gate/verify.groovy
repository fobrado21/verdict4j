def log = new File(basedir, 'build.log').text
def report = new File(basedir, 'target/verdict4j/report.md').text

assert log.contains('1 comparison fails this build (failOn cant_tell,WORSE):')
assert log.contains('  WorseTest.answers: worse: 100.0% -> 0.0% of runs passed')
// The report is written before the build fails, with both comparisons.
assert report.contains('| `WorseTest.answers` |')
assert report.contains('| `BetterTest.answers` |')
return true
