package com.souleven.nothingos.ui

import android.content.Context
import android.graphics.Typeface
import androidx.core.content.res.ResourcesCompat
import com.souleven.nothingos.R

internal object Fonts {

    private val cache = HashMap<Int, Typeface>()

    fun display(context: Context): Typeface = load(context, R.font.space_grotesk_medium)

    fun body(context: Context): Typeface = load(context, R.font.inter_regular)

    fun mono(context: Context): Typeface = load(context, R.font.jetbrains_mono_regular)

    private fun load(context: Context, fontRes: Int): Typeface =
        cache.getOrPut(fontRes) { ResourcesCompat.getFont(context, fontRes) ?: Typeface.DEFAULT }
}
