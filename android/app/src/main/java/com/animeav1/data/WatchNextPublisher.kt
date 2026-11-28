package com.animeav1.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.tvprovider.media.tv.TvContractCompat
import androidx.tvprovider.media.tv.WatchNextProgram
import com.animeav1.data.local.ContinueItem
import com.animeav1.ui.WatchNextActivity
import com.animeav1.ui.home.ContinueText

/**
 * Publica *Continuar viendo* en la fila "Seguir viendo" del launcher de Android TV (Watch Next), como
 * hace Netflix: el usuario reanuda desde la pantalla de inicio sin abrir la app.
 *
 * Qué insertar/actualizar/borrar lo decide [WatchNextPlan] (mitad pura, con tests); aquí solo se habla
 * con el proveedor. Solo API 26+ (Watch Next no existe antes) y sin permisos: una app puede escribir
 * sus propias filas. El proveedor solo devuelve las filas de ESTA app.
 *
 * ⚠️ Todo va en `runCatching`: en un aparato sin el proveedor de TV (o con uno que falle) la app
 * sigue igual; la fila del launcher es un extra, nunca un motivo para que algo deje de funcionar.
 */
object WatchNextPublisher {

    private val PROJECTION = arrayOf(
        TvContractCompat.WatchNextPrograms._ID,
        TvContractCompat.WatchNextPrograms.COLUMN_INTERNAL_PROVIDER_ID,
        TvContractCompat.WatchNextPrograms.COLUMN_BROWSABLE
    )

    fun isSupported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O

    fun sync(context: Context, profileId: Long, items: List<ContinueItem>) {
        if (!isSupported()) return
        runCatching {
            val resolver = context.contentResolver
            val byKey = items.associateBy { WatchNextPlan.key(profileId, it.slug) }
            val plan = WatchNextPlan.plan(items.map { WatchNextPlan.key(profileId, it.slug) }, existing(context))
            plan.delete.forEach { id ->
                resolver.delete(TvContractCompat.buildWatchNextProgramUri(id), null, null)
            }
            plan.update.forEach { (key, id) ->
                val item = byKey[key] ?: return@forEach
                resolver.update(
                    TvContractCompat.buildWatchNextProgramUri(id),
                    program(context, profileId, item).toContentValues(), null, null
                )
            }
            plan.insert.forEach { key ->
                val item = byKey[key] ?: return@forEach
                resolver.insert(
                    TvContractCompat.WatchNextPrograms.CONTENT_URI,
                    program(context, profileId, item).toContentValues()
                )
            }
            Log.d(TAG, "sync: ${plan.insert.size} nuevas, ${plan.update.size} actualizadas, ${plan.delete.size} borradas")
        }.onFailure { Log.w(TAG, "No se pudo publicar en Seguir viendo", it) }
    }

    private const val TAG = "WatchNext"

    private fun existing(context: Context): List<WatchNextPlan.Existing> {
        val out = mutableListOf<WatchNextPlan.Existing>()
        context.contentResolver.query(
            TvContractCompat.WatchNextPrograms.CONTENT_URI, PROJECTION, null, null, null
        )?.use { c ->
            while (c.moveToNext()) {
                val key = c.getString(1) ?: continue
                out += WatchNextPlan.Existing(key, c.getLong(0), c.getInt(2) != 0)
            }
        }
        return out
    }

    private fun program(context: Context, profileId: Long, item: ContinueItem): WatchNextProgram {
        val thumb = AnimeImages.episodeThumbFromCover(item.coverUrl, item.episodeNumber)
        val left = ContinueText.minutesLeft(item.positionMs, item.durationMs)
        return WatchNextProgram.Builder()
            .setType(TvContractCompat.WatchNextPrograms.TYPE_TV_EPISODE)
            .setWatchNextType(TvContractCompat.WatchNextPrograms.WATCH_NEXT_TYPE_CONTINUE)
            .setLastEngagementTimeUtcMillis(item.updatedAt)
            .setTitle(item.title)
            .setEpisodeNumber(item.episodeNumber)
            .setEpisodeTitle(if (left != null) "Episodio ${item.episodeNumber} · quedan $left min"
                             else "Episodio ${item.episodeNumber}")
            .setPosterArtUri(Uri.parse(thumb.ifBlank { item.coverUrl }))
            .setPosterArtAspectRatio(TvContractCompat.PreviewProgramColumns.ASPECT_RATIO_16_9)
            .setLastPlaybackPositionMillis(item.positionMs.toInt())
            .setDurationMillis(item.durationMs.toInt())
            .setInternalProviderId(WatchNextPlan.key(profileId, item.slug))
            .setIntent(
                Intent(context, WatchNextActivity::class.java)
                    .setData(WatchNextActivity.uriFor(profileId, item.slug))
            )
            .build()
    }
}
