# AnkiLite

A small, from-scratch Anki-compatible flashcard app for old Android phones
(Android 5.0+) with an old, non-updatable WebView (tested target: WebView 85).

It does **not** use any modern web code. Cards are rendered as plain HTML by Java,
so it works where AnkiDroid shows "WebView outdated".

## What works
- Import `.apkg` and `.colpkg` from current Anki desktop/AnkiDroid/AnkiWeb, in every format:
  - modern `collection.anki21b` (zstd-compressed, schema 18), zstd-compressed media
  - legacy `collection.anki21` / `collection.anki2`
- Basic, reversed, "type in" (shown as a normal card), cloze (incl. hints and nested clozes),
  custom note types with your deck's own CSS and templates, conditionals `{{#Field}}` / `{{^Field}}`
- Images, audio (`[sound:...]` autoplay + replay buttons), `hint:`, `furigana:`, `kana:`, `kanji:` filters
- Scripts inside card templates (runs on your WebView)
- Subdecks (studying a parent includes its children)
- Spaced repetition (SM-2, like Anki's classic scheduler): Again / Hard / Good / Easy,
  with adjustable learning steps and intervals
- Settings (menu → Settings): new cards and reviews per day, learning steps, graduating/easy
  interval, relearning step, maximum interval, new card order, next day starts at, learn ahead
  limit, night mode, card text size, audio autoplay, keep screen on
- Undo (top right while studying): takes back the last answers, one at a time (up to 50),
  restoring the card, its history entry and the daily counts
- Re-importing an updated deck updates the notes and keeps your progress
- Download a deck from a link (menu → Download deck, or share a link to AnkiLite);
  Google Drive, Dropbox and GitHub share links are converted to direct downloads
- Get decks (menu → Get decks): a list of ready-made decks to download with one tap
- Card browser (menu → Browse cards, or long-press a deck → Browse cards): search cards
  (ignores case and stress marks), filter by new/learning/due/review/suspended, tap to preview,
  long-press to suspend/unsuspend or reset a card to new
- Statistics (menu → Statistics, or long-press a deck → Statistics): today's cards, time,
  correct answers and study streak; due reviews per day; reviews done per day; card counts
  (new/learning/young/mature/suspended); answer buttons. Charts can be shown as tables.
  History is recorded from this version on.
- Long-press a deck to browse, see statistics, or delete it
- A built-in sample deck (added on first launch; menu → Add sample deck to reset it) with basic,
  reversed, cloze, furigana, hint, image and sound cards for checking how cards render

## Not (yet) supported
- AnkiWeb sync, and downloading straight from AnkiWeb shared-deck pages
  (download in the browser, then open the file with AnkiLite)
- Keeping review history from an imported deck (all imported cards start as new)
- FSRS, image occlusion, MathJax/LaTeX, typing the answer, editing cards

## How to get the APK (no PC needed)
1. Create a free account on github.com (works in the phone browser).
2. Create a new repository, e.g. `AnkiLite` (Public).
3. Upload all files of this project, keeping the folders
   (on a PC: drag the unzipped folder into "Add file → Upload files";
   the `.github` folder must be included).
4. Open the **Actions** tab → "Build APK" runs automatically (about 5 minutes).
5. Open **Releases** (right side of the repo page) → download `AnkiLite.apk`
   on the phone → install (allow "unknown sources").

## Build locally instead
Android Studio, or: JDK 17 + Android SDK, then `gradle assembleDebug`.
APK: `app/build/outputs/apk/debug/app-debug.apk`.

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
