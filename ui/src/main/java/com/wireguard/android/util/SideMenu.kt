/*
 * SPDX-License-Identifier: Apache-2.0
 */
package com.wireguard.android.util

import android.app.Activity
import android.app.Dialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.wireguard.android.R
import com.wireguard.android.activity.SettingsActivity

/** The hamburger menu: a half-screen panel in the app's colours over a blurred screen. */
object SideMenu {
    fun show(activity: Activity) {
        val density = activity.resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()
        val screen = activity.window.decorView
        val bars = ViewCompat.getRootWindowInsets(screen)?.getInsets(WindowInsetsCompat.Type.systemBars())
        val dialog = Dialog(activity, android.R.style.Theme_Translucent_NoTitleBar)

        val panel = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.parseColor("#2A1013"), Color.parseColor("#0D0A0B"), Color.BLACK)
            )
            setPadding(0, (bars?.top ?: 0) + dp(20), 0, bars?.bottom ?: 0)
            isClickable = true
            elevation = dp(16).toFloat()
        }

        fun text(value: CharSequence, size: Float) = TextView(activity).apply {
            text = value
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            setPadding(dp(20), 0, dp(20), 0)
        }

        fun line() = View(activity).apply { setBackgroundColor(Color.parseColor("#E50914")) }

        fun item(label: Int, action: () -> Unit) {
            val row = text(activity.getString(label), 16f).apply {
                val ripple = TypedValue()
                activity.theme.resolveAttribute(android.R.attr.selectableItemBackground, ripple, true)
                setBackgroundResource(ripple.resourceId)
                setPadding(dp(20), 0, dp(20), 0)
                setOnClickListener {
                    dialog.dismiss()
                    action()
                }
            }
            panel.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, dp(56)))
        }

        panel.addView(text(activity.getString(R.string.app_name), 22f), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        panel.addView(line(), LinearLayout.LayoutParams(MATCH_PARENT, dp(2)).apply { setMargins(0, dp(16), 0, dp(8)) })
        item(R.string.subscription_title) { SubscriptionUi.showDialog(activity) }
        item(R.string.menu_real_delay) { RealDelay.test(activity) }
        item(R.string.settings) { activity.startActivity(Intent(activity, SettingsActivity::class.java)) }

        val root = FrameLayout(activity).apply {
            // The button is on the left in both languages, so the panel is too.
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            blurred(screen)?.let { image ->
                addView(ImageView(activity).apply {
                    scaleType = ImageView.ScaleType.FIT_XY
                    setImageBitmap(image)
                }, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            }
            addView(View(activity).apply {
                setBackgroundColor(Color.parseColor("#80000000"))
                setOnClickListener { dialog.dismiss() }
            }, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            panel.layoutDirection = screen.layoutDirection
            val width = minOf(maxOf(screen.width / 2, dp(220)), dp(320))
            addView(panel, FrameLayout.LayoutParams(width, MATCH_PARENT, Gravity.LEFT))
            panel.translationX = -width.toFloat()
        }

        dialog.setContentView(root)
        dialog.window?.apply {
            setLayout(MATCH_PARENT, MATCH_PARENT)
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            WindowCompat.setDecorFitsSystemWindows(this, false)
        }
        dialog.show()
        panel.animate().translationX(0f).setDuration(220).start()
    }

    // A small copy of the screen, box-blurred and stretched back: works on every Android version.
    private fun blurred(view: View): Bitmap? {
        val width = view.width / 8
        val height = view.height / 8
        if (width <= 0 || height <= 0) return null
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).apply {
            scale(1f / 8, 1f / 8)
            drawColor(Color.BLACK)
            view.draw(this)
        }
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        val output = IntArray(pixels.size)
        repeat(2) {
            for (y in 0 until height) for (x in 0 until width) {
                var red = 0
                var green = 0
                var blue = 0
                for (dy in -2..2) for (dx in -2..2) {
                    val pixel = pixels[(y + dy).coerceIn(0, height - 1) * width + (x + dx).coerceIn(0, width - 1)]
                    red += Color.red(pixel)
                    green += Color.green(pixel)
                    blue += Color.blue(pixel)
                }
                output[y * width + x] = Color.rgb(red / 25, green / 25, blue / 25)
            }
            output.copyInto(pixels)
        }
        bitmap.setPixels(pixels, 0, width, 0, 0, width, height)
        return bitmap
    }
}
