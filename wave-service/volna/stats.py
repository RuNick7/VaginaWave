"""Подробная статистика аккаунта для страницы профиля: за неделю, месяц, год или всё время.

Те же источники, что у итогов года: история прослушиваний Navidrome (что, когда, сколько) и
события VaginaWave (пропуски, лайки, откуда трек). Периоды скользящие, от сейчас назад; топы
сравниваются с таким же предыдущим периодом — отсюда стрелки «поднялся на 3», «новое».
Календарь всегда за последние 53 недели, значки — за всё время.
"""

from __future__ import annotations

import statistics
from collections import Counter, defaultdict
from datetime import date, datetime, timedelta

from .history import Listen
from .library import LibraryIndex, cover_url, track_json
from .recap import (LIKE_DURING_PLAY, PARTS, PERSONA_LIFT, PLAY_KINDS, artist_key, day_label, decade_label,
                    genres_of, is_wave, longest_streak, persona)
from .store import Event

DAY = 86400.0
PERIODS = {"week": 7, "month": 30, "year": 365, "all": None}
TOP = 10
CALENDAR_WEEKS = 53
COMEBACK_GAP = 60 * DAY  # «вернулись к»: не слушали хотя бы два месяца
MIN_BEHAVIOUR = 10  # событий VaginaWave за период — иначе блок «как слушаете» не показываем
SOURCES = (  # откуда трек: ключ, подпись, контексты событий
    ("wave", "Моя волна", {"wave", "continue"}),
    ("album", "Альбомы", {"album"}),
    ("playlist", "Плейлисты", {"playlist", "list"}),
    ("artist", "Исполнители", {"artist"}),
    ("library", "Коллекция и поиск", {"library", "search", "track", "queue"}),
)
BADGE_CLOCK = {"night": "Полуночник", "morning": "Жаворонок", "day": "Музыка днём", "evening": "Музыка по вечерам"}
WEEKDAYS = ("понедельник", "вторник", "среда", "четверг", "пятница", "суббота", "воскресенье")


def source_of(e: Event) -> str:
    if is_wave(e):
        return "wave"
    for key, _, contexts in SOURCES:
        if e.context_type in contexts:
            return key
    return "other"


def rank_changes(now: list[str], before: list[str] | None) -> dict[str, int | str | None]:
    """Как сдвинулось место: +3 — поднялся, «new» — в прошлом периоде не звучал, None — сравнивать не с чем."""
    if before is None:
        return {k: None for k in now}
    was = {k: i for i, k in enumerate(before)}
    return {k: (was[k] - i if k in was else "new") for i, k in enumerate(now)}


class Stats:
    def __init__(self, user: str, listens: list[Listen], events: list[Event], index: LibraryIndex | None,
                 everyone: list[Listen] | None = None, viewer: list[Listen] | None = None, now: float | None = None):
        self.user = user
        self.all = listens  # этого пользователя за всё время, по времени (скрытые исполнители уже убраны)
        self.events = events
        self.index = index
        self.everyone = everyone  # все пользователи: кто первым включил исполнителя
        self.viewer = viewer  # прослушивания смотрящего, если это чужой профиль: «общее у вас»
        self.now = now if now is not None else datetime.now().timestamp()

    # --- как показывать ---

    def track(self, l: Listen, plays: int) -> dict:
        t = self.index.songs.get(l.track_id) if self.index else None
        out = track_json(t) if t else {
            "id": l.track_id, "title": l.title, "artist": l.artist, "album": l.album, "album_id": l.album_id,
            "artist_id": l.artist_id, "duration": l.duration, "year": l.year, "track_no": 0, "liked": False,
            "stream": f"/api/stream/{l.track_id}", "cover": cover_url(l.album_id or l.track_id), "reason": ""}
        return {**out, "plays": plays}

    def artist(self, key: str, sample: Listen) -> dict:
        entity = self.index.artists.get(key) if self.index else None
        cover = self.index.artist_json(entity)["cover"] if entity else cover_url(sample.album_id or sample.track_id)
        return {"id": sample.artist_id, "name": sample.artist, "cover": cover}

    def album(self, album_id: str, sample: Listen) -> dict:
        entity = self.index.albums.get(album_id) if self.index else None
        cover = self.index.album_json(entity)["cover"] if entity else cover_url(album_id)
        return {"id": album_id, "title": sample.album, "artist": sample.artist, "year": sample.year, "cover": cover}

    # --- статистика ---

    def build(self, period: str) -> dict:
        days = PERIODS.get(period, 30)
        start = self.now - days * DAY if days else 0.0
        prev = start - days * DAY if days else None
        L = [l for l in self.all if l.ts >= start]
        P = [l for l in self.all if prev is not None and prev <= l.ts < start] if days else None
        hours = [0] * 24
        heat = [[0] * 24 for _ in range(7)]
        for l in L:
            t = datetime.fromtimestamp(l.ts)
            hours[t.hour] += 1
            heat[t.weekday()][t.hour] += 1
        peak_hour = max(range(24), key=lambda h: hours[h]) if L else None
        peak_day = max(range(7), key=lambda d: sum(heat[d])) if L else None
        return {
            "period": period,
            "plays": len(L),
            "minutes": round(sum(l.duration for l in L) / 60),
            "artists": len({artist_key(l) for l in L}),
            "tracks": len({l.track_id for l in L}),
            "active_days": len({datetime.fromtimestamp(l.ts).date() for l in L}),
            **self.streaks(),
            "top": self.tops(L, P),
            "heat": heat,
            "peak": {"hour": peak_hour, "day": WEEKDAYS[peak_day] if peak_day is not None else ""},
            "clock": self.clock(hours) if L else None,
            "calendar": self.calendar(),
            "eras": self.eras(L),
            "behaviour": self.behaviour(start),
            "discoveries": self.discoveries(L, start),
            "badges": self.badges(),
            "shared": self.shared(),
            "since": day_label(datetime.fromtimestamp(self.all[0].ts).date()) + f" {datetime.fromtimestamp(self.all[0].ts).year}" if self.all else "",
            "last": self.all[-1].ts if self.all else None,
        }

    @staticmethod
    def clock(hours: list[int]) -> dict:
        """Кто по часам: label без «вы» — профиль смотрят и другие."""
        p = persona(hours)
        return {**p, "label": BADGE_CLOCK.get(p["part"], "Музыка круглые сутки")}

    def streaks(self) -> dict:
        days = sorted({datetime.fromtimestamp(l.ts).date() for l in self.all})
        best = longest_streak(days)[0] if days else 0
        today = datetime.fromtimestamp(self.now).date()
        current, d = 0, today if today in days else today - timedelta(days=1)  # сегодня ещё можно успеть
        have = set(days)
        while d in have:
            current += 1
            d -= timedelta(days=1)
        return {"streak": current, "best_streak": best}

    def tops(self, L: list[Listen], P: list[Listen] | None) -> dict:
        def ranked(items: list[Listen], key) -> list[tuple[str, int]]:
            counts = Counter(k for l in items for k in key(l))
            return counts.most_common()

        out = {}
        last = {}
        for l in L:
            last[("t", l.track_id)] = last[("a", artist_key(l))] = last[("al", l.album_id)] = l
        for name, key, shape in (
            ("artists", lambda l: [artist_key(l)], lambda k, n: {**self.artist(k, last[("a", k)]), "plays": n}),
            ("tracks", lambda l: [l.track_id], lambda k, n: self.track(last[("t", k)], n)),
            ("albums", lambda l: [l.album_id] if l.album_id else [], lambda k, n: {**self.album(k, last[("al", k)]), "plays": n}),
            ("genres", genres_of, lambda k, n: {"name": k, "plays": n}),
        ):
            now = ranked(L, key)
            before = [k for k, _ in ranked(P, key)] if P else None  # прошлый период пуст — сравнивать не с чем
            changes = rank_changes([k for k, _ in now], before)
            total = sum(n for _, n in now) or 1
            out[name] = [{**shape(k, n), "rank": i + 1, "change": changes[k], "share": round(n / total, 3)}
                         for i, (k, n) in enumerate(now[:TOP])]
        return out

    def calendar(self) -> dict:
        """Минуты по дням за последние 53 недели; начало — понедельник, чтобы сетка шла по неделям."""
        today = datetime.fromtimestamp(self.now).date()
        start = today - timedelta(days=today.weekday() + 7 * (CALENDAR_WEEKS - 1))
        minutes: dict[date, float] = defaultdict(float)
        for l in self.all:
            d = datetime.fromtimestamp(l.ts).date()
            if d >= start:
                minutes[d] += l.duration / 60
        length = (today - start).days + 1
        values = [round(minutes.get(start + timedelta(days=i), 0)) for i in range(length)]
        busiest = max(minutes, key=minutes.get) if minutes else None
        return {"start": start.isoformat(), "minutes": values,
                "busiest": {"label": day_label(busiest), "minutes": round(minutes[busiest])} if busiest else None}

    def eras(self, L: list[Listen]) -> dict | None:
        years = [l.year for l in L if 1900 < l.year <= datetime.fromtimestamp(self.now).year]
        if not years or len(years) < len(L) / 2:
            return None
        decades = Counter(y // 10 * 10 for y in years)
        return {"year": round(statistics.median(years)),
                "decades": [{"label": decade_label(d), "share": round(decades[d] / len(years), 3)}
                            for d in sorted(decades) if decades[d] / len(years) >= 0.02]}

    def behaviour(self, start: float) -> dict | None:
        played = [e for e in self.events if e.entity == "track" and e.kind in PLAY_KINDS and e.ts >= start]
        if len(played) < MIN_BEHAVIOUR:
            return None
        completes = [e for e in played if e.kind == "complete"]
        skips = [e for e in played if e.kind in ("early_skip", "late_skip")]
        by_source = Counter(source_of(e) for e in completes)
        labels = {key: label for key, label, _ in SOURCES} | {"other": "Другое"}
        total = max(1, len(completes))
        found: dict[str, float] = {}
        seen: set[str] = set()
        for e in sorted(self.events, key=lambda e: e.ts):
            if e.entity == "track" and e.kind in PLAY_KINDS and e.track_id not in seen:
                seen.add(e.track_id)
                if is_wave(e) and e.source != "favorites":
                    found[e.track_id] = e.ts
        guessed = {e.track_id for e in self.events if e.kind == "like" and e.entity == "track" and e.ts >= start
                   and e.track_id in found and e.ts > found[e.track_id] - LIKE_DURING_PLAY}
        return {"sources": [{"key": k, "label": labels[k], "share": round(n / total, 3)} for k, n in by_source.most_common()],
                "skip_rate": round(len(skips) / max(1, len(completes) + len(skips)), 3),
                "guessed": len(guessed)}

    def firsts(self) -> dict[str, dict[str, float]]:
        first: dict[str, dict[str, float]] = defaultdict(dict)
        for l in self.everyone or self.all:
            who = l.user.casefold()
            if who not in first[artist_key(l)]:
                first[artist_key(l)][who] = l.ts
        return first

    def pioneer(self) -> list[tuple[str, int]]:
        """Исполнители, которых этот человек первым на сервере включил, и сколько человек послушали следом."""
        if self.everyone is None:
            return []
        me = self.user.casefold()
        mine = {artist_key(l) for l in self.all}
        out = []
        for key, users in self.firsts().items():
            if key not in mine or me not in users:
                continue
            others = [ts for who, ts in users.items() if who != me]
            if others and users[me] < min(others):
                out.append((key, len(others)))
        plays = Counter(artist_key(l) for l in self.all)
        return sorted(out, key=lambda p: (-p[1], -plays[p[0]]))

    def discoveries(self, L: list[Listen], start: float) -> dict:
        first_mine: dict[str, float] = {}
        last_before: dict[str, float] = {}
        for l in self.all:
            k = artist_key(l)
            first_mine.setdefault(k, l.ts)
            if l.ts < start:
                last_before[k] = l.ts
        plays = Counter(artist_key(l) for l in L)
        sample = {artist_key(l): l for l in L}
        new = sorted((k for k in plays if first_mine[k] >= start), key=lambda k: -plays[k]) if start else []
        comebacks = sorted((k for k in plays if k in last_before and start - last_before[k] >= COMEBACK_GAP),
                           key=lambda k: -plays[k])
        pioneer = self.pioneer()
        every = {artist_key(l): l for l in self.all}
        return {"new_artists": len(new), "new": [self.artist(k, sample[k]) for k in new[:5]],
                "comebacks": [self.artist(k, sample[k]) for k in comebacks[:3]],
                "pioneer_count": len(pioneer),
                "pioneer": [{**self.artist(k, every[k]), "followers": n} for k, n in pioneer[:5]]}

    def badges(self) -> list[dict]:
        out = []
        hours = [0] * 24
        per_day: dict[date, float] = defaultdict(float)
        for l in self.all:
            t = datetime.fromtimestamp(l.ts)
            hours[t.hour] += 1
            per_day[t.date()] += l.duration / 60
        total = sum(hours)
        if total >= 50:
            best = max(PARTS, key=lambda p: sum(hours[h] for h in p[1]) / total / (len(p[1]) / 24))
            share = sum(hours[h] for h in best[1]) / total
            if share / (len(best[1]) / 24) >= PERSONA_LIFT:
                out.append({"id": best[0], "title": BADGE_CLOCK[best[0]], "text": f"{round(share * 100)}% музыки — {best[3]}"})
        pioneer = self.pioneer()
        if pioneer:
            out.append({"id": "pioneer", "title": f"Первооткрыватель ×{len(pioneer)}",
                        "text": "Первые на сервере прослушивания исполнителей, которых потом слушали другие"})
        if per_day and max(per_day.values()) >= 240:
            out.append({"id": "marathon", "title": "Марафон", "text": f"{round(max(per_day.values()) / 60)} ч музыки за один день"})
        best_streak = longest_streak(sorted(per_day))[0] if per_day else 0
        if best_streak >= 7:
            out.append({"id": "streak", "title": f"{best_streak} дней подряд", "text": "Самая длинная серия дней с музыкой"})
        for milestone in (10000, 1000, 100):
            if len(self.all) >= milestone:
                out.append({"id": "plays", "title": f"{milestone:,}".replace(",", " ") + " прослушиваний", "text": "За всё время на сервере"})
                break
        genres = {g for l in self.all for g in genres_of(l)}
        if len(genres) >= 8:
            out.append({"id": "genres", "title": f"Без границ: {len(genres)} жанров", "text": "Столько разных жанров звучало"})
        behaviour = self.behaviour(0.0)
        if behaviour and behaviour["guessed"] >= 5:
            out.append({"id": "wave", "title": f"Волна угадала {behaviour['guessed']}", "text": "Треков из «Моей волны» стали любимыми"})
        return out

    def shared(self) -> list[dict]:
        """Общие исполнители со смотрящим: у кого из двоих их меньше, тот и решает порядок."""
        if self.viewer is None:
            return []
        mine = Counter(artist_key(l) for l in self.all)
        theirs = Counter(artist_key(l) for l in self.viewer)
        both = sorted((k for k in mine if k in theirs), key=lambda k: -min(mine[k], theirs[k]))
        sample = {artist_key(l): l for l in self.all}
        return [self.artist(k, sample[k]) for k in both[:8]]
