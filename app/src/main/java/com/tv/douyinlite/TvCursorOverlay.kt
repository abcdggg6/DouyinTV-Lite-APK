package com.tv.douyinlite

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

class TvCursorOverlay @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    enum class CursorMode {
        DRAG_SLIDER,
        CLICK
    }

    var isActive: Boolean = false
        private set

    var isHolding: Boolean = false
        private set

    var mode: CursorMode = CursorMode.DRAG_SLIDER
        private set

    private var cursorX: Float = 0f
    private var cursorY: Float = 0f
    private var dragDownTime: Long = 0L
    private var customHint: String = ""

    private val uiHandler = Handler(Looper.getMainLooper())

    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 6f
    }

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val bannerBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(232, 18, 18, 26)
        style = Paint.Style.FILL
    }

    private val bannerStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FE2C55")
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 26f
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }

    private val subTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#00F2EA")
        textSize = 20f
        textAlign = Paint.Align.CENTER
    }

    private val bannerRect = RectF()

    fun activate(
        initialMode: CursorMode,
        ratioX: Float,
        ratioY: Float,
        hintText: String = ""
    ) {
        mode = initialMode
        customHint = hintText
        isActive = true
        isHolding = false
        visibility = VISIBLE

        val targetW = if (width > 0) width.toFloat() else resources.displayMetrics.widthPixels.toFloat()
        val targetH = if (height > 0) height.toFloat() else resources.displayMetrics.heightPixels.toFloat()

        cursorX = clamp(targetW * ratioX, 24f, targetW - 24f)
        cursorY = clamp(targetH * ratioY, 24f, targetH - 24f)
        invalidate()
    }

    fun deactivate(targetView: View?) {
        if (isHolding && targetView != null) {
            releaseHold(targetView, cancel = true)
        }
        isActive = false
        isHolding = false
        visibility = GONE
        invalidate()
    }

    fun toggleMode(targetView: View?) {
        if (isHolding && targetView != null) {
            releaseHold(targetView, cancel = true)
        }
        mode = if (mode == CursorMode.DRAG_SLIDER) CursorMode.CLICK else CursorMode.DRAG_SLIDER
        invalidate()
    }

    fun moveBy(dx: Float, dy: Float, targetView: View?) {
        if (!isActive) return
        val maxW = if (width > 0) width.toFloat() else resources.displayMetrics.widthPixels.toFloat()
        val maxH = if (height > 0) height.toFloat() else resources.displayMetrics.heightPixels.toFloat()

        val oldX = cursorX
        val oldY = cursorY
        val nextX = clamp(cursorX + dx, 16f, maxW - 16f)
        val nextY = clamp(cursorY + dy, 16f, maxH - 16f)

        cursorX = nextX
        cursorY = nextY

        if (isHolding && targetView != null) {
            val steps = 4
            val baseTime = SystemClock.uptimeMillis()
            for (i in 1..steps) {
                val t = i.toFloat() / steps.toFloat()
                val stepX = oldX + (nextX - oldX) * t
                val jitterY = if (dy == 0f) (Random.nextFloat() - 0.5f) * 2.4f else 0f
                val stepY = clamp(oldY + (nextY - oldY) * t + jitterY, 16f, maxH - 16f)
                val evTime = baseTime + i * 8L
                val ev = MotionEvent.obtain(
                    dragDownTime,
                    evTime,
                    MotionEvent.ACTION_MOVE,
                    stepX,
                    stepY,
                    0
                )
                targetView.dispatchTouchEvent(ev)
                ev.recycle()
            }
        }
        invalidate()
    }

    fun onOkPressed(targetView: View?) {
        if (!isActive || targetView == null) return

        if (mode == CursorMode.DRAG_SLIDER) {
            if (!isHolding) {
                startHold(targetView)
            } else {
                releaseHold(targetView, cancel = false)
            }
        } else {
            performRealClick(targetView)
        }
    }

    fun cancelHoldIfNeeded(targetView: View?): Boolean {
        if (isHolding && targetView != null) {
            releaseHold(targetView, cancel = true)
            return true
        }
        return false
    }

    private fun startHold(targetView: View) {
        dragDownTime = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(
            dragDownTime,
            dragDownTime,
            MotionEvent.ACTION_DOWN,
            cursorX,
            cursorY,
            0
        )
        targetView.dispatchTouchEvent(down)
        down.recycle()
        isHolding = true
        invalidate()
    }

    private fun releaseHold(targetView: View, cancel: Boolean) {
        val now = SystemClock.uptimeMillis()
        val action = if (cancel) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP
        val up = MotionEvent.obtain(
            dragDownTime,
            now,
            action,
            cursorX,
            cursorY,
            0
        )
        targetView.dispatchTouchEvent(up)
        up.recycle()
        isHolding = false
        invalidate()
    }

    private fun performRealClick(targetView: View) {
        val downTime = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, cursorX, cursorY, 0)
        targetView.dispatchTouchEvent(down)
        down.recycle()

        val clickX = cursorX
        val clickY = cursorY
        uiHandler.postDelayed({
            val upTime = SystemClock.uptimeMillis()
            val up = MotionEvent.obtain(downTime, upTime, MotionEvent.ACTION_UP, clickX, clickY, 0)
            targetView.dispatchTouchEvent(up)
            up.recycle()
        }, 65L)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!isActive) return

        val w = width.toFloat()
        val barWidth = min(w * 0.84f, 1180f)
        val left = (w - barWidth) / 2f
        bannerRect.set(left, 20f, left + barWidth, 110f)
        canvas.drawRoundRect(bannerRect, 14f, 14f, bannerBgPaint)
        canvas.drawRoundRect(bannerRect, 14f, 14f, bannerStrokePaint)

        val title = when {
            isHolding -> "【拖拽中】方向键左右对齐缺口 · 再按【确认】松手提交 · 【返回】取消"
            mode == CursorMode.DRAG_SLIDER ->
                (if (customHint.isNotEmpty()) "$customHint  |  " else "滑块拖拽模式  |  ") +
                    "移动至滑块按【确认】抓住 · 【菜单】切点选"
            else -> "点选点击模式  |  方向键移动光标 · 按【确认】点击 · 【菜单】切滑块拖拽"
        }
        canvas.drawText(title, w / 2f, 56f, textPaint)
        canvas.drawText("提示：短按方向键精细微调，长按自动加速 · 按【返回】退出虚拟光标", w / 2f, 92f, subTextPaint)

        val primaryColor = if (isHolding) Color.parseColor("#FE2C55") else Color.parseColor("#00F2EA")
        val radius = if (isHolding) 26f else 20f

        fillPaint.color = if (isHolding) Color.argb(110, 254, 44, 85) else Color.argb(75, 0, 242, 234)
        canvas.drawCircle(cursorX, cursorY, radius, fillPaint)

        ringPaint.color = Color.WHITE
        ringPaint.strokeWidth = 8f
        canvas.drawCircle(cursorX, cursorY, radius, ringPaint)

        ringPaint.color = primaryColor
        ringPaint.strokeWidth = 4.5f
        canvas.drawCircle(cursorX, cursorY, radius, ringPaint)

        fillPaint.color = Color.WHITE
        canvas.drawCircle(cursorX, cursorY, 4.5f, fillPaint)
    }

    private fun clamp(value: Float, minVal: Float, maxVal: Float): Float {
        return max(minVal, min(maxVal, value))
    }
}
