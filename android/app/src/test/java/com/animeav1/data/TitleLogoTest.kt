package com.animeav1.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TitleLogoTest {

    // Respuesta real de arm.haglund.dev para Dandadan (MAL 57334), 2026-11-28.
    private val armDandadan = """{"anidb":18290,"anilist":171018,"animecountdown":2308514,""" +
        """"animenewsnetwork":null,"anime-planet":"dandadan","anisearch":18878,"imdb":"tt30217403",""" +
        """"kitsu":48269,"livechart":12428,"myanimelist":57334,"media":"TV","simkl":2308514,""" +
        """"themoviedb":240411,"themoviedb-season":1,"thetvdb":432832,"thetvdb-season":1}"""

    @Test fun `saca el id de IMDb de la respuesta de ARM`() {
        assertEquals("tt30217403", TitleLogo.imdbFromArm(armDandadan))
    }

    @Test fun `sin IMDb en la respuesta no hay id`() {
        assertNull(TitleLogo.imdbFromArm("""{"myanimelist":1,"imdb":null}"""))
        assertNull(TitleLogo.imdbFromArm("""{"myanimelist":1}"""))
    }

    @Test fun `un IMDb con otra forma se descarta en vez de meterlo en una URL`() {
        assertNull(TitleLogo.imdbFromArm("""{"imdb":"../../etc"}"""))
        assertNull(TitleLogo.imdbFromArm("""{"imdb":"tt"}"""))
    }

    @Test fun `una serie que ARM no conoce responde null y no tiene id`() {
        // Comprobado: ARM contesta 200 con el cuerpo `null` para un malId que no conoce.
        assertNull(TitleLogo.imdbFromArm("null"))
    }

    @Test fun `una respuesta que no es JSON no rompe`() {
        assertNull(TitleLogo.imdbFromArm("<html>Bad gateway</html>"))
        assertNull(TitleLogo.imdbFromArm(""))
    }

    @Test fun `la URL del logo es la de metahub por IMDb`() {
        assertEquals("https://images.metahub.space/logo/medium/tt30217403/img", TitleLogo.logoUrl("tt30217403"))
    }

    @Test fun `la URL de ARM pide el id de MyAnimeList`() {
        assertEquals("https://arm.haglund.dev/api/v2/ids?source=myanimelist&id=57334", TitleLogo.armUrl(57334))
    }
}
