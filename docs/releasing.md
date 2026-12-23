# Releasing

The [Release workflow](../.github/workflows/release.yml) builds Personal and Hub, signs both with your key, runs the [APK verifier](../scripts/verify_personal.py) and publishes a GitHub Release with the APKs and `SHA256SUMS.txt`.

## One-time setup: add your signing key

Use the same key you already sign with, so installed copies keep updating. `scripts/sign-personal.sh` keeps it in `.local/personal-signing/`: `test.p12` is the keystore and `pass` holds its password.

Add two repository secrets under **Settings → Secrets and variables → Actions**, or with the GitHub CLI from the repository root:

```sh
base64 < .local/personal-signing/test.p12 | tr -d '\n' | gh secret set ANDROMANCER_SIGNING_KEYSTORE
gh secret set ANDROMANCER_SIGNING_PASSWORD < .local/personal-signing/pass
```

| Secret | Value |
| --- | --- |
| `ANDROMANCER_SIGNING_KEYSTORE` | `test.p12`, base64-encoded on one line |
| `ANDROMANCER_SIGNING_PASSWORD` | The contents of `pass` |

The workflow writes the key to a temporary folder outside the checkout, passes it to `sign-personal.sh` through `ANDROMANCER_SIGNING_DIR`, and deletes it after signing. It never generates a key, so a missing secret stops the release.

## Publish a release

1. Update the edition version in [`launcher/build.gradle.kts`](../launcher/build.gradle.kts) (`versionCode` and `versionName`) and the file names in `scripts/sign-personal.sh` and the README, then merge.
2. Tag the merged commit with the edition version and push the tag:

   ```sh
   git tag v0.58
   git push origin v0.58
   ```

The workflow stops if the tag doesn't match the edition version. The release notes list the signing certificate's SHA-256 so people can check that updates come from the same key.
