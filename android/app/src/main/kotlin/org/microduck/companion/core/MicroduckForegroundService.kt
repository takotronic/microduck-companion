package org.microduck.companion.core

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import org.microduck.companion.MainActivity

/**
 * Visible connectedDevice foreground service for active pet, Live Audio, and Pocket Mode (AUFTRAG.md §9).
 * Provides an immediate persistent STOPP action button plus Pause and Exit controls in the notification shade.
 */
class MicroduckForegroundService : Service() {
  companion object {
    const val CHANNEL_ID = "microduck_active_pet"
    const val NOTIFICATION_ID = 1042
    const val ACTION_START = "org.microduck.companion.action.START"
    const val ACTION_PAUSE = "org.microduck.companion.action.PAUSE"
    const val ACTION_STOP = "org.microduck.companion.action.STOP"
    const val ACTION_STOP_ROBOT = "org.microduck.companion.action.STOP_ROBOT"
    const val ACTION_TOGGLE_POCKET = "org.microduck.companion.action.TOGGLE_POCKET"

    const val EXTRA_TITLE_TEXT = "org.microduck.companion.extra.TITLE_TEXT"
    const val EXTRA_STATUS_TEXT = "org.microduck.companion.extra.STATUS_TEXT"
    const val EXTRA_STOP_LABEL = "org.microduck.companion.extra.STOP_LABEL"
    const val EXTRA_PAUSE_LABEL = "org.microduck.companion.extra.PAUSE_LABEL"
    const val EXTRA_RESUME_LABEL = "org.microduck.companion.extra.RESUME_LABEL"
    const val EXTRA_EXIT_LABEL = "org.microduck.companion.extra.EXIT_LABEL"
    const val EXTRA_POCKET_ACTIVE = "org.microduck.companion.extra.POCKET_ACTIVE"
    const val EXTRA_LIVE_ACTIVE = "org.microduck.companion.extra.LIVE_ACTIVE"
    const val EXTRA_LANG_CODE = "org.microduck.companion.extra.LANG_CODE"

    @Volatile
    var isRunning: Boolean = false
      private set
    @Volatile
    var isPaused: Boolean = false
      private set
    @Volatile
    var isPocketModeActive: Boolean = false
      private set
    @Volatile
    var isLiveModeActive: Boolean = false
      private set

    @Volatile
    var onStopRobotRequested: (() -> Unit)? = null
    @Volatile
    var onTogglePocketRequested: (() -> Unit)? = null

    fun stopButtonLabelFor(langCode: String?): String = when (SupportedLanguage.fromCode(langCode)) {
      SupportedLanguage.EN -> "STOP"
      SupportedLanguage.FR -> "STOP"
      SupportedLanguage.ES -> "PARAR"
      SupportedLanguage.ZH -> "停止"
      else -> "STOPP"
    }

    fun buildStatusSummary(
      liveActive: Boolean,
      pocketActive: Boolean,
      paused: Boolean,
      langCode: String? = "de",
      customTitle: String? = null,
      customStatus: String? = null,
    ): Pair<String, String> {
      val lang = SupportedLanguage.fromCode(langCode) ?: SupportedLanguage.DE
      val modeBadge = when {
        liveActive && pocketActive -> "Live + Pocket"
        liveActive -> "Live"
        pocketActive -> "Pocket"
        else -> when (lang) {
          SupportedLanguage.EN -> "Local"
          SupportedLanguage.FR -> "Local"
          SupportedLanguage.ES -> "Local"
          SupportedLanguage.ZH -> "本地"
          SupportedLanguage.DE -> "Lokal"
        }
      }
      val defaultTitle = when (lang) {
        SupportedLanguage.EN -> if (paused) "Microduck paused ($modeBadge)" else "Microduck active ($modeBadge)"
        SupportedLanguage.FR -> if (paused) "Microduck en pause ($modeBadge)" else "Microduck actif ($modeBadge)"
        SupportedLanguage.ES -> if (paused) "Microduck en pausa ($modeBadge)" else "Microduck activo ($modeBadge)"
        SupportedLanguage.ZH -> if (paused) "Microduck 已暂停 ($modeBadge)" else "Microduck 运行中 ($modeBadge)"
        SupportedLanguage.DE -> if (paused) "Microduck pausiert ($modeBadge)" else "Microduck aktiv ($modeBadge)"
      }
      val defaultStatus = when (lang) {
        SupportedLanguage.EN -> if (paused) {
          "Sensors paused. Tap to open."
        } else {
          "$modeBadge mode · STOP reachable anytime."
        }
        SupportedLanguage.FR -> if (paused) {
          "Capteurs en pause. Toucher pour ouvrir."
        } else {
          "Mode $modeBadge · STOP toujours accessible."
        }
        SupportedLanguage.ES -> if (paused) {
          "Sensores en pausa. Toca para abrir."
        } else {
          "Modo $modeBadge · PARAR siempre disponible."
        }
        SupportedLanguage.ZH -> if (paused) {
          "传感器已暂停，点击打开。"
        } else {
          "$modeBadge 模式 · 随时可点停止。"
        }
        SupportedLanguage.DE -> if (paused) {
          "Sensorverarbeitung ruht. Tippen zum Öffnen."
        } else {
          "$modeBadge-Betrieb · STOPP jederzeit erreichbar."
        }
      }
      val title = customTitle?.takeIf { it.isNotBlank() } ?: defaultTitle
      val status = customStatus?.takeIf { it.isNotBlank() } ?: defaultStatus
      return title to status
    }
  }

  private var lastLangCode: String = "de"
  private var customTitle: String? = null
  private var customStatus: String? = null
  private var customStopLabel: String? = null
  private var customPauseLabel: String? = null
  private var customResumeLabel: String? = null
  private var customExitLabel: String? = null

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onCreate() {
    super.onCreate()
    ensureChannel()
  }

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    applyIntentExtras(intent)

    when (intent?.action) {
      ACTION_STOP -> {
        isRunning = false
        isPaused = false
        isPocketModeActive = false
        isLiveModeActive = false
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        return START_NOT_STICKY
      }
      ACTION_STOP_ROBOT -> {
        runCatching { onStopRobotRequested?.invoke() }
        val stopNotice = when (SupportedLanguage.fromCode(lastLangCode)) {
          SupportedLanguage.EN -> "STOP sent to robot."
          SupportedLanguage.FR -> "STOP envoyé au robot."
          SupportedLanguage.ES -> "PARAR enviado al robot."
          SupportedLanguage.ZH -> "已向小鸭发送停止指令。"
          else -> "STOPP an Ente gesendet."
        }
        val notif = buildNotification(paused = isPaused, statusOverride = stopNotice)
        if (!isRunning) {
          isRunning = true
          startForeground(NOTIFICATION_ID, notif)
        } else {
          getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, notif)
        }
        return START_STICKY
      }
      ACTION_TOGGLE_POCKET -> {
        if (intent.hasExtra(EXTRA_POCKET_ACTIVE)) {
          isPocketModeActive = intent.getBooleanExtra(EXTRA_POCKET_ACTIVE, isPocketModeActive)
        } else {
          isPocketModeActive = !isPocketModeActive
        }
        runCatching { onTogglePocketRequested?.invoke() }
        val notif = buildNotification(paused = isPaused)
        if (!isRunning) {
          isRunning = true
          startForeground(NOTIFICATION_ID, notif)
        } else {
          getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, notif)
        }
        return START_STICKY
      }
      ACTION_PAUSE -> {
        isPaused = !isPaused
        val nm = getSystemService(NotificationManager::class.java)
        nm?.notify(NOTIFICATION_ID, buildNotification(isPaused))
        return START_STICKY
      }
      else -> {
        isRunning = true
        isPaused = false
        startForeground(NOTIFICATION_ID, buildNotification(false))
        return START_STICKY
      }
    }
  }

  override fun onDestroy() {
    isRunning = false
    isPocketModeActive = false
    isLiveModeActive = false
    super.onDestroy()
  }

  private fun applyIntentExtras(intent: Intent?) {
    if (intent == null) return
    intent.getStringExtra(EXTRA_LANG_CODE)?.takeIf { it.isNotBlank() }?.let { lastLangCode = it }
    if (intent.hasExtra(EXTRA_POCKET_ACTIVE)) {
      isPocketModeActive = intent.getBooleanExtra(EXTRA_POCKET_ACTIVE, isPocketModeActive)
    }
    if (intent.hasExtra(EXTRA_LIVE_ACTIVE)) {
      isLiveModeActive = intent.getBooleanExtra(EXTRA_LIVE_ACTIVE, isLiveModeActive)
    }
    if (intent.hasExtra(EXTRA_TITLE_TEXT)) {
      customTitle = intent.getStringExtra(EXTRA_TITLE_TEXT)
    }
    if (intent.hasExtra(EXTRA_STATUS_TEXT)) {
      customStatus = intent.getStringExtra(EXTRA_STATUS_TEXT)
    }
    if (intent.hasExtra(EXTRA_STOP_LABEL)) {
      customStopLabel = intent.getStringExtra(EXTRA_STOP_LABEL)
    }
    if (intent.hasExtra(EXTRA_PAUSE_LABEL)) {
      customPauseLabel = intent.getStringExtra(EXTRA_PAUSE_LABEL)
    }
    if (intent.hasExtra(EXTRA_RESUME_LABEL)) {
      customResumeLabel = intent.getStringExtra(EXTRA_RESUME_LABEL)
    }
    if (intent.hasExtra(EXTRA_EXIT_LABEL)) {
      customExitLabel = intent.getStringExtra(EXTRA_EXIT_LABEL)
    }
  }

  private fun ensureChannel() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      val ch = NotificationChannel(
        CHANNEL_ID,
        "Microduck Haustierbetrieb",
        NotificationManager.IMPORTANCE_LOW,
      ).apply {
        description = "Sichtbarer Status für aktiven Microduck-Betrieb mit STOPP, Pause und Pocket-Modus."
      }
      getSystemService(NotificationManager::class.java)?.createNotificationChannel(ch)
    }
  }

  private fun buildNotification(paused: Boolean, statusOverride: String? = null): Notification {
    val openIntent = PendingIntent.getActivity(
      this,
      0,
      Intent(this, MainActivity::class.java),
      PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
    val stopRobotIntent = PendingIntent.getService(
      this,
      3,
      Intent(this, MicroduckForegroundService::class.java).setAction(ACTION_STOP_ROBOT),
      PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
    val pauseIntent = PendingIntent.getService(
      this,
      1,
      Intent(this, MicroduckForegroundService::class.java).setAction(ACTION_PAUSE),
      PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
    val stopIntent = PendingIntent.getService(
      this,
      2,
      Intent(this, MicroduckForegroundService::class.java).setAction(ACTION_STOP),
      PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    val (title, status) = buildStatusSummary(
      liveActive = isLiveModeActive,
      pocketActive = isPocketModeActive,
      paused = paused,
      langCode = lastLangCode,
      customTitle = customTitle,
      customStatus = statusOverride ?: customStatus,
    )
    val stopRobotLabel = customStopLabel?.takeIf { it.isNotBlank() } ?: stopButtonLabelFor(lastLangCode)
    val pauseLabel = if (paused) {
      customResumeLabel?.takeIf { it.isNotBlank() } ?: "Fortsetzen"
    } else {
      customPauseLabel?.takeIf { it.isNotBlank() } ?: "Pause"
    }
    val exitLabel = customExitLabel?.takeIf { it.isNotBlank() } ?: "Beenden"

    return NotificationCompat.Builder(this, CHANNEL_ID)
      .setContentTitle(title)
      .setContentText(status)
      .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
      .setOngoing(true)
      .setContentIntent(openIntent)
      .addAction(0, stopRobotLabel, stopRobotIntent)
      .addAction(0, pauseLabel, pauseIntent)
      .addAction(0, exitLabel, stopIntent)
      .build()
  }
}
