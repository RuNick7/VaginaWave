from __future__ import annotations

import sqlite3
import time
from datetime import datetime

import pytest
from fastapi.testclient import TestClient

from volna.app import create_app
from volna.config import Settings
from volna.history import Listen, NavidromeHistory
from volna.recap import Recap, longest_streak, persona, playlist_track_ids, recap_year
from volna.store import Event

YEAR = 2026


def at(month: int, day: int, hour: int, minute: int = 0) -> float:
    return datetime(YEAR, month, day, hour, minute).timestamp()


def listen(ts: float, track: str, artist: str, user: str = "anna", year: int = 2014, genre: str = "Hip-Hop") -> Listen:
    return Listen(ts, user, track, f"Песня {track}", artist, f"ar-{artist}", f"Альбом {artist}", f"al-{artist}",
                  200.0, year, genre)


@pytest.fixture()
def year_of_anna() -> list[Listen]:
    out = []
    # Скриптонит — исполнитель года, ночами; Hauschka — вторая; 9mice — третий
    for d in range(1, 13):
        out.append(listen(at(11, d, 1), "t1", "Скриптонит"))
        out.append(listen(at(11, d, 2), "t2", "Скриптонит"))
    for d in range(1, 9):
        out.append(listen(at(11, d, 15), "t3", "Hauschka", year=2016, genre="Modern Classical"))
    for d in range(20, 24):
        out.append(listen(at(11, d, 23), "t4", "9mice", year=2021))
    return sorted(out, key=lambda l: l.ts)


def test_recap_cards(year_of_anna):
    misha = [listen(at(11, 10, 20), "t3", "Hauschka", user="misha"), listen(at(10, 1, 12), "t4", "9mice", user="misha")]
    everyone = sorted(year_of_anna + misha, key=lambda l: l.ts)
    recap = Recap(YEAR, "Anna", year_of_anna, everyone, [], None).build()

    assert recap["enough"] and recap["plays"] == 36
    kinds = [s["type"] for s in recap["slides"]]
    assert kinds == ["intro", "minutes", "artist_quiz", "top_artists", "top_tracks", "top_album", "clock",
                     "discoveries", "era", "summary"]  # волны нет: событий VaginaWave не было
    s = {x["type"]: x for x in recap["slides"]}

    assert s["intro"]["title"] == "Всё началось 1 ноября" and s["intro"]["track"]["id"] == "t1"
    assert s["minutes"]["minutes"] == 120 and s["minutes"]["active_days"] == 16
    assert s["minutes"]["streak"] == 12 and s["minutes"]["streak_label"] == "1 ноября — 12 ноября"

    quiz = s["artist_quiz"]
    assert quiz["options"][quiz["answer"]]["name"] == "Скриптонит"
    assert {o["name"] for o in quiz["options"]} == {"Скриптонит", "Hauschka", "9mice"}
    assert quiz["artist"]["plays"] == 24 and quiz["artist"]["days"] == 12

    assert s["top_tracks"]["items"][0]["plays"] == 12 and s["top_tracks"]["night_plays"] == 12
    assert s["clock"]["title"] == "Вы полуночник" and s["clock"]["peak_hour"] in (1, 2)

    # Hauschka Анна включила первой, Миша — позже; 9mice Миша слушал ещё в октябре
    assert s["discoveries"]["new_artists"] == 3
    assert [p["name"] for p in s["discoveries"]["pioneer"]] == ["Hauschka"]
    assert s["discoveries"]["pioneer"][0]["followers"] == 1

    assert s["era"]["year"] == 2014 and s["era"]["genres"][0]["name"] == "Hip-Hop"

    # под каждой карточкой — свой трек из прослушиваний года
    assert all(x["music"]["stream"].startswith("/api/stream/") for x in recap["slides"])
    assert s["top_tracks"]["music"]["id"] == "t1" and s["artist_quiz"]["music"]["id"] == "t1"
    assert s["top_artists"]["music"]["id"] == "t3"  # второй исполнитель — Hauschka
    assert s["clock"]["music"]["id"] in ("t1", "t2") and s["era"]["music"]["id"] in ("t1", "t2")
    assert s["discoveries"]["music"]["id"] == "t3"  # Hauschka Анна включила первой

    assert s["summary"]["artist"]["name"] == "Скриптонит" and s["summary"]["persona"] == "Вы полуночник"
    assert recap["playlist_name"] == "Мой 2026" and recap["playlist_size"] == 4


def test_lost_files_never_play_under_cards(year_of_anna):
    lost = [Listen(l.ts, l.user, l.track_id, l.title, l.artist, l.artist_id, l.album, l.album_id, l.duration, l.year,
                   l.genre, missing=l.track_id == "t1") for l in year_of_anna]
    recap = Recap(YEAR, "anna", lost, None, [], None).build()
    music = {x["type"]: x["music"]["id"] for x in recap["slides"]}  # музыка есть у каждой карточки
    assert "t1" not in music.values()
    assert music["artist_quiz"] == "t2"  # исполнитель года тот же — другой его трек


def test_too_few_plays():
    recap = Recap(YEAR, "anna", [listen(at(3, 1, 12), "t1", "A")], None, [], None).build()
    assert recap == {"year": YEAR, "plays": 1, "need": 20, "enough": False}


def test_wave_card_counts_tracks_the_wave_found_and_you_liked(year_of_anna):
    events = []
    for n in range(25):
        events.append(Event(ts=at(11, 2, 10, n), track_id=f"w{n}", kind="complete", context_type="wave", source="audiomuse"))
    events.append(Event(ts=at(11, 2, 11), track_id="w1", kind="like"))
    events.append(Event(ts=at(11, 2, 10, 1) - 60, track_id="w2", kind="like"))  # лайк, пока трек ещё играл
    events.append(Event(ts=at(10, 1, 10), track_id="w3", kind="like"))  # любили задолго до волны
    events.append(Event(ts=at(11, 3, 10), track_id="x", kind="early_skip", context_type="album"))
    events.append(Event(ts=at(11, 3, 11), track_id="x", kind="like"))  # нашли не в волне
    wave = Recap(YEAR, "anna", year_of_anna, None, events, None).build()
    card = next(s for s in wave["slides"] if s["type"] == "wave")
    assert card["guessed"] == 2 and card["title"] == "Волна угадала"
    assert card["wave_share"] == 1.0 and card["skip_rate"] == round(1 / 26, 3)


def test_helpers():
    d = [datetime(2026, 1, x).date() for x in (1, 2, 3, 5, 6)]
    assert longest_streak(d)[0] == 3
    assert persona([0] * 7 + [10] * 5 + [0] * 12)["title"] == "Вы жаворонок"
    assert recap_year(datetime(2026, 12, 2).timestamp()) == 2026
    assert recap_year(datetime(2027, 1, 15).timestamp()) == 2026
    assert recap_year(datetime(2026, 6, 1).timestamp()) is None
    ls = [listen(1, "a", "x"), listen(2, "b", "x"), listen(3, "b", "x"), listen(4, "c", "x"), listen(5, "a", "x")]
    assert playlist_track_ids(ls) == ["a", "b", "c"]  # a и b по два раза, a звучал позже


def test_navidrome_history_reads_scrobbles(tmp_path):
    path = tmp_path / "navidrome.db"
    db = sqlite3.connect(path)
    db.executescript("""
        CREATE TABLE user (id TEXT, user_name TEXT);
        CREATE TABLE artist (id TEXT, name TEXT);
        CREATE TABLE media_file (id TEXT, title TEXT, artist TEXT, artist_id TEXT, album TEXT, album_id TEXT,
                                 duration REAL, year INT, original_year INT, genre TEXT, missing INT DEFAULT 0, pid TEXT);
        CREATE TABLE scrobbles (id INTEGER PRIMARY KEY, media_file_id TEXT, user_id TEXT, submission_time INT);
        INSERT INTO user VALUES ('u1', 'Anna');
        INSERT INTO artist VALUES ('ar1', 'Скриптонит');
        INSERT INTO media_file VALUES ('m1', 'Положение', 'Скриптонит, Andy Panda', 'ar1', 'Праздник', 'al1', 215.5, 2023, 2017, 'Hip-Hop', 0, 'p1');
        INSERT INTO scrobbles (media_file_id, user_id, submission_time) VALUES ('m1', 'u1', 1790000000), ('m1', 'u1', 1700000000);
        -- Lidarr перенёс файл: старая запись пропала, живая копия — с другим id и PID
        INSERT INTO media_file VALUES ('old', 'You_re The Reason', 'Franz Ferdinand', 'ar2', 'Soulseek', 'al9', 200, 2005, 0, '', 1, 'p-old');
        INSERT INTO media_file VALUES ('new', 'You''re the Reason', 'Franz Ferdinand', 'ar2', 'You Could Have It', 'al2', 201, 2005, 0, '', 0, 'p-new');
        INSERT INTO media_file VALUES ('gone', 'Lost', 'Nobody', 'ar3', 'X', 'al3', 100, 2000, 0, '', 1, 'p-gone');
        INSERT INTO scrobbles (media_file_id, user_id, submission_time) VALUES ('old', 'u1', 1790000100), ('gone', 'u1', 1790000200);
    """)
    db.commit()
    db.close()
    history = NavidromeHistory(path)
    assert history.available() and not NavidromeHistory(tmp_path / "nope.db").available()
    rows = history.listens(1750000000)
    assert len(rows) == 3
    assert rows[0].artist == "Скриптонит" and rows[0].year == 2017 and rows[0].user == "Anna"
    assert rows[1].track_id == "new" and rows[1].album == "You Could Have It" and not rows[1].missing
    assert rows[2].track_id == "gone" and rows[2].missing


def test_recap_api_from_wave_events(tmp_path):
    client = TestClient(create_app(Settings(demo=True, db_path=tmp_path / "test.db")))
    year = time.localtime().tm_year
    assert client.get(f"/api/recap/{year}").json()["enough"] is False
    assert client.get(f"/api/recap/{year + 1}").status_code == 404

    songs = client.app.state.runtime.main.profiles.index().snapshot.songs[:25]
    for t in songs:
        r = client.post("/api/events", json={"track_id": t.id, "outcome": "complete", "position": t.duration,
                                             "duration": t.duration, "context_type": "album"})
        assert r.json()["kind"] == "complete"
    recap = client.get(f"/api/recap/{year}").json()
    assert recap["enough"] and recap["slides"][-1]["type"] == "summary"
    assert recap["slides"][0]["track"]["stream"].startswith("/api/stream/")

    saved = client.post(f"/api/recap/{year}/playlist").json()
    assert saved["name"] == f"Мой {year}" and saved["count"] == 25 and not saved["updated"]
    again = client.post(f"/api/recap/{year}/playlist").json()
    assert again["updated"] and again["id"] == saved["id"]
    names = [p["title"] for p in client.get("/api/library/playlists").json()["items"]]
    assert names.count(f"Мой {year}") == 1

    # итоги одной картинкой, как сторис
    card = client.get(f"/api/recap/{year}/card.png")
    assert card.status_code == 200 and card.headers["content-type"] == "image/png"
    from PIL import Image
    import io
    assert Image.open(io.BytesIO(card.content)).size == (1080, 1920)
