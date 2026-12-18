// Written by the report goal on its own: the build before it stopped at the failed test.
def gathered = new File(basedir, 'target/verdict4j/gathered.md').text

assert gathered.contains('| `WorseTest.answers` | 100.0% | 0.0% |')
return true
