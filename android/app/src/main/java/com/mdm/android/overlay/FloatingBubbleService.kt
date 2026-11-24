package com.mdm.android.overlay

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.util.DisplayMetrics
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.core.app.NotificationCompat
import com.mdm.android.MainActivity
import com.mdm.android.R
import com.mdm.android.ShareReceiverActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.hypot

/**
 * System-wide floating draggable Download Bubble (`TYPE_APPLICATION_OVERLAY`) that stays
 * visible over TikTok, YouTube, Facebook, Instagram, and Chrome.
 *
 * - Turns bright emerald green when a browser video URL is auto-detected.
 * - Tapping opens the transparent Quality Picker right over the current app (reading either
 *   the auto-detected Chrome URL, the copied clipboard link, or offering a 1-tap paste box).
 * - Dragging to the bottom X dismiss target hides the bubble cleanly.
 */
class FloatingBubbleService : Service() {

    private lateinit var windowManager: WindowManager
    private var bubbleView: FrameLayout? = null
    private var bubbleBg: GradientDrawable? = null
    private var badgeDot: TextView? = null
    private var bubbleParams: WindowManager.LayoutParams? = null
    private var dismissView: FrameLayout? = null
    private var dismissVisible = false

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }

        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return START_NOT_STICKY
        }

        val notif = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notif,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notif)
        }

        if (bubbleView == null) {
            createBubbleOverlay()
            observeDetectedMedia()
        }
        OverlayBridge.setBubbleRunning(true)
        return START_STICKY
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun createBubbleOverlay() {
        val density = resources.displayMetrics.density
        val sizePx = (56 * density).toInt()
        val marginPx = (10 * density).toInt()

        val bg = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(COLOR_IDLE)
            setStroke((2 * density).toInt(), Color.argb(180, 255, 255, 255))
        }
        bubbleBg = bg

        val container = FrameLayout(this).apply {
            background = bg
            elevation = 10 * density
        }

        val icon = ImageView(this).apply {
            setImageResource(R.drawable.ic_bailoader_logo)
            scaleType = ImageView.ScaleType.CENTER_CROP
            val pad = (4 * density).toInt()
            setPadding(pad, pad, pad, pad)
            clipToOutline = true
            outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL }
        }
        container.addView(
            icon,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        val badge = TextView(this).apply {
            text = "1"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(COLOR_BADGE)
            }
            visibility = View.GONE
        }
        badgeDot = badge
        val badgeSize = (18 * density).toInt()
        container.addView(
            badge,
            FrameLayout.LayoutParams(badgeSize, badgeSize).apply {
                gravity = Gravity.TOP or Gravity.END
            }
        )

        val metrics = screenSize()
        val params = WindowManager.LayoutParams(
            sizePx,
            sizePx,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = metrics.first - sizePx - marginPx
            y = (metrics.second * 0.42f).toInt()
        }
        bubbleParams = params

        var initialX = 0
        var initialY = 0
        var downRawX = 0f
        var downRawY = 0f
        var moved = false
        val touchSlop = (10 * density)

        container.setOnTouchListener { _, event ->
            val p = bubbleParams ?: return@setOnTouchListener false
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = p.x
                    initialY = p.y
                    downRawX = event.rawX
                    downRawY = event.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!moved && hypot(dx.toDouble(), dy.toDouble()) > touchSlop) {
                        moved = true
                        showDismissTarget(true)
                    }
                    if (moved) {
                        val (sw, sh) = screenSize()
                        p.x = (initialX + dx.toInt()).coerceIn(0, sw - sizePx)
                        p.y = (initialY + dy.toInt()).coerceIn((32 * density).toInt(), sh - sizePx)
                        runCatching { windowManager.updateViewLayout(container, p) }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    showDismissTarget(false)
                    if (!moved) {
                        onBubbleTapped()
                    } else {
                        val (sw, sh) = screenSize()
                        val centerX = p.x + sizePx / 2
                        val centerY = p.y + sizePx / 2
                        val inDismissZone =
                            centerY > sh - (120 * density) && abs(centerX - sw / 2) < (80 * density)
                        if (inDismissZone) {
                            stopSelf()
                        } else {
                            val targetX = if (centerX < sw / 2) marginPx else sw - sizePx - marginPx
                            animateBubbleX(container, p, targetX)
                        }
                    }
                    true
                }
                else -> false
            }
        }

        bubbleView = container
        runCatching { windowManager.addView(container, params) }
    }

    private fun animateBubbleX(view: View, params: WindowManager.LayoutParams, targetX: Int) {
        ValueAnimator.ofInt(params.x, targetX).apply {
            duration = 180
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                params.x = anim.animatedValue as Int
                if (view.isAttachedToWindow) {
                    runCatching { windowManager.updateViewLayout(view, params) }
                }
            }
            start()
        }
    }

    private fun showDismissTarget(show: Boolean) {
        if (show == dismissVisible) return
        dismissVisible = show
        if (show) {
            val density = resources.displayMetrics.density
            val size = (56 * density).toInt()
            val view = FrameLayout(this).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.argb(215, 220, 38, 38))
                    setStroke((2 * density).toInt(), Color.WHITE)
                }
                val txt = TextView(this@FloatingBubbleService).apply {
                    text = "✕"
                    setTextColor(Color.WHITE)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
                    gravity = Gravity.CENTER
                }
                addView(
                    txt,
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT
                    )
                )
            }
            val lp = WindowManager.LayoutParams(
                size,
                size,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                y = (44 * density).toInt()
            }
            dismissView = view
            runCatching { windowManager.addView(view, lp) }
        } else {
            dismissView?.let { v ->
                runCatching { windowManager.removeView(v) }
            }
            dismissView = null
        }
    }

    private fun observeDetectedMedia() {
        scope.launch {
            OverlayBridge.detectedExternal.collect { detected ->
                if (detected != null) {
                    bubbleBg?.setColor(COLOR_DETECTED)
                    badgeDot?.visibility = View.VISIBLE
                    bubbleView?.animate()?.scaleX(1.15f)?.scaleY(1.15f)?.setDuration(140)?.withEndAction {
                        bubbleView?.animate()?.scaleX(1f)?.scaleY(1f)?.setDuration(140)?.start()
                    }?.start()
                } else {
                    bubbleBg?.setColor(COLOR_IDLE)
                    badgeDot?.visibility = View.GONE
                }
            }
        }
    }

    private fun onBubbleTapped() {
        val detectedUrl = OverlayBridge.detectedExternal.value?.url
        val launch = Intent(this, ShareReceiverActivity::class.java).apply {
            action = ShareReceiverActivity.ACTION_QUICK_CAPTURE
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            if (!detectedUrl.isNullOrBlank()) {
                putExtra(ShareReceiverActivity.EXTRA_DETECTED_URL, detectedUrl)
            }
        }
        startActivity(launch)
    }

    private fun screenSize(): Pair<Int, Int> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager.currentWindowMetrics.bounds
            bounds.width() to bounds.height()
        } else {
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.getMetrics(dm)
            dm.widthPixels to dm.heightPixels
        }
    }

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val ch = NotificationChannel(
            CHANNEL_ID,
            "Floating Download Button",
            NotificationManager.IMPORTANCE_MIN
        ).apply {
            setShowBadge(false)
        }
        nm.createNotificationChannel(ch)
    }

    private fun buildNotification() = NotificationCompat.Builder(this, CHANNEL_ID)
        .setSmallIcon(android.R.drawable.stat_sys_download)
        .setContentTitle("Bailoader Floating Button Active")
        .setContentText("Tap the floating bubble over any app to download anything")
        .setOngoing(true)
        .setContentIntent(
            PendingIntent.getActivity(
                this,
                20,
                Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        )
        .addAction(
            android.R.drawable.ic_menu_close_clear_cancel,
            "Hide",
            PendingIntent.getService(
                this,
                21,
                Intent(this, FloatingBubbleService::class.java).apply { action = ACTION_STOP },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        )
        .build()

    override fun onDestroy() {
        scope.cancel()
        showDismissTarget(false)
        bubbleView?.let { v -> runCatching { windowManager.removeView(v) } }
        bubbleView = null
        OverlayBridge.setBubbleRunning(false)
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "mdm_floating_bubble"
        private const val NOTIFICATION_ID = 1002
        const val ACTION_STOP = "com.mdm.android.STOP_BUBBLE"

        private val COLOR_IDLE = Color.parseColor("#E62A78D6")
        private val COLOR_DETECTED = Color.parseColor("#F216A34A")
        private val COLOR_BADGE = Color.parseColor("#EF4444")

        fun start(context: Context) {
            if (!Settings.canDrawOverlays(context)) return
            val i = Intent(context, FloatingBubbleService::class.java)
            runCatching { context.startForegroundService(i) }
        }

        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, FloatingBubbleService::class.java)) }
        }
    }
}
