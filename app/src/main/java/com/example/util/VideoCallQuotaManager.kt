package com.example.util

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.provider.Settings
import android.util.Log
import com.example.data.remote.FirebaseAuthService
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.SetOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

data class VideoQuotaStatus(
    val usedSecondsToday: Long,
    val isExhausted: Boolean,
    val dateKey: String
)

/**
 * Gestionnaire du plafond quotidien invisible d'appel vidéo (10 minutes / jour par défaut).
 * - Ne s'applique qu'aux appels vidéo (les appels vocaux restent libres).
 * - Fusionne automatiquement le compteur de l'appareil et celui du compte utilisateur
 *   (empêche de contourner la limite en passant d'invité à un nouveau compte).
 * - Réinitialisation automatique chaque jour à 00h00 (heure locale), avec protection contre le recul d'horloge.
 */
object VideoCallQuotaManager {

    private const val TAG = "VideoCallQuotaManager"
    const val DAILY_VIDEO_CALL_LIMIT_SECONDS: Long = 10L * 60L // 10 minutes = 600 secondes

    private const val PREFS_NAME = "sam_ai_video_call_quota"
    private const val KEY_DEVICE_DATE = "device_quota_date"
    private const val KEY_DEVICE_SECONDS = "device_quota_seconds"
    private const val KEY_HIGHEST_SEEN_DATE = "highest_seen_date"
    private const val KEY_DEVICE_FINGERPRINT = "device_fingerprint_sha256"

    private val lock = Any()
    private val bgScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    internal fun formatDateKey(
        nowMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): String {
        val sdf = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        sdf.timeZone = timeZone
        return sdf.format(Date(nowMs))
    }

    private fun sha256Hex(raw: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    @SuppressLint("HardwareIds")
    private fun ensureDeviceFingerprint(context: Context, prefs: SharedPreferences) {
        if (!prefs.getString(KEY_DEVICE_FINGERPRINT, null).isNullOrBlank()) return
        val androidId = try {
            Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID).orEmpty()
        } catch (_: Throwable) {
            ""
        }
        val fp = if (androidId.isNotBlank()) sha256Hex("sam_video_quota:$androidId") else "local_device"
        prefs.edit().putString(KEY_DEVICE_FINGERPRINT, fp).apply()
    }

    private fun accountStoragePrefix(accountKey: String?): String? {
        val trimmed = accountKey?.trim().orEmpty()
        if (trimmed.isBlank() || trimmed.equals("guest", ignoreCase = true)) {
            return null
        }
        return "acct_${sha256Hex(trimmed).take(24)}"
    }

    private fun resolveEffectiveDateKeyLocked(
        prefs: SharedPreferences,
        nowMs: Long,
        timeZone: TimeZone
    ): String {
        val todayKey = formatDateKey(nowMs, timeZone)
        val highestSeen = prefs.getString(KEY_HIGHEST_SEEN_DATE, null)
        return if (!highestSeen.isNullOrBlank() && todayKey < highestSeen) {
            // Horloge reculée manuellement : garder la date la plus récente connue pour éviter le contournement
            highestSeen
        } else {
            if (highestSeen.isNullOrBlank() || todayKey > highestSeen) {
                prefs.edit().putString(KEY_HIGHEST_SEEN_DATE, todayKey).apply()
            }
            todayKey
        }
    }

    private fun readSecondsForScopeLocked(
        prefs: SharedPreferences,
        datePrefKey: String,
        secondsPrefKey: String,
        effectiveDate: String
    ): Long {
        val storedDate = prefs.getString(datePrefKey, null)
        return if (storedDate == effectiveDate) {
            prefs.getLong(secondsPrefKey, 0L).coerceAtLeast(0L)
        } else {
            0L
        }
    }

    private fun writeSecondsMergedLocked(
        prefs: SharedPreferences,
        accountPrefix: String?,
        effectiveDate: String,
        seconds: Long
    ) {
        val clamped = seconds.coerceIn(0L, DAILY_VIDEO_CALL_LIMIT_SECONDS)
        val editor = prefs.edit()
            .putString(KEY_DEVICE_DATE, effectiveDate)
            .putLong(KEY_DEVICE_SECONDS, clamped)
        if (accountPrefix != null) {
            editor
                .putString("${accountPrefix}_date", effectiveDate)
                .putLong("${accountPrefix}_sec", clamped)
        }
        editor.apply()
    }

    fun getStatus(
        context: Context,
        accountKey: String? = "guest",
        nowMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): VideoQuotaStatus {
        val appCtx = context.applicationContext ?: context
        synchronized(lock) {
            val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            ensureDeviceFingerprint(appCtx, prefs)
            val effectiveDate = resolveEffectiveDateKeyLocked(prefs, nowMs, timeZone)
            val acctPrefix = accountStoragePrefix(accountKey)

            val deviceSec = readSecondsForScopeLocked(prefs, KEY_DEVICE_DATE, KEY_DEVICE_SECONDS, effectiveDate)
            val acctSec = if (acctPrefix != null) {
                readSecondsForScopeLocked(prefs, "${acctPrefix}_date", "${acctPrefix}_sec", effectiveDate)
            } else {
                0L
            }
            val merged = maxOf(deviceSec, acctSec).coerceIn(0L, DAILY_VIDEO_CALL_LIMIT_SECONDS)
            if (merged > deviceSec || (acctPrefix != null && merged > acctSec)) {
                writeSecondsMergedLocked(prefs, acctPrefix, effectiveDate, merged)
            }
            return VideoQuotaStatus(
                usedSecondsToday = merged,
                isExhausted = merged >= DAILY_VIDEO_CALL_LIMIT_SECONDS,
                dateKey = effectiveDate
            )
        }
    }

    fun isVideoQuotaExhausted(
        context: Context,
        accountKey: String? = "guest",
        nowMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): Boolean {
        return getStatus(context, accountKey, nowMs, timeZone).isExhausted
    }

    fun consumeVideoCallSeconds(
        context: Context,
        accountKey: String? = "guest",
        secondsToAdd: Long = 1L,
        nowMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): VideoQuotaStatus {
        val appCtx = context.applicationContext ?: context
        synchronized(lock) {
            val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            ensureDeviceFingerprint(appCtx, prefs)
            val effectiveDate = resolveEffectiveDateKeyLocked(prefs, nowMs, timeZone)
            val acctPrefix = accountStoragePrefix(accountKey)

            val deviceSec = readSecondsForScopeLocked(prefs, KEY_DEVICE_DATE, KEY_DEVICE_SECONDS, effectiveDate)
            val acctSec = if (acctPrefix != null) {
                readSecondsForScopeLocked(prefs, "${acctPrefix}_date", "${acctPrefix}_sec", effectiveDate)
            } else {
                0L
            }
            val currentMax = maxOf(deviceSec, acctSec)
            val nextSeconds = (currentMax + secondsToAdd.coerceAtLeast(0L))
                .coerceIn(0L, DAILY_VIDEO_CALL_LIMIT_SECONDS)
            writeSecondsMergedLocked(prefs, acctPrefix, effectiveDate, nextSeconds)

            return VideoQuotaStatus(
                usedSecondsToday = nextSeconds,
                isExhausted = nextSeconds >= DAILY_VIDEO_CALL_LIMIT_SECONDS,
                dateKey = effectiveDate
            )
        }
    }

    fun setMergedSecondsForToday(
        context: Context,
        accountKey: String? = "guest",
        seconds: Long,
        nowMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): VideoQuotaStatus {
        val appCtx = context.applicationContext ?: context
        synchronized(lock) {
            val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            ensureDeviceFingerprint(appCtx, prefs)
            val effectiveDate = resolveEffectiveDateKeyLocked(prefs, nowMs, timeZone)
            val acctPrefix = accountStoragePrefix(accountKey)
            val deviceSec = readSecondsForScopeLocked(prefs, KEY_DEVICE_DATE, KEY_DEVICE_SECONDS, effectiveDate)
            val acctSec = if (acctPrefix != null) {
                readSecondsForScopeLocked(prefs, "${acctPrefix}_date", "${acctPrefix}_sec", effectiveDate)
            } else {
                0L
            }
            val merged = maxOf(deviceSec, acctSec, seconds.coerceAtLeast(0L))
                .coerceIn(0L, DAILY_VIDEO_CALL_LIMIT_SECONDS)
            writeSecondsMergedLocked(prefs, acctPrefix, effectiveDate, merged)
            return VideoQuotaStatus(
                usedSecondsToday = merged,
                isExhausted = merged >= DAILY_VIDEO_CALL_LIMIT_SECONDS,
                dateKey = effectiveDate
            )
        }
    }

    suspend fun syncAndMergeWithCloud(
        context: Context,
        accountKey: String? = "guest",
        firebaseUid: String? = null,
        nowMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): VideoQuotaStatus = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext ?: context
        val localStatus = getStatus(appCtx, accountKey, nowMs, timeZone)
        val uid = firebaseUid?.trim().orEmpty()
        if (uid.isBlank()) {
            return@withContext localStatus
        }

        try {
            FirebaseAuthService.ensureInitialized(appCtx)
            val db = FirebaseFirestore.getInstance()
            val docRef = db.collection("users").document(uid)
            val snapshot = withTimeoutOrNull(1_600L) {
                docRef.get().await()
            } ?: return@withContext localStatus

            var cloudDate: String? = null
            var cloudSecondsToday = 0L
            if (snapshot.exists()) {
                cloudDate = snapshot.getString("videoQuotaDate")
                val rawSec = (snapshot.get("videoQuotaSeconds") as? Number)?.toLong()?.coerceAtLeast(0L) ?: 0L
                if (cloudDate == localStatus.dateKey) {
                    cloudSecondsToday = rawSec
                }
            }

            val mergedStatus = setMergedSecondsForToday(
                context = appCtx,
                accountKey = accountKey,
                seconds = cloudSecondsToday,
                nowMs = nowMs,
                timeZone = timeZone
            )

            val shouldPushToCloud = mergedStatus.usedSecondsToday > cloudSecondsToday ||
                (mergedStatus.usedSecondsToday > 0L && cloudDate != mergedStatus.dateKey)
            if (shouldPushToCloud) {
                val payload = hashMapOf<String, Any>(
                    "videoQuotaDate" to mergedStatus.dateKey,
                    "videoQuotaSeconds" to mergedStatus.usedSecondsToday,
                    "videoQuotaUpdatedAt" to FieldValue.serverTimestamp()
                )
                withTimeoutOrNull(1_600L) {
                    docRef.set(payload, SetOptions.merge()).await()
                }
            }
            mergedStatus
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Log.w(TAG, "Synchro cloud quota vidéo ignorée : ${t.message}")
            localStatus
        }
    }

    fun pushToCloudAsync(
        context: Context,
        accountKey: String? = "guest",
        firebaseUid: String? = null
    ) {
        val uid = firebaseUid?.trim().orEmpty()
        if (uid.isBlank()) return
        val appCtx = context.applicationContext ?: context
        val status = getStatus(appCtx, accountKey)
        bgScope.launch {
            try {
                FirebaseAuthService.ensureInitialized(appCtx)
                val db = FirebaseFirestore.getInstance()
                val payload = hashMapOf<String, Any>(
                    "videoQuotaDate" to status.dateKey,
                    "videoQuotaSeconds" to status.usedSecondsToday,
                    "videoQuotaUpdatedAt" to FieldValue.serverTimestamp()
                )
                withTimeoutOrNull(2_000L) {
                    db.collection("users").document(uid)
                        .set(payload, SetOptions.merge())
                        .await()
                }
            } catch (_: Throwable) {
                // La sauvegarde locale reste intacte même hors ligne
            }
        }
    }

    internal fun clearForTests(context: Context) {
        val appCtx = context.applicationContext ?: context
        synchronized(lock) {
            appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()
        }
    }
}
