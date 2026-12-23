package com.mastiwul.nadaktv

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.net.Uri
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.MethodChannel
import java.io.BufferedReader
import java.io.File
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.io.RandomAccessFile
import kotlin.concurrent.thread
import kotlin.math.abs

class MainActivity : FlutterActivity() {
    private val CHANNEL = "com.mastiwul.nadaktv/audio"
    private val REQ_AUDIO = 1001
    private val REQ_LRC = 1002
    private val REQ_MIC_PERM = 2001

    private var pendingResult: MethodChannel.Result? = null

    private var mediaPlayer: MediaPlayer? = null
    private var previewPlayer: MediaPlayer? = null
    private var isRecording = false
    private var recordedPath: String? = null
    private var currentMicLevel: Double = 0.0

    private var noiseCutEnabled = true
    private var echoCancelEnabled = true
    private var reverbEnabled = false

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

                "playPauseMusic" -> {
                    val mp = mediaPlayer
                    if (mp == null) {
                        result.error("NO_AUDIO", "Pilih file MP3 terlebih dahulu", null)
                    } else {
                        if (mp.isPlaying) {
                            mp.pause()
                            result.success(false)
                        } else {
                            mp.start()
                            result.success(true)
                        }
                    }
                }

                "seekMusic" -> {
                    val posMs = call.argument<Int>("positionMs") ?: 0
                    mediaPlayer?.seekTo(posMs)
                    result.success(true)
                }

                "getMusicState" -> {
                    val mp = mediaPlayer
                    if (mp == null) {
                        result.success(
                            mapOf(
                                "isPlaying" to false,
                                "position" to 0,
                                "duration" to 1,
                                "micLevel" to currentMicLevel,
                                "isRecording" to isRecording
                            )
                        )
                    } else {
                        result.success(
                            mapOf(
                                "isPlaying" to mp.isPlaying,
                                "position" to mp.currentPosition,
                                "duration" to mp.duration.coerceAtLeast(1),
                                "micLevel" to currentMicLevel,
                                "isRecording" to isRecording
                            )
                        )
                    }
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
                    val path = recordedPath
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

                else -> result.notImplemented()
            }
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val res = pendingResult ?: return
        pendingResult = null

        if (resultCode != Activity.RESULT_OK || data?.data == null) {
            res.success(null)
            return
        }

        val uri: Uri = data.data!!
        when (requestCode) {
            REQ_AUDIO -> {
                try {
                    mediaPlayer?.release()
                    mediaPlayer = MediaPlayer().apply {
                        setAudioAttributes(
                            AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_MEDIA)
                                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                                .build()
                        )
                        setDataSource(this@MainActivity, uri)
                        prepare()
                    }
                    val title = uri.lastPathSegment?.substringAfterLast("/") ?: "Musik Karaoke"
                    val dur = mediaPlayer?.duration ?: 1
                    res.success(mapOf("title" to title, "duration" to dur))
                } catch (e: Exception) {
                    res.error("AUDIO_ERR", "Gagal memuat MP3: ${e.message}", null)
                }
            }

            REQ_LRC -> {
                try {
                    val lines: ArrayList<HashMap<String, Any>> = ArrayList()
                    contentResolver.openInputStream(uri)?.use { stream ->
                        BufferedReader(InputStreamReader(stream)).forEachLine { line ->
                            val regex = Regex("\\[(\\d{2}):(\\d{2})\\.(\\d{2,3})](.*)")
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
                    }
                    lines.sortBy { it["timeMs"] as Long }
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
        isRecording = false
        mediaPlayer?.release()
        previewPlayer?.release()
        super.onDestroy()
    }
}
