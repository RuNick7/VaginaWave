# VaginaWave на сервере

Сервис VaginaWave работает на том же сервере, что Navidrome и AudioMuse, отдельным Docker-контейнером. Веб-версия открывается в корне домена, например `https://music.example.com/`; прежний адрес с путём `/volna/` тоже работает. Navidrome на том же домене живёт под `/navi`. Войти может любой пользователь Navidrome своим логином и паролем. У каждого свои волна, история пропусков, профиль вкуса и настройки, а лайки и прослушивания уходят в Navidrome от его имени. Общий у всех только кэш звучания из AudioMuse. Адреса Navidrome и AudioMuse меняет администратор Navidrome или тот, кто подключил сервис.

```
телефон ──https──▶ Caddy ─┬─ /, /volna/* ──▶ volna:8765 ─┬─▶ Navidrome (Subsonic API)
                          │                              └─▶ audiomuse-flask:8000
                          ├─ /navi/* ──────▶ navidrome:4533   (ND_BASEURL=/navi)
                          └─ /rest/* ──────▶ navidrome:4533/navi/rest
```

## Что где лежит

| Путь на сервере | Что это |
|---|---|
| `/opt/volna/docker-compose.yml` | Контейнер VaginaWave, копия [`docker-compose.yml`](docker-compose.yml) |
| `/opt/volna/wave-service/` | Код сервиса, из него собирается образ |
| `/opt/volna/data/` | Настройки, сохранённый сервер, пароли вошедших пользователей, история волны каждого (`server-*.db`). Только эта папка и важна |
| `/root/navidrome-stack/data/navidrome/` → `/navidrome` | База Navidrome, подключена только на чтение: из неё берётся история прослушиваний для итогов года (`NAVIDROME_DB`). Другой путь — `NAVIDROME_DATA` в `/opt/volna/.env` |

Контейнер подключён к сети `navidrome-stack_default`, поэтому ходит к Navidrome и AudioMuse напрямую, а Caddy ходит к нему по имени `volna`. Наружу контейнер портов не открывает.

## Выкатить новую версию

```bash
./deploy/deploy.sh
```

Скрипт копирует `wave-service/` на сервер по SSH, пересобирает образ и перезапускает контейнер. Данные в `/opt/volna/data` не трогаются. Куда выкатывать, скрипт берёт из `VOLNA_SERVER=root@host` или из файла `deploy/.server` с той же строкой: файл не попадает в git, адрес сервера остаётся только у вас.

## Импорт из Spotify и Apple Music, докачка дискографий

Плейлисты по ссылке VaginaWave импортирует через Explo из того же стека: он достаёт список треков и докачивает недостающее, а VaginaWave собирает плейлист у того, кто импортировал. VaginaWave входит в веб-интерфейс Explo, логин и пароль лежат в `/opt/volna/.env`:

```
EXPLO_USER=…
EXPLO_PASSWORD=…
LIDARR_API_KEY=…
LASTFM_API_KEY=…
```

`LIDARR_API_KEY` нужен для докачки дискографий: со страницы артиста («Скачать дискографию») и из «Коллекция → Добавить исполнителя» любой пользователь ставит исполнителя в Lidarr со слежением за всеми альбомами, а качает их Soularr. Без этих строк всё остальное работает, а импорт и докачка в приложении показываются как ненастроенные.

`LASTFM_API_KEY` (тот же ключ, что `LASTFM_API_KEY` в `.env` navidrome-stack) нужен для популярных треков на странице артиста. Без него «Популярное» шло по прослушиваниям в этом сервисе, то есть по вкусу одной библиотеки. С ним порядок берётся из Last.fm (`artist.getTopTracks`, 500 самых слушаемых треков артиста; кэш на 3 дня), а треки библиотеки сопоставляются по названию с точностью до записи и транслита («Oschuschenya» = «Ощущения»). На каждый хит идёт одна версия песни, студийная, а не live или demo. Чего в топе Last.fm нет, идёт следом по прослушиваниям здесь. Без ключа порядок берётся у Navidrome (`getTopSongs`, тот же Last.fm через его настройки), но находит он меньше.

Кнопка «Скачать дискографию» ищет исполнителя по имени из тегов так же, как `scripts/lidarr-artists.py` в navidrome-stack: с точностью до транслита, порядка слов и артикля, а из «Moby Featuring Mylene Farmer» берёт главного. Тёзок (Drake, Chief Keef) и другое написание (Splean = Сплин, Skryptonite = Скриптонит) различают альбомы артиста из библиотеки (Lidarr находит их по названию и называет исполнителя), псевдонимы и размер дискографии из метаданных Lidarr (`api.lidarr.audio`, тот же источник, что у самого Lidarr). Если уверенности нет, приложение предлагает найти исполнителя вручную в «Добавить исполнителя». Исполнитель, которого попросили этой кнопкой или из «Добавить исполнителя», получает в Lidarr тег `vaginawave`: Soularr из navidrome-stack скачивает его пять главных релизов раньше остальной очереди.

## Анализ новых треков в AudioMuse

В волну попадают только треки, которые AudioMuse уже проанализировал. В его встроенном расписании («Cron» в веб-интерфейсе AudioMuse) заведена задача «Ежедневный анализ новых треков»: каждый день в 03:30 по Москве он разбирает только новые альбомы, уже проанализированные пропускает. VaginaWave перепрашивает треки без анализа раз в 6 часов, так что свежая докачка попадает в волну в течение дня после ночного анализа.

## Caddy

В `Caddyfile` стека Navidrome корень домена отдан VaginaWave, а Navidrome живёт под `/navi` (`ND_BASEURL: /navi` в его `docker-compose.yml`). Subsonic API (`/rest/*`) отвечает и в корне, поэтому приложениям и самому VaginaWave с адресом сервера без `/navi` ничего менять не нужно. Это важно и для истории волны: имя файла `server-*.db` считается от адреса Navidrome, который записан в сервисе, и при смене адреса история начнётся с нуля.

```caddy
{$ND_DOMAIN}:{$HTTPS_PORT} {
	encode zstd gzip

	@navi path /navi /navi/*
	handle @navi {
		reverse_proxy navidrome:4533
	}

	handle /rest/* {
		rewrite * /navi{uri}
		reverse_proxy navidrome:4533
	}

	@old_navidrome path /app /app/* /share/*
	redir @old_navidrome /navi{uri} 308

	redir /volna /volna/ 308
	handle_path /volna/* {
		reverse_proxy volna:8765 {
			header_up X-Forwarded-Prefix /volna
		}
	}

	handle {
		reverse_proxy volna:8765 {
			header_up -X-Forwarded-Prefix
		}
	}
}
```

После правки Caddy перечитывает конфиг без перезапуска. Если `Caddyfile` заменяли целиком (`scp`, `sed -i`), контейнер видит старый файл: тогда вместо этого `docker compose restart caddy` в папке стека.

```bash
docker exec navidrome-stack-caddy-1 caddy reload --config /etc/caddy/Caddyfile --adapter caddyfile
```

## Полезное

```bash
cd /opt/volna && docker compose logs -f volna   # журнал
cd /opt/volna && docker compose restart volna   # перезапуск
```
