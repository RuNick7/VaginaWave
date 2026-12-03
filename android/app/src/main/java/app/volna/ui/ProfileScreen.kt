package app.volna.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.volna.data.Item
import app.volna.data.Track
import app.volna.player.PlayContext
import app.volna.player.VolnaPlayer
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** Период и вкладка топа помнятся между профилями: сравнивать людей удобнее в одном разрезе. */
object ProfileMemory {
    var period by mutableStateOf("month")
    var top by mutableStateOf("artists")
}

private val PERIODS = listOf("week" to "Неделя", "month" to "Месяц", "year" to "Год", "all" to "Всё время")
private val TOPS = listOf("artists" to "Исполнители", "tracks" to "Треки", "albums" to "Альбомы", "genres" to "Жанры")
private val PERIOD_EMPTY = mapOf(
    "week" to "За неделю музыки не было.", "month" to "За месяц музыки не было.",
    "year" to "За год музыки не было.", "all" to "Музыки пока не было.",
)
private val DAYS = listOf("пн", "вт", "ср", "чт", "пт", "сб", "вс")
private val ON_DAY = mapOf("среда" to "среду", "пятница" to "пятницу", "суббота" to "субботу")
private val AVATARS = listOf(
    0xFF5DCAA5 to 0xFF04342C, 0xFFF0997B to 0xFF4A1B0C, 0xFFAFA9EC to 0xFF26215C,
    0xFFED93B1 to 0xFF4B1528, 0xFF85B7EB to 0xFF042C53, 0xFFFAC775 to 0xFF412402,
)
private val GREEN = Color(0xFF5DCAA5)
private val numberFormat = NumberFormat.getIntegerInstance(Locale.forLanguageTag("ru-RU"))

private fun n(value: Number): String = numberFormat.format(value.toDouble().roundToInt())
private fun share(x: Double): String = "${(x * 100).roundToInt()}%"
private fun JSONObject.s(key: String): String = if (isNull(key)) "" else optString(key)
private fun JSONArray?.list(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).map { getJSONObject(it) }

@Composable
fun Avatar(name: String, user: String, size: Int = 40) {
    val seed = (user.ifEmpty { name }).sumOf { it.code }
    val (bg, fg) = AVATARS[seed % AVATARS.size]
    Box(Modifier.size(size.dp).clip(CircleShape).background(Color(bg)), contentAlignment = Alignment.Center) {
        Text(name.trim().take(1).uppercase().ifEmpty { "?" }, color = Color(fg), fontSize = (size * 0.4).sp, fontWeight = FontWeight.Bold)
    }
}

private fun personSub(p: JSONObject): String {
    val now = p.optJSONObject("now")
    return when {
        p.optBoolean("hidden") -> "Профиль скрыт"
        now != null -> "Сейчас: ${now.s("title")} — ${now.s("artist")}"
        !p.isNull("last") -> "Музыка ${ago(p.optDouble("last"))}"
        else -> "Ещё не слушали"
    }
}

private fun ago(ts: Double): String {
    val minutes = ((System.currentTimeMillis() / 1000.0 - ts) / 60).roundToInt()
    if (minutes < 1) return "только что"
    if (minutes < 60) return "$minutes мин назад"
    val hours = (minutes / 60.0).roundToInt()
    if (hours < 24) return "$hours ${plural(hours, "час", "часа", "часов")} назад"
    val days = (hours / 24.0).roundToInt()
    return "$days ${plural(days, "день", "дня", "дней")} назад"
}

/**
 * Профиль: свой (вкладка «Профиль») или другого слушателя. Поиск по слушателям сервера и подробная
 * статистика за неделю, месяц, год или всё время. Свои настройки приватности — в шторке.
 */
@Composable
fun ProfileScreen(user: String?, nav: Navigator) {
    val who = user ?: "me"
    val own = user == null
    var query by remember { mutableStateOf("") }
    var privacyFor by remember { mutableStateOf<JSONObject?>(null) }
    val people = load("profiles") { VolnaPlayer.api.profiles() }
    val profile = load(who, ProfileMemory.period) { VolnaPlayer.api.profile(who, ProfileMemory.period) }

    fun open(p: JSONObject) {
        if (p.optBoolean("me")) nav.tab("profile") else nav.go(Screen.Profile(p.s("user")))
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 16.dp)) {
        item { PageHeader(if (own) "Профиль" else "Слушатель", onBack = if (own) null else fun() { nav.back() }) }
        item { FilterField(query, "Найти слушателя") { query = it } }
        item {
            val list = ((people.value as? Load.Done)?.value?.optJSONArray("items")).list()
            if (query.isBlank()) {
                val others = list.filter { if (own) !it.optBoolean("me") else !it.s("user").equals(who, ignoreCase = true) }
                if (others.isNotEmpty()) {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp), contentPadding = PaddingValues(vertical = 6.dp)) {
                        items(others, key = { it.s("user") }) { p ->
                            Column(Modifier.width(64.dp).clickable { open(p) }, horizontalAlignment = Alignment.CenterHorizontally) {
                                val live = p.optJSONObject("now") != null
                                Box(Modifier.border(2.dp, if (live) Palette.Fg else Color.Transparent, CircleShape).padding(3.dp)) {
                                    Avatar(p.s("name"), p.s("user"), 52)
                                }
                                Text(if (p.optBoolean("me")) "Вы" else p.s("name"), style = MaterialTheme.typography.bodySmall, color = Palette.Muted,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
                            }
                        }
                    }
                }
            } else {
                val found = list.filter { matches(query, it.s("name"), it.s("user")) }
                if (found.isEmpty()) Empty("Никого не нашлось.")
                found.forEach { p ->
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable { open(p) }.padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Avatar(p.s("name"), p.s("user"))
                        Column(Modifier.weight(1f)) {
                            Text(if (p.optBoolean("me")) "${p.s("name")} · вы" else p.s("name"), style = MaterialTheme.typography.titleMedium)
                            Text(personSub(p), style = MaterialTheme.typography.bodySmall, color = Palette.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        VIcon(if (p.optBoolean("hidden")) VIcons.Info else VIcons.Chevron, null, 18.dp, Palette.Muted)
                    }
                }
            }
        }
        when (val state = profile.value) {
            Load.Loading -> item { Loading() }
            is Load.Failed -> item { Empty(state.message) }
            is Load.Done -> {
                val d = state.value
                item { Header(d) }
                if (!d.optBoolean("hidden")) {
                    item { Actions(d) { privacyFor = it } }
                    item {
                        Chips(PERIODS, ProfileMemory.period) { ProfileMemory.period = it }
                        Spacer(Modifier.height(12.dp))
                    }
                    if (d.optInt("plays") == 0) item { Empty(PERIOD_EMPTY[d.s("period")].orEmpty()) }
                    else {
                        item { Metrics(d) }
                        item { Tops(d, nav) }
                        item { Heat(d) }
                    }
                    item { Calendar(d) }
                    if (d.optInt("plays") > 0) {
                        item { Eras(d) }
                        item { Behaviour(d) }
                        item { Discoveries(d, nav) }
                    }
                    item { Badges(d) }
                    item { Shared(d, nav) }
                } else {
                    item { Empty("Слушатель скрыл свою статистику от других.") }
                }
            }
        }
        item { Spacer(Modifier.height(32.dp)) }
    }
    privacyFor?.let { start -> PrivacySheet(start, onChanged = { profile.reload() }) { privacyFor = null } }
}

@Composable
private fun Header(d: JSONObject) {
    Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Avatar(d.s("name"), d.s("user"), 72)
        Column {
            Text(d.s("name"), fontSize = 26.sp, fontWeight = FontWeight.Bold)
            Text(
                when {
                    d.optBoolean("hidden") -> "Профиль скрыт"
                    d.s("since").isNotEmpty() -> "Слушает здесь с ${d.s("since")}"
                    else -> "Ещё не слушали"
                },
                style = MaterialTheme.typography.bodyMedium, color = Palette.Muted,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Actions(d: JSONObject, onPrivacy: (JSONObject) -> Unit) {
    val now = d.optJSONObject("now")
    val year = if (d.isNull("recap_year")) 0 else d.optInt("recap_year")
    FlowRow(Modifier.padding(bottom = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (now != null) {
            Pill("Сейчас: ${now.s("title")} — ${now.s("artist")}", VIcons.Play, modifier = Modifier.widthIn(max = 340.dp)) {
                VolnaPlayer.playList(listOf(Track.from(now)), 0, PlayContext("other", "profile", d.s("name")))
            }
        }
        if (d.optBoolean("me") && year > 0) Pill("Итоги $year", VIcons.Wave) { Recap.year = year }
        if (d.optBoolean("me")) Pill("Приватность", VIcons.Settings) { d.optJSONObject("privacy")?.let(onPrivacy) }
    }
}

@Composable
private fun Section(title: String) =
    Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(top = 24.dp, bottom = 10.dp))

@Composable
private fun Note(text: String, strong: Boolean = false) = Text(
    text, style = if (strong) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodyMedium,
    color = if (strong) Palette.Fg else Palette.Muted, modifier = Modifier.padding(top = 8.dp),
)

@Composable
private fun Metrics(d: JSONObject) {
    val cells = listOf(
        n(d.optInt("minutes")) to plural(d.optInt("minutes"), "минута", "минуты", "минут"),
        n(d.optInt("plays")) to plural(d.optInt("plays"), "прослушивание", "прослушивания", "прослушиваний"),
        n(d.optInt("artists")) to plural(d.optInt("artists"), "исполнитель", "исполнителя", "исполнителей"),
        n(d.optInt("streak")) to plural(d.optInt("streak"), "день подряд", "дня подряд", "дней подряд"),
    )
    cells.chunked(2).forEachIndexed { row, pair ->
        Row(Modifier.fillMaxWidth().padding(top = if (row == 0) 4.dp else 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            pair.forEachIndexed { i, (value, label) ->
                Column(Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).background(Color(0x0FFFFFFF)).padding(12.dp)) {
                    Text(value, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                    Text(label, style = MaterialTheme.typography.bodySmall, color = Palette.Muted)
                    if (row == 1 && i == 1) Text("лучшая серия — ${n(d.optInt("best_streak"))}", fontSize = 12.sp, color = Palette.Muted, modifier = Modifier.padding(top = 4.dp))
                }
            }
        }
    }
}

@Composable
private fun Change(c: Any?) {
    val (text, color) = when {
        c == "new" -> "new" to GREEN
        c is Int && c > 0 -> "▲$c" to GREEN
        c is Int && c < 0 -> "▼${abs(c)}" to Palette.Muted
        else -> "" to Palette.Muted
    }
    Text(text, fontSize = 12.sp, color = color, modifier = Modifier.width(34.dp))
}

@Composable
private fun Tops(d: JSONObject, nav: Navigator) {
    Section("Топ")
    Chips(TOPS, ProfileMemory.top) { ProfileMemory.top = it }
    Spacer(Modifier.height(8.dp))
    val kind = ProfileMemory.top
    val items = d.optJSONObject("top")?.optJSONArray(kind).list()
    if (items.isEmpty()) Empty("Жанров в тегах нет.")
    val max = (items.maxOfOrNull { it.optInt("plays") } ?: 1).coerceAtLeast(1)
    items.forEach { x ->
        val title = if (kind == "artists" || kind == "genres") x.s("name") else x.s("title")
        val sub = when (kind) { "tracks", "albums" -> x.s("artist"); "genres" -> share(x.optDouble("share")); else -> "" }
        val click: (() -> Unit)? = when (kind) {
            "artists" -> ({ if (x.s("id").isNotEmpty()) nav.go(Screen.Entity("artist", x.s("id"))) })
            "albums" -> ({ nav.go(Screen.Entity("album", x.s("id"))) })
            "tracks" -> ({ VolnaPlayer.playList(listOf(Track.from(x)), 0, PlayContext("other", "profile", d.s("name"))) })
            else -> null
        }
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).then(if (click != null) Modifier.clickable(onClick = click) else Modifier).padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("${x.optInt("rank")}", color = Palette.Muted, modifier = Modifier.width(20.dp))
            if (kind != "genres") Cover(x.s("cover"), Modifier.size(44.dp), round = kind == "artists", corner = 6.dp)
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (sub.isNotEmpty()) Text(sub, style = MaterialTheme.typography.bodySmall, color = Palette.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Box(Modifier.padding(top = 4.dp).fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp)).background(Color(0x1AFFFFFF))) {
                    Box(Modifier.fillMaxHeight().fillMaxWidth(x.optInt("plays").toFloat() / max).background(Palette.Fg))
                }
            }
            Text(n(x.optInt("plays")), style = MaterialTheme.typography.bodyMedium, color = Palette.Muted)
            Change(if (x.isNull("change")) null else x.opt("change"))
        }
    }
}

@Composable
private fun Heat(d: JSONObject) {
    val rows = d.optJSONArray("heat").let { a -> (0 until (a?.length() ?: 0)).map { r -> a!!.getJSONArray(r).let { row -> (0 until row.length()).map { row.optInt(it) } } } }
    val max = (rows.flatten().maxOrNull() ?: 1).coerceAtLeast(1)
    Section("Когда звучит музыка")
    d.optJSONObject("clock")?.let { Note("${it.s("label")}: ${it.s("text")}", strong = true) }
    Spacer(Modifier.height(10.dp))
    rows.forEachIndexed { day, row ->
        Row(Modifier.fillMaxWidth().padding(bottom = 2.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(DAYS[day], fontSize = 10.sp, color = Palette.Muted, modifier = Modifier.width(20.dp))
            row.forEach { v ->
                Box(Modifier.weight(1f).height(12.dp).clip(RoundedCornerShape(2.dp))
                    .background(Palette.Fg.copy(alpha = if (v == 0) 0.06f else 0.18f + 0.82f * v / max)))
            }
        }
    }
    Row(Modifier.fillMaxWidth().padding(start = 22.dp, top = 4.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        listOf("00", "06", "12", "18", "23").forEach { Text(it, fontSize = 11.sp, color = Palette.Muted) }
    }
    val peak = d.optJSONObject("peak")
    if (peak != null && !peak.isNull("hour")) {
        val day = peak.s("day")
        Note("Чаще всего — в ${ON_DAY[day] ?: day}, около ${peak.optInt("hour")}:00.")
    }
}

@Composable
private fun Calendar(d: JSONObject) {
    val cal = d.optJSONObject("calendar") ?: return
    val minutes = cal.optJSONArray("minutes").let { a -> (0 until (a?.length() ?: 0)).map { a!!.optInt(it) } }
    val max = (minutes.maxOrNull() ?: 1).coerceAtLeast(1)
    val scroll = rememberScrollState()
    LaunchedEffect(scroll.maxValue) { scroll.scrollTo(scroll.maxValue) } // свежие недели — справа
    Section("Календарь")
    Row(Modifier.horizontalScroll(scroll), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        minutes.chunked(7).forEach { week ->
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                week.forEach { m ->
                    Box(Modifier.size(11.dp).clip(RoundedCornerShape(2.dp)).background(Palette.Fg.copy(alpha = if (m == 0) 0.07f else 0.25f + 0.75f * m / max)))
                }
            }
        }
    }
    val notes = mutableListOf<String>()
    val streak = d.optInt("streak")
    if (streak > 1) notes += "$streak ${plural(streak, "день", "дня", "дней")} подряд с музыкой"
    if (d.optInt("best_streak") > 1) notes += "лучшая серия — ${d.optInt("best_streak")}"
    cal.optJSONObject("busiest")?.let { notes += "самый громкий день — ${it.s("label")}, ${n(it.optInt("minutes"))} мин" }
    if (notes.isNotEmpty()) Note(notes.joinToString(" · ").replaceFirstChar { it.uppercase() })
}

@Composable
private fun Eras(d: JSONObject) {
    val eras = d.optJSONObject("eras") ?: return
    Section("Эпоха — ${eras.optInt("year")}")
    eras.optJSONArray("decades").list().forEach { x ->
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(x.s("label"), modifier = Modifier.width(60.dp))
            Box(Modifier.weight(1f).height(8.dp).clip(RoundedCornerShape(4.dp)).background(Palette.Faint)) {
                Box(Modifier.fillMaxHeight().fillMaxWidth(x.optDouble("share").toFloat().coerceIn(0f, 1f)).background(Palette.Fg))
            }
            Text(share(x.optDouble("share")), color = Palette.Muted, modifier = Modifier.width(44.dp))
        }
    }
    Note("Половина музыки за период вышла раньше этого года, половина — позже.")
}

@Composable
private fun Behaviour(d: JSONObject) {
    val b = d.optJSONObject("behaviour") ?: return
    val sources = b.optJSONArray("sources").list()
    val shades = listOf(1f, 0.6f, 0.38f, 0.22f, 0.12f, 0.07f)
    Section("Как слушает")
    Row(Modifier.fillMaxWidth().height(12.dp).clip(RoundedCornerShape(6.dp)), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        sources.forEachIndexed { i, s ->
            val w = s.optDouble("share").toFloat()
            if (w > 0f) Box(Modifier.weight(w).fillMaxHeight().background(Palette.Fg.copy(alpha = shades.getOrElse(i) { 0.07f })))
        }
    }
    Note(sources.joinToString(" · ") { "${it.s("label")} ${share(it.optDouble("share"))}" })
    val guessed = b.optInt("guessed")
    Note("Пропускает ${share(b.optDouble("skip_rate"))} треков" +
        (if (guessed > 0) ", волна угадала $guessed ${plural(guessed, "трек", "трека", "треков")}" else "") + ".", strong = true)
}

@Composable
private fun ArtistBubbles(items: List<JSONObject>, nav: Navigator, note: (JSONObject) -> String = { "" }) {
    LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp), contentPadding = PaddingValues(vertical = 8.dp)) {
        items(items) { a ->
            Column(Modifier.width(84.dp).clickable { if (a.s("id").isNotEmpty()) nav.go(Screen.Entity("artist", a.s("id"))) },
                horizontalAlignment = Alignment.CenterHorizontally) {
                Cover(a.s("cover"), Modifier.fillMaxWidth(), round = true)
                Text(a.s("name"), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
                val extra = note(a)
                if (extra.isNotEmpty()) Text(extra, fontSize = 11.sp, color = Palette.Muted)
            }
        }
    }
}

@Composable
private fun Discoveries(d: JSONObject, nav: Navigator) {
    val x = d.optJSONObject("discoveries") ?: return
    val new = x.optInt("new_artists")
    val comebacks = x.optJSONArray("comebacks").list()
    val pioneer = x.optJSONArray("pioneer").list()
    if (new == 0 && comebacks.isEmpty() && pioneer.isEmpty()) return
    Section("Открытия")
    if (new > 0) {
        Note("${n(new)} ${plural(new, "новый исполнитель", "новых исполнителя", "новых исполнителей")} за период", strong = true)
        ArtistBubbles(x.optJSONArray("new").list(), nav)
    }
    if (comebacks.isNotEmpty()) Note("Возвращение после перерыва: ${comebacks.joinToString(", ") { it.s("name") }}.")
    if (pioneer.isNotEmpty()) {
        val count = x.optInt("pioneer_count")
        Note("Первые на сервере прослушивания — ${n(count)} ${plural(count, "исполнитель", "исполнителя", "исполнителей")}", strong = true)
        ArtistBubbles(pioneer, nav) { "потом ещё ${it.optInt("followers")}" }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Badges(d: JSONObject) {
    val badges = d.optJSONArray("badges").list()
    if (badges.isEmpty()) return
    Section("Значки")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        badges.forEach { b ->
            Column(Modifier.widthIn(max = 260.dp).border(1.dp, Palette.Faint, RoundedCornerShape(14.dp)).padding(horizontal = 14.dp, vertical = 10.dp)) {
                Text(b.s("title"), style = MaterialTheme.typography.titleMedium)
                Text(b.s("text"), fontSize = 12.sp, color = Palette.Muted)
            }
        }
    }
}

@Composable
private fun Shared(d: JSONObject, nav: Navigator) {
    if (d.optBoolean("me")) return
    val shared = d.optJSONArray("shared").list()
    if (shared.isEmpty()) return
    Section("Общее с вами")
    ArtistBubbles(shared, nav)
}

/** «Приватность»: скрыть профиль, «что сейчас играет» и отдельных исполнителей от других. */
@Composable
private fun PrivacySheet(start: JSONObject, onChanged: () -> Unit, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var privacy by remember { mutableStateOf(start) }
    var query by remember { mutableStateOf("") }
    var found by remember { mutableStateOf<List<Item>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(query) {
        if (query.isBlank()) {
            found = emptyList()
            return@LaunchedEffect
        }
        delay(250)
        found = runCatching { VolnaPlayer.api.search(query.trim()).artists.take(6) }.getOrDefault(emptyList())
    }
    val hidden = privacy.optJSONArray("hidden_artists").list()

    fun save(patch: JSONObject) {
        scope.launch {
            try {
                privacy = VolnaPlayer.api.putPrivacy(patch)
                error = null
                onChanged()
            } catch (e: IOException) {
                error = e.message ?: "Сервис VaginaWave недоступен"
            }
        }
    }

    fun hiddenWith(list: List<JSONObject>) = JSONObject().put("hidden_artists", JSONArray(list.map { JSONObject().put("id", it.s("id")).put("name", it.s("name")) }))

    Sheet(onDismiss) {
        Text("Приватность", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(vertical = 12.dp))
        ToggleRow("Показывать профиль другим слушателям", privacy.optBoolean("visible", true)) { save(JSONObject().put("visible", it)) }
        ToggleRow("Показывать, что сейчас играет", privacy.optBoolean("now_playing", true)) { save(JSONObject().put("now_playing", it)) }
        Hint("Скрытых исполнителей другие не увидят ни в топах, ни в «сейчас играет». Вам они видны как обычно.")
        Spacer(Modifier.height(12.dp))
        FilterField(query, "Скрыть исполнителя") { query = it }
        found.forEach { a ->
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable {
                query = ""
                save(hiddenWith(hidden + JSONObject().put("id", a.id).put("name", a.title)))
            }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Cover(a.cover, Modifier.size(40.dp), round = true)
                Text(a.title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                VIcon(VIcons.Close, "Скрыть", 18.dp, Palette.Muted)
            }
        }
        if (hidden.isEmpty()) Hint("Никого не скрыто.")
        hidden.forEach { a ->
            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(a.s("name"), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                Pill("Вернуть") { save(hiddenWith(hidden.filter { it.s("id") != a.s("id") })) }
            }
        }
        error?.let { Hint(it) }
    }
}
