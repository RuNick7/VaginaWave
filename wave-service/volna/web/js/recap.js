// Итоги года: карточки, которые листаются как истории. Сервис присылает список карточек
// (type и данные, даты уже подписаны), здесь — как их показать. Незнакомые карточки пропускаем:
// сервис может быть новее страницы.
import { get, post } from "./api.js";
import { cover, h, icon, plural, toast } from "./dom.js";
import { empty, loading } from "./components.js";

const fmt = (n) => Math.round(n).toLocaleString("ru-RU");
const pct = (x) => `${Math.round(x * 100)}%`;
const times = (n) => `${fmt(n)} ${plural(n, ["раз", "раза", "раз"])}`;
const plays = (n) => `${fmt(n)} ${plural(n, ["прослушивание", "прослушивания", "прослушиваний"])}`;

export function setupRecap(box, { player, navigate }) {
  let year = 0;
  let slides = [];
  let at = 0;
  let guess = null; // ответ в «угадайте исполнителя»: индекс или -1, если пропустили

  const bars = h("div", { class: "recap__bars" });
  const closeButton = h("button", { class: "icon-btn", type: "button", "aria-label": "Закрыть итоги", onClick: hide }, icon("close"));
  const top = h("div", { class: "recap__top" }, bars, closeButton);
  const stage = h("div", { class: "recap__stage", onClick: onStageClick });
  const prevButton = h("button", { class: "btn btn--icon", type: "button", "aria-label": "Предыдущая карточка", onClick: () => go(at - 1) }, icon("back"));
  const nextButton = h("button", { class: "btn btn--icon btn--primary", type: "button", "aria-label": "Следующая карточка", onClick: () => go(at + 1) }, icon("chevron"));
  const nav = h("div", { class: "recap__nav" }, prevButton, nextButton);

  function onKey(event) {
    if (box.hidden) return;
    const actions = { Escape: hide, ArrowRight: () => go(at + 1), ArrowLeft: () => go(at - 1), Space: () => go(at + 1) };
    const action = actions[event.code] || actions[event.key];
    if (!action || event.target.closest?.("input, textarea")) return;
    if (event.code === "Space" && event.target.closest?.("button, a")) return;
    event.preventDefault();
    event.stopPropagation(); // стрелки не листают треки в плеере под итогами
    action();
  }

  function onStageClick(event) {
    if (event.target.closest("button, a")) return;
    const rect = stage.getBoundingClientRect();
    go(event.clientX - rect.left < rect.width / 3 ? at - 1 : at + 1);
  }

  function hide() {
    box.hidden = true;
    box.replaceChildren();
    document.body.classList.remove("recap-open");
    document.removeEventListener("keydown", onKey, true);
  }

  function message(title, text) {
    box.replaceChildren(top, h("div", { class: "recap__empty" }, h("div", {}, h("h2", { class: "recap__title" }, title), text && h("p", { class: "recap__text" }, text))));
  }

  async function open(y) {
    year = y;
    box.hidden = false;
    document.body.classList.add("recap-open");
    document.addEventListener("keydown", onKey, true);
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
    bars.replaceChildren(...slides.map(() => h("span", { class: "recap__bar" })));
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

  function show() {
    [...bars.children].forEach((bar, i) => bar.classList.toggle("is-done", i <= at));
    const s = slides[at];
    stage.replaceChildren(h("div", { class: "recap__slide", dataset: { type: s.type } }, ...RENDER[s.type](s)));
    stage.scrollTop = 0;
    prevButton.disabled = at === 0;
    nextButton.hidden = at === slides.length - 1;
  }

  // --- общие кусочки ---

  const title = (text) => h("h2", { class: "recap__title" }, text);
  const text = (value, strong = false) => h("p", { class: `recap__text${strong ? " recap__text--strong" : ""}` }, value);
  const big = (number, unit) => h("div", { class: "recap__big" }, h("span", { class: "recap__num" }, number), unit && h("span", { class: "recap__unit" }, unit));
  const play = (track) => player.playList([track], 0, { type: "other", id: "recap", title: `Итоги ${year}` });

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
        big(fmt(s.minutes), `${plural(s.minutes, ["минута", "минуты", "минут"])} музыки`),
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
          ...s.hours.map((n, hour) => h("span", { class: hour === s.peak_hour ? "is-peak" : "", style: `height: ${Math.max(2, (n / max) * 100)}%` }))),
        h("div", { class: "recap__axis" }, ...["00", "06", "12", "18", "23"].map((x) => h("span", {}, x))),
        text(`Пик — в ${s.peak_hour}:00, любимый день — ${s.peak_day}.`),
      ];
    },

    wave: (s) => [
      title(s.title),
      s.guessed ? big(fmt(s.guessed), plural(s.guessed, ["трек", "трека", "треков"])) : null,
      s.guessed ? text("нашла «Моя волна», и они стали любимыми.", true) : null,
      s.guessed_tracks.length ? h("div", { class: "recap__list" }, ...s.guessed_tracks.map((t) => trackRow(t))) : null,
      text(`${pct(s.wave_share)} дослушанной музыки нашла волна.`, !s.guessed),
      text(`Вы пропускаете ${pct(s.skip_rate)} треков.`),
    ],

    discoveries: (s) => [
      title(s.title),
      big(fmt(s.new_artists), `${plural(s.new_artists, ["исполнитель", "исполнителя", "исполнителей"])} впервые`),
      h("div", { class: "recap__artists" }, ...s.examples.map((a) => h("button", { class: "recap__artist", type: "button", onClick: () => openPage("artist", a.id) },
        cover(a.cover, "cover--round"), h("span", {}, a.name)))),
      s.pioneer.length ? h("p", { class: "recap__eyebrow recap__eyebrow--gap" }, "Вы первыми на сервере включили") : null,
      s.pioneer.length ? h("div", { class: "recap__list" }, ...s.pioneer.map((a) => artistRow(a, null, `за вами — ещё ${a.followers}`))) : null,
      s.pioneer_count > s.pioneer.length ? text(`И ещё ${s.pioneer_count - s.pioneer.length} — их потом слушали другие.`) : null,
    ],

    era: (s) => [
      title(s.title),
      s.year ? big(String(s.year), "") : null,
      s.year ? text("Половина вашей музыки вышла раньше этого года, половина — позже.", true) : null,
      s.decades?.length ? h("div", { class: "recap__decades" }, ...s.decades.map((d) => h("div", { class: "recap__decade" },
        h("span", {}, d.label), h("span", { class: "recap__meter" }, h("span", { style: `width: ${pct(d.share)}` })), h("span", { class: "recap__row-n" }, pct(d.share))))) : null,
      s.genres?.length ? h("p", { class: "recap__eyebrow recap__eyebrow--gap" }, "Жанры") : null,
      s.genres?.length ? h("div", { class: "recap__chips" }, ...s.genres.map((g) => h("span", { class: "recap__chip" }, `${g.name} · ${pct(g.share)}`))) : null,
    ],

    summary: (s) => {
      const fact = (label, value) => value && h("div", { class: "recap__fact" }, h("span", {}, label), h("b", {}, value));
      const save = h("button", { class: "btn btn--primary", type: "button" }, icon("playlist"), `Сохранить «${slides.playlist.name}»`);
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
          save,
          h("button", { class: "btn", type: "button", onClick: () => { guess = null; go(0); } }, icon("sync"), "Смотреть снова")),
        text(`В плейлисте — ${fmt(slides.playlist.size)} самых частых треков года.`),
      ];
    },
  };

  return { open, hide };
}
