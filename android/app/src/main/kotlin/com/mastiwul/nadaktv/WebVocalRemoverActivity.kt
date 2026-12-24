package com.mastiwul.nadaktv

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.util.Base64
import android.view.Gravity
import android.view.ViewGroup
import android.webkit.DownloadListener
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

class WebVocalRemoverActivity : Activity() {
    private lateinit var webView: WebView
    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    private val REQ_FILE_CHOOSER = 3001

    private fun getInstrumentalDir(): File {
        val base = getExternalFilesDir(Environment.DIRECTORY_MUSIC) ?: filesDir
        val dir = File(base, "NadaKTV/Instrumental")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    private fun datePrefix(): String {
        return SimpleDateFormat("yyyy-MM-dd_HHmm", Locale.US).format(Date())
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFF090412.toInt())
        }

        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(0xFF1A0B2E.toInt())
            gravity = Gravity.CENTER_VERTICAL
            setPadding(24, 16, 24, 16)
        }

        val title = TextView(this).apply {
            text = "Web AI Vocal Remover"
            setTextColor(0xFF00E5FF.toInt())
            textSize = 15f
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        val closeBtn = Button(this).apply {
            text = "Tutup"
            setTextColor(0xFFFFFFFF.toInt())
            setBackgroundColor(0xFF2E2E3E.toInt())
            setOnClickListener { finish() }
        }

        topBar.addView(title)
        topBar.addView(closeBtn)

        webView = WebView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = true
            settings.allowContentAccess = true
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            settings.userAgentString = settings.userAgentString.replace("; wv", "")
        }

        webView.addJavascriptInterface(BlobDownloader(), "NadaKTVBridge")
        webView.webViewClient = object : WebViewClient() {}

        webView.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                this@WebVocalRemoverActivity.filePathCallback?.onReceiveValue(null)
                this@WebVocalRemoverActivity.filePathCallback = filePathCallback
                return try {
                    val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
                        type = "audio/*"
                        addCategory(Intent.CATEGORY_OPENABLE)
                    }
                    startActivityForResult(Intent.createChooser(intent, "Pilih File MP3"), REQ_FILE_CHOOSER)
                    true
                } catch (e: Exception) {
                    this@WebVocalRemoverActivity.filePathCallback = null
                    Toast.makeText(this@WebVocalRemoverActivity, "Gagal membuka file picker", Toast.LENGTH_SHORT).show()
                    false
                }
            }
        }

        webView.setDownloadListener(DownloadListener { url, _, _, mimeType, _ ->
            val stamp = datePrefix()
            if (url.startsWith("blob:")) {
                val safeName = "${stamp}_WebAI.mp3"
                Toast.makeText(this, "Menyimpan ke Koleksi Instrumental...", Toast.LENGTH_SHORT).show()
                val js = """
                    (function() {
                        var xhr = new XMLHttpRequest();
                        xhr.open('GET', '$url', true);
                        xhr.responseType = 'blob';
                        xhr.onload = function() {
                            if (this.status === 200) {
                                var reader = new FileReader();
                                reader.readAsDataURL(this.response);
                                reader.onloadend = function() {
                                    NadaKTVBridge.saveBase64(reader.result, '$safeName');
                                };
                            }
                        };
                        xhr.send();
                    })();
                """.trimIndent()
                webView.evaluateJavascript(js, null)
            } else if (url.startsWith("data:")) {
                val safeName = "${stamp}_WebAI.mp3"
                BlobDownloader().saveBase64(url, safeName)
            } else if (url.startsWith("http://") || url.startsWith("https://")) {
                val ext = if (mimeType?.contains("wav") == true || url.endsWith(".wav")) "wav" else "mp3"
                val fileName = "${stamp}_WebAI.$ext"
                Toast.makeText(this, "Mengunduh ke Koleksi Instrumental...", Toast.LENGTH_SHORT).show()
                downloadHttpFile(url, fileName)
            }
        })

        root.addView(topBar)
        root.addView(webView)
        setContentView(root)
        webView.loadUrl("https://vocalremover.org")
    }

    private fun downloadHttpFile(urlStr: String, fileName: String) {
        thread(start = true) {
            try {
                val outFile = File(getInstrumentalDir(), fileName)
                val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15000
                    readTimeout = 120000
                }
                BufferedInputStream(conn.inputStream).use { input ->
                    FileOutputStream(outFile).use { output ->
                        input.copyTo(output)
                    }
                }
                conn.disconnect()
                finishWithSavedFile(outFile)
            } catch (e: Exception) {
                runOnUiThread {
                    Toast.makeText(this, "Gagal download: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun finishWithSavedFile(outFile: File) {
        runOnUiThread {
            Toast.makeText(this, "Tersimpan rapi: ${outFile.name}", Toast.LENGTH_SHORT).show()
            val data = Intent().apply {
                putExtra("saved_path", outFile.absolutePath)
                putExtra("saved_name", outFile.name)
            }
            setResult(Activity.RESULT_OK, data)
            finish()
        }
    }

    inner class BlobDownloader {
        @JavascriptInterface
        fun saveBase64(dataUrl: String, fileName: String) {
            thread(start = true) {
                try {
                    val base64Part = dataUrl.substringAfter("base64,", "")
                    if (base64Part.isEmpty()) return@thread
                    val bytes = Base64.decode(base64Part, Base64.DEFAULT)
                    val outFile = File(getInstrumentalDir(), fileName)
                    FileOutputStream(outFile).use { it.write(bytes) }
                    finishWithSavedFile(outFile)
                } catch (e: Exception) {
                    runOnUiThread {
                        Toast.makeText(this@WebVocalRemoverActivity, "Gagal menyimpan file: ${e.message}", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_FILE_CHOOSER) {
            val cb = filePathCallback ?: return
            filePathCallback = null
            if (resultCode == Activity.RESULT_OK && data?.data != null) {
                cb.onReceiveValue(arrayOf(data.data!!))
            } else {
                cb.onReceiveValue(null)
            }
        }
    }

    override fun onBackPressed() {
        if (webView.canGoBack()) webView.goBack() else super.onBackPressed()
    }

    override fun onDestroy() {
        webView.destroy()
        super.onDestroy()
    }
}
