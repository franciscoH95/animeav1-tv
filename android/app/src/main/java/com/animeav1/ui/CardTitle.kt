package com.animeav1.ui

import android.text.TextUtils
import android.widget.TextView
import com.animeav1.R

/**
 * Título completo de una tarjeta mientras está enfocada: si se ha cortado ("Re:Zero kara Haji…"),
 * pasa a una sola línea que se desplaza; al perder el foco vuelve a como estaba.
 *
 * ⚠️ La ALTURA del título se fija antes de pasar a una línea: con el alto natural de una línea la
 * tarjeta encogería y la fila daría un salto en cada pulsación (las tarjetas reservan dos líneas
 * con `minLines` justo para lo contrario). Solo actúa si el texto está cortado de verdad —se le
 * pregunta al `Layout`—: un título que cabe no tiene por qué moverse.
 *
 * Lo llaman los focus listeners de TODAS las tarjetas con título; una sola implementación, para
 * que no diverjan.
 */
fun TextView.showFullTitleWhileFocused(focused: Boolean) {
    if (focused) {
        val l = layout ?: return
        val truncated = l.lineCount > 0 && l.getEllipsisCount(l.lineCount - 1) > 0
        if (!truncated || getTag(R.id.tag_full_title) != null) return
        setTag(R.id.tag_full_title, intArrayOf(minLines, maxLines, layoutParams.height))
        val h = height
        layoutParams = layoutParams.apply { height = h }
        setSingleLine(true)
        ellipsize = TextUtils.TruncateAt.MARQUEE
        marqueeRepeatLimit = -1
        isSelected = true
    } else {
        val saved = getTag(R.id.tag_full_title) as? IntArray ?: return
        setTag(R.id.tag_full_title, null)
        isSelected = false
        setSingleLine(false)
        minLines = saved[0]
        maxLines = saved[1]
        ellipsize = TextUtils.TruncateAt.END
        layoutParams = layoutParams.apply { height = saved[2] }
    }
}

/** Para las vistas recicladas: un título que se quedó en una línea vuelve a su forma antes del bind. */
fun TextView.resetFullTitle() = showFullTitleWhileFocused(false)

