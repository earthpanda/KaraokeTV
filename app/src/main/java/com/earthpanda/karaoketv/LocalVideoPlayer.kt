package com.earthpanda.karaoketv

import android.content.Context
import android.net.Uri
import android.view.SurfaceHolder
import android.view.SurfaceView
import com.ai.playback.AndroidPlayer
import com.ai.playback.CommandResult
import com.ai.playback.PlaybackErrorCode
import com.ai.playback.PlaybackFailure
import com.ai.playback.PlaybackPhase
import com.ai.playback.PlaybackOptions
import com.ai.playback.PlaybackSnapshot
import com.ai.playback.SeekMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 播放适配层：只播放应用明确交进来的媒体资源——
 * 用户通过系统文件选择器选中的 content URI，或媒体解析器为当前歌曲解析出的在线地址
 * （http/https，经 Playback SDK 的 loadNetwork 校验明文策略后播放）。
 * 歌曲搜索结果的 ID、标题或 MV 标识不会被当作视频文件传进来。
 *
 * 阶段、失败与音轨信息统一从 SDK 的状态流转发给 [Events]，异步命令被接受不代表已经出现画面。
 */
class LocalVideoPlayer(private val context: Context, private val events: Events) {
    /** 页面反馈接口。 */
    interface Events {
        fun onNotice(message: String)
        fun onPhase(phase: PlaybackPhase, failure: PlaybackFailure?)
        fun onAudioTracks(count: Int, selectedIndex: Int)
    }

    private sealed class Source {
        data class Document(val uri: Uri) : Source()
        data class Network(val url: String) : Source()
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var player: AndroidPlayer? = null
    private var mvTarget = 1.0
    private var mvGain = 1.0
    private var volumeFade: Job? = null
    private var holder: SurfaceHolder? = null
    private var last: Source? = null
    private var selected = false
    private var wantsPlaying = false
    private var generation = 0
    private var lastPhase: PlaybackPhase? = null
    private var lastTrackCount = -1
    private var lastSelectedTrack = -1
    private var activeGeneration: Long? = null
    private var loadFailed = false
    private var retryCount = 0
    private var resumeMs = 0L
    private var reconnect: Job? = null
    fun trackCount() = currentSnapshot?.audioTracks?.size ?: 0
    fun canSeek() = currentSnapshot?.let {
        it.seekable && (it.durationMs ?: 0L) > 0 && it.phase in
            listOf(PlaybackPhase.PLAYING, PlaybackPhase.PAUSED, PlaybackPhase.BUFFERING)
    } == true
    fun seek(ms: Long): Boolean {
        val active = player ?: return false
        if (!canSeek()) return false
        val target = ms.coerceIn(0, durationMs())
        if (active.seekTo(target, SeekMode.ACCURATE) is CommandResult.Rejected) return false
        resumeMs = target
        return true
    }

    private val currentSnapshot: PlaybackSnapshot? get() = player?.state?.value?.takeIf {
        selected && it.generation == activeGeneration
    }
    private val currentPhase: PlaybackPhase? get() = currentSnapshot?.phase
    fun hasSource(): Boolean = selected
    fun canContinue() = selected && !isFailed() && currentPhase != PlaybackPhase.ENDED
    fun isPaused() = currentPhase == PlaybackPhase.PAUSED
    fun isPlaying(): Boolean = currentPhase == PlaybackPhase.PLAYING
    fun isFailed(): Boolean = loadFailed || currentPhase == PlaybackPhase.FAILED
    fun isPreparing(): Boolean = selected && !loadFailed && activeGeneration == null
    fun positionMs(): Long = currentSnapshot?.positionMs ?: 0L
    fun durationMs(): Long = currentSnapshot?.durationMs ?: 0L

    /** 只调节 MV 播放器。开麦时快速压低，最后一路静音或离开后缓慢恢复。 */
    fun setMvVolume(percent: Int) {
        val target = percent.coerceIn(0, 100) / 100.0
        if (target == mvTarget) return
        mvTarget = target
        volumeFade?.cancel()
        val active = player ?: return
        val from = mvGain
        val steps = if (target > from) 16 else 6
        volumeFade = scope.launch {
            for (step in 1..steps) {
                val next = if (step == steps) target else from + (target - from) * step / steps
                if (active.setVolume(next) is CommandResult.Rejected) {
                    events.onNotice("MV 音量调整失败")
                    return@launch
                }
                mvGain = next
                if (step < steps) delay(20)
            }
        }
    }

    fun attach(view: SurfaceView) {
        val current = view.holder
        holder = current
        current.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(h: SurfaceHolder) { if (holder === h) player?.setSurface(h.surface) }
            override fun surfaceChanged(h: SurfaceHolder, f: Int, w: Int, hgt: Int) = Unit
            // 保持 holder 引用：Activity 被系统文件选择器等页面短暂盖住后 Surface 会重建，重建时需重新绑定画面。
            override fun surfaceDestroyed(h: SurfaceHolder) { if (holder === h) player?.setSurface(null) }
        })
        if (current.surface?.isValid == true) player?.setSurface(current.surface)
    }

    private suspend fun ensurePlayer(request: Int): AndroidPlayer? {
        player?.let { return it }
        val created = try {
            AndroidPlayer.create(context.applicationContext)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            if (request == generation) reportFailure(PlaybackErrorCode.PIPELINE_FAILED, "播放器初始化失败")
            return null
        }
        if (request != generation) { created.close(); return null }
        player = created
        if (mvTarget != 1.0 && created.setVolume(mvTarget) !is CommandResult.Rejected) mvGain = mvTarget
        holder?.surface?.takeIf { it.isValid }?.let(created::setSurface)
        scope.launch { created.state.collect { onSnapshot(it) } }
        return created
    }

    private fun onSnapshot(state: PlaybackSnapshot) {
        if (!selected || activeGeneration != state.generation) return
        val request = generation
        val phase = state.phase
        if (phase == PlaybackPhase.PLAYING || phase == PlaybackPhase.PAUSED) {
            if (state.seekable && state.positionMs > 0) resumeMs = state.positionMs
        }
        if (phase == PlaybackPhase.FAILED && retryNetwork(state.failure)) return
        if (phase != lastPhase) {
            lastPhase = phase
            events.onPhase(phase, if (phase == PlaybackPhase.FAILED) state.failure else null)
            if (request != generation || activeGeneration != state.generation) return
        }
        val count = state.audioTracks.size
        val selectedIndex = state.selectedAudioTrackIndex ?: -1
        if (count != lastTrackCount || selectedIndex != lastSelectedTrack) {
            lastTrackCount = count
            lastSelectedTrack = selectedIndex
            if (count > 0) events.onAudioTracks(count, selectedIndex)
        }
    }

    private fun start(source: Source, block: suspend (AndroidPlayer, Int) -> Unit) {
        reconnect?.cancel()
        reconnect = null
        retryCount = 0
        resumeMs = 0
        lastTrackCount = -1
        last = source
        selected = true
        wantsPlaying = true
        activeGeneration = null
        loadFailed = false
        lastPhase = null
        val request = ++generation
        scope.launch {
            val active = ensurePlayer(request)
            if (active == null) return@launch
            if (request != generation) return@launch
            try {
                block(active, request)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (request == generation) reportFailure(PlaybackErrorCode.SOURCE_IO, "视频打开失败")
            }
        }
    }

    private fun reportFailure(code: PlaybackErrorCode, message: String) {
        activeGeneration = null
        loadFailed = true
        lastPhase = PlaybackPhase.FAILED
        events.onNotice(message)
        events.onPhase(PlaybackPhase.FAILED, PlaybackFailure(code, message))
    }

    private fun retryNetwork(failure: PlaybackFailure?): Boolean {
        val source = last as? Source.Network ?: return false
        val active = player ?: return false
        if (!selected || retryCount >= 2 || failure?.code != PlaybackErrorCode.SOURCE_IO ||
            failure.diagnostic == "http_404") return false
        val request = generation
        val attempt = ++retryCount
        activeGeneration = null
        lastPhase = null
        events.onPhase(PlaybackPhase.BUFFERING, null)
        reconnect = scope.launch {
            delay(500L * attempt)
            if (generation != request || !selected) return@launch
            try {
                val result = active.loadNetwork(source.url, PlaybackOptions(
                    playWhenReady = wantsPlaying, startPositionMs = resumeMs))
                acceptLoad(active, request, result)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (generation == request) reportFailure(PlaybackErrorCode.SOURCE_IO, "视频连接中断")
            }
        }
        return true
    }

    private fun acceptLoad(active: AndroidPlayer, request: Int, result: CommandResult) {
        if (request != generation) return
        if (result is CommandResult.Rejected) {
            if (retryNetwork(result.failure)) return
            activeGeneration = null
            loadFailed = true
            lastPhase = PlaybackPhase.FAILED
            events.onPhase(PlaybackPhase.FAILED, result.failure)
        } else {
            activeGeneration = active.state.value.generation
            onSnapshot(active.state.value)
        }
    }

    /** 播放用户明确选择的本地/已授权文件库视频（content URI）。 */
    fun openDocument(uri: Uri) {
        if (uri.scheme != "content") { reportFailure(PlaybackErrorCode.INVALID_INPUT, "请选择设备或已授权文件库中的视频"); return }
        start(Source.Document(uri)) { active, request ->
            val file = withContext(Dispatchers.IO) {
                try { context.contentResolver.openFileDescriptor(uri, "r") } catch (error: Exception) { null }
            }
            if (request != generation) { file?.close(); return@start }
            if (file == null) { reportFailure(PlaybackErrorCode.SOURCE_IO, "无法打开所选视频，请重新选择"); return@start }
            val result = file.use { active.load(it, PlaybackOptions(playWhenReady = wantsPlaying)) }
            acceptLoad(active, request, result)
        }
    }

    /** 播放媒体解析器给出的在线视频地址（仅 http/https）。 */
    fun openNetwork(url: String) {
        val lower = url.lowercase()
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) { reportFailure(PlaybackErrorCode.INVALID_INPUT, "视频地址格式不受支持"); return }
        start(Source.Network(url)) { active, request ->
            val result = active.loadNetwork(url, PlaybackOptions(playWhenReady = wantsPlaying))
            acceptLoad(active, request, result)
        }
    }

    fun toggle() {
        val active = player
        if (active == null || !selected) { events.onNotice("请先播放歌曲或选择视频"); return }
        if (currentSnapshot == null) { events.onNotice("视频正在准备，请稍后再试"); return }
        val result = if (wantsPlaying) active.pause() else active.play()
        if (result is CommandResult.Rejected) events.onNotice("播放器暂时无法执行操作") else wantsPlaying = !wantsPlaying
    }

    /** 重唱：播放中回到开头；播放结束或失败后重新打开同一来源。没有可重开来源时返回 false。 */
    fun restart(): Boolean {
        val source = last
        if (source == null || !selected) return false
        if (loadFailed) {
            when (source) {
                is Source.Document -> openDocument(source.uri)
                is Source.Network -> openNetwork(source.url)
            }
            return true
        }
        val active = player ?: return false
        if (currentSnapshot == null) return false
        val phase = active.state.value.phase
        if (phase == PlaybackPhase.ENDED || phase == PlaybackPhase.FAILED) {
            when (source) {
                is Source.Document -> openDocument(source.uri)
                is Source.Network -> openNetwork(source.url)
            }
            return true
        }
        val result = active.seekTo(0, SeekMode.ACCURATE)
        if (result is CommandResult.Rejected) events.onNotice("当前视频无法重唱")
        else if (phase == PlaybackPhase.PAUSED) { active.play(); wantsPlaying = true }
        return true
    }

    fun switchTrack() {
        val active = player
        if (active == null || !selected) { events.onNotice("请先播放歌曲或选择视频"); return }
        if (currentSnapshot == null) { events.onNotice("视频正在准备，请稍后再试"); return }
        val state = active.state.value
        val tracks = state.audioTracks
        if (tracks.size < 2) { events.onNotice("未发现可切换的音轨"); return }
        val current = tracks.indexOfFirst { it.index == state.selectedAudioTrackIndex }.coerceAtLeast(0)
        val result = active.selectAudioTrack(tracks[(current + 1) % tracks.size])
        if (result is CommandResult.Rejected) events.onNotice("音轨切换失败") else events.onNotice("正在切换音轨，请确认原唱或伴奏")
    }

    /** 切歌时停止旧会话并作废未完成的请求，画面绑定由 Surface 生命周期管理。 */
    fun clearSource() {
        reconnect?.cancel()
        reconnect = null
        generation++
        last = null
        selected = false
        wantsPlaying = false
        activeGeneration = null
        loadFailed = false
        lastPhase = null
        lastTrackCount = -1
        lastSelectedTrack = -1
        player?.let { active ->
            try { active.stop() } catch (ignored: Exception) { }
        }
    }

    fun pause() { player?.pause(); wantsPlaying = false }
    fun close() { generation++; player?.setSurface(null); player?.close(); player = null; selected = false; last = null; scope.cancel() }
}
