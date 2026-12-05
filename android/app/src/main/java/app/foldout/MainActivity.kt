package app.foldout

import android.Manifest
import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.addCallback
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewClientCompat
import com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions
import com.google.mlkit.vision.documentscanner.GmsDocumentScanning
import com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Foldout as an Android app: the same scanner page as the website, shown in a
 * WebView, with the few things a web page cannot do by itself wired to Android:
 *
 *  - "Take Photo" opens Google's document scanner (ML Kit), which finds, captures
 *    and crops the page; without it, the page's own live camera or the camera app
 *  - "Choose from Library" opens the photo picker
 *  - text recognition (ML Kit) for searchable PDFs
 *  - Share: the made PDF or JPGs go to the Android share sheet
 *  - Share the app: its own APK, from the About page
 *  - saved PDFs and JPGs go to Downloads/Foldout
 *  - the Back button steps back through the scanner's screens
 *
 * Everything else, including the saved scans (IndexedDB), is the web page itself.
 */
class MainActivity : ComponentActivity() {

    private lateinit var web: WebView

    /** The page's file input waiting for a photo. It must always get an answer, even null, or it stops working. */
    private var pendingPhoto: ValueCallback<Array<Uri>>? = null

    /** Where the camera app was asked to write the photo. Kept across a restart. */
    private var cameraFile: File? = null

    /**
     * A photo that came back after Android stopped and restarted the app while the
     * camera or picker was open. The page's request died with the old page, so the
     * photo is handed to the new page by URL once it has loaded.
     */
    private var photosForPage: List<String> = emptyList()
    /** Whether photosForPage are pages already found and cropped by the document scanner. */
    private var photosAreCropped = false
    private var pageLoaded = false

    private val pickPhoto = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        when {
            pendingPhoto != null -> answerPhoto(uri)
            uri != null -> copyToCameraDir(uri, "picked")?.let { handToPage(listOf(it)) }
        }
    }
    /**
     * The page asking for the live camera (its viewfinder with auto-capture).
     * Granted once Android's camera permission is; if that is refused, the
     * page falls back to the phone's own camera app.
     */
    private var pendingCameraRequest: PermissionRequest? = null
    private val askCameraPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val request = pendingCameraRequest ?: return@registerForActivityResult
        pendingCameraRequest = null
        if (granted) request.grant(arrayOf(PermissionRequest.RESOURCE_VIDEO_CAPTURE)) else request.deny()
    }

    private val takePhoto = registerForActivityResult(ActivityResultContracts.TakePicture()) { saved ->
        val file = cameraFile
        when {
            pendingPhoto != null -> answerPhoto(if (saved && file != null) uriFor(file) else null)
            saved && file != null && file.length() > 0 -> handToPage(listOf(file))
        }
    }

    /**
     * Page after page in one go, each cropped and turned. Full mode adds the
     * scanner's own clean-up (shadows, stains, fingers) to its review screen.
     */
    private val scanner by lazy {
        GmsDocumentScanning.getClient(
            GmsDocumentScannerOptions.Builder()
                .setGalleryImportAllowed(false)
                .setPageLimit(MAX_PAGES)
                .setResultFormats(GmsDocumentScannerOptions.RESULT_FORMAT_JPEG)
                .setScannerMode(GmsDocumentScannerOptions.SCANNER_MODE_FULL)
                .build()
        )
    }

    private val textRecognizer by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }

    private val scanDocument = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        if (result.resultCode != RESULT_OK) {
            web.evaluateJavascript("window.foldoutScanCancelled && window.foldoutScanCancelled()", null)
            return@registerForActivityResult
        }
        val pages = GmsDocumentScanningResult.fromActivityResultIntent(result.data)?.pages.orEmpty()
        // Up to 30 full-size JPEGs: copied off the UI thread.
        Thread {
            val stamp = System.currentTimeMillis()
            val files = pages.mapIndexedNotNull { i, page -> copyToCameraDir(page.imageUri, "scan$stamp-$i") }
            runOnUiThread {
                if (files.isEmpty()) {
                    web.evaluateJavascript("window.foldoutScanFailed && window.foldoutScanFailed()", null)
                    return@runOnUiThread
                }
                handToPage(files, cropped = true)
                val dropped = pages.size - files.size
                if (dropped > 0) web.evaluateJavascript("window.foldoutScanDropped && window.foldoutScanDropped($dropped)", null)
            }
        }.start()
    }

    private fun startScan() {
        scanner.getStartScanIntent(this)
            .addOnSuccessListener { sender -> scanDocument.launch(IntentSenderRequest.Builder(sender).build()) }
            .addOnFailureListener { scanUnavailable() }
    }

    /** No Play services, or its scanner could not start: the page uses its own camera. */
    private fun scanUnavailable() {
        web.evaluateJavascript("window.foldoutScanUnavailable && window.foldoutScanUnavailable()", null)
    }

    private val cameraDir by lazy { File(cacheDir, "camera").apply { mkdirs() } }

    private val assets by lazy {
        WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
            .addPathHandler("/camera/", WebViewAssetLoader.InternalStoragePathHandler(this, cameraDir))
            .build()
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Light icons on the dark page, whatever the phone's own theme is.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        if (savedInstanceState == null) {
            clearOldCameraPhotos()
        } else {
            cameraFile = savedInstanceState.getString(STATE_CAMERA_FILE)?.let { File(cameraDir, it) }
        }

        web = WebView(this).apply {
            setBackgroundColor(Color.parseColor("#14161A"))
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            // The page comes from the app's own assets through the asset loader;
            // it never needs to read files or content:// URLs directly.
            settings.allowFileAccess = false
            settings.allowContentAccess = true // the picked photo arrives as a content:// URL
            settings.mediaPlaybackRequiresUserGesture = false // the camera preview plays by itself
            webViewClient = PageClient()
            webChromeClient = ChromeClient()
            addJavascriptInterface(Bridge(), "FoldoutAndroid")
        }

        // Keep the page clear of the status bar, navigation bar and keyboard.
        val frame = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#14161A"))
            addView(web, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        }
        ViewCompat.setOnApplyWindowInsetsListener(frame) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime() or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            WindowInsetsCompat.CONSUMED
        }
        setContentView(frame)

        onBackPressedDispatcher.addCallback(this) {
            web.evaluateJavascript("window.foldoutBack ? window.foldoutBack() : false") { handled ->
                if (handled != "true") finish()
            }
        }

        if (savedInstanceState == null || web.restoreState(savedInstanceState) == null) web.loadUrl(START_URL)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        web.saveState(outState)
        cameraFile?.let { outState.putString(STATE_CAMERA_FILE, it.name) }
    }

    override fun onDestroy() {
        answerPhoto(null)
        web.destroy()
        super.onDestroy()
    }

    // ------------------------------------------------------------------ photos

    private fun answerPhoto(uri: Uri?) {
        pendingPhoto?.onReceiveValue(uri?.let { arrayOf(it) })
        pendingPhoto = null
    }

    private fun uriFor(file: File): Uri = FileProvider.getUriForFile(this, "$packageName.files", file)

    private fun openCamera() {
        val file = File(cameraDir, "scan-${System.currentTimeMillis()}.jpg")
        cameraFile = file
        try {
            takePhoto.launch(uriFor(file))
        } catch (e: ActivityNotFoundException) {
            openPicker() // no camera app: offer the library instead
        } catch (e: SecurityException) {
            // Android does not let an app that asks for the camera permission
            // hand off to the camera app while that permission is refused.
            Toast.makeText(this, R.string.camera_refused, Toast.LENGTH_LONG).show()
            openPicker()
        }
    }

    private fun openPicker() {
        pickPhoto.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
    }

    /** Camera photos are only needed until the page has read them. */
    private fun clearOldCameraPhotos() {
        cameraDir.listFiles()?.forEach { it.delete() }
    }

    /** A picked or scanned photo copied to where the page can fetch it. */
    private fun copyToCameraDir(uri: Uri, prefix: String): File? = try {
        val file = File(cameraDir, "$prefix-${System.currentTimeMillis()}.jpg")
        contentResolver.openInputStream(uri)!!.use { input -> file.outputStream().use { input.copyTo(it) } }
        file
    } catch (e: Exception) {
        null
    }

    private fun handToPage(files: List<File>, cropped: Boolean = false) {
        photosForPage = files.map { it.name }
        photosAreCropped = cropped
        if (pageLoaded) sendPhotoToPage()
    }

    private fun sendPhotoToPage() {
        if (photosForPage.isEmpty()) return
        val urls = JSONArray(photosForPage.map { "https://$ASSET_HOST/camera/$it" })
        photosForPage = emptyList()
        web.evaluateJavascript("window.foldoutReceivePhotos && window.foldoutReceivePhotos($urls, $photosAreCropped)", null)
    }

    /**
     * Reads the text on a page (a JPEG data: URL) and answers the page with
     * window.foldoutTextResult(id, {lines: [{text, box: [left, top, right, bottom]}]}),
     * or null when nothing could be read.
     */
    private fun recognizeText(id: Int, dataUrl: String) {
        val answer = { json: String -> runOnUiThread { web.evaluateJavascript("window.foldoutTextResult && window.foldoutTextResult($id, $json)", null) } }
        // Pages are read at up to about 4 MP (plenty for text); boxes are scaled
        // back to the page's own pixels. Out of memory gives no text, not a crash.
        var sample = 1
        val bitmap = try {
            val bytes = Base64.decode(dataUrl.substringAfter(','), Base64.DEFAULT)
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            while (bounds.outWidth.toLong() * bounds.outHeight / (sample.toLong() * sample) > 4_000_000L) sample *= 2
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
        } catch (e: Throwable) {
            null
        } ?: return answer("null")
        textRecognizer.process(InputImage.fromBitmap(bitmap, 0))
            .addOnSuccessListener { text ->
                val lines = JSONArray()
                for (block in text.textBlocks) for (line in block.lines) {
                    val box = line.boundingBox ?: continue
                    val edges = listOf(box.left, box.top, box.right, box.bottom).map { it * sample }
                    lines.put(JSONObject().put("text", line.text).put("box", JSONArray(edges)))
                }
                // U+2028/2029 are valid in JSON but end a line in older JavaScript.
                answer(JSONObject().put("lines", lines).toString().replace("\u2028", "\\u2028").replace("\u2029", "\\u2029"))
            }
            .addOnFailureListener { answer("null") }
            .addOnCompleteListener { bitmap.recycle() }
    }

    // ------------------------------------------------------------------ the page

    private inner class PageClient : WebViewClientCompat() {
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
            assets.shouldInterceptRequest(request.url)

        override fun onPageFinished(view: WebView, url: String) {
            pageLoaded = true
            sendPhotoToPage()
        }

        /** The page never leaves its own address; anything else would open in the browser. */
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            if (request.url.host == ASSET_HOST) return false
            try {
                startActivity(Intent(Intent.ACTION_VIEW, request.url))
            } catch (_: ActivityNotFoundException) {
            }
            return true
        }
    }

    private inner class ChromeClient : WebChromeClient() {
        override fun onShowFileChooser(
            webView: WebView,
            callback: ValueCallback<Array<Uri>>,
            params: FileChooserParams,
        ): Boolean {
            answerPhoto(null) // a chooser that was never answered
            pendingPhoto = callback
            // "Take Photo" is the input with capture="environment".
            if (params.isCaptureEnabled) openCamera() else openPicker()
            return true
        }

        /** The page's live camera. Only the camera, and only for the app's own page. */
        override fun onPermissionRequest(request: PermissionRequest) {
            val wantsCameraOnly = request.resources.all { it == PermissionRequest.RESOURCE_VIDEO_CAPTURE }
            if (request.origin.host != ASSET_HOST || !wantsCameraOnly) {
                request.deny()
                return
            }
            if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                request.grant(arrayOf(PermissionRequest.RESOURCE_VIDEO_CAPTURE))
            } else {
                pendingCameraRequest?.deny()
                pendingCameraRequest = request
                askCameraPermission.launch(Manifest.permission.CAMERA)
            }
        }

        override fun onPermissionRequestCanceled(request: PermissionRequest) {
            if (pendingCameraRequest == request) pendingCameraRequest = null
        }
    }

    /** What the page can call, as window.FoldoutAndroid. */
    private inner class Bridge {
        /** "Take Photo": opens the document scanner; the page comes back through foldoutReceivePhoto. */
        @JavascriptInterface
        fun scanDocument() {
            runOnUiThread { startScan() }
        }

        /**
         * Shares files the page made: a JSON list of {name, mime, dataUrl}.
         * They are written to the cache's share folder (emptied each time)
         * and offered to other apps through a FileProvider URL.
         */
        @JavascriptInterface
        fun shareFiles(json: String) {
            val uris = ArrayList<Uri>()
            var mime = "*/*"
            try {
                val list = JSONArray(json)
                val dir = File(cacheDir, "share").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
                val types = mutableSetOf<String>()
                for (i in 0 until list.length()) {
                    val item = list.getJSONObject(i)
                    val name = item.getString("name").replace(Regex("[^A-Za-z0-9._ -]"), "_").ifBlank { "scan" }
                    val file = File(dir, name)
                    file.writeBytes(Base64.decode(item.getString("dataUrl").substringAfter(','), Base64.DEFAULT))
                    uris.add(uriFor(file))
                    types.add(item.optString("mime", "application/octet-stream"))
                }
                mime = types.singleOrNull() ?: "*/*"
            } catch (e: Throwable) {
                runOnUiThread { Toast.makeText(this@MainActivity, R.string.share_failed, Toast.LENGTH_SHORT).show() }
                return
            }
            if (uris.isEmpty()) return
            val send = if (uris.size == 1) {
                Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0])
            } else {
                Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            }
            send.type = mime
            send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            // ClipData carries the read permission to whichever app is picked.
            send.clipData = android.content.ClipData.newRawUri(null, uris[0]).apply { uris.drop(1).forEach { addItem(android.content.ClipData.Item(it)) } }
            runOnUiThread {
                try {
                    startActivity(Intent.createChooser(send, null))
                } catch (e: ActivityNotFoundException) {
                    Toast.makeText(this@MainActivity, R.string.share_failed, Toast.LENGTH_SHORT).show()
                }
            }
        }

        /** {version, size, split} for the About page; split: installed in parts (Play), can't be sent as one file. */
        @JavascriptInterface
        fun appInfo(): String {
            val info = packageManager.getPackageInfo(packageName, 0)
            val apk = File(applicationInfo.sourceDir)
            return JSONObject()
                .put("version", info.versionName ?: "")
                .put("size", apk.length())
                .put("split", !applicationInfo.splitSourceDirs.isNullOrEmpty())
                .toString()
        }

        /** Shares the app's own APK through the share sheet. */
        @JavascriptInterface
        fun shareApp() {
            try {
                if (!applicationInfo.splitSourceDirs.isNullOrEmpty()) error("split install")
                val version = packageManager.getPackageInfo(packageName, 0).versionName ?: "app"
                val dir = File(cacheDir, "share").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
                val copy = File(dir, "Foldout-$version.apk")
                File(applicationInfo.sourceDir).inputStream().use { input -> copy.outputStream().use { input.copyTo(it) } }
                val uri = uriFor(copy)
                val send = Intent(Intent.ACTION_SEND)
                    .setType("application/vnd.android.package-archive")
                    .putExtra(Intent.EXTRA_STREAM, uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                send.clipData = android.content.ClipData.newRawUri(null, uri)
                runOnUiThread { startActivity(Intent.createChooser(send, getString(R.string.share_app))) }
            } catch (e: Throwable) {
                runOnUiThread { Toast.makeText(this@MainActivity, R.string.share_failed, Toast.LENGTH_SHORT).show() }
            }
        }

        /** Reads a page's text for a searchable PDF; answers through foldoutTextResult. */
        @JavascriptInterface
        fun recognizeText(id: Int, dataUrl: String) {
            this@MainActivity.recognizeText(id, dataUrl) // runs on the bridge thread, off the UI thread
        }

        /** Saves a file the page made (a PDF or JPG, as a data: URL) to Downloads/Foldout. */
        @JavascriptInterface
        fun saveFile(dataUrl: String, fileName: String, mimeType: String) {
            val safeName = fileName.replace(Regex("[^A-Za-z0-9._ -]"), "_").ifBlank { "scan" }
            val ok = try {
                val bytes = Base64.decode(dataUrl.substringAfter(','), Base64.DEFAULT)
                saveToDownloads(bytes, safeName, mimeType)
                true
            } catch (e: Exception) {
                false
            }
            runOnUiThread {
                val message = getString(if (ok) R.string.saved_to else R.string.save_failed, safeName)
                Toast.makeText(this@MainActivity, message, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun saveToDownloads(bytes: ByteArray, name: String, mimeType: String) {
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, mimeType)
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Foldout")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val resolver = contentResolver
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: error("could not create $name")
        try {
            resolver.openOutputStream(uri)!!.use { it.write(bytes) }
            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
    }

    private companion object {
        const val ASSET_HOST = "appassets.androidplatform.net"
        const val START_URL = "https://$ASSET_HOST/assets/foldout-scanner.html"
        const val STATE_CAMERA_FILE = "camera_file"
        const val MAX_PAGES = 30
    }
}
