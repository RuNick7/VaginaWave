// Профили: свой и других слушателей сервера. Поиск по слушателям и подробная статистика
// за неделю, месяц, год или всё время: топы со сдвигом мест, часы, календарь, эпохи, как слушает,
// открытия и значки. Свои настройки приватности — в шторке «Приватность».
import { get, put } from "../api.js";
import { ago, cover, h, icon, plural, toast } from "../dom.js";
import { chips, empty, filterField, loading, matches, pageHeader, sectionTitle, toggle } from "../components.js";

const PERIODS = [["week", "Неделя"], ["month", "Месяц"], ["year", "Год"], ["all", "Всё время"]];
const TOPS = [["artists", "Исполнители"], ["tracks", "Треки"], ["albums", "Альбомы"], ["genres", "Жанры"]];
const PERIOD_EMPTY = { week: "За неделю музыки не было.", month: "За месяц музыки не было.", year: "За год музыки не было.", all: "Музыки пока не было." };
const AVATARS = [["#5DCAA5", "#04342C"], ["#F0997B", "#4A1B0C"], ["#AFA9EC", "#26215C"], ["#ED93B1", "#4B1528"], ["#85B7EB", "#042C53"], ["#FAC775", "#412402"]];
const DAYS = ["пн", "вт", "ср", "чт", "пт", "сб", "вс"];
const ON_DAY = { среда: "среду", пятница: "пятницу", суббота: "субботу" }; // «в среду», а не «в среда»

// период и вкладка топа помнятся между профилями: сравнивать людей удобнее в одном разрезе
let period = "month";
let topKind = "artists";

const fmt = (n) => Math.round(n || 0).toLocaleString("ru-RU");
const pct = (x) => `${Math.round((x || 0) * 100)}%`;
const playsLabel = (n) => `${fmt(n)} ${plural(n, ["прослушивание", "прослушивания", "прослушиваний"])}`;

export function avatar(person, extra = "") {
  const name = (person.name || person.user || "Вы").trim();
  const seed = [...(person.user || name)].reduce((a, c) => a + c.codePointAt(0), 0);
  const [bg, fg] = AVATARS[seed % AVATARS.length];
  return h("span", { class: `avatar ${extra}`.trim(), style: `background:${bg};color:${fg}`, "aria-hidden": "true" }, (name[0] || "?").toUpperCase());
}

function personSub(p) {
  if (p.hidden) return "Профиль скрыт";
  if (p.now) return `Сейчас: ${p.now.title} — ${p.now.artist}`;
  if (p.last) return `Музыка ${ago(p.last)}`;
  return "Ещё не слушали";
}

export function renderProfile(root, ctx, who) {
  const { player, navigate, showSheet } = ctx;
  const user = who || "me";
  const own = user === "me";
  let alive = true;
  let people = [];
  let data = null;

  const peopleBox = h("div", { class: "people" });
  const search = filterField("", "Найти слушателя", (q) => renderPeople(q));
  const body = h("div", { class: "profile" }, loading());
  root.append(pageHeader(own ? "Профиль" : "Слушатель", { back: !own }), search, peopleBox, body);

  get("/api/profiles")
    .then((r) => {
      people = r.items;
      renderPeople("");
    })
    .catch(() => {});

  function open(p) {
    navigate(p.me ? "#/profile" : `#/profile/${encodeURIComponent(p.user)}`);
  }

  function renderPeople(q) {
    if (!q.trim()) {
      const others = people.filter((p) => !(own ? p.me : p.user.toLowerCase() === user.toLowerCase()));
      peopleBox.replaceChildren(...(others.length ? [h("div", { class: "people__row" }, ...others.map((p) =>
        h("button", { class: "person", type: "button", onClick: () => open(p), title: personSub(p) },
          h("span", { class: "person__ring" + (p.now ? " is-live" : "") }, avatar(p, "avatar--lg")),
          h("span", { class: "person__name" }, p.me ? "Вы" : p.name))))] : []));
      return;
    }
    const found = people.filter((p) => matches(q, p.name, p.user));
    peopleBox.replaceChildren(found.length
      ? h("div", { class: "people__list" }, ...found.map((p) => h("button", { class: "person-row", type: "button", onClick: () => open(p) },
        avatar(p),
        h("span", { class: "person-row__text" }, h("span", { class: "person-row__name" }, p.me ? `${p.name} · вы` : p.name), h("span", { class: "person-row__sub" }, personSub(p))),
        p.hidden ? icon("info", "person-row__icon") : icon("chevron", "person-row__icon"))))
      : empty("Никого не нашлось."));
  }

  async function load() {
    body.replaceChildren(loading());
    try {
      data = await get(`/api/profiles/${encodeURIComponent(user)}?period=${period}`);
    } catch (error) {
      if (alive) body.replaceChildren(empty(error.message));
      return;
    }
    if (alive) render();
  }

  function render() {
    const d = data;
    const head = h("section", { class: "profile-head" },
      avatar(d, "avatar--xl"),
      h("div", { class: "profile-head__text" },
        h("h2", { class: "profile-head__name" }, d.name),
        h("p", { class: "profile-head__sub" }, d.hidden ? "Профиль скрыт" : d.since ? `Слушает здесь с ${d.since}` : "Ещё не слушали")));
    if (d.hidden) {
      body.replaceChildren(head, empty("Слушатель скрыл свою статистику от других."));
      return;
    }
    const actions = h("div", { class: "profile-actions" });
    if (d.now) actions.append(h("button", { class: "tune-pill profile-now", type: "button", title: "Послушать этот трек",
      onClick: () => player.playList([d.now], 0, { type: "other", id: "profile", title: d.name }) },
      h("span", { class: "live-dot", "aria-hidden": "true" }), h("span", {}, `Сейчас: ${d.now.title} — ${d.now.artist}`)));
    if (d.me && d.recap_year) actions.append(h("button", { class: "btn", type: "button", onClick: () => ctx.openRecap(d.recap_year) }, icon("wave"), `Итоги ${d.recap_year}`));
    if (d.me) actions.append(h("button", { class: "btn", type: "button", onClick: openPrivacy }, icon("settings"), "Приватность"));

    const periodChips = chips(PERIODS, period, (key) => { period = key; load(); }, { segmented: true });
    const parts = [head, actions.children.length ? actions : null, periodChips];
    if (!d.plays) parts.push(empty(PERIOD_EMPTY[d.period]));
    else parts.push(metrics(d), tops(d), heat(d));
    parts.push(calendar(d));
    if (d.plays) parts.push(eras(d), behaviour(d), discoveries(d));
    parts.push(badges(d), shared(d));
    body.replaceChildren(...parts.filter(Boolean));
  }

  // --- блоки ---

  function metrics(d) {
    const cell = (value, label, sub) => h("div", { class: "metric" }, h("b", {}, value), h("span", {}, label), sub ? h("small", {}, sub) : null);
    return h("div", { class: "metrics" },
      cell(fmt(d.minutes), plural(d.minutes, ["минута", "минуты", "минут"])),
      cell(fmt(d.plays), plural(d.plays, ["прослушивание", "прослушивания", "прослушиваний"])),
      cell(fmt(d.artists), plural(d.artists, ["исполнитель", "исполнителя", "исполнителей"])),
      cell(fmt(d.streak), plural(d.streak, ["день подряд", "дня подряд", "дней подряд"]), `лучшая серия — ${fmt(d.best_streak)}`));
  }

  function change(c) {
    if (c === null || c === undefined || c === 0) return h("span", { class: "rank-change" });
    if (c === "new") return h("span", { class: "rank-change is-up" }, "new");
    return h("span", { class: `rank-change ${c > 0 ? "is-up" : "is-down"}`, title: c > 0 ? `Выше на ${c}` : `Ниже на ${-c}` }, `${c > 0 ? "▲" : "▼"}${Math.abs(c)}`);
  }

  function tops(d) {
    const list = h("div", { class: "top-list" });
    const renderList = () => {
      const items = d.top[topKind] || [];
      const max = Math.max(1, ...items.map((x) => x.plays));
      list.replaceChildren(...(items.length ? items.map((x) => {
        const [title, sub, art, onClick] = {
          artists: [x.name, "", cover(x.cover, "cover--sm cover--round"), () => x.id && navigate(`#/artist/${encodeURIComponent(x.id)}`)],
          tracks: [x.title, x.artist, cover(x.cover, "cover--sm"), () => player.playList([x], 0, { type: "other", id: "profile", title: d.name })],
          albums: [x.title, x.artist, cover(x.cover, "cover--sm"), () => navigate(`#/album/${encodeURIComponent(x.id)}`)],
          genres: [x.name, pct(x.share), null, null],
        }[topKind];
        return h(onClick ? "button" : "div", { class: "top-row", type: onClick ? "button" : undefined, onClick },
          h("span", { class: "top-row__rank" }, String(x.rank)), art,
          h("span", { class: "top-row__text" },
            h("span", { class: "top-row__title" }, title), sub ? h("span", { class: "top-row__sub" }, sub) : null,
            h("span", { class: "top-row__bar" }, h("span", { style: `width:${Math.round((x.plays / max) * 100)}%` }))),
          h("span", { class: "top-row__n" }, fmt(x.plays)), change(x.change));
      }) : [empty("Жанров в тегах нет.")]));
    };
    renderList();
    return h("section", {}, sectionTitle("Топ"), chips(TOPS, topKind, (key) => { topKind = key; renderList(); }), list);
  }

  function heat(d) {
    const max = Math.max(1, ...d.heat.flat());
    const grid = h("div", { class: "heat", role: "img", "aria-label": "Прослушивания по дням недели и часам" });
    d.heat.forEach((row, day) => {
      grid.append(h("span", { class: "heat__day" }, DAYS[day]));
      row.forEach((n) => grid.append(h("span", { class: "heat__cell", style: `opacity:${n ? (0.18 + 0.82 * n / max).toFixed(2) : 0.06}`, title: `${n}` })));
    });
    const peak = d.peak.hour !== null ? `Чаще всего — в ${ON_DAY[d.peak.day] || d.peak.day}, около ${d.peak.hour}:00.` : "";
    return h("section", {}, sectionTitle("Когда звучит музыка"),
      d.clock ? h("p", { class: "profile-note profile-note--strong" }, `${d.clock.label}: ${d.clock.text}`) : null,
      grid, h("div", { class: "heat__axis" }, ...["00", "06", "12", "18", "23"].map((x) => h("span", {}, x))),
      h("p", { class: "profile-note" }, peak));
  }

  function calendar(d) {
    const days = d.calendar.minutes;
    const max = Math.max(1, ...days);
    const grid = h("div", { class: "calendar", role: "img", "aria-label": "Минуты музыки по дням за год" });
    const start = new Date(`${d.calendar.start}T12:00:00`);
    days.forEach((m, i) => {
      const day = new Date(start.getTime() + i * 86400000);
      grid.append(h("span", { class: "calendar__cell", style: `opacity:${m ? (0.25 + 0.75 * m / max).toFixed(2) : 0.07}`,
        title: `${day.toLocaleDateString("ru-RU", { day: "numeric", month: "long" })}: ${fmt(m)} мин` }));
    });
    const notes = [];
    if (d.streak > 1) notes.push(`${d.streak} ${plural(d.streak, ["день", "дня", "дней"])} подряд с музыкой`);
    if (d.best_streak > 1) notes.push(`лучшая серия — ${d.best_streak}`);
    if (d.calendar.busiest) notes.push(`самый громкий день — ${d.calendar.busiest.label}, ${fmt(d.calendar.busiest.minutes)} мин`);
    const scroller = h("div", { class: "calendar__scroll" }, grid);
    requestAnimationFrame(() => { scroller.scrollLeft = scroller.scrollWidth; }); // свежие недели — справа, их и показываем
    return h("section", {}, sectionTitle("Календарь"), scroller,
      notes.length ? h("p", { class: "profile-note" }, notes.join(" · ").replace(/^./, (c) => c.toUpperCase())) : null);
  }

  function eras(d) {
    if (!d.eras) return null;
    return h("section", {}, sectionTitle(`Эпоха — ${d.eras.year}`),
      h("div", { class: "bars" }, ...d.eras.decades.map((x) => h("div", { class: "bars__row" },
        h("span", {}, x.label), h("span", { class: "bars__meter" }, h("span", { style: `width:${pct(x.share)}` })), h("span", { class: "bars__n" }, pct(x.share))))),
      h("p", { class: "profile-note" }, "Половина музыки за период вышла раньше этого года, половина — позже."));
  }

  function behaviour(d) {
    const b = d.behaviour;
    if (!b) return null;
    const shades = [1, 0.6, 0.38, 0.22, 0.12, 0.07];
    return h("section", {}, sectionTitle("Как слушает"),
      h("div", { class: "stack" }, ...b.sources.map((s, i) => h("span", { style: `width:${pct(s.share)};opacity:${shades[i] || 0.07}`, title: `${s.label}: ${pct(s.share)}` }))),
      h("p", { class: "profile-note" }, b.sources.map((s) => `${s.label} ${pct(s.share)}`).join(" · ")),
      h("p", { class: "profile-note profile-note--strong" }, [
        `Пропускает ${pct(b.skip_rate)} треков`,
        b.guessed ? `волна угадала ${fmt(b.guessed)} ${plural(b.guessed, ["трек", "трека", "треков"])}` : "",
      ].filter(Boolean).join(", ") + "."));
  }

  function artistBubble(a, note) {
    return h("button", { class: "bubble-artist", type: "button", onClick: () => a.id && navigate(`#/artist/${encodeURIComponent(a.id)}`) },
      cover(a.cover, "cover--round"), h("span", { class: "bubble-artist__name" }, a.name), note ? h("span", { class: "bubble-artist__note" }, note) : null);
  }

  function discoveries(d) {
    const x = d.discoveries;
    const blocks = [];
    if (x.new_artists) blocks.push(h("p", { class: "profile-note profile-note--strong" }, `${fmt(x.new_artists)} ${plural(x.new_artists, ["новый исполнитель", "новых исполнителя", "новых исполнителей"])} за период`),
      h("div", { class: "bubbles-row" }, ...x.new.map((a) => artistBubble(a))));
    if (x.comebacks.length) blocks.push(h("p", { class: "profile-note" }, `Возвращение после перерыва: ${x.comebacks.map((a) => a.name).join(", ")}.`));
    if (x.pioneer.length) blocks.push(h("p", { class: "profile-note profile-note--strong" }, `Первые на сервере прослушивания — ${fmt(x.pioneer_count)} ${plural(x.pioneer_count, ["исполнитель", "исполнителя", "исполнителей"])}`),
      h("div", { class: "bubbles-row" }, ...x.pioneer.map((a) => artistBubble(a, `потом ещё ${a.followers}`))));
    return blocks.length ? h("section", {}, sectionTitle("Открытия"), ...blocks) : null;
  }

  function badges(d) {
    if (!d.badges.length) return null;
    return h("section", {}, sectionTitle("Значки"), h("div", { class: "badges" }, ...d.badges.map((b) =>
      h("span", { class: "badge", title: b.text }, h("b", {}, b.title), h("small", {}, b.text)))));
  }

  function shared(d) {
    if (d.me || !d.shared.length) return null;
    return h("section", {}, sectionTitle("Общее с вами"), h("div", { class: "bubbles-row" }, ...d.shared.map((a) => artistBubble(a))));
  }

  // --- приватность ---

  function openPrivacy() {
    let privacy = { ...data.privacy };
    const hiddenList = h("div", { class: "people__list" });
    const results = h("div", { class: "people__list" });
    const save = async (patch) => {
      try {
        privacy = await put("/api/profile/privacy", patch);
        data.privacy = privacy;
        renderHidden();
        toast("Сохранено");
      } catch (error) {
        toast(error.message);
      }
    };
    const renderHidden = () => {
      hiddenList.replaceChildren(...(privacy.hidden_artists.length ? privacy.hidden_artists.map((a) => h("div", { class: "person-row" },
        h("span", { class: "person-row__text" }, h("span", { class: "person-row__name" }, a.name)),
        h("button", { class: "btn", type: "button", onClick: () => save({ hidden_artists: privacy.hidden_artists.filter((x) => x.id !== a.id) }) }, "Вернуть")))
        : [h("p", { class: "hint" }, "Никого не скрыто.")]));
    };
    let timer = null;
    const finder = filterField("", "Скрыть исполнителя", (q) => {
      clearTimeout(timer);
      if (!q.trim()) return results.replaceChildren();
      timer = setTimeout(async () => {
        const r = await get(`/api/search?q=${encodeURIComponent(q.trim())}`).catch(() => ({ artists: [] }));
        results.replaceChildren(...r.artists.slice(0, 6).map((a) => h("button", { class: "person-row", type: "button", onClick: () => {
          results.replaceChildren();
          finder.querySelector("input").value = "";
          save({ hidden_artists: [...privacy.hidden_artists, { id: a.id, name: a.title }] });
        } }, cover(a.cover, "cover--sm cover--round"), h("span", { class: "person-row__text" }, h("span", { class: "person-row__name" }, a.title)), icon("close", "person-row__icon"))));
      }, 250);
    });
    renderHidden();
    showSheet(h("h2", { id: "sheet-title" }, "Приватность"), h("div", { class: "privacy" },
      toggle("Показывать профиль другим слушателям", privacy.visible, (v) => save({ visible: v })),
      toggle("Показывать, что сейчас играет", privacy.now_playing, (v) => save({ now_playing: v })),
      h("p", { class: "hint" }, "Скрытых исполнителей другие не увидят ни в топах, ни в «сейчас играет». Вам они видны как обычно."),
      finder, results, hiddenList));
  }

  load();
  return () => { alive = false; };
}
