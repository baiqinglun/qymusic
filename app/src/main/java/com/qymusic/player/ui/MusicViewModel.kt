package com.qymusic.player.ui

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import com.qymusic.player.R
import com.qymusic.player.data.AppSettings
import com.qymusic.player.data.CollectionViewMode
import com.qymusic.player.data.CoverStyle
import com.qymusic.player.data.FolderStore
import com.qymusic.player.data.KaraokeDraftStore
import com.qymusic.player.data.KaraokeEditProject
import com.qymusic.player.data.KaraokePublishState
import com.qymusic.player.data.LaunchScanTiming
import com.qymusic.player.data.LxMusicSong
import com.qymusic.player.data.MetadataFetchService
import com.qymusic.player.data.MetadataFetchRequest
import com.qymusic.player.data.QUALITY_STANDARD
import com.qymusic.player.data.LyricAlignment
import com.qymusic.player.data.LyricWordAnimationStyle
import com.qymusic.player.data.MusicFolder
import com.qymusic.player.data.TrackComment
import com.qymusic.player.data.toPlaybackMediaItem
import com.qymusic.player.data.MusicScanner
import com.qymusic.player.data.PlaybackSummary
import com.qymusic.player.data.PlayerQuickAction
import com.qymusic.player.data.QYMusicDatabase
import com.qymusic.player.data.SettingsStore
import com.qymusic.player.data.ThemeMode
import com.qymusic.player.data.ThemeColor
import com.qymusic.player.data.AudioTagWriter
import com.qymusic.player.data.MusicClip
import com.qymusic.player.data.MusicClipStore
import com.qymusic.player.data.ClipPlaybackRule
import com.qymusic.player.data.clipMatchesFilter
import com.qymusic.player.data.musicClipDisplayName
import com.qymusic.player.data.PreviewCacheRegistry
import com.qymusic.player.data.PreviewCacheEntry
import com.qymusic.player.data.OnlineRequestHeaders
import com.qymusic.player.data.downloadImage
import com.qymusic.player.playback.PlaybackCache
import com.qymusic.player.playback.OnlinePlaybackRecord
import com.qymusic.player.playback.OnlinePlaybackRegistry
import com.qymusic.player.data.Track
import com.qymusic.player.data.TrackAvailability
import com.qymusic.player.data.TrackPlaybackStats
import com.qymusic.player.data.UserPlaylist
import com.qymusic.player.data.S3DownloadProgress
import com.qymusic.player.data.S3DownloadState
import com.qymusic.player.data.extractS3AudioHash
import com.qymusic.player.s3.S3Config
import com.qymusic.player.s3.S3ConfigStore
import com.qymusic.player.s3.S3PlaybackRegistry
import com.qymusic.player.s3.S3StoragePaths
import com.qymusic.player.s3.S3StreamCache
import com.qymusic.player.s3.S3SyncEngine
import com.qymusic.player.s3.S3SyncUiState
import com.qymusic.player.lyrics.LrcParser
import com.qymusic.player.lyrics.Lyrics
import com.qymusic.player.lyrics.LyricsRepository
import com.qymusic.player.lyrics.withOffset
import com.qymusic.player.playback.EqualizerControllerProvider
import com.qymusic.player.playback.EqualizerUiState
import com.qymusic.player.playback.AudioOutputInfo
import com.qymusic.player.playback.KaraokeRecorder
import com.qymusic.player.playback.KaraokeRecordingState
import com.qymusic.player.playback.KaraokePlayer
import com.qymusic.player.playback.KaraokePlayerState
import com.qymusic.player.playback.KaraokeMixExporter
import com.qymusic.player.playback.KaraokePreviewPlayer
import com.qymusic.player.playback.KaraokePreviewPlaybackState
import com.qymusic.player.playback.MagicAudioOutputState
import com.qymusic.player.playback.MAX_PITCH_SEMITONES
import com.qymusic.player.playback.MAX_PLAYBACK_SPEED
import com.qymusic.player.playback.MIN_PITCH_SEMITONES
import com.qymusic.player.playback.MIN_PLAYBACK_SPEED
import com.qymusic.player.playback.PlaybackMode
import com.qymusic.player.playback.ReverbPreset
import com.qymusic.player.playback.ReverbAdvanced
import com.qymusic.player.playback.SoundPreset
import com.qymusic.player.playback.ChannelEffectsController
import com.qymusic.player.playback.ChannelEffectsState
import com.qymusic.player.playback.PlaybackService
import com.qymusic.player.playback.VocalSplitController
import com.qymusic.player.playback.VocalSplitMode
import com.qymusic.player.playback.RotatingChannelController
import com.qymusic.player.playback.RotationUiState
import com.qymusic.player.playback.pitchFactorOfSemitones
import com.qymusic.player.playback.playbackModeOf
import com.qymusic.player.playback.snapPlaybackSpeed
import com.qymusic.player.playback.probeAudioOutput
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Calendar
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** 播放器唯一状态机的阶段；迷你条和播放页都从同一个 PlayerUiState 读。 */
enum class PlaybackPhase {
    IDLE,
    RESOLVING,
    BUFFERING,
    PLAYING,
    PAUSED,
    ENDED,
    ERROR,
}

enum class PlaybackErrorType {
    NETWORK,
    LINK_EXPIRED,
    DECODE,
    UNKNOWN,
}

data class PlaybackError(
    val type: PlaybackErrorType,
    val message: String,
    val retryable: Boolean,
)

data class PlayerUiState(
    val connected: Boolean = false,
    val isPlaying: Boolean = false,
    /** 播放阶段：唯一真源，禁止各页面再维护副本。 */
    val phase: PlaybackPhase = PlaybackPhase.IDLE,
    /** 播放意图：缓冲或临时中断时仍为 true，用于让播放/暂停按钮保持稳定。 */
    val playWhenReady: Boolean = false,
    val currentTrack: Track? = null,
    val positionMs: Long = 0L,
    /** 采样到 [positionMs] 时的 SystemClock.elapsedRealtime()，UI 据此做进度插值。 */
    val positionAnchorElapsedMs: Long = 0L,
    /** 用户跳转或单曲重播的代次，界面据此区分真实回退与采样抖动。 */
    val positionDiscontinuity: Long = 0L,
    val durationMs: Long = 0L,
    val bufferedPositionMs: Long = 0L,
    /** 在线曲目已写入缓存的字节数与百分比；总大小未知时百分比为 null。 */
    val bufferedCacheBytes: Long = 0L,
    val bufferedCachePercent: Int? = null,
    /** S3 边听边下后台完整下载百分比（独立于播放器缓冲百分比）。 */
    val s3DownloadPercent: Int? = null,
    val queue: List<Track> = emptyList(),
    val playbackMode: PlaybackMode = PlaybackMode.SEQUENTIAL,
    val speed: Float = 1f,
    val pitch: Float = 1f,
    val audioSessionId: Int = 0,
    /** 可重试的播放错误；banner 读它，errorMessage 仅保留给旧调用点。 */
    val error: PlaybackError? = null,
    val errorMessage: String? = null,
) {
    /** 兼容旧 UI 的只读派生值；新代码直接用 [phase]。 */
    val previewResolving: Boolean get() = phase == PlaybackPhase.RESOLVING
}

/** 定时关闭：关闭 / 倒计时 / 播完当前曲目。 */
enum class SleepTimerMode { OFF, TIMER, END_OF_TRACK }

data class SleepTimerState(
    val mode: SleepTimerMode = SleepTimerMode.OFF,
    val remainingMs: Long = 0L,
) {
    val active: Boolean get() = mode != SleepTimerMode.OFF
}

/** 缓冲或 seek 造成瞬时 isPlaying=false 时，按钮仍应显示为“暂停”，避免图标跳动。 */
val PlayerUiState.showPauseIcon: Boolean
    get() = isPlaying || playWhenReady

sealed interface ScanUiState {
    /** 启动时读本地缓存的加载态：读完之前界面只显示 loading。 */
    data object Loading : ScanUiState
    data object Idle : ScanUiState
    data object Scanning : ScanUiState
    /** 已显示旧列表，正在后台刷新；只在歌曲列表区域显示轻量 loading。 */
    data object Refreshing : ScanUiState
    data class Complete(val trackCount: Int) : ScanUiState
    data class Failed(val message: String) : ScanUiState
}

sealed interface LyricsUiState {
    data object None : LyricsUiState
    data object Loading : LyricsUiState
    data class Ready(val lyrics: Lyrics) : LyricsUiState
    data class Failed(val message: String) : LyricsUiState
}

private data class PublishResult(
    val publishedPath: String,
    val savedDraft: KaraokeEditProject?,
    val drafts: List<KaraokeEditProject>,
)

@androidx.annotation.OptIn(UnstableApi::class)
class MusicViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application
    private val folderStore = FolderStore(application)
    private val scanner = MusicScanner(application)
    private val lyricsRepository = LyricsRepository(application)
    private val previewCacheRegistry = PreviewCacheRegistry(application)
    private val musicClipStore = MusicClipStore(application)

    private val _musicClips = MutableStateFlow(musicClipStore.all())
    val musicClips: StateFlow<List<MusicClip>> = _musicClips.asStateFlow()

    /** 当前播放歌曲的本地评论（最新在前）。 */
    private val _trackComments = MutableStateFlow<List<TrackComment>>(emptyList())
    val trackComments: StateFlow<List<TrackComment>> = _trackComments.asStateFlow()
    private val _clipRules = MutableStateFlow(musicClipStore.allRules())
    val clipRules: StateFlow<List<ClipPlaybackRule>> = _clipRules.asStateFlow()

    /** 片段播放状态：当前播放到哪个片段、是否正在播。 */
    data class ClipPlaybackState(val clip: MusicClip?, val playing: Boolean)

    private val _clipPlayback = MutableStateFlow(ClipPlaybackState(null, false))
    val clipPlayback: StateFlow<ClipPlaybackState> = _clipPlayback.asStateFlow()

    private var clipPlaybackJob: Job? = null
    private var activeClips: List<MusicClip> = emptyList()

    /** 开始播放时通知界面：封面过渡到底部播放控制栏。 */
    private val _coverFlightTick = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val coverFlightTick: kotlinx.coroutines.flow.SharedFlow<Unit> =
        _coverFlightTick.asSharedFlow()

    /** 试听缓存条目（含每条已缓存字节数）。 */
    data class PreviewCacheItem(
        val entry: PreviewCacheEntry,
        val cachedBytes: Long,
    )

    private val _previewCacheItems = MutableStateFlow<List<PreviewCacheItem>>(emptyList())
    val previewCacheItems: StateFlow<List<PreviewCacheItem>> =
        _previewCacheItems.asStateFlow()
    private val settingsStore = SettingsStore(application)
    private val database = QYMusicDatabase.getInstance(application)
    private val s3ConfigStore = S3ConfigStore(application)
    private val s3SyncEngine = S3SyncEngine(
        context = application,
        configStore = s3ConfigStore,
        database = database,
        clipStore = musicClipStore,
        lyricsRepository = lyricsRepository,
        onLibraryDataChanged = {
            refreshMergedTracks()
            refreshPlaylists()
            refreshStats()
            _musicClips.value = musicClipStore.all()
            _clipRules.value = musicClipStore.allRules()
        },
    )
    val s3Config: StateFlow<S3Config> = s3ConfigStore.config
    val s3SyncState: StateFlow<S3SyncUiState> = s3SyncEngine.state
    val s3Downloads: StateFlow<Map<String, S3DownloadProgress>> = s3SyncEngine.downloader.downloads
    private val equalizerController = EqualizerControllerProvider.get(application)
    private val karaokeRecorder = KaraokeRecorder(application)
    private val karaokePlayer = KaraokePlayer(application)
    private val karaokePreviewPlayer = KaraokePreviewPlayer(application, karaokePlayer)
    private val karaokeDraftStore = KaraokeDraftStore(application)
    private val karaokeMixExporter = KaraokeMixExporter(application)

    val settings: StateFlow<AppSettings> = settingsStore.settings
    val equalizerState: StateFlow<EqualizerUiState> = equalizerController.state
    val karaokeRecordingState: StateFlow<KaraokeRecordingState> = karaokeRecorder.state
    val karaokePlayerState: StateFlow<KaraokePlayerState> = karaokePlayer.state
    val karaokePreviewPlaybackState: StateFlow<KaraokePreviewPlaybackState> =
        karaokePreviewPlayer.state
    val magicAudioSwitching: StateFlow<Boolean> = MagicAudioOutputState.switching

    private val initialKaraokeDrafts = karaokeDraftStore.loadAll()
    private val _karaokeDrafts = MutableStateFlow(initialKaraokeDrafts)
    val karaokeDrafts: StateFlow<List<KaraokeEditProject>> = _karaokeDrafts.asStateFlow()

    private val _karaokeDraft = MutableStateFlow(initialKaraokeDrafts.firstOrNull())
    val karaokeDraft: StateFlow<KaraokeEditProject?> = _karaokeDraft.asStateFlow()

    private val _karaokePublishState = MutableStateFlow(KaraokePublishState())
    val karaokePublishState: StateFlow<KaraokePublishState> =
        _karaokePublishState.asStateFlow()
    private var lastProcessedRecordingPath: String? = null
    private var karaokeDraftSaveJob: Job? = null

    /** 人声 / 伴奏切换：原声 / 仅人声 / 仅伴奏。 */
    private val _vocalSplitMode = MutableStateFlow(VocalSplitController.processor.mode)
    val vocalSplitMode: StateFlow<VocalSplitMode> = _vocalSplitMode.asStateFlow()

    /** 当前音轨的音频格式，以及人声 / 伴奏效果有没有接上（显示在弹窗里）。 */
    val audioEffectStatus: StateFlow<String> = VocalSplitController.processor.formatState

    /** 自定义音频链有没有被播放服务创建（和上一行一起排查效果链路）。 */
    val audioSinkStatus: StateFlow<String> = VocalSplitController.sinkState

    /** 循环声道（8D 环绕）状态。 */
    private val _rotationState = MutableStateFlow(RotatingChannelController.processor.state)
    val rotationState: StateFlow<RotationUiState> = _rotationState.asStateFlow()

    /** 声道效果（平衡/展宽/交叉馈送/单声道）状态，与 8D 环绕同族。 */
    private val _channelEffectsState = MutableStateFlow(ChannelEffectsController.state)
    val channelEffectsState: StateFlow<ChannelEffectsState> = _channelEffectsState.asStateFlow()

    private val _folders = MutableStateFlow(folderStore.load())
    val folders: StateFlow<List<MusicFolder>> = _folders.asStateFlow()

    private val _tracks = MutableStateFlow<List<Track>>(emptyList())
    val tracks: StateFlow<List<Track>> = _tracks.asStateFlow()

    private val _scanState = MutableStateFlow<ScanUiState>(ScanUiState.Idle)
    val scanState: StateFlow<ScanUiState> = _scanState.asStateFlow()

    private val _playerState = MutableStateFlow(PlayerUiState())
    val playerState: StateFlow<PlayerUiState> = _playerState.asStateFlow()

    private val _sleepTimer = MutableStateFlow(SleepTimerState())
    val sleepTimer: StateFlow<SleepTimerState> = _sleepTimer.asStateFlow()

    /** 当前输出链路能力，用于设置页展示 Hi-Res 直通情况。 */
    private val _audioOutput = MutableStateFlow(probeAudioOutput(application))
    val audioOutput: StateFlow<AudioOutputInfo> = _audioOutput.asStateFlow()

    private val _lyricsState = MutableStateFlow<LyricsUiState>(LyricsUiState.None)
    val lyricsState: StateFlow<LyricsUiState> = _lyricsState.asStateFlow()

    private val _trackLyricsAvailability = MutableStateFlow<Map<String, Boolean>>(emptyMap())
    val trackLyricsAvailability: StateFlow<Map<String, Boolean>> =
        _trackLyricsAvailability.asStateFlow()
    private val lyricsAvailabilityRequests = mutableSetOf<String>()

    private val _lyricOffsetMs = MutableStateFlow(0L)
    val lyricOffsetMs: StateFlow<Long> = _lyricOffsetMs.asStateFlow()

    private val _artwork = MutableStateFlow<Bitmap?>(null)
    val artwork: StateFlow<Bitmap?> = _artwork.asStateFlow()

    /** 列表用的封面缩略图，值是 null 表示这首歌曲没有内嵌封面。 */
    private val _libraryArtwork = MutableStateFlow<Map<String, Bitmap?>>(emptyMap())
    val libraryArtwork: StateFlow<Map<String, Bitmap?>> = _libraryArtwork.asStateFlow()

    private val artworkRequests = mutableSetOf<String>()
    private val artworkOrder = ArrayDeque<String>()
    private val artworkSemaphore = Semaphore(permits = ARTWORK_LOAD_CONCURRENCY)
    /** 已解码但还没提交给界面的封面，攒一批一起发，避免逐张触发整页重组。 */
    private val pendingArtwork = LinkedHashMap<String, Bitmap?>()
    private var artworkFlushJob: Job? = null

    private val _playbackSummary = MutableStateFlow(PlaybackSummary())
    val playbackSummary: StateFlow<PlaybackSummary> = _playbackSummary.asStateFlow()

    private val _trackStats = MutableStateFlow<List<TrackPlaybackStats>>(emptyList())
    val trackStats: StateFlow<List<TrackPlaybackStats>> = _trackStats.asStateFlow()

    /** 统计页当前选择的时间范围（天 / 周 / 月 / 年）。 */
    private val _statsRange = MutableStateFlow(StatsRange.DAY)
    val statsRange: StateFlow<StatsRange> = _statsRange.asStateFlow()
    /** 统计页当前查看的日期锚点，默认今天；可以前后翻或直接选日期。 */
    private val _statsAnchorMs = MutableStateFlow(System.currentTimeMillis())
    val statsAnchorMs: StateFlow<Long> = _statsAnchorMs.asStateFlow()
    private val _rangeStats = MutableStateFlow(RangeStats())
    val rangeStats: StateFlow<RangeStats> = _rangeStats.asStateFlow()

    private val _playlists = MutableStateFlow<List<UserPlaylist>>(emptyList())
    val playlists: StateFlow<List<UserPlaylist>> = _playlists.asStateFlow()

    /** 歌单自定义封面，按歌单 id 缓存；null 表示解析失败，界面会退回默认封面。 */
    private val _playlistCovers = MutableStateFlow<Map<Long, Bitmap?>>(emptyMap())
    val playlistCovers: StateFlow<Map<Long, Bitmap?>> = _playlistCovers.asStateFlow()
    private val playlistCoverRequests = mutableSetOf<Long>()

    private var controller: MediaController? = null
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var queueTracks: List<Track> = emptyList()
    private var scanJob: Job? = null
    private var lyricsJob: Job? = null

    /** 在线试听时的歌词/封面抓取：复用下载页的元数据插件链（由宿主注入）。 */
    private var metadataFetchService: MetadataFetchService? = null
    /**
     * 字段级成功标记：封面和歌词各自失败时只重试失败的那一路，
     * 旧版 onlineExtrasFetched 在请求前就 add，失败后同一首永远不再补齐。
     */
    private val onlineLyricsLoaded = mutableSetOf<String>()
    private val onlineCoverLoaded = mutableSetOf<String>()
    private val onlineExtrasInFlight = mutableSetOf<String>()
    private var onlineExtrasTrackId: String? = null
    /**
     * 字段成功后缓存实际结果：再次进入同一首时 fetchOnlineTrackExtras 会跳过已成功的
     * 那一路，但 loadTrackDetails 已经把 UI 清成 Loading；必须从缓存恢复，
     * 否则会出现“歌词一直转圈”的假加载。
     */
    private val onlineLyricsCache = mutableMapOf<String, CachedOnlineLyrics>()
    private val onlineCoverCache = mutableMapOf<String, Bitmap>()
    private data class CachedOnlineLyrics(val lyrics: Lyrics, val offsetMs: Long)
    private var onlineExtrasJob: Job? = null
    private var sizeProbeJob: Job? = null
    /**
     * 在线歌单队列的原始歌曲（顺序与 queueTracks 对齐）。
     * 队列里只有当前这首有直链，切到别的歌时用原始歌曲信息现场解析
     * （宿主注入的 [onlineUrlResolver] 走音源脚本链路），解析完成再替换媒体项。
     */
    private var onlineQueueSongs: List<LxMusicSong> = emptyList()
    /** 正在解析直链的在线队列 trackId：同一首只发一次请求。 */
    private val onlineQueueResolving = mutableSetOf<String>()
    /** 解析完成时是否自动起播（暂停态按下一首时应保持暂停）。 */
    private var onlineQueuePlayWhenResolved = true
    /** 宿主注入的直链解析器：(歌曲, 是否预取, 成功回调(url, 音质), 失败回调)。 */
    private var onlineUrlResolver:
        ((LxMusicSong, Boolean, (String, String) -> Unit, () -> Unit) -> Unit)? = null
    private var cacheProgressJob: Job? = null
    @Volatile
    private var cacheProgressVisible = false
    private var cacheProgressPageVisible = false
    private var playbackUiActive = false
    /** 链接失效重试时记住原位置；重新解析后从该位置续播。 */
    private var retryPositionMs: Long? = null
    private var retryTrackId: String? = null
    private val _retryOnlinePlayback = MutableSharedFlow<LxMusicSong>(extraBufferCapacity = 1)
    val retryOnlinePlayback = _retryOnlinePlayback.asSharedFlow()
    private var lyricOffsetSaveJob: Job? = null
    private var lyricOffsetSaveTrackId: String? = null
    private var currentLyrics: Lyrics? = null
    private var loadedTrackDetailsId: String? = null
    private var trackDetailsRequestId = 0L
    private var playbackFadeJob: Job? = null
    private var playbackVolume = 1f
    private var artworkJob: Job? = null
    /** 刚用 replaceMediaItem 刷新封面元数据的媒体 id，用于在换曲事件里识别这次"伪换曲"。 */
    private var pendingArtworkReplaceMediaId: String? = null
    private var pendingPlayback: Pair<Track, List<Track>>? = null
    private var playbackRestoreAttempted = false
    private var lastPlaybackMemorySavedAtMs = 0L

    private data class ListeningSession(
        val trackId: String,
        val startedAt: Long,
        val historyReady: Job,
    )

    private var currentListeningSession: ListeningSession? = null
    private var listeningTrackId: String? = null
    private var listeningSession: ListeningSession? = null
    private var listeningPositionMs: Long = 0L
    private var listeningTickAtMs: Long = 0L
    private var pendingListenedMs: Long = 0L
    private var pendingListenedTrack: Track? = null
    private var pendingListenedSession: ListeningSession? = null
    private var sleepTimerJob: Job? = null
    /** 定时方式选「播完当前曲目」时，等这首播完再暂停。 */
    private var pauseWhenTrackEnds = false

    private val playerListener = object : Player.Listener {
        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) {
            if (reason == Player.DISCONTINUITY_REASON_SEEK ||
                reason == Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT ||
                reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION
            ) {
                _playerState.update {
                    it.copy(
                        positionMs = newPosition.positionMs.coerceAtLeast(0L),
                        positionAnchorElapsedMs = SystemClock.elapsedRealtime(),
                        positionDiscontinuity = it.positionDiscontinuity + 1L,
                    )
                }
            }
        }

        override fun onEvents(player: Player, events: Player.Events) {
            syncControllerState()
            persistPlaybackMemory(force = !player.playWhenReady)
        }

        override fun onAudioSessionIdChanged(audioSessionId: Int) {
            _playerState.update { it.copy(audioSessionId = audioSessionId) }
            equalizerController.attachAudioSession(audioSessionId)
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) {
                consumeEndOfTrackSleepTimer()
            }
            // 刷新封面元数据（replaceMediaItem）引发的换曲事件：mediaId 没变，
            // 不算一次新播放、不重复保存播放记忆。
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED &&
                pendingArtworkReplaceMediaId != null &&
                mediaItem?.mediaId == pendingArtworkReplaceMediaId
            ) {
                pendingArtworkReplaceMediaId = null
                return
            }
            // 片段队列的媒体项：自动换到下一片段时定位到它的起点，
            // 且不计入播放历史 / 次数（片段不是完整曲目）
            val transitionMediaId = mediaItem?.mediaId
            if (transitionMediaId?.startsWith("clip:") == true) {
                val clipTrack = queueTracks.firstOrNull { it.id == transitionMediaId }
                activeClips.firstOrNull { "clip:" + it.id == transitionMediaId }?.let { clip ->
                    controller?.seekTo(clip.startMs)
                    _clipPlayback.value = ClipPlaybackState(clip, true)
                }
                // 片段轨道同样加载歌词 / 封面
                clipTrack?.let(::loadTrackDetails)
                persistPlaybackMemory(force = true)
                return
            }
            val track = mediaItem?.mediaId?.let { mediaId ->
                queueTracks.firstOrNull { it.id == mediaId }
            } ?: return
            // 歌单队列切到了还没解析直链的那首：空 uri 没法播，
            // 先切解析态，解析完成再替换媒体项起播。
            val pendingSong = onlineSongFor(track.id)
            if (pendingSong != null && !onlineItemHasUrl(mediaItem)) {
                handleUnresolvedOnlineTransition(track, pendingSong)
                return
            }
            // 暂停态的换曲（典型：冷启动恢复上次的播放队列）不算一次播放，
            // 否则每次启动都会给恢复的歌曲多记一条 0:00 历史和一次播放次数；
            // 用户真正播放时由 updateListeningStats 补建会话。
            if (controller?.playWhenReady == true) {
                recordPlayStart(track)
                ensureS3DownloadIfNeeded(track)
            }
            val activeS3Key = track.cacheKey?.takeIf { S3PlaybackRegistry.isS3CacheKey(it) }
            viewModelScope.launch(Dispatchers.IO) {
                S3StreamCache.setActivePlaybackKey(app, activeS3Key)
            }
            if (pendingSong != null) {
                loadTrackDetails(track)
                fetchOnlineTrackExtras(pendingSong)
                // 换曲落地后立刻预取下一首，让下一次“下一首”无需等解析。
                prefetchNextOnlineQueueTrack()
            }
            persistPlaybackMemory(force = true)
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_ENDED) {
                val hadEndOfTrackSleepTimer = pauseWhenTrackEnds
                consumeEndOfTrackSleepTimer()
                // 顺序播放：播完最后一首自动回到第一首重新开始
                // （定时"播完当前曲目"触发暂停时不重启）
                val activeController = controller
                if (
                    !hadEndOfTrackSleepTimer &&
                    activeController != null &&
                    activeController.mediaItemCount > 0 &&
                    playbackModeOf(
                        repeatMode = activeController.repeatMode,
                        shuffleEnabled = activeController.shuffleModeEnabled,
                    ) == PlaybackMode.SEQUENTIAL
                ) {
                    activeController.seekToDefaultPosition(0)
                    activeController.play()
                }
            }
            persistPlaybackMemory(force = true)
        }

        override fun onPlayerError(error: PlaybackException) {
            // 队列里还没解析直链的曲目：空 uri 的 prepare 必然报错，
            // 这是解析中的预期结果，不能弹错误条打断（解析成功后会重新 prepare）。
            val currentMediaId = controller?.currentMediaItem?.mediaId
            if (currentMediaId != null &&
                _playerState.value.phase == PlaybackPhase.RESOLVING &&
                !onlineItemHasUrl(controller?.currentMediaItem)
            ) {
                return
            }
            // 复用的直链可能已经过期；失败后丢掉它，下一次点击走重新解析。
            // 真正的 403 自动重解析在 S4，这里先保证不会一直复用坏地址。
            val failedCacheKey = controller
                ?.currentMediaItem
                ?.localConfiguration
                ?.customCacheKey
            OnlinePlaybackRegistry.invalidateUrl(failedCacheKey)
            val playbackError = classifyPlaybackError(error)
            android.util.Log.w(
                "QYPlayback",
                "player error type=${playbackError.type} code=${error.errorCode}",
                error,
            )
            _playerState.update {
                it.copy(
                    phase = PlaybackPhase.ERROR,
                    isPlaying = false,
                    playWhenReady = false,
                    error = playbackError,
                    errorMessage = playbackError.message,
                )
            }
        }
    }

    init {
        connectToPlaybackService()
        startPositionTicker()
        upgradeFolderPermissions()
        viewModelScope.launch {
            karaokePlayer.state.collect { state ->
                karaokeRecorder.attachPlaybackAudioSession(state.audioSessionId)
            }
        }
        viewModelScope.launch {
            karaokeRecorder.state.collect { recordingState ->
                val voicePath = recordingState.outputPath ?: return@collect
                if (
                    recordingState.phase != com.qymusic.player.playback.KaraokeRecordingPhase.READY ||
                    voicePath == lastProcessedRecordingPath
                ) {
                    return@collect
                }
                lastProcessedRecordingPath = voicePath
                val trackId = karaokePlayer.state.value.trackId ?: return@collect
                val track = queueTracks.firstOrNull { it.id == trackId }
                    ?: _tracks.value.firstOrNull { it.id == trackId }
                    ?: return@collect
                val trackDuration = track.durationMs.takeIf { it > 0L } ?: Long.MAX_VALUE
                val playbackPositionMs = karaokePlayer.state.value.positionMs
                val durationMs = playbackPositionMs
                    .takeIf { it > 0L }
                    ?: recordingState.elapsedMs
                    .coerceAtLeast(MIN_KARAOKE_DRAFT_DURATION_MS)
                    .coerceAtMost(trackDuration)
                val project = KaraokeEditProject(
                    trackId = track.id,
                    trackTitle = track.title,
                    artist = track.artist,
                    sourceUri = track.uri.toString(),
                    voicePath = voicePath,
                    durationMs = durationMs,
                    trimEndMs = durationMs,
                    exportLyrics = currentLyrics?.rawText.orEmpty(),
                )
                karaokePreviewPlayer.resetPosition()
                viewModelScope.launch {
                    val saved = withContext(Dispatchers.IO) {
                        karaokeDraftStore.save(project)
                    }
                    _karaokeDraft.value = saved
                    refreshKaraokeDrafts()
                    _karaokePublishState.value = KaraokePublishState()
                }
            }
        }
        // 启动默认只读上次的扫描缓存；用户开启自动重扫且已有目录时，先停在启动扫描页。
        if (
            settings.value.rescanOnLaunch &&
            _folders.value.isNotEmpty() &&
            settings.value.launchScanTiming == LaunchScanTiming.DURING_STARTUP
        ) {
            rescan()
        } else {
            _scanState.value = ScanUiState.Loading
            loadCachedTracks()
        }
        refreshStats()
        refreshPlaylists()
        // 监听 S3 后台边听边下进度：实时更新曲库条目状态与播放页下载百分比
        viewModelScope.launch {
            s3Downloads.collect { dlMap ->
                updateTracksAvailabilityFromDownloads(dlMap)
                val currentHash = _playerState.value.currentTrack?.audioHash
                val currentDl = currentHash?.let(dlMap::get)
                val dlPercent = if (currentDl != null &&
                    (currentDl.state == S3DownloadState.DOWNLOADING || currentDl.state == S3DownloadState.FINALIZING)
                ) {
                    currentDl.percent ?: 0
                } else {
                    null
                }
                if (_playerState.value.s3DownloadPercent != dlPercent) {
                    _playerState.update { it.copy(s3DownloadPercent = dlPercent) }
                }
            }
        }
    }

    /** 刷新融合曲库（本地 SAF + S3 已落盘 + 仅云端曲目）。 */
    fun refreshMergedTracks() {
        viewModelScope.launch {
            val snap = withContext(Dispatchers.IO) {
                s3SyncEngine.mergedLibrary.buildMergedLibrary(downloads = s3Downloads.value)
            }
            _tracks.value = snap.tracks
            s3SyncEngine.refreshStorageCounters(snap)
            if (snap.tracks.isNotEmpty() && _scanState.value is ScanUiState.Idle) {
                _scanState.value = ScanUiState.Complete(snap.tracks.size)
            }
            restorePlaybackIfReady()
        }
    }

    private fun updateTracksAvailabilityFromDownloads(dlMap: Map<String, S3DownloadProgress>) {
        val current = _tracks.value
        if (current.isEmpty()) return
        var changed = false
        val updated = current.map { track ->
            val hash = track.audioHash ?: return@map track
            if (track.availability == TrackAvailability.LOCAL) return@map track
            val dl = dlMap[hash]
            val targetAvailability = if (dl != null &&
                (dl.state == S3DownloadState.DOWNLOADING || dl.state == S3DownloadState.FINALIZING)
            ) {
                TrackAvailability.DOWNLOADING
            } else {
                TrackAvailability.CLOUD_ONLY
            }
            if (targetAvailability != track.availability) {
                changed = true
                track.copy(availability = targetAvailability)
            } else {
                track
            }
        }
        if (changed) {
            _tracks.value = updated
        }
    }

    private fun ensureS3DownloadIfNeeded(track: Track) {
        val hash = track.audioHash ?: return
        if (track.availability == TrackAvailability.LOCAL) return
        viewModelScope.launch(Dispatchers.IO) {
            S3PlaybackRegistry.findOrLoad(app, track.cacheKey ?: track.id)
            // 用户主动点击云端歌曲播放：先尝试后台补洞（遵循仅 Wi-Fi 设置，失败不阻断前台流式试播）
            s3SyncEngine.downloader.ensureFullDownload(hash, bypassWifiCheck = false)
        }
    }

    /** 启动时加载数据库里的融合曲库（含云端与已落盘 S3 曲目）；无任何曲目才停留在 Idle。 */
    private fun loadCachedTracks() {
        viewModelScope.launch {
            val cached = withContext(Dispatchers.IO) { database.loadTrackCache() }
            val merged = withContext(Dispatchers.IO) {
                s3SyncEngine.mergedLibrary.buildMergedLibrary(
                    safTracks = cached.values.toList(),
                    downloads = s3Downloads.value,
                )
            }
            s3SyncEngine.refreshStorageCounters(merged)
            if (merged.tracks.isEmpty()) {
                _scanState.value = ScanUiState.Idle
                launchPostStartupRescanIfNeeded()
                return@launch
            }
            _tracks.value = merged.tracks
            if (cached.isNotEmpty()) {
                s3SyncEngine.runBackgroundHashing(cached.values)
            }
            if (
                settings.value.rescanOnLaunch &&
                settings.value.launchScanTiming == LaunchScanTiming.AFTER_STARTUP &&
                _folders.value.isNotEmpty()
            ) {
                rescan(showLoading = false, refreshing = true)
            } else {
                _scanState.value = ScanUiState.Complete(merged.tracks.size)
            }
            restorePlaybackIfReady()
        }
    }

    private fun launchPostStartupRescanIfNeeded() {
        if (
            settings.value.rescanOnLaunch &&
            settings.value.launchScanTiming == LaunchScanTiming.AFTER_STARTUP &&
            _folders.value.isNotEmpty()
        ) {
            rescan(showLoading = false, refreshing = true)
        }
    }

    fun addFolder(uri: Uri) {
        // 必须同时持久化读+写：标签编辑要写回音频文件，只拿读权限
        // 会让保存时报 SecurityException
        runCatching {
            app.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        }

        val folderName = DocumentFile.fromTreeUri(app, uri)?.name?.takeIf { it.isNotBlank() }
            ?: uri.lastPathSegment?.substringAfterLast(':')?.takeIf { it.isNotBlank() }
            ?: uri.toString()
        val updated = _folders.value
            .filterNot { it.uri == uri }
            .plus(MusicFolder(uri = uri, name = folderName))

        _folders.value = updated
        folderStore.save(updated)
        rescan()
    }

    /** 启动时给老版本添加的目录补持久化写权限（只读授权的目录会失败，静默跳过）。 */
    private fun upgradeFolderPermissions() {
        val resolver = app.contentResolver
        _folders.value.forEach { folder ->
            runCatching {
                resolver.takePersistableUriPermission(
                    folder.uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            }
        }
    }

    fun removeFolder(folder: MusicFolder) {
        runCatching {
            app.contentResolver.releasePersistableUriPermission(
                folder.uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        }
        val updated = _folders.value.filterNot { it.uri == folder.uri }
        _folders.value = updated
        folderStore.save(updated)
        rescan()
    }

    fun rescan(
        showLoading: Boolean = true,
        refreshing: Boolean = false,
    ) {
        scanJob?.cancel()
        val foldersToScan = _folders.value
        if (foldersToScan.isEmpty()) {
            scanJob = viewModelScope.launch {
                val merged = withContext(Dispatchers.IO) {
                    database.replaceTrackCache(emptyList())
                    s3SyncEngine.mergedLibrary.buildMergedLibrary(
                        safTracks = emptyList(),
                        downloads = s3Downloads.value,
                    )
                }
                _tracks.value = merged.tracks
                s3SyncEngine.refreshStorageCounters(merged)
                if (showLoading || refreshing) {
                    _scanState.value = ScanUiState.Complete(merged.tracks.size)
                }
            }
            return
        }

        if (refreshing) {
            _scanState.value = ScanUiState.Refreshing
        } else if (showLoading) {
            _scanState.value = ScanUiState.Scanning
        }
        scanJob = viewModelScope.launch {
            val scanStartedAt = SystemClock.elapsedRealtime()
            val cached = withContext(Dispatchers.IO) { database.loadTrackCache() }

            runCatching { scanner.scan(foldersToScan, cached) }
                .onSuccess { scannedTracks ->
                    val merged = withContext(Dispatchers.IO) {
                        database.replaceTrackCache(scannedTracks)
                        s3SyncEngine.mergedLibrary.buildMergedLibrary(
                            safTracks = scannedTracks,
                            downloads = s3Downloads.value,
                        )
                    }
                    _tracks.value = merged.tracks
                    _scanState.value = ScanUiState.Complete(merged.tracks.size)
                    s3SyncEngine.refreshStorageCounters(merged)
                    s3SyncEngine.runBackgroundHashing(scannedTracks)
                    Log.i(
                        SCAN_LOG_TAG,
                        "扫描完成：本地 ${scannedTracks.size} 首，融合总计 ${merged.tracks.size} 首，用时 " +
                            "${SystemClock.elapsedRealtime() - scanStartedAt}ms，" +
                            "复用缓存 ${scannedTracks.count { cached.containsKey(it.track.id) }} 首",
                    )
                    restorePlaybackIfReady()
                }
                .onFailure { error ->
                    if (showLoading) {
                        _scanState.value = ScanUiState.Failed(
                            error.message ?: error.javaClass.simpleName,
                        )
                    } else if (refreshing) {
                        _scanState.value = ScanUiState.Complete(_tracks.value.size)
                    }
                }
        }
    }

    /**
     * 试听：解析完成，开始流式播放（主播放器，与曲库播放同页）。
     *
     * [queueSongs] 传入整份歌单时，队列装进歌单全部歌曲（只有当前这首有直链），
     * 上/下一首由 [requestOnlineQueueResolution] 现解析；不传则单曲循环式队列。
     * 链接失效重试不传队列，但会复用当前在线队列，避免重试把歌单队列冲成单曲。
     */
    fun playOnlineTrack(
        song: LxMusicSong,
        url: String,
        quality: String,
        queueSongs: List<LxMusicSong>? = null,
        /** 链接失效重试：同一首歌复用它所在的在线歌单队列，别把队列冲成单曲。 */
        reuseExistingQueue: Boolean = false,
    ) {
        val sourceSongs = when {
            !queueSongs.isNullOrEmpty() -> queueSongs
            reuseExistingQueue -> currentOnlineQueueFor(song) ?: listOf(song)
            else -> listOf(song)
        }
        val trackId = onlineTrackId(song)
        val tracks = sourceSongs.map { item ->
            if (onlineTrackId(item) == trackId) {
                onlinePreviewTrack(item, quality).copy(uri = Uri.parse(url))
            } else {
                onlinePreviewTrack(item)
            }
        }
        val track = tracks.firstOrNull { it.id == trackId }
            ?: onlinePreviewTrack(song, quality).copy(uri = Uri.parse(url))
        val cacheKey = track.cacheKey
            ?: OnlinePlaybackRegistry.cacheKey(song.sourceKey, song.id, quality)
        // 数据源线程只能拿到 DataSpec.key：把来源/音质/请求头先登记，
        // 后续补 Referer、记录 Content-Length、完整缓存命中都要用。
        OnlinePlaybackRegistry.register(
            OnlinePlaybackRecord(
                cacheKey = cacheKey,
                trackId = track.id,
                songId = song.id,
                sourceKey = song.sourceKey,
                quality = quality,
                url = url,
                title = song.title,
                artist = song.artist,
                album = song.album,
                declaredDurationMs = song.durationMs,
                coverUrl = song.coverUrl,
                rawJson = song.rawJson,
                headers = OnlineRequestHeaders.forSource(song.sourceKey),
            ),
        )
        onlineQueueSongs = sourceSongs
        playTrack(track, tracks)
        // 链接失效重试：重新解析后回到原来的播放位置；普通点击不会命中这个分支。
        if (track.id == retryTrackId) {
            retryPositionMs?.takeIf { it > 0L }?.let { position ->
                controller?.seekTo(position)
            }
        }
        retryTrackId = null
        retryPositionMs = null
        beforePreviewState = null
        beforePreviewQueue = null
        beforePreviewOnlineSongs = null
        previewCacheRegistry.record(song, url, cacheKey)
        fetchOnlineTrackExtras(song)
        // 文件大小探测与播放并行：只更新缓存页/日志，不阻塞出声。
        startOnlineSizeProbe(song, url, cacheKey)
        prefetchNextOnlineQueueTrack()
    }

    private fun onlineTrackId(song: LxMusicSong): String =
        ONLINE_TRACK_ID_PREFIX + song.sourceKey + ":" + song.id

    private fun onlineSongFor(trackId: String?): LxMusicSong? =
        trackId?.let { id -> onlineQueueSongs.firstOrNull { onlineTrackId(it) == id } }

    /** 重试时复用当前在线歌单队列（同一首歌才复用），保持上/下一首仍可切。 */
    private fun currentOnlineQueueFor(song: LxMusicSong): List<LxMusicSong>? {
        if (onlineQueueSongs.isEmpty()) return null
        val trackId = onlineTrackId(song)
        if (onlineQueueSongs.none { onlineTrackId(it) == trackId }) return null
        val ordered = queueTracks.mapNotNull { track ->
            onlineQueueSongs.firstOrNull { onlineTrackId(it) == track.id }
        }
        return ordered.takeIf { it.isNotEmpty() }
    }

    /** 宿主注入直链解析器（下载/搜索页同一套音源脚本链路）。 */
    fun attachOnlineUrlResolver(
        resolver: (LxMusicSong, Boolean, (String, String) -> Unit, () -> Unit) -> Unit,
    ) {
        onlineUrlResolver = resolver
    }

    /**
     * 媒体项是否还需要解析直链：空 uri（队列里没播到的歌）或
     * 进程内登记的直链超过复用时限（暂停久了签名会过期）。
     */
    private fun onlineItemNeedsResolution(mediaItem: MediaItem?): Boolean {
        val id = mediaItem?.mediaId ?: return false
        if (onlineSongFor(id) == null) return false
        if (!onlineItemHasUrl(mediaItem)) return true
        val cacheKey = mediaItem.localConfiguration?.customCacheKey ?: return true
        return OnlinePlaybackRegistry.findFresh(cacheKey, ONLINE_QUEUE_URL_TTL_MS) == null
    }

    private fun onlineItemHasUrl(mediaItem: MediaItem?): Boolean =
        mediaItem?.localConfiguration?.uri?.scheme in ONLINE_URI_SCHEMES

    /**
     * 换到队列里还没解析直链的在线曲目：先把 UI 切到解析态，
     * 解析成功后由 [applyOnlineQueueResolution] 替换媒体项并起播。
     */
    private fun handleUnresolvedOnlineTransition(track: Track, song: LxMusicSong) {
        // 暂停态下按“下一首”只换歌不自动播；播放态才在解析完成后直接起播。
        onlineQueuePlayWhenResolved = controller?.playWhenReady ?: true
        _playerState.update {
            it.copy(
                currentTrack = track,
                queue = queueTracks,
                positionMs = 0L,
                positionAnchorElapsedMs = SystemClock.elapsedRealtime(),
                durationMs = track.durationMs,
                bufferedPositionMs = 0L,
                bufferedCacheBytes = 0L,
                bufferedCachePercent = null,
                phase = PlaybackPhase.RESOLVING,
                error = null,
                errorMessage = null,
            )
        }
        loadTrackDetails(track)
        fetchOnlineTrackExtras(song)
        requestOnlineQueueResolution(song, speculative = false)
    }

    /** 预取“下一首”的直链：换曲时直接起播，不必再等 1–3 秒解析。 */
    private fun prefetchNextOnlineQueueTrack() {
        val activeController = controller ?: return
        if (onlineQueueSongs.isEmpty()) return
        // 用 getNextMediaItemIndex 而不是 index + 1：随机 / 单曲循环下下一首未必是下一项。
        val nextIndex = activeController.nextMediaItemIndex
        if (nextIndex == C.INDEX_UNSET) return
        val nextItem = activeController.getMediaItemAt(nextIndex)
        val song = onlineSongFor(nextItem.mediaId) ?: return
        if (!onlineItemNeedsResolution(nextItem)) return
        requestOnlineQueueResolution(song, speculative = true)
    }

    /** 当前曲目快到结尾时再预取一次：直链签名有有效期，提前几十秒解析保证换曲无缝。 */
    private fun maybeRefreshOnlineQueuePrefetch(activeController: MediaController) {
        if (onlineQueueSongs.isEmpty()) return
        // 暂停在结尾附近时不要每 3 分钟重新解析一次，等真正继续播放再说。
        if (!activeController.playWhenReady) return
        val duration = activeController.duration
        if (duration == C.TIME_UNSET || duration <= 0L) return
        val remainingMs = duration - activeController.currentPosition
        if (remainingMs !in 0L..ONLINE_QUEUE_PREFETCH_AHEAD_MS) return
        prefetchNextOnlineQueueTrack()
    }

    private fun requestOnlineQueueResolution(song: LxMusicSong, speculative: Boolean) {
        val trackId = onlineTrackId(song)
        // 预取不占 resolving 集合：真正切到这首时还要能再发起一次正式解析
        // （那时若预取还慢着，下载 VM 会让预取让路）。
        if (!speculative && trackId in onlineQueueResolving) return
        val resolver = onlineUrlResolver
        if (resolver == null) {
            if (!speculative) onOnlineQueueResolutionFailed(song)
            return
        }
        if (!speculative) onlineQueueResolving.add(trackId)
        resolver(
            song,
            speculative,
            { url, quality -> applyOnlineQueueResolution(song, url, quality) },
            { if (!speculative) onOnlineQueueResolutionFailed(song) },
        )
    }

    /**
     * 解析完成：登记请求头/缓存 key，把对应媒体项换成带直链的版本。
     * 是当前这首就起播；只是预取（非当前项）则静默替换，等切歌时直接可用。
     */
    private fun applyOnlineQueueResolution(song: LxMusicSong, url: String, quality: String) {
        val trackId = onlineTrackId(song)
        onlineQueueResolving.remove(trackId)
        if (queueTracks.none { it.id == trackId }) return
        val cacheKey = OnlinePlaybackRegistry.cacheKey(song.sourceKey, song.id, quality)
        OnlinePlaybackRegistry.register(
            OnlinePlaybackRecord(
                cacheKey = cacheKey,
                trackId = trackId,
                songId = song.id,
                sourceKey = song.sourceKey,
                quality = quality,
                url = url,
                title = song.title,
                artist = song.artist,
                album = song.album,
                declaredDurationMs = song.durationMs,
                coverUrl = song.coverUrl,
                rawJson = song.rawJson,
                headers = OnlineRequestHeaders.forSource(song.sourceKey),
            ),
        )
        val resolved = onlinePreviewTrack(song, quality).copy(uri = Uri.parse(url))
        queueTracks = queueTracks.map { if (it.id == trackId) resolved else it }
        val activeController = controller ?: return
        val index = mediaItemIndexOf(activeController, trackId)
        if (index < 0) return
        val isCurrent = activeController.currentMediaItemIndex == index
        // 替换当前项会触发一次“伪换曲”事件：标记掉，播放统计由这里手动补。
        if (isCurrent) pendingArtworkReplaceMediaId = trackId
        runCatching { activeController.replaceMediaItem(index, toMediaItem(resolved)) }
            .onFailure { if (isCurrent) pendingArtworkReplaceMediaId = null }
        _playerState.update { state ->
            state.copy(
                queue = queueTracks,
                currentTrack = state.currentTrack?.let { current ->
                    if (current.id == trackId) resolved else current
                },
            )
        }
        if (!isCurrent) {
            // 只是预取：替换掉还没播的那一项就好，等切歌时直接可用。
            prefetchNextOnlineQueueTrack()
            return
        }
        // 歌词/封面与播放并行；这条媒体项此前是“解析中”，还没有真正加载过详情。
        loadTrackDetails(resolved)
        fetchOnlineTrackExtras(song)
        _playerState.update {
            it.copy(
                phase = PlaybackPhase.BUFFERING,
                positionMs = 0L,
                positionAnchorElapsedMs = SystemClock.elapsedRealtime(),
                durationMs = resolved.durationMs,
                error = null,
                errorMessage = null,
            )
        }
        activeController.seekToDefaultPosition(index)
        activeController.prepare()
        if (onlineQueuePlayWhenResolved) {
            playWithFade(activeController)
            // 暂停态换曲不算一次播放（与普通换曲分支保持一致）。
            recordPlayStart(resolved)
        } else {
            activeController.pause()
        }
        syncControllerState()
        prefetchNextOnlineQueueTrack()
    }

    private fun onOnlineQueueResolutionFailed(song: LxMusicSong) {
        val trackId = onlineTrackId(song)
        onlineQueueResolving.remove(trackId)
        if (_playerState.value.currentTrack?.id != trackId) return
        val message = app.getString(R.string.playback_error_resolve_failed)
        _playerState.update {
            it.copy(
                phase = PlaybackPhase.ERROR,
                isPlaying = false,
                playWhenReady = false,
                error = PlaybackError(
                    type = PlaybackErrorType.LINK_EXPIRED,
                    message = message,
                    retryable = true,
                ),
                errorMessage = message,
            )
        }
    }

    private fun mediaItemIndexOf(activeController: MediaController, mediaId: String): Int {
        for (index in 0 until activeController.mediaItemCount) {
            if (activeController.getMediaItemAt(index).mediaId == mediaId) return index
        }
        return -1
    }


    /** 试听前的播放条状态：解析失败时还原用。 */
    private var beforePreviewState: PlayerUiState? = null
    /** 试听前的真实队列：解析失败要一起还原，否则内部 queueTracks 会和播放器队列脱节。 */
    private var beforePreviewQueue: List<Track>? = null
    private var beforePreviewOnlineSongs: List<LxMusicSong>? = null

    /** 重新统计缓存条目（进入缓存页 / 缓存变化后调用）。 */
    fun refreshPreviewCacheItems() =
        viewModelScope.launch(Dispatchers.IO) {
            _previewCacheItems.value = buildPreviewCacheItems()
        }

    /** 读 SimpleCache 会碰磁盘索引，统一在 IO 线程算完再提交。 */
    private fun buildPreviewCacheItems(): List<PreviewCacheItem> =
        previewCacheRegistry.entries().mapNotNull { entry ->
            val bytes = PlaybackCache.cachedBytes(app, entry.cacheKey)
            if (bytes <= 0L) return@mapNotNull null
            PreviewCacheItem(
                entry = entry,
                cachedBytes = bytes,
            )
        }

    /**
     * 试听流地址解析失败：撤掉解析加载圈并还原试听前的播放条
     * （例如之前正在播的本地歌曲），避免留下一条点不动的“空歌”。
     */
    fun previewResolveFailed(@Suppress("UNUSED_PARAMETER") song: LxMusicSong) {
        // 链接失效的 banner 重试也会走到这里；再失败要给回一个可重试的 banner，
        // 否则界面会停在“暂停且没有任何提示”，用户只能退出播放页。
        val wasRetry = retryTrackId != null
        retryPositionMs = null
        retryTrackId = null
        // 解析失败时把这首还没回来的封面/歌词/大小探测一起取消；
        // 否则它们会在用户已经回到上一首之后继续打网络、晚到的结果还要被丢弃。
        onlineExtrasJob?.cancel()
        onlineExtrasTrackId?.let(onlineExtrasInFlight::remove)
        onlineExtrasTrackId = null
        sizeProbeJob?.cancel()
        _playerState.update { state ->
            val base = beforePreviewState ?: state
            val retryError = if (wasRetry) {
                PlaybackError(
                    type = PlaybackErrorType.LINK_EXPIRED,
                    message = app.getString(R.string.playback_error_link_expired),
                    retryable = true,
                )
            } else {
                null
            }
            base.copy(
                // 还原到试听前的真实播放状态；不能留下 RESOLVING 让加载圈一直转。
                phase = when {
                    retryError != null -> PlaybackPhase.ERROR
                    base.currentTrack == null -> PlaybackPhase.IDLE
                    base.isPlaying -> PlaybackPhase.PLAYING
                    else -> PlaybackPhase.PAUSED
                },
                error = retryError,
                errorMessage = retryError?.message,
            )
        }
        beforePreviewState = null
        // 队列也要还原：解析失败后播放器还在放上一首，内部队列不能停在这次没播成的歌上。
        beforePreviewQueue?.let { previous ->
            queueTracks = previous
            beforePreviewQueue = null
        }
        beforePreviewOnlineSongs?.let { previous ->
            onlineQueueSongs = previous
            beforePreviewOnlineSongs = null
        }
        syncControllerState()
    }

    fun removePreviewCacheItem(entry: PreviewCacheEntry) {
        viewModelScope.launch(Dispatchers.IO) {
            PlaybackCache.remove(app, entry.cacheKey)
            previewCacheRegistry.remove(entry.url)
            _previewCacheItems.value = buildPreviewCacheItems()
        }
    }

    fun clearPreviewCacheItems() {
        viewModelScope.launch(Dispatchers.IO) {
            PlaybackCache.clear(app)
            previewCacheRegistry.clear()
            _previewCacheItems.value = emptyList()
        }
    }

    /**
     * 试听第一步：不等解析，先让播放条与播放页立即显示该歌曲
     * （phase=RESOLVING 时播放键暂不可用），解析完成后由
     * [playOnlineTrack] 开始流式播放。
     *
     * 返回 false 表示这次点击已被消费（同一首的暂停/继续/重试），
     * 调用方不要再去解析直链。
     */
    fun playOnlineTrackPending(song: LxMusicSong): Boolean =
        playOnlineTrackPending(song, null)

    /**
     * 带队列版本：从歌单点歌时队列一次装进整份歌单，
     * 播放页的“下一首 / 上一首”因此能在歌单内切换。
     */
    fun playOnlineTrackPending(
        song: LxMusicSong,
        queueSongs: List<LxMusicSong>?,
    ): Boolean {
        val track = onlinePreviewTrack(song)
        val current = _playerState.value.currentTrack
        if (current?.id == track.id) {
            when (_playerState.value.phase) {
                // 同一首再点 = 暂停/继续，不重新解析、不重播。
                PlaybackPhase.RESOLVING -> Unit
                PlaybackPhase.ERROR -> retryPlayback()
                else -> togglePlayPause()
            }
            return false
        }
        val sourceSongs = queueSongs.orEmpty().ifEmpty { listOf(song) }
        val tracks = sourceSongs.map { onlinePreviewTrack(it) }
        val pendingTrack = tracks.firstOrNull { it.id == track.id } ?: track
        // 换了另一首：之前链接失效留下的续播位置不能串到新歌上。
        retryPositionMs = null
        retryTrackId = null
        beforePreviewState = _playerState.value
        beforePreviewQueue = queueTracks
        beforePreviewOnlineSongs = onlineQueueSongs
        onlineQueueSongs = sourceSongs
        queueTracks = tracks
        _playerState.update {
            it.copy(
                currentTrack = pendingTrack,
                queue = tracks,
                positionMs = 0L,
                positionAnchorElapsedMs = SystemClock.elapsedRealtime(),
                durationMs = pendingTrack.durationMs,
                bufferedPositionMs = 0L,
                bufferedCacheBytes = 0L,
                bufferedCachePercent = null,
                phase = PlaybackPhase.RESOLVING,
                error = null,
                errorMessage = null,
            )
        }
        loadTrackDetails(pendingTrack)
        fetchOnlineTrackExtras(song)
        return true
    }

    /**
     * 播放失败分类。Media3 的 InvalidResponseCodeException 是包内可见，
     * 拿不到 responseCode 字段，只能从 cause 链的 "Response code: 403" 里取。
     */
    private fun classifyPlaybackError(error: PlaybackException): PlaybackError {
        val status = httpStatusOf(error)
        val linkExpired = status in setOf(403, 404, 410)
        val network = !linkExpired && error.errorCode in setOf(
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
        )
        val decode = error.errorCode in setOf(
            PlaybackException.ERROR_CODE_DECODING_FAILED,
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
        )
        // 断网时 seek 到未缓存区间，FLAC 解析器可能先报 malformed，
        // 这本质是网络问题而不是坏文件：在线曲目在无网时统一归为可重试的 NETWORK。
        val offlineOnlineTrack = !hasNetwork() &&
            _playerState.value.currentTrack?.cacheKey != null
        val type = when {
            linkExpired -> PlaybackErrorType.LINK_EXPIRED
            offlineOnlineTrack -> PlaybackErrorType.NETWORK
            network -> PlaybackErrorType.NETWORK
            decode -> PlaybackErrorType.DECODE
            else -> PlaybackErrorType.UNKNOWN
        }
        val messageRes = when (type) {
            PlaybackErrorType.LINK_EXPIRED -> R.string.playback_error_link_expired
            PlaybackErrorType.NETWORK -> R.string.playback_error_network
            PlaybackErrorType.DECODE -> R.string.playback_error_decode
            PlaybackErrorType.UNKNOWN -> R.string.playback_error_unknown
        }
        return PlaybackError(
            type = type,
            message = app.getString(messageRes),
            retryable = type != PlaybackErrorType.DECODE,
        )
    }

    private fun httpStatusOf(error: Throwable): Int? {
        val text = buildString {
            var current: Throwable? = error
            while (current != null) {
                append(current.message.orEmpty())
                append(' ')
                current = current.cause
            }
        }
        return Regex("""(?i)response code:?\s*(\d{3})""")
            .find(text)
            ?.groupValues
            ?.getOrNull(1)
            ?.toIntOrNull()
    }

    private fun hasNetwork(): Boolean {
        val manager = app.getSystemService(Context.CONNECTIVITY_SERVICE)
            as? ConnectivityManager ?: return true
        val network = manager.activeNetwork ?: return false
        val capabilities = manager.getNetworkCapabilities(network) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    /**
     * 错误 banner 的重试：
     * - 网络类：原地 prepare + play，保留当前播放位置；
     * - 直链过期：把歌曲交给宿主重新解析，成功后 seek 回原位置。
     */
    fun retryPlayback() {
        val error = _playerState.value.error ?: return
        if (!error.retryable) return
        val activeController = controller ?: return
        if (activeController.mediaItemCount == 0) return
        // 歌单队列切歌时解析失败：这条媒体项还没有直链，原地再来一次解析。
        val pendingSong = onlineSongFor(_playerState.value.currentTrack?.id)
        if (pendingSong != null && !onlineItemHasUrl(activeController.currentMediaItem)) {
            _playerState.update {
                it.copy(
                    phase = PlaybackPhase.RESOLVING,
                    error = null,
                    errorMessage = null,
                )
            }
            requestOnlineQueueResolution(pendingSong, speculative = false)
            return
        }
        if (error.type == PlaybackErrorType.LINK_EXPIRED) {
            val cacheKey = activeController.currentMediaItem
                ?.localConfiguration
                ?.customCacheKey
            val record = OnlinePlaybackRegistry.find(cacheKey)
            if (record != null) {
                retryPositionMs = activeController.currentPosition.coerceAtLeast(0L)
                retryTrackId = record.trackId
                OnlinePlaybackRegistry.invalidateUrl(cacheKey)
                _playerState.update {
                    it.copy(
                        phase = PlaybackPhase.RESOLVING,
                        error = null,
                        errorMessage = null,
                    )
                }
                // 宿主收到后走一次正常的 previewSong 解析；这里不直接依赖下载 VM。
                _retryOnlinePlayback.tryEmit(record.toLxMusicSong())
                return
            }
        }
        _playerState.update {
            it.copy(
                phase = PlaybackPhase.BUFFERING,
                error = null,
                errorMessage = null,
            )
        }
        activeController.prepare()
        playWithFade(activeController)
    }

    fun dismissPlaybackError() {
        _playerState.update { it.copy(error = null, errorMessage = null) }
        syncControllerState()
    }

    /**
     * 播放页可见时才轮询缓存进度：500ms 一次，读 SimpleCache 在 IO 线程，
     * 离开页面立刻停，避免后台无意义地读磁盘索引。
     */
    fun setCacheProgressVisible(visible: Boolean) {
        cacheProgressPageVisible = visible
        updateCacheProgressPolling()
    }

    /** 只控制界面采样；后台听歌、统计、队列切歌和睡眠定时器继续运行。 */
    fun setPlaybackUiActive(active: Boolean) {
        if (playbackUiActive == active) return
        playbackUiActive = active
        if (active) syncControllerState()
        updateCacheProgressPolling()
    }

    private fun updateCacheProgressPolling() {
        val visible = playbackUiActive && cacheProgressPageVisible
        cacheProgressVisible = visible
        if (!visible) {
            cacheProgressJob?.cancel()
            cacheProgressJob = null
            _playerState.update {
                it.copy(bufferedCacheBytes = 0L, bufferedCachePercent = null)
            }
            return
        }
        if (cacheProgressJob?.isActive == true) return
        cacheProgressJob = viewModelScope.launch {
            while (isActive && cacheProgressVisible) {
                // MediaController 只能在主线程读；磁盘统计再切到 IO。
                val cacheKey = controller?.currentMediaItem
                    ?.localConfiguration
                    ?.customCacheKey
                if (cacheKey == null) {
                    _playerState.update {
                        it.copy(bufferedCacheBytes = 0L, bufferedCachePercent = null)
                    }
                } else {
                    val total = OnlinePlaybackRegistry.find(cacheKey)
                        ?.contentLengthBytes ?: -1L
                    val bytes = withContext(Dispatchers.IO) {
                        PlaybackCache.cachedBytes(app, cacheKey, total)
                    }
                    val percent = if (total > 0L) {
                        ((bytes * 100L) / total).toInt().coerceIn(0, 100)
                    } else {
                        null
                    }
                    _playerState.update {
                        it.copy(
                            bufferedCacheBytes = bytes,
                            bufferedCachePercent = percent,
                        )
                    }
                }
                delay(CACHE_PROGRESS_POLL_MS)
            }
        }
    }

    private fun OnlinePlaybackRecord.toLxMusicSong(): LxMusicSong = LxMusicSong(
        id = songId,
        sourceKey = sourceKey,
        sourceName = "在线音乐",
        title = title,
        artist = artist,
        album = album,
        durationMs = declaredDurationMs,
        coverUrl = coverUrl,
        rawJson = rawJson,
    )

    private fun startOnlineSizeProbe(song: LxMusicSong, url: String, cacheKey: String) {
        sizeProbeJob?.cancel()
        sizeProbeJob = viewModelScope.launch {
            val total = withTimeoutOrNull(METADATA_FETCH_TIMEOUT_MS) {
                withContext(Dispatchers.IO) {
                    probeContentLength(url, song.sourceKey)
                }
            } ?: return@launch
            OnlinePlaybackRegistry.recordContentLength(cacheKey, total, url)
            android.util.Log.i(
                "QYOnlineExtras",
                "size probe song=${song.sourceKey}:${song.id} total=${total}B",
            )
        }
    }

    private fun probeContentLength(url: String, sourceKey: String): Long? {
        val connection = runCatching {
            URL(url).openConnection() as HttpURLConnection
        }.getOrNull() ?: return null
        return try {
            connection.connectTimeout = METADATA_FETCH_TIMEOUT_MS.toInt()
            connection.readTimeout = METADATA_FETCH_TIMEOUT_MS.toInt()
            connection.requestMethod = "GET"
            // 只取 1 字节：支持 Range 的服务器会用 Content-Range 返回总长度，
            // 不支持时退回 Content-Length，也不会真的把整首拉下来。
            connection.setRequestProperty("Range", "bytes=0-0")
            connection.setRequestProperty("User-Agent", OnlineRequestHeaders.USER_AGENT)
            OnlineRequestHeaders.refererFor(sourceKey)?.let { referer ->
                connection.setRequestProperty("Referer", referer)
            }
            connection.setRequestProperty("Accept", "*/*")
            if (connection.responseCode !in 200..299) return null
            parseTotalBytes(connection.headerFields)
        } catch (error: Exception) {
            null
        } finally {
            runCatching { connection.disconnect() }
        }
    }

    private fun parseTotalBytes(headers: Map<String, List<String>>?): Long? {
        if (headers == null) return null
        fun value(name: String): String? = headers.entries
            .firstOrNull { it.key?.equals(name, ignoreCase = true) == true }
            ?.value
            ?.firstOrNull()

        val totalFromRange = value("Content-Range")
            ?.substringAfterLast('/', "")
            ?.trim()
            ?.toLongOrNull()
            ?.takeIf { it > 0L }
        if (totalFromRange != null) return totalFromRange
        return value("Content-Length")
            ?.trim()
            ?.toLongOrNull()
            ?.takeIf { it > 0L }
    }

    private fun onlinePreviewTrack(song: LxMusicSong, quality: String? = null): Track = Track(
        id = ONLINE_TRACK_ID_PREFIX + song.sourceKey + ":" + song.id,
        uri = Uri.EMPTY,
        title = song.title,
        artist = song.artist,
        album = song.album,
        durationMs = song.durationMs,
        folderName = "在线音乐",
        relativePath = "",
        lyricUri = null,
        quality = QUALITY_STANDARD,
        cacheKey = quality?.let {
            OnlinePlaybackRegistry.cacheKey(song.sourceKey, song.id, it)
        },
    )


    fun playTrack(track: Track, queue: List<Track> = _tracks.value) {
        if (queue.isEmpty()) return
        cancelClipPlayback()
        _coverFlightTick.tryEmit(Unit)
        val activeController = controller
        if (activeController == null) {
            pendingPlayback = track to queue
            return
        }
        playTrack(activeController, track, queue)
    }

    private fun playTrack(
        activeController: MediaController,
        track: Track,
        queue: List<Track>,
    ) {
        playbackRestoreAttempted = true
        val index = queue.indexOfFirst { it.id == track.id }.coerceAtLeast(0)
        queueTracks = queue
        // 播本地曲目 / 片段：在线歌单队列作废，别让后续切歌误用旧的在线歌曲映射。
        if (!track.id.startsWith(ONLINE_TRACK_ID_PREFIX)) {
            onlineQueueSongs = emptyList()
            onlineQueueResolving.clear()
        }
        _playerState.update {
            it.copy(
                connected = true,
                positionMs = 0L,
                positionAnchorElapsedMs = SystemClock.elapsedRealtime(),
                durationMs = track.durationMs,
                bufferedPositionMs = 0L,
                bufferedCacheBytes = 0L,
                bufferedCachePercent = null,
                queue = queue,
                playWhenReady = true,
                phase = PlaybackPhase.BUFFERING,
                error = null,
                errorMessage = null,
            )
        }
        loadTrackDetails(track)
        ensureS3DownloadIfNeeded(track)
        val activeS3Key = track.cacheKey?.takeIf { S3PlaybackRegistry.isS3CacheKey(it) }
        viewModelScope.launch(Dispatchers.IO) {
            S3StreamCache.setActivePlaybackKey(app, activeS3Key)
        }
        activeController.setMediaItems(queue.map(::toMediaItem), index, 0L)
        activeController.prepare()
        playWithFade(activeController)
        syncControllerState()
        persistPlaybackMemory(force = true)
    }

    fun togglePlayPause() {
        // 片段轨道上暂停 / 继续不打断片段模式，否则续播会越过片段终点。
        if (activeClipForCurrent() == null) cancelClipPlayback()
        val activeController = controller ?: return
        if (activeController.mediaItemCount == 0) {
            _tracks.value.firstOrNull()?.let(::playTrack)
            return
        }
        // 用 playWhenReady 而不是 isPlaying：缓冲中 isPlaying 可能暂时为 false，
        // 但图标显示的是“暂停”，此时点一下应该真的暂停，而不是再 play 一次。
        if (activeController.isPlaying || activeController.playWhenReady) {
            pauseWithFade(activeController)
        } else {
            playWithFade(activeController)
        }
    }

    private fun playWithFade(activeController: MediaController) {
        playbackFadeJob?.cancel()
        if (!settings.value.playbackFadeEnabled) {
            setPlaybackVolume(activeController, 1f)
            activeController.play()
            return
        }
        playbackFadeJob = viewModelScope.launch {
            setPlaybackVolume(activeController, 0f)
            activeController.play()
            fadePlaybackVolume(
                activeController = activeController,
                from = 0f,
                to = 1f,
            )
        }
    }

    private fun pauseWithFade(activeController: MediaController) {
        playbackFadeJob?.cancel()
        if (!settings.value.playbackFadeEnabled) {
            setPlaybackVolume(activeController, 1f)
            activeController.pause()
            return
        }
        playbackFadeJob = viewModelScope.launch {
            val from = playbackVolume.coerceIn(0f, 1f)
            if (from > PLAYBACK_FADE_MIN_VOLUME) {
                fadePlaybackVolume(
                    activeController = activeController,
                    from = from,
                    to = 0f,
                )
            }
            setPlaybackVolume(activeController, 0f)
            activeController.pause()
        }
    }

    private suspend fun fadePlaybackVolume(
        activeController: MediaController,
        from: Float,
        to: Float,
    ) {
        repeat(PLAYBACK_FADE_STEPS) { index ->
            val fraction = (index + 1).toFloat() / PLAYBACK_FADE_STEPS
            val eased = fraction * fraction * (3f - 2f * fraction)
            setPlaybackVolume(
                activeController,
                from + (to - from) * eased,
            )
            if (index < PLAYBACK_FADE_STEPS - 1) {
                delay(PLAYBACK_FADE_STEP_MS)
            }
        }
    }

    private fun setPlaybackVolume(
        activeController: MediaController,
        volume: Float,
    ) {
        val normalized = volume.coerceIn(0f, 1f)
        playbackVolume = normalized
        runCatching { activeController.volume = normalized }
    }

    fun playPrevious() {
        val activeController = controller ?: return
        // 片段模式下在片段队列内切换，保持片段播放状态（换曲分支会定位到片段起点）
        if (activeClipForCurrent() != null) {
            if (activeController.hasPreviousMediaItem()) {
                activeController.seekToPreviousMediaItem()
            } else {
                // 已是第一个片段：回到当前片段起点重新播放
                activeClipForCurrent()?.let { activeController.seekTo(it.startMs) }
            }
            return
        }
        cancelClipPlayback()
        if (activeController.hasPreviousMediaItem()) {
            // 点击上一首始终直接切歌，不再"超过 3 秒先回本曲开头"
            activeController.seekToPreviousMediaItem()
        } else {
            // 已是队列第一首：没有上一首可切，回到本曲开头重新播
            activeController.seekTo(0L)
        }
    }

    fun playNext() {
        val activeController = controller ?: return
        // 片段模式下在片段队列内切换，保持片段播放状态
        if (activeClipForCurrent() != null) {
            if (activeController.hasNextMediaItem()) {
                activeController.seekToNextMediaItem()
            }
            return
        }
        cancelClipPlayback()
        if (activeController.hasNextMediaItem()) {
            activeController.seekToNextMediaItem()
        } else if (activeController.mediaItemCount > 0) {
            // 最后一首按下一首：顺序模式下绕回列表开头，与
            // "播完最后一首自动回到第一首重播"的行为保持一致
            activeController.seekToDefaultPosition(0)
        }
    }

    /**
     * 整个列表从头播放；[shuffle] 为 true 时打开随机模式并从随机一首开始。
     */
    fun playAllTracks(tracks: List<Track>, shuffle: Boolean) {
        if (tracks.isEmpty()) return
        val startIndex = if (shuffle) Random.nextInt(tracks.size) else 0
        playTrack(tracks[startIndex], tracks)
        val activeController = controller ?: return
        runCatching {
            activeController.shuffleModeEnabled = shuffle
            activeController.repeatMode = if (shuffle) {
                Player.REPEAT_MODE_ALL
            } else {
                Player.REPEAT_MODE_OFF
            }
        }
        syncControllerState()
    }

    /** 顺序播放 → 单曲循环 → 随机播放 → 顺序播放。 */
    fun cyclePlaybackMode() {
        val activeController = controller ?: return
        val next = playbackModeOf(
            repeatMode = activeController.repeatMode,
            shuffleEnabled = activeController.shuffleModeEnabled,
        ).next()
        activeController.shuffleModeEnabled = next == PlaybackMode.SHUFFLE
        activeController.repeatMode = when (next) {
            PlaybackMode.SEQUENTIAL -> Player.REPEAT_MODE_OFF
            PlaybackMode.REPEAT_ONE -> Player.REPEAT_MODE_ONE
            // 随机播放内部用列表循环，保证打乱后不会播到一半就停。
            PlaybackMode.SHUFFLE -> Player.REPEAT_MODE_ALL
        }
        syncControllerState()
    }

    fun setPlaybackSpeed(speed: Float) {
        val activeController = controller ?: return
        val snapped = snapPlaybackSpeed(speed)
        // 以本地记录的目标值为准拼参数：MediaController 回读的 playbackParameters
        // 可能是上一次的旧值（命令是异步下发的），拿它当基准会把另一半设置冲掉。
        val pitchFactor = pitchFactorOfSemitones(settings.value.playbackPitchSemitones)
        _playerState.update { it.copy(speed = snapped) }
        runCatching { activeController.playbackParameters = PlaybackParameters(snapped, pitchFactor) }
        // 记下来，下次启动继续用这个倍速。
        settingsStore.setPlaybackSpeed(snapped)
    }

    fun setPlaybackPitchSemitones(semitones: Float) {
        val activeController = controller ?: return
        val clamped = semitones.coerceIn(MIN_PITCH_SEMITONES, MAX_PITCH_SEMITONES)
        val speed = snapPlaybackSpeed(settings.value.playbackSpeed)
        _playerState.update { it.copy(pitch = pitchFactorOfSemitones(clamped)) }
        runCatching {
            activeController.playbackParameters =
                PlaybackParameters(speed, pitchFactorOfSemitones(clamped))
        }
        settingsStore.setPlaybackPitchSemitones(clamped)
    }

    fun startKaraokeRecording() {
        karaokeRecorder.start(karaokePlayer.state.value.audioSessionId)
    }

    fun finishKaraokeRecording() {
        karaokeRecorder.stop()
    }

    fun discardKaraokeRecording() {
        karaokeRecorder.discard()
    }

    fun updateKaraokeDraft(project: KaraokeEditProject) {
        _karaokeDraft.value = project
    }

    fun saveKaraokeDraft(
        project: KaraokeEditProject,
        onSaved: () -> Unit = {},
    ) {
        if (karaokeDraftSaveJob?.isActive == true) return
        val updated = project.copy(updatedAtMs = System.currentTimeMillis())
        _karaokeDraft.value = updated
        karaokeDraftSaveJob = viewModelScope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    karaokeDraftStore.save(updated) to karaokeDraftStore.loadAll()
                }
            }.onSuccess { (saved, drafts) ->
                _karaokeDraft.value = saved
                _karaokeDrafts.value = drafts
                _karaokePublishState.value = KaraokePublishState(message = "草稿已保存")
                onSaved()
            }.onFailure { error ->
                _karaokePublishState.value = KaraokePublishState(
                    message = error.message ?: error.javaClass.simpleName,
                    isError = true,
                )
            }
        }
    }

    fun loadKaraokeDraft(draftId: String): KaraokeEditProject? {
        val loaded = karaokeDraftStore.load(draftId) ?: return null
        karaokePreviewPlayer.resetPosition()
        _karaokeDraft.value = loaded
        _karaokePublishState.value = KaraokePublishState()
        return loaded
    }

    fun deleteKaraokeDrafts(draftIds: Set<String>) {
        val ids = draftIds.filter(String::isNotBlank).toSet()
        if (ids.isEmpty()) return
        val activeDraftId = _karaokeDraft.value?.draftId
        if (activeDraftId != null && activeDraftId in ids) {
            karaokePreviewPlayer.pause()
            karaokePlayer.stopAndClear()
            _karaokeDraft.value = null
            _karaokePublishState.value = KaraokePublishState()
        }
        _karaokeDrafts.update { drafts ->
            drafts.filterNot { it.draftId in ids }
        }
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                karaokeDraftStore.delete(ids)
            }
        }
    }

    fun discardKaraokeDraft() {
        val draftId = _karaokeDraft.value?.draftId
        karaokePreviewPlayer.pause()
        _karaokeDraft.value = null
        _karaokePublishState.value = KaraokePublishState()
        if (draftId.isNullOrBlank()) return
        _karaokeDrafts.update { drafts ->
            drafts.filterNot { it.draftId == draftId }
        }
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                karaokeDraftStore.delete(setOf(draftId))
            }
        }
    }

    private suspend fun refreshKaraokeDrafts() {
        _karaokeDrafts.value = withContext(Dispatchers.IO) {
            karaokeDraftStore.loadAll()
        }
    }

    fun startKaraokePreview(project: KaraokeEditProject) {
        karaokePreviewPlayer.start(project)
    }

    fun pauseKaraokePreview() {
        karaokePreviewPlayer.pause()
    }

    fun seekKaraokePreview(
        project: KaraokeEditProject,
        positionMs: Long,
    ) {
        _karaokeDraft.value = project
        karaokePreviewPlayer.seekTo(project, positionMs)
    }

    fun updateKaraokePreview(
        project: KaraokeEditProject,
        restart: Boolean,
    ) {
        _karaokeDraft.value = project
        karaokePreviewPlayer.update(project, restart)
    }

    fun publishKaraoke(project: KaraokeEditProject) {
        if (_karaokePublishState.value.isPublishing) return
        _karaokeDraft.value = project
        _karaokePublishState.value = KaraokePublishState(isPublishing = true)
        val keepDraft = settings.value.keepKaraokeDraftAfterPublish
        val outputTreeUri = settings.value.karaokeOutputTreeUri
        viewModelScope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    val saved = if (keepDraft) {
                        karaokeDraftStore.save(
                            project.copy(updatedAtMs = System.currentTimeMillis()),
                        )
                    } else {
                        project.draftId
                            .takeIf(String::isNotBlank)
                            ?.let { draftId ->
                                karaokeDraftStore.delete(setOf(draftId))
                            }
                        null
                    }
                    val publishedPath = karaokeMixExporter.publish(
                        project = saved ?: project,
                        outputTreeUri = outputTreeUri,
                    )
                    PublishResult(
                        publishedPath = publishedPath,
                        savedDraft = saved,
                        drafts = karaokeDraftStore.loadAll(),
                    )
                }
            }.onSuccess { result ->
                if (result.savedDraft == null) {
                    _karaokeDraft.value = null
                } else {
                    _karaokeDraft.value = result.savedDraft
                }
                _karaokeDrafts.value = result.drafts
                _karaokePublishState.value = KaraokePublishState(
                    message = "已生成到 Music/QYMusic",
                    publishedPath = result.publishedPath,
                )
            }.onFailure { error ->
                _karaokePublishState.value = KaraokePublishState(
                    message = error.message ?: error.javaClass.simpleName,
                    isError = true,
                )
            }
        }
    }

    fun startKaraokePlayback(track: Track) {
        controller?.let { activeController ->
            playbackFadeJob?.cancel()
            setPlaybackVolume(activeController, 1f)
            activeController.pause()
        }
        karaokePlayer.start(track)
    }

    fun prepareKaraokePlayback(track: Track) {
        controller?.let { activeController ->
            playbackFadeJob?.cancel()
            setPlaybackVolume(activeController, 1f)
            activeController.pause()
        }
        karaokePlayer.start(track, autoPlay = false)
    }

    fun loadKaraokeTrackDetails(track: Track) {
        loadTrackDetails(track)
    }

    fun stopKaraokePlayback() {
        karaokePlayer.stopAndClear()
    }

    fun toggleKaraokePlayPause() {
        karaokePlayer.togglePlayPause()
    }

    fun seekKaraoke(positionMs: Long) {
        karaokePlayer.seekTo(positionMs)
    }

    fun setKaraokeVocalSplitMode(mode: VocalSplitMode) {
        karaokePlayer.setVocalSplitMode(mode)
    }

    fun setKaraokePitchSemitones(semitones: Float) {
        karaokePlayer.setPitchSemitones(semitones)
    }

    fun setKaraokeSpeed(speed: Float) {
        karaokePlayer.setPlaybackSpeed(speed)
    }

    fun setPlaybackFadeEnabled(enabled: Boolean) {
        settingsStore.setPlaybackFadeEnabled(enabled)
        if (!enabled) {
            playbackFadeJob?.cancel()
            controller?.let { setPlaybackVolume(it, 1f) }
        }
    }

    fun setAutoPlayOnLaunch(enabled: Boolean) {
        settingsStore.setAutoPlayOnLaunch(enabled)
    }

    fun setKeepKaraokeDraftAfterPublish(enabled: Boolean) {
        settingsStore.setKeepKaraokeDraftAfterPublish(enabled)
    }

    fun setKaraokeOutputTreeUri(uri: String?) {
        settingsStore.setKaraokeOutputTreeUri(uri)
    }

    fun setDownloadDirTreeUri(uri: String?) {
        settingsStore.setDownloadDirTreeUri(uri)
    }

    fun setRescanOnLaunch(enabled: Boolean) {
        settingsStore.setRescanOnLaunch(enabled)
    }

    fun setLaunchScanTiming(timing: LaunchScanTiming) {
        settingsStore.setLaunchScanTiming(timing)
    }

    /**
     * 切换「原声 / 仅人声 / 仅伴奏」。
     * 处理器实例在播放服务里，这里改的是同一个对象，播放中切换立即生效。
     */
    fun setVocalSplitMode(mode: VocalSplitMode) {
        if (_vocalSplitMode.value == mode) return
        VocalSplitController.processor.mode = mode
        _vocalSplitMode.value = mode
    }

    /** 循环声道：开启 / 关闭。 */
    fun setRotationEnabled(enabled: Boolean) {
        updateRotation { it.copy(enabled = enabled) }
    }

    /** 循环声道转速：每秒转多少圈。 */
    fun setRotationSpeed(revolutionsPerSecond: Float) {
        updateRotation {
            it.copy(
                revolutionsPerSecond = revolutionsPerSecond.coerceIn(
                    RotationUiState.MIN_REVOLUTIONS_PER_SECOND,
                    RotationUiState.MAX_REVOLUTIONS_PER_SECOND,
                ),
            )
        }
    }

    /** 循环声道方向：true = 顺时针（左→右），false = 逆时针。 */
    fun setRotationClockwise(clockwise: Boolean) {
        updateRotation { it.copy(clockwise = clockwise) }
    }

    private fun updateRotation(transform: (RotationUiState) -> RotationUiState) {
        val updated = transform(_rotationState.value)
        if (updated == _rotationState.value) return
        RotatingChannelController.processor.state = updated
        _rotationState.value = updated
    }

    // ---- 声道效果（平衡/展宽/交叉馈送/单声道）：与 8D 环绕同族的 PCM 效果 ----

    /** 声道平衡：-1 左偏 .. +1 右偏。 */
    fun setChannelPan(pan: Float) {
        updateChannelEffects { it.copy(pan = pan) }
    }

    /** 立体声展宽：0 收拢 .. 2 最大展宽，1 = 原声。 */
    fun setStereoWidth(width: Float) {
        updateChannelEffects { it.copy(stereoWidth = width) }
    }

    /** 耳机交叉馈送强度：0 关闭 .. 1 满档。 */
    fun setCrossfeedStrength(strength: Float) {
        updateChannelEffects { it.copy(crossfeedStrength = strength) }
    }

    /** 单声道输出开关。 */
    fun setMonoEnabled(enabled: Boolean) {
        updateChannelEffects { it.copy(monoEnabled = enabled) }
    }

    private fun updateChannelEffects(transform: (ChannelEffectsState) -> ChannelEffectsState) {
        ChannelEffectsController.update(transform)
        _channelEffectsState.value = ChannelEffectsController.state
    }

    // ---- 混响自定义层 ----

    /** 开关混响高级参数层；开启后滑条覆盖混响预设的烘焙值。 */
    fun setReverbCustomEnabled(enabled: Boolean) {
        equalizerController.setReverbCustomEnabled(enabled)
    }

    /** 更新混响高级参数（UI 改任一滑条后传回完整副本）。 */
    fun setReverbAdvanced(advanced: ReverbAdvanced) {
        equalizerController.setReverbAdvanced(advanced)
    }

    /** 倒计时到点后自动暂停播放。 */
    fun startSleepTimer(minutes: Int) {
        if (minutes <= 0) {
            cancelSleepTimer()
            return
        }
        sleepTimerJob?.cancel()
        pauseWhenTrackEnds = false
        var remainingMs = minutes * 60_000L
        _sleepTimer.value = SleepTimerState(SleepTimerMode.TIMER, remainingMs)
        sleepTimerJob = viewModelScope.launch {
            while (remainingMs > 0L) {
                delay(1_000L)
                remainingMs = (remainingMs - 1_000L).coerceAtLeast(0L)
                _sleepTimer.value = SleepTimerState(SleepTimerMode.TIMER, remainingMs)
            }
            controller?.let(::pauseWithFade)
            _sleepTimer.value = SleepTimerState()
        }
    }

    /** 当前这首播完就暂停。 */
    fun startSleepTimerAtTrackEnd() {
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        pauseWhenTrackEnds = true
        _sleepTimer.value = SleepTimerState(SleepTimerMode.END_OF_TRACK)
    }

    fun cancelSleepTimer() {
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        pauseWhenTrackEnds = false
        _sleepTimer.value = SleepTimerState()
    }

    private fun consumeEndOfTrackSleepTimer() {
        if (!pauseWhenTrackEnds) return
        pauseWhenTrackEnds = false
        _sleepTimer.value = SleepTimerState()
        controller?.let(::pauseWithFade)
    }

    fun playQueueIndex(index: Int) {
        // 片段模式下播放队列就是片段列表：点选切片段不打断片段模式
        if (activeClipForCurrent() == null) cancelClipPlayback()
        val activeController = controller ?: return
        if (index !in 0 until activeController.mediaItemCount) return
        val wasCurrent = activeController.currentMediaItemIndex == index
        val track = queueTracks.getOrNull(index)
        // 歌单队列里还没解析直链的那首：先切解析态，解析完成后再起播。
        val pendingSong = track?.let { onlineSongFor(it.id) }
        if (track != null &&
            pendingSong != null &&
            !onlineItemHasUrl(activeController.getMediaItemAt(index))
        ) {
            activeController.seekToDefaultPosition(index)
            handleUnresolvedOnlineTransition(track, pendingSong)
            // 主动点队列里的歌就是要听它（与已解析曲目的 playQueueIndex 行为一致）。
            onlineQueuePlayWhenResolved = true
            return
        }
        activeController.seekToDefaultPosition(index)
        activeController.prepare()
        playWithFade(activeController)
        if (wasCurrent && track != null) {
            recordPlayStart(track)
        }
        syncControllerState()
        prefetchNextOnlineQueueTrack()
    }

    /** 拖动排序播放队列，不会打断当前播放。 */
    fun moveQueueItem(fromIndex: Int, toIndex: Int) {
        val activeController = controller ?: return
        val itemCount = activeController.mediaItemCount
        if (fromIndex !in 0 until itemCount || toIndex !in 0 until itemCount) return
        if (fromIndex == toIndex) return
        activeController.moveMediaItem(fromIndex, toIndex)
        queueTracks = queueTracks.toMutableList().apply {
            add(toIndex, removeAt(fromIndex))
        }
        syncControllerState()
    }

    /** 把歌曲插到当前播放的下一首。 */
    fun addToQueueNext(track: Track) {
        val activeController = controller
        if (activeController == null || activeController.mediaItemCount == 0) {
            playTrack(track, _tracks.value)
            return
        }
        var currentIndex = activeController.currentMediaItemIndex
        // 正在播放的这首本身就是“当前”，不用再排一次。
        if (queueTracks.getOrNull(currentIndex)?.id == track.id) return

        // 队列里已经有这首歌时移动到下一首，避免出现重复项。
        val existingIndex = queueTracks.indexOfFirst { it.id == track.id }
        if (existingIndex >= 0) {
            activeController.removeMediaItem(existingIndex)
            if (existingIndex < currentIndex) currentIndex--
        }

        val insertIndex = (currentIndex + 1)
            .coerceIn(0, activeController.mediaItemCount)
        activeController.addMediaItem(insertIndex, toMediaItem(track))
        queueTracks = queueTracks.toMutableList().apply {
            val removed = indexOfFirst { it.id == track.id }
            if (removed >= 0) removeAt(removed)
            add(insertIndex.coerceIn(0, size), track)
        }
        syncControllerState()
    }

    fun seekTo(positionMs: Long) {
        val target = positionMs.coerceAtLeast(0L)
        val activeController = controller
        val clip = activeClipForCurrent()
        // 片段内拖动不打断片段播放；片段外拖动视为退出片段播放。
        if (clip != null) {
            if (target in clip.startMs..clip.endMs) {
                activeController?.seekTo(target)
                _playerState.update {
                    it.copy(
                        positionMs = target,
                        positionAnchorElapsedMs = SystemClock.elapsedRealtime(),
                    )
                }
            } else {
                exitClipPlayback(target)
            }
            return
        }
        cancelClipPlayback()
        activeController?.seekTo(target)
        _playerState.update {
            it.copy(
                positionMs = target,
                positionAnchorElapsedMs = SystemClock.elapsedRealtime(),
            )
        }
    }

    /** 当前正在播放的媒体项对应的片段；不是片段轨道时返回 null。 */
    private fun activeClipForCurrent(): MusicClip? {
        val mediaId = controller?.currentMediaItem?.mediaId ?: return null
        if (!mediaId.startsWith("clip:")) return null
        return activeClips.firstOrNull { "clip:" + it.id == mediaId }
    }

    /**
     * 退出片段播放：清掉片段队列，把当前项换回完整曲目并从指定位置继续播。
     * 用于拖动进度到片段范围之外、确认退出后跳转。
     */
    fun exitClipPlayback(positionMs: Long) {
        val activeController = controller ?: return
        val clip = activeClipForCurrent() ?: return
        val target = positionMs.coerceAtLeast(0L)
        cancelClipPlayback()
        val index = activeController.currentMediaItemIndex
        if (index > 0) activeController.removeMediaItems(0, index)
        val count = activeController.mediaItemCount
        if (count > 1) activeController.removeMediaItems(1, count)
        val sourceTrack = _tracks.value.firstOrNull { it.id == clip.trackId }
        if (sourceTrack != null) {
            activeController.replaceMediaItem(0, toMediaItem(sourceTrack))
            queueTracks = listOf(sourceTrack)
        }
        activeController.seekTo(target)
        activeController.prepare()
        playWithFade(activeController)
        syncControllerState()
        persistPlaybackMemory(force = true)
    }

    fun setThemeMode(mode: ThemeMode) {
        settingsStore.setThemeMode(mode)
    }

    fun setThemeColor(color: ThemeColor) {
        settingsStore.setThemeColor(color)
    }

    fun setMusicReactiveBackground(enabled: Boolean) {
        settingsStore.setMusicReactiveBackground(enabled)
    }

    fun setArtistPinned(name: String, pinned: Boolean) {
        settingsStore.setArtistPinned(name, pinned)
    }

    fun setAlbumPinned(name: String, pinned: Boolean) {
        settingsStore.setAlbumPinned(name, pinned)
    }

    fun setPlaylistPinned(playlistId: Long, pinned: Boolean) {
        settingsStore.setPlaylistPinned(playlistId, pinned)
    }

    fun setArtistViewMode(mode: CollectionViewMode) {
        settingsStore.setArtistViewMode(mode)
    }

    fun setAlbumViewMode(mode: CollectionViewMode) {
        settingsStore.setAlbumViewMode(mode)
    }

    fun setPlaylistViewMode(mode: CollectionViewMode) {
        settingsStore.setPlaylistViewMode(mode)
    }

    fun setFoldersViewMode(mode: CollectionViewMode) {
        settingsStore.setFoldersViewMode(mode)
    }

    fun setLyricAlignment(alignment: LyricAlignment) {
        settingsStore.setLyricAlignment(alignment)
    }

    fun setLyricFontScale(scale: Float) {
        settingsStore.setLyricFontScale(scale)
    }

    fun setLyricBold(bold: Boolean) {
        settingsStore.setLyricBold(bold)
    }

    fun setLyricInactiveBlur(blurDp: Float) {
        settingsStore.setLyricInactiveBlur(blurDp)
    }

    fun setLyricOffset(offsetMs: Long) {
        val trackId = _playerState.value.currentTrack?.id ?: return
        val clamped = offsetMs.coerceIn(
            -MAX_LYRIC_OFFSET_MS,
            MAX_LYRIC_OFFSET_MS,
        )
        _lyricOffsetMs.value = clamped
        // 同步进程内歌词缓存的偏移，避免重进这首歌时恢复成旧偏移。
        onlineLyricsCache[trackId]?.let { cached ->
            onlineLyricsCache[trackId] = cached.copy(offsetMs = clamped)
        }
        // 界面上的正数表示歌词提前显示，因此内部时间轴使用相反符号。
        val appliedOffsetMs = -clamped
        currentLyrics?.let { lyrics ->
            _lyricsState.value = LyricsUiState.Ready(
                lyrics.withOffset(appliedOffsetMs),
            )
        }

        if (lyricOffsetSaveTrackId == trackId) {
            lyricOffsetSaveJob?.cancel()
        }
        lyricOffsetSaveTrackId = trackId
        lyricOffsetSaveJob = viewModelScope.launch(Dispatchers.IO) {
            delay(LYRIC_OFFSET_SAVE_DEBOUNCE_MS)
            val hash = _playerState.value.currentTrack?.audioHash
            database.setLyricOffset(trackId, clamped, hash)
        }
    }

    fun setLyricCenterStartEnd(enabled: Boolean) {
        settingsStore.setLyricCenterStartEnd(enabled)
    }

    fun setLyricWordAnimationStyle(style: LyricWordAnimationStyle) {
        settingsStore.setLyricWordAnimationStyle(style)
    }

    fun setPlayerQuickActions(actions: List<PlayerQuickAction>) {
        settingsStore.setPlayerQuickActions(actions)
    }

    fun setCoverStyle(style: CoverStyle) {
        settingsStore.setCoverStyle(style)
    }

    fun setEqualizerEnabled(enabled: Boolean) {
        equalizerController.setEnabled(enabled)
    }

    fun setEqualizerBandLevel(bandIndex: Int, level: Int) {
        equalizerController.setBandLevel(bandIndex, level)
    }

    fun setEqualizerPreset(presetIndex: Int) {
        equalizerController.setPreset(presetIndex)
    }

    fun setBassStrength(strength: Int) {
        equalizerController.setBassStrength(strength)
    }

    fun setVirtualizerStrength(strength: Int) {
        equalizerController.setVirtualizerStrength(strength)
    }

    fun setLoudnessGain(gainMb: Int) {
        equalizerController.setLoudnessGain(gainMb)
    }

    fun setReverbPreset(preset: ReverbPreset) {
        equalizerController.setReverbPreset(preset)
    }

    fun setReverbLevel(level: Int) {
        equalizerController.setReverbLevel(level)
    }

    /** 套用官方音效预设；null 表示清除选中（手动自定义）。 */
    fun setSoundPreset(preset: SoundPreset?) {
        if (preset == null) {
            equalizerController.applySoundPresetSelectedOff()
        } else {
            equalizerController.applySoundPreset(preset)
        }
    }

    /**
     * 按需读取某首歌曲的内嵌封面。读取结果会缓存，未读到封面时也记录为空，
     * 避免列表滚动时反复解析同一个文件。
     */
    fun requestLibraryArtwork(track: Track) {
        val cached = _libraryArtwork.value
        if (cached.containsKey(track.id) || track.id in artworkRequests) return
        artworkRequests += track.id
        viewModelScope.launch {
            val bitmap = withContext(Dispatchers.IO) {
                artworkSemaphore.withPermit { readArtworkThumbnail(track) }
            }
            artworkRequests -= track.id
            pendingArtwork[track.id] = bitmap
            scheduleArtworkFlush()
        }
    }

    /** 最近播放的一首（折叠连续会话，跳过已删除 / 非曲库曲目）。 */
    data class RecentPlayedTrack(
        val track: Track,
        val playedAtMs: Long,
        val listenedMs: Long,
    )

    /** 最近播放列表：折叠同一首歌的连续会话，跳过已删除的曲目。 */
    fun recentPlayedTracks(limit: Int = 50): List<RecentPlayedTrack> {
        val rows = database.getRecentPlaySessions(limit * 3)
        val byId = _tracks.value.associateBy { it.id }
        val byHash = _tracks.value.mapNotNull { t -> t.audioHash?.let { it to t } }.toMap()
        val out = mutableListOf<RecentPlayedTrack>()
        val seenTracks = mutableSetOf<String>()
        for (row in rows) {
            val track = byId[row.trackId]
                ?: extractS3AudioHash(row.trackId)?.let(byHash::get)
                ?: continue
            if (track.id in seenTracks) continue
            seenTracks += track.id
            out += RecentPlayedTrack(
                track = track,
                playedAtMs = row.startedAtMs,
                listenedMs = row.listenedMs,
            )
            if (out.size >= limit) break
        }
        return out
    }

    /** 永久删除后：立即从曲库与播放队列移除该曲目（重扫稍后兜底校准）。 */
    fun removeTrackFromLibrary(trackId: String) {
        _tracks.update { list -> list.filterNot { it.id == trackId } }
        queueTracks = queueTracks.filterNot { it.id == trackId }
        _playerState.update { state ->
            state.copy(queue = state.queue.filterNot { it.id == trackId })
        }
        invalidateLibraryArtwork(trackId)
    }

    /** 标签编辑保存后清除某首歌的封面缓存，并立即重读文件里的新封面。 */
    fun invalidateLibraryArtwork(trackId: String) {
        pendingArtwork.remove(trackId)
        artworkRequests.remove(trackId)
        val updated = LinkedHashMap(_libraryArtwork.value)
        val removed = updated.remove(trackId) != null
        artworkOrder.removeAll { it == trackId }
        if (removed) {
            _libraryArtwork.value = updated
        }
        // 清掉缓存后主动重读：可见行的 LaunchedEffect 不会因数据变化再次触发，
        // 不主动请求的话新封面要等滚出屏幕再滚回来才会出现。
        _tracks.value.firstOrNull { it.id == trackId }?.let { track ->
            requestArtworkWithRetry(track)
        }
    }

    /**
     * 立即重读某首歌的内嵌封面；读不到时自动重试。
     * 标签保存刚写完文件时，SAF 写入对 MediaMetadataRetriever 可能短暂不可见，
     * 第一次读会返回 null——按 0.6s / 1.2s 递增延迟最多重试两次，
     * 重试期间别的路径读到了封面就放弃重试。
     */
    private fun requestArtworkWithRetry(track: Track, attempt: Int = 0) {
        if (track.id in artworkRequests) return
        artworkRequests += track.id
        launchArtworkRead(track, attempt)
    }

    private fun launchArtworkRead(track: Track, attempt: Int) {
        viewModelScope.launch {
            val bitmap = withContext(Dispatchers.IO) {
                artworkSemaphore.withPermit { readArtworkThumbnail(track) }
            }
            pendingArtwork[track.id] = bitmap
            scheduleArtworkFlush()
            if (bitmap != null || attempt >= 2) {
                artworkRequests -= track.id
                return@launch
            }
            delay(600L * (attempt + 1))
            when {
                // 别的路径已经读到：放弃重试
                _libraryArtwork.value[track.id] != null ||
                    pendingArtwork[track.id] != null ->
                    artworkRequests -= track.id
                track.id in artworkRequests ->
                    launchArtworkRead(track, attempt + 1)
            }
        }
    }

    fun loadComments(trackId: String) {
        if (trackId.isBlank()) {
            _trackComments.value = emptyList()
            return
        }
        val audioHash = _tracks.value.firstOrNull { it.id == trackId }?.audioHash
            ?: _playerState.value.currentTrack?.takeIf { it.id == trackId }?.audioHash
        viewModelScope.launch(Dispatchers.IO) {
            _trackComments.value = database.commentsForTrack(trackId, audioHash)
        }
    }

    fun addComment(trackId: String, text: String, emoji: String?, parentId: Long? = null) {
        val trimmed = text.trim()
        if (trackId.isBlank() || trimmed.isEmpty()) return
        val audioHash = _tracks.value.firstOrNull { it.id == trackId }?.audioHash
            ?: _playerState.value.currentTrack?.takeIf { it.id == trackId }?.audioHash
        viewModelScope.launch(Dispatchers.IO) {
            // 回复统一挂到线程的顶级评论下（对回复的回复也归到同一线程），
            // 展示与删除都按一层结构处理。
            val rootParentId = parentId?.let { target ->
                var current = _trackComments.value.firstOrNull { it.id == target }
                var guard = 0
                while (current?.parentId != null && guard++ < 32) {
                    current = _trackComments.value.firstOrNull { it.id == current?.parentId }
                }
                current?.id
            }
            database.addComment(trackId, trimmed, emoji?.takeIf(String::isNotBlank), rootParentId, audioHash)
            _trackComments.value = database.commentsForTrack(trackId, audioHash)
        }
    }

    fun deleteComment(trackId: String, commentId: Long) {
        val audioHash = _tracks.value.firstOrNull { it.id == trackId }?.audioHash
            ?: _playerState.value.currentTrack?.takeIf { it.id == trackId }?.audioHash
        viewModelScope.launch(Dispatchers.IO) {
            database.deleteComment(commentId)
            _trackComments.value = database.commentsForTrack(trackId, audioHash)
        }
    }

    fun addMusicClip(trackId: String, type: String, tag: String, startMs: Long, endMs: Long) {
        val start = startMs.coerceAtLeast(0L)
        val end = endMs.coerceAtLeast(start)
        val matchedTrack = _tracks.value.firstOrNull { it.id == trackId }
        val trackTitle = matchedTrack?.title.orEmpty()
        val id = java.util.UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        musicClipStore.upsert(
            MusicClip(
                id = id,
                trackId = trackId,
                // 名称按「歌曲名 + 起止位置」自动生成
                name = musicClipDisplayName(trackTitle, start, end),
                type = type.trim(),
                tag = tag.trim(),
                startMs = start,
                endMs = end,
                createdAtMs = now,
                syncUuid = id,
                audioHash = matchedTrack?.audioHash ?: extractS3AudioHash(trackId),
                updatedAtMs = now,
            ),
        )
        _musicClips.value = musicClipStore.all()
    }

    fun updateMusicClip(clip: MusicClip, type: String, tag: String, startMs: Long, endMs: Long) {
        val start = startMs.coerceAtLeast(0L)
        val end = endMs.coerceAtLeast(start)
        val trackTitle = _tracks.value.firstOrNull { it.id == clip.trackId }?.title.orEmpty()
        musicClipStore.upsert(
            clip.copy(
                type = type.trim(),
                tag = tag.trim(),
                startMs = start,
                endMs = end,
                name = musicClipDisplayName(trackTitle, start, end),
            ),
        )
        _musicClips.value = musicClipStore.all()
    }

    fun removeMusicClip(clipId: String) {
        musicClipStore.remove(clipId)
        _musicClips.value = musicClipStore.all()
    }

    /** 按歌曲名 / 类型 / 标签筛选片段并连播，返回命中的片段数（0 = 不播放）。 */
    fun playFilteredClips(
        query: String,
        types: List<String>,
        tags: List<String>,
        requireAll: Boolean,
    ): Int {
        val tracksById = _tracks.value.associateBy { it.id }
        val matched = _musicClips.value.filter { clip ->
            clipMatchesFilter(
                clip = clip,
                trackTitle = tracksById[clip.trackId]?.title.orEmpty(),
                query = query,
                types = types,
                tags = tags,
                requireAll = requireAll,
            )
        }
        if (matched.isEmpty()) return 0
        playClipQueue(matched, 0)
        _coverFlightTick.tryEmit(Unit)
        return matched.size
    }

    fun saveClipRule(rule: ClipPlaybackRule) {
        musicClipStore.upsertRule(rule)
        _clipRules.value = musicClipStore.allRules()
    }

    fun removeClipRule(ruleId: String) {
        musicClipStore.removeRule(ruleId)
        _clipRules.value = musicClipStore.allRules()
    }

    /**
     * 播放单个片段：缓入播放，到终点缓出暂停。
     * 片段只记住起止位置做定位播放，不裁剪、不生成新音频文件。
     * 点播时队列装进全部片段（与顺序播放一致），从点中的片段开始连播。
     */
    fun playMusicClip(clip: MusicClip) {
        val all = _musicClips.value
        val index = all.indexOfFirst { it.id == clip.id }
        if (index >= 0) {
            playClipQueue(all, index)
        } else {
            playClipQueue(listOf(clip), 0)
        }
        _coverFlightTick.tryEmit(Unit)
    }

    /** 顺序播放一组片段：片段之间有短暂间隔，缓出→间隔→下一片段缓入。 */
    fun playClipsSequential(clips: List<MusicClip>) = playClipQueue(clips, 0)

    /** 随机播放一组片段。 */
    fun playClipsShuffled(clips: List<MusicClip>) {
        if (clips.size > 1) playClipQueue(clips.shuffled(), 0) else playClipQueue(clips, 0)
    }

    /** 用户手动操作（播放 / 暂停 / 切歌 / 拖动进度）时终止片段队列。 */
    fun cancelClipPlayback() {
        clipPlaybackJob?.cancel()
        clipPlaybackJob = null
        activeClips = emptyList()
        _clipPlayback.value = ClipPlaybackState(null, false)
    }

    /**
     * 把片段插到当前播放片段的下一个：队列播放中直接插入；
     * 没有队列在播时立即播放该片段。
     */
    fun playClipNext(clip: MusicClip) {
        if (clipPlaybackJob?.isActive == true && activeClips.isNotEmpty()) {
            val currentIndex = controller?.currentMediaItemIndex ?: 0
            activeClips = buildList {
                addAll(activeClips)
                add(currentIndex + 1, clip)
            }
            val sourceTrack = _tracks.value.firstOrNull { it.id == clip.trackId }
            if (sourceTrack != null) {
                controller?.addMediaItem(
                    currentIndex + 1,
                    toMediaItem(
                        sourceTrack.copy(
                            id = "clip:" + clip.id,
                            title = musicClipDisplayName(
                                sourceTrack.title, clip.startMs, clip.endMs,
                            ),
                        ),
                    ),
                )
            }
        } else {
            playMusicClip(clip)
        }
    }

    private fun playClipQueue(queue: List<MusicClip>, startIndex: Int) {
        if (queue.isEmpty()) return
        val activeController = controller ?: return
        cancelClipPlayback()
        // 播放队列直接由片段组成：每项是一首派生的「片段轨道」，
        // 标题为 歌曲名+起止位置；起止位置在换曲与进度轮询里处理
        val pairs = queue.mapNotNull { clip ->
            _tracks.value.firstOrNull { it.id == clip.trackId }?.let { clip to it }
        }
        if (pairs.isEmpty()) return
        val clipTracks = pairs.map { it.second.copy(
            id = "clip:" + it.first.id,
            title = musicClipDisplayName(it.second.title, it.first.startMs, it.first.endMs),
        ) }
        activeClips = queue
        queueTracks = clipTracks
        // 曲目已不在曲库的片段会被过滤掉，起点要按片段 id 在过滤后的队列里重找，
        // 否则索引错位会从别的片段开始播。
        val startClipId = queue.getOrNull(startIndex)?.id
        val start = pairs.indexOfFirst { it.first.id == startClipId }
            .takeIf { it >= 0 } ?: 0
        activeController.setMediaItems(
            clipTracks.map(::toMediaItem),
            start,
            pairs[start].first.startMs,
        )
        activeController.prepare()
        playWithFade(activeController)
        _clipPlayback.value = ClipPlaybackState(pairs[start].first, true)
    }

    /** 读取某首歌的逐行歌词（时间 + 文本），供片段编辑对时使用。 */
    suspend fun loadTrackLyricLines(track: Track): List<Pair<Long, String>> =
        withContext(Dispatchers.IO) {
            lyricsRepository.load(track)
                ?.lines
                ?.filter { it.text.isNotBlank() }
                ?.map { it.timeMs to it.text }
                ?: emptyList()
        }

    /**
     * 标签保存后：不切歌、不打断播放，重读内嵌封面与歌词，
     * 并把播放器与播放队列里的标题 / 歌手 / 专辑同步为最新标签。
     */
    fun refreshPlayingTrackAfterTagEdit(trackId: String) {
        val activeController = controller ?: return
        if (activeController.currentMediaItem?.mediaId != trackId) return
        val old = queueTracks.firstOrNull { it.id == trackId } ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val freshTags = runCatching {
                app.contentResolver.openInputStream(old.uri)?.use { input ->
                    AudioTagWriter.read(input, old.extension).tags
                }
            }.getOrNull()
            fun fresh(value: String?, fallback: String): String =
                value?.takeIf { it.isNotBlank() } ?: fallback
            val updated = old.copy(
                title = fresh(freshTags?.title, old.title),
                artist = fresh(freshTags?.artist, old.artist),
                album = fresh(freshTags?.album, old.album),
            )
            queueTracks = queueTracks.map { if (it.id == trackId) updated else it }
            _playerState.update { state ->
                state.copy(queue = state.queue.map { if (it.id == trackId) updated else it })
            }
            _tracks.update { list ->
                list.map { if (it.id == trackId) updated else it }
            }
            withContext(Dispatchers.Main) {
                runCatching {
                    activeController.replaceMediaItem(
                        activeController.currentMediaItemIndex,
                        toMediaItem(updated),
                    )
                }
                // loadTrackDetails 对同 id 会跳过，先清掉已加载标记强制重读封面与歌词
                loadedTrackDetailsId = null
                loadTrackDetails(updated)
            }
        }
    }

    fun requestLyricsAvailability(track: Track) {
        if (
            _trackLyricsAvailability.value.containsKey(track.id) ||
            !lyricsAvailabilityRequests.add(track.id)
        ) {
            return
        }
        viewModelScope.launch {
            val hasLyrics = withContext(Dispatchers.IO) {
                lyricsRepository.load(track) != null
            }
            lyricsAvailabilityRequests -= track.id
            _trackLyricsAvailability.value =
                _trackLyricsAvailability.value + (track.id to hasLyrics)
        }
    }

    /**
     * 封面是一张张解码好的，逐张提交会让列表整页重组（十几行一起重画，很卡）。
     * 攒一小段时间一起提交，滚动或改排序时就不会一顿一顿。
     */
    private fun scheduleArtworkFlush() {
        if (artworkFlushJob?.isActive == true) return
        artworkFlushJob = viewModelScope.launch {
            delay(ARTWORK_FLUSH_INTERVAL_MS)
            if (pendingArtwork.isEmpty()) return@launch
            val updated = LinkedHashMap(_libraryArtwork.value)
            pendingArtwork.forEach { (trackId, bitmap) ->
                updated[trackId] = bitmap
                artworkOrder.remove(trackId)
                artworkOrder.addLast(trackId)
            }
            pendingArtwork.clear()
            while (artworkOrder.size > LIBRARY_ARTWORK_CACHE_SIZE) {
                updated.remove(artworkOrder.removeFirst())
            }
            _libraryArtwork.value = updated
        }
    }

    fun refreshStats() {
        viewModelScope.launch(Dispatchers.IO) {
            _playbackSummary.value = database.getPlaybackSummary()
            _trackStats.value = database.getTrackStats()
        }
        refreshRangeStats()
    }

    fun setStatsRange(range: StatsRange) {
        if (_statsRange.value == range) return
        _statsRange.value = range
        refreshRangeStats()
    }

    /** 按当前范围前后翻一段（天 → 1 天、周 → 1 周、月 → 1 月、年 → 1 年）。 */
    fun shiftStatsAnchor(steps: Int) {
        if (steps == 0) return
        _statsAnchorMs.value = shiftedStatsAnchor(
            range = _statsRange.value,
            anchorMs = _statsAnchorMs.value,
            steps = steps,
        )
        refreshRangeStats()
    }

    /** 直接跳到某个日期（日期选择器）。 */
    fun setStatsAnchorAt(timestampMs: Long) {
        _statsAnchorMs.value = timestampMs
        refreshRangeStats()
    }

    /** 回到今天 / 本周 / 本月 / 今年。 */
    fun resetStatsAnchor() {
        _statsAnchorMs.value = System.currentTimeMillis()
        refreshRangeStats()
    }

    /** 重新计算当前时间范围的汇总、热力图与播放次数前 20。 */
    private fun refreshRangeStats() {
        viewModelScope.launch(Dispatchers.IO) {
            val range = _statsRange.value
            val anchorMs = _statsAnchorMs.value
            val calendar = Calendar.getInstance().apply { timeInMillis = anchorMs }
            val starts = statsBucketStarts(range, calendar)
            val since = starts.firstOrNull() ?: 0L
            val until = statsRangeEnd(range, calendar)
            val summary = database.getRangeSummary(since, until)
            val entries = database.getRangeHistory(since, until)
            val topTracks = database.getRangeTopTracks(since, until)
            _rangeStats.value = RangeStats(
                range = range,
                anchorMs = anchorMs,
                rangeStartMs = since,
                rangeEndMs = until,
                plays = summary.totalPlays,
                listenedMs = summary.totalListenedMs,
                buckets = aggregateStatsBuckets(range, starts, entries, calendar),
                topTracks = topTracks,
            )
        }
    }

    fun refreshPlaylists() {
        viewModelScope.launch(Dispatchers.IO) {
            _playlists.value = database.getPlaylists()
        }
    }

    fun createPlaylist(name: String, initialTrackId: String? = null) {
        val normalizedName = name.trim()
        if (normalizedName.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            database.createPlaylist(normalizedName, initialTrackId)
            _playlists.value = database.getPlaylists()
        }
    }

    fun setTrackInPlaylist(
        playlistId: Long,
        trackId: String,
        included: Boolean,
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            if (included) {
                database.addTrackToPlaylist(playlistId, trackId)
            } else {
                database.removeTrackFromPlaylist(playlistId, trackId)
            }
            _playlists.value = database.getPlaylists()
        }
    }

    fun deletePlaylist(playlistId: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            database.deletePlaylist(playlistId)
            _playlists.value = database.getPlaylists()
        }
    }

    fun setPlaylistCover(playlistId: Long, coverUri: Uri?) {
        viewModelScope.launch(Dispatchers.IO) {
            database.setPlaylistCover(playlistId, coverUri?.toString())
            _playlists.value = database.getPlaylists()
        }
        // 让界面重新按新封面加载。
        _playlistCovers.value = _playlistCovers.value - playlistId
        playlistCoverRequests -= playlistId
    }

    fun renamePlaylist(playlistId: Long, name: String) {
        val normalized = name.trim()
        if (normalized.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            database.renamePlaylist(playlistId, normalized)
            _playlists.value = database.getPlaylists()
        }
    }

    fun requestPlaylistCover(playlist: UserPlaylist) {
        val coverUri = playlist.coverUri ?: return
        if (_playlistCovers.value.containsKey(playlist.id) ||
            !playlistCoverRequests.add(playlist.id)
        ) {
            return
        }
        viewModelScope.launch {
            val bitmap = withContext(Dispatchers.IO) {
                artworkSemaphore.withPermit { readImageBitmap(coverUri) }
            }
            playlistCoverRequests -= playlist.id
            _playlistCovers.value = _playlistCovers.value + (playlist.id to bitmap)
        }
    }

    private fun connectToPlaybackService() {
        val token = SessionToken(
            app,
            ComponentName(app, PlaybackService::class.java),
        )
        val future = MediaController.Builder(app, token).buildAsync()
        controllerFuture = future
        future.addListener(
            {
                runCatching { future.get() }
                    .onSuccess { mediaController ->
                        controller = mediaController
                        mediaController.addListener(playerListener)
                        // 连接（或重新连接）时刷新一次输出能力，插拔 USB DAC 后能看到最新结果。
                        _audioOutput.value = probeAudioOutput(app)
                        // 恢复上次保存的变速 / 变调，避免重启后回到 1x。
                        val savedSettings = settings.value
                        playbackVolume = mediaController.volume.coerceIn(0f, 1f)
                        if (!savedSettings.playbackFadeEnabled) {
                            setPlaybackVolume(mediaController, 1f)
                        }
                        runCatching {
                            mediaController.playbackParameters = PlaybackParameters(
                                savedSettings.playbackSpeed.coerceIn(
                                    MIN_PLAYBACK_SPEED,
                                    MAX_PLAYBACK_SPEED,
                                ),
                                pitchFactorOfSemitones(
                                    savedSettings.playbackPitchSemitones.coerceIn(
                                        MIN_PITCH_SEMITONES,
                                        MAX_PITCH_SEMITONES,
                                    ),
                                ),
                            )
                        }
                        _playerState.update { it.copy(connected = true) }
                        syncControllerState()
                        pendingPlayback?.let { (track, queue) ->
                            pendingPlayback = null
                            playTrack(mediaController, track, queue)
                        }
                        restorePlaybackIfReady()
                    }
                    .onFailure { error ->
                        _playerState.update {
                            it.copy(
                                connected = false,
                                errorMessage = error.message ?: error.javaClass.simpleName,
                            )
                        }
                    }
            },
            ContextCompat.getMainExecutor(app),
        )
    }

    private fun startPositionTicker() {
        viewModelScope.launch {
            while (isActive) {
                val activeController = controller
                if (activeController != null) {
                    val duration = activeController.duration
                        .takeIf { it != C.TIME_UNSET && it >= 0L }
                        ?: 0L
                    val currentTrack = _playerState.value.currentTrack
                    if (playbackUiActive) {
                        _playerState.update {
                            it.copy(
                                positionMs = activeController.currentPosition.coerceAtLeast(0L),
                                positionAnchorElapsedMs = SystemClock.elapsedRealtime(),
                                durationMs = duration.takeIf { value -> value > 0L }
                                    ?: currentTrack?.durationMs
                                    ?: 0L,
                                bufferedPositionMs = activeController.bufferedPosition.coerceAtLeast(0L),
                            )
                        }
                    }
                    updateListeningStats(activeController)
                    persistPlaybackMemory()
                    maybeRefreshOnlineQueuePrefetch(activeController)
                    // 片段播放到终点：有下一段就切过去，没有就暂停
                    val clipMediaId = activeController.currentMediaItem?.mediaId
                    if (clipMediaId?.startsWith("clip:") == true) {
                        val clip = activeClips.firstOrNull { "clip:" + it.id == clipMediaId }
                        if (clip != null && activeController.currentPosition >= clip.endMs) {
                            if (activeController.hasNextMediaItem()) {
                                activeController.seekToNextMediaItem()
                            } else {
                                activeController.pause()
                                _clipPlayback.value = ClipPlaybackState(clip, false)
                            }
                        }
                    }
                }
                // 片段结束仍需精确检查，其余后台任务每秒采样一次即可。
                val playingClip = activeController?.currentMediaItem?.mediaId?.startsWith("clip:") == true
                delay(if (playbackUiActive || playingClip) POSITION_REFRESH_MS else BACKGROUND_POSITION_REFRESH_MS)
            }
        }
    }

    private fun updateListeningStats(activeController: MediaController) {
        val track = queueTracks.firstOrNull {
            it.id == activeController.currentMediaItem?.mediaId
        }
        val positionMs = activeController.currentPosition.coerceAtLeast(0L)
        // 暂停态换曲不建会话（避免恢复播放记成 0:00 历史），真正开始播放时在这里补建。
        if (track != null && activeController.isPlaying && currentListeningSession?.trackId != track.id) {
            recordPlayStart(track)
        }
        val session = currentListeningSession?.takeIf { it.trackId == track?.id }
        val nowMs = SystemClock.elapsedRealtime()
        if (!activeController.isPlaying || track == null || session == null) {
            flushPendingListenedTime()
            listeningTrackId = track?.id
            listeningSession = session
            listeningPositionMs = positionMs
            listeningTickAtMs = nowMs
            return
        }

        if (listeningTrackId != track.id || listeningSession?.startedAt != session.startedAt) {
            flushPendingListenedTime()
            listeningTrackId = track.id
            listeningSession = session
            listeningPositionMs = positionMs
            listeningTickAtMs = nowMs
            return
        }

        val wallDeltaMs = nowMs - listeningTickAtMs
        val positionDeltaMs = positionMs - listeningPositionMs
        val speed = _playerState.value.speed.coerceAtLeast(0.5f)
        val maxPositionStepMs = (MAX_LISTENING_STEP_MS * speed).toLong() +
            MAX_LISTENING_STEP_MS
        if (
            wallDeltaMs in 1L..MAX_LISTENING_STEP_MS &&
            positionDeltaMs in 1L..maxPositionStepMs
        ) {
            pendingListenedMs += wallDeltaMs
            pendingListenedTrack = track
            pendingListenedSession = session
        }
        listeningPositionMs = positionMs
        listeningTickAtMs = nowMs

        if (pendingListenedMs >= LISTENING_FLUSH_MS) {
            flushPendingListenedTime()
        }
    }

    /** 曲库和播放器都准备好后，恢复上次歌曲与进度；是否继续播放由设置决定。 */
    private fun restorePlaybackIfReady() {
        if (playbackRestoreAttempted) return
        val activeController = controller ?: return
        val tracks = _tracks.value
        if (tracks.isEmpty()) return

        if (activeController.mediaItemCount > 0) {
            playbackRestoreAttempted = true
            if (queueTracks.isEmpty()) {
                val currentMediaId = activeController.currentMediaItem?.mediaId
                if (tracks.any { it.id == currentMediaId }) {
                    queueTracks = tracks
                }
            }
            if (settings.value.autoPlayOnLaunch) {
                if (activeController.playbackState != Player.STATE_ENDED) {
                    playWithFade(activeController)
                }
            } else if (!activeController.isPlaying) {
                // 只在"没在播"时静默暂停；组件冷启动已经在播的会话别打断。
                activeController.pause()
            }
            syncControllerState()
            return
        }

        val memory = settingsStore.loadLastPlayback() ?: run {
            playbackRestoreAttempted = true
            return
        }
        val trackIndex = tracks.indexOfFirst { t ->
            t.id == memory.trackId ||
                (t.audioHash != null && t.audioHash == extractS3AudioHash(memory.trackId))
        }
        // 曲库可能还没扫描到这首歌，保留恢复机会，等缓存或重新扫描后再试。
        if (trackIndex < 0) return

        val restoredTrack = tracks[trackIndex]
        if (restoredTrack.cacheKey != null && S3PlaybackRegistry.isS3CacheKey(restoredTrack.cacheKey)) {
            viewModelScope.launch(Dispatchers.IO) {
                S3PlaybackRegistry.findOrLoad(app, restoredTrack.cacheKey)
            }
        }
        queueTracks = tracks
        activeController.setMediaItems(
            tracks.map(::toMediaItem),
            trackIndex,
            memory.positionMs,
        )
        activeController.prepare()
        if (settings.value.autoPlayOnLaunch) {
            playWithFade(activeController)
        } else {
            activeController.pause()
        }
        playbackRestoreAttempted = true
        syncControllerState()
    }

    private fun persistPlaybackMemory(force: Boolean = false) {
        val activeController = controller ?: return
        val trackId = activeController.currentMediaItem?.mediaId ?: return
        val nowMs = SystemClock.elapsedRealtime()
        if (!force && nowMs - lastPlaybackMemorySavedAtMs < PLAYBACK_MEMORY_SAVE_INTERVAL_MS) {
            return
        }
        val track = queueTracks.firstOrNull { it.id == trackId }
            ?: _tracks.value.firstOrNull { it.id == trackId }
            ?: return
        lastPlaybackMemorySavedAtMs = nowMs
        settingsStore.saveLastPlayback(
            trackId = track.id,
            positionMs = activeController.currentPosition.coerceAtLeast(0L),
        )
    }

    private fun flushPendingListenedTime() {
        val track = pendingListenedTrack
        val listenedMs = pendingListenedMs
        val session = pendingListenedSession
        pendingListenedTrack = null
        pendingListenedMs = 0L
        pendingListenedSession = null
        if (track == null || listenedMs <= 0L) return

        viewModelScope.launch(Dispatchers.IO) {
            session?.historyReady?.join()
            database.addListenedTime(track, listenedMs, session?.startedAt)
            _playbackSummary.value = database.getPlaybackSummary()
            _trackStats.value = database.getTrackStats()
        }
    }

    private fun recordPlayStart(track: Track) {
        // 片段（clip: 前缀）不是完整曲目，不计播放次数与历史
        if (track.id.startsWith("clip:")) return
        val startedAt = System.currentTimeMillis()
        val historyReady = viewModelScope.launch(Dispatchers.IO) {
            database.recordPlayStart(track, startedAt)
            _playbackSummary.value = database.getPlaybackSummary()
            _trackStats.value = database.getTrackStats()
        }
        currentListeningSession = ListeningSession(
            trackId = track.id,
            startedAt = startedAt,
            historyReady = historyReady,
        )
    }

    private fun syncControllerState() {
        val activeController = controller ?: return
        // 解析中不覆盖 RESOLVING：此时播放器可能还在播上一首，
        // 让它同步会把状态冲成 PLAYING，迷你条就不再显示解析圈。
        if (_playerState.value.phase == PlaybackPhase.RESOLVING) return
        val currentMediaId = activeController.currentMediaItem?.mediaId
        val currentTrack = queueTracks.firstOrNull { it.id == currentMediaId }
        val duration = activeController.duration
            .takeIf { it != C.TIME_UNSET && it >= 0L }
            ?: currentTrack?.durationMs
            ?: 0L
        val previousTrackId = _playerState.value.currentTrack?.id
        // 速度 / 变调以本地保存的目标值为准：MediaController 回读的可能是旧值，
        // 播放中每次事件都同步一次，界面上刚调好的值就会被冲回去，看着像"改不了"。
        val desiredSpeed = snapPlaybackSpeed(settings.value.playbackSpeed)
        val desiredPitch = pitchFactorOfSemitones(settings.value.playbackPitchSemitones)
        val playbackState = activeController.playbackState
        val pendingError = _playerState.value.error
        val phase = when {
            // 错误必须留到用户重试或新一次播放；不能被 onEvents 冲掉。
            pendingError != null -> PlaybackPhase.ERROR
            currentTrack == null -> PlaybackPhase.IDLE
            playbackState == Player.STATE_ENDED -> PlaybackPhase.ENDED
            activeController.isPlaying -> PlaybackPhase.PLAYING
            !activeController.playWhenReady -> PlaybackPhase.PAUSED
            // READY 但音频还没真正开始，以及 BUFFERING，都属于“缓冲中”。
            else -> PlaybackPhase.BUFFERING
        }

        _playerState.update {
            it.copy(
                connected = true,
                isPlaying = activeController.isPlaying,
                playWhenReady = activeController.playWhenReady,
                phase = phase,
                currentTrack = currentTrack,
                positionMs = activeController.currentPosition.coerceAtLeast(0L),
                positionAnchorElapsedMs = SystemClock.elapsedRealtime(),
                durationMs = duration,
                bufferedPositionMs = activeController.bufferedPosition.coerceAtLeast(0L),
                queue = queueTracks,
                playbackMode = playbackModeOf(
                    repeatMode = activeController.repeatMode,
                    shuffleEnabled = activeController.shuffleModeEnabled,
                ),
                speed = desiredSpeed,
                pitch = desiredPitch,
                audioSessionId = it.audioSessionId,
            )
        }

        if (previousTrackId != currentTrack?.id) {
            loadTrackDetails(currentTrack)
        }
    }

    /** 宿主注入元数据抓取服务（与下载/标签编辑共用同一插件链实例）。 */
    fun attachMetadataFetchService(service: MetadataFetchService) {
        metadataFetchService = service
    }

    /**
     * 在线试听开始时并行抓取封面 / 歌词（不阻塞流式播放）。
     *
     * 和旧实现的三点区别：
     * 1. 封面、歌词各自独立协程，任何一路超时/失败都不影响另一路和播放；
     * 2. 每路 withTimeoutOrNull(3s)，插件链再慢也不会把加载圈挂 25 秒；
     * 3. 字段级成功标记，失败的那一路下次进入这首歌会重试，不会一次失败就永远放弃。
     */
    private fun fetchOnlineTrackExtras(song: LxMusicSong) {
        val service = metadataFetchService ?: return
        val trackId = ONLINE_TRACK_ID_PREFIX + song.sourceKey + ":" + song.id
        val needLyrics = trackId !in onlineLyricsLoaded
        val needCover = trackId !in onlineCoverLoaded
        if (!needLyrics && !needCover) return
        if (onlineExtrasInFlight.contains(trackId)) return
        // 换歌时把上一首还没回来的任务取消；它可能连协程体都没来得及跑，
        // 所以 in-flight 标记不能只靠 finally 清理，这里主动移除。
        onlineExtrasJob?.cancel()
        onlineExtrasTrackId?.let(onlineExtrasInFlight::remove)
        onlineExtrasInFlight.add(trackId)
        onlineExtrasTrackId = trackId
        val requestId = trackDetailsRequestId
        onlineExtrasJob = viewModelScope.launch {
            try {
                // supervisorScope：一路抛异常不会取消另一路，也不会传到播放流程。
                supervisorScope {
                    if (needLyrics) {
                        launch { fetchOnlineLyrics(service, song, trackId, requestId) }
                    }
                    if (needCover) {
                        launch { fetchOnlineCover(service, song, trackId, requestId) }
                    }
                }
            } finally {
                onlineExtrasInFlight.remove(trackId)
                if (onlineExtrasTrackId == trackId) {
                    onlineExtrasTrackId = null
                }
            }
        }
    }

    private suspend fun fetchOnlineLyrics(
        service: MetadataFetchService,
        song: LxMusicSong,
        trackId: String,
        requestId: Long,
    ) {
        val bundle = try {
            withTimeoutOrNull(METADATA_FETCH_TIMEOUT_MS) {
                withContext(Dispatchers.IO) {
                    service.fetchMetadata(
                        song = song,
                        request = MetadataFetchRequest(
                            wantLyrics = true,
                            wantCover = false,
                        ),
                    )
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            android.util.Log.w("QYOnlineExtras", "lyrics failed: ${error.message}")
            null
        }
        if (!isOnlineTrackCurrent(trackId, requestId)) return
        val fetched = bundle?.lyrics
        if (fetched == null) {
            if (bundle != null) {
                // 请求正常完成但确实没有歌词：标记已处理，避免每次进歌都重复问。
                onlineLyricsLoaded.add(trackId)
                _lyricsState.value = LyricsUiState.None
            } else {
                // 超时/异常：不标记成功，下次进入这首歌会重试。
                android.util.Log.w("QYOnlineExtras", "lyrics timeout track=$trackId")
                _lyricsState.value = LyricsUiState.Failed("歌词加载失败")
            }
            return
        }
        // LRC 解析可能包含逐字时间轴，放到 Default 线程，不占主线程。
        val lyrics = withContext(Dispatchers.Default) {
            runCatching { LrcParser.parse(fetched.lrcText) }.getOrNull()
        }
        if (lyrics == null) {
            onlineLyricsLoaded.add(trackId)
            _lyricsState.value = LyricsUiState.None
            return
        }
        if (!isOnlineTrackCurrent(trackId, requestId)) return
        val offsetMs = withContext(Dispatchers.IO) {
            database.getLyricOffset(trackId).coerceIn(
                -MAX_LYRIC_OFFSET_MS,
                MAX_LYRIC_OFFSET_MS,
            )
        }
        if (!isOnlineTrackCurrent(trackId, requestId)) return
        currentLyrics = lyrics
        _lyricOffsetMs.value = offsetMs
        _lyricsState.value = LyricsUiState.Ready(lyrics.withOffset(-offsetMs))
        onlineLyricsLoaded.add(trackId)
        cacheOnlineLyrics(trackId, CachedOnlineLyrics(lyrics, offsetMs))
        android.util.Log.d(
            "QYOnlineExtras",
            "lyrics ready track=$trackId chars=${fetched.lrcText.length}",
        )
    }

    private suspend fun fetchOnlineCover(
        service: MetadataFetchService,
        song: LxMusicSong,
        trackId: String,
        requestId: Long,
    ) {
        // 搜索结果自带封面直链时先直连下载；失败再交给插件链补。
        val directBytes = song.coverUrl
            ?.takeIf(String::isNotBlank)
            ?.let { coverUrl ->
                try {
                    withTimeoutOrNull(METADATA_FETCH_TIMEOUT_MS) {
                        withContext(Dispatchers.IO) { downloadImage(coverUrl) }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    null
                }
            }
        val pluginBytes = if (directBytes == null) {
            val bundle = try {
                withTimeoutOrNull(METADATA_FETCH_TIMEOUT_MS) {
                    withContext(Dispatchers.IO) {
                        service.fetchMetadata(
                            song = song,
                            request = MetadataFetchRequest(
                                wantLyrics = false,
                                wantCover = true,
                            ),
                        )
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                android.util.Log.w("QYOnlineExtras", "cover failed: ${error.message}")
                null
            }
            bundle?.cover?.bytes
        } else {
            null
        }
        val bytes = directBytes ?: pluginBytes ?: run {
            android.util.Log.w("QYOnlineExtras", "cover missing track=$trackId")
            return
        }
        val bitmap = withContext(Dispatchers.Default) {
            runCatching {
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            }.getOrNull()
        } ?: return
        if (!isOnlineTrackCurrent(trackId, requestId)) return
        _artwork.value = bitmap
        // 在线曲目把抓到的封面也写进系统媒体控件。
        applySessionArtwork(trackId, bytes)
        onlineCoverLoaded.add(trackId)
        cacheOnlineCover(trackId, bitmap)
        android.util.Log.d(
            "QYOnlineExtras",
            "cover ready track=$trackId bytes=${bytes.size}",
        )
    }

    private fun cacheOnlineLyrics(trackId: String, value: CachedOnlineLyrics) {
        onlineLyricsCache[trackId] = value
        while (onlineLyricsCache.size > ONLINE_METADATA_CACHE_SIZE) {
            onlineLyricsCache.remove(onlineLyricsCache.keys.first())
        }
    }

    private fun cacheOnlineCover(trackId: String, bitmap: Bitmap) {
        onlineCoverCache[trackId] = bitmap
        while (onlineCoverCache.size > ONLINE_METADATA_CACHE_SIZE) {
            onlineCoverCache.remove(onlineCoverCache.keys.first())
        }
    }

    private fun isOnlineTrackCurrent(trackId: String, requestId: Long): Boolean =
        requestId == trackDetailsRequestId &&
            _playerState.value.currentTrack?.id == trackId

    private fun loadTrackDetails(track: Track?) {
        val trackId = track?.id
        if (loadedTrackDetailsId == trackId) return
        loadedTrackDetailsId = trackId
        val requestId = ++trackDetailsRequestId
        lyricsJob?.cancel()
        artworkJob?.cancel()
        // 切歌时上一首还没回来的封面/歌词/大小探测全部取消，
        // 即使底层网络调用晚到，requestId 校验也会丢弃结果。
        onlineExtrasJob?.cancel()
        onlineExtrasTrackId?.let(onlineExtrasInFlight::remove)
        onlineExtrasTrackId = null
        sizeProbeJob?.cancel()
        _artwork.value = null

        if (track == null) {
            currentLyrics = null
            _lyricOffsetMs.value = 0L
            _lyricsState.value = LyricsUiState.None
            return
        }

        currentLyrics = null
        _lyricOffsetMs.value = 0L
        _lyricsState.value = LyricsUiState.Loading
        val isOnlineTrack = track.id.startsWith(ONLINE_TRACK_ID_PREFIX) ||
            track.uri.scheme in ONLINE_URI_SCHEMES
        // 在线曲目不再跑本地歌词/封面 job：空 uri 的本地读取会很快把状态写成
        // None，反而盖掉 fetchOnlineTrackExtras 刚抓到的歌词。
        if (isOnlineTrack) {
            // 已成功抓过的字段在 fetchOnlineTrackExtras 里会被跳过，
            // 这里必须把结果从进程内缓存恢复回来，否则重进会一直显示 Loading。
            onlineLyricsCache[track.id]?.let { cached ->
                currentLyrics = cached.lyrics
                _lyricOffsetMs.value = cached.offsetMs
                _lyricsState.value = LyricsUiState.Ready(
                    cached.lyrics.withOffset(-cached.offsetMs),
                )
            }
            onlineCoverCache[track.id]?.let { _artwork.value = it }
            return
        }
        val isS3Unlocalized = track.availability != TrackAvailability.LOCAL && !track.audioHash.isNullOrBlank()
        if (isS3Unlocalized) {
            val hash = track.audioHash!!
            artworkJob = viewModelScope.launch {
                val coverFile = s3SyncEngine.ensureCoverAssetCached(hash)
                val bytes = coverFile?.takeIf { it.exists() && it.length() > 0L }?.let {
                    withContext(Dispatchers.IO) { runCatching { it.readBytes() }.getOrNull() }
                }
                val bitmap = bytes?.let {
                    withContext(Dispatchers.Default) { BitmapFactory.decodeByteArray(it, 0, it.size) }
                }
                if (requestId == trackDetailsRequestId) {
                    _artwork.value = bitmap
                }
                bytes?.let { applySessionArtwork(track.id, it) }
            }
            lyricsJob = viewModelScope.launch {
                try {
                    val lrcFile = s3SyncEngine.ensureLyricAssetCached(hash)
                    val lyrics = lrcFile?.takeIf { it.exists() && it.length() > 0L }?.let {
                        withContext(Dispatchers.IO) {
                            runCatching { LrcParser.parse(it.readText()) }.getOrNull()
                        }
                    }
                    val lyricOffsetMs = withContext(Dispatchers.IO) {
                        database.getLyricOffset(track.id, hash).coerceIn(
                            -MAX_LYRIC_OFFSET_MS,
                            MAX_LYRIC_OFFSET_MS,
                        )
                    }
                    if (requestId != trackDetailsRequestId) return@launch
                    currentLyrics = lyrics
                    _lyricOffsetMs.value = lyricOffsetMs
                    _lyricsState.value = if (lyrics == null) {
                        LyricsUiState.None
                    } else {
                        LyricsUiState.Ready(lyrics.withOffset(-lyricOffsetMs))
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    if (requestId != trackDetailsRequestId) return@launch
                    _lyricsState.value = LyricsUiState.Failed(
                        error.message ?: error.javaClass.simpleName,
                    )
                }
            }
            return
        }
        artworkJob = viewModelScope.launch {
            val bytes = readEmbeddedPicture(track)
                ?: track.audioHash?.let { hash ->
                    s3SyncEngine.ensureCoverAssetCached(hash)?.takeIf { it.exists() }?.let {
                        withContext(Dispatchers.IO) { runCatching { it.readBytes() }.getOrNull() }
                    }
                }
            val bitmap = bytes?.let {
                withContext(Dispatchers.Default) {
                    BitmapFactory.decodeByteArray(it, 0, it.size)
                }
            }
            if (requestId == trackDetailsRequestId) {
                _artwork.value = bitmap
            }
            bytes?.let { applySessionArtwork(track.id, it) }
        }
        lyricsJob = viewModelScope.launch {
            try {
                val lyrics = lyricsRepository.load(track)
                    ?: track.audioHash?.let { hash ->
                        s3SyncEngine.ensureLyricAssetCached(hash)?.takeIf { it.exists() }?.let {
                            withContext(Dispatchers.IO) {
                                runCatching { LrcParser.parse(it.readText()) }.getOrNull()
                            }
                        }
                    }
                val lyricOffsetMs = withContext(Dispatchers.IO) {
                    database.getLyricOffset(track.id, track.audioHash).coerceIn(
                        -MAX_LYRIC_OFFSET_MS,
                        MAX_LYRIC_OFFSET_MS,
                    )
                }
                if (requestId != trackDetailsRequestId) return@launch
                currentLyrics = lyrics
                _lyricOffsetMs.value = lyricOffsetMs
                _lyricsState.value = if (lyrics == null) {
                    LyricsUiState.None
                } else {
                    LyricsUiState.Ready(
                        lyrics.withOffset(-lyricOffsetMs),
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (requestId != trackDetailsRequestId) return@launch
                _lyricsState.value = LyricsUiState.Failed(
                    error.message ?: error.javaClass.simpleName,
                )
            }
        }
    }

    /** 读取曲目内嵌封面的原始图片字节；应用内展示与系统媒体控件（通知栏）共用。 */
    private suspend fun readEmbeddedPicture(track: Track): ByteArray? = withContext(Dispatchers.IO) {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(app, track.uri)
            retriever.embeddedPicture
        } catch (_: Exception) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    /**
     * 把封面写入当前媒体项的 MediaMetadata（artworkData）。系统媒体控件
     * （Android 13+ 的锁屏 / 状态栏控件，12 及以下的 MediaStyle 通知）会自动取它渲染封面。
     * 解码限宽到 SESSION_ARTWORK_MAX_SIZE_PX 再压成 JPEG，避免把几 MB 原图通过 Binder 传给系统。
     */
    private fun applySessionArtwork(trackId: String, artworkBytes: ByteArray) {
        viewModelScope.launch {
            // 解码压缩放后台；MediaController 只能在主线程访问
            val data = withContext(Dispatchers.Default) {
                downscaleArtworkData(artworkBytes)
            } ?: return@launch
            val activeController = controller ?: return@launch
            val current = activeController.currentMediaItem ?: return@launch
            // 异步结果到达时可能已切歌：不是这首歌、或已有封面时丢弃，
            // 绝不能把旧歌封面写进新歌的元数据（通知栏闪回旧封面）。
            if (current.mediaId != trackId || current.mediaMetadata.artworkData != null) {
                return@launch
            }
            pendingArtworkReplaceMediaId = trackId
            runCatching {
                activeController.replaceMediaItem(
                    activeController.currentMediaItemIndex,
                    current.buildUpon()
                        .setMediaMetadata(
                            current.mediaMetadata.buildUpon()
                                .setArtworkData(data, MediaMetadata.PICTURE_TYPE_FRONT_COVER)
                                .build(),
                        )
                        .build(),
                )
            }.onFailure { pendingArtworkReplaceMediaId = null }
        }
    }

    private fun downscaleArtworkData(bytes: ByteArray): ByteArray? {
        val bitmap = decodeArtwork(bytes, SESSION_ARTWORK_MAX_SIZE_PX) ?: return null
        val output = ByteArrayOutputStream()
        return if (bitmap.compress(Bitmap.CompressFormat.JPEG, 90, output)) {
            output.toByteArray()
        } else {
            null
        }
    }

    private suspend fun readArtworkThumbnail(track: Track): Bitmap? {
        // 仅云端/未落盘的 S3 曲目绝不用 MediaMetadataRetriever 读远端 URL，直接走本机轻量封面缓存
        if (track.availability != TrackAvailability.LOCAL && !track.audioHash.isNullOrBlank()) {
            val file = s3SyncEngine.ensureCoverAssetCached(track.audioHash)
            val bytes = file?.takeIf { it.exists() && it.length() > 0L }?.let {
                runCatching { it.readBytes() }.getOrNull()
            }
            return bytes?.let { decodeArtwork(it, ARTWORK_THUMBNAIL_SIZE_PX) }
        }
        val retriever = MediaMetadataRetriever()
        val embedded = try {
            retriever.setDataSource(app, track.uri)
            retriever.embeddedPicture?.let { bytes ->
                decodeArtwork(bytes, ARTWORK_THUMBNAIL_SIZE_PX)
            }
        } catch (_: Exception) {
            null
        } finally {
            runCatching { retriever.release() }
        }
        if (embedded != null) return embedded
        return track.audioHash?.let { hash ->
            S3StoragePaths.coverCacheFile(app, hash)
                .takeIf { it.exists() && it.length() > 0L }
                ?.let { runCatching { decodeArtwork(it.readBytes(), ARTWORK_THUMBNAIL_SIZE_PX) }.getOrNull() }
        }
    }

    // =========================================================================
    // S3 云同步对外操作入口
    // =========================================================================

    fun saveS3Config(config: S3Config) {
        s3ConfigStore.save(config)
    }

    fun testS3Connection(config: S3Config) {
        viewModelScope.launch {
            s3SyncEngine.testConnection(config)
        }
    }

    fun syncS3MetadataNow() {
        viewModelScope.launch {
            s3SyncEngine.syncMetadataNow()
        }
    }

    fun uploadPendingS3Audio() {
        s3SyncEngine.startUploadPendingAudio()
    }

    fun downloadAllMissingS3Audio() {
        s3SyncEngine.startDownloadAllMissingAudio()
    }

    fun cancelS3BulkOperations() {
        s3SyncEngine.cancelBulkOperations()
    }

    fun cancelS3TrackDownload(audioHash: String) {
        s3SyncEngine.downloader.cancelDownload(audioHash)
    }

    fun clearLocalS3Audio(onDone: (Int) -> Unit = {}) {
        viewModelScope.launch {
            val count = s3SyncEngine.clearAllLocalS3Audio()
            onDone(count)
        }
    }

    fun deleteTrackLocalOnly(track: Track, onResult: (Boolean) -> Unit = {}) {
        viewModelScope.launch {
            val ok = s3SyncEngine.deleteTrackLocalOnly(track).getOrDefault(false)
            if (ok && track.uri.scheme == "content") {
                rescan(showLoading = false, refreshing = true)
            }
            onResult(ok)
        }
    }

    fun deleteTrackFromCloudAndLocal(track: Track, onResult: (Result<Boolean>) -> Unit = {}) {
        viewModelScope.launch {
            val res = s3SyncEngine.deleteTrackFromCloudAndLocal(track)
            if (res.isSuccess) {
                removeTrackFromLibrary(track.id)
                if (track.uri.scheme == "content") {
                    rescan(showLoading = false, refreshing = true)
                }
            }
            onResult(res)
        }
    }

    private fun decodeArtwork(bytes: ByteArray, targetSizePx: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sampleSize = 1
        while (
            bounds.outWidth / (sampleSize * 2) >= targetSizePx &&
            bounds.outHeight / (sampleSize * 2) >= targetSizePx
        ) {
            sampleSize *= 2
        }
        val options = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    }

    /** 读取用户选的歌单封面图片，按缩略图尺寸解码。 */
    private fun readImageBitmap(uri: String): Bitmap? = runCatching {
        app.contentResolver.openInputStream(Uri.parse(uri))?.use { input ->
            decodeArtwork(input.readBytes(), ARTWORK_THUMBNAIL_SIZE_PX)
        }
    }.getOrNull()

    private fun toMediaItem(track: Track): MediaItem = track.toPlaybackMediaItem()

    override fun onCleared() {
        persistPlaybackMemory(force = true)
        flushPendingListenedTime()
        playbackFadeJob?.cancel()
        sleepTimerJob?.cancel()
        cacheProgressJob?.cancel()
        onlineExtrasJob?.cancel()
        sizeProbeJob?.cancel()
        karaokeRecorder.release()
        karaokePreviewPlayer.release()
        karaokePlayer.release()
        controller?.removeListener(playerListener)
        if (controller == null) {
            controllerFuture?.let { MediaController.releaseFuture(it) }
        } else {
            controller?.release()
        }
        controller = null
        controllerFuture = null
        pendingPlayback = null
    }

    private companion object {
        const val SCAN_LOG_TAG = "QYMusicScan"
        /** 在线试听曲目的 id 前缀与流媒体 scheme。 */
        const val ONLINE_TRACK_ID_PREFIX = "online:"
        val ONLINE_URI_SCHEMES = setOf("http", "https")
        const val POSITION_REFRESH_MS = 200L
        const val BACKGROUND_POSITION_REFRESH_MS = 1_000L
        /** 在线封面/歌词/大小探测的单路超时；任何一路超时都不许挡住播放。 */
        const val METADATA_FETCH_TIMEOUT_MS = 3_000L
        /** 播放页可见时缓存进度的轮询间隔。 */
        const val CACHE_PROGRESS_POLL_MS = 500L
        /** 在线歌词/封面进程内缓存条数：只用于重进时免重复网络，不参与持久化。 */
        const val ONLINE_METADATA_CACHE_SIZE = 8
        /** 队列里已解析直链的复用时限：超过就重新解析，避免暂停久了签名过期才报 403。 */
        const val ONLINE_QUEUE_URL_TTL_MS = 3 * 60 * 1000L
        /** 当前曲目剩余时间进入该窗口时再预取下一首，保证换曲时直链是新鲜的。 */
        const val ONLINE_QUEUE_PREFETCH_AHEAD_MS = 45_000L
        /** 片段切换之间的静音间隔。 */
        const val CLIP_GAP_MS = 700L
        const val PLAYBACK_MEMORY_SAVE_INTERVAL_MS = 5_000L
        const val MAX_LYRIC_OFFSET_MS = 3_000L
        const val LYRIC_OFFSET_SAVE_DEBOUNCE_MS = 250L
        const val PLAYBACK_FADE_STEPS = 12
        const val PLAYBACK_FADE_STEP_MS = 20L
        const val PLAYBACK_FADE_MIN_VOLUME = 0.001f
        const val MAX_LISTENING_STEP_MS = 1_500L
        const val LISTENING_FLUSH_MS = 5_000L
        const val ARTWORK_LOAD_CONCURRENCY = 3
        /** 封面解码结果攒多久一起提交（毫秒）：太短会频繁重组，太长会觉得封面出来慢。 */
        const val ARTWORK_FLUSH_INTERVAL_MS = 120L
        const val ARTWORK_THUMBNAIL_SIZE_PX = 200
        const val LIBRARY_ARTWORK_CACHE_SIZE = 64
        const val MIN_KARAOKE_DRAFT_DURATION_MS = 1_000L
        /** 系统媒体控件封面的最大边长（px）：超过就按此限宽解码再压成 JPEG。 */
        const val SESSION_ARTWORK_MAX_SIZE_PX = 1024
    }
}
