package app.volna.player

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * Музыка итогов года: под каждой карточкой свой трек из ваших прослушиваний — с трети, а не с
 * тихого вступления, и с плавным переходом. Два плеера по очереди: уходящий затихает, новый
 * нарастает. Звук идёт через тот же «тройник» AudioLevel, что и основной плеер: линии на фоне и
 * обложка «дышат» в такт. Аудиофокус не берём: основной плеер на это время просто на паузе.
 */
@OptIn(UnstableApi::class)
class RecapMusic(context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val decks: List<ExoPlayer>
    private val fades = arrayOfNulls<Job>(2)
    private val loaded = arrayOf("", "") // какой трек загружен в каждый плеер
    private var preloadJob: Job? = null
    private var active = 0

    var trackId = ""
        private set

    /** Что играет: название и исполнитель для строки внизу; null — тишина. */
    val track = MutableStateFlow<JSONObject?>(null)
    val playing = MutableStateFlow(false)
    var muted = false
        private set
    private var paused = false

    init {
        val renderers = object : DefaultRenderersFactory(context) {
            override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink =
                AudioLevel.Sink(DefaultAudioSink.Builder(context).setAudioProcessors(arrayOf(TeeAudioProcessor(AudioLevel))).build())
        }
        val sources = DefaultMediaSourceFactory(OkHttpDataSource.Factory(VolnaPlayer.api.client))
        decks = List(2) {
            ExoPlayer.Builder(context, renderers)
                .setMediaSourceFactory(sources)
                .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), false)
                .build()
                .apply {
                    volume = 0f
                    addListener(object : Player.Listener {
                        override fun onIsPlayingChanged(isPlaying: Boolean) {
                            playing.value = decks.getOrNull(active)?.isPlaying == true
                        }
                    })
                }
        }
    }

    fun play(t: JSONObject?) {
        val id = t?.optString("id").orEmpty()
        val stream = t?.optString("stream").orEmpty()
        if (t == null || stream.isEmpty()) return
        if (id == trackId) {
            if (!paused) start(active)
            return
        }
        preloadJob?.cancel()
        fade(active, 0f)
        active = 1 - active
        trackId = id
        track.value = t
        if (loaded[active] != id) load(active, t) // иначе он уже загружен заранее
        if (!paused) start(active)
    }

    private fun load(i: Int, t: JSONObject) {
        val seconds = t.optDouble("duration", 0.0)
        // с трети: к ней у большинства песен уже звучит припев, но не позже чем за 40 с до конца
        val startMs = if (seconds > 60) (minOf(seconds * 0.33, seconds - 40) * 1000).toLong() else 0L
        // исходный файл, без перекодирования: Navidrome отдаёт его сразу и с любого места, а копию
        // в 192 кбит/с перекодировал на лету, и переход к трети ждал ffmpeg
        decks[i].setMediaItem(MediaItem.fromUri(VolnaPlayer.api.url(t.optString("stream")) + "?quality=original"), startMs)
        decks[i].prepare()
        loaded[i] = t.optString("id")
    }

    /** Заранее загрузить трек следующей карточки во второй плеер: переход начнётся без ожидания. */
    fun preload(t: JSONObject?) {
        preloadJob?.cancel()
        val id = t?.optString("id").orEmpty()
        if (t == null || id.isEmpty() || id == trackId || t.optString("stream").isEmpty()) return
        preloadJob = scope.launch {
            delay(1500) // второй плеер как раз дозатихнет
            val idle = 1 - active
            if (id != trackId && loaded[idle] != id) load(idle, t)
        }
    }

    private fun start(i: Int) {
        decks[i].play()
        fade(i, 1f)
    }

    private fun fade(i: Int, to: Float, millis: Long = 1200) {
        fades[i]?.cancel()
        val deck = decks[i]
        fades[i] = scope.launch {
            val from = deck.volume
            val steps = 30
            for (s in 1..steps) {
                deck.volume = (from + (to - from) * s / steps) * (if (muted) 0f else 1f)
                delay(millis / steps)
            }
            if (to == 0f) deck.pause()
        }
    }

    fun pause() {
        paused = true
        decks.forEach { it.pause() }
    }

    fun resume() {
        paused = false
        if (trackId.isNotEmpty()) start(active)
    }

    /** Тишина: затихаем и забываем трек — следующий play() начнёт заново. */
    fun stop() {
        preloadJob?.cancel()
        fade(0, 0f, 600)
        fade(1, 0f, 600)
        trackId = ""
        track.value = null
    }

    fun setMuted(on: Boolean) {
        muted = on
        decks.forEachIndexed { i, deck -> if (i == active && deck.isPlaying) deck.volume = if (on) 0f else 1f }
    }

    fun release() {
        scope.cancel()
        decks.forEach { it.release() }
        playing.value = false
    }
}
