"""Итоги года: сколько, что, когда и как вы слушали — карточками, как истории.

Считается из истории прослушиваний (history.py) и своих событий VaginaWave: пропуски, лайки и то,
что трек нашла волна, есть только у нас. Ответ — список карточек; у каждой свой type, а веб и
приложение показывают их по очереди и пропускают незнакомые. Даты приходят уже подписанными
(«14 ноября»), числа клиенты форматируют сами.

Говорим с человеком на «вы»: так в тексте не нужен род («слушали», а не «слушал/слушала»).
"""

from __future__ import annotations

import random
import re
import statistics
import time
from collections import Counter, defaultdict
from datetime import date, datetime, timedelta

from .history import Listen
from .library import LibraryIndex, cover_url, track_json
from .store import Event

MIN_PLAYS = 20  # меньше — итогов ещё нет, только счётчик «сколько осталось»
TOP = 5
PLAYLIST_SIZE = 50
NIGHT = range(0, 5)
WAVE_CONTEXTS = {"wave", "continue"}
WAVE_SOURCES = {"audiomuse", "similar", "random", "favorites", "steer"}  # старые события без context_type
PLAY_KINDS = {"complete", "early_skip", "late_skip", "dislike"}
MIN_WAVE_EVENTS = 20
LIKE_DURING_PLAY = 15 * 60  # лайк ставят, пока трек играет, — раньше, чем придёт событие «дослушал»
MONTHS = ("января", "февраля", "марта", "апреля", "мая", "июня", "июля", "августа", "сентября", "октября",
          "ноября", "декабря")
WEEKDAYS = ("понедельник", "вторник", "среда", "четверг", "пятница", "суббота", "воскресенье")
GENRE_SPLIT = re.compile(r"\s*[;,/]\s*")


def year_bounds(year: int) -> tuple[float, float]:
    """Начало и конец года по местному времени сервера (в контейнере TZ=Europe/Moscow)."""
    return datetime(year, 1, 1).timestamp(), datetime(year + 1, 1, 1).timestamp()


def recap_year(now: float | None = None) -> int | None:
    """Какие итоги звать с главной: в декабре — уходящего года, в январе — прошедшего."""
    t = datetime.fromtimestamp(now if now is not None else time.time())
    if t.month == 12:
        return t.year
    if t.month == 1:
        return t.year - 1
    return None


def day_label(d: date) -> str:
    return f"{d.day} {MONTHS[d.month - 1]}"


def pct(share: float) -> int:
    return round(share * 100)


def artist_key(l: Listen) -> str:
    return l.artist_id or l.artist.casefold()


def is_wave(e: Event) -> bool:
    if e.context_type:
        return e.context_type in WAVE_CONTEXTS
    return e.source in WAVE_SOURCES


def longest_streak(days: list[date]) -> tuple[int, date | None, date | None]:
    best, start, end = 0, None, None
    run_start, prev = None, None
    for d in days:
        if prev is not None and d - prev == timedelta(days=1):
            run = (d - run_start).days + 1
        else:
            run_start, run = d, 1
        if run > best:
            best, start, end = run, run_start, d
        prev = d
    return best, start, end


PARTS = (  # часть суток, её часы, кто вы, когда
    ("night", range(0, 5), "Вы полуночник", "между полуночью и пятью утра"),
    ("morning", range(5, 12), "Вы жаворонок", "до полудня"),
    ("day", range(12, 18), "Вы слушаете днём", "с полудня до шести вечера"),
    ("evening", range(18, 24), "Вы слушаете по вечерам", "после шести вечера"),
)
PERSONA_LIFT = 1.25  # часть суток должна звучать хотя бы на четверть чаще, чем при ровном слушании


def persona(hours: list[int]) -> dict:
    """Кто вы по часам. Сравниваем с ровным слушанием: ночь короче вечера, и 25% ночью — это много,
    а 25% вечером — ровно столько, сколько вечер занимает в сутках."""
    total = max(1, sum(hours))
    best = max(PARTS, key=lambda p: sum(hours[h] for h in p[1]) / total / (len(p[1]) / 24))
    share = sum(hours[h] for h in best[1]) / total
    if share / (len(best[1]) / 24) < PERSONA_LIFT:
        return {"title": "Музыка круглые сутки", "text": "Ни одно время суток не перевешивает", "part": ""}
    return {"title": best[2], "text": f"{pct(share)}% музыки — {best[3]}", "part": best[0]}


def genres_of(l: Listen) -> list[str]:
    return [g for g in GENRE_SPLIT.split(l.genre or "") if g][:1]


def decade_label(year: int) -> str:
    return f"{year // 10 % 10}0-е" if year < 2000 else f"{year // 10 * 10}-е"


def playlist_track_ids(listens: list[Listen], size: int = PLAYLIST_SIZE) -> list[str]:
    """«Мой год»: самые частые треки года, при равенстве — что звучало позже."""
    plays = Counter(l.track_id for l in listens)
    last = {l.track_id: l.ts for l in listens}
    return sorted(plays, key=lambda i: (-plays[i], -last[i]))[:size]


class Recap:
    def __init__(self, year: int, user: str, listens: list[Listen], everyone: list[Listen] | None,
                 events: list[Event], index: LibraryIndex | None):
        self.year = year
        self.user = user
        self.listens = listens  # этого пользователя за год, по времени
        self.everyone = everyone  # все пользователи сервера с начала истории до конца года; None — не знаем
        self.events = events  # события VaginaWave этого пользователя
        self.index = index

    # --- как показывать треки, артистов и альбомы ---

    def track(self, l: Listen, plays: int | None = None) -> dict:
        t = self.index.songs.get(l.track_id) if self.index else None
        if t is not None:
            out = track_json(t)
        else:
            out = {"id": l.track_id, "title": l.title, "artist": l.artist, "album": l.album, "album_id": l.album_id,
                   "artist_id": l.artist_id, "duration": l.duration, "year": l.year, "track_no": 0, "liked": False,
                   "stream": f"/api/stream/{l.track_id}", "cover": cover_url(l.album_id or l.track_id), "reason": ""}
        if plays is not None:
            out["plays"] = plays
        return out

    def artist_cover(self, key: str, sample: Listen) -> str:
        entity = self.index.artists.get(key) if self.index else None
        if entity is not None:
            return self.index.artist_json(entity)["cover"]
        return self.track(sample)["cover"]

    # --- карточки ---

    def build(self) -> dict:
        L = self.listens
        out = {"year": self.year, "plays": len(L), "need": MIN_PLAYS}
        if len(L) < MIN_PLAYS:
            return {**out, "enough": False}
        self.by_track = Counter(l.track_id for l in L)
        self.by_artist = Counter(artist_key(l) for l in L)
        self.artist_minutes = Counter()
        for l in L:
            self.artist_minutes[artist_key(l)] += l.duration / 60
        self.last = {}  # последний Listen каждого трека и артиста: названия и обложки
        for l in L:
            self.last[l.track_id] = l
            self.last["a:" + artist_key(l)] = l
        slides = [
            self.intro(),
            self.minutes(),
            self.artist_quiz(),
            self.top_artists(),
            self.top_tracks(),
            self.top_album(),
            self.clock(),
            self.wave(),
            self.discoveries(),
            self.era(),
        ]
        slides = [s for s in slides if s]
        slides.append(self.summary(slides))
        used: set[str] = set()  # не повторяться: у соседних карточек по возможности разные треки
        for s in slides:
            music = self.music(s, used)
            if music:
                s["music"] = music
                used.add(music["id"])
        return {**out, "enough": True, "slides": slides, "playlist_name": f"Мой {self.year}",
                "playlist_size": min(PLAYLIST_SIZE, len(self.by_track))}

    # --- музыка карточек: под каждую — свой трек из ваших же прослушиваний ---

    def soundtrack(self, pred, avoid: set[str] = frozenset()) -> dict | None:
        """Самый частый трек года среди прослушиваний под pred; уже звучавшие — только если других нет."""
        counts = Counter(l.track_id for l in self.listens if pred(l) and not l.missing)
        if not counts:
            return None
        ranked = counts.most_common()
        track_id, plays = next(((i, n) for i, n in ranked if i not in avoid), ranked[0])
        return self.track(self.last[track_id], plays)

    def music(self, s: dict, used: set[str] = frozenset()) -> dict | None:
        """Что играет под карточкой. Файла, который пропал и живой копии не имеет, не проиграть —
        тогда звучит самый частый трек года, который ещё не играл."""
        pick = self.pick_music(s, used)
        lost = {l.track_id for l in self.listens if l.missing}
        if pick is None or pick["id"] in lost:  # без музыки карточка не остаётся
            pick = self.soundtrack(lambda l: True, used)
        return pick

    def pick_music(self, s: dict, used: set[str]) -> dict | None:
        """Трек под карточку. Под вопросом про исполнителя он звучит только после ответа:
        клиент включает его, когда ответ показан."""
        kind = s["type"]
        of_artist = lambda a: lambda l: artist_key(l) == (a.get("id") or a.get("name", "").casefold())  # noqa: E731
        if kind == "intro":
            return s["track"]
        if kind == "minutes":  # не трек года: его черёд позже
            ranked = [i for i, _ in self.by_track.most_common(6)][1:] or [self.by_track.most_common(1)[0][0]]
            pick = next((i for i in ranked if i not in used), ranked[0])
            return self.track(self.last[pick], self.by_track[pick])
        if kind == "artist_quiz":  # любимый трек исполнителя года — из тех, что играют
            return self.soundtrack(of_artist(s["artist"]))
        if kind == "top_artists":
            items = s["items"]
            return self.soundtrack(of_artist(items[1] if len(items) > 1 else items[0]), used)
        if kind in ("top_tracks",):
            return s["items"][0]
        if kind == "top_album":
            return self.soundtrack(lambda l: l.album_id == s["items"][0]["id"], used)
        if kind == "clock":
            return self.soundtrack(lambda l: datetime.fromtimestamp(l.ts).hour == s["peak_hour"], used)
        if kind == "wave":
            return s["guessed_tracks"][0] if s["guessed_tracks"] else None
        if kind == "discoveries":
            found = s["pioneer"] or s["examples"]
            return self.soundtrack(of_artist(found[0]), used) if found else None
        if kind == "era" and s.get("year"):
            decade = s["year"] // 10 * 10
            return self.soundtrack(lambda l: l.year // 10 * 10 == decade, used)
        if kind == "summary":
            return s["track"]
        return None

    def intro(self) -> dict:
        first = self.listens[0]
        when = datetime.fromtimestamp(first.ts)
        return {"type": "intro", "title": f"Всё началось {day_label(when.date())}",
                "text": f"Первым в {self.year} году зазвучал этот трек, в {when:%H:%M}.",
                "track": self.track(first)}

    def minutes(self) -> dict:
        per_day: dict[date, float] = defaultdict(float)
        for l in self.listens:
            per_day[datetime.fromtimestamp(l.ts).date()] += l.duration / 60
        days = sorted(per_day)
        streak, start, end = longest_streak(days)
        busiest = max(days, key=lambda d: per_day[d])
        total = round(sum(per_day.values()))
        return {"type": "minutes", "minutes": total, "plays": len(self.listens),
                "tracks": len(self.by_track), "artists": len(self.by_artist),
                "active_days": len(days), "streak": streak,
                "streak_label": f"{day_label(start)} — {day_label(end)}" if streak > 1 else "",
                "busiest": {"label": day_label(busiest), "minutes": round(per_day[busiest])}}

    def artist_info(self, key: str) -> dict:
        sample = self.last["a:" + key]
        mine = [l for l in self.listens if artist_key(l) == key]
        top = Counter(l.track_id for l in mine).most_common(1)[0]
        days = {datetime.fromtimestamp(l.ts).date() for l in mine}
        return {"id": sample.artist_id, "name": sample.artist, "cover": self.artist_cover(key, sample),
                "plays": self.by_artist[key], "minutes": round(self.artist_minutes[key]),
                "share": round(self.by_artist[key] / len(self.listens), 3), "days": len(days),
                "top_track": self.track(self.last[top[0]], top[1])}

    def artist_quiz(self) -> dict | None:
        top = [k for k, _ in self.by_artist.most_common(3)]
        if len(top) < 3:
            return None
        options = list(top)
        random.Random(f"{self.user}:{self.year}").shuffle(options)
        return {"type": "artist_quiz", "title": "Угадайте исполнителя года",
                "options": [{"id": self.last["a:" + k].artist_id, "name": self.last["a:" + k].artist} for k in options],
                "answer": options.index(top[0]), "artist": self.artist_info(top[0])}

    def top_artists(self) -> dict:
        return {"type": "top_artists", "title": "Ваши исполнители",
                "items": [{**self.artist_info(k), "rank": n + 1} for n, (k, _) in enumerate(self.by_artist.most_common(TOP))]}

    def top_tracks(self) -> dict:
        items = [self.track(self.last[i], n) for i, n in self.by_track.most_common(TOP)]
        first = self.by_track.most_common(1)[0][0]
        night = sum(1 for l in self.listens if l.track_id == first and datetime.fromtimestamp(l.ts).hour in NIGHT)
        return {"type": "top_tracks", "title": "Трек года", "items": items, "night_plays": night}

    def top_album(self) -> dict | None:
        by_album = Counter(l.album_id for l in self.listens if l.album_id)
        if not by_album:
            return None
        items = []
        for album_id, plays in by_album.most_common(3):
            sample = next(l for l in reversed(self.listens) if l.album_id == album_id)
            entity = self.index.albums.get(album_id) if self.index else None
            cover = self.index.album_json(entity)["cover"] if entity else self.track(sample)["cover"]
            items.append({"id": album_id, "title": sample.album, "artist": sample.artist, "cover": cover,
                          "year": sample.year, "plays": plays})
        return {"type": "top_album", "title": "Альбом года", "items": items}

    def clock(self) -> dict:
        hours = [0] * 24
        weekdays = [0] * 7
        for l in self.listens:
            t = datetime.fromtimestamp(l.ts)
            hours[t.hour] += 1
            weekdays[t.weekday()] += 1
        peak = max(range(24), key=lambda h: hours[h])
        return {"type": "clock", **persona(hours), "hours": hours, "peak_hour": peak,
                "peak_day": WEEKDAYS[max(range(7), key=lambda d: weekdays[d])]}

    def wave(self) -> dict | None:
        start, end = year_bounds(self.year)
        played = [e for e in self.events if e.entity == "track" and e.kind in PLAY_KINDS and start <= e.ts < end]
        if len(played) < MIN_WAVE_EVENTS:
            return None
        completes = [e for e in played if e.kind == "complete"]
        skips = [e for e in played if e.kind in ("early_skip", "late_skip")]
        found_in_wave: dict[str, float] = {}
        seen: set[str] = set()
        for e in sorted(self.events, key=lambda e: e.ts):
            if e.entity != "track" or e.kind not in PLAY_KINDS or e.track_id in seen:
                continue
            seen.add(e.track_id)
            if is_wave(e) and e.source != "favorites":  # любимое волна не «нашла», оно уже было
                found_in_wave[e.track_id] = e.ts
        liked = {e.track_id for e in self.events
                 if e.kind == "like" and e.entity == "track" and start <= e.ts < end
                 and e.track_id in found_in_wave and e.ts > found_in_wave[e.track_id] - LIKE_DURING_PLAY}
        examples = sorted(liked, key=lambda i: -self.by_track.get(i, 0))[:3]
        songs = self.index.songs if self.index else {}
        return {"type": "wave", "title": "Волна угадала" if liked else "Моя волна",
                "guessed": len(liked),
                "guessed_tracks": [track_json(songs[i]) for i in examples if i in songs],
                "wave_share": round(sum(1 for e in completes if is_wave(e)) / max(1, len(completes)), 3),
                "skip_rate": round(len(skips) / max(1, len(completes) + len(skips)), 3)}

    def discoveries(self) -> dict | None:
        start, _ = year_bounds(self.year)
        history = self.everyone if self.everyone is not None else self.listens
        first: dict[str, dict[str, float]] = defaultdict(dict)  # артист → пользователь → когда впервые
        for l in history:
            who = l.user.casefold()
            if who not in first[artist_key(l)]:
                first[artist_key(l)][who] = l.ts
        me = self.user.casefold()
        new = [k for k in self.by_artist if first[k].get(me, 0) >= start]
        if not new:
            return None
        pioneer = []
        if self.everyone is not None:
            for k in new:
                others = [ts for who, ts in first[k].items() if who != me]
                if others and first[k][me] < min(others):
                    pioneer.append((k, len(others)))
        pioneer.sort(key=lambda p: (-p[1], -self.by_artist[p[0]]))
        examples = sorted(new, key=lambda k: -self.by_artist[k])[:3]
        return {"type": "discoveries", "title": "Открытия года", "new_artists": len(new),
                "examples": [self.artist_info(k) for k in examples],
                "pioneer_count": len(pioneer),
                "pioneer": [{**self.artist_info(k), "followers": n} for k, n in pioneer[:3]]}

    def era(self) -> dict | None:
        years = [l.year for l in self.listens if 1900 < l.year <= self.year]
        genres = Counter(g for l in self.listens for g in genres_of(l))
        if len(years) < len(self.listens) / 2 and not genres:
            return None
        out: dict = {"type": "era", "title": "Ваша эпоха"}
        if len(years) >= len(self.listens) / 2:
            decades = Counter(y // 10 * 10 for y in years)
            out["year"] = round(statistics.median(years))
            out["decades"] = [{"label": decade_label(d), "share": round(decades[d] / len(years), 3)}
                              for d in sorted(decades) if decades[d] / len(years) >= 0.02]
        if genres:
            total = sum(genres.values())
            out["genres"] = [{"name": g, "share": round(n / total, 3)} for g, n in genres.most_common(3)]
        return out

    def summary(self, slides: list[dict]) -> dict:
        kinds = {s["type"]: s for s in slides}
        minutes = kinds["minutes"]
        artist = self.artist_info(self.by_artist.most_common(1)[0][0])
        track = kinds["top_tracks"]["items"][0]
        era = kinds.get("era", {})
        return {"type": "summary", "title": f"Ваш {self.year}", "minutes": minutes["minutes"],
                "plays": minutes["plays"], "artists": minutes["artists"],
                "artist": {k: artist[k] for k in ("id", "name", "cover")}, "track": track,
                "genre": (era.get("genres") or [{}])[0].get("name", ""), "era_year": era.get("year"),
                "persona": kinds["clock"]["title"]}
