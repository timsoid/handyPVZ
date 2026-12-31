package dev.handypvz

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.first
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

private val Context.dataStore by preferencesDataStore("handypvz")

data class StoredCode(val code: String, val epochDay: Long)
data class StoredWbCode(val qrData: String, val expiresAt: Long?, val savedAt: Long?, val pickupCode: String? = null)

/**
 * A WB QR is fresh until its explicit expiry, or — when the site reports no expiry — until the
 * end of the day it was saved (MSK). An unknown state (no expiry, no save time) is treated as
 * fresh so a working code is never discarded on a heuristic.
 */
fun StoredWbCode.isStale(
    now: Long = System.currentTimeMillis(),
    today: Long = LocalDate.now(MSK).toEpochDay()
): Boolean = when {
    expiresAt != null -> expiresAt <= now
    savedAt != null -> Instant.ofEpochMilli(savedAt).atZone(MSK).toLocalDate().toEpochDay() != today
    else -> false
}

data class CodeSnapshot(
    val sourceId: String,
    val revision: Long,
    val ozon: StoredCode?,
    val ozonHasOrder: Boolean,
    val ozonState: String,
    val wb: StoredWbCode?,
    val wbState: String
)

object CodeStore {
    private val KEY_CODE = stringPreferencesKey("code")
    private val KEY_DATE = longPreferencesKey("date")
    private val KEY_HAS_ORDER = booleanPreferencesKey("has_order")
    private val KEY_OZON_STATE = stringPreferencesKey("ozon_state")
    private val KEY_OZON_LOGGED_IN = booleanPreferencesKey("ozon_logged_in")
    private val KEY_OZON_NO_ORDER_MIGRATED = booleanPreferencesKey("ozon_no_order_migrated")
    private val KEY_WB_QR = stringPreferencesKey("wb_qr")
    private val KEY_WB_EXPIRES_AT = longPreferencesKey("wb_expires_at")
    private val KEY_WB_SAVED_AT = longPreferencesKey("wb_saved_at")
    private val KEY_WB_CODE = stringPreferencesKey("wb_code")
    private val KEY_WB_STATE = stringPreferencesKey("wb_state")
    private val KEY_REVISION = longPreferencesKey("revision")
    private val KEY_SOURCE_ID = stringPreferencesKey("source_id")
    private val KEY_REQUIRED_WEAR = longPreferencesKey("required_wear_version")
    private val KEY_LAST_UPDATE_CHECK = longPreferencesKey("last_update_check")

    /** One atomic read; the existing Ozon keys are retained as the migration. */
    suspend fun snapshot(context: Context): CodeSnapshot {
        val prefs = context.dataStore.edit {
            if (it[KEY_SOURCE_ID] == null) it[KEY_SOURCE_ID] = UUID.randomUUID().toString()
            if (it[KEY_OZON_NO_ORDER_MIGRATED] != true) {
                // Older versions inferred "no order" from a missing code, which was ambiguous.
                if (it[KEY_OZON_STATE] == "no_order" ||
                    (it[KEY_OZON_STATE] == null && it[KEY_HAS_ORDER] == false)) {
                    it[KEY_OZON_STATE] = "unknown"
                    it[KEY_REVISION] = (it[KEY_REVISION] ?: 0) + 1
                }
                it[KEY_OZON_NO_ORDER_MIGRATED] = true
            }
            if (it[KEY_REQUIRED_WEAR] != BuildConfig.REQUIRED_WEAR_VERSION_CODE.toLong()) {
                it[KEY_REQUIRED_WEAR] = BuildConfig.REQUIRED_WEAR_VERSION_CODE.toLong()
                it[KEY_REVISION] = (it[KEY_REVISION] ?: 0) + 1
            }
        }
        val code = prefs[KEY_CODE]
        val date = prefs[KEY_DATE]
        val wbQr = prefs[KEY_WB_QR]
        return CodeSnapshot(
            sourceId = requireNotNull(prefs[KEY_SOURCE_ID]),
            revision = prefs[KEY_REVISION] ?: 0,
            ozon = if (code != null && date != null) StoredCode(code, date) else null,
            ozonHasOrder = prefs[KEY_HAS_ORDER] ?: false,
            ozonState = prefs[KEY_OZON_STATE] ?: when {
                prefs[KEY_HAS_ORDER] == true && code != null && date != null -> "ready"
                prefs.contains(KEY_HAS_ORDER) -> "no_order"
                else -> "unknown"
            },
            wb = wbQr?.let { StoredWbCode(it, prefs[KEY_WB_EXPIRES_AT], prefs[KEY_WB_SAVED_AT], prefs[KEY_WB_CODE]) },
            wbState = prefs[KEY_WB_STATE] ?: "unknown"
        )
    }

    suspend fun get(context: Context): StoredCode? {
        val prefs = context.dataStore.data.first()
        val code = prefs[KEY_CODE] ?: return null
        val date = prefs[KEY_DATE] ?: return null
        return StoredCode(code, date)
    }

    suspend fun getHasOrder(context: Context): Boolean {
        return context.dataStore.data.first()[KEY_HAS_ORDER] ?: false
    }

    /** True when a fetch succeeded while logged in — i.e. there is a session we could lose. */
    suspend fun isOzonSessionActive(context: Context): Boolean =
        context.dataStore.data.first()[KEY_OZON_LOGGED_IN] ?: false

    suspend fun markOzonSessionExpired(context: Context) {
        context.dataStore.edit { it[KEY_OZON_LOGGED_IN] = false }
    }

    /** Returns true once per day (MSK) to gate the update check; marks today as checked. */
    suspend fun shouldCheckToday(context: Context): Boolean {
        val today = LocalDate.now(ZoneId.of("Europe/Moscow")).toEpochDay()
        var due = false
        context.dataStore.edit {
            if ((it[KEY_LAST_UPDATE_CHECK] ?: 0) != today) {
                it[KEY_LAST_UPDATE_CHECK] = today
                due = true
            }
        }
        return due
    }

    suspend fun saveCode(context: Context, code: String, epochDay: Long) {
        context.dataStore.edit {
            it[KEY_CODE] = code
            it[KEY_DATE] = epochDay
            it[KEY_HAS_ORDER] = true
            it[KEY_OZON_STATE] = "ready"
            it[KEY_OZON_LOGGED_IN] = true
            it[KEY_REVISION] = (it[KEY_REVISION] ?: 0) + 1
        }
    }

    /** Persist a visible-page observation only when it changes the watch snapshot. */
    suspend fun saveObservedCode(context: Context, code: String, epochDay: Long): Boolean {
        var changed = false
        context.dataStore.edit {
            if (it[KEY_CODE] != code || it[KEY_DATE] != epochDay ||
                it[KEY_OZON_STATE] != "ready" || it[KEY_HAS_ORDER] != true) {
                it[KEY_CODE] = code
                it[KEY_DATE] = epochDay
                it[KEY_HAS_ORDER] = true
                it[KEY_OZON_STATE] = "ready"
                it[KEY_REVISION] = (it[KEY_REVISION] ?: 0) + 1
                changed = true
            }
            it[KEY_OZON_LOGGED_IN] = true
        }
        return changed
    }

    suspend fun clearOrder(context: Context) {
        context.dataStore.edit {
            it[KEY_HAS_ORDER] = false
            it[KEY_OZON_STATE] = "no_order"
            it[KEY_OZON_LOGGED_IN] = false
            it[KEY_REVISION] = (it[KEY_REVISION] ?: 0) + 1
        }
    }

    /** An order-list observation must not overwrite a fresh code from a concurrent fetch. */
    suspend fun markNoOrder(context: Context): Boolean {
        var changed = false
        context.dataStore.edit {
            it[KEY_OZON_LOGGED_IN] = true
            val today = LocalDate.now(MSK).toEpochDay()
            if (preserveFreshOzonCode(it[KEY_HAS_ORDER] == true, it[KEY_CODE], it[KEY_DATE], today)) {
                return@edit
            }
            if (it[KEY_OZON_STATE] != "no_order" || it[KEY_HAS_ORDER] != false) {
                it[KEY_HAS_ORDER] = false
                it[KEY_OZON_STATE] = "no_order"
                it[KEY_REVISION] = (it[KEY_REVISION] ?: 0) + 1
                changed = true
            }
        }
        return changed
    }

    suspend fun saveWb(
        context: Context,
        qrData: String,
        expiresAt: Long? = null,
        pickupCode: String? = null,
        expectedRevision: Long? = null
    ): Boolean {
        require(qrData.isNotEmpty())
        var changed = false
        context.dataStore.edit {
            if (expectedRevision != null && (it[KEY_REVISION] ?: 0) != expectedRevision) return@edit
            it[KEY_WB_QR] = qrData
            if (expiresAt == null) it.remove(KEY_WB_EXPIRES_AT) else it[KEY_WB_EXPIRES_AT] = expiresAt
            it[KEY_WB_SAVED_AT] = System.currentTimeMillis()
            if (pickupCode.isNullOrBlank()) it.remove(KEY_WB_CODE) else it[KEY_WB_CODE] = pickupCode
            it[KEY_WB_STATE] = "ready"
            it[KEY_REVISION] = (it[KEY_REVISION] ?: 0) + 1
            changed = true
        }
        return changed
    }

    /** Ignore an old fetch if another observation has changed the snapshot in the meantime. */
    suspend fun clearWb(context: Context, state: String, expectedRevision: Long? = null): Boolean {
        require(state == "no_order" || state == "in_transit" || state == "login_required")
        var changed = false
        context.dataStore.edit {
            if (expectedRevision != null && (it[KEY_REVISION] ?: 0) != expectedRevision) return@edit
            if (it[KEY_WB_STATE] == state && it[KEY_WB_QR] == null) return@edit
            it.remove(KEY_WB_QR)
            it.remove(KEY_WB_EXPIRES_AT)
            it.remove(KEY_WB_SAVED_AT)
            it.remove(KEY_WB_CODE)
            it[KEY_WB_STATE] = state
            it[KEY_REVISION] = (it[KEY_REVISION] ?: 0) + 1
            changed = true
        }
        return changed
    }
}

private val MSK: ZoneId = ZoneId.of("Europe/Moscow")
