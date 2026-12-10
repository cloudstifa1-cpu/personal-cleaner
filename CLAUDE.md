# Personal Cleaner — rules and map for Claude

Read this first in any new chat. Update "Done" and "Next" at the end of every work session.
Raven works from an Android phone (2 GB RAM, Android 12) by voice and doesn't write code. Claude writes, tests, pushes.

## What it is
Personal Cleaner: Raven's own Android duplicate photo/file finder app (APK).

## Rules
- Add features, never remove existing ones (unless Raven says so).
- Every feature gets tests.
- Edit only the parts that need changing; don't reread whole files.
- Text bright and high contrast.
- Built-in AI assistant in every app.
- Avoid passwords; no paid services without warning Raven first with the cost.
- This repo is public on purpose. Don't make it private.

## How builds work
Push to `main` → GitHub Actions runs the tests and builds the APK, then puts it on the **"latest" release** (Releases → latest → download the APK on the phone).
Run `python3 .github/basic_checks.py` before pushing.

## Signing (2026-12-10)
The release key is encrypted at `signing/release.keystore.enc`. Actions unlocks it with the `SIGNING_PASS` secret. Never commit a keystore or write a password in the code; `.github/security_check.py` fails the build if you do. See SECURITY.md.

## Done
- See README / blueprint files.

## Next
- (Raven to fill in)
