package com.animeav1.ui.profile

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.animeav1.BuildConfig
import com.animeav1.R
import com.animeav1.ui.NavRail
import com.animeav1.data.PlaybackSettings
import com.animeav1.data.model.AudioTrack
import com.animeav1.data.LocalRepository
import com.animeav1.data.ProfileManager
import com.animeav1.data.local.AppDatabase
import com.animeav1.ui.backup.BackupActivity
import com.animeav1.ui.update.UpdateSettingsActivity
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Ajustes del perfil activo. Se abre desde el avatar de la barra global.
 *
 * Concentra lo que antes estaba repartido: el nombre del perfil y el botón "Copia" vivían en la
 * cabecera de Mi Lista, donde eran dos acciones de la app metidas en una fila cuyo trabajo es elegir
 * sub-lista (y que en un mando había que cruzar para llegar a ellas).
 */
class ProfileSettingsActivity : AppCompatActivity() {

    private lateinit var rail: NavRail

    private val playback by lazy { PlaybackSettings(applicationContext) }

    /**
     * Ajustes de reproducción: cada fila enseña su valor y CENTRO lo alterna. Sin preferencia
     * guardada el audio se enseña como "Subtitulado", que es lo que hace el reproductor (la primera
     * pista del sitio).
     */
    private fun setupPlaybackSettings() {
        val audio = findViewById<TextView>(R.id.settings_audio)
        val autoplay = findViewById<TextView>(R.id.settings_autoplay)
        fun render() {
            audio.text = getString(R.string.settings_audio, getString(
                if (playback.defaultAudio == AudioTrack.DUB) R.string.settings_audio_dub else R.string.settings_audio_sub))
            autoplay.text = getString(R.string.settings_autoplay, getString(
                if (playback.autoplayNext) R.string.settings_yes else R.string.settings_no))
        }
        audio.setOnClickListener {
            playback.defaultAudio = if (playback.defaultAudio == AudioTrack.DUB) AudioTrack.SUB else AudioTrack.DUB
            render()
        }
        autoplay.setOnClickListener {
            playback.autoplayNext = !playback.autoplayNext
            render()
        }
        render()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_profile_settings)
        // La barra lateral también aquí (ver NavRail). "Ajustes" (y el avatar) es esta pantalla: va
        // marcado, y pulsarlo vuelve a la primera opción en vez de apilar otros ajustes.
        rail = NavRail(
            activity = this,
            lifecycleOwner = this,
            contentId = R.id.settings_content,
            entryItem = { it.settings },
            onSection = { NavRail.openMainSection(this, it) },
            onSettings = { findViewById<View>(R.id.settings_profiles).requestFocus() }
        )
        rail.settings.isSelected = true

        val avatar = findViewById<TextView>(R.id.settings_avatar)
        val name   = findViewById<TextView>(R.id.settings_name)

        findViewById<TextView>(R.id.settings_profiles).setOnClickListener {
            startActivity(Intent(this, ProfilesActivity::class.java))
        }
        findViewById<TextView>(R.id.settings_backup).setOnClickListener {
            startActivity(Intent(this, BackupActivity::class.java))
        }
        findViewById<TextView>(R.id.settings_updates).setOnClickListener {
            startActivity(Intent(this, UpdateSettingsActivity::class.java))
        }
        setupPlaybackSettings()
        findViewById<TextView>(R.id.settings_version).text =
            getString(R.string.settings_version, BuildConfig.VERSION_NAME)

        // ⚠️ Resolver el perfil aquí también, como hacen MainActivity y ProfilesActivity:
        // `ProfileManager.init()` solo restaura el **id** de SharedPreferences, así que tras una
        // muerte de proceso el nombre arranca en "" y el color en 0. Esta pantalla puede ser la
        // primera en recrearse (es la de arriba de la tarea), y sin esto mostraba "—" con un círculo
        // del color del índice 0 — mintiendo sobre quién es el perfil activo.
        lifecycleScope.launch {
            if (ProfileManager.activeName.value.isBlank()) {
                ProfileManager.setActive(LocalRepository(AppDatabase.get(applicationContext)).ensureActiveProfile())
            }
        }

        // Se colecciona en vez de leerse una vez: al volver de gestionar perfiles el nombre, el color
        // o el perfil activo pueden ser otros, y esta pantalla sigue viva por debajo. Los dos juntos:
        // el color es tan observable como el nombre (ver ProfileManager.activeColorIndex).
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                ProfileManager.activeName
                    .combine(ProfileManager.activeColorIndex) { n, c -> n to c }
                    .collectLatest { (active, color) ->
                        name.text = active.ifBlank { "—" }
                        ProfileAvatars.paint(avatar, active, color)
                    }
            }
        }
    }

    /**
     * ⚠️ El foco inicial se pide desde aquí y no con `android:focusedByDefault`: los dos botones son
     * hijos directos y ya están medidos al llegar a `onStart`, así que basta un requestFocus — no hace
     * falta el baile del `OnGlobalLayoutListener` que sí necesitan las filas que se llenan desde un
     * Flow (ver `HomeFragment`).
     */
    override fun onStart() {
        super.onStart()
        if (currentFocus == null) findViewById<TextView>(R.id.settings_profiles).requestFocus()
    }

    override fun onDestroy() {
        rail.release()
        super.onDestroy()
    }
}
