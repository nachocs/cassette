/*
 * Cassette: base común de las pantallas de etiquetas (a pantalla completa, tema oscuro).
 *
 * This program is free software; you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 2 of the License, or
 * (at your option) any later version.
 */
package org.videolan.vlc.tags

import android.app.Dialog
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.TextView
import androidx.fragment.app.DialogFragment

abstract class CassetteDialog : DialogFragment() {
    protected val accent = Color.parseColor("#FF8800")
    protected val bgColor = Color.parseColor("#1E2A38")
    protected val cardColor = Color.parseColor("#26364A")
    protected val dim = Color.parseColor("#99FFFFFF")

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val dialog = Dialog(requireContext(), android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setContentView(buildView())
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        return dialog
    }

    abstract fun buildView(): View

    protected fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    protected fun header(title: String): LinearLayout {
        val ctx = requireContext()
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(16), dp(8), dp(8))
            addView(TextView(ctx).apply {
                text = title
                setTextColor(accent)
                textSize = 20f
                setTypeface(typeface, Typeface.BOLD)
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(Button(ctx, null, android.R.attr.borderlessButtonStyle).apply {
                text = "✕"
                textSize = 20f
                setTextColor(Color.WHITE)
                setOnClickListener { dismiss() }
            })
        }
    }

    protected fun label(text: String, size: Float = 14f, color: Int = Color.WHITE, bold: Boolean = false) = TextView(requireContext()).apply {
        this.text = text
        textSize = size
        setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    protected fun button(text: String, primary: Boolean = false, onClick: () -> Unit) = Button(requireContext()).apply {
        this.text = text
        isAllCaps = false
        setTextColor(if (primary) Color.BLACK else Color.WHITE)
        backgroundTintList = ColorStateList.valueOf(if (primary) accent else cardColor)
        setOnClickListener { onClick() }
    }

    protected fun checkBox(text: String, checked: Boolean) = CheckBox(requireContext()).apply {
        this.text = text
        isChecked = checked
        setTextColor(Color.WHITE)
        buttonTintList = ColorStateList.valueOf(accent)
    }

    protected fun matchWrap() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
}
