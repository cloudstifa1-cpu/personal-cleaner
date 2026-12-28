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

## Map
- `Match.kt` decides how alike two things are (words, pages, songs, levels). `DocText.kt` reads words out of documents. `Pages.kt` draws document pages. `Scanner.kt` finds the groups. `FileMover.kt` does trash, sorted folders and recover. `Viewer.kt` is the full-size view. `Ui.kt` has the Raven's Hub colors and buttons.
- Page matching limits were set on sample papers in `app/src/test/resources/pages`. Don't loosen them without running `MatchTest`: simple picture matching calls two different court papers 92% alike.
- `ScreenTest` draws the real screens into `app/build/screens`.
- No ready-made libraries for PDFs: Raven hasn't agreed to one. Ask first.

## Done
- v2.0 (2026-12-27): Raven's Hub look; Exact / Very close / Medium / Loose for every type; buttons for Pictures, Videos, Documents, Music, Other files; first page of each document shown, View button; sort by Newest, Oldest, Name, Biggest; sort copies into numbered folders (Download/PersonalCleaner Copies); Trash can recover or delete forever; Stop button.
- v2.1 (2026-12-27): Close all apps (`CloseActivity.kt`, rules in `CloseLogic.kt`, pressing in `CacheCleanerService.kt`): force stops every ticked app, Google's too; unticked ones are remembered. Not yet tried on a real phone.
- v2.1.1 (2026-12-28): Other files crashed because the phone's file list holds folders too; they're skipped now, and a search that fails says so instead of closing the app (`ScannerTest`).

## Next
- See GAPS.md. The AI assistant isn't in yet.
