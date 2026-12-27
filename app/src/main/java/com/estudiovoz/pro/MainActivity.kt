package com.estudiovoz.pro

import android.Manifest
import android.app.DownloadManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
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
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.URLDecoder
import java.util.UUID

class MainActivity : AppCompatActivity() {
    private lateinit var swipeRefresh: SwipeRefreshLayout
    private lateinit var webView: WebView
    private lateinit var progressBar: ProgressBar
    private lateinit var errorPanel: LinearLayout
    private lateinit var voiceStorage: VoiceStorageManager

    private var filePathCallback: android.webkit.ValueCallback<Array<Uri>>? = null
    private var pendingAudio: PendingAudio? = null
    private var lastPickedAudioUri: Uri? = null

    private val audioPickerLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val callback = filePathCallback
            filePathCallback = null
            if (callback != null) {
                val uri = if (result.resultCode == RESULT_OK) result.data?.data else null
                if (uri != null) {
                    lastPickedAudioUri = uri
                }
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
        voiceStorage = VoiceStorageManager(this)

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

        val voicesFab = Button(this).apply {
            text = "Mis Voces"
            textSize = 13f
            isAllCaps = false
            setTextColor(Color.WHITE)
            setPadding(dp(14), dp(8), dp(14), dp(8))
            elevation = dp(6).toFloat()
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#FF7C00"))
                cornerRadius = dp(20).toFloat()
            }
            setOnClickListener { openVoicesDialog() }
        }
        root.addView(
            voicesFab,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.END
            ).apply {
                topMargin = dp(12)
                marginEnd = dp(12)
            }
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

    private fun openVoicesDialog() {
        val voices = voiceStorage.getVoices()
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(12))
        }

        val saveCurrentBtn = Button(this).apply {
            text = "+ Guardar voz actual"
            isAllCaps = false
            setOnClickListener {
                promptSaveCurrentVoice()
            }
        }
        container.addView(saveCurrentBtn)

        if (voices.isEmpty()) {
            container.addView(TextView(this).apply {
                text = "Aún no tienes voces guardadas.\nSube una muestra en Clonar Voz y pulsa '+ Guardar voz actual'."
                textSize = 14f
                setPadding(0, dp(16), 0, dp(8))
            })
            AlertDialog.Builder(this)
                .setTitle("Mis Voces Guardadas")
                .setView(container)
                .setNegativeButton("Cerrar", null)
                .show()
            return
        }

        val scrollView = ScrollView(this)
        val listLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(10), 0, 0)
        }

        var dialogRef: AlertDialog? = null

        voices.forEach { voice ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(8), 0, dp(8))
            }

            val infoLayout = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            infoLayout.addView(TextView(this).apply {
                text = voice.name
                textSize = 15f
                setTextColor(Color.BLACK)
            })
            if (voice.transcript.isNotBlank()) {
                infoLayout.addView(TextView(this).apply {
                    text = voice.transcript.take(60) + if (voice.transcript.length > 60) "..." else ""
                    textSize = 12f
                    setTextColor(Color.DKGRAY)
                })
            }

            val loadBtn = Button(this).apply {
                text = "Cargar"
                isAllCaps = false
                setOnClickListener {
                    dialogRef?.dismiss()
                    injectSavedVoiceIntoWebView(voice)
                }
            }

            val deleteBtn = Button(this).apply {
                text = "X"
                setOnClickListener {
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("Eliminar voz")
                        .setMessage("¿Eliminar '${voice.name}'?")
                        .setPositiveButton("Eliminar") { _, _ ->
                            voiceStorage.deleteVoice(voice)
                            dialogRef?.dismiss()
                            openVoicesDialog()
                        }
                        .setNegativeButton("Cancelar", null)
                        .show()
                }
            }

            row.addView(infoLayout)
            row.addView(loadBtn)
            row.addView(deleteBtn)
            listLayout.addView(row)
        }

        scrollView.addView(listLayout)
        container.addView(scrollView)

        val dialog = AlertDialog.Builder(this)
            .setTitle("Mis Voces Guardadas (${voices.size})")
            .setView(container)
            .setNegativeButton("Cerrar", null)
            .create()
        dialogRef = dialog
        dialog.show()
    }
    private fun promptSaveCurrentVoice() {
        val audioUri = lastPickedAudioUri
        if (audioUri == null) {
            showToast("Primero sube una muestra de audio en la pestaña Clonar Voz.")
            return
        }

        val nameInput = EditText(this).apply {
            hint = "Ej. Voz Narrador, Kaiosama..."
        }
        val wrapper = FrameLayout(this).apply {
            setPadding(dp(20), dp(10), dp(20), 0)
            addView(nameInput)
        }

        AlertDialog.Builder(this)
            .setTitle("Guardar voz clonada")
            .setMessage("Escribe un nombre para identificar esta voz:")
            .setView(wrapper)
            .setPositiveButton("Guardar") { _, _ ->
                val voiceName = nameInput.text.toString().trim()
                if (voiceName.isEmpty()) {
                    showToast("Debes escribir un nombre.")
                    return@setPositiveButton
                }
                readTranscriptFromWebView { transcript ->
                    try {
                        voiceStorage.saveVoice(voiceName, audioUri, transcript)
                        showToast("Voz '$voiceName' guardada correctamente.")
                    } catch (e: Exception) {
                        showToast("Error al guardar voz: ${e.localizedMessage ?: "error"}")
                    }
                }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun readTranscriptFromWebView(onResult: (String) -> Unit) {
        val js = """
            (function() {
              var textareas = Array.from(document.querySelectorAll('textarea'));
              for (var i = 0; i < textareas.length; i++) {
                var ta = textareas[i];
                var containerText = (ta.closest('label, .wrap, .block, div') ? ta.closest('label, .wrap, .block, div').innerText : '').toLowerCase();
                if (containerText.includes('locutor') || containerText.includes('muestra') || containerText.includes('opcional')) {
                  return ta.value || '';
                }
              }
              var visible = textareas.filter(function(t) { return t.offsetParent !== null; });
              return visible.length > 0 ? (visible[0].value || '') : '';
            })();
        """.trimIndent()

        webView.evaluateJavascript(js) { raw ->
            val decoded = try {
                if (raw == null || raw == "null") "" else JSONObject("{\"v\":$raw}").getString("v")
            } catch (_: Exception) {
                raw?.trim('"').orEmpty()
            }
            onResult(decoded)
        }
    }

    private fun injectSavedVoiceIntoWebView(voice: ClonedVoice) {
        val base64Audio = voiceStorage.getAudioBase64(voice)
        if (base64Audio == null) {
            showToast("No se encontró el archivo de audio guardado.")
            return
        }

        val js = """
            (function() {
              try {
                var transcript = ${JSONObject.quote(voice.transcript)};
                var textareas = Array.from(document.querySelectorAll('textarea'));
                var targetTa = null;
                for (var i = 0; i < textareas.length; i++) {
                  var ta = textareas[i];
                  var containerText = (ta.closest('label, .wrap, .block, div') ? ta.closest('label, .wrap, .block, div').innerText : '').toLowerCase();
                  if (containerText.includes('locutor') || containerText.includes('muestra') || containerText.includes('opcional')) {
                    targetTa = ta;
                    break;
                  }
                }
                if (!targetTa) {
                  var visible = textareas.filter(function(t) { return t.offsetParent !== null; });
                  if (visible.length > 0) targetTa = visible[0];
                }
                if (targetTa) {
                  var nativeSetter = Object.getOwnPropertyDescriptor(window.HTMLTextAreaElement.prototype, 'value').set;
                  nativeSetter.call(targetTa, transcript);
                  targetTa.dispatchEvent(new Event('input', { bubbles: true }));
                  targetTa.dispatchEvent(new Event('change', { bubbles: true }));
                }

                var b64 = ${JSONObject.quote(base64Audio)};
                var mime = ${JSONObject.quote(voice.mimeType)};
                var fileName = ${JSONObject.quote(voice.fileName)};
                var byteChars = atob(b64);
                var byteNumbers = new Array(byteChars.length);
                for (var j = 0; j < byteChars.length; j++) {
                  byteNumbers[j] = byteChars.charCodeAt(j);
                }
                var byteArray = new Uint8Array(byteNumbers);
                var file = new File([byteArray], fileName, { type: mime });
                var dt = new DataTransfer();
                dt.items.add(file);

                var fileInputs = Array.from(document.querySelectorAll('input[type="file"]'));
                var audioInput = fileInputs.find(function(inp) {
                  return (inp.accept || '').includes('audio') || inp.offsetParent !== null;
                }) || fileInputs[0];

                if (audioInput) {
                  audioInput.files = dt.files;
                  audioInput.dispatchEvent(new Event('change', { bubbles: true }));
                  return 'OK';
                }
                return 'NO_INPUT';
              } catch (e) {
                return 'ERR:' + e.message;
              }
            })();
        """.trimIndent()

        webView.evaluateJavascript(js) { res ->
            val clean = res?.trim('"').orEmpty()
            when {
                clean == "OK" -> showToast("Voz '${voice.name}' cargada.")
                clean == "NO_INPUT" -> showToast("Abre la pestaña 'Clonar Voz' antes de cargar.")
                else -> showToast("No se pudo cargar la voz ($clean).")
            }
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

    data class ClonedVoice(
        val id: String,
        val name: String,
        val fileName: String,
        val mimeType: String,
        val transcript: String
    )

    class VoiceStorageManager(private val context: Context) {
        private val voicesDir = File(context.filesDir, "voces_clonadas").apply {
            if (!exists()) mkdirs()
        }
        private val metadataFile = File(voicesDir, "voces.json")

        fun getVoices(): List<ClonedVoice> {
            if (!metadataFile.exists()) return emptyList()
            return try {
                val array = JSONArray(metadataFile.readText())
                val list = mutableListOf<ClonedVoice>()
                for (i in 0 until array.length()) {
                    val obj = array.getJSONObject(i)
                    val fileName = obj.getString("fileName")
                    if (File(voicesDir, fileName).exists()) {
                        list.add(
                            ClonedVoice(
                                id = obj.getString("id"),
                                name = obj.getString("name"),
                                fileName = fileName,
                                mimeType = obj.optString("mimeType", "audio/wav"),
                                transcript = obj.optString("transcript", "")
                            )
                        )
                    }
                }
                list
            } catch (_: Exception) {
                emptyList()
            }
        }

        fun saveVoice(name: String, sourceUri: Uri, transcript: String): ClonedVoice {
            val id = UUID.randomUUID().toString()
            val mimeType = context.contentResolver.getType(sourceUri) ?: "audio/wav"
            val originalName = resolveDisplayName(sourceUri)
            val extension = originalName.substringAfterLast('.', "").ifBlank {
                when {
                    mimeType.contains("mpeg") || mimeType.contains("mp3") -> "mp3"
                    mimeType.contains("ogg") -> "ogg"
                    mimeType.contains("m4a") || mimeType.contains("mp4") -> "m4a"
                    else -> "wav"
                }
            }
            val storedFileName = "$id.$extension"
            val destinationFile = File(voicesDir, storedFileName)

            context.contentResolver.openInputStream(sourceUri)?.use { input ->
                FileOutputStream(destinationFile).use { output ->
                    input.copyTo(output)
                }
            } ?: throw IllegalStateException("No se pudo leer el archivo de audio")

            val newVoice = ClonedVoice(
                id = id,
                name = name.trim(),
                fileName = storedFileName,
                mimeType = mimeType,
                transcript = transcript.trim()
            )
            val updated = getVoices() + newVoice
            saveMetadata(updated)
            return newVoice
        }

        fun deleteVoice(voice: ClonedVoice) {
            val file = File(voicesDir, voice.fileName)
            if (file.exists()) file.delete()
            val updated = getVoices().filterNot { it.id == voice.id }
            saveMetadata(updated)
        }

        fun getAudioBase64(voice: ClonedVoice): String? {
            val file = File(voicesDir, voice.fileName)
            if (!file.exists()) return null
            return Base64.encodeToString(file.readBytes(), Base64.NO_WRAP)
        }

        private fun saveMetadata(voices: List<ClonedVoice>) {
            val array = JSONArray()
            voices.forEach { voice ->
                array.put(
                    JSONObject().apply {
                        put("id", voice.id)
                        put("name", voice.name)
                        put("fileName", voice.fileName)
                        put("mimeType", voice.mimeType)
                        put("transcript", voice.transcript)
                    }
                )
            }
            metadataFile.writeText(array.toString())
        }

        private fun resolveDisplayName(uri: Uri): String {
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (nameIndex >= 0 && cursor.moveToFirst()) {
                    return cursor.getString(nameIndex) ?: "muestra.wav"
                }
            }
            return uri.lastPathSegment ?: "muestra.wav"
        }
    }

    companion object {
        private const val STUDIO_URL = "https://sujok59-estudio-voz-china-pro.hf.space"
    }
}
