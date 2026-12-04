// Музыка итогов года: под каждой карточкой свой трек из ваших прослушиваний — с середины, а не
// с тихого вступления, и с плавным переходом между карточками. Два <audio> по очереди: уходящий
// затихает, новый нарастает. Громкость — через Web Audio: на iPhone у <audio> её не поменять.
// Анализатор отдаёт громкость линиям на фоне и обложке, которая «дышит» в такт.
import { rel } from "./api.js";

const FADE = 1.2; // секунд на переход между треками
const QUALITY = "192"; // итогам хватит, зато стартует быстрее

export class RecapMusic {
  constructor() {
    this.decks = [new Audio(), new Audio()];
    for (const a of this.decks) a.preload = "auto";
    this.active = 0;
    this.trackId = "";
    this.track = null;
    this.muted = false;
    this.paused = false;
    this.ctx = null;
    this.onState = () => {}; // играет ли и не мешает ли браузер — для кнопки звука
  }

  /** Вызывать из обработчика нажатия: браузер включает звук только после жеста. */
  setup() {
    if (this.ctx) {
      this.ctx.resume?.();
      return;
    }
    try {
      const ctx = new (window.AudioContext || window.webkitAudioContext)();
      this.master = ctx.createGain();
      this.analyser = ctx.createAnalyser();
      this.analyser.fftSize = 1024;
      this.samples = new Uint8Array(this.analyser.fftSize);
      this.master.connect(this.analyser);
      this.analyser.connect(ctx.destination);
      this.gains = this.decks.map((a) => {
        const gain = ctx.createGain();
        gain.gain.value = 0;
        ctx.createMediaElementSource(a).connect(gain);
        gain.connect(this.master);
        return gain;
      });
      this.ctx = ctx;
      this.master.gain.value = this.muted ? 0 : 1;
    } catch {
      this.ctx = null; // без Web Audio — громкость самих <audio>, без анализатора
    }
  }

  /** Браузер не дал включить звук (открыли по ссылке, без нажатия). */
  get blocked() {
    return Boolean(this.ctx && this.ctx.state !== "running" && !this.paused && this.trackId);
  }

  play(track) {
    if (!track?.stream) return;
    if (track.id === this.trackId) {
      if (!this.paused) this.start(this.active);
      return;
    }
    const old = this.active;
    const next = 1 - old;
    const a = this.decks[next];
    this.fade(old, 0);
    this.trackId = track.id;
    this.track = track;
    this.active = next;
    a.src = `${rel(track.stream)}?quality=${QUALITY}`;
    a.addEventListener("loadedmetadata", () => {
      const d = a.duration || track.duration || 0;
      // с середины: у большинства песен к трети уже звучит припев, но не позже, чем за 40 с до конца
      if (d > 60) a.currentTime = Math.min(d * 0.33, d - 40);
    }, { once: true });
    if (!this.paused) this.start(next);
    this.onState();
  }

  start(i) {
    const a = this.decks[i];
    clearTimeout(a.stopTimer); // эта дорожка недавно затихала: её отложенная пауза больше не нужна
    this.ctx?.resume?.();
    const playing = a.play();
    const done = () => {
      this.fade(i, 1);
      this.onState();
    };
    if (playing?.then) playing.then(done).catch(() => this.onState());
    else done();
  }

  fade(i, to) {
    const a = this.decks[i];
    clearTimeout(a.stopTimer);
    if (this.gains) {
      const gain = this.gains[i].gain;
      const now = this.ctx.currentTime;
      gain.cancelScheduledValues(now);
      gain.setValueAtTime(gain.value, now);
      gain.linearRampToValueAtTime(to, now + FADE);
    } else {
      a.volume = to;
    }
    if (to === 0) a.stopTimer = setTimeout(() => a.pause(), FADE * 1000 + 80);
  }

  pause() {
    this.paused = true;
    for (const a of this.decks) a.pause();
    this.onState();
  }

  resume() {
    this.paused = false;
    if (this.trackId) this.start(this.active);
    this.onState();
  }

  /** Тишина: затихаем и забываем трек — следующий play() начнёт заново. */
  stop() {
    this.fade(0, 0);
    this.fade(1, 0);
    this.trackId = "";
    this.track = null;
    this.onState();
  }

  setMuted(muted) {
    this.muted = muted;
    if (this.master) {
      const now = this.ctx.currentTime;
      this.master.gain.cancelScheduledValues(now);
      this.master.gain.setValueAtTime(this.master.gain.value, now);
      this.master.gain.linearRampToValueAtTime(muted ? 0 : 1, now + 0.3);
    } else {
      for (const a of this.decks) a.muted = muted;
    }
    this.onState();
  }

  get playing() {
    return !this.paused && Boolean(this.trackId) && !this.decks[this.active].paused;
  }

  /** Громкость сейчас, 0…1: для линий на фоне и «дыхания» обложки. */
  loudness() {
    if (!this.analyser || !this.playing || this.muted) return 0;
    this.analyser.getByteTimeDomainData(this.samples);
    let sum = 0;
    for (let i = 0; i < this.samples.length; i++) {
      const v = (this.samples[i] - 128) / 128;
      sum += v * v;
    }
    return Math.min(1, Math.sqrt(sum / this.samples.length) * 3.2);
  }
}
