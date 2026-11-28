package com.animeav1.ui.player

/**
 * Mitad PURA de cómo se presenta una fuente en el panel de servidores: qué le dice al usuario, no
 * qué tecnología usa. Antes cada fila decía "HLS Stream" o "MP4 directo", que no ayuda a elegir; ahora
 * la línea principal es la CALIDAD y si se verá bien en ESTA tele, y la segunda el proveedor (que es
 * lo que se busca cuando uno ya sabe cuál le va mejor) y si ha fallado hace poco.
 *
 * Los datos salen de lo medido (ver CLAUDE.md, "Resolución de servidores"):
 * - Byse: 1080p H.264 de 8 bits, la mejor calidad del sitio y decodificable en cualquier tele.
 * - Voe: 720p H.264 de 8 bits, lo que mejor decodifica cualquier aparato.
 * - MP4Upload y HLS (Zilla): 1080p **AV1** de 10 bits; sin AV1 por hardware va a tirones.
 * - YourUpload: H.264 **High 10**, que muchos decodificadores de TV no soportan.
 *
 * ⚠️ Nada de "Rápido": la velocidad de un proveedor cambia de un momento a otro (ver MP4Upload) y
 * prometerla sería mentir. Lo que sí se sabe es si ha fallado hace poco, y eso se dice.
 */
data class ServerLabel(val title: String, val detail: String) {

    companion object {
        private const val AV1_WARNING = "Puede ir a tirones en esta tele"

        fun of(server: String, url: String, hardwareAv1: Boolean, failedRecently: Boolean): ServerLabel {
            val key = (server + " " + url).lowercase()
            val title = when {
                "byse" in key -> "1080p · Mejor calidad"
                "voe" in key -> "720p · Funciona en cualquier tele"
                "mp4upload" in key || "zilla" in key || server.equals("HLS", ignoreCase = true) ->
                    if (hardwareAv1) "1080p" else "1080p · $AV1_WARNING"
                "yourupload" in key -> "Puede no verse en esta tele"
                else -> "Calidad desconocida"
            }
            val name = server.replaceFirstChar { it.uppercase() }
            return ServerLabel(title, if (failedRecently) "$name · No respondió hace poco" else name)
        }
    }
}
