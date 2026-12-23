package com.mastiwul.nadaktv

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.net.Uri
import android.os.Environment
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.MethodChannel
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.ByteOrder
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.abs

class MainActivity : FlutterActivity() {
    private val CHANNEL = "com.mastiwul.nadaktv/audio"
    private val REQ_AUDIO = 1001
    private val REQ_LRC = 1002
    private val REQ_WEB_VOCAL = 1003
    private val REQ_MIC_PERM = 2001

    private var pendingResult: MethodChannel.Result? = null

    private var previewPlayer: MediaPlayer? = null
    private var selectedAudioUri: Uri? = null
    private var selectedSongTitle: String = "Musik_Karaoke"
    private var songDurationMs: Long = 1L

    @Volatile private var isMusicPlaying = false
    @Volatile private var stopMusicThread = false
    @Volatile private var currentPositionMs: Long = 0L
    @Volatile private var seekTargetMs: Long = -1L
    @Volatile private var vocalCutAmount: Float = 0.0f
    @Volatile private var musicGain: Float = 1.0f

    @Volatile private var isRecording = false
    private var recordedPath: String? = null
    private var mixedPath: String? = null
    @Volatile private var currentMicLevel: Double = 0.0

    private var noiseCutEnabled = true
    private var echoCancelEnabled = true
    private var reverbEnabled = false

    private fun getInstrumentalDir(): File {
        val base = getExternalFilesDir(Environment.DIRECTORY_MUSIC) ?: filesDir
        val dir = File(base, "NadaKTV/Instrumental")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)

        MethodChannel(flutterEngine.dartExecutor.binaryMessenger, CHANNEL).setMethodCallHandler { call, result ->
            when (call.method) {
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
                        val dir = getInstrumentalDir()
                        val files = dir.listFiles()?.filter { it.isFile && (it.name.endsWith(".wav") || it.name.endsWith(".mp3")) }
                            ?.sortedByDescending { it.lastModified() } ?: emptyList()
                        val list: ArrayList<HashMap<String, Any>> = ArrayList()
                        for (f in files) {
                            val item = HashMap<String, Any>()
                            item["name"] = f.name
                            item["path"] = f.absolutePath
                            item["sizeKb"] = (f.length() / 1024L).toInt()
                            list.add(item)
                        }
                        result.success(list)
                    } catch (e: Exception) {
                        result.error("LIST_ERR", e.message ?: "Gagal membaca koleksi", null)
                    }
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

                "aiSeparateVocal" -> {
                    val mode = call.argument<String>("mode") ?: "python"
                    val baseUrl = (call.argument<String>("baseUrl") ?: "").trim().trimEnd('/')
                    val hfToken = (call.argument<String>("hfToken") ?: "").trim()
                    val audioUri = selectedAudioUri

                    if (audioUri == null) {
                        result.error("NO_AUDIO", "Pilih file MP3 terlebih dahulu", null)
                        return@setMethodCallHandler
                    }
                    if (baseUrl.isEmpty() || (!baseUrl.startsWith("http://") && !baseUrl.startsWith("https://"))) {
                        result.error("INVALID_URL", "Masukkan URL server/Space yang valid (http/https)", null)
                        return@setMethodCallHandler
                    }

                    thread(start = true) {
                        try {
                            val tempInput = copyUriToTempFile(audioUri)
                            val safeName = selectedSongTitle.replace(Regex("[^a-zA-Z0-9_-]"), "_").take(40)
                            val outFile = File(getInstrumentalDir(), "${safeName}_karaoke_${System.currentTimeMillis() % 10000}.wav")

                            if (mode == "hf") {
                                runHfGradioSeparation(baseUrl, hfToken, tempInput, outFile)
                            } else {
                                runPythonFastApiSeparation(baseUrl, tempInput, outFile)
                            }
                            tempInput.delete()

                            stopMusicThread = true
                            isMusicPlaying = false
                            selectedAudioUri = Uri.fromFile(outFile)
                            currentPositionMs = 0L
                            seekTargetMs = -1L
                            val mmr = MediaMetadataRetriever()
                            mmr.setDataSource(outFile.absolutePath)
                            songDurationMs = (mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 1L).coerceAtLeast(1L)
                            mmr.release()

                            runOnUiThread {
                                result.success(
                                    mapOf(
                                        "title" to outFile.name,
                                        "path" to outFile.absolutePath,
                                        "duration" to songDurationMs.toInt()
                                    )
                                )
                            }
                        } catch (e: Exception) {
                            runOnUiThread {
                                result.error("AI_ERR", e.message ?: "Gagal memproses AI Vocal Remover", null)
                            }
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
                        val lines: ArrayList<HashMap<String, Any>> = ArrayList()
                        var isSynced = false

                        if (syncedLrc.isNotBlank()) {
                            isSynced = true
                            lines.addAll(parseLrcText(syncedLrc))
                            val safeName = "${trackName}_${artistName}".replace(Regex("[^a-zA-Z0-9_-]"), "_")
                            val lrcDir = File(getExternalFilesDir(null), "lyrics")
                            if (!lrcDir.exists()) lrcDir.mkdirs()
                            File(lrcDir, "$safeName.lrc").writeText(syncedLrc)
                        } else if (plainLrc.isNotBlank()) {
                            val rawLines = plainLrc.split("\n")
                            for (i in rawLines.indices) {
                                val txt = rawLines[i].trim()
                                if (txt.isNotEmpty()) {
                                    val item = HashMap<String, Any>()
                                    item["timeMs"] = i * 3000L
                                    item["text"] = txt
                                    lines.add(item)
                                }
                            }
                        }

                        val resMap = HashMap<String, Any>()
                        resMap["lines"] = lines
                        resMap["isSynced"] = isSynced
                        result.success(resMap)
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
                                startVocalRemoverPlayer(uri)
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

                "setVocalRemover" -> {
                    val cut = (call.argument<Double>("vocalCut") ?: 0.0).toFloat()
                    vocalCutAmount = cut.coerceIn(0.0f, 1.0f)
                    result.success(true)
                }

                "setMusicGain" -> {
                    val g = (call.argument<Double>("gain") ?: 1.0).toFloat()
                    musicGain = g.coerceIn(0.0f, 1.5f)
                    result.success(true)
                }

                "getMusicState" -> {
                    result.success(
                        mapOf(
                            "isPlaying" to isMusicPlaying,
                            "position" to currentPositionMs.toInt(),
                            "duration" to songDurationMs.toInt().coerceAtLeast(1),
                            "micLevel" to currentMicLevel,
                            "isRecording" to isRecording
                        )
                    )
                }

                "setMicOptions" -> {
                    noiseCutEnabled = call.argument<Boolean>("noiseCut") ?: true
                    echoCancelEnabled = call.argument<Boolean>("echoCancel") ?: true
                    reverbEnabled = call.argument<Boolean>("reverb") ?: false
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
                            result.error(
                                "PERM_REQUIRED",
                                "Izinkan akses mikrofon terlebih dahulu, lalu tekan rekam lagi",
                                null
                            )
                        } else {
                            startProMicRecording()
                            result.success(mapOf("recording" to true, "path" to (recordedPath ?: "")))
                        }
                    }
                }

                "playPausePreview" -> {
                    val path = mixedPath ?: recordedPath
                    if (path == null || !File(path).exists()) {
                        result.error("NO_RECORD", "Belum ada hasil rekaman vokal", null)
                        return@setMethodCallHandler
                    }
                    val pp = previewPlayer
                    if (pp != null && pp.isPlaying) {
                        pp.stop()
                        pp.release()
                        previewPlayer = null
                        result.success(false)
                    } else {
                        previewPlayer?.release()
                        previewPlayer = MediaPlayer().apply {
                            setDataSource(path)
                            prepare()
                            setOnCompletionListener {
                                previewPlayer?.release()
                                previewPlayer = null
                            }
                            start()
                        }
                        result.success(true)
                    }
                }

                "mixKaraoke" -> {
                    val musicVol = (call.argument<Double>("musicVol") ?: 0.7).toFloat()
                    val vocalVol = (call.argument<Double>("vocalVol") ?: 1.0).toFloat()
                    val vocalFilePath = recordedPath
                    val audioUri = selectedAudioUri

                    if (audioUri == null || vocalFilePath == null || !File(vocalFilePath).exists()) {
                        result.error("MISSING", "Pilih MP3 dan rekam vokal terlebih dahulu", null)
                        return@setMethodCallHandler
                    }

                    thread(start = true) {
                        try {
                            val outPath = mixVocalWithMusic(audioUri, File(vocalFilePath), musicVol, vocalVol)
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

    private fun copyUriToTempFile(uri: Uri): File {
        val temp = File(cacheDir, "ai_input_${System.currentTimeMillis()}.mp3")
        contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(temp).use { output ->
                input.copyTo(output)
            }
        } ?: throw Exception("Gagal membaca file audio lokal")
        return temp
    }

    private fun runPythonFastApiSeparation(baseUrl: String, inputFile: File, outFile: File) {
        val endpoint = if (baseUrl.endsWith("/separate")) baseUrl else "$baseUrl/separate"
        val boundary = "----NadaKTVBoundary${System.currentTimeMillis()}"
        val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 20000
            readTimeout = 300000
            setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
        }

        DataOutputStream(conn.outputStream).use { dos ->
            dos.writeBytes("--$boundary\r\n")
            dos.writeBytes("Content-Disposition: form-data; name=\"file\"; filename=\"${inputFile.name}\"\r\n")
            dos.writeBytes("Content-Type: audio/mpeg\r\n\r\n")
            FileInputStream(inputFile).use { fis ->
                val buf = ByteArray(8192)
                var read: Int
                while (fis.read(buf).also { read = it } != -1) {
                    dos.write(buf, 0, read)
                }
            }
            dos.writeBytes("\r\n--$boundary--\r\n")
            dos.flush()
        }

        val code = conn.responseCode
        if (code != 200) {
            throw Exception("Server Python merespons kode $code")
        }
        BufferedInputStream(conn.inputStream).use { input ->
            FileOutputStream(outFile).use { output ->
                input.copyTo(output)
            }
        }
        conn.disconnect()
    }

    private fun runHfGradioSeparation(baseUrl: String, hfToken: String, inputFile: File, outFile: File) {
        val boundary = "----NadaKTVHF${System.currentTimeMillis()}"
        val uploadConn = (URL("$baseUrl/gradio_api/upload").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 20000
            readTimeout = 120000
            setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            if (hfToken.isNotEmpty()) setRequestProperty("Authorization", "Bearer $hfToken")
        }

        DataOutputStream(uploadConn.outputStream).use { dos ->
            dos.writeBytes("--$boundary\r\n")
            dos.writeBytes("Content-Disposition: form-data; name=\"files\"; filename=\"${inputFile.name}\"\r\n")
            dos.writeBytes("Content-Type: audio/mpeg\r\n\r\n")
            FileInputStream(inputFile).use { fis ->
                val buf = ByteArray(8192)
                var read: Int
                while (fis.read(buf).also { read = it } != -1) {
                    dos.write(buf, 0, read)
                }
            }
            dos.writeBytes("\r\n--$boundary--\r\n")
            dos.flush()
        }

        if (uploadConn.responseCode !in 200..299) {
            throw Exception("Gagal upload ke HF Space (HTTP ${uploadConn.responseCode})")
        }
        val uploadResp = BufferedReader(InputStreamReader(uploadConn.inputStream)).use { it.readText() }
        uploadConn.disconnect()
        val uploadedPath = JSONArray(uploadResp).getString(0)

        val callConn = (URL("$baseUrl/gradio_api/call/predict").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 20000
            readTimeout = 60000
            setRequestProperty("Content-Type", "application/json")
            if (hfToken.isNotEmpty()) setRequestProperty("Authorization", "Bearer $hfToken")
        }
        val payload = JSONObject().apply {
            put("data", JSONArray().put(JSONObject().put("path", uploadedPath)))
        }
        callConn.outputStream.use { it.write(payload.toString().toByteArray()) }

        if (callConn.responseCode !in 200..299) {
            throw Exception("Gagal memulai antrean HF Gradio (HTTP ${callConn.responseCode})")
        }
        val callResp = BufferedReader(InputStreamReader(callConn.inputStream)).use { it.readText() }
        callConn.disconnect()
        val eventId = JSONObject(callResp).getString("event_id")

        val sseConn = (URL("$baseUrl/gradio_api/call/predict/$eventId").openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 20000
            readTimeout = 300000
            if (hfToken.isNotEmpty()) setRequestProperty("Authorization", "Bearer $hfToken")
        }
        if (sseConn.responseCode !in 200..299) {
            throw Exception("Antrean HF gagal (HTTP ${sseConn.responseCode})")
        }

        var resultUrl: String? = null
        BufferedReader(InputStreamReader(sseConn.inputStream)).use { reader ->
            var line: String?
            while (reader.readLine().also { line = it } != null) {
                val l = line!!.trim()
                if (l.startsWith("data:")) {
                    val dataStr = l.removePrefix("data:").trim()
                    if (dataStr.startsWith("[")) {
                        val arr = JSONArray(dataStr)
                        if (arr.length() > 0) {
                            val first = arr.getJSONObject(0)
                            if (first.has("url")) {
                                resultUrl = first.getString("url")
                            } else if (first.has("path")) {
                                resultUrl = "$baseUrl/gradio_api/file=${first.getString("path")}"
                            }
                            break
                        }
                    }
                }
            }
        }
        sseConn.disconnect()

        val finalUrl = resultUrl ?: throw Exception("HF Space tidak mengembalikan URL file instrumental.")
        val dlConn = (URL(finalUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 20000
            readTimeout = 120000
            if (hfToken.isNotEmpty()) setRequestProperty("Authorization", "Bearer $hfToken")
        }
        BufferedInputStream(dlConn.inputStream).use { input ->
            FileOutputStream(outFile).use { output ->
                input.copyTo(output)
            }
        }
        dlConn.disconnect()
    }

    private fun startVocalRemoverPlayer(audioUri: Uri) {
        stopMusicThread = false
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
                            .setUsage(AudioAttributes.USAGE_MEDIA)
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
                audioTrack.play()

                codec = MediaCodec.createDecoderByType(mime)
                codec.configure(format, null, null, 0)
                codec.start()

                val info = MediaCodec.BufferInfo()
                var isEOS = false
                var outShorts = ShortArray(4096)

                val cutoffHz = 200.0
                val dt = 1.0 / sampleRate.toDouble()
                val rc = 1.0 / (2.0 * PI * cutoffHz)
                val alpha = (dt / (rc + dt)).toFloat()
                var bassState = 0f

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
                        bassState = 0f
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

                        val cut = vocalCutAmount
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

                            val outL: Float
                            val outR: Float
                            if (cut > 0.01f && channels >= 2) {
                                val mid = (lRaw + rRaw) * 0.5f
                                val side = (lRaw - rRaw) * 0.5f
                                bassState += alpha * (mid - bassState)
                                val midWithoutBass = mid - bassState
                                val keptMid = bassState + midWithoutBass * (1.0f - cut)
                                val boost = 1.0f + (cut * 0.45f)
                                outL = (keptMid + side * boost) * gain
                                outR = (keptMid - side * boost) * gain
                            } else {
                                outL = lRaw * gain
                                outR = rRaw * gain
                            }

                            if (writeCount + 2 > outShorts.size) {
                                outShorts = outShorts.copyOf(outShorts.size * 2)
                            }
                            outShorts[writeCount++] = outL.coerceIn(-32767f, 32767f).toInt().toShort()
                            outShorts[writeCount++] = outR.coerceIn(-32767f, 32767f).toInt().toShort()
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
            setRequestProperty("User-Agent", "NadaKTV/1.7.0 (Android)")
        }

        val code = conn.responseCode
        if (code != 200) {
            throw Exception("Server lirik merespons kode $code")
        }

        val body = BufferedReader(InputStreamReader(conn.inputStream)).use { it.readText() }
        conn.disconnect()

        val jsonArr = JSONArray(body)
        val results: ArrayList<HashMap<String, Any>> = ArrayList()
        val limit = jsonArr.length().coerceAtMost(12)
        for (i in 0 until limit) {
            val obj = jsonArr.getJSONObject(i)
            val synced = if (!obj.isNull("syncedLyrics")) obj.optString("syncedLyrics", "") else ""
            val plain = if (!obj.isNull("plainLyrics")) obj.optString("plainLyrics", "") else ""
            if (synced.isBlank() && plain.isBlank()) continue

            val item = HashMap<String, Any>()
            item["trackName"] = obj.optString("trackName", title)
            item["artistName"] = obj.optString("artistName", artist)
            item["albumName"] = obj.optString("albumName", "")
            item["duration"] = obj.optDouble("duration", 0.0).toInt()
            item["hasSynced"] = synced.isNotBlank()
            item["syncedLyrics"] = synced
            item["plainLyrics"] = plain
            results.add(item)
        }
        if (results.isEmpty()) {
            throw Exception("Tidak ada lirik yang cocok ditemukan.")
        }
        return results
    }

    private fun parseLrcText(lrcContent: String): ArrayList<HashMap<String, Any>> {
        val lines: ArrayList<HashMap<String, Any>> = ArrayList()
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
                if (text.isNotEmpty()) {
                    val item = HashMap<String, Any>()
                    item["timeMs"] = timeMs
                    item["text"] = text
                    lines.add(item)
                }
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
                    val lines = parseLrcText(content)
                    res.success(lines)
                } catch (e: Exception) {
                    res.error("LRC_ERR", "Gagal membaca LRC: ${e.message}", null)
                }
            }
        }
    }

    private fun startProMicRecording() {
        val sampleRate = 44100
        val channelConfig = AudioFormat.CHANNEL_IN_MONO
        val audioFormat = AudioFormat.ENCODING_PCM_16BIT
        val minBufSize = AudioRecord.getMinBufferSize(sampleRate, channelConfig, audioFormat)
        val bufferSize = (minBufSize * 2).coerceAtLeast(4096)

        val outFile = File(getExternalFilesDir(null), "nadaktv_vocal_${System.currentTimeMillis()}.wav")
        recordedPath = outFile.absolutePath
        mixedPath = null
        isRecording = true

        thread(start = true) {
            var recorder: AudioRecord? = null
            var ns: NoiseSuppressor? = null
            var aec: AcousticEchoCanceler? = null
            var agc: AutomaticGainControl? = null

            try {
                recorder = AudioRecord(
                    MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                    sampleRate,
                    channelConfig,
                    audioFormat,
                    bufferSize
                )

                val sessionId = recorder.audioSessionId
                if (noiseCutEnabled && NoiseSuppressor.isAvailable()) {
                    ns = NoiseSuppressor.create(sessionId)?.apply { enabled = true }
                }
                if (echoCancelEnabled && AcousticEchoCanceler.isAvailable()) {
                    aec = AcousticEchoCanceler.create(sessionId)?.apply { enabled = true }
                }
                if (AutomaticGainControl.isAvailable()) {
                    agc = AutomaticGainControl.create(sessionId)?.apply { enabled = true }
                }

                val fos = FileOutputStream(outFile)
                writeWavHeader(fos, sampleRate, 1, 16, 0)

                val buffer = ShortArray(bufferSize / 2)
                val byteBuffer = ByteArray(buffer.size * 2)
                val delaySamples = (sampleRate * 0.085).toInt()
                val echoBuffer = FloatArray(delaySamples)
                var echoIndex = 0
                var prevInput = 0f
                var prevOutput = 0f
                var totalBytes = 0L

                recorder.startRecording()

                while (isRecording) {
                    val read = recorder.read(buffer, 0, buffer.size)
                    if (read > 0) {
                        var peak = 0
                        for (i in 0 until read) {
                            val raw = buffer[i].toFloat()
                            val filtered = 0.99f * (prevOutput + raw - prevInput)
                            prevInput = raw
                            prevOutput = filtered

                            var processed = filtered
                            if (reverbEnabled) {
                                val delayed = echoBuffer[echoIndex]
                                processed = filtered + (delayed * 0.20f)
                                echoBuffer[echoIndex] = processed
                                echoIndex = (echoIndex + 1) % delaySamples
                            }

                            val clamped = processed.coerceIn(-32767f, 32767f).toInt().toShort()
                            if (abs(clamped.toInt()) > peak) peak = abs(clamped.toInt())

                            byteBuffer[i * 2] = (clamped.toInt() and 0xFF).toByte()
                            byteBuffer[i * 2 + 1] = ((clamped.toInt() shr 8) and 0xFF).toByte()
                        }
                        fos.write(byteBuffer, 0, read * 2)
                        totalBytes += read * 2
                        currentMicLevel = (peak / 32767.0).coerceIn(0.0, 1.0)
                    }
                }

                fos.close()
                updateWavHeader(outFile, totalBytes)
            } catch (_: Exception) {
                isRecording = false
            } finally {
                currentMicLevel = 0.0
                try {
                    recorder?.stop()
                    recorder?.release()
                    ns?.release()
                    aec?.release()
                    agc?.release()
                } catch (_: Exception) {}
            }
        }
    }

    private fun mixVocalWithMusic(audioUri: Uri, vocalWav: File, musicVol: Float, vocalVol: Float): String {
        val sampleRate = 44100
        val outDir = getExternalFilesDir(Environment.DIRECTORY_MUSIC) ?: filesDir
        val outFile = File(outDir, "NadaKTV_Mix_${System.currentTimeMillis()}.wav")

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
            throw Exception("Track audio tidak ditemukan")
        }

        extractor.selectTrack(trackIndex)
        val mime = format.getString(MediaFormat.KEY_MIME)!!
        val channels = if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else 2
        val codec = MediaCodec.createDecoderByType(mime)
        codec.configure(format, null, null, 0)
        codec.start()

        val vocalIn = FileInputStream(vocalWav)
        vocalIn.skip(44)

        val outFos = FileOutputStream(outFile)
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
                        for (c in 2 until channels) {
                            if (buf.remaining() >= 2) buf.short
                        }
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
        updateWavHeader(outFile, totalOutBytes)
        vocalIn.close()
        codec.stop()
        codec.release()
        extractor.release()

        return outFile.absolutePath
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
