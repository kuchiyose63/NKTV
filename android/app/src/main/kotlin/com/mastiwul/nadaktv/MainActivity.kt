package com.mastiwul.nadaktv

import android.Manifest
import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.MethodChannel
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread
import kotlin.math.abs

class MainActivity : FlutterActivity() {
    private val CHANNEL = "com.mastiwul.nadaktv/audio"
    private val REQ_AUDIO = 1001
    private val REQ_LRC = 1002
    private val REQ_WEB_VOCAL = 1003
    private val REQ_MIC_PERM = 2001

    private var pendingResult: MethodChannel.Result? = null

    private var previewPlayer: MediaPlayer? = null
    private var playingPreviewName: String = ""
    private var selectedAudioUri: Uri? = null
    private var selectedSongTitle: String = "Musik_Karaoke"
    private var songDurationMs: Long = 1L

    @Volatile private var ytDlReady = false
    @Volatile private var ytDownloadProgress: Float = 0f
    @Volatile private var ytDownloadStatus: String = ""
    @Volatile private var isMusicPlaying = false
    @Volatile private var stopMusicThread = false
    @Volatile private var currentPositionMs: Long = 0L
    @Volatile private var seekTargetMs: Long = -1L
    @Volatile private var musicGain: Float = 1.0f

    @Volatile private var isRecording = false
    private var recordedPath: String? = null
    private var mixedPath: String? = null
    @Volatile private var currentMicLevel: Double = 0.0

    private var noiseCutEnabled = false
    private var echoCancelEnabled = false
    private var reverbEnabled = false
    private var liveMonitorEnabled = false
    private var micBoostGain = 2.8f
    private var audioOutputMode = "auto"

    private var activeAudioTrack: AudioTrack? = null
    private var activeMonitorTrack: AudioTrack? = null

    private fun ensureYoutubeDlInit() {
        if (ytDlReady) return
        YoutubeDL.getInstance().init(this)
        FFmpeg.getInstance().init(this)
        try {
            YoutubeDL.getInstance().updateYoutubeDL(this)
        } catch (_: Throwable) {
            // Lanjut pakai binary bawaan jika gagal update
        }
        ytDlReady = true
    }

    private fun getInstrumentalDir(): File {
        val publicMusic = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC)
        val dir = File(publicMusic, "NadaKTV/Instrumental")
        if (!dir.exists()) dir.mkdirs()
        return if (dir.exists() && dir.canWrite()) dir else {
            val fallback = File(getExternalFilesDir(Environment.DIRECTORY_MUSIC) ?: filesDir, "NadaKTV/Instrumental")
            if (!fallback.exists()) fallback.mkdirs()
            fallback
        }
    }

    private fun getRecordingsDir(): File {
        val publicMusic = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC)
        val dir = File(publicMusic, "NadaKTV/Recordings")
        if (!dir.exists()) dir.mkdirs()
        return if (dir.exists() && dir.canWrite()) dir else {
            val fallback = File(getExternalFilesDir(Environment.DIRECTORY_MUSIC) ?: filesDir, "NadaKTV/Recordings")
            if (!fallback.exists()) fallback.mkdirs()
            fallback
        }
    }

    private fun saveFileToPublicMusic(srcFile: File, subFolder: String): Pair<Uri, String> {
        val fileName = srcFile.name
        val mimeType = when {
            fileName.endsWith(".mp3", ignoreCase = true) -> "audio/mpeg"
            fileName.endsWith(".m4a", ignoreCase = true) -> "audio/mp4"
            fileName.endsWith(".wav", ignoreCase = true) -> "audio/wav"
            else -> "audio/mpeg"
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            var insertedUri: Uri? = null
            try {
                val values = ContentValues().apply {
                    put(MediaStore.Audio.Media.DISPLAY_NAME, fileName)
                    put(MediaStore.Audio.Media.MIME_TYPE, mimeType)
                    put(MediaStore.Audio.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MUSIC}/NadaKTV/$subFolder")
                    put(MediaStore.Audio.Media.IS_PENDING, 1)
                }
                insertedUri = contentResolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values)
                if (insertedUri != null) {
                    contentResolver.openOutputStream(insertedUri)?.use { outStream ->
                        FileInputStream(srcFile).use { inStream ->
                            inStream.copyTo(outStream)
                        }
                    } ?: throw Exception("Output stream null")

                    val doneValues = ContentValues().apply {
                        put(MediaStore.Audio.Media.IS_PENDING, 0)
                    }
                    contentResolver.update(insertedUri, doneValues, null, null)

                    var realPath = ""
                    try {
                        contentResolver.query(
                            insertedUri,
                            arrayOf(MediaStore.Audio.Media.DATA),
                            null,
                            null,
                            null
                        )?.use { cursor ->
                            if (cursor.moveToFirst()) {
                                val idx = cursor.getColumnIndex(MediaStore.Audio.Media.DATA)
                                if (idx >= 0) realPath = cursor.getString(idx) ?: ""
                            }
                        }
                    } catch (_: Exception) {}

                    return Pair(insertedUri, if (realPath.isNotBlank()) realPath else insertedUri.toString())
                }
            } catch (_: Exception) {
                if (insertedUri != null) {
                    try { contentResolver.delete(insertedUri, null, null) } catch (_: Exception) {}
                }
            }
        }

        // Fallback pre-Android 10 atau folder privat aplikasi jika MediaStore gagal
        val targetDir = if (subFolder == "Recordings") getRecordingsDir() else getInstrumentalDir()
        val dest = File(targetDir, fileName)
        return try {
            srcFile.copyTo(dest, overwrite = true)
            Pair(Uri.fromFile(dest), dest.absolutePath)
        } catch (_: Exception) {
            val fallbackDir = File(getExternalFilesDir(Environment.DIRECTORY_MUSIC) ?: filesDir, "NadaKTV/$subFolder")
            if (!fallbackDir.exists()) fallbackDir.mkdirs()
            val fallbackDest = File(fallbackDir, fileName)
            srcFile.copyTo(fallbackDest, overwrite = true)
            Pair(Uri.fromFile(fallbackDest), fallbackDest.absolutePath)
        }
    }

    private fun datePrefix(): String {
        return SimpleDateFormat("yyyy-MM-dd_HHmm", Locale.US).format(Date())
    }

    private fun findOutputDevice(mode: String): AudioDeviceInfo? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return null
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val outputs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        return when (mode) {
            "speaker" -> outputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
            "bluetooth" -> outputs.firstOrNull {
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                    it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
            }
            else -> null
        }
    }

    private fun findWiredOrUsbMic(): AudioDeviceInfo? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return null
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val inputs = am.getDevices(AudioManager.GET_DEVICES_INPUTS)
        return inputs.firstOrNull {
            it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                it.type == AudioDeviceInfo.TYPE_USB_HEADSET
        }
    }

    private fun applyOutputRouting() {
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        when (audioOutputMode) {
            "speaker" -> {
                am.mode = AudioManager.MODE_IN_COMMUNICATION
                am.isSpeakerphoneOn = true
            }
            else -> {
                am.mode = AudioManager.MODE_NORMAL
                am.isSpeakerphoneOn = false
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val dev = findOutputDevice(audioOutputMode)
            activeAudioTrack?.preferredDevice = dev
            activeMonitorTrack?.preferredDevice = dev
        }
    }

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)

        MethodChannel(flutterEngine.dartExecutor.binaryMessenger, CHANNEL).setMethodCallHandler { call, result ->
            when (call.method) {
                "saveYtApiKey" -> {
                    val key = call.argument<String>("apiKey")?.trim() ?: ""
                    val prefs = getSharedPreferences("nadaktv_prefs", Context.MODE_PRIVATE)
                    if (key.isEmpty()) {
                        prefs.edit().remove("yt_api_key").apply()
                    } else {
                        prefs.edit().putString("yt_api_key", key).apply()
                    }
                    result.success(true)
                }

                "getYtApiKey" -> {
                    val prefs = getSharedPreferences("nadaktv_prefs", Context.MODE_PRIVATE)
                    result.success(prefs.getString("yt_api_key", "") ?: "")
                }

                "getDownloadProgress" -> {
                    result.success(
                        mapOf(
                            "progress" to ytDownloadProgress.toDouble(),
                            "status" to ytDownloadStatus
                        )
                    )
                }

                "pickAudio" -> {
                    pendingResult = result
                    val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
                        type = "audio/*"
                        addCategory(Intent.CATEGORY_OPENABLE)
                    }
                    startActivityForResult(Intent.createChooser(intent, "Pilih File MP3 Karaoke"), REQ_AUDIO)
                }

                "pickLrc" -> {
                    pendingResult = result
                    val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
                        type = "*/*"
                        addCategory(Intent.CATEGORY_OPENABLE)
                    }
                    startActivityForResult(Intent.createChooser(intent, "Pilih File Lirik (.lrc)"), REQ_LRC)
                }

                "openWebVocalRemover" -> {
                    pendingResult = result
                    val intent = Intent(this, WebVocalRemoverActivity::class.java)
                    startActivityForResult(intent, REQ_WEB_VOCAL)
                }

                "listSavedInstrumentals" -> {
                    try {
                        val dirs = listOf(
                            getInstrumentalDir(),
                            File(getExternalFilesDir(Environment.DIRECTORY_MUSIC) ?: filesDir, "NadaKTV/Instrumental")
                        )
                        val seen = HashSet<String>()
                        val files = ArrayList<File>()
                        for (d in dirs) {
                            d.listFiles()
                                ?.filter { it.isFile && (it.name.endsWith(".wav") || it.name.endsWith(".mp3") || it.name.endsWith(".m4a")) }
                                ?.forEach { f ->
                                    if (seen.add(f.absolutePath)) files.add(f)
                                }
                        }
                        files.sortByDescending { it.lastModified() }
                        val list = ArrayList<HashMap<String, Any>>()
                        for (f in files) {
                            list.add(hashMapOf(
                                "name" to f.name,
                                "path" to f.absolutePath,
                                "sizeKb" to (f.length() / 1024L).toInt()
                            ))
                        }
                        result.success(list)
                    } catch (e: Exception) {
                        result.error("LIST_ERR", e.message ?: "Gagal membaca koleksi instrumental", null)
                    }
                }

                "listSavedRecordings" -> {
                    try {
                        val dirs = listOf(
                            getRecordingsDir(),
                            File(getExternalFilesDir(Environment.DIRECTORY_MUSIC) ?: filesDir, "NadaKTV/Recordings")
                        )
                        val seen = HashSet<String>()
                        val files = ArrayList<File>()
                        for (d in dirs) {
                            d.listFiles()
                                ?.filter { it.isFile && (it.name.endsWith(".wav") || it.name.endsWith(".mp3") || it.name.endsWith(".m4a")) }
                                ?.forEach { f ->
                                    if (seen.add(f.absolutePath)) files.add(f)
                                }
                        }
                        files.sortByDescending { it.lastModified() }
                        val list = ArrayList<HashMap<String, Any>>()
                        for (f in files) {
                            list.add(hashMapOf(
                                "name" to f.name,
                                "path" to f.absolutePath,
                                "sizeKb" to (f.length() / 1024L).toInt()
                            ))
                        }
                        result.success(list)
                    } catch (e: Exception) {
                        result.error("LIST_REC_ERR", e.message ?: "Gagal membaca koleksi rekaman", null)
                    }
                }

                "deleteSavedFile" -> {
                    val path = call.argument<String>("path") ?: ""
                    val f = File(path)
                    if (f.exists() && f.delete()) result.success(true)
                    else result.error("DEL_ERR", "Gagal menghapus file", null)
                }

                "loadAudioFile" -> {
                    val path = call.argument<String>("path") ?: ""
                    val f = File(path)
                    if (!f.exists()) {
                        result.error("NOT_FOUND", "File tidak ditemukan", null)
                        return@setMethodCallHandler
                    }
                    try {
                        stopMusicThread = true
                        isMusicPlaying = false
                        selectedAudioUri = Uri.fromFile(f)
                        selectedSongTitle = f.nameWithoutExtension
                        currentPositionMs = 0L
                        seekTargetMs = -1L

                        val mmr = MediaMetadataRetriever()
                        mmr.setDataSource(f.absolutePath)
                        songDurationMs = (mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 1L).coerceAtLeast(1L)
                        mmr.release()

                        result.success(mapOf("title" to f.name, "duration" to songDurationMs.toInt()))
                    } catch (e: Exception) {
                        result.error("LOAD_ERR", e.message ?: "Gagal memuat file", null)
                    }
                }

                "searchYouTube" -> {
                    val query = call.argument<String>("query")?.trim() ?: ""
                    val apiKey = call.argument<String>("apiKey")?.trim() ?: ""
                    if (query.isEmpty() || apiKey.isEmpty()) {
                        result.error("YT_INVALID", "Masukkan kata kunci & YouTube API v3 Key", null)
                        return@setMethodCallHandler
                    }
                    getSharedPreferences("nadaktv_prefs", Context.MODE_PRIVATE)
                        .edit()
                        .putString("yt_api_key", apiKey)
                        .apply()

                    thread(start = true) {
                        try {
                            val encQ = URLEncoder.encode(query, "UTF-8")
                            val urlStr = "https://www.googleapis.com/youtube/v3/search?part=snippet&type=video&maxResults=10&q=$encQ&key=$apiKey"
                            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                                requestMethod = "GET"
                                connectTimeout = 10000
                                readTimeout = 10000
                            }
                            if (conn.responseCode != 200) throw Exception("YouTube API error HTTP ${conn.responseCode}")
                            val body = BufferedReader(InputStreamReader(conn.inputStream)).use { it.readText() }
                            conn.disconnect()

                            val items = JSONObject(body).optJSONArray("items") ?: JSONArray()
                            val list = ArrayList<HashMap<String, Any>>()
                            for (i in 0 until items.length()) {
                                val obj = items.getJSONObject(i)
                                val videoId = obj.optJSONObject("id")?.optString("videoId", "") ?: ""
                                val snippet = obj.optJSONObject("snippet") ?: continue
                                if (videoId.isEmpty()) continue
                                list.add(hashMapOf(
                                    "videoId" to videoId,
                                    "title" to snippet.optString("title", "-"),
                                    "channel" to snippet.optString("channelTitle", "-")
                                ))
                            }
                            runOnUiThread { result.success(list) }
                        } catch (t: Throwable) {
                            runOnUiThread { result.error("YT_ERR", "${t.javaClass.simpleName}: ${t.message ?: "Gagal mencari di YouTube"}", null) }
                        }
                    }
                }

                "downloadYouTubeAudio" -> {
                    val videoId = call.argument<String>("videoId")?.trim() ?: ""
                    val titleRaw = call.argument<String>("title")?.trim() ?: "YT_Audio"
                    if (videoId.isEmpty()) {
                        result.error("YT_DL_INVALID", "Video ID kosong", null)
                        return@setMethodCallHandler
                    }
                    ytDownloadProgress = 0f
                    ytDownloadStatus = "Menyiapkan yt-dlp..."
                    thread(start = true) {
                        val tempDir = File(cacheDir, "yt_dl_${System.currentTimeMillis()}")
                        try {
                            ensureYoutubeDlInit()
                            tempDir.mkdirs()

                            val safeTitle = titleRaw.replace(Regex("[^a-zA-Z0-9_-]"), "_").take(32)
                            val outTemplate = File(tempDir, "${datePrefix()}_${safeTitle}.%(ext)s").absolutePath

                            val strategies: List<Pair<String, String?>> = listOf(
                                "android_vr" to "youtube:player_client=android_vr",
                                "web_embedded" to "youtube:player_client=web_embedded",
                                "web_safari" to "youtube:player_client=web_safari",
                                "default" to null
                            )

                            var downloaded = false
                            var lastError: Throwable? = null

                            for ((label, extractorArg) in strategies) {
                                try {
                                    tempDir.listFiles()?.forEach { it.delete() }
                                    ytDownloadProgress = 0f
                                    ytDownloadStatus = "Mencoba jalur $label..."
                                    val request = YoutubeDLRequest("https://youtu.be/$videoId").apply {
                                        if (extractorArg != null) {
                                            addOption("--extractor-args", extractorArg)
                                        }
                                        addOption("-f", "bestaudio/best")
                                        addOption("-x")
                                        addOption("--audio-format", "mp3")
                                        addOption("--audio-quality", "192K")
                                        addOption("--no-playlist")
                                        addOption("-o", outTemplate)
                                    }
                                    YoutubeDL.getInstance().execute(request) { progress, eta, _ ->
                                        ytDownloadProgress = progress.coerceIn(0f, 100f)
                                        ytDownloadStatus = if (progress >= 99.5f) {
                                            "Mengonversi ke MP3..."
                                        } else {
                                            "[$label] ${progress.toInt()}% (sisa ~${eta}d)"
                                        }
                                    }
                                    downloaded = true
                                    break
                                } catch (t: Throwable) {
                                    lastError = t
                                }
                            }

                            if (!downloaded) {
                                throw lastError ?: Exception("Semua jalur download gagal")
                            }

                            val tempFile = tempDir.listFiles()
                                ?.filter {
                                    it.isFile && (it.name.endsWith(".mp3", ignoreCase = true) || it.name.endsWith(".m4a", ignoreCase = true))
                                }
                                ?.maxByOrNull { it.lastModified() }

                            if (tempFile != null && tempFile.exists()) {
                                ytDownloadProgress = 99f
                                ytDownloadStatus = "Menyimpan ke Music/NadaKTV..."

                                val (savedUri, savedPath) = saveFileToPublicMusic(tempFile, "Instrumental")

                                stopMusicThread = true
                                isMusicPlaying = false
                                selectedAudioUri = savedUri
                                selectedSongTitle = tempFile.nameWithoutExtension
                                currentPositionMs = 0L
                                seekTargetMs = -1L

                                val mmr = MediaMetadataRetriever()
                                mmr.setDataSource(this, savedUri)
                                songDurationMs = (mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 1L).coerceAtLeast(1L)
                                mmr.release()

                                ytDownloadProgress = 100f
                                ytDownloadStatus = "Selesai"

                                val displayName = tempFile.name
                                runOnUiThread {
                                    result.success(mapOf(
                                        "title" to displayName,
                                        "path" to savedPath,
                                        "duration" to songDurationMs.toInt()
                                    ))
                                }
                            } else {
                                ytDownloadStatus = "Gagal"
                                runOnUiThread { result.error("YT_DL_EMPTY", "File hasil download tidak ditemukan", null) }
                            }
                        } catch (t: Throwable) {
                            ytDownloadStatus = "Error"
                            runOnUiThread {
                                result.error("YT_DL_ERR", "${t.javaClass.simpleName}: ${t.message ?: "Gagal mengunduh audio YouTube"}", null)
                            }
                        } finally {
                            try { tempDir.deleteRecursively() } catch (_: Exception) {}
                        }
                    }
                }

                "searchLyricsList" -> {
                    val title = call.argument<String>("title")?.trim() ?: ""
                    val artist = call.argument<String>("artist")?.trim() ?: ""
                    if (title.isEmpty()) {
                        result.error("EMPTY_TITLE", "Masukkan judul lagu terlebih dahulu", null)
                        return@setMethodCallHandler
                    }
                    thread(start = true) {
                        try {
                            val list = searchOnlineLyricsList(title, artist)
                            runOnUiThread { result.success(list) }
                        } catch (e: Exception) {
                            runOnUiThread {
                                result.error("LRC_SEARCH_ERR", e.message ?: "Gagal mencari lirik", null)
                            }
                        }
                    }
                }

                "applySelectedLrc" -> {
                    val syncedLrc = call.argument<String>("syncedLyrics") ?: ""
                    val plainLrc = call.argument<String>("plainLyrics") ?: ""
                    val trackName = call.argument<String>("trackName") ?: "Track"
                    val artistName = call.argument<String>("artistName") ?: "Artist"

                    try {
                        val lines = ArrayList<HashMap<String, Any>>()
                        var isSynced = false

                        if (syncedLrc.isNotBlank()) {
                            isSynced = true
                            lines.addAll(parseLrcText(syncedLrc))
                            val safeName = if (selectedSongTitle.isNotBlank() && selectedSongTitle != "Musik_Karaoke") {
                                selectedSongTitle.replace(Regex("[^a-zA-Z0-9_-]"), "_")
                            } else {
                                "${trackName}_${artistName}".replace(Regex("[^a-zA-Z0-9_-]"), "_")
                            }
                            File(getInstrumentalDir(), "$safeName.lrc").writeText(syncedLrc)
                        } else if (plainLrc.isNotBlank()) {
                            val rawLines = plainLrc.split("\n")
                            for (i in rawLines.indices) {
                                val txt = rawLines[i].trim()
                                if (txt.isNotEmpty()) {
                                    lines.add(hashMapOf("timeMs" to i * 3000L, "text" to txt))
                                }
                            }
                        }

                        result.success(hashMapOf("lines" to lines, "isSynced" to isSynced))
                    } catch (e: Exception) {
                        result.error("APPLY_LRC_ERR", e.message ?: "Gagal memuat lirik terpilih", null)
                    }
                }

                "playPauseMusic" -> {
                    val uri = selectedAudioUri
                    if (uri == null) {
                        result.error("NO_AUDIO", "Pilih file MP3 terlebih dahulu", null)
                    } else {
                        if (isMusicPlaying) {
                            isMusicPlaying = false
                            result.success(false)
                        } else {
                            if (stopMusicThread || currentPositionMs >= songDurationMs) {
                                if (currentPositionMs >= songDurationMs) currentPositionMs = 0L
                                startCleanMusicPlayer(uri)
                            }
                            isMusicPlaying = true
                            result.success(true)
                        }
                    }
                }

                "seekMusic" -> {
                    val posMs = call.argument<Int>("positionMs") ?: 0
                    seekTargetMs = posMs.toLong()
                    currentPositionMs = posMs.toLong()
                    result.success(true)
                }

                "setMusicGain" -> {
                    val g = (call.argument<Double>("gain") ?: 1.0).toFloat()
                    musicGain = g.coerceIn(0.0f, 1.5f)
                    result.success(true)
                }

                "setAudioOutputMode" -> {
                    audioOutputMode = call.argument<String>("mode") ?: "auto"
                    applyOutputRouting()
                    result.success(true)
                }

                "getMusicState" -> {
                    val isPrev = previewPlayer?.isPlaying == true
                    result.success(
                        mapOf(
                            "isPlaying" to isMusicPlaying,
                            "position" to currentPositionMs.toInt(),
                            "duration" to songDurationMs.toInt().coerceAtLeast(1),
                            "micLevel" to currentMicLevel,
                            "isRecording" to isRecording,
                            "isPreviewPlaying" to isPrev,
                            "previewName" to (if (isPrev) playingPreviewName else "")
                        )
                    )
                }

                "setMicOptions" -> {
                    noiseCutEnabled = call.argument<Boolean>("noiseCut") ?: false
                    echoCancelEnabled = call.argument<Boolean>("echoCancel") ?: false
                    reverbEnabled = call.argument<Boolean>("reverb") ?: false
                    liveMonitorEnabled = call.argument<Boolean>("liveMonitor") ?: false
                    micBoostGain = (call.argument<Double>("micBoost") ?: 2.8).toFloat().coerceIn(1.0f, 4.0f)
                    result.success(true)
                }

                "toggleRecord" -> {
                    if (isRecording) {
                        isRecording = false
                        result.success(mapOf("recording" to false, "path" to (recordedPath ?: "")))
                    } else {
                        val hasPerm = ContextCompat.checkSelfPermission(
                            this,
                            Manifest.permission.RECORD_AUDIO
                        ) == PackageManager.PERMISSION_GRANTED
                        if (!hasPerm) {
                            ActivityCompat.requestPermissions(
                                this,
                                arrayOf(Manifest.permission.RECORD_AUDIO),
                                REQ_MIC_PERM
                            )
                            result.error("PERM_REQUIRED", "Izinkan akses mikrofon terlebih dahulu", null)
                        } else {
                            startProMicRecording()
                            result.success(mapOf("recording" to true, "path" to (recordedPath ?: "")))
                        }
                    }
                }

                "playFileByPath" -> {
                    val path = call.argument<String>("path") ?: ""
                    val name = File(path).name
                    if (path.isEmpty() || !File(path).exists()) {
                        result.error("NOT_FOUND", "File tidak ditemukan", null)
                        return@setMethodCallHandler
                    }
                    playStopMediaPath(path, name, result)
                }

                "stopPreview" -> {
                    try {
                        previewPlayer?.stop()
                        previewPlayer?.release()
                    } catch (_: Exception) {}
                    previewPlayer = null
                    playingPreviewName = ""
                    result.success(true)
                }

                "mixKaraoke" -> {
                    val musicVol = (call.argument<Double>("musicVol") ?: 0.65).toFloat()
                    val vocalVol = (call.argument<Double>("vocalVol") ?: 1.6).toFloat()
                    val vocalFilePath = recordedPath
                    val audioUri = selectedAudioUri

                    if (audioUri == null || vocalFilePath == null || !File(vocalFilePath).exists()) {
                        result.error("MISSING", "Pilih MP3 dan rekam vokal terlebih dahulu", null)
                        return@setMethodCallHandler
                    }

                    thread(start = true) {
                        try {
                            val outPath = mixVocalWithMusicM4a(audioUri, File(vocalFilePath), musicVol, vocalVol)
                            mixedPath = outPath
                            runOnUiThread { result.success(outPath) }
                        } catch (e: Exception) {
                            runOnUiThread { result.error("MIX_ERR", "Gagal menggabungkan audio: ${e.message}", null) }
                        }
                    }
                }

                else -> result.notImplemented()
            }
        }
    }

    private fun playStopMediaPath(path: String, name: String, result: MethodChannel.Result) {
        val pp = previewPlayer
        if (pp != null && pp.isPlaying && playingPreviewName == name) {
            pp.stop()
            pp.release()
            previewPlayer = null
            playingPreviewName = ""
            result.success(false)
        } else {
            previewPlayer?.release()
            playingPreviewName = name
            previewPlayer = MediaPlayer().apply {
                setDataSource(path)
                prepare()
                setOnCompletionListener {
                    previewPlayer?.release()
                    previewPlayer = null
                    playingPreviewName = ""
                }
                start()
            }
            result.success(true)
        }
    }

    private fun startCleanMusicPlayer(audioUri: Uri) {
        stopMusicThread = false
        applyOutputRouting()
        thread(start = true) {
            var extractor: MediaExtractor? = null
            var codec: MediaCodec? = null
            var audioTrack: AudioTrack? = null

            try {
                extractor = MediaExtractor()
                extractor.setDataSource(this, audioUri, null)

                var trackIndex = -1
                var format: MediaFormat? = null
                for (i in 0 until extractor.trackCount) {
                    val f = extractor.getTrackFormat(i)
                    val mime = f.getString(MediaFormat.KEY_MIME) ?: ""
                    if (mime.startsWith("audio/")) {
                        trackIndex = i
                        format = f
                        break
                    }
                }
                if (trackIndex < 0 || format == null) return@thread

                extractor.selectTrack(trackIndex)
                val mime = format.getString(MediaFormat.KEY_MIME)!!
                val sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)

                val outChannelConfig = AudioFormat.CHANNEL_OUT_STEREO
                val minBuf = AudioTrack.getMinBufferSize(sampleRate, outChannelConfig, AudioFormat.ENCODING_PCM_16BIT)

                audioTrack = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(if (audioOutputMode == "speaker") AudioAttributes.USAGE_VOICE_COMMUNICATION else AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(sampleRate)
                            .setChannelMask(outChannelConfig)
                            .build()
                    )
                    .setBufferSizeInBytes(minBuf * 2)
                    .build()
                activeAudioTrack = audioTrack
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    audioTrack.preferredDevice = findOutputDevice(audioOutputMode)
                }
                audioTrack.play()

                codec = MediaCodec.createDecoderByType(mime)
                codec.configure(format, null, null, 0)
                codec.start()

                val info = MediaCodec.BufferInfo()
                var isEOS = false
                var outShorts = ShortArray(4096)

                while (!stopMusicThread) {
                    if (!isMusicPlaying) {
                        Thread.sleep(25)
                        continue
                    }

                    val pendingSeek = seekTargetMs
                    if (pendingSeek >= 0L) {
                        extractor.seekTo(pendingSeek * 1000L, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                        codec.flush()
                        isEOS = false
                        seekTargetMs = -1L
                    }

                    if (!isEOS) {
                        val inIdx = codec.dequeueInputBuffer(5000)
                        if (inIdx >= 0) {
                            val inBuf = codec.getInputBuffer(inIdx)!!
                            val sampleSize = extractor.readSampleData(inBuf, 0)
                            if (sampleSize < 0) {
                                codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                isEOS = true
                            } else {
                                codec.queueInputBuffer(inIdx, 0, sampleSize, extractor.sampleTime, 0)
                                extractor.advance()
                            }
                        }
                    }

                    val outIdx = codec.dequeueOutputBuffer(info, 5000)
                    if (outIdx >= 0) {
                        val outBuf = codec.getOutputBuffer(outIdx)!!
                        outBuf.order(ByteOrder.LITTLE_ENDIAN)
                        currentPositionMs = info.presentationTimeUs / 1000L

                        val gain = musicGain
                        var writeCount = 0

                        while (outBuf.remaining() >= 2 * channels) {
                            val lRaw: Float
                            val rRaw: Float
                            if (channels >= 2) {
                                lRaw = outBuf.short.toFloat()
                                rRaw = outBuf.short.toFloat()
                                for (c in 2 until channels) {
                                    if (outBuf.remaining() >= 2) outBuf.short
                                }
                            } else {
                                val m = outBuf.short.toFloat()
                                lRaw = m
                                rRaw = m
                            }

                            if (writeCount + 2 > outShorts.size) {
                                outShorts = outShorts.copyOf(outShorts.size * 2)
                            }
                            outShorts[writeCount++] = (lRaw * gain).coerceIn(-32767f, 32767f).toInt().toShort()
                            outShorts[writeCount++] = (rRaw * gain).coerceIn(-32767f, 32767f).toInt().toShort()
                        }

                        if (writeCount > 0) {
                            audioTrack.write(outShorts, 0, writeCount)
                        }

                        codec.releaseOutputBuffer(outIdx, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            isMusicPlaying = false
                            break
                        }
                    }
                }
            } catch (_: Exception) {
                isMusicPlaying = false
            } finally {
                activeAudioTrack = null
                stopMusicThread = true
                isMusicPlaying = false
                try {
                    audioTrack?.stop()
                    audioTrack?.release()
                    codec?.stop()
                    codec?.release()
                    extractor?.release()
                } catch (_: Exception) {}
            }
        }
    }

    private fun startProMicRecording() {
        val sampleRate = 44100
        val channelConfig = AudioFormat.CHANNEL_IN_MONO
        val audioFormat = AudioFormat.ENCODING_PCM_16BIT
        val minBufSize = AudioRecord.getMinBufferSize(sampleRate, channelConfig, audioFormat)
        val bufferSize = (minBufSize * 2).coerceAtLeast(4096)

        val tempWav = File(cacheDir, "temp_vocal_${System.currentTimeMillis()}.wav")
        val finalM4a = File(getRecordingsDir(), "${datePrefix()}_Rekaman.m4a")
        recordedPath = finalM4a.absolutePath
        mixedPath = null
        isRecording = true

        applyOutputRouting()

        thread(start = true) {
            var recorder: AudioRecord? = null
            var monitorTrack: AudioTrack? = null
            var ns: NoiseSuppressor? = null
            var aec: AcousticEchoCanceler? = null
            var agc: AutomaticGainControl? = null

            try {
                val source = if (audioOutputMode == "speaker") {
                    MediaRecorder.AudioSource.VOICE_COMMUNICATION
                } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    MediaRecorder.AudioSource.UNPROCESSED
                } else {
                    MediaRecorder.AudioSource.MIC
                }

                recorder = try {
                    AudioRecord(source, sampleRate, channelConfig, audioFormat, bufferSize).also {
                        if (it.state != AudioRecord.STATE_INITIALIZED) throw IllegalStateException()
                    }
                } catch (_: Exception) {
                    AudioRecord(MediaRecorder.AudioSource.MIC, sampleRate, channelConfig, audioFormat, bufferSize)
                }

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && audioOutputMode == "speaker") {
                    findWiredOrUsbMic()?.let { recorder.preferredDevice = it }
                }

                val sessionId = recorder.audioSessionId
                if (noiseCutEnabled && NoiseSuppressor.isAvailable()) {
                    ns = NoiseSuppressor.create(sessionId)?.apply { enabled = true }
                }
                if ((echoCancelEnabled || audioOutputMode == "speaker") && AcousticEchoCanceler.isAvailable()) {
                    aec = AcousticEchoCanceler.create(sessionId)?.apply { enabled = true }
                }
                if (AutomaticGainControl.isAvailable()) {
                    agc = AutomaticGainControl.create(sessionId)?.apply { enabled = true }
                }

                if (liveMonitorEnabled) {
                    val monBuf = AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
                    val tb = AudioTrack.Builder()
                        .setAudioAttributes(
                            AudioAttributes.Builder()
                                .setUsage(if (audioOutputMode == "speaker") AudioAttributes.USAGE_VOICE_COMMUNICATION else AudioAttributes.USAGE_MEDIA)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                                .build()
                        )
                        .setAudioFormat(
                            AudioFormat.Builder()
                                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                                .setSampleRate(sampleRate)
                                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                                .build()
                        )
                        .setBufferSizeInBytes(monBuf * 2)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        tb.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                    }
                    monitorTrack = tb.build()
                    activeMonitorTrack = monitorTrack
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        monitorTrack.preferredDevice = findOutputDevice(audioOutputMode)
                    }
                    monitorTrack.play()
                }

                val fos = FileOutputStream(tempWav)
                writeWavHeader(fos, sampleRate, 1, 16, 0)

                val buffer = ShortArray(bufferSize / 2)
                val byteBuffer = ByteArray(buffer.size * 2)
                val delaySamples = (sampleRate * 0.085).toInt()
                val echoBuffer = FloatArray(delaySamples)
                var echoIndex = 0
                var prevIn = 0f
                var prevOut = 0f
                var totalBytes = 0L

                recorder.startRecording()

                while (isRecording) {
                    val read = recorder.read(buffer, 0, buffer.size)
                    if (read > 0) {
                        var peak = 0
                        val boost = micBoostGain
                        for (i in 0 until read) {
                            val raw = buffer[i].toFloat()
                            val hp = 0.985f * (prevOut + raw - prevIn)
                            prevIn = raw
                            prevOut = hp

                            var sample = hp * boost
                            if (reverbEnabled) {
                                val delayed = echoBuffer[echoIndex]
                                sample += delayed * 0.22f
                                echoBuffer[echoIndex] = sample
                                echoIndex = (echoIndex + 1) % delaySamples
                            }
                            val limited = if (abs(sample) > 26000f) {
                                val sign = if (sample >= 0f) 1f else -1f
                                sign * (26000f + (abs(sample) - 26000f) * 0.25f)
                            } else {
                                sample
                            }
                            val clamped = limited.coerceIn(-32767f, 32767f).toInt().toShort()
                            buffer[i] = clamped
                            if (abs(clamped.toInt()) > peak) peak = abs(clamped.toInt())
                            byteBuffer[i * 2] = (clamped.toInt() and 0xFF).toByte()
                            byteBuffer[i * 2 + 1] = ((clamped.toInt() shr 8) and 0xFF).toByte()
                        }
                        if (liveMonitorEnabled) {
                            monitorTrack?.write(buffer, 0, read)
                        }
                        fos.write(byteBuffer, 0, read * 2)
                        totalBytes += read * 2
                        currentMicLevel = (peak / 32767.0).coerceIn(0.0, 1.0)
                    }
                }

                fos.close()
                updateWavHeader(tempWav, totalBytes)
                encodePcmWavToM4a(tempWav, finalM4a, sampleRate, 1)
                tempWav.delete()
            } catch (_: Exception) {
                isRecording = false
            } finally {
                activeMonitorTrack = null
                currentMicLevel = 0.0
                try {
                    monitorTrack?.stop()
                    monitorTrack?.release()
                    recorder?.stop()
                    recorder?.release()
                    ns?.release()
                    aec?.release()
                    agc?.release()
                } catch (_: Exception) {}
            }
        }
    }

    private fun mixVocalWithMusicM4a(audioUri: Uri, vocalFile: File, musicVol: Float, vocalVol: Float): String {
        val sampleRate = 44100
        val tempMixWav = File(cacheDir, "temp_mix_${System.currentTimeMillis()}.wav")
        val finalM4a = File(getRecordingsDir(), "${datePrefix()}_Mix.m4a")

        val vocalPcmFile = File(cacheDir, "temp_v_pcm_${System.currentTimeMillis()}.pcm")
        decodeToMonoPcm(Uri.fromFile(vocalFile), vocalPcmFile)

        val extractor = MediaExtractor()
        extractor.setDataSource(this, audioUri, null)
        var trackIndex = -1
        var format: MediaFormat? = null
        for (i in 0 until extractor.trackCount) {
            val f = extractor.getTrackFormat(i)
            val mime = f.getString(MediaFormat.KEY_MIME) ?: ""
            if (mime.startsWith("audio/")) {
                trackIndex = i
                format = f
                break
            }
        }
        if (trackIndex < 0 || format == null) {
            extractor.release()
            vocalPcmFile.delete()
            throw Exception("Track audio musik tidak ditemukan")
        }

        extractor.selectTrack(trackIndex)
        val mime = format.getString(MediaFormat.KEY_MIME)!!
        val channels = if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else 2
        val codec = MediaCodec.createDecoderByType(mime)
        codec.configure(format, null, null, 0)
        codec.start()

        val vocalIn = FileInputStream(vocalPcmFile)
        val outFos = FileOutputStream(tempMixWav)
        writeWavHeader(outFos, sampleRate, 1, 16, 0)

        val info = MediaCodec.BufferInfo()
        val vocalBytes = ByteArray(2)
        val outBuf = ByteArray(4096)
        var outPos = 0
        var totalOutBytes = 0L
        var isEOS = false
        var sawVocalEnd = false

        while (!sawVocalEnd) {
            if (!isEOS) {
                val inIdx = codec.dequeueInputBuffer(5000)
                if (inIdx >= 0) {
                    val buf = codec.getInputBuffer(inIdx)!!
                    val sampleSize = extractor.readSampleData(buf, 0)
                    if (sampleSize < 0) {
                        codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        isEOS = true
                    } else {
                        codec.queueInputBuffer(inIdx, 0, sampleSize, extractor.sampleTime, 0)
                        extractor.advance()
                    }
                }
            }

            val outIdx = codec.dequeueOutputBuffer(info, 5000)
            if (outIdx >= 0) {
                val buf = codec.getOutputBuffer(outIdx)!!
                buf.order(ByteOrder.LITTLE_ENDIAN)
                while (buf.remaining() >= 2 * channels && !sawVocalEnd) {
                    val musicSample: Float = if (channels >= 2) {
                        val l = buf.short.toFloat()
                        val r = buf.short.toFloat()
                        for (c in 2 until channels) if (buf.remaining() >= 2) buf.short
                        (l + r) * 0.5f
                    } else {
                        buf.short.toFloat()
                    }

                    val vRead = vocalIn.read(vocalBytes)
                    if (vRead < 2) {
                        sawVocalEnd = true
                        break
                    }
                    val vSample = ((vocalBytes[1].toInt() shl 8) or (vocalBytes[0].toInt() and 0xFF)).toShort().toFloat()
                    val mixed = (musicSample * musicVol + vSample * vocalVol).coerceIn(-32767f, 32767f).toInt().toShort()

                    outBuf[outPos++] = (mixed.toInt() and 0xFF).toByte()
                    outBuf[outPos++] = ((mixed.toInt() shr 8) and 0xFF).toByte()
                    if (outPos >= outBuf.size) {
                        outFos.write(outBuf, 0, outPos)
                        totalOutBytes += outPos
                        outPos = 0
                    }
                }
                codec.releaseOutputBuffer(outIdx, false)
                if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break
            }
        }

        if (outPos > 0) {
            outFos.write(outBuf, 0, outPos)
            totalOutBytes += outPos
        }

        outFos.close()
        updateWavHeader(tempMixWav, totalOutBytes)
        vocalIn.close()
        vocalPcmFile.delete()
        codec.stop()
        codec.release()
        extractor.release()

        encodePcmWavToM4a(tempMixWav, finalM4a, sampleRate, 1)
        tempMixWav.delete()
        return finalM4a.absolutePath
    }

    private fun decodeToMonoPcm(uri: Uri, outPcmFile: File) {
        val extractor = MediaExtractor()
        extractor.setDataSource(this, uri, null)
        var trackIndex = -1
        var format: MediaFormat? = null
        for (i in 0 until extractor.trackCount) {
            val f = extractor.getTrackFormat(i)
            val mime = f.getString(MediaFormat.KEY_MIME) ?: ""
            if (mime.startsWith("audio/")) {
                trackIndex = i
                format = f
                break
            }
        }
        if (trackIndex < 0 || format == null) {
            extractor.release()
            throw Exception("Track vokal tidak ditemukan")
        }
        extractor.selectTrack(trackIndex)
        val mime = format.getString(MediaFormat.KEY_MIME)!!
        val channels = if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else 1
        val codec = MediaCodec.createDecoderByType(mime)
        codec.configure(format, null, null, 0)
        codec.start()

        val fos = FileOutputStream(outPcmFile)
        val info = MediaCodec.BufferInfo()
        var isEOS = false
        val outChunk = ByteArray(4096)
        var outPos = 0

        while (true) {
            if (!isEOS) {
                val inIdx = codec.dequeueInputBuffer(5000)
                if (inIdx >= 0) {
                    val buf = codec.getInputBuffer(inIdx)!!
                    val sz = extractor.readSampleData(buf, 0)
                    if (sz < 0) {
                        codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        isEOS = true
                    } else {
                        codec.queueInputBuffer(inIdx, 0, sz, extractor.sampleTime, 0)
                        extractor.advance()
                    }
                }
            }
            val outIdx = codec.dequeueOutputBuffer(info, 5000)
            if (outIdx >= 0) {
                val buf = codec.getOutputBuffer(outIdx)!!
                buf.order(ByteOrder.LITTLE_ENDIAN)
                while (buf.remaining() >= 2 * channels) {
                    val s = if (channels >= 2) {
                        val l = buf.short.toInt()
                        val r = buf.short.toInt()
                        for (c in 2 until channels) if (buf.remaining() >= 2) buf.short
                        ((l + r) / 2).toShort()
                    } else {
                        buf.short
                    }
                    outChunk[outPos++] = (s.toInt() and 0xFF).toByte()
                    outChunk[outPos++] = ((s.toInt() shr 8) and 0xFF).toByte()
                    if (outPos >= outChunk.size) {
                        fos.write(outChunk, 0, outPos)
                        outPos = 0
                    }
                }
                codec.releaseOutputBuffer(outIdx, false)
                if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break
            }
        }
        if (outPos > 0) fos.write(outChunk, 0, outPos)
        fos.close()
        codec.stop()
        codec.release()
        extractor.release()
    }

    private fun encodePcmWavToM4a(wavFile: File, outM4a: File, sampleRate: Int, channels: Int) {
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, channels).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 128000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
        }
        val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        encoder.start()

        val muxer = MediaMuxer(outM4a.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var trackIndex = -1
        var muxerStarted = false

        val fis = FileInputStream(wavFile)
        fis.skip(44)
        val inputChunk = ByteArray(4096)
        val info = MediaCodec.BufferInfo()
        var totalSamples = 0L
        var inputDone = false
        var outputDone = false

        while (!outputDone) {
            if (!inputDone) {
                val inIdx = encoder.dequeueInputBuffer(5000)
                if (inIdx >= 0) {
                    val buf = encoder.getInputBuffer(inIdx)!!
                    buf.clear()
                    val read = fis.read(inputChunk, 0, minOf(inputChunk.size, buf.remaining()))
                    if (read < 0) {
                        encoder.queueInputBuffer(inIdx, 0, 0, (totalSamples * 1_000_000L) / sampleRate, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        buf.put(inputChunk, 0, read)
                        val ptsUs = (totalSamples * 1_000_000L) / sampleRate
                        totalSamples += (read / (2 * channels))
                        encoder.queueInputBuffer(inIdx, 0, read, ptsUs, 0)
                    }
                }
            }

            val outIdx = encoder.dequeueOutputBuffer(info, 5000)
            when {
                outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    trackIndex = muxer.addTrack(encoder.outputFormat)
                    muxer.start()
                    muxerStarted = true
                }
                outIdx >= 0 -> {
                    val outBuf = encoder.getOutputBuffer(outIdx)!!
                    if ((info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) info.size = 0
                    if (info.size > 0 && muxerStarted) {
                        outBuf.position(info.offset)
                        outBuf.limit(info.offset + info.size)
                        muxer.writeSampleData(trackIndex, outBuf, info)
                    }
                    encoder.releaseOutputBuffer(outIdx, false)
                    if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outputDone = true
                }
            }
        }

        fis.close()
        encoder.stop()
        encoder.release()
        if (muxerStarted) muxer.stop()
        muxer.release()
    }

    private fun searchOnlineLyricsList(title: String, artist: String): ArrayList<HashMap<String, Any>> {
        val encTitle = URLEncoder.encode(title, "UTF-8")
        val encArtist = URLEncoder.encode(artist, "UTF-8")
        val urlStr = if (artist.isNotEmpty()) {
            "https://lrclib.net/api/search?track_name=$encTitle&artist_name=$encArtist"
        } else {
            "https://lrclib.net/api/search?q=$encTitle"
        }

        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 10000
            readTimeout = 10000
            setRequestProperty("User-Agent", "NadaKTV/1.10.0 (Android)")
        }
        if (conn.responseCode != 200) throw Exception("Server lirik merespons kode ${conn.responseCode}")
        val body = BufferedReader(InputStreamReader(conn.inputStream)).use { it.readText() }
        conn.disconnect()

        val jsonArr = JSONArray(body)
        val results = ArrayList<HashMap<String, Any>>()
        val limit = jsonArr.length().coerceAtMost(12)
        for (i in 0 until limit) {
            val obj = jsonArr.getJSONObject(i)
            val synced = if (!obj.isNull("syncedLyrics")) obj.optString("syncedLyrics", "") else ""
            val plain = if (!obj.isNull("plainLyrics")) obj.optString("plainLyrics", "") else ""
            if (synced.isBlank() && plain.isBlank()) continue
            results.add(hashMapOf(
                "trackName" to obj.optString("trackName", title),
                "artistName" to obj.optString("artistName", artist),
                "duration" to obj.optDouble("duration", 0.0).toInt(),
                "hasSynced" to synced.isNotBlank(),
                "syncedLyrics" to synced,
                "plainLyrics" to plain
            ))
        }
        if (results.isEmpty()) throw Exception("Tidak ada lirik yang cocok ditemukan.")
        return results
    }

    private fun parseLrcText(lrcContent: String): ArrayList<HashMap<String, Any>> {
        val lines = ArrayList<HashMap<String, Any>>()
        val regex = Regex("\\[(\\d{2}):(\\d{2})\\.(\\d{2,3})](.*)")
        lrcContent.lineSequence().forEach { line ->
            val match = regex.find(line)
            if (match != null) {
                val min = match.groupValues[1].toLong()
                val sec = match.groupValues[2].toLong()
                val msRaw = match.groupValues[3]
                val ms = if (msRaw.length == 2) msRaw.toLong() * 10 else msRaw.toLong()
                val timeMs = (min * 60 + sec) * 1000 + ms
                val text = match.groupValues[4].trim()
                if (text.isNotEmpty()) lines.add(hashMapOf("timeMs" to timeMs, "text" to text))
            }
        }
        lines.sortBy { it["timeMs"] as Long }
        return lines
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val res = pendingResult ?: return
        pendingResult = null

        if (requestCode == REQ_WEB_VOCAL) {
            val savedPath = data?.getStringExtra("saved_path")
            val savedName = data?.getStringExtra("saved_name")
            if (resultCode == Activity.RESULT_OK && savedPath != null && File(savedPath).exists()) {
                try {
                    stopMusicThread = true
                    isMusicPlaying = false
                    selectedAudioUri = Uri.fromFile(File(savedPath))
                    selectedSongTitle = savedName ?: "Web_Instrumental"
                    currentPositionMs = 0L
                    seekTargetMs = -1L

                    val mmr = MediaMetadataRetriever()
                    mmr.setDataSource(savedPath)
                    songDurationMs = (mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 1L).coerceAtLeast(1L)
                    mmr.release()

                    res.success(mapOf("title" to selectedSongTitle, "path" to savedPath, "duration" to songDurationMs.toInt()))
                } catch (e: Exception) {
                    res.error("WEB_LOAD_ERR", e.message ?: "Gagal memuat file hasil download", null)
                }
            } else {
                res.success(null)
            }
            return
        }

        if (resultCode != Activity.RESULT_OK || data?.data == null) {
            res.success(null)
            return
        }

        val uri: Uri = data.data!!
        when (requestCode) {
            REQ_AUDIO -> {
                try {
                    stopMusicThread = true
                    isMusicPlaying = false
                    selectedAudioUri = uri
                    currentPositionMs = 0L
                    seekTargetMs = -1L

                    val mmr = MediaMetadataRetriever()
                    mmr.setDataSource(this, uri)
                    songDurationMs = (mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 1L).coerceAtLeast(1L)
                    mmr.release()

                    val title = uri.lastPathSegment?.substringAfterLast("/") ?: "Musik Karaoke"
                    selectedSongTitle = title
                    res.success(mapOf("title" to title, "duration" to songDurationMs.toInt()))
                } catch (e: Exception) {
                    res.error("AUDIO_ERR", "Gagal memuat MP3: ${e.message}", null)
                }
            }

            REQ_LRC -> {
                try {
                    val content = contentResolver.openInputStream(uri)?.use { stream ->
                        BufferedReader(InputStreamReader(stream)).readText()
                    } ?: ""
                    res.success(parseLrcText(content))
                } catch (e: Exception) {
                    res.error("LRC_ERR", "Gagal membaca LRC: ${e.message}", null)
                }
            }
        }
    }

    private fun writeWavHeader(out: FileOutputStream, sampleRate: Int, channels: Int, bitDepth: Int, totalAudioLen: Long) {
        val byteRate = sampleRate * channels * bitDepth / 8
        val totalDataLen = totalAudioLen + 36
        val header = ByteArray(44)
        header[0] = 'R'.code.toByte(); header[1] = 'I'.code.toByte(); header[2] = 'F'.code.toByte(); header[3] = 'F'.code.toByte()
        header[4] = (totalDataLen and 0xff).toByte(); header[5] = ((totalDataLen shr 8) and 0xff).toByte()
        header[6] = ((totalDataLen shr 16) and 0xff).toByte(); header[7] = ((totalDataLen shr 24) and 0xff).toByte()
        header[8] = 'W'.code.toByte(); header[9] = 'A'.code.toByte(); header[10] = 'V'.code.toByte(); header[11] = 'E'.code.toByte()
        header[12] = 'f'.code.toByte(); header[13] = 'm'.code.toByte(); header[14] = 't'.code.toByte(); header[15] = ' '.code.toByte()
        header[16] = 16; header[17] = 0; header[18] = 0; header[19] = 0
        header[20] = 1; header[21] = 0
        header[22] = channels.toByte(); header[23] = 0
        header[24] = (sampleRate and 0xff).toByte(); header[25] = ((sampleRate shr 8) and 0xff).toByte()
        header[26] = ((sampleRate shr 16) and 0xff).toByte(); header[27] = ((sampleRate shr 24) and 0xff).toByte()
        header[28] = (byteRate and 0xff).toByte(); header[29] = ((byteRate shr 8) and 0xff).toByte()
        header[30] = ((byteRate shr 16) and 0xff).toByte(); header[31] = ((byteRate shr 24) and 0xff).toByte()
        header[32] = (channels * bitDepth / 8).toByte(); header[33] = 0
        header[34] = bitDepth.toByte(); header[35] = 0
        header[36] = 'd'.code.toByte(); header[37] = 'a'.code.toByte(); header[38] = 't'.code.toByte(); header[39] = 'a'.code.toByte()
        header[40] = (totalAudioLen and 0xff).toByte(); header[41] = ((totalAudioLen shr 8) and 0xff).toByte()
        header[42] = ((totalAudioLen shr 16) and 0xff).toByte(); header[43] = ((totalAudioLen shr 24) and 0xff).toByte()
        out.write(header, 0, 44)
    }

    private fun updateWavHeader(file: File, totalAudioLen: Long) {
        val totalDataLen = totalAudioLen + 36
        RandomAccessFile(file, "rw").use { raf ->
            raf.seek(4)
            raf.write(
                byteArrayOf(
                    (totalDataLen and 0xff).toByte(),
                    ((totalDataLen shr 8) and 0xff).toByte(),
                    ((totalDataLen shr 16) and 0xff).toByte(),
                    ((totalDataLen shr 24) and 0xff).toByte()
                )
            )
            raf.seek(40)
            raf.write(
                byteArrayOf(
                    (totalAudioLen and 0xff).toByte(),
                    ((totalAudioLen shr 8) and 0xff).toByte(),
                    ((totalAudioLen shr 16) and 0xff).toByte(),
                    ((totalAudioLen shr 24) and 0xff).toByte()
                )
            )
        }
    }

    override fun onDestroy() {
        stopMusicThread = true
        isMusicPlaying = false
        isRecording = false
        previewPlayer?.release()
        super.onDestroy()
    }
}
