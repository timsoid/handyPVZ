package dev.handypvz.wear

import android.app.Activity
import android.content.SharedPreferences
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.util.Log
import android.util.TypedValue
import android.view.GestureDetector
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.CapabilityClient
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

class BarcodeActivity : Activity() {

    private lateinit var root: View
    private lateinit var labelText: TextView
    private lateinit var cardImage: ImageView
    private lateinit var codeText: TextView
    private lateinit var statusText: TextView
    private lateinit var messageText: TextView
    private lateinit var contactText: TextView
    private lateinit var backgroundImage: ImageView
    private lateinit var pageIndicatorText: TextView
    private lateinit var brightnessHudText: TextView
    private lateinit var gestureDetector: GestureDetector
    private lateinit var wearPrefs: SharedPreferences
    private var currentSnapshot: WearSnapshot? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var job: Job? = null
    private var lastRequestMs = 0L
    private var lastOzonRequestMs = 0L
    private var selected: Marketplace? = null
    private var lastPreferred: Marketplace? = null
    private var bothAvailable = false
    private var brightness = DEFAULT_BRIGHTNESS

    private enum class Marketplace { OZON, WB }
    private val handler = Handler(Looper.getMainLooper())
    private val reconnectRequest = Runnable { requestRefresh() }
    private val capabilityListener = CapabilityClient.OnCapabilityChangedListener { capability ->
        if (capability.nodes.isNotEmpty()) {
            handler.removeCallbacks(reconnectRequest)
            val wait = (REQUEST_INTERVAL_MS - (System.currentTimeMillis() - lastRequestMs)).coerceAtLeast(0)
            handler.postDelayed(reconnectRequest, wait)
        }
    }
    private val releaseAwake = Runnable {
        Log.d(TAG, "keep-awake window over, screen may lock now")
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }
    private val hideBrightnessHud = Runnable {
        brightnessHudText.animate().alpha(0f).setDuration(HUD_FADE_MS).withEndAction {
            brightnessHudText.visibility = View.INVISIBLE
        }.start()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setContentView(R.layout.activity_barcode)
        root = findViewById(R.id.root)
        labelText = findViewById(R.id.labelText)
        cardImage = findViewById(R.id.cardImage)
        codeText = findViewById(R.id.codeText)
        statusText = findViewById(R.id.statusText)
        messageText = findViewById(R.id.messageText)
        contactText = findViewById(R.id.contactText)
        backgroundImage = findViewById(R.id.backgroundImage)
        pageIndicatorText = findViewById(R.id.pageIndicatorText)
        brightnessHudText = findViewById(R.id.brightnessHudText)

        wearPrefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
        brightness = wearPrefs.getFloat(KEY_BRIGHTNESS, DEFAULT_BRIGHTNESS)
        applyBrightness(showHud = false)

        gestureDetector = GestureDetector(this, GestureListener())
        root.isFocusable = true
        root.isFocusableInTouchMode = true
        root.setOnTouchListener { _, event -> gestureDetector.onTouchEvent(event) }
        root.setOnGenericMotionListener { _, event -> handleRotary(event) }

        // Позиции заданы долями высоты экрана, чтобы не зависеть от конкретного разрешения.
        val height = resources.displayMetrics.heightPixels
        place(labelText, LABEL_TOP, height)
        place(cardImage, CARD_TOP, height)
        place(codeText, CODE_TOP, height)
        place(statusText, STATUS_TOP, height)
        place(messageText, 0.36f, height)
        place(contactText, 0.60f, height)
    }

    /** Держит экран включённым ровно KEEP_AWAKE_MS, потом часы блокируются как обычно. */
    private fun keepAwakeFor60Seconds() {
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        handler.removeCallbacks(releaseAwake)
        handler.postDelayed(releaseAwake, KEEP_AWAKE_MS)
    }

    private fun applyBrightness(showHud: Boolean) {
        window.attributes = window.attributes.apply { screenBrightness = brightness }
        if (showHud) showBrightnessHud()
    }

    private fun showBrightnessHud() {
        brightnessHudText.text = getString(R.string.wear_brightness_hud, (brightness * 100).toInt())
        brightnessHudText.visibility = View.VISIBLE
        brightnessHudText.animate().cancel()
        brightnessHudText.alpha = 1f
        handler.removeCallbacks(hideBrightnessHud)
        handler.postDelayed(hideBrightnessHud, HUD_VISIBLE_MS)
    }

    private fun setBrightness(value: Float) {
        brightness = value.coerceIn(MIN_BRIGHTNESS, MAX_BRIGHTNESS)
        wearPrefs.edit().putFloat(KEY_BRIGHTNESS, brightness).apply()
        applyBrightness(showHud = true)
    }

    /** Цикл: 0.65 -> 0.30 -> 0.95 -> 0.65 -> ... */
    private fun cycleBrightness() {
        val next = when {
            abs(brightness - BRIGHTNESS_MID) < BRIGHTNESS_EPS -> BRIGHTNESS_LOW
            abs(brightness - BRIGHTNESS_LOW) < BRIGHTNESS_EPS -> BRIGHTNESS_HIGH
            else -> BRIGHTNESS_MID
        }
        setBrightness(next)
    }

    private fun handleRotary(event: MotionEvent): Boolean {
        if (event.action != MotionEvent.ACTION_SCROLL ||
            event.source and InputDevice.SOURCE_ROTARY_ENCODER == 0
        ) return false
        val delta = event.getAxisValue(MotionEvent.AXIS_SCROLL)
        setBrightness(brightness - delta * ROTARY_STEP)
        return true
    }

    private inner class GestureListener : GestureDetector.SimpleOnGestureListener() {
        private var swipeHandled = false

        // Return true so the root view consumes ACTION_DOWN and keeps receiving
        // MOVE/UP events; otherwise no gesture (tap or swipe) ever fires.
        override fun onDown(e: MotionEvent): Boolean {
            swipeHandled = false
            return true
        }

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
            if (swipeHandled || !bothAvailable || e1 == null) return false
            val threshold = SWIPE_THRESHOLD_DP * resources.displayMetrics.density
            val dx = e2.x - e1.x
            val dy = e2.y - e1.y
            if (abs(dx) > threshold || abs(dy) > threshold) {
                swipeHandled = true
                toggleSelected()
                return true
            }
            return false
        }

        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            cycleBrightness()
            return true
        }
    }

    private fun place(view: View, topFraction: Float, screenHeight: Int) {
        (view.layoutParams as FrameLayout.LayoutParams).topMargin =
            (screenHeight * topFraction).toInt()
    }

    override fun onResume() {
        super.onResume()
        keepAwakeFor60Seconds()
        root.requestFocus()
        // Re-select the marketplace from the fresh snapshot every time the screen is opened.
        selected = null
        lastPreferred = null
        Wearable.getCapabilityClient(applicationContext).addListener(capabilityListener, PHONE_CAPABILITY)
        requestRefresh()
        job?.cancel()
        job = scope.launch {
            WearCodeStore.snapshotFlow(applicationContext).collect { snapshot -> renderSnapshot(snapshot) }
        }
    }

    private fun renderSnapshot(snapshot: WearSnapshot) {
        currentSnapshot = snapshot
        val ozon = snapshot.ozon?.takeIf { snapshot.ozonState == "ready" }
        val wb = snapshot.wb?.takeIf { snapshot.wbState == "ready" }
        val today = LocalDate.now(MSK).toEpochDay()
        val now = System.currentTimeMillis()

        val ozonFresh = ozon != null && ozon.epochDay == today
        val wbFresh = wb != null && !wb.isStale(now, today)

        // Default marketplace when the screen opens: a fresh code wins; Ozon wins ties.
        val preferred: Marketplace? = when {
            ozon == null && wb == null -> null
            ozon == null -> Marketplace.WB
            wb == null -> Marketplace.OZON
            ozonFresh && !wbFresh -> Marketplace.OZON
            !ozonFresh && wbFresh -> Marketplace.WB
            else -> Marketplace.OZON
        }
        if (preferred != lastPreferred) {
            lastPreferred = preferred
            selected = preferred
        }
        bothAvailable = ozon != null && wb != null

        val updateRequired = (snapshot.requiredWearVersionCode ?: 0) > BuildConfig.VERSION_CODE
        val target = selected ?: preferred
        when {
            target == Marketplace.WB && wb != null -> {
                setLabel(getString(R.string.wear_marketplace_wb), updateRequired)
                backgroundImage.setImageResource(R.drawable.bg_wb)
                showWb(wb)
            }
            target == Marketplace.OZON && ozon != null -> {
                setLabel(getString(R.string.wear_marketplace_ozon), updateRequired)
                backgroundImage.setImageResource(R.drawable.bg_barcode)
                render(ozon)
            }
            else -> {
                setLabel(getString(R.string.wear_app_label), updateRequired)
                backgroundImage.setImageResource(R.drawable.bg_barcode)
                renderEmpty(snapshot)
            }
        }
        updatePageIndicator(target)
    }

    private fun updatePageIndicator(target: Marketplace?) {
        if (!bothAvailable) {
            pageIndicatorText.visibility = View.GONE
            return
        }
        pageIndicatorText.text = if (target == Marketplace.OZON) PAGE_DOTS_FIRST else PAGE_DOTS_SECOND
        pageIndicatorText.visibility = View.VISIBLE
    }

    private fun setLabel(text: String, updateRequired: Boolean) {
        val metrics = resources.displayMetrics
        val params = labelText.layoutParams as FrameLayout.LayoutParams
        if (updateRequired) {
            val label = SpannableStringBuilder(text).append('\n')
            val warningStart = label.length
            label.append(getString(R.string.wear_update_needed))
            label.setSpan(
                ForegroundColorSpan(getColor(R.color.status_warn)),
                warningStart,
                label.length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
            labelText.text = label
            labelText.maxLines = 3
            params.width = (metrics.widthPixels * UPDATE_LABEL_WIDTH).toInt()
            params.height = (metrics.heightPixels * (WB_QR_TOP - UPDATE_LABEL_TOP)).toInt()
            params.topMargin = (metrics.heightPixels * UPDATE_LABEL_TOP).toInt()
            labelText.layoutParams = params
            labelText.setAutoSizeTextTypeUniformWithConfiguration(7, 10, 1, TypedValue.COMPLEX_UNIT_SP)
        } else {
            labelText.text = text
            labelText.setAutoSizeTextTypeWithDefaults(TextView.AUTO_SIZE_TEXT_TYPE_NONE)
            labelText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            labelText.maxLines = 1
            params.width = FrameLayout.LayoutParams.WRAP_CONTENT
            params.height = FrameLayout.LayoutParams.WRAP_CONTENT
            params.topMargin = (metrics.heightPixels * LABEL_TOP).toInt()
            labelText.layoutParams = params
        }
        labelText.setTextColor(getColor(R.color.text_muted))
        labelText.contentDescription = labelText.text
    }

    private fun renderEmpty(snapshot: WearSnapshot) {
        val message = when {
            snapshot.ozonState == "no_order" || snapshot.wbState == "no_order" ||
                snapshot.wbState == "in_transit" -> getString(R.string.wear_no_orders)
            else -> getString(R.string.wear_no_code)
        }
        showMessage(message)
        contactText.text = snapshot.lastPhoneContact?.let {
            val date = java.time.Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault())
                .format(DateTimeFormatter.ofPattern("dd.MM.yy 'в' HH:mm"))
            getString(R.string.wear_phone_last_contact, date)
        } ?: getString(R.string.wear_phone_no_contact)
        contactText.visibility = View.VISIBLE
        if (snapshot.ozonState == "unknown") requestRefresh(true)
    }

    private fun toggleSelected() {
        if (!bothAvailable) return
        selected = when (selected) {
            Marketplace.OZON -> Marketplace.WB
            else -> Marketplace.OZON
        }
        currentSnapshot?.let { renderSnapshot(it) }
    }

    private fun formatWbCode(wb: WearStoredWbCode): String? {
        val pickup = wb.pickupCode ?: return null
        return if (pickup.length == 6 && pickup.all { it.isDigit() }) {
            "${pickup.substring(0, 3)} ${pickup.substring(3)}"
        } else {
            pickup
        }
    }

    private fun wbDate(wb: WearStoredWbCode): String? {
        val dateMs = wb.expiresAt ?: wb.savedAt ?: return null
        return java.time.Instant.ofEpochMilli(dateMs).atZone(MSK)
            .format(DateTimeFormatter.ofPattern("dd.MM"))
    }

    private fun showWb(wb: WearStoredWbCode) {
        val metrics = resources.displayMetrics
        val size = (minOf(metrics.widthPixels, metrics.heightPixels) * WB_QR_SIZE).toInt()
        val corner = WB_CORNER_RADIUS_DP * resources.displayMetrics.density
        val bitmap = QrRenderer.render(wb.qrData, size, corner)
        if (bitmap == null) {
            showMessage(getString(R.string.wear_qr_error))
            return
        }
        place(cardImage, WB_QR_TOP, metrics.heightPixels)
        place(codeText, WB_CODE_TOP, metrics.heightPixels)
        place(statusText, WB_STATUS_TOP, metrics.heightPixels)
        cardImage.setImageBitmap(bitmap)
        cardImage.visibility = View.VISIBLE
        labelText.visibility = View.VISIBLE
        statusText.visibility = View.VISIBLE
        messageText.visibility = View.GONE
        contactText.visibility = View.GONE

        val today = LocalDate.now(MSK).toEpochDay()
        val now = System.currentTimeMillis()
        val stale = wb.isStale(now, today)

        val code = formatWbCode(wb)
        if (code != null) {
            codeText.text = code
            codeText.visibility = View.VISIBLE
        } else {
            codeText.visibility = View.GONE
        }

        val date = wbDate(wb)
        statusText.text = when {
            date == null -> getString(R.string.wear_wb_unknown_expiry)
            stale -> "$date · ${getString(R.string.wear_stale)}"
            else -> date
        }
        val warn = when {
            wb.expiresAt != null -> stale
            wb.savedAt != null -> stale
            else -> true
        }
        statusText.setTextColor(getColor(if (warn) R.color.status_warn else R.color.status_ok))
        if (stale) requestRefresh(true)
    }

    private fun render(stored: WearStoredCode?) {
        val today = LocalDate.now(MSK).toEpochDay()
        when {
            stored == null -> {
                Log.d(TAG, "render: no stored code")
                showMessage(getString(R.string.wear_no_code))
                requestRefresh(true)
            }
            stored.code == NO_CODE -> {
                Log.d(TAG, "render: no-code marker")
                showMessage(getString(R.string.wear_no_orders))
                if (stored.epochDay != today) requestRefresh(true)
            }
            stored.epochDay != today -> {
                Log.d(TAG, "render: stale Ozon code")
                showCode(stored, stale = true)
                requestRefresh(true)
            }
            else -> {
                Log.d(TAG, "render: fresh Ozon code")
                showCode(stored, stale = false)
            }
        }
    }

    private fun showMessage(text: String) {
        labelText.visibility = View.VISIBLE
        cardImage.visibility = View.GONE
        codeText.visibility = View.GONE
        statusText.visibility = View.GONE
        messageText.visibility = View.VISIBLE
        contactText.visibility = View.GONE
        messageText.text = text
    }

    private fun showCode(stored: WearStoredCode, stale: Boolean) {
        val metrics = resources.displayMetrics
        val screenWidth = metrics.widthPixels
        val screenHeight = metrics.heightPixels
        place(cardImage, CARD_TOP, screenHeight)
        place(codeText, CODE_TOP, screenHeight)
        place(statusText, STATUS_TOP, screenHeight)

        val cardWidth = (screenWidth * CARD_WIDTH).toInt()
        val cardHeight = (screenHeight * CARD_HEIGHT).toInt()
        val bitmap = BarcodeRenderer.renderCard(
            text = stored.code,
            width = cardWidth,
            height = cardHeight,
            cornerRadius = screenWidth * CARD_RADIUS,
            barHeight = (cardHeight * BAR_HEIGHT).toInt()
        )
        cardImage.setImageBitmap(bitmap)

        val date = LocalDate.ofEpochDay(stored.epochDay)
            .format(DateTimeFormatter.ofPattern("dd.MM"))
        codeText.text = OzonBarcode.format(stored.code)
        statusText.text = if (stale) "$date · ${getString(R.string.wear_stale)}" else date
        statusText.setTextColor(getColor(if (stale) R.color.status_warn else R.color.status_ok))

        labelText.visibility = View.VISIBLE
        cardImage.visibility = View.VISIBLE
        codeText.visibility = View.VISIBLE
        statusText.visibility = View.VISIBLE
        messageText.visibility = View.GONE
        contactText.visibility = View.GONE
    }

    private fun requestRefresh(refreshOzon: Boolean = false) {
        val now = System.currentTimeMillis()
        val last = if (refreshOzon) lastOzonRequestMs else lastRequestMs
        if (now - last < REQUEST_INTERVAL_MS) return
        if (refreshOzon) lastOzonRequestMs = now else lastRequestMs = now
        Log.d(TAG, "requestRefresh: sending to phone")
        scope.launch {
            val nonce = java.util.UUID.randomUUID().toString()
            WearCodeStore.registerRequest(applicationContext, nonce)
            val payload = JSONObject().put("version", 2).put("nonce", nonce)
                .put("refreshOzon", refreshOzon)
                .put("watchVersionCode", BuildConfig.VERSION_CODE)
                .put("watchVersionName", BuildConfig.VERSION_NAME)
                .toString().toByteArray(Charsets.UTF_8)
            Thread {
                try {
                    val nodes = Tasks.await(Wearable.getNodeClient(applicationContext).connectedNodes)
                    if (nodes.isEmpty()) {
                        Log.d(TAG, "requestRefresh: no phone connected")
                        return@Thread
                    }
                    for (node in nodes) {
                        Wearable.getMessageClient(applicationContext)
                            .sendMessage(node.id, REQUEST_PATH, payload)
                            .addOnSuccessListener { Log.d(TAG, "request sent to ${node.id}") }
                            .addOnFailureListener { Log.d(TAG, "request failed: $it") }
                    }
                } catch (e: Exception) {
                    Log.d(TAG, "requestRefresh failed: $e")
                }
            }.start()
        }
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(releaseAwake)
        handler.removeCallbacks(reconnectRequest)
        Wearable.getCapabilityClient(applicationContext).removeListener(capabilityListener, PHONE_CAPABILITY)
        job?.cancel()
        job = null
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacks(releaseAwake)
        job?.cancel()
        scope.coroutineContext[Job]?.cancel()
    }

    companion object {
        private const val TAG = "BarcodeActivity"
        private const val REQUEST_PATH = "/request_code"
        private const val PHONE_CAPABILITY = "handypvz_phone"
        private const val NO_CODE = "__NO_CODE__"
        private const val REQUEST_INTERVAL_MS = 10_000L
        private const val KEEP_AWAKE_MS = 60_000L
        private val MSK: ZoneId = ZoneId.of("Europe/Moscow")
        // Жесты и яркость.
        private const val PREFS_NAME = "wear_prefs"
        private const val KEY_BRIGHTNESS = "screen_brightness"
        private const val DEFAULT_BRIGHTNESS = 0.65f
        private const val BRIGHTNESS_LOW = 0.30f
        private const val BRIGHTNESS_MID = 0.65f
        private const val BRIGHTNESS_HIGH = 0.95f
        private const val MIN_BRIGHTNESS = 0.20f
        private const val MAX_BRIGHTNESS = 1.0f
        private const val BRIGHTNESS_EPS = 0.05f
        private const val ROTARY_STEP = 0.10f
        private const val HUD_VISIBLE_MS = 1_500L
        private const val HUD_FADE_MS = 300L
        private const val SWIPE_THRESHOLD_DP = 40f
        private const val PAGE_DOTS_FIRST = "\u25CF \u25CB"
        private const val PAGE_DOTS_SECOND = "\u25CB \u25CF"
        // Геометрия в долях экрана (эталон 480x480): карточка 441x136, радиус ~20.
        // Центр карточки (0.5H) совпадает с тёмной полосой между яркими линиями фона (0.341H и 0.658H).
        private const val CARD_WIDTH = 0.92f
        private const val CARD_HEIGHT = 0.283f
        private const val CARD_RADIUS = 0.042f
        private const val BAR_HEIGHT = 0.72f
        private const val LABEL_TOP = 0.14f
        private const val UPDATE_LABEL_TOP = 0.055f
        private const val UPDATE_LABEL_WIDTH = 0.70f
        private const val CARD_TOP = 0.3585f
        private const val CODE_TOP = 0.700f
        private const val STATUS_TOP = 0.800f
        // WB: label on top, QR card centred inside the glowing frame, code and date below.
        private const val WB_QR_TOP = 0.235f
        private const val WB_QR_SIZE = 0.54f
        private const val WB_CODE_TOP = 0.79f
        private const val WB_STATUS_TOP = 0.90f
        private const val WB_CORNER_RADIUS_DP = 6f
    }
}
