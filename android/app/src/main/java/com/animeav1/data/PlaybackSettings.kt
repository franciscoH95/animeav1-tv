package com.animeav1.data

import android.content.Context
import com.animeav1.data.model.AudioTrack

/**
 * Ajustes de reproducción del APARATO (Ajustes → Reproducción), en SharedPreferences.
 *
 * Por aparato y no por perfil a propósito: por perfil haría falta una tabla nueva en Room, con su
 * migración, y ampliar el formato de copia de seguridad. Lo fino ya es por perfil: la elección de
 * cada serie (`series_prefs`) manda siempre sobre [defaultAudio] (ver `SourceSelector.pickDefault`).
 */
class PlaybackSettings(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Pista con la que arranca una serie que aún no tiene preferencia; null = la que el sitio pone primero. */
    var defaultAudio: AudioTrack?
        get() = AudioTrack.values().firstOrNull { it.name == prefs.getString(KEY_AUDIO, null) }
        set(value) { prefs.edit().putString(KEY_AUDIO, value?.name).apply() }

    /** Si al acabar un episodio el siguiente empieza solo tras la cuenta atrás. */
    var autoplayNext: Boolean
        get() = prefs.getBoolean(KEY_AUTOPLAY, true)
        set(value) { prefs.edit().putBoolean(KEY_AUTOPLAY, value).apply() }

    private companion object {
        const val PREFS = "playback_settings"
        const val KEY_AUDIO = "default_audio"
        const val KEY_AUTOPLAY = "autoplay_next"
    }
}
