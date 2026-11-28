package com.animeav1.data

/**
 * Mitad PURA de la fila "Seguir viendo" del launcher de Android TV (Watch Next): dado lo que hay en
 * *Continuar viendo* y lo que la app ya tiene publicado, qué insertar, actualizar y borrar.
 *
 * Cada fila se identifica por `perfil/serie` ([key]), que es también lo que lleva el intent de la
 * tarjeta: la app no publica más que eso, y `WatchNextActivity` lo comprueba contra la base de datos.
 */
object WatchNextPlan {

    /** Filas como mucho: el launcher enseña unas pocas y el resto sería ruido. */
    const val MAX = 10

    /** Una fila ya publicada por esta app. `browsable = false`: el usuario la quitó del launcher. */
    data class Existing(val key: String, val programId: Long, val browsable: Boolean)

    data class Plan(
        val insert: List<String>,
        val update: List<Pair<String, Long>>,
        val delete: List<Long>
    )

    fun key(profileId: Long, slug: String): String = "$profileId/$slug"

    /** Lee una [key]; null si no tiene la forma `número/slug`. */
    fun parse(key: String): Pair<Long, String>? {
        val slash = key.indexOf('/')
        if (slash <= 0 || slash == key.lastIndex) return null
        val profile = key.substring(0, slash).toLongOrNull() ?: return null
        return profile to key.substring(slash + 1)
    }

    /**
     * @param current claves de *Continuar viendo* del perfil activo, de más a menos reciente.
     *
     * ⚠️ Una fila que el usuario quitó del launcher (`browsable = false`) NO se vuelve a poner ni se
     * actualiza mientras la serie siga en *Continuar viendo*: lo contrario sería ignorar lo que acaba
     * de pedir. Se borra cuando la serie sale de la lista, así que si vuelve más adelante es nueva.
     */
    fun plan(current: List<String>, existing: List<Existing>): Plan {
        val wanted = current.distinct().take(MAX)
        val byKey = LinkedHashMap<String, Existing>()
        val delete = mutableListOf<Long>()
        for (e in existing) {
            if (e.key !in wanted || byKey.containsKey(e.key)) delete += e.programId else byKey[e.key] = e
        }
        val insert = wanted.filter { it !in byKey }
        val update = wanted.mapNotNull { k -> byKey[k]?.takeIf { it.browsable }?.let { k to it.programId } }
        return Plan(insert, update, delete)
    }
}
