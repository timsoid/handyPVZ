package dev.handypvz

import android.graphics.BitmapFactory
import android.util.Base64
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import org.json.JSONObject
import org.json.JSONTokener

/** The state of the WB delivery page as observed by the injected script. */
data class WbPageState(
    val qr: String,
    val code: String,
    val login: Boolean,
    val ready: Boolean,
    val hasReady: Boolean,
    val hasInTransit: Boolean,
    val isEmpty: Boolean,
    val hasUnknown: Boolean
)

/** Classification of the WB delivery page into ready / in-transit / empty. */
data class WbOrderStatus(
    val hasReady: Boolean,
    val hasInTransit: Boolean,
    val isEmpty: Boolean,
    val hasUnknown: Boolean = false
)

/**
 * Classifies the page from the statuses of the product cards (e.g. "Сборка"). The page-wide text is
 * not reliable: WB always renders the personal "Покажите QR-код или назовите код…" block, even when
 * the only order is still being assembled. Falls back to the page text only when the page has no
 * product status elements at all. An unrecognised status is ambiguous: it is neither evidence
 * that a pickup is ready nor that every order is still in transit.
 */
fun classifyPage(statuses: List<String>, text: String): WbOrderStatus {
    val empty = EMPTY_MARKERS.any { text.contains(it, ignoreCase = true) }
    if (statuses.isEmpty()) {
        return WbOrderStatus(
            hasReady = FALLBACK_READY_MARKERS.any { text.contains(it, ignoreCase = true) },
            // A page-wide transit label does not account for cards that have not rendered.
            hasInTransit = false,
            isEmpty = empty
        )
    }
    var ready = false
    var transit = false
    var unknown = false
    for (status in statuses) {
        when {
            READY_STATUS_MARKERS.any { status.contains(it, ignoreCase = true) } -> ready = true
            IN_TRANSIT_MARKERS.any { status.contains(it, ignoreCase = true) } -> transit = true
            else -> unknown = true
        }
    }
    return WbOrderStatus(ready, transit, empty, unknown)
}

/** Statuses of a single product card that mean the order can be picked up. */
private val READY_STATUS_MARKERS = listOf(
    "Готов к получению",
    "Готов к выдаче",
    "В пункте выдачи",
    "Можно забирать",
    "Ожидает в пункте",
    "Ожидает получения",
    "Ждёт в пункте"
)
/** Page-text markers used only when the page has no product statuses. The QR block text
 *  ("Покажите QR", "назовите код", "чтобы получить заказ") is deliberately absent: it is always shown. */
private val FALLBACK_READY_MARKERS = listOf("Готов к получению", "Можно забирать")
private val IN_TRANSIT_MARKERS = listOf(
    "В пути", "Оформлен", "Отправлен", "Едет в пункт выдачи",
    "Сборка", "Собирается", "Доставляется", "Ожидает отправки", "Дата изменилась"
)
private val EMPTY_MARKERS = listOf("Заказов пока нет", "Пока нет заказов", "Нет активных заказов")

/** Extracts the QR image shown on the delivery page; never logs the image or its contents. */
object WbCodeExtractor {
    const val STATE_JS = """
        (function() {
            var imgs = document.querySelectorAll('.delivery-qr__code-wrap img, img[src^="data:image/png;base64,"]');
            var best = null;
            for (var i = 0; i < imgs.length; i++) {
                var img = imgs[i];
                var src = img.src || '';
                if (src.indexOf('data:image/png;base64,') !== 0 || src.length > 262144) continue;
                var rect = img.getBoundingClientRect();
                var visible = rect.width > 1 && rect.height > 1;
                var w = img.naturalWidth || rect.width || 0;
                if (!best) { best = { src: src, w: w, visible: visible }; continue; }
                if (visible !== best.visible) { if (visible) best = { src: src, w: w, visible: visible }; continue; }
                if (w > best.w) best = { src: src, w: w, visible: visible };
            }
            var src = best ? best.src : '';
            var t = (document.body && document.body.innerText) || '';
            var cm = t.match(/назовите\s+код\s*(\d{3})\D*(\d{3})/i);
            var code = cm ? (cm[1] + cm[2]) : '';
            var href = window.location.href || '';
            var login = href.indexOf('login') >= 0 || href.indexOf('signin') >= 0 ||
                !!document.querySelector('input[type=password]');
            var statuses = [];
            var els = document.querySelectorAll('.delivery-block__item [class*="statusText"]');
            for (var j = 0; j < els.length; j++) {
                if (els[j].querySelector('[class*="statusText"]')) continue;
                var st = (els[j].innerText || '').trim();
                if (st && statuses.indexOf(st) < 0) statuses.push(st);
            }
            return JSON.stringify({ qr: src, code: code, login: login, ready: document.readyState === 'complete', text: t, statuses: statuses });
        })();
    """

    /** Injected once per page load: re-runs the phone-side read when the QR modal (or any QR
     *  image) appears or changes, so the code is refreshed without a manual tap. */
    const val OBSERVE_JS = """
        (function() {
            if (window.__hpvzObserver) return;
            window.__hpvzObserver = true;
            var last = '';
            function current() {
                var imgs = document.querySelectorAll('.delivery-qr__code-wrap img, img[src^="data:image/png;base64,"]');
                var best = null;
                for (var i = 0; i < imgs.length; i++) {
                    var img = imgs[i];
                    var src = img.src || '';
                    if (src.indexOf('data:image/png;base64,') !== 0 || src.length > 262144) continue;
                    var rect = img.getBoundingClientRect();
                    var visible = rect.width > 1 && rect.height > 1;
                    var w = img.naturalWidth || rect.width || 0;
                    if (!best) { best = { src: src, w: w, visible: visible }; continue; }
                    if (visible !== best.visible) { if (visible) best = { src: src, w: w, visible: visible }; continue; }
                    if (w > best.w) best = { src: src, w: w, visible: visible };
                }
                return best ? best.src : '';
            }
            function notify() {
                var src = current();
                if (src !== last) {
                    last = src;
                    if (window.WbBridge && window.WbBridge.onQrChanged) window.WbBridge.onQrChanged();
                }
            }
            var timer = null;
            function schedule() {
                if (timer) return;
                timer = setTimeout(function() { timer = null; notify(); }, 300);
            }
            new MutationObserver(schedule).observe(document.body || document.documentElement,
                { childList: true, subtree: true, attributes: true, attributeFilter: ['src'] });
            notify();
        })();
    """

    /**
     * The callback from evaluateJavascript wraps the script's JSON text in another JSON string.
     * A QR that is absent or not a bounded PNG data URL is reported as empty (not as login).
     */
    fun parseState(raw: String): WbPageState? = try {
        val text = JSONTokener(raw).nextValue() as? String ?: return null
        val json = JSONObject(text)
        val qr = json.optString("qr").takeIf { it.startsWith(PNG_PREFIX) && it.length <= MAX_DATA_LENGTH }.orEmpty()
        val code = json.optString("code").takeIf { it.length == 6 && it.all { c -> c.isDigit() } }.orEmpty()
        val statuses = json.optJSONArray("statuses")
            ?.let { array -> (0 until array.length()).map { array.optString(it) } }.orEmpty()
        val status = classifyPage(statuses, json.optString("text"))
        WbPageState(
            qr, code, json.optBoolean("login"), json.optBoolean("ready"),
            status.hasReady, status.hasInTransit, status.isEmpty, status.hasUnknown
        )
    } catch (_: Exception) {
        null
    }

    /** Decode off the UI thread. An absent or invalid image is not evidence of no orders. */
    fun decode(image: String): String? {
        if (!image.startsWith(PNG_PREFIX) || image.length > MAX_DATA_LENGTH) return null
        return try {
            val bytes = Base64.decode(image.substring(PNG_PREFIX.length), Base64.DEFAULT)
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            val width = bounds.outWidth
            val height = bounds.outHeight
            if (bounds.outMimeType != "image/png" || width <= 0 || height <= 0 ||
                width.toLong() * height > MAX_PIXELS
            ) return null

            val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
            try {
                val pixels = IntArray(width * height)
                bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
                val source = RGBLuminanceSource(width, height, pixels)
                val hints = mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE))
                MultiFormatReader().decode(BinaryBitmap(HybridBinarizer(source)), hints)
                    .text.takeIf { it.isNotEmpty() }
            } finally {
                bitmap.recycle()
            }
        } catch (_: Exception) {
            null
        }
    }

    private const val PNG_PREFIX = "data:image/png;base64,"
    private const val MAX_DATA_LENGTH = 262_144
    private const val MAX_PIXELS = 4_000_000L
}
