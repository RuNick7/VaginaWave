package app.volna.ui

import androidx.activity.compose.BackHandler
import android.content.Intent
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.EaseOutCubic
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.StartOffset
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.volna.player.AudioLevel
import app.volna.player.RecapMusic
import kotlinx.coroutines.delay
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.volna.data.Track
import app.volna.player.PlayContext
import app.volna.player.VolnaPlayer
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.roundToInt

/** Итоги года открываются поверх всего, как первый вход: с баннера на главной. */
object Recap {
    var year by mutableStateOf<Int?>(null)
}

private val KNOWN = setOf(
    "intro", "minutes", "artist_quiz", "top_artists", "top_tracks", "top_album", "clock", "wave", "discoveries", "era", "summary",
)
private val number = NumberFormat.getIntegerInstance(Locale.forLanguageTag("ru-RU"))

private fun fmt(n: Number): String = number.format(n.toDouble().roundToInt())
private fun pct(x: Double): String = "${(x * 100).roundToInt()}%"
private fun plays(n: Int) = "${fmt(n)} ${plural(n, "прослушивание", "прослушивания", "прослушиваний")}"
private fun times(n: Int) = "${fmt(n)} ${plural(n, "раз", "раза", "раз")}"
private fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).map { getJSONObject(it) }

/** Сколько карточка стоит сама, прежде чем перелистнуться (мс); вопрос ждёт ответа, сводка — вас. */
private val DURATION = mapOf("top_artists" to 11000, "top_tracks" to 11000, "discoveries" to 11000, "era" to 10000)
private const val DEFAULT_DURATION = 9000
private const val HOLD_MS = 220L // дольше — «подержать, чтобы остановить», а не касание

/** Громкость музыки итогов сейчас, 0…1: обложка «дышит» в такт. */
private val LocalBeat = staticCompositionLocalOf<() -> Float> { { 0f } }

/** Порядок появления элементов карточки: каждый следующий выезжает чуть позже предыдущего. */
private class Stagger {
    private var n = 0
    fun next() = n++
}
private val LocalStagger = staticCompositionLocalOf { Stagger() }

/**
 * Итоги года: карточки, которые листаются как истории — сами, под музыку из ваших прослушиваний.
 * Сервис присылает список карточек (type и данные, даты уже подписаны, у каждой — свой трек),
 * здесь — как их показать; незнакомые карточки пропускаем. Касание слева — назад, справа — дальше,
 * подержать — пауза.
 */
@Composable
fun RecapScreen(year: Int, nav: Navigator, onClose: () -> Unit) {
    val context = LocalContext.current
    var data by remember(year) { mutableStateOf<JSONObject?>(null) }
    var error by remember(year) { mutableStateOf<String?>(null) }
    var at by remember(year) { mutableIntStateOf(0) }
    var guess by remember(year) { mutableStateOf<Int?>(null) } // ответ в «угадайте исполнителя»; -1 — пропустили
    var userPaused by remember { mutableStateOf(false) }
    var holding by remember { mutableStateOf(false) }
    var background by remember { mutableStateOf(false) } // приложение свернули
    var musicOff by remember { mutableStateOf(false) } // ушли слушать трек целиком в основной плеер
    var muted by remember { mutableStateOf(false) }
    val music = remember { RecapMusic(context) }
    val musicTrack by music.track.collectAsState()
    val musicPlaying by music.playing.collectAsState()
    val beat = remember { mutableFloatStateOf(0f) }
    val paused = userPaused || holding || background

    // основной плеер ждёт, пока идут итоги; закрыли — продолжает, если играл
    DisposableEffect(Unit) {
        val wasPlaying = VolnaPlayer.state.value.playing
        if (wasPlaying) VolnaPlayer.toggle()
        onDispose {
            music.release()
            if (wasPlaying && !musicOff && !VolnaPlayer.state.value.playing) VolnaPlayer.toggle()
        }
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) background = true
            if (event == Lifecycle.Event.ON_START) background = false
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(year) {
        try {
            data = VolnaPlayer.api.recap(year)
        } catch (e: IOException) {
            error = e.message?.takeIf { it.isNotBlank() } ?: "Сервис VaginaWave недоступен"
        } catch (e: JSONException) {
            error = "Сервис ответил неожиданно: обновите сервис VaginaWave на сервере"
        }
    }
    val slides = remember(data) { data?.optJSONArray("slides").objects().filter { it.optString("type") in KNOWN } }
    val slide = slides.getOrNull(at)
    val waits = slide == null || slide.optString("type") == "summary" || (slide.optString("type") == "artist_quiz" && guess == null)

    fun go(i: Int) {
        if (i > at && slides.getOrNull(at)?.optString("type") == "artist_quiz" && guess == null) {
            guess = -1 // пропустили вопрос: сначала покажем ответ
            return
        }
        if (i in slides.indices) at = i
    }

    // музыка карточки; под вопросом про исполнителя — прежняя: его трек выдал бы ответ
    LaunchedEffect(at, guess, musicOff, slides) {
        val s = slide ?: return@LaunchedEffect
        if (musicOff) return@LaunchedEffect
        val next = slides.getOrNull(at + 1)?.optJSONObject("music")
        if (s.optString("type") == "artist_quiz" && guess == null) {
            music.preload(s.optJSONObject("music")) // ответ зазвучит сразу
            return@LaunchedEffect
        }
        s.optJSONObject("music")?.let { music.play(it) }
        music.preload(next) // трек следующей карточки — заранее
    }
    LaunchedEffect(paused, musicOff) { if (paused || musicOff) music.pause() else music.resume() }
    LaunchedEffect(muted) { music.setMuted(muted) }
    LaunchedEffect(musicPlaying) {
        while (musicPlaying) { // обложка «дышит» громкостью музыки
            withFrameNanos { }
            beat.floatValue += ((if (muted) 0f else AudioLevel.current()) - beat.floatValue) * 0.25f
        }
        beat.floatValue = 0f
    }

    // полоска текущей карточки заполняется за её время; заполнилась — дальше
    val progress = remember(at, slides) { Animatable(0f) }
    LaunchedEffect(at, guess, paused, waits, slides) {
        if (waits || paused) return@LaunchedEffect
        val total = DURATION[slide?.optString("type")] ?: DEFAULT_DURATION
        progress.animateTo(1f, tween(((1f - progress.value) * total).roundToInt(), easing = LinearEasing))
        go(at + 1)
    }

    val actions = RecapActions(
        year = year,
        play = { t ->
            musicOff = true // целиком — в основном плеере; итоги молчат, пока снова не включите звук
            music.stop()
            VolnaPlayer.playList(listOf(Track.from(t)), 0, PlayContext("other", "recap", "Итоги $year"))
        },
        open = { type, id ->
            if (id.isNotEmpty()) {
                onClose()
                nav.go(Screen.Entity(type, id))
            }
        },
        again = {
            guess = null
            at = 0
        },
    )

    BackHandler { onClose() }
    Box(Modifier.fillMaxSize().background(Palette.Bg)) {
        // под итогами — живые линии: идут волнами в такт музыке
        Topo(Modifier.fillMaxSize(), mode = UiPrefs.background, dim = false, playing = musicPlaying && !muted)
        Box(Modifier.fillMaxSize().background(Color(0x80000000)))
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 4.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    slides.indices.forEach { i ->
                        Box(Modifier.weight(1f).height(3.dp).clip(RoundedCornerShape(2.dp)).background(Palette.Faint)) {
                            val fill = when {
                                i < at -> 1f
                                i == at -> progress.value
                                else -> 0f
                            }
                            Box(Modifier.fillMaxHeight().fillMaxWidth(fill).background(Palette.Fg))
                        }
                    }
                }
                IconButtonV(if (userPaused) VIcons.Play else VIcons.Pause, if (userPaused) "Продолжить" else "Пауза") { userPaused = !userPaused }
                IconButtonV(if (muted || musicOff) VIcons.Muted else VIcons.Playback, if (muted || musicOff) "Включить звук" else "Выключить звук") {
                    if (musicOff) {
                        musicOff = false
                        muted = false
                        if (VolnaPlayer.state.value.playing) VolnaPlayer.toggle()
                    } else {
                        muted = !muted
                    }
                }
                IconButtonV(VIcons.Close, "Закрыть итоги", onClick = onClose)
            }
            val current = data
            when {
                error != null -> Centered { Empty(error.orEmpty()) }
                current == null -> Centered { Loading() }
                !current.optBoolean("enough") || slide == null -> Centered {
                    Column(Modifier.padding(24.dp)) {
                        Title("Итоги $year")
                        Body("Для итогов нужно ${plays(current.optInt("need"))}, пока — ${fmt(current.optInt("plays"))}. Слушайте дальше, карточки соберутся сами.")
                    }
                }
                else -> {
                    Box(
                        Modifier.weight(1f).fillMaxWidth().pointerInput(at, slides.size, guess) {
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = true)
                                var held = true
                                // null без тайм-аута — касание забрала кнопка на карточке или прокрутка
                                val up = withTimeoutOrNull(HOLD_MS) { waitForUpOrCancellation().also { held = false } }
                                when {
                                    held -> { // держат: пауза, пока не отпустят
                                        holding = true
                                        waitForUpOrCancellation()
                                        holding = false
                                    }
                                    up == null -> Unit
                                    down.position.x < size.width / 3f -> go(at - 1)
                                    else -> go(at + 1)
                                }
                            }
                        },
                    ) {
                        AnimatedContent(
                            targetState = at,
                            transitionSpec = {
                                val forward = targetState > initialState
                                (fadeIn(tween(450)) + slideInHorizontally(tween(450)) { if (forward) it / 6 else -it / 6 }) togetherWith
                                    (fadeOut(tween(250)) + slideOutHorizontally(tween(250)) { if (forward) -it / 10 else it / 10 })
                            },
                            label = "recap-slide",
                        ) { index ->
                            val s = slides[index.coerceIn(slides.indices)]
                            CompositionLocalProvider(LocalStagger provides remember(index, guess) { Stagger() }, LocalBeat provides { beat.floatValue }) {
                                key(index, guess) {
                                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 20.dp)) {
                                        Slide(s, current, guess, { guess = it }, actions)
                                    }
                                }
                            }
                        }
                    }
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Round(VIcons.Back, "Предыдущая карточка", primary = false, enabled = at > 0) { go(at - 1) }
                        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                            val t = musicTrack
                            if (t != null && !musicOff) NowPlaying(t, musicPlaying && !muted && !paused) { actions.play(t) }
                        }
                        if (at < slides.lastIndex) Round(VIcons.Chevron, "Следующая карточка", primary = true) { go(at + 1) }
                        else Spacer(Modifier.size(44.dp))
                    }
                }
            }
        }
    }
}

/** Что играет под итогами: эквалайзер и название; нажать — послушать целиком. */
@Composable
private fun NowPlaying(t: JSONObject, playing: Boolean, onClick: () -> Unit) {
    val wave = rememberInfiniteTransition(label = "eq")
    Row(Modifier.clip(RoundedCornerShape(50)).clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.height(12.dp), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            listOf(0, 300, 600).forEach { offset ->
                val h by wave.animateFloat(0.25f, 1f, infiniteRepeatable(tween(450, easing = FastOutSlowInEasing), RepeatMode.Reverse, StartOffset(offset)), label = "eq-bar")
                Box(Modifier.width(3.dp).fillMaxHeight(if (playing) h else 0.3f).clip(RoundedCornerShape(1.dp)).background(Palette.Muted))
            }
        }
        Text("${t.str("title")} — ${t.str("artist")}", style = MaterialTheme.typography.bodySmall, color = Palette.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

private class RecapActions(
    val year: Int,
    val play: (JSONObject) -> Unit,
    val open: (type: String, id: String) -> Unit,
    val again: () -> Unit,
)

@Composable
private fun androidx.compose.foundation.layout.ColumnScope.Centered(content: @Composable () -> Unit) {
    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) { content() }
}

@Composable
private fun Round(icon: androidx.compose.ui.graphics.vector.ImageVector, description: String, primary: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
    val shape = RoundedCornerShape(50)
    Box(
        Modifier.size(44.dp).clip(shape)
            .background(if (primary) Palette.Fg else Palette.Veil)
            .border(1.dp, if (primary) Palette.Fg else Palette.Faint, shape)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        VIcon(icon, description, 20.dp, if (primary) Palette.Bg else if (enabled) Palette.Fg else Palette.Faint)
    }
}

// --- общие кусочки: каждый выезжает снизу чуть позже предыдущего ---

@Composable
private fun Reveal(content: @Composable () -> Unit) {
    val stagger = LocalStagger.current
    val index = remember { stagger.next() }
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(index * 110L)
        shown = true
    }
    val p by animateFloatAsState(if (shown) 1f else 0f, tween(650, easing = FastOutSlowInEasing), label = "reveal")
    Box(Modifier.graphicsLayer {
        alpha = p
        translationY = (1f - p) * 26.dp.toPx()
    }) { content() }
}

/** Растёт от нуля до 1 с задержкой: полоски часов, десятилетий. */
@Composable
private fun grow(delayMs: Int, durationMs: Int = 800): Float {
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { shown = true }
    val g by animateFloatAsState(if (shown) 1f else 0f, tween(durationMs, delayMillis = delayMs, easing = FastOutSlowInEasing), label = "grow")
    return g
}

@Composable
private fun Eyebrow(text: String, top: Int = 0) = Reveal {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = Palette.Muted, modifier = Modifier.padding(top = top.dp, bottom = 8.dp))
}

@Composable
private fun Title(text: String) = Reveal {
    Text(text, fontSize = 32.sp, lineHeight = 36.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp, modifier = Modifier.padding(bottom = 16.dp))
}

@Composable
private fun Body(text: String, strong: Boolean = false) = Reveal {
    Text(
        text,
        fontSize = if (strong) 18.sp else 16.sp,
        lineHeight = if (strong) 25.sp else 23.sp,
        color = if (strong) Palette.Fg else Palette.Muted,
        modifier = Modifier.padding(top = 10.dp),
    )
}

/** Большое число набегает счётчиком от from; plain — без пробелов в тысячах (год). */
@Composable
private fun Big(value: Int, unit: String, from: Int = 0, plain: Boolean = false) = Reveal {
    val count = remember { Animatable(from.toFloat()) }
    LaunchedEffect(value) {
        delay(250)
        count.animateTo(value.toFloat(), tween(1400, easing = EaseOutCubic))
    }
    val shown = count.value.roundToInt()
    Column {
        Text(if (plain) "$shown" else fmt(shown), fontSize = 84.sp, lineHeight = 84.sp, fontWeight = FontWeight.Black, letterSpacing = (-3).sp)
        if (unit.isNotEmpty()) Text(unit, fontSize = 19.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 6.dp))
    }
}

/** Большая обложка: выскакивает с поворотом и потом «дышит» громкостью музыки. */
@Composable
private fun Hero(url: String, round: Boolean = false, onClick: () -> Unit) {
    val beat = LocalBeat.current
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(150)
        shown = true
    }
    val p by animateFloatAsState(if (shown) 1f else 0f, spring(dampingRatio = 0.55f, stiffness = 180f), label = "hero")
    Cover(
        url,
        Modifier.widthIn(max = 300.dp).fillMaxWidth(0.72f).padding(bottom = 16.dp)
            .graphicsLayer {
                val scale = (0.78f + 0.22f * p) * (1f + beat() * 0.06f)
                scaleX = scale
                scaleY = scale
                rotationZ = (1f - p) * -5f
                alpha = p.coerceIn(0f, 1f)
            }
            .clickable(onClick = onClick),
        round = round,
    )
}

@Composable
private fun Name(title: String, sub: String = "") = Reveal {
    Column {
        Text(title, fontSize = 24.sp, fontWeight = FontWeight.Bold)
        if (sub.isNotEmpty()) Text(sub, style = MaterialTheme.typography.bodyLarge, color = Palette.Muted)
    }
}

@Composable
private fun Line(cover: String, title: String, sub: String = "", rank: Int? = null, extra: String = "", round: Boolean = false, onClick: () -> Unit) = Reveal {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable(onClick = onClick).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (rank != null) Text("$rank", color = Palette.Muted, modifier = Modifier.width(18.dp))
        Cover(cover, Modifier.size(44.dp), round = round, corner = 6.dp)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (sub.isNotEmpty()) Text(sub, style = MaterialTheme.typography.bodySmall, color = Palette.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (extra.isNotEmpty()) Text(extra, style = MaterialTheme.typography.bodyMedium, color = Palette.Muted)
    }
}

// --- карточки ---

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Slide(s: JSONObject, recap: JSONObject, guess: Int?, onGuess: (Int) -> Unit, a: RecapActions) {
    val year = a.year
    when (s.optString("type")) {
        "intro" -> {
            val t = s.getJSONObject("track")
            Eyebrow("Итоги $year")
            Title(s.str("title"))
            Hero(t.str("cover")) { a.play(t) }
            Name(t.str("title"), t.str("artist"))
            Body(s.str("text"))
        }

        "minutes" -> {
            val minutes = s.optInt("minutes")
            val hours = (minutes / 60.0).roundToInt()
            val days = (minutes / 1440.0).roundToInt()
            Eyebrow("$year год в музыке")
            Big(minutes, "${plural(minutes, "минута", "минуты", "минут")} музыки")
            if (days >= 2) Body("Это ${fmt(days)} ${plural(days, "сутки", "суток", "суток")} без пауз.", strong = true)
            else if (hours >= 2) Body("Это ${fmt(hours)} ${plural(hours, "час", "часа", "часов")} без пауз.", strong = true)
            val tracks = s.optInt("tracks")
            val artists = s.optInt("artists")
            Body("${plays(s.optInt("plays"))}, ${fmt(tracks)} ${plural(tracks, "трек", "трека", "треков")} и ${fmt(artists)} ${plural(artists, "исполнитель", "исполнителя", "исполнителей")}.")
            val busiest = s.getJSONObject("busiest")
            Body("Самый громкий день — ${busiest.str("label")}: ${fmt(busiest.optInt("minutes"))} мин.")
            val streak = s.optInt("streak")
            if (streak > 1) Body("$streak ${plural(streak, "день", "дня", "дней")} подряд с музыкой: ${s.str("streak_label")}.")
        }

        "artist_quiz" -> {
            val artist = s.getJSONObject("artist")
            val options = s.optJSONArray("options").objects()
            val answer = s.optInt("answer")
            if (guess == null) {
                Title(s.str("title"))
                Body("Кого вы слушали больше всех?")
                Spacer(Modifier.height(16.dp))
            } else {
                Title(if (guess == answer) "Точно" else if (guess == -1) "Исполнитель года" else "Почти")
                Hero(artist.str("cover"), round = true) { a.open("artist", artist.str("id")) }
                Name(artist.str("name"))
                Body("${plays(artist.optInt("plays"))}, ${fmt(artist.optInt("minutes"))} мин — ${pct(artist.optDouble("share"))} всей вашей музыки.", strong = true)
                val days = artist.optInt("days")
                Body("$days ${plural(days, "день", "дня", "дней")} с ${artist.str("name")}. Чаще всего — «${artist.getJSONObject("top_track").str("title")}».")
                Spacer(Modifier.height(16.dp))
            }
            if (guess == null || guess >= 0) {
                options.forEachIndexed { i, o ->
                    val right = guess != null && i == answer
                    val wrong = guess == i && i != answer
                    val shape = RoundedCornerShape(14.dp)
                    val pulse = remember { Animatable(1f) }
                    val shake = remember { Animatable(0f) }
                    LaunchedEffect(right, wrong) {
                        if (right) {
                            pulse.animateTo(1.04f, tween(220))
                            pulse.animateTo(1f, tween(380))
                        }
                        if (wrong) repeat(2) {
                            shake.animateTo(-6f, tween(60))
                            shake.animateTo(6f, tween(90))
                            shake.animateTo(0f, tween(60))
                        }
                    }
                    Reveal { Box(
                        Modifier.fillMaxWidth().padding(bottom = 10.dp)
                            .graphicsLayer {
                                scaleX = pulse.value
                                scaleY = pulse.value
                                translationX = shake.value.dp.toPx()
                            }
                            .clip(shape)
                            .background(if (right) Palette.Fg else Color.Transparent)
                            .border(1.dp, if (right) Palette.Fg else Palette.Faint, shape)
                            .clickable(enabled = guess == null) { onGuess(i) }
                            .padding(horizontal = 18.dp, vertical = 16.dp),
                    ) {
                        Text(
                            o.str("name"), fontSize = 18.sp, fontWeight = FontWeight.SemiBold,
                            color = if (right) Palette.Bg else if (wrong) Palette.Muted else Palette.Fg,
                            textDecoration = if (wrong) TextDecoration.LineThrough else null,
                        )
                    } }
                }
            }
        }

        "top_artists" -> {
            Title(s.str("title"))
            s.optJSONArray("items").objects().forEach { ar ->
                Line(ar.str("cover"), ar.str("name"), rank = ar.optInt("rank"), extra = fmt(ar.optInt("plays")), round = true) {
                    a.open("artist", ar.str("id"))
                }
            }
        }

        "top_tracks" -> {
            val items = s.optJSONArray("items").objects()
            val first = items.first()
            Title(s.str("title"))
            Hero(first.str("cover")) { a.play(first) }
            Name(first.str("title"), first.str("artist"))
            val night = s.optInt("night_plays")
            val n = first.optInt("plays")
            Body(if (night > 0) "${times(n)}, из них ${fmt(night)} — ночью." else "${times(n)} за год.", strong = true)
            Spacer(Modifier.height(12.dp))
            items.drop(1).forEachIndexed { i, t ->
                Line(t.str("cover"), t.str("title"), t.str("artist"), rank = i + 2, extra = fmt(t.optInt("plays"))) { a.play(t) }
            }
        }

        "top_album" -> {
            val items = s.optJSONArray("items").objects()
            val first = items.first()
            val year0 = first.optInt("year")
            Title(s.str("title"))
            Hero(first.str("cover")) { a.open("album", first.str("id")) }
            Name(first.str("title"), if (year0 > 0) "${first.str("artist")} · $year0" else first.str("artist"))
            Body("${plays(first.optInt("plays"))} за год.", strong = true)
            Spacer(Modifier.height(12.dp))
            items.drop(1).forEach { al ->
                Line(al.str("cover"), al.str("title"), al.str("artist"), extra = fmt(al.optInt("plays"))) { a.open("album", al.str("id")) }
            }
        }

        "clock" -> {
            val hours = s.optJSONArray("hours")
            val values = (0 until (hours?.length() ?: 0)).map { hours!!.optInt(it) }
            val max = (values.maxOrNull() ?: 1).coerceAtLeast(1)
            val peak = s.optInt("peak_hour")
            Title(s.str("title"))
            Body(s.str("text"), strong = true)
            Row(Modifier.fillMaxWidth().height(150.dp).padding(top = 24.dp), horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.Bottom) {
                values.forEachIndexed { h, n ->
                    val g = grow(400 + h * 30)
                    Box(
                        Modifier.weight(1f).fillMaxHeight(((n.toFloat() / max) * g).coerceAtLeast(0.02f))
                            .clip(RoundedCornerShape(topStart = 3.dp, topEnd = 3.dp))
                            .background(if (h == peak) Palette.Fg else Color(0x47FFFFFF)),
                    )
                }
            }
            Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                listOf("00", "06", "12", "18", "23").forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = Palette.Muted) }
            }
            Body("Пик — в $peak:00, любимый день — ${s.str("peak_day")}.")
        }

        "wave" -> {
            val guessed = s.optInt("guessed")
            Title(s.str("title"))
            if (guessed > 0) {
                Big(guessed, plural(guessed, "трек", "трека", "треков"))
                Body("нашла «Моя волна», и они стали любимыми.", strong = true)
                Spacer(Modifier.height(8.dp))
                s.optJSONArray("guessed_tracks").objects().forEach { t -> Line(t.str("cover"), t.str("title"), t.str("artist")) { a.play(t) } }
            }
            Body("${pct(s.optDouble("wave_share"))} дослушанной музыки нашла волна.", strong = guessed == 0)
            Body("Вы пропускаете ${pct(s.optDouble("skip_rate"))} треков.")
        }

        "discoveries" -> {
            val n = s.optInt("new_artists")
            Title(s.str("title"))
            Big(n, "${plural(n, "исполнитель", "исполнителя", "исполнителей")} впервые")
            Row(Modifier.padding(top = 20.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                s.optJSONArray("examples").objects().forEach { ar -> Reveal {
                    Column(Modifier.width(92.dp).clickable { a.open("artist", ar.str("id")) }, horizontalAlignment = Alignment.CenterHorizontally) {
                        Cover(ar.str("cover"), Modifier.fillMaxWidth(), round = true)
                        Text(ar.str("name"), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp))
                    }
                } }
            }
            val pioneer = s.optJSONArray("pioneer").objects()
            if (pioneer.isNotEmpty()) {
                Eyebrow("Вы первыми на сервере включили", top = 24)
                pioneer.forEach { ar ->
                    Line(ar.str("cover"), ar.str("name"), extra = "за вами — ещё ${ar.optInt("followers")}", round = true) { a.open("artist", ar.str("id")) }
                }
            }
            val more = s.optInt("pioneer_count") - pioneer.size
            if (more > 0) Body("И ещё $more — их потом слушали другие.")
        }

        "era" -> {
            Title(s.str("title"))
            if (s.has("year")) {
                Big(s.optInt("year"), "", from = s.optInt("year") - 40, plain = true)
                Body("Половина вашей музыки вышла раньше этого года, половина — позже.", strong = true)
            }
            val decades = s.optJSONArray("decades").objects()
            if (decades.isNotEmpty()) Spacer(Modifier.height(16.dp))
            decades.forEach { d ->
                Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(d.str("label"), modifier = Modifier.width(60.dp))
                    val g = grow(600, 1000)
                    Box(Modifier.weight(1f).height(8.dp).clip(RoundedCornerShape(4.dp)).background(Palette.Faint)) {
                        Box(Modifier.fillMaxHeight().fillMaxWidth(d.optDouble("share").toFloat().coerceIn(0f, 1f) * g).background(Palette.Fg))
                    }
                    Text(pct(d.optDouble("share")), color = Palette.Muted, modifier = Modifier.width(44.dp))
                }
            }
            val genres = s.optJSONArray("genres").objects()
            if (genres.isNotEmpty()) {
                Eyebrow("Жанры", top = 24)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    genres.forEach { g ->
                        Text(
                            "${g.str("name")} · ${pct(g.optDouble("share"))}",
                            modifier = Modifier.border(1.dp, Palette.Faint, RoundedCornerShape(50)).padding(horizontal = 12.dp, vertical = 6.dp),
                        )
                    }
                }
            }
        }

        "summary" -> Summary(s, recap, a)
    }
}

@Composable
private fun Summary(s: JSONObject, recap: JSONObject, a: RecapActions) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var saved by remember { mutableStateOf<JSONObject?>(null) }
    var saving by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf("") }
    val name = recap.str("playlist_name")
    val track = s.getJSONObject("track")
    val facts = listOfNotNull(
        "Минут музыки" to fmt(s.optInt("minutes")),
        "Исполнителей" to fmt(s.optInt("artists")),
        "Исполнитель года" to s.getJSONObject("artist").str("name"),
        "Трек года" to "${track.str("title")} — ${track.str("artist")}",
        s.str("genre").takeIf { it.isNotEmpty() }?.let { "Жанр" to it },
        s.optInt("era_year").takeIf { it > 0 }?.let { "Эпоха" to "$it" },
        "По часам" to s.str("persona"),
    )
    val shape = RoundedCornerShape(22.dp)
    val tilt = grow(0, 1000)
    Column(Modifier.fillMaxWidth()
        .graphicsLayer {
            alpha = tilt
            rotationX = (1f - tilt) * 18f
            translationY = (1f - tilt) * 30.dp.toPx()
            cameraDistance = 12f * density
        }
        .clip(shape).background(Color(0x0AFFFFFF)).border(1.dp, Palette.Faint, shape).padding(20.dp)) {
        Eyebrow("Итоги года")
        Text(s.str("title"), fontSize = 40.sp, lineHeight = 44.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp)
        facts.chunked(2).forEach { pair ->
            Row(Modifier.fillMaxWidth().padding(top = 18.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                pair.forEach { (label, value) ->
                    Column(Modifier.weight(1f)) {
                        Text(label, style = MaterialTheme.typography.bodySmall, color = Palette.Muted)
                        Text(value, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 4.dp))
                    }
                }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
    Spacer(Modifier.height(20.dp))
    FlowRowButtons {
        val done = saved
        Pill(if (done != null) "Открыть плейлист" else "Сохранить «$name»", VIcons.Playlist, primary = true) {
            if (done != null) return@Pill a.open("playlist", done.str("id"))
            if (saving) return@Pill
            saving = true
            scope.launch {
                try {
                    val r = VolnaPlayer.api.saveRecapPlaylist(a.year)
                    saved = r
                    val count = r.optInt("count")
                    note = "${if (r.optBoolean("updated")) "Обновлён" else "Сохранён"} плейлист «${r.str("name")}»: ${fmt(count)} ${plural(count, "трек", "трека", "треков")}."
                } catch (e: IOException) {
                    note = e.message ?: "Сервис VaginaWave недоступен"
                } finally {
                    saving = false
                }
            }
        }
        Pill("Поделиться", VIcons.Share) {
            scope.launch {
                note = try {
                    shareCard(context, a.year)
                    ""
                } catch (e: IOException) {
                    e.message ?: "Сервис VaginaWave недоступен"
                }
            }
        }
        Pill("Смотреть снова", VIcons.Sync) { a.again() }
    }
    val size = recap.optInt("playlist_size")
    Body(note.ifEmpty { "В плейлисте — ${fmt(size)} самых частых ${plural(size, "трек", "трека", "треков")} года." }, strong = note.isNotEmpty())
}

/** Скачать карточку итогов в кэш и открыть системное «Поделиться»: мессенджеры, сторис, галерея. */
private suspend fun shareCard(context: android.content.Context, year: Int) {
    val png = VolnaPlayer.api.recapCard(year)
    val file = withContext(Dispatchers.IO) {
        File(context.cacheDir, "share").apply { mkdirs() }.resolve("itogi-$year.png").apply { writeBytes(png) }
    }
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", file)
    val send = Intent(Intent.ACTION_SEND)
        .setType("image/png")
        .putExtra(Intent.EXTRA_STREAM, uri)
        .putExtra(Intent.EXTRA_TEXT, "Мои итоги $year в VaginaWave")
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    context.startActivity(Intent.createChooser(send, "Поделиться итогами").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FlowRowButtons(content: @Composable () -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) { content() }
}

private fun JSONObject.str(key: String): String = if (isNull(key)) "" else optString(key)

/** Баннер на главной: в декабре и январе — итоги года, если музыки для них хватает. */
@Composable
fun RecapBanner(online: Boolean) {
    val status = load("recap", online) { if (online) VolnaPlayer.api.recapStatus() else null }
    val r = (status.value as? Load.Done)?.value ?: return
    if (r.isNull("year") || !r.optBoolean("enough")) return
    val year = r.optInt("year")
    val shape = RoundedCornerShape(18.dp)
    Row(
        Modifier.fillMaxWidth().padding(top = 24.dp).clip(shape).background(Palette.Veil).border(1.dp, Palette.Faint, shape)
            .clickable { Recap.year = year }.padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(Modifier.size(52.dp).clip(RoundedCornerShape(14.dp)).background(Palette.Fg), contentAlignment = Alignment.Center) {
            Text("$year", color = Palette.Bg, fontSize = 15.sp, fontWeight = FontWeight.Black)
        }
        Column(Modifier.weight(1f)) {
            Text("Итоги $year", fontSize = 18.sp, fontWeight = FontWeight.Bold)
            Text("Ваш год в музыке: что, когда и сколько", style = MaterialTheme.typography.bodyMedium, color = Palette.Muted)
        }
        VIcon(VIcons.Chevron, null, 20.dp, Palette.Muted)
    }
}
