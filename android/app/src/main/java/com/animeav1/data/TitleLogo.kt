package com.animeav1.data

import org.json.JSONObject

/**
 * Mitad PURA de los logos de título (el nombre de la serie con su tipografía, como en Stremio).
 *
 * El sitio da el id de MyAnimeList de cada serie (`malId`). Los logos los sirve metahub —la
 * infraestructura de imágenes de Stremio— por id de IMDb, así que hace falta un paso intermedio:
 * ARM (arm.haglund.dev), que traduce ids entre bases de datos de anime (sobre la tabla pública
 * Fribb/anime-lists). Medido el 2026-11-28 sobre el catálogo del sitio: 18/20 de Recientes y 19/20
 * de Mejor valorados tienen logo.
 */
object TitleLogo {

    private val IMDB_ID = Regex("^tt\\d{5,10}$")

    fun armUrl(malId: Int): String = "https://arm.haglund.dev/api/v2/ids?source=myanimelist&id=$malId"

    /**
     * El id de IMDb de una respuesta de ARM, o null si no tiene. Se valida la forma (`tt` + dígitos)
     * porque va dentro de una URL: un valor raro no puede acabar pidiendo otra ruta.
     */
    fun imdbFromArm(json: String): String? {
        val o = runCatching { JSONObject(json) }.getOrNull() ?: return null
        if (o.isNull("imdb")) return null
        return o.optString("imdb").trim().takeIf { IMDB_ID.matches(it) }
    }

    /** PNG transparente de 800×310. Si no hay logo, metahub redirige a un 404: la carga falla. */
    fun logoUrl(imdbId: String): String = "https://images.metahub.space/logo/medium/$imdbId/img"
}
