package com.custom.fullscreenapp

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.DownloadManager
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.ContactsContract
import android.provider.MediaStore
import android.provider.Settings
import android.util.Base64
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.JavascriptInterface
import android.webkit.MimeTypeMap
import android.webkit.PermissionRequest
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

class MainActivity : AppCompatActivity() {

    companion object {
        private const val APP_URL = "https://mscport.github.io/msc/"
        private const val LOCAL_FALLBACK_URL = "file:///android_asset/index.html"
        private const val REQ_CODE_PERMISSIONS = 1001
        private const val REQ_CODE_GEO = 1002
        private const val REQ_CODE_WEB_CAMERA = 1003
        private const val REQ_CODE_CONTACTS = 1004
    }

    private lateinit var webView: WebView
    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    private var cameraImageUri: Uri? = null
    private var pendingGeoOrigin: String? = null
    private var pendingGeoCallback: GeolocationPermissions.Callback? = null
    private var pendingWebPermissionRequest: PermissionRequest? = null
    private var nextSuggestedFilename: String? = null
    private var lastDownloadManagerId: Long = -1L
    private var lastFailedUrl: String = APP_URL
    private var isShowingOfflinePage: Boolean = false

    private val fileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val callback = filePathCallback
        filePathCallback = null
        if (callback == null) return@registerForActivityResult

        var results: Array<Uri>? = null
        if (result.resultCode == Activity.RESULT_OK) {
            val data = result.data
            val clipData = data?.clipData
            val dataUri = data?.data
            if (clipData != null && clipData.itemCount > 0) {
                results = Array(clipData.itemCount) { i -> clipData.getItemAt(i).uri }
            } else if (dataUri != null) {
                results = arrayOf(dataUri)
            } else if (cameraImageUri != null) {
                results = arrayOf(cameraImageUri!!)
            }
        }
        callback.onReceiveValue(results)
    }

    private val contactPickerLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        var pickedName = ""
        var pickedPhone = ""
        if (result.resultCode == Activity.RESULT_OK) {
            val contactUri = result.data?.data
            if (contactUri != null) {
                try {
                    val projection = arrayOf(
                        ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                        ContactsContract.CommonDataKinds.Phone.NUMBER
                    )
                    contentResolver.query(contactUri, projection, null, null, null)?.use { cursor ->
                        if (cursor.moveToFirst()) {
                            val nameIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                            val numIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                            if (nameIdx >= 0) pickedName = cursor.getString(nameIdx) ?: ""
                            if (numIdx >= 0) pickedPhone = cursor.getString(numIdx) ?: ""
                        }
                    }
                } catch (e: Exception) {
                    Toast.makeText(this, "Contact পড়তে সমস্যা হয়েছে: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }
        deliverPickedContactToWeb(pickedName, pickedPhone)
    }

    private val downloadCompleteReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val id = intent?.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L) ?: -1L
            if (id != -1L && id == lastDownloadManagerId) {
                try {
                    val dm = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
                    val uri = dm.getUriForDownloadedFile(id)
                    val mime = dm.getMimeTypeForDownloadedFile(id) ?: "*/*"
                    if (uri != null) {
                        openDownloadedUri(uri, mime)
                    }
                } catch (_: Exception) {
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        webView = WebView(this)
        setContentView(webView)

        requestEssentialRuntimePermissions()
        registerDownloadCompleteReceiver()
        setupWebView()
        setupBackNavigation()

        val targetUrl = if (APP_URL.isNotBlank()) APP_URL else LOCAL_FALLBACK_URL
        lastFailedUrl = targetUrl
        if (targetUrl.startsWith("http") && !isNetworkAvailable()) {
            showOfflineErrorPage(webView)
        } else {
            isShowingOfflinePage = false
            webView.loadUrl(targetUrl)
        }
    }

    override fun onDestroy() {
        try {
            unregisterReceiver(downloadCompleteReceiver)
        } catch (_: Exception) {
        }
        super.onDestroy()
    }

    private fun registerDownloadCompleteReceiver() {
        val filter = IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(downloadCompleteReceiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(downloadCompleteReceiver, filter)
        }
    }

    private fun requestEssentialRuntimePermissions() {
        val needed = mutableListOf<String>()
        val basePerms = mutableListOf(
            Manifest.permission.CAMERA,
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.READ_CONTACTS
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            basePerms.add(Manifest.permission.READ_MEDIA_IMAGES)
        } else {
            basePerms.add(Manifest.permission.READ_EXTERNAL_STORAGE)
            if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
                basePerms.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            }
        }

        for (perm in basePerms) {
            if (ContextCompat.checkSelfPermission(this, perm) != PackageManager.PERMISSION_GRANTED) {
                needed.add(perm)
            }
        }
        if (needed.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, needed.toTypedArray(), REQ_CODE_PERMISSIONS)
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        when (requestCode) {
            REQ_CODE_GEO -> {
                val granted = grantResults.any { it == PackageManager.PERMISSION_GRANTED }
                pendingGeoCallback?.invoke(pendingGeoOrigin, granted, false)
                pendingGeoOrigin = null
                pendingGeoCallback = null
            }
            REQ_CODE_WEB_CAMERA -> {
                val req = pendingWebPermissionRequest
                pendingWebPermissionRequest = null
                if (req != null) {
                    val granted = grantResults.any { it == PackageManager.PERMISSION_GRANTED }
                    if (granted) req.grant(req.resources) else req.deny()
                }
            }
            REQ_CODE_CONTACTS -> {
                val granted = grantResults.any { it == PackageManager.PERMISSION_GRANTED }
                if (granted) {
                    openSystemPhonebookPicker()
                } else {
                    Toast.makeText(this, "Contact পারমিশন Allow করুন", Toast.LENGTH_SHORT).show()
                    deliverPickedContactToWeb("", "")
                }
            }
        }
    }

    private fun launchNativeContactPicker() {
        runOnUiThread {
            if (ContextCompat.checkSelfPermission(
                    this, Manifest.permission.READ_CONTACTS
                ) == PackageManager.PERMISSION_GRANTED
            ) {
                openSystemPhonebookPicker()
            } else {
                ActivityCompat.requestPermissions(
                    this,
                    arrayOf(Manifest.permission.READ_CONTACTS),
                    REQ_CODE_CONTACTS
                )
            }
        }
    }

    private fun openSystemPhonebookPicker() {
        try {
            val pickIntent = Intent(Intent.ACTION_PICK, ContactsContract.CommonDataKinds.Phone.CONTENT_URI)
            contactPickerLauncher.launch(pickIntent)
        } catch (e: Exception) {
            Toast.makeText(this, "Phonebook ওপেন করা যায়নি: ${e.message}", Toast.LENGTH_SHORT).show()
            deliverPickedContactToWeb("", "")
        }
    }

    private fun deliverPickedContactToWeb(name: String, phone: String) {
        val safeName = JSONObject.quote(name)
        val safePhone = JSONObject.quote(phone)
        runOnUiThread {
            webView.evaluateJavascript(
                "window.__onNativeContactPicked && window.__onNativeContactPicked($safeName, $safePhone);",
                null
            )
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        val settings = webView.settings
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.databaseEnabled = true
        settings.allowFileAccess = true
        settings.allowContentAccess = true
        settings.javaScriptCanOpenWindowsAutomatically = true
        settings.mediaPlaybackRequiresUserGesture = false
        settings.setGeolocationEnabled(true)
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
        settings.cacheMode = WebSettings.LOAD_DEFAULT
        settings.useWideViewPort = true
        settings.loadWithOverviewMode = true

        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)

        val bridge = DownloadBridge()
        webView.addJavascriptInterface(bridge, "AndroidDownloader")
        webView.addJavascriptInterface(bridge, "Android")

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val url = request?.url?.toString() ?: return false
                if (url.startsWith("http://") || url.startsWith("https://") || url.startsWith("file://")) {
                    return false
                }
                return try {
                    val intent = if (url.startsWith("intent://")) {
                        Intent.parseUri(url, Intent.URI_INTENT_SCHEME)
                    } else {
                        Intent(Intent.ACTION_VIEW, Uri.parse(url))
                    }
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    startActivity(intent)
                    true
                } catch (_: Exception) {
                    true
                }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                if (!isShowingOfflinePage) {
                    injectBlobDownloadInterceptor(view)
                    injectNativeContactPickerPolyfill(view)
                }
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                if (request?.isForMainFrame == true) {
                    val failed = request.url?.toString()
                    if (!failed.isNullOrBlank() && failed.startsWith("http")) {
                        lastFailedUrl = failed
                    }
                    view?.stopLoading()
                    showOfflineErrorPage(view)
                }
            }

            @Suppress("DEPRECATION")
            override fun onReceivedError(
                view: WebView?,
                errorCode: Int,
                description: String?,
                failingUrl: String?
            ) {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
                    if (!failingUrl.isNullOrBlank() && failingUrl.startsWith("http")) {
                        lastFailedUrl = failingUrl
                    }
                    view?.stopLoading()
                    showOfflineErrorPage(view)
                }
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            // 1. GPS / Location access for navigator.geolocation
            override fun onGeolocationPermissionsShowPrompt(
                origin: String?,
                callback: GeolocationPermissions.Callback?
            ) {
                val hasFine = ContextCompat.checkSelfPermission(
                    this@MainActivity, Manifest.permission.ACCESS_FINE_LOCATION
                ) == PackageManager.PERMISSION_GRANTED
                val hasCoarse = ContextCompat.checkSelfPermission(
                    this@MainActivity, Manifest.permission.ACCESS_COARSE_LOCATION
                ) == PackageManager.PERMISSION_GRANTED

                if (hasFine || hasCoarse) {
                    callback?.invoke(origin, true, false)
                } else {
                    pendingGeoOrigin = origin
                    pendingGeoCallback = callback
                    ActivityCompat.requestPermissions(
                        this@MainActivity,
                        arrayOf(
                            Manifest.permission.ACCESS_FINE_LOCATION,
                            Manifest.permission.ACCESS_COARSE_LOCATION
                        ),
                        REQ_CODE_GEO
                    )
                }
            }

            // 2. Live Camera access for getUserMedia() inside WebView
            override fun onPermissionRequest(request: PermissionRequest?) {
                if (request == null) return
                runOnUiThread {
                    val needsCamera = request.resources.contains(PermissionRequest.RESOURCE_VIDEO_CAPTURE)
                    if (needsCamera && ContextCompat.checkSelfPermission(
                            this@MainActivity, Manifest.permission.CAMERA
                        ) != PackageManager.PERMISSION_GRANTED
                    ) {
                        pendingWebPermissionRequest = request
                        ActivityCompat.requestPermissions(
                            this@MainActivity,
                            arrayOf(Manifest.permission.CAMERA),
                            REQ_CODE_WEB_CAMERA
                        )
                    } else {
                        request.grant(request.resources)
                    }
                }
            }

            // 3. File Input + Direct Camera Capture for <input type="file">
            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                this@MainActivity.filePathCallback?.onReceiveValue(null)
                this@MainActivity.filePathCallback = filePathCallback

                val acceptTypes = fileChooserParams?.acceptTypes ?: arrayOf("*/*")
                val wantsImage = acceptTypes.any { it.contains("image", ignoreCase = true) || it == "*/*" || it.isBlank() }

                val contentIntent = Intent(Intent.ACTION_GET_CONTENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = if (acceptTypes.size == 1 && acceptTypes[0].isNotBlank()) acceptTypes[0] else "*/*"
                    if (fileChooserParams?.mode == FileChooserParams.MODE_OPEN_MULTIPLE) {
                        putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                    }
                }

                val extraIntents = mutableListOf<Intent>()
                cameraImageUri = null
                if (wantsImage && ContextCompat.checkSelfPermission(
                        this@MainActivity, Manifest.permission.CAMERA
                    ) == PackageManager.PERMISSION_GRANTED
                ) {
                    try {
                        val photoFile = File.createTempFile("MSC_CAM_", ".jpg", cacheDir)
                        val photoUri = FileProvider.getUriForFile(
                            this@MainActivity,
                            "${applicationContext.packageName}.fileprovider",
                            photoFile
                        )
                        cameraImageUri = photoUri
                        val camIntent = Intent(MediaStore.ACTION_IMAGE_CAPTURE).apply {
                            putExtra(MediaStore.EXTRA_OUTPUT, photoUri)
                            addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        extraIntents.add(camIntent)
                    } catch (_: Exception) {
                    }
                }

                val chooser = Intent(Intent.ACTION_CHOOSER).apply {
                    putExtra(Intent.EXTRA_INTENT, contentIntent)
                    putExtra(Intent.EXTRA_TITLE, "ফাইল বা ক্যামেরা নির্বাচন করুন")
                    if (extraIntents.isNotEmpty()) {
                        putExtra(Intent.EXTRA_INITIAL_INTENTS, extraIntents.toTypedArray())
                    }
                }

                return try {
                    fileChooserLauncher.launch(chooser)
                    true
                } catch (_: Exception) {
                    this@MainActivity.filePathCallback = null
                    false
                }
            }
        }

        // 4. Download Listener (handles data:, blob:, and http/https downloads + Auto-Open)
        webView.setDownloadListener { url, userAgent, contentDisposition, mimetype, _ ->
            val guessedName = nextSuggestedFilename?.takeIf { it.isNotBlank() }
                ?: URLUtil.guessFileName(url, contentDisposition, mimetype)
            nextSuggestedFilename = null

            when {
                url.startsWith("data:") -> {
                    saveDataUriToDownloads(url, guessedName, mimetype)
                }
                url.startsWith("blob:") -> {
                    val safeName = guessedName.replace("'", "")
                    val safeMime = (mimetype ?: "application/octet-stream").replace("'", "")
                    val js = """
                        (function() {
                            fetch('$url')
                                .then(r => r.blob())
                                .then(b => {
                                    var reader = new FileReader();
                                    reader.onloadend = function() {
                                        if (window.AndroidDownloader) {
                                            window.AndroidDownloader.saveBase64File(reader.result, '$safeName', '$safeMime');
                                        }
                                    };
                                    reader.readAsDataURL(b);
                                })
                                .catch(function() {
                                    if (window.AndroidDownloader) {
                                        window.AndroidDownloader.onDownloadError('Blob download failed');
                                    }
                                });
                        })();
                    """.trimIndent()
                    webView.evaluateJavascript(js, null)
                }
                else -> {
                    try {
                        val request = DownloadManager.Request(Uri.parse(url)).apply {
                            val resolvedMime = mimetype ?: "application/octet-stream"
                            setMimeType(resolvedMime)
                            val cookies = CookieManager.getInstance().getCookie(url)
                            if (!cookies.isNullOrEmpty()) addRequestHeader("cookie", cookies)
                            addRequestHeader("User-Agent", userAgent)
                            setTitle(guessedName)
                            setDescription("ডাউনলোড হচ্ছে...")
                            setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                            setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, guessedName)
                        }
                        val dm = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
                        lastDownloadManagerId = dm.enqueue(request)
                        Toast.makeText(this, "ডাউনলোড শুরু হয়েছে: $guessedName", Toast.LENGTH_SHORT).show()
                    } catch (e: Exception) {
                        Toast.makeText(this, "ডাউনলোড ব্যর্থ: ${e.message}", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    private fun injectBlobDownloadInterceptor(view: WebView?) {
        val js = """
            (function() {
                if (window.__mscDownloadHooked) return;
                window.__mscDownloadHooked = true;
                document.addEventListener('click', function(e) {
                    var a = e.target && e.target.closest ? e.target.closest('a[download]') : null;
                    if (!a) return;
                    var dlName = a.getAttribute('download') || '';
                    if (dlName && window.AndroidDownloader) {
                        window.AndroidDownloader.setNextFilename(dlName);
                    }
                }, true);
            })();
        """.trimIndent()
        view?.evaluateJavascript(js, null)
    }

    // Force-override navigator.contacts & ContactsManager.prototype.select inside Android WebView
    private fun injectNativeContactPickerPolyfill(view: WebView?) {
        val js = """
            (function() {
                var pendingResolve = null;
                window.__onNativeContactPicked = function(name, tel) {
                    var res = pendingResolve;
                    pendingResolve = null;
                    if (!res) return;
                    if (!name && !tel) {
                        res([]);
                    } else {
                        res([{
                            name: name ? [String(name)] : [],
                            tel: tel ? [String(tel)] : []
                        }]);
                    }
                };
                var nativeSelect = function(props, opts) {
                    return new Promise(function(resolve) {
                        pendingResolve = resolve;
                        try {
                            var bridge = window.AndroidDownloader || window.Android;
                            if (bridge && typeof bridge.pickContact === 'function') {
                                bridge.pickContact();
                            } else {
                                pendingResolve = null;
                                resolve([]);
                            }
                        } catch (e) {
                            pendingResolve = null;
                            resolve([]);
                        }
                    });
                };
                var contactsApi = {
                    getProperties: function() {
                        return Promise.resolve(['name', 'tel']);
                    },
                    select: nativeSelect
                };
                try {
                    Object.defineProperty(navigator, 'contacts', {
                        value: contactsApi,
                        configurable: true,
                        enumerable: true,
                        writable: true
                    });
                } catch (e) {}
                try {
                    if (navigator.contacts) {
                        Object.defineProperty(navigator.contacts, 'select', {
                            value: nativeSelect,
                            configurable: true,
                            writable: true
                        });
                    }
                } catch (e) {}
                try {
                    if (window.ContactsManager && window.ContactsManager.prototype) {
                        window.ContactsManager.prototype.select = nativeSelect;
                    }
                } catch (e) {}
                window.__mscNativeContactSelect = nativeSelect;
            })();
        """.trimIndent()
        view?.evaluateJavascript(js, null)
    }


    private fun isNetworkAvailable(): Boolean {
        return try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                val net = cm.activeNetwork ?: return false
                val caps = cm.getNetworkCapabilities(net) ?: return false
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            } else {
                @Suppress("DEPRECATION")
                cm.activeNetworkInfo?.isConnected == true
            }
        } catch (_: Exception) {
            true
        }
    }

    private fun showOfflineErrorPage(view: WebView?) {
        isShowingOfflinePage = true
        val offlineHtml = """
            <!DOCTYPE html>
            <html lang="bn">
            <head>
                <meta charset="UTF-8">
                <meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no">
                <title>ইন্টারনেট সংযোগ নেই</title>
                <style>
                    * { box-sizing: border-box; margin: 0; padding: 0; font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif; }
                    body {
                        min-height: 100vh;
                        display: flex;
                        align-items: center;
                        justify-content: center;
                        background: linear-gradient(160deg, #0f172a 0%, #1e3a8a 55%, #0f172a 100%);
                        color: #f8fafc;
                        padding: 24px;
                    }
                    .card {
                        width: 100%;
                        max-width: 360px;
                        background: rgba(255, 255, 255, 0.97);
                        color: #0f172a;
                        border-radius: 24px;
                        padding: 32px 24px;
                        text-align: center;
                        box-shadow: 0 24px 50px rgba(0, 0, 0, 0.35);
                    }
                    .logo-wrap {
                        width: 82px;
                        height: 82px;
                        margin: 0 auto 14px;
                        border-radius: 50%;
                        background: #eff6ff;
                        border: 3px solid #2563eb;
                        display: flex;
                        align-items: center;
                        justify-content: center;
                        overflow: hidden;
                    }
                    .logo-wrap img {
                        width: 100%;
                        height: 100%;
                        object-fit: cover;
                    }
                    .club-name {
                        font-size: 13px;
                        font-weight: 800;
                        color: #1e40af;
                        letter-spacing: 0.4px;
                        margin-bottom: 18px;
                    }
                    .icon-badge {
                        width: 64px;
                        height: 64px;
                        margin: 0 auto 14px;
                        border-radius: 50%;
                        background: #fef2f2;
                        color: #dc2626;
                        display: flex;
                        align-items: center;
                        justify-content: center;
                    }
                    h1 {
                        font-size: 20px;
                        font-weight: 800;
                        color: #111827;
                        margin-bottom: 8px;
                    }
                    p {
                        font-size: 14px;
                        line-height: 1.55;
                        color: #475569;
                        margin-bottom: 24px;
                    }
                    .btn {
                        width: 100%;
                        border: none;
                        border-radius: 14px;
                        padding: 14px 18px;
                        font-size: 15px;
                        font-weight: 700;
                        cursor: pointer;
                        display: flex;
                        align-items: center;
                        justify-content: center;
                        gap: 8px;
                        transition: transform 0.12s ease;
                    }
                    .btn:active { transform: scale(0.97); }
                    .btn-primary {
                        background: linear-gradient(135deg, #2563eb, #1d4ed8);
                        color: #ffffff;
                        box-shadow: 0 8px 20px rgba(37, 99, 235, 0.35);
                        margin-bottom: 12px;
                    }
                    .btn-secondary {
                        background: #f1f5f9;
                        color: #1e293b;
                        border: 1px solid #cbd5e1;
                    }
                </style>
            </head>
            <body>
                <div class="card">
                    <div class="logo-wrap">
                        <img src="msc_logo.png" alt="MSC" onerror="this.style.display='none'">
                    </div>
                    <div class="club-name">মডার্ণ স্পোর্টিং ক্লাব (MSC)</div>
                    <div class="icon-badge">
                        <svg width="32" height="32" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round">
                            <line x1="1" y1="1" x2="23" y2="23"></line>
                            <path d="M16.72 11.06A10.94 10.94 0 0 1 19 12.55"></path>
                            <path d="M5 12.55a10.94 10.94 0 0 1 5.17-2.39"></path>
                            <path d="M10.71 5.05A16 16 0 0 1 22.58 9"></path>
                            <path d="M1.42 9a15.91 15.91 0 0 1 4.7-2.88"></path>
                            <path d="M8.53 16.11a6 6 0 0 1 6.95 0"></path>
                            <line x1="12" y1="20" x2="12.01" y2="20"></line>
                        </svg>
                    </div>
                    <h1>ইন্টারনেট সংযোগ নেই</h1>
                    <p>অ্যাপটি ব্যবহার করতে অনুগ্রহ করে আপনার ফোনের Mobile Data অথবা Wi-Fi চালু করে আবার চেষ্টা করুন।</p>
                    <button class="btn btn-primary" onclick="window.AndroidDownloader && window.AndroidDownloader.retryLastUrl()">
                        আবার চেষ্টা করুন
                    </button>
                    <button class="btn btn-secondary" onclick="window.AndroidDownloader && window.AndroidDownloader.openNetworkSettings()">
                        ইন্টারনেট সেটিংস খুলুন
                    </button>
                </div>
                <script>
                    window.addEventListener('online', function() {
                        if (window.AndroidDownloader && window.AndroidDownloader.retryLastUrl) {
                            window.AndroidDownloader.retryLastUrl();
                        }
                    });
                </script>
            </body>
            </html>
        """.trimIndent()
        runOnUiThread {
            view?.loadDataWithBaseURL("file:///android_asset/", offlineHtml, "text/html", "UTF-8", null)
        }
    }

    private fun retryLastFailedUrl() {
        runOnUiThread {
            if (!isNetworkAvailable()) {
                Toast.makeText(this, "এখনো ইন্টারনেট সংযোগ পাওয়া যায়নি", Toast.LENGTH_SHORT).show()
                return@runOnUiThread
            }
            isShowingOfflinePage = false
            val target = lastFailedUrl.takeIf { it.startsWith("http") }
                ?: APP_URL.takeIf { it.isNotBlank() }
                ?: LOCAL_FALLBACK_URL
            webView.loadUrl(target)
        }
    }

    private fun openDeviceNetworkSettings() {
        runOnUiThread {
            try {
                val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY)
                } else {
                    Intent(Settings.ACTION_WIRELESS_SETTINGS)
                }
                startActivity(intent)
            } catch (_: Exception) {
                try {
                    startActivity(Intent(Settings.ACTION_SETTINGS))
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (!isShowingOfflinePage && webView.canGoBack()) {
                    webView.goBack()
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })
    }

    private fun saveDataUriToDownloads(dataUri: String, filename: String, fallbackMime: String?) {
        try {
            val commaIdx = dataUri.indexOf(',')
            val header = if (commaIdx > 0) dataUri.substring(0, commaIdx) else ""
            val base64Part = if (commaIdx > 0) dataUri.substring(commaIdx + 1) else dataUri
            val detectedMime = Regex("data:([^;]+);").find(header)?.groupValues?.getOrNull(1)
                ?: fallbackMime
                ?: guessMimeFromFilename(filename)
            val bytes = Base64.decode(base64Part, Base64.DEFAULT)
            val finalName = ensureFileExtension(filename, detectedMime)
            writeBytesToDownloads(bytes, finalName, detectedMime)
        } catch (e: Exception) {
            runOnUiThread {
                Toast.makeText(this, "ফাইল সেভ করতে সমস্যা হয়েছে: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun writeBytesToDownloads(bytes: ByteArray, filename: String, mimeType: String) {
        try {
            val savedUri: Uri? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, filename)
                    put(MediaStore.Downloads.MIME_TYPE, mimeType)
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val resolver = contentResolver
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                if (uri != null) {
                    resolver.openOutputStream(uri)?.use { it.write(bytes) }
                    values.clear()
                    values.put(MediaStore.Downloads.IS_PENDING, 0)
                    resolver.update(uri, values, null, null)
                }
                uri
            } else {
                val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                if (!dir.exists()) dir.mkdirs()
                val outFile = File(dir, filename)
                FileOutputStream(outFile).use { it.write(bytes) }
                FileProvider.getUriForFile(
                    this,
                    "${applicationContext.packageName}.fileprovider",
                    outFile
                )
            }

            runOnUiThread {
                Toast.makeText(this, "Downloads ফোল্ডারে সেভ হয়েছে: $filename", Toast.LENGTH_SHORT).show()
                if (savedUri != null) {
                    openDownloadedUri(savedUri, mimeType)
                }
            }
        } catch (e: Exception) {
            runOnUiThread {
                Toast.makeText(this, "সেভ করতে ব্যর্থ: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun openDownloadedUri(uri: Uri, mimeType: String) {
        try {
            val resolvedMime = if (mimeType.isBlank() || mimeType == "application/octet-stream") "*/*" else mimeType
            val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, resolvedMime)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            try {
                startActivity(viewIntent)
            } catch (_: ActivityNotFoundException) {
                val chooser = Intent.createChooser(viewIntent, "ফাইল ওপেন করুন").apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                startActivity(chooser)
            }
        } catch (_: Exception) {
            Toast.makeText(this, "ফাইল সেভ হয়েছে (Downloads ফোল্ডার থেকে ওপেন করুন)", Toast.LENGTH_LONG).show()
        }
    }

    private fun guessMimeFromFilename(filename: String): String {
        val ext = filename.substringAfterLast('.', "").lowercase()
        return when (ext) {
            "pdf" -> "application/pdf"
            "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
            "xls" -> "application/vnd.ms-excel"
            "csv" -> "text/csv"
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
        }
    }

    private fun ensureFileExtension(filename: String, mimeType: String): String {
        val clean = filename.trim().ifEmpty { "MSC_Document_${System.currentTimeMillis()}" }
        if (clean.contains('.')) return clean
        val ext = when {
            mimeType.contains("pdf", true) -> "pdf"
            mimeType.contains("png", true) -> "png"
            mimeType.contains("jpeg", true) || mimeType.contains("jpg", true) -> "jpg"
            mimeType.contains("spreadsheetml", true) -> "xlsx"
            else -> MimeTypeMap.getSingleton().getExtensionFromMimeType(mimeType) ?: "bin"
        }
        return "$clean.$ext"
    }

    inner class DownloadBridge {
        @JavascriptInterface
        fun setNextFilename(name: String?) {
            nextSuggestedFilename = name
        }

        @JavascriptInterface
        fun saveBase64File(base64Data: String, filename: String, mimeType: String) {
            saveDataUriToDownloads(base64Data, filename, mimeType)
        }

        @JavascriptInterface
        fun getBase64FromBlobData(base64Data: String, mimeType: String) {
            val defaultName = "MSC_File_${System.currentTimeMillis()}"
            saveDataUriToDownloads(base64Data, nextSuggestedFilename ?: defaultName, mimeType)
            nextSuggestedFilename = null
        }

        @JavascriptInterface
        fun pickContact() {
            launchNativeContactPicker()
        }

        @JavascriptInterface
        fun retryLastUrl() {
            retryLastFailedUrl()
        }

        @JavascriptInterface
        fun openNetworkSettings() {
            openDeviceNetworkSettings()
        }

        @JavascriptInterface
        fun onDownloadError(msg: String?) {
            runOnUiThread {
                Toast.makeText(this@MainActivity, msg ?: "ডাউনলোড ব্যর্থ হয়েছে", Toast.LENGTH_SHORT).show()
            }
        }
    }
}
