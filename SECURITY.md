# Security

## Signing key (changed 2026-12-10)
- The old signing key and its password were public in this repo, so they were replaced with a new key.
- The new key is stored only in encrypted form at `signing/release.keystore.enc`. GitHub Actions unlocks it with the `SIGNING_PASS` secret. No password is in the code.
- Raven keeps a backup of SIGNING_PASS. Without it, future updates can't install over the app.
- `.github/security_check.py` runs on every build and fails if a key file, a written-out signing password or an API key gets into the repo.
- Phones with a version signed by the old key need to uninstall it once, then install the new APK.

## Open
- The old key stays in this repo's history. It's no longer used, so that's harmless.
