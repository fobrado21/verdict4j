// What an earlier build left: a comparison renamed since. The prepare goal must clear it.
def results = new File(basedir, 'target/verdict4j/results')
results.mkdirs()
new File(results, 'GoneTest.answers-0123456789ab.json').text = '''{
  "format": 1,
  "class": "example.GoneTest",
  "simpleName": "GoneTest",
  "method": "answers",
  "outcome": "skipped",
  "reason": "an earlier build"
}
'''
return true
