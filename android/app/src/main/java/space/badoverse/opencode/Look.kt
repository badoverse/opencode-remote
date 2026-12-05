package space.badoverse.opencode

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView

/** Colours for one theme. Every view is built in code, so this replaces a colour resource set. */
class Palette private constructor(
    val dark: Boolean,
    val bg: Int,
    val surface: Int,
    val surface2: Int,
    val border: Int,
    val text: Int,
    val muted: Int,
    val accent: Int,
    val onAccent: Int,
    val success: Int,
    val danger: Int,
) {
    val ripple: Int get() = if (dark) 0x33FFFFFF else 0x22000000

    companion object {
        val DARK = Palette(
            dark = true,
            bg = 0xFF0E1014.toInt(),
            surface = 0xFF171A21.toInt(),
            surface2 = 0xFF1F232C.toInt(),
            border = 0xFF2A2F3A.toInt(),
            text = 0xFFE8EAF0.toInt(),
            muted = 0xFF8D94A5.toInt(),
            accent = 0xFF60A5FA.toInt(),
            onAccent = 0xFF0B1220.toInt(),
            success = 0xFF3DD68C.toInt(),
            danger = 0xFFF87171.toInt(),
        )
        val LIGHT = Palette(
            dark = false,
            bg = 0xFFF5F6F8.toInt(),
            surface = 0xFFFFFFFF.toInt(),
            surface2 = 0xFFEEF0F4.toInt(),
            border = 0xFFE1E4EA.toInt(),
            text = 0xFF14171F.toInt(),
            muted = 0xFF5D6575.toInt(),
            accent = 0xFF2563EB.toInt(),
            onAccent = 0xFFFFFFFF.toInt(),
            success = 0xFF16A34A.toInt(),
            danger = 0xFFDC2626.toInt(),
        )
    }
}

object Look {
    const val PREF_DARK = "dark_mode"

    /** Explicit choice wins; until the user picks one, follow the system setting. */
    fun isDark(context: Context, prefs: SharedPreferences): Boolean {
        if (prefs.contains(PREF_DARK)) return prefs.getBoolean(PREF_DARK, true)
        val night = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        return night == Configuration.UI_MODE_NIGHT_YES
    }

    fun palette(dark: Boolean) = if (dark) Palette.DARK else Palette.LIGHT

    /**
     * Draw behind the system bars and pad [root] by their insets (and the keyboard's),
     * so layout is the same on Android 15's forced edge-to-edge and on older versions.
     */
    fun edgeToEdge(activity: Activity, root: View, p: Palette) {
        if (Build.VERSION.SDK_INT < 30) return
        val window = activity.window
        window.setDecorFitsSystemWindows(false)
        @Suppress("DEPRECATION")
        window.statusBarColor = Color.TRANSPARENT
        @Suppress("DEPRECATION")
        window.navigationBarColor = Color.TRANSPARENT
        val light = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
            WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        window.insetsController?.setSystemBarsAppearance(if (p.dark) 0 else light, light)

        val left = root.paddingLeft
        val top = root.paddingTop
        val right = root.paddingRight
        val bottom = root.paddingBottom
        root.setOnApplyWindowInsetsListener { v, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            val ime = insets.getInsets(WindowInsets.Type.ime())
            v.setPadding(
                left + bars.left,
                top + bars.top,
                right + bars.right,
                bottom + maxOf(bars.bottom, ime.bottom),
            )
            WindowInsets.CONSUMED
        }
        root.requestApplyInsets()
    }
}

// ---------------------------------------------------------------- view helpers

fun Context.dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

fun rounded(color: Int, radius: Float, stroke: Int? = null, strokeWidth: Int = 1): GradientDrawable =
    GradientDrawable().apply {
        setColor(color)
        cornerRadius = radius
        if (stroke != null) setStroke(strokeWidth, stroke)
    }

fun oval(color: Int): GradientDrawable =
    GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(color)
    }

/** Ripple clipped to a rounded shape; the mask is opaque so transparent buttons still ripple. */
fun withRipple(content: Drawable?, rippleColor: Int, radius: Float): RippleDrawable =
    RippleDrawable(ColorStateList.valueOf(rippleColor), content, rounded(Color.WHITE, radius))

/** Same colour at a lower alpha, for tinted badges. */
fun Int.alpha(fraction: Float): Int = (this and 0x00FFFFFF) or ((fraction * 255).toInt() shl 24)

fun Context.label(text: CharSequence, size: Float, color: Int, bold: Boolean = false): TextView =
    TextView(this).apply {
        this.text = text
        textSize = size
        setTextColor(color)
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

fun Context.sectionLabel(text: String, p: Palette): TextView =
    label(text.uppercase(), 12f, p.muted, bold = true).apply {
        letterSpacing = 0.08f
        setPadding(dp(4), dp(18), 0, dp(8))
    }

fun Context.iconButton(icon: Int, description: String, p: Palette, tint: Int = p.text, onClick: (View) -> Unit): ImageButton =
    ImageButton(this).apply {
        setImageResource(icon)
        imageTintList = ColorStateList.valueOf(tint)
        contentDescription = description
        background = RippleDrawable(ColorStateList.valueOf(p.ripple), null, null)
        val pad = dp(10)
        setPadding(pad, pad, pad, pad)
        layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
        setOnClickListener { onClick(it) }
        if (Build.VERSION.SDK_INT >= 26) tooltipText = description
    }

fun Context.primaryButton(text: String, p: Palette, icon: Int? = null, color: Int = p.accent, onClick: () -> Unit): TextView =
    TextView(this).apply {
        this.text = text
        textSize = 15f
        gravity = Gravity.CENTER
        setTextColor(if (color == p.accent) p.onAccent else Color.WHITE)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        background = withRipple(rounded(color, dp(14).toFloat()), p.ripple, dp(14).toFloat())
        setPadding(dp(20), dp(13), dp(20), dp(13))
        minHeight = dp(48)
        isClickable = true
        isFocusable = true
        if (icon != null) {
            val d = context.getDrawable(icon)!!.mutate()
            d.setTint(currentTextColor)
            d.setBounds(0, 0, dp(20), dp(20))
            setCompoundDrawablesRelative(d, null, null, null)
            compoundDrawablePadding = dp(8)
        }
        setOnClickListener { onClick() }
    }

fun Context.textButton(text: String, p: Palette, color: Int = p.accent, onClick: () -> Unit): TextView =
    TextView(this).apply {
        this.text = text
        textSize = 15f
        gravity = Gravity.CENTER
        setTextColor(color)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        background = withRipple(null, p.ripple, dp(14).toFloat())
        setPadding(dp(16), dp(12), dp(16), dp(12))
        minHeight = dp(48)
        isClickable = true
        isFocusable = true
        setOnClickListener { onClick() }
    }

fun Context.inputField(hint: String, p: Palette, type: Int = InputType.TYPE_CLASS_TEXT): EditText =
    EditText(this).apply {
        this.hint = hint
        inputType = type
        textSize = 16f
        setTextColor(p.text)
        setHintTextColor(p.muted)
        isSingleLine = true
        background = rounded(p.surface2, dp(12).toFloat(), p.border, dp(1))
        setPadding(dp(14), dp(12), dp(14), dp(12))
    }

/** Password box with a show/hide toggle. Visible by default: generated passwords are long. */
fun Context.passwordField(hint: String, p: Palette): Pair<View, EditText> {
    val box = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = rounded(p.surface2, dp(12).toFloat(), p.border, dp(1))
        setPadding(0, 0, dp(4), 0)
    }
    val visible = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
    val hidden = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
    val input = EditText(this).apply {
        this.hint = hint
        inputType = visible
        typeface = Typeface.MONOSPACE
        textSize = 16f
        setTextColor(p.text)
        setHintTextColor(p.muted)
        isSingleLine = true
        background = null
        setPadding(dp(14), dp(12), dp(8), dp(12))
    }
    box.addView(input, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    lateinit var toggle: ImageButton
    toggle = iconButton(R.drawable.ic_visibility_off, getString(R.string.hide_password), p, p.muted) {
        val show = input.inputType == hidden
        val selection = input.selectionEnd
        input.inputType = if (show) visible else hidden
        input.typeface = Typeface.MONOSPACE
        input.setSelection(selection.coerceAtMost(input.text.length))
        toggle.setImageResource(if (show) R.drawable.ic_visibility_off else R.drawable.ic_visibility)
        toggle.contentDescription = getString(if (show) R.string.hide_password else R.string.show_password)
    }
    box.addView(toggle)
    return box to input
}

/**
 * A rounded dialog in the app's palette. [onPositive] returns true to close the
 * dialog, or false to keep it open (for example to show a validation error).
 */
fun Activity.sheet(
    p: Palette,
    title: String,
    message: CharSequence? = null,
    content: View? = null,
    positive: String,
    negative: String? = getString(android.R.string.cancel),
    danger: Boolean = false,
    onPositive: () -> Boolean,
): Dialog {
    val dialog = Dialog(this)
    dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
    val box = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(p.surface, dp(24).toFloat(), p.border)
        setPadding(dp(24), dp(22), dp(24), dp(14))
    }
    box.addView(label(title, 19f, p.text, bold = true))
    if (message != null) {
        box.addView(label(message, 14f, p.muted).apply {
            setPadding(0, dp(6), 0, 0)
            setLineSpacing(0f, 1.15f)
        })
    }
    if (content != null) {
        box.addView(content, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(16)
        })
    }
    val buttons = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.END or Gravity.CENTER_VERTICAL
        setPadding(0, dp(18), 0, 0)
    }
    if (negative != null) buttons.addView(textButton(negative, p, p.muted) { dialog.dismiss() })
    buttons.addView(
        primaryButton(positive, p, color = if (danger) p.danger else p.accent) {
            if (onPositive()) dialog.dismiss()
        },
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginStart = dp(8)
        },
    )
    box.addView(buttons)
    dialog.setContentView(box)
    dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
    dialog.show()
    val width = minOf(resources.displayMetrics.widthPixels - dp(32), dp(440))
    dialog.window?.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT)
    return dialog
}
