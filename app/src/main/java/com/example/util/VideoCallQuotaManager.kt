package com.example.util

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

data class VideoQuotaStatus(
    val usedSecondsToday: Long,
    val simliUsedSecondsToday: Long = 0L,
    val isExhausted: Boolean,
    val isSimliExhausted: Boolean = false,
    val remainingTotalSeconds: Long = (VideoCallQuotaManager.DAILY_VIDEO_CALL_LIMIT_SECONDS - usedSecondsToday).coerceAtLeast(0L),
    val remainingSimliSeconds: Long = (VideoCallQuotaManager.DAILY_SIMLI_AVATAR_LIMIT_SECONDS - simliUsedSecondsToday).coerceAtLeast(0L),
    val dateKey: String
)

/**
 * Gestionnaire du plafond quotidien d'appel vidéo (30 minutes au total / jour :
 * 5 minutes pour l'avatar Simli Sara + 25 minutes pour l'avatar de secours Sam AI).
 * - Ne s'applique qu'aux appels vidéo (les appels vocaux restent libres).
 * - Fusionne automatiquement le compteur de l'appareil et celui du compte utilisateur
 *   (empêche de contourner la limite en passant d'invité à un nouveau compte).
 * - Réinitialisation automatique chaque jour à 00h00 (heure locale), avec protection contre le recul d'horloge.
 */
object VideoCallQuotaManager {

    private const val TAG = "VideoCallQuotaManager"
    const val DAILY_SIMLI_AVATAR_LIMIT_SECONDS: Long = 5L * 60L // 5 minutes = 300 secondes
    const val DAILY_FALLBACK_AVATAR_BUDGET_SECONDS: Long = 25L * 60L // 25 minutes = 1500 secondes
    const val DAILY_VIDEO_CALL_LIMIT_SECONDS: Long = 30L * 60L // 30 minutes au total = 1800 secondes
    const val TRANSITION_ALARM_DURATION_MS: Int = 100 // Alarme exacte de 0,10 s

    private const val PREFS_NAME = "sam_ai_video_call_quota"
    private const val KEY_DEVICE_DATE = "device_quota_date"
    private const val KEY_DEVICE_SECONDS = "device_quota_seconds"
    private const val KEY_DEVICE_SIMLI_SECONDS = "device_simli_quota_seconds"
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
        totalSeconds: Long,
        simliSeconds: Long
    ) {
        val clampedTotal = totalSeconds.coerceIn(0L, DAILY_VIDEO_CALL_LIMIT_SECONDS)
        val clampedSimli = simliSeconds.coerceIn(0L, minOf(DAILY_SIMLI_AVATAR_LIMIT_SECONDS, clampedTotal))
        val editor = prefs.edit()
            .putString(KEY_DEVICE_DATE, effectiveDate)
            .putLong(KEY_DEVICE_SECONDS, clampedTotal)
            .putLong(KEY_DEVICE_SIMLI_SECONDS, clampedSimli)
        if (accountPrefix != null) {
            editor
                .putString("${accountPrefix}_date", effectiveDate)
                .putLong("${accountPrefix}_sec", clampedTotal)
                .putLong("${accountPrefix}_simli_sec", clampedSimli)
        }
        editor.apply()
    }

    private fun buildStatus(
        totalSeconds: Long,
        simliSeconds: Long,
        effectiveDate: String
    ): VideoQuotaStatus {
        val clampedTotal = totalSeconds.coerceIn(0L, DAILY_VIDEO_CALL_LIMIT_SECONDS)
        val clampedSimli = simliSeconds.coerceIn(0L, minOf(DAILY_SIMLI_AVATAR_LIMIT_SECONDS, clampedTotal))
        val totalExhausted = clampedTotal >= DAILY_VIDEO_CALL_LIMIT_SECONDS
        val simliExhausted = totalExhausted || clampedSimli >= DAILY_SIMLI_AVATAR_LIMIT_SECONDS
        return VideoQuotaStatus(
            usedSecondsToday = clampedTotal,
            simliUsedSecondsToday = clampedSimli,
            isExhausted = totalExhausted,
            isSimliExhausted = simliExhausted,
            remainingTotalSeconds = (DAILY_VIDEO_CALL_LIMIT_SECONDS - clampedTotal).coerceAtLeast(0L),
            remainingSimliSeconds = (DAILY_SIMLI_AVATAR_LIMIT_SECONDS - clampedSimli).coerceAtLeast(0L),
            dateKey = effectiveDate
        )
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
            val deviceSimliSec = readSecondsForScopeLocked(prefs, KEY_DEVICE_DATE, KEY_DEVICE_SIMLI_SECONDS, effectiveDate)
            val acctSec = if (acctPrefix != null) {
                readSecondsForScopeLocked(prefs, "${acctPrefix}_date", "${acctPrefix}_sec", effectiveDate)
            } else {
                0L
            }
            val acctSimliSec = if (acctPrefix != null) {
                readSecondsForScopeLocked(prefs, "${acctPrefix}_date", "${acctPrefix}_simli_sec", effectiveDate)
            } else {
                0L
            }
            val mergedTotal = maxOf(deviceSec, acctSec).coerceIn(0L, DAILY_VIDEO_CALL_LIMIT_SECONDS)
            val mergedSimli = maxOf(deviceSimliSec, acctSimliSec).coerceIn(0L, DAILY_SIMLI_AVATAR_LIMIT_SECONDS)
            if (mergedTotal > deviceSec ||
                mergedSimli > deviceSimliSec ||
                (acctPrefix != null && (mergedTotal > acctSec || mergedSimli > acctSimliSec))
            ) {
                writeSecondsMergedLocked(prefs, acctPrefix, effectiveDate, mergedTotal, mergedSimli)
            }
            return buildStatus(mergedTotal, mergedSimli, effectiveDate)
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

    fun isSimliQuotaExhausted(
        context: Context,
        accountKey: String? = "guest",
        nowMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): Boolean {
        return getStatus(context, accountKey, nowMs, timeZone).isSimliExhausted
    }

    fun consumeVideoCallSeconds(
        context: Context,
        accountKey: String? = "guest",
        secondsToAdd: Long = 1L,
        consumeSimli: Boolean = false,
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
            val deviceSimliSec = readSecondsForScopeLocked(prefs, KEY_DEVICE_DATE, KEY_DEVICE_SIMLI_SECONDS, effectiveDate)
            val acctSec = if (acctPrefix != null) {
                readSecondsForScopeLocked(prefs, "${acctPrefix}_date", "${acctPrefix}_sec", effectiveDate)
            } else {
                0L
            }
            val acctSimliSec = if (acctPrefix != null) {
                readSecondsForScopeLocked(prefs, "${acctPrefix}_date", "${acctPrefix}_simli_sec", effectiveDate)
            } else {
                0L
            }

            val delta = secondsToAdd.coerceAtLeast(0L)
            val currentMaxTotal = maxOf(deviceSec, acctSec)
            val currentMaxSimli = maxOf(deviceSimliSec, acctSimliSec)
            val nextTotal = (currentMaxTotal + delta).coerceIn(0L, DAILY_VIDEO_CALL_LIMIT_SECONDS)
            val nextSimli = if (consumeSimli) {
                (currentMaxSimli + delta).coerceIn(0L, minOf(DAILY_SIMLI_AVATAR_LIMIT_SECONDS, nextTotal))
            } else {
                currentMaxSimli.coerceIn(0L, minOf(DAILY_SIMLI_AVATAR_LIMIT_SECONDS, nextTotal))
            }

            writeSecondsMergedLocked(prefs, acctPrefix, effectiveDate, nextTotal, nextSimli)
            return buildStatus(nextTotal, nextSimli, effectiveDate)
        }
    }

    fun setMergedSecondsForToday(
        context: Context,
        accountKey: String? = "guest",
        seconds: Long,
        simliSeconds: Long = 0L,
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
            val deviceSimliSec = readSecondsForScopeLocked(prefs, KEY_DEVICE_DATE, KEY_DEVICE_SIMLI_SECONDS, effectiveDate)
            val acctSec = if (acctPrefix != null) {
                readSecondsForScopeLocked(prefs, "${acctPrefix}_date", "${acctPrefix}_sec", effectiveDate)
            } else {
                0L
            }
            val acctSimliSec = if (acctPrefix != null) {
                readSecondsForScopeLocked(prefs, "${acctPrefix}_date", "${acctPrefix}_simli_sec", effectiveDate)
            } else {
                0L
            }
            val mergedTotal = maxOf(deviceSec, acctSec, seconds.coerceAtLeast(0L))
                .coerceIn(0L, DAILY_VIDEO_CALL_LIMIT_SECONDS)
            val mergedSimli = maxOf(deviceSimliSec, acctSimliSec, simliSeconds.coerceAtLeast(0L))
                .coerceIn(0L, minOf(DAILY_SIMLI_AVATAR_LIMIT_SECONDS, mergedTotal))
            writeSecondsMergedLocked(prefs, acctPrefix, effectiveDate, mergedTotal, mergedSimli)
            return buildStatus(mergedTotal, mergedSimli, effectiveDate)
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
            var cloudSimliSecondsToday = 0L
            if (snapshot.exists()) {
                cloudDate = snapshot.getString("videoQuotaDate")
                val rawSec = (snapshot.get("videoQuotaSeconds") as? Number)?.toLong()?.coerceAtLeast(0L) ?: 0L
                val rawSimli = (snapshot.get("simliQuotaSeconds") as? Number)?.toLong()?.coerceAtLeast(0L) ?: 0L
                if (cloudDate == localStatus.dateKey) {
                    cloudSecondsToday = rawSec
                    cloudSimliSecondsToday = rawSimli
                }
            }

            val mergedStatus = setMergedSecondsForToday(
                context = appCtx,
                accountKey = accountKey,
                seconds = cloudSecondsToday,
                simliSeconds = cloudSimliSecondsToday,
                nowMs = nowMs,
                timeZone = timeZone
            )

            val shouldPushToCloud = mergedStatus.usedSecondsToday > cloudSecondsToday ||
                mergedStatus.simliUsedSecondsToday > cloudSimliSecondsToday ||
                (mergedStatus.usedSecondsToday > 0L && cloudDate != mergedStatus.dateKey)
            if (shouldPushToCloud) {
                val payload = hashMapOf<String, Any>(
                    "videoQuotaDate" to mergedStatus.dateKey,
                    "videoQuotaSeconds" to mergedStatus.usedSecondsToday,
                    "simliQuotaSeconds" to mergedStatus.simliUsedSecondsToday,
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
                    "simliQuotaSeconds" to status.simliUsedSecondsToday,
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

    /**
     * Génère un signal sonore synthétisé PCM 16-bit 24 kHz d'une durée exacte de 0,10 s (100 ms).
     */
    internal fun buildShortAlarmPcm24k(durationMs: Int = TRANSITION_ALARM_DURATION_MS): ByteArray {
        val safeMs = durationMs.coerceIn(20, 1000)
        val sampleRate = 24_000
        val totalSamples = (sampleRate * safeMs) / 1000
        val out = ByteArray(totalSamples * 2)
        val attackSamples = (sampleRate * 8) / 1000
        val releaseSamples = (sampleRate * 24) / 1000

        for (i in 0 until totalSamples) {
            val t = i.toDouble() / sampleRate.toDouble()
            val env = when {
                i < attackSamples -> i.toDouble() / attackSamples.coerceAtLeast(1)
                i >= totalSamples - releaseSamples -> ((totalSamples - i).coerceAtLeast(0)).toDouble() / releaseSamples.coerceAtLeast(1)
                else -> 1.0
            }
            val wave = 0.68 * sin(2.0 * PI * 880.0 * t) + 0.32 * sin(2.0 * PI * 1318.51 * t)
            val sample = (wave * env * 0.42 * Short.MAX_VALUE)
                .roundToInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            out[i * 2] = (sample and 0xFF).toByte()
            out[i * 2 + 1] = ((sample shr 8) and 0xFF).toByte()
        }
        return out
    }

    /**
     * Déclenche une brève alarme sonore de 0,10 s sans couper l'appel ni bloquer le thread UI.
     */
    fun playShortAlarm() {
        bgScope.launch {
            var track: AudioTrack? = null
            try {
                val pcm = buildShortAlarmPcm24k(TRANSITION_ALARM_DURATION_MS)
                track = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(24_000)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(pcm.size)
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .build()

                if (track.state == AudioTrack.STATE_INITIALIZED) {
                    track.write(pcm, 0, pcm.size)
                    track.play()
                    delay(TRANSITION_ALARM_DURATION_MS.toLong() + 45L)
                }
            } catch (t: Throwable) {
                Log.w(TAG, "Alarme 0,10 s ignorée : ${t.message}")
            } finally {
                try {
                    track?.pause()
                    track?.flush()
                    track?.stop()
                } catch (_: Throwable) {}
                try {
                    track?.release()
                } catch (_: Throwable) {}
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
