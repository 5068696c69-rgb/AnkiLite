# AnkiLite

A small, from-scratch Anki-compatible flashcard app for old Android phones
(Android 5.0+) with an old, non-updatable WebView (tested target: WebView 85).

It does **not** use any modern web code. Cards are rendered as plain HTML by Java,
so it works where AnkiDroid shows "WebView outdated".

## What works

**Decks and cards**
- Import `.apkg` and `.colpkg` from Anki desktop, AnkiDroid and AnkiWeb, in every format
  (modern `collection.anki21b` with zstd, and legacy `collection.anki21` / `.anki2`), including
  your progress (due dates, intervals, suspended cards, FSRS state) and review history.
  Re-importing an updated deck updates the notes and keeps your AnkiLite progress.
- Get decks (menu): ready-made decks from a list; Download deck from link (menu, or share a
  link to AnkiLite) with Google Drive, Dropbox and GitHub share links converted automatically.
- Add cards (menu, or long-press a deck): Basic, Basic (and reversed), Cloze or any imported note
  type; edit a note from the study screen (menu → Edit note) or the browser; tags.
- Card browser: search (ignores case and stress marks; `tag:name`, `tag:prefix*`), filter by
  state, preview, edit, suspend, reset.
- A built-in sample deck (menu → Add sample deck) for checking how cards render.

**Cards render like Anki**
- Your deck's own templates and CSS, cloze (hints, nested), conditionals, `hint:`, `furigana:`,
  `kana:`, `kanji:`, images, audio with replay buttons, scripts in templates
- `{{tts lang:Field}}` read aloud with Android text-to-speech
- `{{type:Field}}` / `{{type:cloze:Field}}`: type the answer, then see it compared letter by letter

**Studying**
- SM-2 (Anki's classic scheduler) or FSRS with a desired retention
- Swipe sideways to show the answer, then left = Again, right = Good; optional volume keys
- Undo (top right) for up to 50 answers
- Related cards (e.g. the reverse card) are buried until tomorrow; leeches are tagged and suspended
- Custom study (long-press a deck): more new cards or reviews today, forgotten cards, review ahead,
  cards with chosen tags
- Deck options (long-press a deck) override daily limits and scheduling per deck
- Subdecks: studying a parent includes its children

**Everything else**
- Statistics (menu, or long-press a deck): today, streak, due forecast, reviews per day,
  card counts, answer buttons; each chart also as a table
- Backup & export (menu): full backup to a `.zip` and restore; export a deck as `.apkg`
  (long-press it) or everything as `.colpkg`, for Anki or AnkiDroid
- Daily reminder notification; home-screen widget with the cards due today
- Settings: limits, learning steps, intervals, scheduler, night mode, text size, audio, and more

## Not supported
- AnkiWeb sync, and downloading straight from AnkiWeb shared-deck pages
  (download in the browser, then open the file with AnkiLite)
- Image occlusion, MathJax/LaTeX

## Getting the APK
- **Releases** (right side of the repository page) has the latest version: download
  `AnkiLite.apk` on the phone and install it (allow "unknown sources").
- Every push also builds the APK: Actions → the run → Artifacts → `AnkiLite-apk`.
- To publish a new release: `git tag v1.1 && git push --tags`, or Actions → Build AnkiLite APK →
  Run workflow with "Publish a release" ticked.

### Signing (so updates install over the old version)
Android only updates an app when the new APK is signed with the same key as the installed one.
The workflow signs with the key stored in three repository secrets (Settings → Secrets and
variables → Actions): `ANKILITE_KEYSTORE` (the `.jks` file, base64), `ANKILITE_KEYSTORE_PASSWORD`
and `ANKILITE_KEY_ALIAS`. Without them, each build gets a throwaway key and can't update an
installed copy. **Keep a copy of the keystore and password somewhere safe**: if they are lost, the
next version can only be installed after uninstalling, which deletes the app's data (make a backup first).

## Build locally instead
JDK 17 + Android SDK, then `gradle assembleRelease` (or `assembleDebug`).

## The "Get decks" list
The app loads a JSON file (default: `catalog/decks.json` in this repository; change it in
Settings → Deck list address). Each entry needs a name and a link to an `.apkg` file;
links may be relative to the JSON file:

```json
{"decks": [
  {"name": "Russian alphabet", "description": "All 33 letters", "url": "russian-alphabet.apkg",
   "cards": 33, "size": "5 KB"}
]}
```

`catalog/make_decks.py` rebuilds the included decks and the list.
