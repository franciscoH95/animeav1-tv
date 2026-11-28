package com.animeav1.ui

import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.graphics.drawable.PaintDrawable
import android.graphics.drawable.ShapeDrawable
import android.graphics.drawable.shapes.RectShape

/**
 * Degradados que se funden sin que se note dónde acaban.
 *
 * Un `<gradient>` de XML admite tres colores y los une con rectas: en el color del centro hay un
 * "codo" visible y, en una TV grande, el borde donde llega a transparente se ve como una línea. Aquí
 * la opacidad sigue una curva **smoothstep** (pendiente cero en los dos extremos) muestreada en
 * muchas paradas, así que no hay ni codo ni borde.
 *
 * La curva ([alphaAt]) es la mitad PURA y lleva test JVM; [drawable] solo la pinta.
 */
object SoftGradient {

    /** Lado del que sale el degradado (donde es más opaco). */
    enum class From { LEFT, BOTTOM }

    private const val STOPS = 16

    /**
     * Opacidad en la posición [t] (0 = el lado opaco, 1 = el opuesto): [maxAlpha] hasta [hold], baja
     * con smoothstep y es 0 a partir de [reach] (fracciones del tamaño). [hold] deja una meseta
     * opaca: lo que hace falta debajo de un texto que se tiene que leer sobre cualquier imagen.
     */
    fun alphaAt(t: Float, maxAlpha: Float, reach: Float, hold: Float = 0f): Float {
        if (reach <= hold) return if (t < reach) maxAlpha else 0f
        val x = ((t - hold) / (reach - hold)).coerceIn(0f, 1f)
        val smooth = x * x * (3f - 2f * x)
        return maxAlpha * (1f - smooth)
    }

    /** [color] (se ignora su alfa) con la opacidad de [alphaAt], saliendo de [from]. */
    fun drawable(color: Int, from: From, maxAlpha: Float, reach: Float = 1f, hold: Float = 0f): Drawable {
        val positions = FloatArray(STOPS) { it / (STOPS - 1f) }
        val colors = IntArray(STOPS) {
            val a = (alphaAt(positions[it], maxAlpha, reach, hold) * 255f).toInt().coerceIn(0, 255)
            Color.argb(a, Color.red(color), Color.green(color), Color.blue(color))
        }
        return PaintDrawable().apply {
            shape = RectShape()
            shaderFactory = object : ShapeDrawable.ShaderFactory() {
                override fun resize(width: Int, height: Int): Shader = when (from) {
                    From.LEFT -> LinearGradient(0f, 0f, width.toFloat(), 0f, colors, positions, Shader.TileMode.CLAMP)
                    From.BOTTOM -> LinearGradient(0f, height.toFloat(), 0f, 0f, colors, positions, Shader.TileMode.CLAMP)
                }
            }
        }
    }
}
