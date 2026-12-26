package com.estudiovoz.pro

import android.Manifest
import android.app.DownloadManager
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.DownloadListener
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.URLDecoder

class MainActivity : AppCompatActivity() {
    private lateinit var swipeRefresh: SwipeRefreshLayout
    private lateinit var webView: WebView
    private lateinit var progressBar: ProgressBar
    private lateinit var errorPanel: LinearLayout
    private var filePathCallback: android.webkit.ValueCallback<Array<Uri>>? = null
    private var pendingAudio: PendingAudio? = null

    private val audioPickerLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val callback = filePathCallback
            filePathCallback = null
            if (callback != null) {
                val uri = if (result.resultCode == RESULT_OK) result.data?.data else null
                callback.onReceiveValue(uri?.let { arrayOf(it) })
            }
        }

    private val storagePermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            val audio = pendingAudio
            pendingAudio = null
            if (granted && audio != null) {
                saveAudio(audio)
            } else if (audio != null) {
                showToast(getString(R.string.storage_permission_required))
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = FrameLayout(this)
        swipeRefresh = SwipeRefreshLayout(this)
        webView = WebView(this)
        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            isIndeterminate = false
        }
        errorPanel = createErrorPanel()

        swipeRefresh.addView(
            webView,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        root.addView(
            swipeRefresh,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        root.addView(
            progressBar,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                dp(4),
                Gravity.TOP
            )
        )
        root.addView(
            errorPanel,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        setContentView(root)

        configureWebView()
        swipeRefresh.setOnRefreshListener { webView.reload() }
        swipeRefresh.isEnabled = webView.scrollY == 0
        webView.setOnScrollChangeListener { _, _, scrollY, _, _ ->
            swipeRefresh.isEnabled = scrollY == 0
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (webView.canGoBack()) {
                    webView.goBack()
                } else {
                    finish()
                }
            }
        })

        if (savedInstanceState == null) {
            webView.loadUrl(STUDIO_URL)
        } else {
            webView.restoreState(savedInstanceState)
        }
    }

    private fun configureWebView() {
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            allowFileAccess = true
            allowContentAccess = true
            mediaPlaybackRequiresUserGesture = false
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
        }
        webView.addJavascriptInterface(AndroidDownloader(), "AndroidDownloader")
        webView.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                errorPanel.visibility = View.GONE
            }

            override fun shouldOverrideUrlLoading(
                view: WebView,
                request: WebResourceRequest
            ): Boolean = handleNavigation(request.url)

            @Suppress("DEPRECATION")
            override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean =
                handleNavigation(Uri.parse(url))

            override fun onReceivedError(
                view: WebView,
                request: WebResourceRequest,
                error: android.webkit.WebResourceError
            ) {
                super.onReceivedError(view, request, error)
                if (request.isForMainFrame) showNetworkError()
            }
        }
        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) {
                progressBar.progress = newProgress
                progressBar.visibility = if (newProgress < 100) View.VISIBLE else View.GONE
                if (newProgress >= 100) swipeRefresh.isRefreshing = false
            }

            override fun onShowFileChooser(
                webView: WebView,
                callback: android.webkit.ValueCallback<Array<Uri>>,
                fileChooserParams: FileChooserParams
            ): Boolean {
                filePathCallback?.onReceiveValue(null)
                filePathCallback = callback
                return try {
                    val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = "audio/*"
                        putExtra(
                            Intent.EXTRA_MIME_TYPES,
                            arrayOf(
                                "audio/wav",
                                "audio/mpeg",
                                "audio/mp3",
                                "audio/ogg",
                                "audio/x-m4a",
                                "audio/*"
                            )
                        )
                    }
                    audioPickerLauncher.launch(intent)
                    true
                } catch (_: Exception) {
                    filePathCallback?.onReceiveValue(null)
                    filePathCallback = null
                    false
                }
            }
        }
        webView.setDownloadListener(DownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
            when {
                url.startsWith("blob:", ignoreCase = true) ||
                url.startsWith("data:", ignoreCase = true) ->
                downloadWebContent(url, contentDisposition, mimeType)
                url.startsWith("http://", ignoreCase = true) ||
                    url.startsWith("https://", ignoreCase = true) ->
                    enqueueDownload(url, userAgent, contentDisposition, mimeType)
            }
        })
    }

    private fun handleNavigation(uri: Uri): Boolean {
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return false

        val host = uri.host?.lowercase().orEmpty()
        val isInAppDomain = host == "hf.space" ||
            host.endsWith(".hf.space") ||
            host == "huggingface.co" ||
            host.endsWith(".huggingface.co")
        if (isInAppDomain) return false

        return try {
            startActivity(Intent(Intent.ACTION_VIEW, uri))
            true
        } catch (_: Exception) {
            showToast(getString(R.string.network_error))
            true
        }
    }

    private fun showNetworkError() {
        errorPanel.visibility = View.VISIBLE
        progressBar.visibility = View.GONE
        swipeRefresh.isRefreshing = false
    }

    private fun createErrorPanel(): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(32, 32, 32, 32)
            setBackgroundColor(0xFFFFFFFF.toInt())
            visibility = View.GONE

            addView(TextView(this@MainActivity).apply {
                text = getString(R.string.network_error)
                textSize = 16f
                gravity = Gravity.CENTER
            })
            addView(Button(this@MainActivity).apply {
                text = getString(R.string.retry)
                setOnClickListener {
                    errorPanel.visibility = View.GONE
                    webView.loadUrl(STUDIO_URL)
                }
            })
        }

    private fun downloadWebContent(url: String, contentDisposition: String?, mimeType: String?) {
        val fileName = if (url.startsWith("data:", ignoreCase = true)) {
            "audio"
        } else {
            downloadFileName(url, contentDisposition).takeIf { it != "audio" } ?: "audio"
        }
        val script = """
            (function() {
              fetch(${JSONObject.quote(url)})
                .then(function(response) {
                  if (!response.ok) throw new Error('HTTP ' + response.status);
                  return response.blob();
                })
                .then(function(blob) {
                  var reader = new FileReader();
                  reader.onloadend = function() {
                    AndroidDownloader.saveBase64Audio(
                      reader.result,
                      ${JSONObject.quote(fileName)},
                      blob.type || ${JSONObject.quote(mimeType ?: "application/octet-stream")}
                    );
                  };
                  reader.readAsDataURL(blob);
                })
                .catch(function(error) {
                  AndroidDownloader.reportDownloadError(String(error));
                });
            })();
        """.trimIndent()
        webView.evaluateJavascript(script, null)
    }

    private fun enqueueDownload(
        url: String,
        userAgent: String?,
        contentDisposition: String?,
        mimeType: String?
    ) {
        try {
            val request = DownloadManager.Request(Uri.parse(url))
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .setDestinationInExternalPublicDir(
                    Environment.DIRECTORY_DOWNLOADS,
                    downloadFileName(url, contentDisposition)
                )
            if (!userAgent.isNullOrBlank()) request.addRequestHeader("User-Agent", userAgent)
            val cookie = CookieManager.getInstance().getCookie(url)
            if (!cookie.isNullOrBlank()) request.addRequestHeader("Cookie", cookie)
            if (!mimeType.isNullOrBlank()) request.setMimeType(mimeType)
            val manager = getSystemService(DOWNLOAD_SERVICE) as DownloadManager
            manager.enqueue(request)
        } catch (exception: Exception) {
            showToast(getString(R.string.download_failed, exception.localizedMessage ?: "error"))
        }
    }

    private fun downloadFileName(url: String, contentDisposition: String?): String {
        val fromDisposition = contentDisposition
            ?.substringAfter("filename=", "")
            ?.trim()
            ?.trim('"')
            ?.takeIf { it.isNotBlank() }
        val fromUrl = Uri.parse(url).lastPathSegment
        val candidate = fromDisposition ?: fromUrl ?: "audio"
        return sanitizeFileName(
            try {
                URLDecoder.decode(candidate, Charsets.UTF_8.name())
            } catch (_: IllegalArgumentException) {
                candidate
            }
        )
    }

    private inner class AndroidDownloader {
        @JavascriptInterface
        fun reportDownloadError(message: String) {
            runOnUiThread {
                showToast(
                    getString(
                        R.string.download_failed,
                        message.ifBlank { "no se pudo leer el audio" }
                    )
                )
            }
        }

        @JavascriptInterface
        fun saveBase64Audio(base64Data: String, fileName: String, mimeType: String) {
            runOnUiThread {
                try {
                    val encoded = base64Data.substringAfter(',', base64Data)
                    val bytes = Base64.decode(encoded, Base64.DEFAULT)
                    if (bytes.isEmpty()) throw IllegalArgumentException("El audio está vacío")
                    val audio = PendingAudio(bytes, sanitizeFileName(fileName), mimeType)
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
                        ContextCompat.checkSelfPermission(
                            this@MainActivity,
                            Manifest.permission.WRITE_EXTERNAL_STORAGE
                        ) != PackageManager.PERMISSION_GRANTED
                    ) {
                        pendingAudio = audio
                        storagePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                    } else {
                        saveAudio(audio)
                    }
                } catch (exception: Exception) {
                    showToast(
                        getString(
                            R.string.download_failed,
                            exception.localizedMessage ?: "datos de audio no válidos"
                        )
                    )
                }
            }
        }
    }

    private fun saveAudio(audio: PendingAudio) {
        try {
            val fileName = audio.fileName.ifBlank { "audio" }
            var savedFileName = fileName
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                    put(MediaStore.Downloads.MIME_TYPE, audio.mimeType.ifBlank { "audio/*" })
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val resolver = contentResolver
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: throw IllegalStateException("No se pudo crear el archivo")
                try {
                    resolver.openOutputStream(uri)?.use { it.write(audio.bytes) }
                        ?: throw IllegalStateException("No se pudo abrir el archivo")
                    val completed = ContentValues().apply {
                        put(MediaStore.Downloads.IS_PENDING, 0)
                    }
                    resolver.update(uri, completed, null, null)
                } catch (exception: Exception) {
                    resolver.delete(uri, null, null)
                    throw exception
                }
            } else {
                val downloads = Environment.getExternalStoragePublicDirectory(
                    Environment.DIRECTORY_DOWNLOADS
                )
                if (!downloads.exists() && !downloads.mkdirs()) {
                    throw IllegalStateException("No se pudo crear la carpeta Downloads")
                }
                val destination = uniqueFile(downloads, fileName)
                savedFileName = destination.name
                FileOutputStream(destination).use { it.write(audio.bytes) }
            }
            showToast(getString(R.string.download_saved, savedFileName))
        } catch (exception: Exception) {
            showToast(
                getString(
                    R.string.download_failed,
                    exception.localizedMessage ?: "error"
                )
            )
        }
    }

    private fun uniqueFile(directory: File, requestedName: String): File {
        val base = File(requestedName).name
        val initial = File(directory, base)
        if (!initial.exists()) return initial

        val extension = base.substringAfterLast('.', "")
        val stem = if (extension.isEmpty()) base else base.removeSuffix(".$extension")
        var index = 1
        while (true) {
            val name = if (extension.isEmpty()) "$stem ($index)" else "$stem ($index).$extension"
            val candidate = File(directory, name)
            if (!candidate.exists()) return candidate
            index++
        }
    }

    private fun sanitizeFileName(name: String): String {
        val safeName = name.substringAfterLast('/').substringAfterLast('\\')
            .replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001F]"), "_")
            .trim()
        return safeName.ifBlank { "audio" }
    }

    private fun showToast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onSaveInstanceState(outState: Bundle) {
        webView.saveState(outState)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        filePathCallback?.onReceiveValue(null)
        filePathCallback = null
        webView.destroy()
        super.onDestroy()
    }

    private data class PendingAudio(
        val bytes: ByteArray,
        val fileName: String,
        val mimeType: String
    )

    companion object {
        private const val STUDIO_URL = "https://sujok59-estudio-voz-china-pro.hf.space"
    }
}
