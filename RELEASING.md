# Releasing

Releases go to Maven Central through the Central Portal, from the Release workflow. The workflow uploads and stops: nothing is public until someone clicks Publish on the Portal. A published version can never be changed or removed.

## Once

1. **The namespace.** Sign in at https://central.sonatype.com with the GitHub account that owns this repository. Sonatype usually grants `io.github.fobrado21` on its own then; check that Namespaces lists it as verified. If it doesn't, the [namespace guide](https://central.sonatype.org/register/namespace/) says to email Central Support.
2. **A token.** On https://central.sonatype.com/usertoken, choose Generate User Token. It's shown once, so store both parts straight away as the repository secrets `CENTRAL_TOKEN_USERNAME` and `CENTRAL_TOKEN_PASSWORD`, on the repository's Settings, Secrets and variables, Actions page.
3. **A signing key.** Central checks every file's signature against public keyservers. In your own terminal (Git Bash has `gpg`), with your own name and email in the first two lines:

   ```sh
   EMAIL=you@users.noreply.github.com
   gpg --quick-generate-key "Your Name <$EMAIL>" rsa4096 sign 2y
   FPR=$(gpg --list-secret-keys --with-colons "$EMAIL" | awk -F: '/^fpr/ {print $10; exit}')
   echo "$FPR"                                # 40 hex characters; stop here if it's empty
   gpg --keyserver hkps://keyserver.ubuntu.com --send-keys "$FPR"
   key=$(gpg --armor --export-secret-keys "$FPR") && [ -n "$key" ] && printf '%s\n' "$key" | gh secret set MAVEN_GPG_KEY -R fobrado21/verdict4j; unset key
   ```

   - The name and email become public on the keyserver. A GitHub noreply address works.
   - `sign` makes one key that signs, with no subkeys: Central only verifies against a primary key.
   - The last line sends the private key straight into the secret, so it never shows on screen, and sends nothing if the export failed. Without that check, a wrong fingerprint stores an empty secret, and `gh` still says it set it.
   - Add the passphrase as the secret `MAVEN_GPG_PASSPHRASE`, on the same page as the token. The build signs in pure Java from the two secrets, so CI needs no GnuPG.
   - Keep a backup of the key and of the revocation certificate gpg stored. The key expires in 2 years; `gpg --quick-set-expire "$FPR" 2y` extends it, then send it to the keyserver again.
4. **Wait for the keyserver.** keyserver.ubuntu.com is several servers that copy keys between them, so for a while only some of them have yours. Release once this prints ten 1s; for 0.1.0 that took about 10 minutes:

   ```sh
   for i in 1 2 3 4 5 6 7 8 9 10; do curl -s "https://keyserver.ubuntu.com/pks/lookup?search=0x$FPR&op=get" | grep -c "BEGIN PGP PUBLIC KEY BLOCK"; done
   ```

## Each release

1. On a branch, set the version (here 0.1.0):

   ```sh
   ./mvnw org.codehaus.mojo:versions-maven-plugin:2.26.0:set -DnewVersion=0.1.0 -DprocessAllModules=true -DgenerateBackupPoms=false
   ./mvnw org.codehaus.mojo:versions-maven-plugin:2.26.0:set-property -Dproperty=verdict4j.version -DnewVersion=0.1.0 -DgenerateBackupPoms=false -f samples/support-reply/pom.xml
   ./mvnw org.codehaus.mojo:versions-maven-plugin:2.26.0:set-property -Dproperty=verdict4j.version -DnewVersion=0.1.0 -DgenerateBackupPoms=false -f .github/action-test/pom.xml
   ```

   The first sets all seven POMs, the BOM included. The second and third point the sample and the GitHub actions' test project at the release; CI still runs both on the version it just built. Also set the version in the README's Maven plugin and GitHub actions examples. Then, in the same pull request, set the version in the README's Setup section (the first time, also drop its "isn't on Maven Central yet" line), drop "not yet released" from the README's sections on what this release adds, run the sample, refresh the numbers in both READMEs, and merge.
2. Tag the merge commit and push the tag. The tag is also the GitHub actions' version (`fobrado21/verdict4j/actions/report@v0.1.0`), so it never moves:

   ```sh
   git tag -a v0.1.0 -m "verdict4j 0.1.0"
   git push origin v0.1.0
   ```

3. In Actions, open Release and choose Run workflow. In the box that opens, switch "Use workflow from" to Tags, pick the tag, and press the green Run workflow button in that box; the run then shows under Release within seconds. Or from a terminal: `gh workflow run Release --ref v0.1.0 -R fobrado21/verdict4j`. It refuses a snapshot or a tag that doesn't match the POMs, runs the tests, signs everything and uploads. It stops when the Portal has validated the upload.
4. On the Portal, under Deployments, look over "verdict4j 0.1.0" (seven POMs; a jar, sources and Javadoc for core, fake, junit, openai and the Maven plugin; a signature for each), then Publish. For 0.1.0, Maven Central served the files within 10 minutes; search sites can take longer.
5. On a branch, set the next version with the first command, for example `0.2.0-SNAPSHOT`, and set `verdict4j.api.baseline` in the parent POM to the version just released, so the build checks the API against it. The sample and the GitHub actions' test project keep the released version.

If validation fails, the deployment's card on the Portal lists what failed. Drop the deployment, fix the cause and run the workflow again. If the fix changes code, the tag has to move; that's safe while nothing was published.

Release from the workflow, not from a local machine: on Windows, the publishing plugin writes the bundle's paths with backslashes.
