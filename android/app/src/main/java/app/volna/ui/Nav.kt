package app.volna.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import org.json.JSONException
import java.io.IOException

sealed interface Screen {
    data object Home : Screen
    data object Search : Screen
    data object Library : Screen
    data object Settings : Screen
    data class LibraryList(val kind: String) : Screen // liked | recent | albums | artists | playlists
    data class Entity(val type: String, val id: String) : Screen // album | artist | playlist
    data class SharedPlaylist(val token: String) : Screen // плейлист по чужой ссылке
    data class Mix(val type: String, val id: String) : Screen // плейлист по треку или артисту
    data class SettingsPage(val key: String) : Screen
    data object Queue : Screen
    data class Import(val url: String = "") : Screen // плейлист из Spotify или Apple Music по ссылке
    data object AddArtist : Screen // исполнитель из MusicBrainz на докачку через Lidarr
    data object Downloaded : Screen // скачанное для прослушивания без сети
    data class Profile(val user: String? = null) : Screen // null — свой профиль (вкладка), иначе логин слушателя
}

private fun Screen.tab(): String? = when (this) {
    Screen.Home -> "home"
    Screen.Search -> "search"
    Screen.Library -> "library"
    Screen.Settings -> "settings"
    is Screen.Profile -> if (user == null) "profile" else null
    else -> null
}

private val TABS = listOf("home", "search", "library", "profile", "settings")

private fun root(tab: String): Screen = when (tab) {
    "search" -> Screen.Search
    "library" -> Screen.Library
    "profile" -> Screen.Profile()
    "settings" -> Screen.Settings
    else -> Screen.Home
}

/**
 * Навигация как в Spotify и Яндекс Музыке: у каждой вкладки свой стек экранов, и переход на другую
 * вкладку его не стирает. «Назад» снимает верхний экран вкладки, а с её корня возвращает на вкладку,
 * где были до этого, — с её открытым альбомом или результатами поиска. С корня главной без истории —
 * выход.
 *
 * Главная — это и плеер («сейчас играет»): мини-плеер, «Волна по…» и вкладка «Главная» открывают её
 * корень, а «назад» с неё возвращает туда, откуда пришли. Раньше любой переход на главную стирал
 * стек, и «назад» сворачивал приложение вместо возврата к альбому или к поиску.
 */
class Navigator {
    private val stacks: Map<String, SnapshotStateList<Screen>> = TABS.associateWith { mutableStateListOf(root(it)) }
    private val history = mutableStateListOf<String>() // вкладки, где были раньше; последняя — самая свежая

    /** Текущая вкладка. */
    var tab by mutableStateOf("home")
        private set

    val stack: List<Screen> get() = stacks.getValue(tab)
    val current: Screen get() = stack.last()

    /** Все открытые экраны всех вкладок с ключами для сохранённого состояния (прокрутка, поля). */
    val alive: List<String> get() = TABS.flatMap { t -> stacks.getValue(t).mapIndexed { i, screen -> key(t, i, screen) } }
    val currentKey: String get() = key(tab, stack.lastIndex, current)

    private fun key(t: String, i: Int, screen: Screen) = "$t:$i:$screen"

    fun go(screen: Screen) {
        val target = screen.tab()
        if (target != null) switchTo(target) else stacks.getValue(tab).add(screen)
    }

    /** Нажали вкладку: та же — к её корню, другая — на неё, с тем, что в ней было открыто. */
    fun tab(key: String) {
        if (key == tab) toRoot(key) else switchTo(key)
    }

    private fun switchTo(key: String) {
        if (key == "home") toRoot("home") // главная — это плеер: показываем его, а не то, что открывали поверх
        if (key == tab) return
        history.remove(key)
        history.add(tab)
        while (history.size > 10) history.removeAt(0)
        tab = key
    }

    private fun toRoot(key: String) {
        val s = stacks.getValue(key)
        while (s.size > 1) s.removeAt(s.lastIndex)
    }

    /** true — «назад» обработан внутри приложения, false — пора сворачиваться. */
    fun back(): Boolean {
        val s = stacks.getValue(tab)
        if (s.size > 1) {
            s.removeAt(s.lastIndex)
            return true
        }
        val previous = history.removeLastOrNull()
        if (previous != null) {
            tab = previous
            return true
        }
        if (tab != "home") {
            tab = "home"
            return true
        }
        return false
    }
}

sealed interface Load<out T> {
    data object Loading : Load<Nothing>
    data class Done<T>(val value: T) : Load<T>
    data class Failed(val message: String) : Load<Nothing>
}

class Loaded<T>(val value: Load<T>, val reload: () -> Unit)

/** Загрузить данные с сервиса при появлении экрана (и заново при смене ключей или reload()). */
@Composable
fun <T> load(vararg keys: Any?, fetch: suspend () -> T): Loaded<T> {
    var version by remember { mutableIntStateOf(0) }
    val state = produceState<Load<T>>(Load.Loading, *keys, version) {
        value = Load.Loading
        value = try {
            Load.Done(fetch())
        } catch (e: IOException) {
            Load.Failed(e.message?.takeIf { it.isNotBlank() } ?: "Сервис VaginaWave недоступен")
        } catch (e: JSONException) {
            Load.Failed("Сервис ответил неожиданно: обновите сервис VaginaWave на сервере")
        }
    }
    return Loaded(state.value) { version++ }
}
