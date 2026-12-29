package org.staacks.alpharemote.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.companion.CompanionDeviceService
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.view.View
import android.widget.RemoteViews
import androidx.core.app.NotificationCompat
import org.staacks.alpharemote.MainActivity
import org.staacks.alpharemote.R
import org.staacks.alpharemote.camera.CameraState
import org.staacks.alpharemote.camera.CameraStateConnecting
import org.staacks.alpharemote.camera.CameraStateError
import org.staacks.alpharemote.camera.CameraStateGone
import org.staacks.alpharemote.camera.CameraStateReady
import java.util.Timer
import java.util.TimerTask
import kotlin.concurrent.timerTask

class NotificationUI(private val context: Context) {
    private val channelId = "AlphaRemote"
    private val channelName = context.getText(R.string.app_name)
    val notificationId = 1

    private var notificationManager: NotificationManager? = null
    private var notificationBuilder: NotificationCompat.Builder? = null

    private var cameraState: CameraState? = null
    private var countDownTime: Long? = null
    private var countDownLabel: String? = null

    private var notifyTimer: Timer? = null //Used to limit the rate at which notify is called
    private var notifyTask: TimerTask? = null

    fun start(): Notification {
        notifyTimer = Timer()

        val notificationChannel = NotificationChannel(channelId, channelName, NotificationManager.IMPORTANCE_LOW)
        notificationManager = (context.getSystemService(CompanionDeviceService.NOTIFICATION_SERVICE) as NotificationManager)
        notificationManager?.createNotificationChannel(notificationChannel)

        notificationBuilder = setupNotificationBuilder()

        return notificationBuilder!!.build()
    }

    fun stop() {
        try {
            notifyTask?.cancel()
        } catch (_: IllegalStateException) {}
        notifyTask = null
        try {
            notifyTimer?.cancel()
        } catch (_: IllegalStateException) {}
        notifyTimer = null
        notificationManager?.deleteNotificationChannel(channelId)
        notificationManager = null
    }

    fun updateNotification() {
        notifyTask?.cancel()
        try {
            notifyTask = timerTask {
                notificationBuilder?.let {
                    it.setCustomContentView(createRemoteViews())
                    notificationManager?.notify(notificationId, it.build())
                }
                notifyTask = null
            }
            notifyTimer?.schedule(notifyTask, 200)
        } catch (_: IllegalStateException) {}
    }

    private fun createRemoteViews(): RemoteViews {
        val remoteViews = RemoteViews(context.packageName, R.layout.notification_controls)

        cameraState?.let { state ->
            if (state is CameraStateReady) {
                val white = context.getColor(R.color.white)
                val black = context.getColor(R.color.black)

                remoteViews.setTextViewText(
                    R.id.status_name,
                    state.name ?: "Camera"
                )

                remoteViews.setColorInt(
                    R.id.status_focus,
                    "setColorFilter",
                    black, white
                )
                remoteViews.setColorInt(
                    R.id.status_shutter,
                    "setColorFilter",
                    black, white
                )
                remoteViews.setColorInt(
                    R.id.status_recording,
                    "setColorFilter",
                    if (state.recording.state) Color.RED else black,
                    if (state.recording.state) Color.RED else white
                )
                remoteViews.setFloat(
                    R.id.status_focus,
                    "setAlpha",
                    if (state.focus.state) 1.0f else 0.5f
                )
                remoteViews.setFloat(
                    R.id.status_shutter,
                    "setAlpha",
                    if (state.shutter.state) 1.0f else 0.5f
                )
                remoteViews.setFloat(
                    R.id.status_recording,
                    "setAlpha",
                    if (state.recording.state) 1.0f else 0.5f
                )
            } else {
                when (state) {
                    is CameraStateConnecting -> {
                        remoteViews.setTextViewText(
                            R.id.status_name,
                            context.getText(R.string.status_connecting)
                        )
                    }

                    is CameraStateGone -> {
                        remoteViews.setTextViewText(
                            R.id.status_name,
                            context.getText(R.string.status_offline)
                        )
                    }

                    is CameraStateError -> {
                        remoteViews.setTextViewText(
                            R.id.status_name,
                            context.getText(R.string.status_error).toString() + ": " + state.description
                        )
                    }

                    else -> {}
                }
            }
        }

        countDownTime?.let { time ->
            remoteViews.setChronometer(R.id.status_countdown, time, null, true)
            remoteViews.setViewVisibility(R.id.status_countdown, View.VISIBLE)
        }

        countDownLabel?.let { label ->
            remoteViews.setTextViewText(R.id.status_action, label)
            remoteViews.setViewVisibility(R.id.status_action, View.VISIBLE)
        }

        return remoteViews
    }

    private fun setupNotificationBuilder(): NotificationCompat.Builder {
        val intent = Intent(context, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val pendingIntent = PendingIntent.getActivity(context, 42, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

        val remoteViews = createRemoteViews()

        return NotificationCompat.Builder(context, channelId)
            .setContentIntent(pendingIntent)
            .setSmallIcon(R.drawable.ic_camera_black_24dp)
            .setStyle(NotificationCompat.DecoratedCustomViewStyle())
            .setCustomContentView(remoteViews)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
    }

    fun onCameraStateUpdate(state: CameraState) {
        cameraState = state
        updateNotification()
    }

    fun showCountdown(time: Long, label: String) {
        countDownTime = time
        countDownLabel = label
        updateNotification()
    }

    fun hideCountdown() {
        countDownTime = null
        countDownLabel = null
        updateNotification()
    }
}