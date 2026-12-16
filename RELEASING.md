# Releasing

Releases go to Maven Central through the Central Portal, from the Release workflow. The workflow uploads and stops: nothing is public until someone clicks Publish on the Portal. A published version can never be changed or removed.

## Once

1. **The namespace.** Sign in at https://central.sonatype.com with the GitHub account that owns this repository. Under Namespaces, `io.github.fobrado21` must show as verified; if it isn't listed, add it and follow the steps the Portal gives.
2. **A token.** Generate a user token on the Portal. Save its two parts as the repository secrets `CENTRAL_TOKEN_USERNAME` and `CENTRAL_TOKEN_PASSWORD` (GitHub: Settings, Secrets and variables, Actions).
3. **A signing key.** Central checks every file's signature against public keyservers. In Git Bash:

   ```sh
   gpg --quick-generate-key "Your Name <you@users.noreply.github.com>" rsa4096 sign 2y
   gpg --list-secret-keys --keyid-format long        # the 40-character hex line is the fingerprint
   gpg --keyserver keyserver.ubuntu.com --send-keys FINGERPRINT
   gpg --armor --export-secret-keys FINGERPRINT       # the whole block, BEGIN and END lines included
   ```

   - The name and email become public on the keyserver. A GitHub noreply address works.
   - `sign` makes one key that signs, with no subkeys: Central only verifies against a primary key.
   - Save the exported block as the secret `MAVEN_GPG_KEY` and its passphrase as `MAVEN_GPG_PASSPHRASE`. The build signs in pure Java from those two, so no GnuPG is needed in CI.
   - Keep a backup of the key and of the revocation certificate gpg stored. The key expires in 2 years; `gpg --quick-set-expire FINGERPRINT 2y` extends it, then send it to the keyserver again.

## Each release

1. On a branch, set the version (here 0.1.0):

   ```sh
   ./mvnw org.codehaus.mojo:versions-maven-plugin:2.26.0:set -DnewVersion=0.1.0 -DprocessAllModules=true -DgenerateBackupPoms=false
   ./mvnw org.codehaus.mojo:versions-maven-plugin:2.26.0:set-property -Dproperty=verdict4j.version -DnewVersion=0.1.0 -DgenerateBackupPoms=false -f samples/support-reply/pom.xml
   ```

   The first sets all six POMs, the BOM included. The second points the sample at the release; CI still runs the sample on the version it just built. Then, in the same pull request, set the version in the README's Setup section (the first time, also drop its "isn't on Maven Central yet" line), run the sample, refresh the numbers in both READMEs, and merge.
2. Tag the merge commit and push the tag:

   ```sh
   git tag -a v0.1.0 -m "verdict4j 0.1.0"
   git push origin v0.1.0
   ```

3. In Actions, open Release, choose Run workflow, and under "Use workflow from" pick the tag. It refuses a snapshot or a tag that doesn't match the POMs, runs the tests, signs everything and uploads. It stops when the Portal has validated the upload.
4. On the Portal, under Deployments, look over "verdict4j 0.1.0" (six POMs; a jar, sources and Javadoc for core, fake, junit and openai; a signature for each), then Publish.
5. On a branch, set the next version with the first command, for example `0.2.0-SNAPSHOT`. The sample keeps the released version.

If the Portal rejects the upload, drop the deployment there, fix the cause and run the workflow again. If the fix changes code, the tag has to move; it's safe while nothing was published.

Release from the workflow, not from a local machine: on Windows, the publishing plugin writes the bundle's paths with backslashes.
