package dev.spliceleaf.editor

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.util.Base64
import android.view.View
import android.view.WindowManager
import android.webkit.*
import android.widget.EditText
import android.widget.LinearLayout
import androidx.media3.transformer.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.util.concurrent.Executors

private const val ORIGIN = "https://appassets.androidplatform.net"
private const val HOME = "$ORIGIN/index.html"
private const val PICK = 41
private const val SAVE = 42
private const val TERMUX = 43

@androidx.media3.common.util.UnstableApi
class WorkspaceActivity : Activity() {
    private lateinit var web: WebView
    private var port: WebMessagePort? = null
    private val worker = Executors.newSingleThreadExecutor()
    private val keys = mutableMapOf<String, String>()
    private var permissionResult: (() -> Unit)? = null
    private var selection: ValueCallback<Array<Uri>>? = null
    private var saving: Pair<String, File>? = null
    private var rendering: Transformer? = null
    private var renderId: String? = null
    private var exportProject: String? = null
    private val receipts by lazy { getSharedPreferences("exports", MODE_PRIVATE) }
    private val library by lazy { File(filesDir, "sources").apply { mkdirs() } }

    private fun source(name: String): File {
        require(name.matches(Regex("[a-f0-9-]{36}\\.(mp4|webm|mov|m4a|mp3|wav|ogg|jpg|png|webp|gif|aac|bin)")))
        return File(library, name)
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        web = WebView(this)
        web.setOnApplyWindowInsetsListener { view, insets ->
            view.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop,
                insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
            insets
        }
        setContentView(web)
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            mediaPlaybackRequiresUserGesture = false
        }
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) =
                request.isForMainFrame && request.url.toString() != HOME

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
                return runCatching { resource(request) }.getOrElse {
                    WebResourceResponse("text/plain", "UTF-8", 404, "Not found", emptyMap(), ByteArrayInputStream(byteArrayOf()))
                }
            }

            override fun onPageFinished(view: WebView, url: String) {
                if (url != HOME) return
                port?.close()
                val channel = web.createWebMessageChannel()
                port = channel[0]
                channel[0].setWebMessageCallback(object : WebMessagePort.WebMessageCallback() {
                    override fun onMessage(sender: WebMessagePort, message: WebMessage) {
                        val request = runCatching { JSONObject(message.data!!) }.getOrNull() ?: return
                        val id = request.optString("id")
                        try { handle(id, request) } catch (error: Exception) {
                            reply(id, error = error.message ?: "Android request failed")
                        }
                    }
                })
                web.postWebMessage(WebMessage("workspace", arrayOf(channel[1])), Uri.parse(ORIGIN))
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(view: WebView, callback: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
                selection?.onReceiveValue(null)
                selection = callback
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("*/*").putExtra(Intent.EXTRA_ALLOW_MULTIPLE, params.mode == FileChooserParams.MODE_OPEN_MULTIPLE)
                startActivityForResult(intent, PICK)
                return true
            }
        }
        web.loadUrl(HOME)
    }

    private fun resource(request: WebResourceRequest): WebResourceResponse {
        val path = request.url.path!!.removePrefix("/")
        require(request.url.toString().startsWith("$ORIGIN/") && !path.contains(".."))
        val type = when (val extension = path.substringAfterLast('.')) {
            "js", "mjs" -> "text/javascript"
            "css" -> "text/css"
            "woff2" -> "font/woff2"
            "html" -> "text/html"
            else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?: "application/octet-stream"
        }
        if (!path.startsWith("media/")) return WebResourceResponse(type, null, assets.open(path))
        val file = source(path.removePrefix("media/"))
        val length = file.length()
        val range = request.requestHeaders.entries.firstOrNull { it.key.equals("range", true) }?.value
        val start = range?.substringAfter("bytes=")?.substringBefore('-')?.toLongOrNull() ?: 0L
        val end = minOf(range?.substringAfter('-')?.toLongOrNull() ?: length - 1, length - 1)
        require(start in 0..end)
        val headers = mutableMapOf("Accept-Ranges" to "bytes", "Content-Length" to (end - start + 1).toString(),
            "X-Content-Type-Options" to "nosniff")
        if (range != null) headers["Content-Range"] = "bytes $start-$end/$length"
        val stream = file.inputStream().apply { channel.position(start) }
        return WebResourceResponse(type, null, if (range == null) 200 else 206,
            if (range == null) "OK" else "Partial Content", headers, stream)
    }

    private fun reply(id: String, value: Any? = null, error: String? = null) = runOnUiThread {
        if (!isDestroyed) port?.postMessage(WebMessage(JSONObject().put("id", id).put("value", value).put("error", error).toString()))
    }

    private fun background(id: String, task: () -> Any) = worker.execute {
        try { reply(id, task()) } catch (error: Exception) { reply(id, error = error.message ?: "Operation failed") }
    }

    private fun monitor(id: String, transformer: Transformer) {
        val holder = ProgressHolder()
        var previous = -1
        web.post(object : Runnable {
            override fun run() {
                if (isDestroyed || rendering !== transformer) return
                if (transformer.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE && previous != holder.progress) {
                    previous = holder.progress
                    port?.postMessage(WebMessage(JSONObject().put("id", id).put("percent", previous).toString()))
                }
                web.postDelayed(this, 350)
            }
        })
    }

    private fun openExport(project: String, share: Boolean) {
        val uri = Uri.parse(receipts.getString(project, null) ?: error("Export this video again to open it."))
        contentResolver.openFileDescriptor(uri, "r")?.close() ?: error("Saved video unavailable")
        val intent = if (share) {
            Intent(Intent.ACTION_SEND).setType("video/mp4").putExtra(Intent.EXTRA_STREAM, uri).apply {
                clipData = ClipData.newRawUri("Video", uri)
            }
        } else Intent(Intent.ACTION_VIEW).setDataAndType(uri, "video/mp4")
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        startActivity(if (share) Intent.createChooser(intent, "Share video") else intent)
    }

    private fun handle(id: String, request: JSONObject) {
        when (request.getString("action")) {
            "legacy" -> { startActivity(Intent(this, EditorActivity::class.java)); reply(id) }
            "forget" -> { keys.clear(); reply(id) }
            "agent", "speech" -> confirm(id, request)
            "write" -> background(id) {
                val file = source(request.getString("name"))
                val offset = request.getLong("offset")
                require(file.length() == offset && (offset > 0 || !file.exists()))
                file.appendBytes(Base64.decode(request.getString("data"), Base64.DEFAULT))
                file.length()
            }
            "discard" -> background(id) { source(request.getString("name")).delete() }
            "openExport" -> {
                openExport(request.getString("project"), request.optBoolean("share"))
                reply(id, true)
            }
            "subtitles" -> {
                check(saving == null && rendering == null)
                val file = File.createTempFile("subtitles", ".txt", cacheDir)
                file.writeText(request.getString("text"))
                save(id, file, request.getString("name"), "text/plain")
            }
            "export" -> {
                check(saving == null && rendering == null) { "Another export is running" }
                val composition = Movie.composition(request, cacheDir, ::source)
                val file = File(cacheDir, "render.mp4")
                file.delete()
                val listener = object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, result: ExportResult) {
                        if (renderId != id) return
                        renderId = null
                        rendering = null
                        web.keepScreenOn = false
                        if (!isDestroyed) {
                            exportProject = request.getString("project")
                            save(id, file, request.getString("name"), "video/mp4")
                        }
                    }
                    override fun onError(composition: Composition, result: ExportResult, error: ExportException) {
                        if (renderId != id) return
                        renderId = null
                        web.keepScreenOn = false
                        rendering = null
                        file.delete()
                        reply(id, error = "MP4 export failed: ${error.errorCodeName}")
                    }
                }
                val transformer = Transformer.Builder(this).setVideoMimeType("video/avc").setAudioMimeType("audio/mp4a-latm")
                    .addListener(listener).build()
                transformer.start(composition, file.path)
                rendering = transformer
                renderId = id
                web.keepScreenOn = true
                monitor(id, transformer)
            }
            "cancel" -> {
                if (request.getString("target") != renderId) return reply(id, false)
                renderId = null
                rendering?.cancel()
                rendering = null
                web.keepScreenOn = false
                File(cacheDir, "render.mp4").delete()
                reply(request.getString("target"), error = "Export cancelled")
                reply(id)
            }
            else -> reply(id, error = "Unknown Android operation")
        }
    }

    private fun save(id: String, file: File, name: String, mime: String) {
        saving = id to file
        startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType(mime).putExtra(Intent.EXTRA_TITLE, name), SAVE)
    }

    private fun confirm(id: String, request: JSONObject) {
        val speech = request.getString("action") == "speech"
        val claude = request.optString("provider") == "claude"
        val provider = if (claude) "Claude" else "OpenAI"
        val prompt = request.optString("prompt")
        val dialog = AlertDialog.Builder(this).setTitle(if (speech) "Transcribe with OpenAI" else provider)
            .setMessage(if (speech) "Upload this source’s AAC audio for transcription? Usage charges may apply."
                else "Send your prompt, recent thread text and timeline including filenames and captions? No media is attached. Usage charges may apply.")
            .setNegativeButton("Cancel") { _, _ -> reply(id, error = "Cancelled") }
            .setOnCancelListener { reply(id, error = "Cancelled") }
        if (!speech && request.optBoolean("termux")) {
            dialog.setTitle(if (claude) "Claude Code in Termux" else "Codex in Termux").setPositiveButton("Run CLI") { _, _ ->
                val run = {
                    if (checkSelfPermission(TermuxResult.PERMISSION) == PackageManager.PERMISSION_GRANTED)
                        TermuxResult.run(this, claude, prompt) { reply(id, it) }
                    else reply(id, error = "Termux permission required")
                }
                if (checkSelfPermission(TermuxResult.PERMISSION) == PackageManager.PERMISSION_GRANTED) run()
                else {
                    permissionResult = run
                    requestPermissions(arrayOf(TermuxResult.PERMISSION), TERMUX)
                }
            }.show()
            return
        }
        val fields = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val key = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            isSaveEnabled = false
            hint = "API key · session only"
            setText(keys[provider])
        }
        val model = EditText(this).apply {
            setSingleLine()
            setText(request.optString("model").ifBlank { if (claude) "claude-sonnet-4-5" else "gpt-4.1-mini" })
        }
        fields.addView(key)
        if (!speech) fields.addView(model)
        val form = dialog.setView(fields).setPositiveButton("Send") { _, _ ->
            val secret = key.text.toString().trim()
            val modelId = model.text.toString().trim()
            if (secret.isBlank() || modelId.isBlank()) reply(id, error = "Enter a key and model")
            else {
                keys[provider] = secret
                background(id) {
                    if (!speech) Providers.plan(claude, secret, modelId, prompt)
                    else {
                        val uri = Uri.fromFile(source(request.getString("media")))
                        val cut = Cut()
                        cut.clips.add(Cut.Clip(uri.toString(), "Audio", 0, request.getLong("durationMs")))
                        val segments = JSONArray()
                        for (cue in Captions.generate(this, cut, secret).captions) {
                            segments.put(JSONObject().put("text", cue.text()).put("start", cue.start() / 1000.0).put("end", cue.end() / 1000.0))
                        }
                        segments
                    }
                }
            }
        }.create()
        form.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        form.show()
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        if (code == TERMUX) { permissionResult?.invoke(); permissionResult = null }
    }

    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        super.onActivityResult(code, result, data)
        if (code == PICK) {
            val items = data?.clipData
            val uris = if (result != RESULT_OK) null else if (items != null) Array(items.itemCount) { items.getItemAt(it).uri }
                else data?.data?.let { arrayOf(it) }
            selection?.onReceiveValue(uris?.filter { it.scheme == "content" }?.toTypedArray())
            selection = null
        } else if (code == SAVE) {
            val (id, file) = saving ?: return
            val uri = data?.data
            val project = exportProject
            exportProject = null
            background(id) {
                try {
                    require(result == RESULT_OK && uri != null && uri.scheme == "content") { "Export cancelled" }
                    Media.copy(contentResolver, file, uri)
                    if (project != null) {
                        runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                        receipts.edit().putString(project, uri.toString()).apply()
                    }
                    true
                } finally {
                    file.delete()
                    runOnUiThread { saving = null }
                }
            }
        }
    }

    override fun onBackPressed() {
        web.evaluateJavascript("window.workspaceBack?.()") { if (it != "true") moveTaskToBack(true) }
    }

    override fun onDestroy() {
        selection?.onReceiveValue(null)
        rendering?.cancel()
        port?.close()
        worker.shutdown()
        web.destroy()
        super.onDestroy()
    }
}
