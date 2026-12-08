package co.animeon.afk

import android.Manifest
import android.app.Activity
import android.app.Dialog
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import java.util.Locale

class MainActivity : Activity() {

    private data class Destination(val label: String, val url: String)

    companion object {
        private const val HOME_URL = "https://v4.animeon.co/"
        private const val DEFAULT_URL = "https://v4.animeon.co/clans/afk?tab=hall"
        private const val NOTIFICATION_PERMISSION_REQUEST = 4101
        private const val FILE_CHOOSER_REQUEST = 4102
        private const val STATE_SELECTED_URL = "selected_url"
        private const val STATE_WEB_VIEW = "web_view_state"

        private val COLOR_BACKGROUND = Color.rgb(11, 15, 20)
        private val COLOR_SURFACE = Color.rgb(20, 26, 35)
        private val COLOR_SURFACE_ALT = Color.rgb(27, 34, 46)
        private val COLOR_STROKE = Color.rgb(43, 52, 67)
        private val COLOR_TEXT = Color.rgb(244, 246, 250)
        private val COLOR_MUTED = Color.rgb(157, 168, 185)
        private val COLOR_ACCENT = Color.rgb(139, 109, 255)
        private val COLOR_GREEN = Color.rgb(81, 211, 151)
        private val COLOR_STOP = Color.rgb(190, 65, 83)
    }

    private val destinations = listOf(
        Destination("Сайт", HOME_URL),
        Destination("Клан", DEFAULT_URL),
        Destination("Главный зал", "https://v4.animeon.co/clans/afk/hall/glavnyy-zal"),
        Destination("Дрочильня", "https://v4.animeon.co/clans/afk/hall/drochilnya")
    )

    private val uiHandler = Handler(Looper.getMainLooper())
    private var selectedUrl = DEFAULT_URL
    private var backgroundService: BackgroundSessionService? = null
    private var serviceBound = false
    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    private var authPopupDialog: Dialog? = null
    private var authPopupWebView: WebView? = null
    private var mediaCommandReceiverRegistered = false

    private lateinit var root: FrameLayout
    private lateinit var webView: WebView
    private lateinit var progressBar: ProgressBar
    private lateinit var statusIndicator: View
    private lateinit var statusText: TextView
    private lateinit var timerText: TextView
    private lateinit var backgroundButton: TextView
    private val destinationButtons = mutableListOf<TextView>()

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            backgroundService = (binder as? BackgroundSessionService.LocalBinder)?.getService()
            updateSessionUi()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            backgroundService = null
            updateSessionUi()
        }
    }

    private val sessionUiTicker = object : Runnable {
        override fun run() {
            updateSessionUi()
            uiHandler.postDelayed(this, 1_000L)
        }
    }

    private val mediaCommandReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val playing = intent?.getBooleanExtra(
                BackgroundSessionService.EXTRA_PAGE_MEDIA_PLAYING,
                false
            ) ?: return
            controlWebMedia(playing)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        selectedUrl = savedInstanceState?.getString(STATE_SELECTED_URL) ?: DEFAULT_URL
        configureWindow()
        CookieManager.getInstance().setAcceptCookie(true)
        createScreen(savedInstanceState)
        registerMediaCommandReceiver()
    }

    private fun configureWindow() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = COLOR_BACKGROUND
        window.navigationBarColor = COLOR_BACKGROUND
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isStatusBarContrastEnforced = false
            window.isNavigationBarContrastEnforced = false
        }
    }

    private fun createScreen(savedInstanceState: Bundle?) {
        root = FrameLayout(this).apply {
            setBackgroundColor(COLOR_BACKGROUND)
        }
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val systemBars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            view.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom)
            insets
        }

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(12), dp(18), dp(10))
        }
        root.addView(
            content,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        content.addView(createHeader())
        content.addView(
            createDestinationPicker(),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(46)).apply {
                topMargin = dp(12)
            }
        )

        val webCard = FrameLayout(this).apply {
            background = roundedBackground(COLOR_SURFACE, COLOR_STROKE, 16)
            clipToOutline = true
        }
        webView = createWebView()
        webCard.addView(
            webView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        progressBar = ProgressBar(
            this,
            null,
            android.R.attr.progressBarStyleHorizontal
        ).apply {
            max = 100
            progressTintList = ColorStateList.valueOf(COLOR_ACCENT)
            progressBackgroundTintList = ColorStateList.valueOf(Color.TRANSPARENT)
            visibility = View.GONE
        }
        webCard.addView(
            progressBar,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(3), Gravity.TOP)
        )
        content.addView(
            webCard,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            ).apply {
                topMargin = dp(12)
                bottomMargin = dp(12)
            }
        )
        content.addView(createBackgroundPanel())

        setContentView(root)
        WindowCompat.getInsetsController(window, root).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
        ViewCompat.requestApplyInsets(root)

        val webState = savedInstanceState?.getBundle(STATE_WEB_VIEW)
        val restored = webState != null && webView.restoreState(webState) != null
        if (!restored) webView.loadUrl(selectedUrl)
        renderDestinationButtons()
        updateSessionUi()
    }

    private fun createHeader(): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val mark = TextView(this).apply {
            text = "A"
            textSize = 19f
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = roundedBackground(COLOR_ACCENT, COLOR_ACCENT, 15)
            contentDescription = "AnimeOn AFK"
        }
        row.addView(mark, LinearLayout.LayoutParams(dp(44), dp(44)))

        val titles = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), 0, 0, 0)
        }
        titles.addView(label("AnimeOn AFK", 18f, COLOR_TEXT, bold = true))
        titles.addView(label("Фоновый режим · клан AFK", 12f, COLOR_MUTED).apply {
            setPadding(0, dp(2), 0, 0)
        })
        row.addView(
            titles,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )

        val reload = TextView(this).apply {
            text = "↻"
            textSize = 25f
            setTextColor(COLOR_TEXT)
            gravity = Gravity.CENTER
            background = roundedBackground(COLOR_SURFACE_ALT, COLOR_STROKE, 14)
            contentDescription = "Обновить страницу"
            isClickable = true
            isFocusable = true
            setOnClickListener {
                if (::webView.isInitialized && webView.url != null) webView.reload()
                else if (::webView.isInitialized) webView.loadUrl(selectedUrl)
            }
        }
        row.addView(
            reload,
            LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginStart = dp(10) }
        )
        return row
    }

    private fun createDestinationPicker(): View {
        val chips = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        destinations.forEachIndexed { index, destination ->
            val chip = TextView(this).apply {
                text = destination.label
                textSize = 13f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                gravity = Gravity.CENTER
                minHeight = dp(40)
                setPadding(dp(15), 0, dp(15), 0)
                isClickable = true
                isFocusable = true
                setOnClickListener { openDestination(index) }
            }
            destinationButtons += chip
            chips.addView(
                chip,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40)).apply {
                    marginEnd = dp(8)
                }
            )
        }

        return HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            clipToPadding = false
            addView(
                chips,
                ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT)
            )
        }
    }

    private fun createBackgroundPanel(): View {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = roundedBackground(COLOR_SURFACE, COLOR_STROKE, 16)
        }

        val statusRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        statusIndicator = View(this).apply {
            background = circleBackground(COLOR_MUTED)
        }
        statusRow.addView(statusIndicator, LinearLayout.LayoutParams(dp(8), dp(8)))

        statusText = label("Фон не запущен", 13f, COLOR_TEXT, bold = true)
        statusRow.addView(
            statusText,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(8)
            }
        )
        timerText = label("до 08:00:00", 12f, COLOR_MUTED).apply {
            typeface = Typeface.create("monospace", Typeface.NORMAL)
        }
        statusRow.addView(timerText)
        panel.addView(statusRow)

        backgroundButton = TextView(this).apply {
            textSize = 15f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            gravity = Gravity.CENTER
            minHeight = dp(48)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            isClickable = true
            isFocusable = true
            setOnClickListener { onBackgroundButtonTapped() }
        }
        panel.addView(
            backgroundButton,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)).apply {
                topMargin = dp(10)
            }
        )

        val hint = label(
            "Войдите в AnimeOn, запустите видео и включите фон. В уведомлении появится управление Пауза/Продолжить. Сеанс до 8 ч; расход батареи выше.",
            11f,
            COLOR_MUTED
        ).apply {
            setLineSpacing(dp(1).toFloat(), 1f)
        }
        panel.addView(
            hint,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(8)
            }
        )

        updateSessionUi()
        return panel
    }

    private fun createWebView(): WebView {
        val view = WebView(this)
        view.setBackgroundColor(COLOR_SURFACE)
        configureWebViewSettings(view, supportMultipleWindows = true)
        view.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val uri = request?.url ?: return false
                return handleNavigation(uri)
            }

            @Suppress("DEPRECATION")
            override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
                val uri = url?.let(Uri::parse) ?: return false
                return handleNavigation(uri)
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                progressBar.progress = 0
                progressBar.visibility = View.VISIBLE
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                progressBar.progress = 100
                progressBar.visibility = View.GONE
                // Persist the site's authenticated session after redirects back from Google.
                CookieManager.getInstance().flush()
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                super.onReceivedError(view, request, error)
                if (request?.isForMainFrame == true) {
                    Toast.makeText(
                        this@MainActivity,
                        "Не удалось загрузить страницу. Проверьте интернет и нажмите ↻.",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
        view.webChromeClient = object : WebChromeClient() {
            override fun onCreateWindow(
                view: WebView?,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: Message?
            ): Boolean = openAuthPopup(resultMsg)

            override fun onCloseWindow(window: WebView?) {
                if (window === authPopupWebView) authPopupDialog?.dismiss()
            }

            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                progressBar.progress = newProgress
                progressBar.visibility = if (newProgress in 1..99) View.VISIBLE else View.GONE
            }

            override fun onShowFileChooser(
                webView: WebView?,
                callback: ValueCallback<Array<Uri>>?,
                params: FileChooserParams?
            ): Boolean {
                if (callback == null || params == null) return false
                filePathCallback?.onReceiveValue(null)
                filePathCallback = callback
                return try {
                    startActivityForResult(params.createIntent(), FILE_CHOOSER_REQUEST)
                    true
                } catch (_: Exception) {
                    filePathCallback?.onReceiveValue(null)
                    filePathCallback = null
                    Toast.makeText(this@MainActivity, "Не удалось открыть выбор файла", Toast.LENGTH_SHORT).show()
                    false
                }
            }

            override fun onPermissionRequest(request: android.webkit.PermissionRequest?) {
                // The site may play media, but this app does not grant camera or microphone access.
                request?.deny()
            }

            override fun onGeolocationPermissionsShowPrompt(
                origin: String?,
                callback: android.webkit.GeolocationPermissions.Callback?
            ) {
                if (origin != null) callback?.invoke(origin, false, false)
            }
        }
        return view
    }

    private fun configureWebViewSettings(view: WebView, supportMultipleWindows: Boolean) {
        val cookies = CookieManager.getInstance()
        cookies.setAcceptCookie(true)
        // Some site sign-in flows use a cross-origin iframe or popup to return to AnimeOn.
        cookies.setAcceptThirdPartyCookies(view, true)

        view.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            mediaPlaybackRequiresUserGesture = true
            javaScriptCanOpenWindowsAutomatically = true
            setSupportMultipleWindows(supportMultipleWindows)
            loadsImagesAutomatically = true
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                safeBrowsingEnabled = true
            }
        }
    }

    /** Google sign-in and many website OAuth buttons open a separate browser window. */
    private fun openAuthPopup(resultMsg: Message?): Boolean {
        val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false

        authPopupDialog?.dismiss()
        val popup = WebView(this).apply {
            setBackgroundColor(Color.WHITE)
        }
        configureWebViewSettings(popup, supportMultipleWindows = false)

        val dialog = Dialog(this)
        val dialogContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(14))
            background = roundedBackground(COLOR_BACKGROUND, COLOR_STROKE, 18)
        }
        val popupHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val popupTitle = label("Вход на сайт", 15f, COLOR_TEXT, bold = true)
        popupHeader.addView(
            popupTitle,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        val closeButton = TextView(this).apply {
            text = "×"
            textSize = 26f
            gravity = Gravity.CENTER
            setTextColor(COLOR_TEXT)
            contentDescription = "Закрыть окно входа"
            isClickable = true
            isFocusable = true
            setOnClickListener { dialog.dismiss() }
        }
        popupHeader.addView(closeButton, LinearLayout.LayoutParams(dp(42), dp(42)))
        dialogContent.addView(popupHeader)
        dialogContent.addView(
            popup,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            ).apply { topMargin = dp(8) }
        )
        dialog.setContentView(dialogContent)
        dialog.setOnDismissListener {
            CookieManager.getInstance().flush()
            if (authPopupDialog === dialog) authPopupDialog = null
            if (authPopupWebView === popup) authPopupWebView = null
            popup.stopLoading()
            popup.removeAllViews()
            popup.destroy()
        }

        popup.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean = request?.url?.let(::handleNavigation) ?: false

            @Suppress("DEPRECATION")
            override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean =
                url?.let(Uri::parse)?.let(::handleNavigation) ?: false

            override fun onPageFinished(view: WebView?, url: String?) {
                CookieManager.getInstance().flush()
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                super.onReceivedError(view, request, error)
                if (request?.isForMainFrame == true) {
                    Toast.makeText(
                        this@MainActivity,
                        "Окно Google-входа не загрузилось. Проверьте интернет и попробуйте ещё раз.",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
        popup.webChromeClient = object : WebChromeClient() {
            override fun onCloseWindow(window: WebView?) {
                if (window === popup) dialog.dismiss()
            }

            override fun onPermissionRequest(request: android.webkit.PermissionRequest?) {
                request?.deny()
            }
        }

        authPopupDialog = dialog
        authPopupWebView = popup
        transport.webView = popup
        val screenMetrics = resources.displayMetrics

        dialog.show()
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(COLOR_BACKGROUND))
            setLayout(
                (screenMetrics.widthPixels * 0.96f).toInt(),
                (screenMetrics.heightPixels * 0.90f).toInt()
            )
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        resultMsg.sendToTarget()
        return true
    }

    private fun handleNavigation(uri: Uri): Boolean {
        when (uri.scheme?.lowercase(Locale.ROOT)) {
            "http", "https", "about", "data", "javascript", "blob" -> return false
            "mailto", "tel", "sms", "intent" -> {
                return try {
                    startActivity(Intent(Intent.ACTION_VIEW, uri))
                    true
                } catch (_: Exception) {
                    Toast.makeText(this, "Для этой ссылки нет подходящего приложения", Toast.LENGTH_SHORT).show()
                    true
                }
            }
            else -> return true
        }
    }

    private fun registerMediaCommandReceiver() {
        if (mediaCommandReceiverRegistered) return
        val filter = IntentFilter(BackgroundSessionService.ACTION_PAGE_MEDIA_CONTROL)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(mediaCommandReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(mediaCommandReceiver, filter)
        }
        mediaCommandReceiverRegistered = true
    }

    private fun controlWebMedia(playing: Boolean) {
        if (!::webView.isInitialized) return
        val script = if (playing) {
            """(function(){var a=Array.prototype.slice.call(document.querySelectorAll('video,audio'));var m=a.find(function(x){return !x.ended&&x.currentTime>0;})||a[0];if(m&&m.paused){var p=m.play();if(p&&p.catch)p.catch(function(){});}})();"""
        } else {
            """(function(){document.querySelectorAll('video,audio').forEach(function(m){if(!m.paused)m.pause();});})();"""
        }
        webView.post {
            if (::webView.isInitialized) webView.evaluateJavascript(script, null)
        }
    }

    private fun openDestination(index: Int) {
        val destination = destinations.getOrNull(index) ?: return
        selectedUrl = destination.url
        renderDestinationButtons()
        webView.loadUrl(destination.url)
    }

    private fun renderDestinationButtons() {
        destinationButtons.forEachIndexed { index, button ->
            val selected = destinations.getOrNull(index)?.url == selectedUrl
            button.background = if (selected) {
                roundedBackground(COLOR_ACCENT, COLOR_ACCENT, 14)
            } else {
                roundedBackground(COLOR_SURFACE_ALT, COLOR_STROKE, 14)
            }
            button.setTextColor(if (selected) Color.WHITE else COLOR_MUTED)
            button.contentDescription = destinations.getOrNull(index)?.let {
                if (selected) "${it.label}, выбран" else it.label
            }
        }
    }

    private fun onBackgroundButtonTapped() {
        val service = backgroundService
        if (service?.isSessionActive() == true) {
            service.stopByUser()
            updateSessionUi()
            return
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(
                arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                NOTIFICATION_PERMISSION_REQUEST
            )
            return
        }

        startBackgroundSession()
    }

    private fun startBackgroundSession() {
        val room = destinations.firstOrNull { it.url == selectedUrl }?.label ?: "Зал клана AFK"
        val intent = Intent(this, BackgroundSessionService::class.java).apply {
            action = BackgroundSessionService.ACTION_START
            putExtra(BackgroundSessionService.EXTRA_ROOM_LABEL, room)
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(intent)
            } else {
                startService(intent)
            }
            Toast.makeText(this, "Фоновый сеанс запущен на срок до 8 часов", Toast.LENGTH_SHORT).show()
        } catch (_: Exception) {
            Toast.makeText(
                this,
                "Не удалось запустить фон. Проверьте разрешение уведомлений и повторите.",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    @Suppress("DEPRECATION")
    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == NOTIFICATION_PERMISSION_REQUEST) {
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
                startBackgroundSession()
            } else {
                Toast.makeText(
                    this,
                    "Разрешите уведомления, чтобы видеть и останавливать фоновый сеанс.",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun updateSessionUi() {
        if (!::backgroundButton.isInitialized) return
        val service = backgroundService
        val active = service?.isSessionActive() == true
        if (active) {
            statusText.text = "Фоновый режим активен"
            statusIndicator.background = circleBackground(COLOR_GREEN)
            timerText.text = formatDuration(service?.remainingMillis() ?: 0L)
            backgroundButton.text = "Остановить фоновый режим"
            backgroundButton.contentDescription = "Остановить фоновый режим"
            backgroundButton.background = rippleBackground(COLOR_STOP, Color.rgb(226, 104, 120), 14)
        } else {
            statusText.text = "Фон не запущен"
            statusIndicator.background = circleBackground(COLOR_MUTED)
            timerText.text = "до 08:00:00"
            backgroundButton.text = "Включить фон на 8 часов"
            backgroundButton.contentDescription = "Включить фоновый режим на восемь часов"
            backgroundButton.background = rippleBackground(COLOR_ACCENT, Color.rgb(170, 147, 255), 14)
        }
    }

    private fun formatDuration(milliseconds: Long): String {
        val totalSeconds = (milliseconds.coerceAtLeast(0L) / 1_000L)
        val hours = totalSeconds / 3_600L
        val minutes = (totalSeconds % 3_600L) / 60L
        val seconds = totalSeconds % 60L
        return String.format(Locale.US, "%02d:%02d:%02d", hours, minutes, seconds)
    }

    private fun label(text: String, sizeSp: Float, color: Int, bold: Boolean = false): TextView =
        TextView(this).apply {
            this.text = text
            textSize = sizeSp
            setTextColor(color)
            if (bold) typeface = Typeface.create("sans-serif", Typeface.BOLD)
            includeFontPadding = true
        }

    private fun roundedBackground(fill: Int, stroke: Int, radiusDp: Int): GradientDrawable =
        GradientDrawable().apply {
            setColor(fill)
            cornerRadius = dp(radiusDp).toFloat()
            setStroke(dp(1), stroke)
        }

    private fun circleBackground(color: Int): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(color)
        }

    private fun rippleBackground(fill: Int, ripple: Int, radiusDp: Int): RippleDrawable {
        val content = GradientDrawable().apply {
            setColor(fill)
            cornerRadius = dp(radiusDp).toFloat()
        }
        return RippleDrawable(ColorStateList.valueOf(ripple), content, null)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()

    override fun onStart() {
        super.onStart()
        serviceBound = bindService(
            Intent(this, BackgroundSessionService::class.java),
            serviceConnection,
            Context.BIND_AUTO_CREATE
        )
    }

    override fun onResume() {
        super.onResume()
        if (::webView.isInitialized) webView.onResume()
        uiHandler.removeCallbacks(sessionUiTicker)
        uiHandler.post(sessionUiTicker)
    }

    override fun onPause() {
        uiHandler.removeCallbacks(sessionUiTicker)
        // Intentionally do not call WebView.onPause() or pauseTimers(): the user starts this
        // session specifically so site playback can continue when Android turns the screen off.
        super.onPause()
    }

    override fun onStop() {
        if (serviceBound) {
            unbindService(serviceConnection)
            serviceBound = false
        }
        backgroundService = null
        CookieManager.getInstance().flush()
        super.onStop()
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode == FILE_CHOOSER_REQUEST) {
            val results = if (resultCode == RESULT_OK) {
                WebChromeClient.FileChooserParams.parseResult(resultCode, data)
            } else {
                null
            }
            filePathCallback?.onReceiveValue(results)
            filePathCallback = null
            return
        }
        super.onActivityResult(requestCode, resultCode, data)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(STATE_SELECTED_URL, selectedUrl)
        if (::webView.isInitialized) {
            val webViewState = Bundle()
            webView.saveState(webViewState)
            outState.putBundle(STATE_WEB_VIEW, webViewState)
        }
        super.onSaveInstanceState(outState)
    }

    @Deprecated("Deprecated in Android 13 in favor of OnBackInvokedDispatcher")
    override fun onBackPressed() {
        if (::webView.isInitialized && webView.canGoBack()) {
            webView.goBack()
            return
        }
        if (backgroundService?.isSessionActive() == true) {
            moveTaskToBack(true)
            return
        }
        super.onBackPressed()
    }

    override fun onDestroy() {
        uiHandler.removeCallbacks(sessionUiTicker)
        if (mediaCommandReceiverRegistered) {
            unregisterReceiver(mediaCommandReceiver)
            mediaCommandReceiverRegistered = false
        }
        authPopupDialog?.dismiss()
        authPopupDialog = null
        authPopupWebView = null
        filePathCallback?.onReceiveValue(null)
        filePathCallback = null
        if (::webView.isInitialized) {
            webView.stopLoading()
            webView.removeAllViews()
            webView.destroy()
        }
        super.onDestroy()
    }
}
