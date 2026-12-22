package com.example.AttendanceApp

import android.animation.ValueAnimator
import android.content.Context
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.ScrollView
import android.widget.TextView

class PullRefreshScrollView(context: Context) : ScrollView(context) {
    var indicator: TextView? = null
    var onRefresh: (() -> Unit)? = null

    private val density = context.resources.displayMetrics.density
    private val maxPullPx = (80 * density).toInt()
    private val thresholdPx = (56 * density).toInt()
    private val holdPx = (40 * density).toInt()
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    private var startY = 0f
    private var pulling = false
    private var refreshing = false
    private var currentHeight = 0

    // Tracks the pull gesture
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                startY = ev.rawY
                pulling = false
            }
            MotionEvent.ACTION_MOVE -> {
                if (scrollY > 0) startY = ev.rawY
                val dy = ev.rawY - startY
                if (!pulling && !refreshing && scrollY == 0 && dy > touchSlop) {
                    pulling = true
                    val cancel = MotionEvent.obtain(ev)
                    cancel.action = MotionEvent.ACTION_CANCEL
                    super.dispatchTouchEvent(cancel)
                    cancel.recycle()
                }
                if (pulling) {
                    val pull = ((dy - touchSlop) * 0.5f).toInt().coerceIn(0, maxPullPx)
                    setIndicator(pull, if (pull >= thresholdPx) "Release to sync" else "↓ Pull to sync")
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (pulling) {
                    pulling = false
                    if (currentHeight >= thresholdPx) {
                        refreshing = true
                        animateIndicatorTo(holdPx, "Syncing…")
                        onRefresh?.invoke()
                    } else {
                        animateIndicatorTo(0, null)
                    }
                    return true
                }
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    // Hides the indicator after a sync
    fun finishRefresh() {
        if (!refreshing) return
        refreshing = false
        animateIndicatorTo(0, null)
    }

    // Sets the indicator height and text
    private fun setIndicator(height: Int, text: String?) {
        val v = indicator ?: return
        currentHeight = height
        if (text != null) v.text = text
        v.layoutParams = v.layoutParams.apply { this.height = height }
        v.alpha = (height.toFloat() / thresholdPx).coerceIn(0f, 1f)
    }

    // Animates the indicator to a height
    private fun animateIndicatorTo(target: Int, text: String?) {
        if (text != null) indicator?.text = text
        ValueAnimator.ofInt(currentHeight, target).apply {
            duration = 180
            addUpdateListener { setIndicator(it.animatedValue as Int, null) }
            start()
        }
    }
}
