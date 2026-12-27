package com.rpduo.secstatusbar

import android.app.Notification
import android.app.PendingIntent
import android.content.ComponentName
import android.graphics.Bitmap
import android.graphics.drawable.Icon
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Build
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import java.lang.ref.WeakReference
import java.util.concurrent.CopyOnWriteArraySet

data class NotifAction(
    val title: String,
    val intent: PendingIntent
)

data class NotifItem(
    val key: String,
    val pkg: String,
    val appName: String,
    val title: String,
    val text: String,
    val bigText: String,
    val subText: String,
    val postTime: Long,
    val clearable: Boolean,
    val ongoing: Boolean,
    val autoCancel: Boolean,
    val accentColor: Int,
    val smallIcon: Icon?,
    val largeIcon: Icon?,
    val contentIntent: PendingIntent?,
    val actions: List<NotifAction>
)

data class MediaInfo(
    val pkg: String,
    val appName: String,
    val title: String,
    val artist: String,
    val isPlaying: Boolean,
    val coverArt: Bitmap?,
    val coverIcon: Icon?,
    val contentIntent: PendingIntent?
)

class SecNotificationListener : NotificationListenerService() {

    interface Listener {
        fun onNotificationsChanged(items: List<NotifItem>)
        fun onMediaChanged(media: MediaInfo?) {}
    }

    companion object {
        private val listeners = CopyOnWriteArraySet<Listener>()
        @Volatile
        private var instanceRef: WeakReference<SecNotificationListener>? = null
        @Volatile
        var latestItems: List<NotifItem> = emptyList()
            private set
        @Volatile
        var latestMedia: MediaInfo? = null
            private set

        fun addListener(listener: Listener) {
            listeners.add(listener)
            listener.onNotificationsChanged(latestItems)
            listener.onMediaChanged(latestMedia)
        }

        fun removeListener(listener: Listener) {
            listeners.remove(listener)
        }

        fun requestRefresh() {
            instanceRef?.get()?.refreshAll()
        }

        fun dismiss(key: String) {
            try {
                instanceRef?.get()?.cancelNotification(key)
            } catch (_: Throwable) {
            }
        }

        fun clearAll() {
            try {
                instanceRef?.get()?.cancelAllNotifications()
            } catch (_: Throwable) {
            }
        }

        fun mediaSkipPrevious() {
            instanceRef?.get()?.performMediaCommand(MediaCommand.PREVIOUS)
        }

        fun mediaPlayPause() {
            instanceRef?.get()?.performMediaCommand(MediaCommand.PLAY_PAUSE)
        }

        fun mediaSkipNext() {
            instanceRef?.get()?.performMediaCommand(MediaCommand.NEXT)
        }
    }

    private enum class MediaCommand { PREVIOUS, PLAY_PAUSE, NEXT }

    private var mediaSessionManager: MediaSessionManager? = null
    private var activeController: MediaController? = null
    private var fallbackPrevIntent: PendingIntent? = null
    private var fallbackPlayPauseIntent: PendingIntent? = null
    private var fallbackNextIntent: PendingIntent? = null

    private val sessionsChangedListener =
        MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
            bindBestController(controllers)
            refreshAll()
        }

    private val controllerCallback = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) {
            refreshMediaOnly()
        }

        override fun onMetadataChanged(metadata: MediaMetadata?) {
            refreshMediaOnly()
        }

        override fun onSessionDestroyed() {
            activeController = null
            rebindSessions()
            refreshAll()
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        instanceRef = WeakReference(this)
        setupMediaSessionTracking()
        refreshAll()
        // System-bound NotificationListenerService is allowed to start our FGS cleanly
        if (android.provider.Settings.canDrawOverlays(this) && !SecStatusBarService.isRunning) {
            try {
                startForegroundService(android.content.Intent(this, SecStatusBarService::class.java))
            } catch (_: Throwable) {
            }
        }
    }

    override fun onListenerDisconnected() {
        teardownMediaSessionTracking()
        instanceRef = null
        super.onListenerDisconnected()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        rebindSessions()
        refreshAll()
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        rebindSessions()
        refreshAll()
    }

    private fun setupMediaSessionTracking() {
        try {
            val msm = getSystemService(MediaSessionManager::class.java)
            mediaSessionManager = msm
            val cn = ComponentName(this, SecNotificationListener::class.java)
            msm.addOnActiveSessionsChangedListener(sessionsChangedListener, cn)
            bindBestController(msm.getActiveSessions(cn))
        } catch (_: Throwable) {
        }
    }

    private fun rebindSessions() {
        try {
            val msm = mediaSessionManager ?: return
            val cn = ComponentName(this, SecNotificationListener::class.java)
            bindBestController(msm.getActiveSessions(cn))
        } catch (_: Throwable) {
        }
    }

    private fun teardownMediaSessionTracking() {
        try {
            activeController?.unregisterCallback(controllerCallback)
        } catch (_: Throwable) {
        }
        activeController = null
        try {
            mediaSessionManager?.removeOnActiveSessionsChangedListener(sessionsChangedListener)
        } catch (_: Throwable) {
        }
        mediaSessionManager = null
    }

    private fun bindBestController(controllers: List<MediaController>?) {
        val list = controllers.orEmpty()
        val chosen = list.firstOrNull { isPlayingState(it.playbackState) }
            ?: list.firstOrNull { it.metadata != null }
            ?: list.firstOrNull()

        if (chosen?.sessionToken == activeController?.sessionToken) return

        try {
            activeController?.unregisterCallback(controllerCallback)
        } catch (_: Throwable) {
        }
        activeController = chosen
        try {
            chosen?.registerCallback(controllerCallback)
        } catch (_: Throwable) {
        }
    }

    private fun isPlayingState(state: PlaybackState?): Boolean {
        return state?.state == PlaybackState.STATE_PLAYING ||
            state?.state == PlaybackState.STATE_BUFFERING
    }

    private fun performMediaCommand(cmd: MediaCommand) {
        val ctrl = activeController
        if (ctrl != null) {
            try {
                val tc = ctrl.transportControls
                when (cmd) {
                    MediaCommand.PREVIOUS -> tc.skipToPrevious()
                    MediaCommand.PLAY_PAUSE -> {
                        if (isPlayingState(ctrl.playbackState)) tc.pause() else tc.play()
                    }
                    MediaCommand.NEXT -> tc.skipToNext()
                }
                return
            } catch (_: Throwable) {
            }
        }
        // Fallback to media notification PendingIntent actions
        val pi = when (cmd) {
            MediaCommand.PREVIOUS -> fallbackPrevIntent
            MediaCommand.PLAY_PAUSE -> fallbackPlayPauseIntent
            MediaCommand.NEXT -> fallbackNextIntent
        }
        try {
            pi?.send()
        } catch (_: Throwable) {
        }
    }

    private fun resolveAppName(pkg: String): String {
        return try {
            val ai = packageManager.getApplicationInfo(pkg, 0)
            packageManager.getApplicationLabel(ai).toString().ifBlank { pkg.substringAfterLast('.') }
        } catch (_: Throwable) {
            pkg.substringAfterLast('.').replaceFirstChar { it.uppercase() }
        }
    }

    private fun isMediaNotification(sbn: StatusBarNotification): Boolean {
        val n = sbn.notification
        val extras = n.extras ?: return false
        val hasToken = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            extras.getParcelable(Notification.EXTRA_MEDIA_SESSION, MediaSession.Token::class.java) != null
        } else {
            @Suppress("DEPRECATION")
            extras.getParcelable<MediaSession.Token>(Notification.EXTRA_MEDIA_SESSION) != null
        }
        if (hasToken) return true
        val template = extras.getString(Notification.EXTRA_TEMPLATE).orEmpty()
        if (template.contains("MediaStyle", ignoreCase = true)) return true
        if (n.category == Notification.CATEGORY_TRANSPORT) return true
        // Also match notifications from the currently active MediaSession package if it has transport actions
        val activePkg = activeController?.packageName
        if (activePkg != null && activePkg == sbn.packageName && (n.actions?.size ?: 0) >= 2) {
            return true
        }
        return false
    }

    private fun refreshAll() {
        val active = try {
            activeNotifications ?: emptyArray()
        } catch (_: Throwable) {
            emptyArray()
        }

        val mediaSbns = active.filter {
            it.packageName != packageName && isMediaNotification(it)
        }
        val primaryMediaSbn = mediaSbns.firstOrNull { it.packageName == activeController?.packageName }
            ?: mediaSbns.firstOrNull()

        extractFallbackMediaActions(primaryMediaSbn)
        val media = buildMediaInfo(activeController, primaryMediaSbn)
        latestMedia = media

        val nonMediaItems = active
            .filter {
                val isOwnServiceNotif = it.packageName == packageName && it.id == 1002
                !isOwnServiceNotif &&
                    (it.notification.flags and Notification.FLAG_GROUP_SUMMARY) == 0 &&
                    !isMediaNotification(it)
            }
            .sortedByDescending { it.postTime }
            .take(20)
            .map { sbn ->
                val n = sbn.notification
                val extras = n.extras
                val appName = resolveAppName(sbn.packageName)
                val title = extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
                    .ifBlank { extras?.getCharSequence(Notification.EXTRA_TITLE_BIG)?.toString().orEmpty() }
                    .ifBlank { appName }
                val text = extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
                val bigText = extras?.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString().orEmpty()
                val subText = extras?.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString().orEmpty()
                val actions = n.actions?.mapNotNull { act ->
                    val actTitle = act.title?.toString()?.trim().orEmpty()
                    val pi = act.actionIntent
                    if (actTitle.isNotEmpty() && pi != null) NotifAction(actTitle, pi) else null
                }?.take(3) ?: emptyList()

                NotifItem(
                    key = sbn.key,
                    pkg = sbn.packageName,
                    appName = appName,
                    title = title,
                    text = text,
                    bigText = bigText,
                    subText = subText,
                    postTime = sbn.postTime,
                    clearable = sbn.isClearable,
                    ongoing = sbn.isOngoing,
                    autoCancel = (n.flags and Notification.FLAG_AUTO_CANCEL) != 0,
                    accentColor = n.color,
                    smallIcon = n.smallIcon,
                    largeIcon = n.getLargeIcon(),
                    contentIntent = n.contentIntent,
                    actions = actions
                )
            }

        latestItems = nonMediaItems
        listeners.forEach {
            it.onNotificationsChanged(nonMediaItems)
            it.onMediaChanged(media)
        }
    }

    private fun refreshMediaOnly() {
        val active = try {
            activeNotifications ?: emptyArray()
        } catch (_: Throwable) {
            emptyArray()
        }
        val mediaSbns = active.filter {
            it.packageName != packageName && isMediaNotification(it)
        }
        val primaryMediaSbn = mediaSbns.firstOrNull { it.packageName == activeController?.packageName }
            ?: mediaSbns.firstOrNull()
        extractFallbackMediaActions(primaryMediaSbn)
        val media = buildMediaInfo(activeController, primaryMediaSbn)
        latestMedia = media
        listeners.forEach { it.onMediaChanged(media) }
    }

    private fun extractFallbackMediaActions(sbn: StatusBarNotification?) {
        fallbackPrevIntent = null
        fallbackPlayPauseIntent = null
        fallbackNextIntent = null
        val actions = sbn?.notification?.actions ?: return
        actions.forEach { act ->
            val label = act.title?.toString()?.lowercase().orEmpty()
            val pi = act.actionIntent ?: return@forEach
            when {
                label.contains("prev") || label.contains("rewind") -> fallbackPrevIntent = pi
                label.contains("pause") || label.contains("play") -> fallbackPlayPauseIntent = pi
                label.contains("next") || label.contains("forward") -> fallbackNextIntent = pi
            }
        }
        if (fallbackPrevIntent == null && fallbackPlayPauseIntent == null && fallbackNextIntent == null && actions.size >= 3) {
            fallbackPrevIntent = actions[0].actionIntent
            fallbackPlayPauseIntent = actions[1].actionIntent
            fallbackNextIntent = actions[2].actionIntent
        }
    }

    private fun buildMediaInfo(ctrl: MediaController?, sbn: StatusBarNotification?): MediaInfo? {
        if (ctrl == null && sbn == null) return null

        val pkg = ctrl?.packageName ?: sbn?.packageName ?: return null
        val appName = resolveAppName(pkg)
        val meta = ctrl?.metadata
        val extras = sbn?.notification?.extras

        val title = meta?.getString(MediaMetadata.METADATA_KEY_TITLE).orEmpty()
            .ifBlank { meta?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE).orEmpty() }
            .ifBlank { extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty() }
            .ifBlank { return null }

        val artist = meta?.getString(MediaMetadata.METADATA_KEY_ARTIST).orEmpty()
            .ifBlank { meta?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST).orEmpty() }
            .ifBlank { meta?.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE).orEmpty() }
            .ifBlank { extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty() }
            .ifBlank { appName }

        val coverArt: Bitmap? = meta?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: meta?.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: meta?.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)

        val coverIcon: Icon? = sbn?.notification?.getLargeIcon()

        val playing = if (ctrl?.playbackState != null) {
            isPlayingState(ctrl.playbackState)
        } else {
            // Heuristic from notification action label ("Pause" action means currently playing)
            sbn?.notification?.actions?.any {
                it.title?.toString()?.contains("pause", ignoreCase = true) == true
            } == true
        }

        val intent = ctrl?.sessionActivity ?: sbn?.notification?.contentIntent

        return MediaInfo(
            pkg = pkg,
            appName = appName,
            title = title,
            artist = artist,
            isPlaying = playing,
            coverArt = coverArt,
            coverIcon = coverIcon,
            contentIntent = intent
        )
    }
}
