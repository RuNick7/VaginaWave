"""История прослушиваний: каждое прослушивание с временем — для итогов года и статистики.

Главный источник — таблица scrobbles в базе Navidrome. Туда попадает всё, что слушали в любом
приложении (VaginaWave, Tempus, Feishin, веб-интерфейс Navidrome), с точным временем и у всех
пользователей сервера. Через Subsonic API её не отдают, поэтому сервис читает файл базы напрямую
и только на чтение (NAVIDROME_DB, на сервере каталог Navidrome подключён в контейнер read-only).

Без базы Navidrome остаются свои события «дослушал»: тогда видно только то, что играло в
VaginaWave, и только у текущего пользователя.

Файлы переезжают: Lidarr при импорте переносит альбом из soulseek/ и explo/ в lidarr/ под другим
именем, и Navidrome заводит новую запись, а старую помечает пропавшей (missing). Прослушивания
остаются на старой записи — её не проиграть. Поэтому прослушивание пропавшего файла переносим на
живую копию: того же PID, иначе с тем же названием у того же исполнителя (с точностью до
пунктуации — «You_re The Reason» = «You're The Reason»). Не нашлась — Listen.missing.
"""

from __future__ import annotations

import logging
import sqlite3
import threading
import time
from dataclasses import dataclass
from pathlib import Path

from .models import Track
from .store import Event

log = logging.getLogger(__name__)

TRACK = """m.id, m.title, COALESCE(a.name, m.artist), m.artist_id, m.album, m.album_id, m.duration,
       CASE WHEN m.original_year > 0 THEN m.original_year ELSE m.year END, COALESCE(m.genre, '')"""
QUERY = f"""
SELECT s.submission_time, u.user_name, {TRACK}, m.missing
FROM scrobbles s
JOIN media_file m ON m.id = s.media_file_id
JOIN user u ON u.id = s.user_id
LEFT JOIN artist a ON a.id = m.artist_id
WHERE s.submission_time >= ? AND s.submission_time < ?
ORDER BY s.submission_time
"""
TRACKS = f"SELECT {TRACK} FROM media_file m LEFT JOIN artist a ON a.id = m.artist_id WHERE m.id IN ({{marks}})"
CHUNK = 500


def title_key(title: str) -> str:
    return "".join(c for c in (title or "").casefold() if c.isalnum())


@dataclass(frozen=True)
class Listen:
    ts: float
    user: str  # логин Navidrome
    track_id: str
    title: str
    artist: str
    artist_id: str
    album: str = ""
    album_id: str = ""
    duration: float = 0.0
    year: int = 0
    genre: str = ""
    missing: bool = False  # файла больше нет, и живой копии не нашлось: не проиграть

    @classmethod
    def of(cls, ts: float, user: str, t: Track) -> "Listen":
        return cls(ts, user, t.id, t.title, t.artist, t.artist_id, t.album, t.album_id, t.duration, t.year, t.genre)


class NavidromeHistory:
    """Прослушивания всех пользователей из базы Navidrome. Файл открывается на каждый запрос:
    это дёшево, а Navidrome тем временем свободно пишет в базу. Всю историю помним полминуты:
    страница профиля и список слушателей просят её несколько раз подряд."""

    FRESH = 30.0

    def __init__(self, path: str | Path):
        self.path = Path(path)
        self._lock = threading.Lock()
        self._all: tuple[float, list[Listen]] | None = None

    def available(self) -> bool:
        return self.path.is_file()

    def _connect(self) -> sqlite3.Connection:
        return sqlite3.connect(f"file:{self.path}?mode=ro", uri=True, timeout=5)

    def listens(self, since: float = 0.0, until: float = 1e12) -> list[Listen]:
        if since <= 0 and until >= time.time():
            return [l for l in self.everything() if l.ts < until]
        return self._read(since, until)

    def everything(self) -> list[Listen]:
        """Вся история всех пользователей, по времени."""
        with self._lock:
            cached = self._all
            if cached is not None and time.time() - cached[0] < self.FRESH:
                return cached[1]
        rows = self._read(0.0, 1e12)
        with self._lock:
            self._all = (time.time(), rows)
        return rows

    def _read(self, since: float, until: float) -> list[Listen]:
        db = self._connect()
        try:
            rows = db.execute(QUERY, (since, until)).fetchall()
            lost = sorted({r[2] for r in rows if r[-1]})
            copies = live_copies(db, lost) if lost else {}
            tracks = {}
            ids = sorted(set(copies.values()))
            for i in range(0, len(ids), CHUNK):
                part = ids[i : i + CHUNK]
                tracks.update({t[0]: t for t in db.execute(TRACKS.format(marks=",".join("?" * len(part))), part)})
        finally:
            db.close()
        out = []
        for ts, user, *track, missing in rows:
            copy = tracks.get(copies.get(track[0], ""))
            if copy is not None:
                track, missing = list(copy), 0
            track_id, title, artist, artist_id, album, album_id, duration, year, genre = track
            out.append(Listen(float(ts), user or "", track_id, title or "", artist or "", artist_id or "", album or "",
                              album_id or "", float(duration or 0), int(year or 0), genre or "", bool(missing)))
        return out

    def users(self) -> list[tuple[str, str]]:
        """Аккаунты Navidrome: логин и отображаемое имя."""
        db = self._connect()
        try:
            return [(login, name or login) for login, name in db.execute("SELECT user_name, name FROM user ORDER BY user_name")]
        finally:
            db.close()


def live_copies(db: sqlite3.Connection, ids: list[str]) -> dict[str, str]:
    """Пропавший файл → живая копия: того же PID, иначе того же названия и исполнителя (лучше —
    с того же альбома), иначе у того же исполнителя с тем же названием без пунктуации."""
    out: dict[str, str] = {}
    for i in range(0, len(ids), CHUNK):
        part = ids[i : i + CHUNK]
        marks = ",".join("?" * len(part))
        for mid, title, artist, album, pid, artist_id in db.execute(
            f"SELECT id, title, artist, album, pid, artist_id FROM media_file WHERE id IN ({marks})", part
        ):
            hit = db.execute("SELECT id FROM media_file WHERE pid = ? AND missing = 0 LIMIT 1", (pid,)).fetchone() if pid else None
            if hit:
                out[mid] = hit[0]
                continue
            same = [c for c in db.execute("SELECT id, artist, album FROM media_file WHERE title = ? AND missing = 0", (title,))
                    if (c[1] or "").casefold() == (artist or "").casefold()]
            if not same and artist_id:
                key = title_key(title)
                same = [(c[0], c[1], c[2]) for c in db.execute(
                    "SELECT id, artist, album, title FROM media_file WHERE artist_id = ? AND missing = 0", (artist_id,))
                    if key and title_key(c[3]) == key]
            if same:
                same.sort(key=lambda c: (c[2] or "").casefold() != (album or "").casefold())
                out[mid] = same[0][0]
    return out


def event_listens(events: list[Event], songs: dict[str, Track], user: str) -> list[Listen]:
    """Запасной источник: дослушанные в VaginaWave треки одного пользователя."""
    return [
        Listen.of(e.ts, user, songs[e.track_id])
        for e in events
        if e.entity == "track" and e.kind == "complete" and e.track_id in songs
    ]
