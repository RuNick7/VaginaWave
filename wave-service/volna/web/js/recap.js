// Итоги года: карточки, которые листаются как истории. Сервис присылает список карточек
// (type и данные, даты уже подписаны), здесь — как их показать. Незнакомые карточки пропускаем:
// сервис может быть новее страницы.
import { get, post, rel } from "./api.js";
import { cover, h, icon, plural, prefs, savePrefs, toast } from "./dom.js";
import { empty, loading } from "./components.js";
import { RecapMusic } from "./recap-music.js";

const fmt = (n) => Math.round(n).toLocaleString("ru-RU");
const pct = (x) => `${Math.round(x * 100)}%`;
const times = (n) => `${fmt(n)} ${plural(n, ["раз", "раза", "раз"])}`;
const plays = (n) => `${fmt(n)} ${plural(n, ["прослушивание", "прослушивания", "прослушиваний"])}`;
const REDUCED = window.matchMedia?.("(prefers-reduced-motion: reduce)").matches;
// сколько карточка стоит сама, прежде чем перелистнуться; вопрос ждёт ответа, сводка — вас
const DURATION = { top_artists: 11000, top_tracks: 11000, discoveries: 11000, era: 10000 };
const DEFAULT_DURATION = 9000;
const HOLD = 220; // дольше — это «подержать, чтобы остановить», а не касание
const SOUND_ON = '<path d="M4 9v6h3l5 4V5L7 9z"/><path d="M16 9a4 4 0 0 1 0 6M18.5 6.5a7.5 7.5 0 0 1 0 11"/>';
const SOUND_OFF = '<path d="M4 9v6h3l5 4V5L7 9z"/><path d="M16 9.5l5 5M21 9.5l-5 5"/>';

export function setupRecap(box, ctx) {
  const { player, navigate } = ctx;
  const music = new RecapMusic();
  let year = 0;
  let slides = [];
  let at = 0;
  let guess = null; // ответ в «угадайте исполнителя»: индекс или -1, если пропустили
  let userPaused = false; // кнопка паузы
  let holding = false; // палец держит карточку
  let musicOff = false; // ушли слушать трек целиком в плеер: итоги молчат, пока не включите звук
  let playerWasPlaying = false;
  let holdTimer = null;
  let pressX = null;
  let beat = 0;

  const bars = h("div", { class: "recap__bars" });
  const pauseButton = h("button", { class: "icon-btn", type: "button", "aria-label": "Пауза", onClick: () => setUserPaused(!userPaused) }, icon("pause"));
  const soundButton = h("button", { class: "icon-btn", type: "button", "aria-label": "Звук", onClick: toggleSound });
  const closeButton = h("button", { class: "icon-btn", type: "button", "aria-label": "Закрыть итоги", onClick: hide }, icon("close"));
  const top = h("div", { class: "recap__top" }, bars, pauseButton, soundButton, closeButton);
  const stage = h("div", { class: "recap__stage" });
  const nowPlaying = h("button", { class: "recap__now", type: "button", title: "Слушать целиком" });
  const prevButton = h("button", { class: "btn btn--icon", type: "button", "aria-label": "Предыдущая карточка", onClick: () => go(at - 1) }, icon("back"));
  const nextButton = h("button", { class: "btn btn--icon btn--primary", type: "button", "aria-label": "Следующая карточка", onClick: () => go(at + 1) }, icon("chevron"));
  const nav = h("div", { class: "recap__nav" }, prevButton, nowPlaying, nextButton);

  music.muted = Boolean(prefs().recapMuted);
  music.onState = renderSound;
  nowPlaying.addEventListener("click", () => music.track && play(music.track));

  function renderSound() {
    const off = music.muted || musicOff || music.blocked;
    soundButton.innerHTML = `<span class="ic" aria-hidden="true"><svg viewBox="0 0 24 24">${off ? SOUND_OFF : SOUND_ON}</svg></span>`;
    soundButton.setAttribute("aria-label", off ? "Включить звук" : "Выключить звук");
    soundButton.classList.toggle("is-attention", music.blocked && !music.muted && !musicOff);
    const t = music.track;
    nowPlaying.hidden = !t || musicOff;
    if (t) {
      nowPlaying.replaceChildren(h("span", { class: `eq${music.playing && !music.muted ? " is-on" : ""}`, "aria-hidden": "true" }, h("i"), h("i"), h("i")),
        h("span", { class: "recap__now-text" }, `${t.title} — ${t.artist}`));
    }
  }

  function toggleSound() {
    music.setup(); // нажатие — можно включать звук, даже если открыли по ссылке
    if (musicOff || music.blocked) {
      musicOff = false;
      if (player.playing) player.toggle();
      if (music.muted) music.setMuted(false);
      savePrefs({ recapMuted: false });
      soundtrack(true);
      return renderSound();
    }
    music.setMuted(!music.muted);
    savePrefs({ recapMuted: music.muted });
  }

  function paused() {
    return userPaused || holding || document.hidden;
  }

  function applyPause() {
    const p = paused();
    box.classList.toggle("is-paused", p);
    pauseButton.replaceChildren(icon(userPaused ? "play" : "pause"));
    pauseButton.setAttribute("aria-label", userPaused ? "Продолжить" : "Пауза");
    if (p && !music.paused) music.pause();
    else if (!p && music.paused && !musicOff) music.resume();
  }

  function setUserPaused(on) {
    userPaused = on;
    applyPause();
  }

  function onVisibility() {
    if (!box.hidden) applyPause();
  }

  function onKey(event) {
    if (box.hidden) return;
    const actions = { Escape: hide, ArrowRight: () => go(at + 1), ArrowLeft: () => go(at - 1), Space: () => setUserPaused(!userPaused), KeyM: toggleSound };
    const action = actions[event.code] || actions[event.key];
    if (!action || event.target.closest?.("input, textarea")) return;
    if (event.code === "Space" && event.target.closest?.("button, a")) return;
    event.preventDefault();
    event.stopPropagation(); // стрелки не листают треки в плеере под итогами
    action();
  }

  // касание: слева — назад, справа — дальше; подержать — остановить, отпустить — дальше играет
  stage.addEventListener("pointerdown", (event) => {
    if (event.target.closest("button, a") || event.button > 0) return;
    pressX = event.clientX;
    clearTimeout(holdTimer);
    holdTimer = setTimeout(() => {
      holding = true;
      applyPause();
    }, HOLD);
  });
  const release = (event, tap) => {
    if (pressX === null) return;
    clearTimeout(holdTimer);
    const wasHolding = holding;
    holding = false;
    applyPause();
    const x = pressX;
    pressX = null;
    if (!tap || wasHolding || event.target.closest?.("button, a")) return;
    const rect = stage.getBoundingClientRect();
    go(x - rect.left < rect.width / 3 ? at - 1 : at + 1);
  };
  stage.addEventListener("pointerup", (event) => release(event, true));
  stage.addEventListener("pointercancel", (event) => release(event, false));
  stage.addEventListener("pointerleave", (event) => release(event, false));

  // обложка «дышит», а линии на фоне идут волнами в такт музыке итогов
  function pulse() {
    if (box.hidden) return;
    const level = music.loudness();
    beat += (level - beat) * 0.25;
    stage.style.setProperty("--beat", beat.toFixed(3));
    requestAnimationFrame(pulse);
  }

  function hide() {
    box.hidden = true;
    box.replaceChildren();
    clearTimeout(holdTimer);
    music.stop();
    document.body.classList.remove("recap-open");
    document.removeEventListener("keydown", onKey, true);
    document.removeEventListener("visibilitychange", onVisibility);
    ctx.applyInterface?.(); // линии снова слушают основной плеер
    window.Topo?.setDim(document.body.dataset.route !== "home");
    if (playerWasPlaying && !player.playing && !musicOff) player.toggle();
  }

  function message(title, text) {
    box.replaceChildren(top, h("div", { class: "recap__empty" }, h("div", {}, h("h2", { class: "recap__title" }, title), text && h("p", { class: "recap__text" }, text))));
  }

  async function open(y) {
    music.setup(); // ещё внутри нажатия на баннер: потом браузер звук не разрешит
    year = y;
    box.hidden = false;
    userPaused = false;
    holding = false;
    musicOff = false;
    playerWasPlaying = player.playing;
    if (player.playing) player.toggle(); // своя музыка у итогов: основной плеер ждёт
    document.body.classList.add("recap-open");
    document.addEventListener("keydown", onKey, true);
    document.addEventListener("visibilitychange", onVisibility);
    window.Topo?.setDim(false);
    window.Topo?.setEnergySource(() => music.loudness());
    requestAnimationFrame(pulse);
    applyPause();
    renderSound();
    bars.replaceChildren();
    box.replaceChildren(top, h("div", { class: "recap__empty" }, loading()));
    let data;
    try {
      data = await get(`/api/recap/${year}`);
    } catch (error) {
      return box.replaceChildren(top, h("div", { class: "recap__empty" }, empty(error.message)));
    }
    if (!data.enough) {
      return message(`Итоги ${year}`, `Для итогов нужно ${plays(data.need)}, пока — ${fmt(data.plays)}. Слушайте дальше, карточки соберутся сами.`);
    }
    slides = data.slides.filter((s) => RENDER[s.type]);
    slides.playlist = { name: data.playlist_name, size: data.playlist_size };
    at = 0;
    guess = null;
    bars.replaceChildren(...slides.map(() => h("span", { class: "recap__bar" }, h("span"))));
    box.replaceChildren(top, stage, nav);
    show();
  }

  function go(i) {
    const s = slides[at];
    if (i > at && s?.type === "artist_quiz" && guess === null) {
      guess = -1; // пропустили вопрос: сначала покажем ответ
      return show();
    }
    if (i < 0 || i >= slides.length) return;
    at = i;
    show();
  }

  /** Музыка карточки. Под вопросом про исполнителя играет прежняя — его трек выдал бы ответ. */
  function soundtrack(force = false) {
    const s = slides[at];
    if (!s || musicOff) return;
    // что зазвучит следующим, загружаем заранее: ответ на вопрос или следующая карточка
    const quiz = s.type === "artist_quiz" && guess === null;
    music.preload(quiz ? s.music : slides[at + 1]?.music);
    if (quiz) return;
    if (s.music) music.play(s.music);
    else if (force && music.track) music.play(music.track);
    music.preload(slides[at + 1]?.music);
  }

  /** Полоска текущей карточки заполняется за её время; заполнилась — дальше. */
  function startTimer() {
    const s = slides[at];
    const bar = bars.children[at];
    const fill = h("span");
    bar.replaceChildren(fill);
    const waits = s.type === "summary" || (s.type === "artist_quiz" && guess === null);
    if (waits) return;
    bar.classList.add("is-current");
    fill.style.animationDuration = `${DURATION[s.type] || DEFAULT_DURATION}ms`;
    fill.addEventListener("animationend", () => {
      if (!box.hidden && slides[at] === s) go(at + 1);
    }, { once: true });
  }

  function show() {
    [...bars.children].forEach((bar, i) => {
      bar.classList.toggle("is-done", i < at);
      bar.classList.remove("is-current");
    });
    const s = slides[at];
    const slide = h("div", { class: "recap__slide", dataset: { type: s.type } }, ...RENDER[s.type](s).filter(Boolean));
    [...slide.children].forEach((child, i) => child.style.setProperty("--i", i));
    slide.querySelectorAll(".recap__list, .recap__options, .recap__artists, .recap__decades, .recap__chips, .recap__facts").forEach((list) =>
      [...list.children].forEach((child, j) => child.style.setProperty("--j", j)));
    stage.replaceChildren(slide);
    stage.scrollTop = 0;
    slide.querySelectorAll("[data-count]").forEach(countUp);
    prevButton.disabled = at === 0;
    nextButton.hidden = at === slides.length - 1;
    soundtrack();
    startTimer();
    applyPause();
  }

  /** Число набегает от from до своего значения, как счётчик. */
  function countUp(el) {
    const to = Number(el.dataset.count);
    const from = Number(el.dataset.from || 0);
    const show = (v) => { el.textContent = el.dataset.plain ? String(Math.round(v)) : fmt(v); };
    if (REDUCED || to === from) return show(to);
    const started = performance.now() + 250;
    const duration = 1400;
    const tick = (now) => {
      const t = Math.min(1, Math.max(0, (now - started) / duration));
      show(from + (to - from) * (1 - (1 - t) ** 3));
      if (t < 1 && el.isConnected) requestAnimationFrame(tick);
    };
    show(from);
    requestAnimationFrame(tick);
  }

  // --- общие кусочки ---

  const title = (text) => h("h2", { class: "recap__title" }, text);
  const text = (value, strong = false) => h("p", { class: `recap__text${strong ? " recap__text--strong" : ""}` }, value);
  // number — число: набегает счётчиком (plain — без пробелов в тысячах, для года)
  const big = (number, unit, { from = 0, plain = false } = {}) => h("div", { class: "recap__big" },
    h("span", { class: "recap__num", dataset: plain ? { count: number, from, plain: "1" } : { count: number, from } }, plain ? String(from) : fmt(from)),
    unit && h("span", { class: "recap__unit" }, unit));
  function play(track) {
    // целиком — в основном плеере; итоги замолкают, пока снова не включите звук
    musicOff = true;
    music.stop();
    playerWasPlaying = false;
    player.playList([track], 0, { type: "other", id: "recap", title: `Итоги ${year}` });
    renderSound();
  }

  function trackRow(t, rank, extra) {
    return h("button", { class: "recap__row", type: "button", title: "Послушать", onClick: () => play(t) },
      rank && h("span", { class: "recap__rank" }, rank),
      cover(t.cover, "cover--sm"),
      h("span", { class: "recap__row-text" }, h("span", { class: "recap__row-title" }, t.title), h("span", { class: "recap__row-sub" }, t.artist)),
      extra && h("span", { class: "recap__row-n" }, extra));
  }

  function artistRow(a, rank, extra) {
    return h("button", { class: "recap__row", type: "button", onClick: () => openPage("artist", a.id) },
      rank && h("span", { class: "recap__rank" }, rank),
      cover(a.cover, "cover--sm cover--round"),
      h("span", { class: "recap__row-text" }, h("span", { class: "recap__row-title" }, a.name)),
      extra && h("span", { class: "recap__row-n" }, extra));
  }

  function openPage(type, id) {
    if (!id) return;
    hide();
    navigate(`#/${type}/${encodeURIComponent(id)}`);
  }

  // --- карточки ---

  const RENDER = {
    intro: (s) => [
      h("p", { class: "recap__eyebrow" }, `Итоги ${year}`),
      title(s.title),
      h("button", { class: "recap__hero", type: "button", "aria-label": `Послушать: ${s.track.title}`, onClick: () => play(s.track) }, cover(s.track.cover, "recap__cover")),
      h("div", { class: "recap__name" }, s.track.title),
      h("div", { class: "recap__sub" }, s.track.artist),
      text(s.text),
    ],

    minutes: (s) => {
      const hours = Math.round(s.minutes / 60);
      const days = Math.round(s.minutes / 1440);
      const out = [
        h("p", { class: "recap__eyebrow" }, `${year} год в музыке`),
        big(s.minutes, `${plural(s.minutes, ["минута", "минуты", "минут"])} музыки`),
        days >= 2 ? text(`Это ${fmt(days)} ${plural(days, ["сутки", "суток", "суток"])} без пауз.`, true)
          : hours >= 2 ? text(`Это ${fmt(hours)} ${plural(hours, ["час", "часа", "часов"])} без пауз.`, true) : null,
        text(`${plays(s.plays)}, ${fmt(s.tracks)} ${plural(s.tracks, ["трек", "трека", "треков"])} и ${fmt(s.artists)} ${plural(s.artists, ["исполнитель", "исполнителя", "исполнителей"])}.`),
        text(`Самый громкий день — ${s.busiest.label}: ${fmt(s.busiest.minutes)} мин.`),
      ];
      if (s.streak > 1) out.push(text(`${s.streak} ${plural(s.streak, ["день", "дня", "дней"])} подряд с музыкой: ${s.streak_label}.`));
      return out;
    },

    artist_quiz: (s) => {
      const a = s.artist;
      const options = h("div", { class: "recap__options" }, ...s.options.map((o, i) => h("button", {
        class: `recap__option${guess !== null && i === s.answer ? " is-right" : ""}${guess === i && i !== s.answer ? " is-wrong" : ""}`,
        type: "button",
        disabled: guess !== null,
        onClick: () => { guess = i; show(); },
      }, o.name)));
      if (guess === null) return [title(s.title), text("Кого вы слушали больше всех?"), options];
      return [
        title(guess === s.answer ? "Точно" : guess === -1 ? "Исполнитель года" : "Почти"),
        h("button", { class: "recap__hero", type: "button", onClick: () => openPage("artist", a.id) }, cover(a.cover, "recap__cover cover--round")),
        h("div", { class: "recap__name" }, a.name),
        text(`${plays(a.plays)}, ${fmt(a.minutes)} мин — ${pct(a.share)} всей вашей музыки.`, true),
        text(`${a.days} ${plural(a.days, ["день", "дня", "дней"])} с ${a.name}. Чаще всего — «${a.top_track.title}».`),
        guess >= 0 ? options : null,
      ];
    },

    top_artists: (s) => [
      title(s.title),
      h("div", { class: "recap__list" }, ...s.items.map((a) => artistRow(a, a.rank, fmt(a.plays)))),
    ],

    top_tracks: (s) => {
      const [first, ...rest] = s.items;
      return [
        title(s.title),
        h("button", { class: "recap__hero", type: "button", "aria-label": `Послушать: ${first.title}`, onClick: () => play(first) }, cover(first.cover, "recap__cover")),
        h("div", { class: "recap__name" }, first.title),
        h("div", { class: "recap__sub" }, first.artist),
        text(s.night_plays ? `${times(first.plays)}, из них ${fmt(s.night_plays)} — ночью.` : `${times(first.plays)} за год.`, true),
        rest.length ? h("div", { class: "recap__list" }, ...rest.map((t, i) => trackRow(t, i + 2, fmt(t.plays)))) : null,
      ];
    },

    top_album: (s) => {
      const [first, ...rest] = s.items;
      const albumRow = (a) => h("button", { class: "recap__row", type: "button", onClick: () => openPage("album", a.id) },
        cover(a.cover, "cover--sm"),
        h("span", { class: "recap__row-text" }, h("span", { class: "recap__row-title" }, a.title), h("span", { class: "recap__row-sub" }, a.artist)),
        h("span", { class: "recap__row-n" }, fmt(a.plays)));
      return [
        title(s.title),
        h("button", { class: "recap__hero", type: "button", onClick: () => openPage("album", first.id) }, cover(first.cover, "recap__cover")),
        h("div", { class: "recap__name" }, first.title),
        h("div", { class: "recap__sub" }, first.year ? `${first.artist} · ${first.year}` : first.artist),
        text(`${plays(first.plays)} за год.`, true),
        rest.length ? h("div", { class: "recap__list" }, ...rest.map(albumRow)) : null,
      ];
    },

    clock: (s) => {
      const max = Math.max(1, ...s.hours);
      return [
        title(s.title),
        text(s.text, true),
        h("div", { class: "recap__clock", role: "img", "aria-label": `Больше всего музыки около ${s.peak_hour}:00` },
          ...s.hours.map((n, hour) => h("span", { class: hour === s.peak_hour ? "is-peak" : "", style: `height: ${Math.max(2, (n / max) * 100)}%; --h: ${hour}` }))),
        h("div", { class: "recap__axis" }, ...["00", "06", "12", "18", "23"].map((x) => h("span", {}, x))),
        text(`Пик — в ${s.peak_hour}:00, любимый день — ${s.peak_day}.`),
      ];
    },

    wave: (s) => [
      title(s.title),
      s.guessed ? big(s.guessed, plural(s.guessed, ["трек", "трека", "треков"])) : null,
      s.guessed ? text("нашла «Моя волна», и они стали любимыми.", true) : null,
      s.guessed_tracks.length ? h("div", { class: "recap__list" }, ...s.guessed_tracks.map((t) => trackRow(t))) : null,
      text(`${pct(s.wave_share)} дослушанной музыки нашла волна.`, !s.guessed),
      text(`Вы пропускаете ${pct(s.skip_rate)} треков.`),
    ],

    discoveries: (s) => [
      title(s.title),
      big(s.new_artists, `${plural(s.new_artists, ["исполнитель", "исполнителя", "исполнителей"])} впервые`),
      h("div", { class: "recap__artists" }, ...s.examples.map((a) => h("button", { class: "recap__artist", type: "button", onClick: () => openPage("artist", a.id) },
        cover(a.cover, "cover--round"), h("span", {}, a.name)))),
      s.pioneer.length ? h("p", { class: "recap__eyebrow recap__eyebrow--gap" }, "Вы первыми на сервере включили") : null,
      s.pioneer.length ? h("div", { class: "recap__list" }, ...s.pioneer.map((a) => artistRow(a, null, `за вами — ещё ${a.followers}`))) : null,
      s.pioneer_count > s.pioneer.length ? text(`И ещё ${s.pioneer_count - s.pioneer.length} — их потом слушали другие.`) : null,
    ],

    era: (s) => [
      title(s.title),
      s.year ? big(s.year, "", { from: s.year - 40, plain: true }) : null,
      s.year ? text("Половина вашей музыки вышла раньше этого года, половина — позже.", true) : null,
      s.decades?.length ? h("div", { class: "recap__decades" }, ...s.decades.map((d) => h("div", { class: "recap__decade" },
        h("span", {}, d.label), h("span", { class: "recap__meter" }, h("span", { style: `width: ${pct(d.share)}` })), h("span", { class: "recap__row-n" }, pct(d.share))))) : null,
      s.genres?.length ? h("p", { class: "recap__eyebrow recap__eyebrow--gap" }, "Жанры") : null,
      s.genres?.length ? h("div", { class: "recap__chips" }, ...s.genres.map((g) => h("span", { class: "recap__chip" }, `${g.name} · ${pct(g.share)}`))) : null,
    ],

    summary: (s) => {
      const fact = (label, value) => value && h("div", { class: "recap__fact" }, h("span", {}, label), h("b", {}, value));
      const save = h("button", { class: "btn", type: "button" }, icon("playlist"), `Сохранить «${slides.playlist.name}»`);
      save.addEventListener("click", async () => {
        if (save.dataset.id) return openPage("playlist", save.dataset.id);
        save.disabled = true;
        try {
          const r = await post(`/api/recap/${year}/playlist`);
          toast(`${r.updated ? "Обновлён" : "Сохранён"} плейлист «${r.name}»: ${fmt(r.count)} ${plural(r.count, ["трек", "трека", "треков"])}`);
          save.dataset.id = r.id;
          save.replaceChildren(icon("playlist"), "Открыть плейлист");
        } catch (error) {
          toast(error.message);
        } finally {
          save.disabled = false;
        }
      });
      // картинку для «Поделиться» готовим сразу: iPhone открывает меню «Поделиться», только если
      // это происходит прямо в нажатии, без ожидания сети
      const card = fetch(rel(`/api/recap/${year}/card.png`)).then((r) => (r.ok ? r.blob() : null)).catch(() => null);
      const share = h("button", { class: "btn btn--primary", type: "button" }, icon("share"), "Поделиться");
      share.addEventListener("click", async () => {
        const blob = await card;
        if (!blob) return toast("Карточка не собралась, попробуйте позже");
        const file = new File([blob], `itogi-${year}.png`, { type: "image/png" });
        try {
          if (navigator.canShare?.({ files: [file] })) {
            await navigator.share({ files: [file], title: `Мои итоги ${year}` });
            return;
          }
        } catch (error) {
          if (error.name === "AbortError") return; // передумали
        }
        // поделиться файлом браузер не умеет: сохраним картинку
        const url = URL.createObjectURL(blob);
        const link = h("a", { href: url, download: file.name, hidden: true });
        document.body.append(link);
        link.click();
        link.remove();
        setTimeout(() => URL.revokeObjectURL(url), 10000);
        toast("Карточка итогов сохранена");
      });
      return [
        h("div", { class: "recap__card" },
          h("p", { class: "recap__eyebrow" }, "Итоги года"),
          h("h2", { class: "recap__title recap__title--card" }, s.title),
          h("div", { class: "recap__facts" },
            fact("Минут музыки", fmt(s.minutes)),
            fact("Исполнителей", fmt(s.artists)),
            fact("Исполнитель года", s.artist.name),
            fact("Трек года", `${s.track.title} — ${s.track.artist}`),
            fact("Жанр", s.genre),
            fact("Эпоха", s.era_year ? String(s.era_year) : ""),
            fact("По часам", s.persona))),
        h("div", { class: "recap__actions" },
          share,
          save,
          h("button", { class: "btn", type: "button", onClick: () => { guess = null; go(0); } }, icon("sync"), "Смотреть снова")),
        text(`В плейлисте — ${fmt(slides.playlist.size)} самых частых треков года.`),
      ];
    },
  };

  return { open, hide };
}
