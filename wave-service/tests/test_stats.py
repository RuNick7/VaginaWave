from __future__ import annotations

import sqlite3
import time
from datetime import datetime, timedelta

from fastapi.testclient import TestClient

from volna.app import create_app
from volna.config import Settings
from volna.history import Listen, NavidromeHistory
from volna.stats import Stats, rank_changes
from volna.store import Event, Store, read_events

NOW = datetime(2026, 12, 3, 12, 0).timestamp()


def ago(days: float, hour: int = 12) -> float:
    d = datetime.fromtimestamp(NOW) - timedelta(days=days)
    return d.replace(hour=hour, minute=0).timestamp()


def listen(ts: float, track: str, artist: str, user: str = "anna", year: int = 2014, genre: str = "Hip-Hop") -> Listen:
    return Listen(ts, user, track, f"Песня {track}", artist, f"ar-{artist}", f"Альбом {artist}", f"al-{artist}", 240.0, year, genre)


def anna() -> list[Listen]:
    out = []
    for d in range(0, 10):  # последние 10 дней: Скриптонит ночами
        out += [listen(ago(d, 1), "t1", "Скриптонит"), listen(ago(d, 2), "t2", "Скриптонит")]
    for d in range(3, 6):
        out.append(listen(ago(d, 15), "t3", "Hauschka", year=2016, genre="Modern Classical"))
    for d in range(40, 46):  # месяц назад больше всего слушала 9mice
        out += [listen(ago(d, 20), "t4", "9mice", year=2021)] * 3
    out.append(listen(ago(120, 20), "t5", "Massive Attack", year=1998, genre="Trip-Hop"))
    out.append(listen(ago(4, 20), "t5", "Massive Attack", year=1998, genre="Trip-Hop"))  # вернулась через 4 месяца
    return sorted(out, key=lambda l: l.ts)


def test_week_stats_with_rank_changes_and_discoveries():
    misha = [listen(ago(1, 18), "t3", "Hauschka", user="misha"), listen(ago(2, 18), "t1", "Скриптонит", user="misha")]
    everyone = sorted(anna() + misha, key=lambda l: l.ts)
    s = Stats("Anna", anna(), [], None, everyone, viewer=misha, now=NOW).build("week")

    assert s["plays"] == 14 + 3 + 1 and s["artists"] == 3
    assert s["streak"] == 10 and s["best_streak"] == 10
    artists = s["top"]["artists"]
    assert [a["name"] for a in artists] == ["Скриптонит", "Hauschka", "Massive Attack"]
    assert artists[0]["change"] is not None  # прошлая неделя тоже была
    assert s["clock"]["title"] == "Вы полуночник" and s["peak"]["hour"] in (1, 2)
    assert sum(sum(row) for row in s["heat"]) == s["plays"]
    assert s["discoveries"]["comebacks"][0]["name"] == "Massive Attack"
    # Анна включила Скриптонита и Hauschka раньше Миши
    assert s["discoveries"]["pioneer_count"] == 2
    assert {a["name"] for a in s["shared"]} == {"Скриптонит", "Hauschka"}
    assert s["calendar"]["minutes"][-1] > 0 and len(s["calendar"]["minutes"]) >= 365
    assert datetime.fromisoformat(s["calendar"]["start"]).weekday() == 0


def test_month_vs_all_and_badges():
    month = Stats("anna", anna(), [], None, None, now=NOW).build("month")
    everything = Stats("anna", anna(), [], None, None, now=NOW).build("all")
    assert month["top"]["artists"][0]["name"] == "Скриптонит"
    assert everything["top"]["artists"][0]["name"] == "Скриптонит"  # 20 против 18 у 9mice
    assert everything["top"]["artists"][0]["change"] is None  # за всё время сравнивать не с чем
    assert month["top"]["genres"][0]["name"] == "Hip-Hop"
    assert everything["eras"]["year"] == 2014
    titles = {b["id"] for b in everything["badges"]}
    assert "night" not in titles  # 49 прослушиваний: для значка по часам мало
    assert "streak" in titles


def test_rank_changes():
    assert rank_changes(["a", "b", "c"], ["b", "a"]) == {"a": 1, "b": -1, "c": "new"}
    assert rank_changes(["a"], None) == {"a": None}


def test_behaviour_from_wave_events():
    events = [Event(ts=ago(1, 10) + n, track_id=f"w{n}", kind="complete", context_type="wave", source="audiomuse") for n in range(8)]
    events += [Event(ts=ago(1, 11) + n, track_id=f"a{n}", kind="early_skip", context_type="album") for n in range(4)]
    events.append(Event(ts=ago(1, 10), track_id="w1", kind="like"))
    b = Stats("anna", anna(), events, None, None, now=NOW).build("week")["behaviour"]
    assert b["sources"][0] == {"key": "wave", "label": "Моя волна", "share": 1.0}
    assert b["skip_rate"] == round(4 / 12, 3) and b["guessed"] == 1


def test_read_events_without_opening_a_space(tmp_path):
    store = Store(tmp_path / "server-x.db")
    store.add_event(Event(ts=1.0, track_id="t", kind="complete", context_type="wave"))
    events = read_events(tmp_path / "server-x.db")
    assert len(events) == 1 and events[0].context_type == "wave"
    assert read_events(tmp_path / "nope.db") == []


def test_navidrome_users(tmp_path):
    path = tmp_path / "navidrome.db"
    db = sqlite3.connect(path)
    db.executescript("CREATE TABLE user (id TEXT, user_name TEXT, name TEXT); INSERT INTO user VALUES ('1', 'anna', 'Аня'), ('2', 'misha', '');")
    db.commit()
    db.close()
    assert NavidromeHistory(path).users() == [("anna", "Аня"), ("misha", "misha")]


def test_profile_api_and_privacy(tmp_path):
    client = TestClient(create_app(Settings(demo=True, db_path=tmp_path / "test.db")))
    songs = client.app.state.runtime.main.profiles.index().snapshot.songs[:12]
    for t in songs:
        client.post("/api/events", json={"track_id": t.id, "outcome": "complete", "position": t.duration,
                                         "duration": t.duration, "context_type": "album"})
    listed = client.get("/api/profiles").json()["items"]
    assert len(listed) == 1 and listed[0]["me"]

    me = client.get("/api/profiles/me?period=week").json()
    assert me["me"] and not me["hidden"] and me["plays"] == 12
    assert me["privacy"] == {"visible": True, "now_playing": True, "hidden_artists": []}
    assert me["top"]["tracks"][0]["stream"].startswith("/api/stream/")
    assert client.get("/api/profiles/me?period=decade").status_code == 422
    assert client.get("/api/profiles/nobody").status_code == 404

    artist = songs[0]
    saved = client.put("/api/profile/privacy", json={"visible": False, "hidden_artists": [
        {"id": artist.artist_id, "name": artist.artist}, {"id": artist.artist_id, "name": artist.artist}]}).json()
    assert saved["visible"] is False and len(saved["hidden_artists"]) == 1 and saved["now_playing"] is True
    again = client.get("/api/profiles/me?period=week").json()
    assert not again["hidden"] and again["plays"] == 12  # себе — всё, со скрытыми исполнителями
