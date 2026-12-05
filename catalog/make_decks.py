#!/usr/bin/env python3
"""Builds the decks listed in decks.json as Anki .apkg files (schema 11, the classic format).

Run from anywhere:  python3 catalog/make_decks.py
Ids are fixed, so re-downloading an updated deck in AnkiLite keeps your progress.
"""
import hashlib, json, os, re, sqlite3, tempfile, zipfile

HERE = os.path.dirname(os.path.abspath(__file__))
BASE = 1764800000000  # fixed id base (ms timestamp, like Anki ids)

CSS = """.card { font-family: sans-serif; font-size: 22px; text-align: center; color: #222; background: #fff; }
.big { font-size: 64px; line-height: 1.2; }
.sub { font-size: 18px; color: #666; }
.card.night_mode { color: #eee; background: #2f2f31; }
.night_mode .sub { color: #aaa; }"""

# ---------------------------------------------------------------- deck content

RUSSIAN = [  # letter, sound, example (with stress mark), meaning
    ("А а", "a, as in \"father\"", "арбу́з", "watermelon"),
    ("Б б", "b, as in \"bed\"", "банк", "bank"),
    ("В в", "v, as in \"van\"", "вода́", "water"),
    ("Г г", "g, as in \"go\"", "го́род", "city"),
    ("Д д", "d, as in \"door\"", "дом", "house"),
    ("Е е", "ye, as in \"yes\"", "ель", "fir tree"),
    ("Ё ё", "yo, as in \"yogurt\" (always stressed)", "ёж", "hedgehog"),
    ("Ж ж", "zh, like the s in \"pleasure\"", "жук", "beetle"),
    ("З з", "z, as in \"zoo\"", "зуб", "tooth"),
    ("И и", "ee, as in \"meet\"", "игра́", "game"),
    ("Й й", "short y, as in \"boy\"", "йо́гурт", "yogurt"),
    ("К к", "k, as in \"kite\"", "кот", "cat"),
    ("Л л", "l, as in \"lamp\"", "ла́мпа", "lamp"),
    ("М м", "m, as in \"man\"", "ма́ма", "mom"),
    ("Н н", "n, as in \"no\"", "нос", "nose"),
    ("О о", "o, as in \"more\" (when stressed)", "окно́", "window"),
    ("П п", "p, as in \"pen\"", "па́па", "dad"),
    ("Р р", "rolled r", "ры́ба", "fish"),
    ("С с", "s, as in \"sun\"", "сок", "juice"),
    ("Т т", "t, as in \"top\"", "торт", "cake"),
    ("У у", "oo, as in \"boot\"", "у́тка", "duck"),
    ("Ф ф", "f, as in \"fun\"", "флаг", "flag"),
    ("Х х", "kh, like the ch in Scottish \"loch\"", "хлеб", "bread"),
    ("Ц ц", "ts, as in \"cats\"", "цирк", "circus"),
    ("Ч ч", "ch, as in \"chair\"", "чай", "tea"),
    ("Ш ш", "sh (hard), as in \"shop\"", "ша́пка", "hat"),
    ("Щ щ", "long soft sh, as in \"fresh sheets\"", "щу́ка", "pike (fish)"),
    ("Ъ ъ", "hard sign: no sound of its own, keeps sounds apart", "подъе́зд", "entrance (of a building)"),
    ("Ы ы", "a vowel between \"i\" and \"u\", said with the tongue pulled back", "сыр", "cheese"),
    ("Ь ь", "soft sign: no sound of its own, softens the consonant before it", "соль", "salt"),
    ("Э э", "e, as in \"met\"", "э́то", "this"),
    ("Ю ю", "yu, as in \"you\"", "ю́бка", "skirt"),
    ("Я я", "ya, as in \"yard\"", "я́блоко", "apple"),
]

CAPITALS = [
    ("France", "Paris"), ("Germany", "Berlin"), ("Italy", "Rome"), ("Spain", "Madrid"),
    ("Portugal", "Lisbon"), ("United Kingdom", "London"), ("Ireland", "Dublin"),
    ("Netherlands", "Amsterdam"), ("Belgium", "Brussels"), ("Switzerland", "Bern"),
    ("Austria", "Vienna"), ("Poland", "Warsaw"), ("Czechia", "Prague"), ("Hungary", "Budapest"),
    ("Greece", "Athens"), ("Sweden", "Stockholm"), ("Norway", "Oslo"), ("Finland", "Helsinki"),
    ("Denmark", "Copenhagen"), ("Russia", "Moscow"), ("Ukraine", "Kyiv"), ("Turkey", "Ankara"),
    ("Egypt", "Cairo"), ("Nigeria", "Abuja"), ("Kenya", "Nairobi"), ("Morocco", "Rabat"),
    ("China", "Beijing"), ("Japan", "Tokyo"), ("South Korea", "Seoul"), ("India", "New Delhi"),
    ("Pakistan", "Islamabad"), ("Thailand", "Bangkok"), ("Vietnam", "Hanoi"),
    ("Australia", "Canberra"), ("New Zealand", "Wellington"), ("Canada", "Ottawa"),
    ("United States", "Washington, D.C."), ("Mexico", "Mexico City"), ("Brazil", "Brasília"),
    ("Argentina", "Buenos Aires"), ("Chile", "Santiago"), ("Peru", "Lima"), ("Colombia", "Bogotá"),
]

DECKS = [
    {
        "file": "russian-alphabet.apkg", "slot": 1,
        "name": "Russian alphabet",
        "description": "All 33 Cyrillic letters: the sound, and an example word with its stress mark.",
        "fields": ["Letter", "Sound", "Example", "Meaning"],
        "templates": [("Letter → sound",
                       "<div class=big>{{Letter}}</div>",
                       "{{FrontSide}}<hr id=answer>{{Sound}}<br><br><span style='font-size:32px'>{{Example}}</span>"
                       "<br><span class=sub>{{Meaning}}</span>")],
        "notes": RUSSIAN,
    },
    {
        "file": "world-capitals.apkg", "slot": 2,
        "name": "World capitals",
        "description": "Capitals of 43 countries, asked both ways (country → capital and capital → country).",
        "fields": ["Country", "Capital"],
        "templates": [("Country → capital", "What is the capital of<br><b>{{Country}}</b>?",
                       "{{FrontSide}}<hr id=answer><b>{{Capital}}</b>"),
                      ("Capital → country", "<b>{{Capital}}</b><br>is the capital of…?",
                       "{{FrontSide}}<hr id=answer><b>{{Country}}</b>")],
        "notes": CAPITALS,
    },
]

# ---------------------------------------------------------------- .apkg writer

SCHEMA = """
CREATE TABLE col (id integer primary key, crt integer not null, mod integer not null, scm integer not null,
  ver integer not null, dty integer not null, usn integer not null, ls integer not null, conf text not null,
  models text not null, decks text not null, dconf text not null, tags text not null);
CREATE TABLE notes (id integer primary key, guid text not null, mid integer not null, mod integer not null,
  usn integer not null, tags text not null, flds text not null, sfld integer not null, csum integer not null,
  flags integer not null, data text not null);
CREATE TABLE cards (id integer primary key, nid integer not null, did integer not null, ord integer not null,
  mod integer not null, usn integer not null, type integer not null, queue integer not null, due integer not null,
  ivl integer not null, factor integer not null, reps integer not null, lapses integer not null,
  left integer not null, odue integer not null, odid integer not null, flags integer not null, data text not null);
CREATE TABLE revlog (id integer primary key, cid integer not null, usn integer not null, ease integer not null,
  ivl integer not null, lastIvl integer not null, factor integer not null, time integer not null, type integer not null);
CREATE TABLE graves (usn integer not null, oid integer not null, type integer not null);
CREATE INDEX ix_notes_usn on notes (usn);
CREATE INDEX ix_cards_usn on cards (usn);
CREATE INDEX ix_revlog_usn on revlog (usn);
CREATE INDEX ix_cards_nid on cards (nid);
CREATE INDEX ix_cards_sched on cards (did, queue, due);
CREATE INDEX ix_revlog_cid on revlog (cid);
CREATE INDEX ix_notes_csum on notes (csum);
"""


def strip(html):
    return re.sub(r"<[^>]*>", "", html)


def build(d):
    slot = d["slot"]
    mid = BASE + slot * 100000            # note type id
    did = BASE + slot * 100000 + 1        # deck id
    now = BASE // 1000
    model = {
        "id": mid, "name": d["name"], "type": 0, "mod": now, "usn": -1, "sortf": 0, "did": did,
        "flds": [{"name": f, "ord": i, "sticky": False, "rtl": False, "font": "Arial", "size": 20, "media": []}
                 for i, f in enumerate(d["fields"])],
        "tmpls": [{"name": n, "ord": i, "qfmt": q, "afmt": a, "did": None, "bqfmt": "", "bafmt": ""}
                  for i, (n, q, a) in enumerate(d["templates"])],
        "css": CSS, "latexPre": "", "latexPost": "", "latexsvg": False,
        "req": [[i, "any", [0]] for i in range(len(d["templates"]))], "tags": [], "vers": [],
    }
    deck = {"id": did, "name": d["name"], "desc": d["description"], "mod": now, "usn": -1, "dyn": 0, "conf": 1,
            "collapsed": False, "browserCollapsed": False, "extendNew": 0, "extendRev": 0,
            "newToday": [0, 0], "revToday": [0, 0], "lrnToday": [0, 0], "timeToday": [0, 0]}
    default = dict(deck, id=1, name="Default", desc="")
    dconf = {"1": {"id": 1, "name": "Default", "mod": 0, "usn": 0, "maxTaken": 60, "autoplay": True, "timer": 0,
                   "replayq": True, "dyn": False,
                   "new": {"delays": [1, 10], "ints": [1, 4, 0], "initialFactor": 2500, "order": 1, "perDay": 20,
                           "bury": False},
                   "rev": {"perDay": 200, "ease4": 1.3, "ivlFct": 1, "maxIvl": 36500, "hardFactor": 1.2,
                           "bury": False},
                   "lapse": {"delays": [10], "mult": 0, "minInt": 1, "leechFails": 8, "leechAction": 1}}}
    conf = {"nextPos": len(d["notes"]) + 1, "estTimes": True, "activeDecks": [1], "sortType": "noteFld",
            "timeLim": 0, "sortBackwards": False, "addToCur": True, "curDeck": 1, "newSpread": 0,
            "dueCounts": True, "curModel": mid, "collapseTime": 1200}

    tmp = tempfile.mkdtemp()
    path = os.path.join(tmp, "collection.anki2")
    db = sqlite3.connect(path)
    db.executescript(SCHEMA)
    db.execute("INSERT INTO col VALUES(1,?,?,?,11,0,0,0,?,?,?,?,?)",
               (now, now * 1000, now * 1000, json.dumps(conf), json.dumps({str(mid): model}),
                json.dumps({"1": default, str(did): deck}), json.dumps(dconf), "{}"))
    for i, fields in enumerate(d["notes"]):
        nid = mid + 1000 + i
        sfld = strip(fields[0])
        csum = int(hashlib.sha1(sfld.encode()).hexdigest()[:8], 16)
        guid = hashlib.sha1(f"ankilite-{d['file']}-{i}".encode()).hexdigest()[:10]
        db.execute("INSERT INTO notes VALUES(?,?,?,?,-1,'',?,?,?,0,'')",
                   (nid, guid, mid, now, "\x1f".join(fields), sfld, csum))
        for ord_ in range(len(d["templates"])):
            cid = nid * 10 + ord_
            db.execute("INSERT INTO cards VALUES(?,?,?,?,?,-1,0,0,?,0,0,0,0,0,0,0,0,'')",
                       (cid, nid, did, ord_, now, i + 1))
    db.commit()
    db.close()

    out = os.path.join(HERE, d["file"])
    with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as z:
        z.write(path, "collection.anki2")
        z.writestr("media", "{}")
    os.remove(path)
    os.rmdir(tmp)
    cards = len(d["notes"]) * len(d["templates"])
    size = os.path.getsize(out)
    return {"name": d["name"], "description": d["description"], "url": d["file"], "cards": cards,
            "size": f"{max(1, round(size / 1024))} KB"}


if __name__ == "__main__":
    entries = [build(d) for d in DECKS]
    with open(os.path.join(HERE, "decks.json"), "w", encoding="utf-8") as f:
        json.dump({"decks": entries}, f, ensure_ascii=False, indent=2)
        f.write("\n")
    for e in entries:
        print(f"{e['url']}: {e['cards']} cards, {e['size']}")
