# Releasing

Releases go to Maven Central through the Central Portal, from the Release workflow. The workflow uploads and stops: nothing is public until someone clicks Publish on the Portal. A published version can never be changed or removed.

## Once

1. **The namespace.** Sign in at https://central.sonatype.com with the GitHub account that owns this repository. Sonatype usually grants `io.github.fobrado21` on its own then; check that Namespaces lists it as verified. If it doesn't, the [namespace guide](https://central.sonatype.org/register/namespace/) says to email Central Support.
2. **A token.** On https://central.sonatype.com/usertoken, choose Generate User Token. It's shown once, so store both parts straight away as repository secrets. With the GitHub CLI, each command asks for the value:

   ```sh
   gh secret set CENTRAL_TOKEN_USERNAME
   gh secret set CENTRAL_TOKEN_PASSWORD
   ```

3. **A signing key.** Central checks every file's signature against public keyservers. In your own terminal (Git Bash has `gpg`):

   ```sh
   gpg --quick-generate-key "Your Name <you@users.noreply.github.com>" rsa4096 sign 2y
   gpg --list-secret-keys                             # the 40-character hex line is the fingerprint
   gpg --keyserver keyserver.ubuntu.com --send-keys FINGERPRINT
   gpg --armor --export-secret-keys FINGERPRINT | gh secret set MAVEN_GPG_KEY
   gh secret set MAVEN_GPG_PASSPHRASE
   ```

   - The name and email become public on the keyserver. A GitHub noreply address works.
   - `sign` makes one key that signs, with no subkeys: Central only verifies against a primary key.
   - The export goes straight into the secret, so the private key never shows on screen. The build signs in pure Java from the two secrets, so CI needs no GnuPG.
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

If validation fails, the deployment's card on the Portal lists what failed. Drop the deployment, fix the cause and run the workflow again. If the fix changes code, the tag has to move; that's safe while nothing was published.

Release from the workflow, not from a local machine: on Windows, the publishing plugin writes the bundle's paths with backslashes.
