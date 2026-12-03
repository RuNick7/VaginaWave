"""История прослушиваний: каждое прослушивание с временем — для итогов года и статистики.

Главный источник — таблица scrobbles в базе Navidrome. Туда попадает всё, что слушали в любом
приложении (VaginaWave, Tempus, Feishin, веб-интерфейс Navidrome), с точным временем и у всех
пользователей сервера. Через Subsonic API её не отдают, поэтому сервис читает файл базы напрямую
и только на чтение (NAVIDROME_DB, на сервере каталог Navidrome подключён в контейнер read-only).

Без базы Navidrome остаются свои события «дослушал»: тогда видно только то, что играло в
VaginaWave, и только у текущего пользователя.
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

QUERY = """
SELECT s.submission_time, u.user_name, m.id, m.title, COALESCE(a.name, m.artist), m.artist_id,
       m.album, m.album_id, m.duration,
       CASE WHEN m.original_year > 0 THEN m.original_year ELSE m.year END,
       COALESCE(m.genre, '')
FROM scrobbles s
JOIN media_file m ON m.id = s.media_file_id
JOIN user u ON u.id = s.user_id
LEFT JOIN artist a ON a.id = m.artist_id
WHERE s.submission_time >= ? AND s.submission_time < ?
ORDER BY s.submission_time
"""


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
        finally:
            db.close()
        return [
            Listen(float(ts), user or "", track_id, title or "", artist or "", artist_id or "", album or "",
                   album_id or "", float(duration or 0), int(year or 0), genre or "")
            for ts, user, track_id, title, artist, artist_id, album, album_id, duration, year, genre in rows
        ]

    def users(self) -> list[tuple[str, str]]:
        """Аккаунты Navidrome: логин и отображаемое имя."""
        db = self._connect()
        try:
            return [(login, name or login) for login, name in db.execute("SELECT user_name, name FROM user ORDER BY user_name")]
        finally:
            db.close()


def event_listens(events: list[Event], songs: dict[str, Track], user: str) -> list[Listen]:
    """Запасной источник: дослушанные в VaginaWave треки одного пользователя."""
    return [
        Listen.of(e.ts, user, songs[e.track_id])
        for e in events
        if e.entity == "track" and e.kind == "complete" and e.track_id in songs
    ]
