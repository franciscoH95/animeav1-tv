package com.animeav1.ui.player

import org.junit.Assert.assertEquals
import org.junit.Test

class ServerLabelTest {

    private fun label(server: String, url: String, av1: Boolean = false, failed: Boolean = false) =
        ServerLabel.of(server, url, hardwareAv1 = av1, failedRecently = failed)

    @Test fun `Byse es 1080p y la mejor calidad`() {
        assertEquals(ServerLabel("1080p · Mejor calidad", "Byse"), label("Byse", "https://byselapuix.com/e/x"))
    }

    @Test fun `Voe es 720p y va en cualquier tele`() {
        assertEquals(ServerLabel("720p · Funciona en cualquier tele", "Voe"), label("Voe", "https://voe.sx/e/x"))
    }

    @Test fun `MP4Upload con AV1 por hardware es 1080p sin avisos`() {
        assertEquals(ServerLabel("1080p", "MP4Upload"), label("MP4Upload", "https://www.mp4upload.com/embed-x", av1 = true))
    }

    @Test fun `MP4Upload sin AV1 por hardware avisa de que puede ir a tirones`() {
        assertEquals(
            ServerLabel("1080p · Puede ir a tirones en esta tele", "MP4Upload"),
            label("MP4Upload", "https://www.mp4upload.com/embed-x", av1 = false)
        )
    }

    @Test fun `HLS de Zilla es AV1 igual que MP4Upload`() {
        assertEquals(
            ServerLabel("1080p · Puede ir a tirones en esta tele", "HLS"),
            label("HLS", "https://player.zilla-networks.com/play/abc")
        )
    }

    @Test fun `YourUpload avisa de que puede no verse`() {
        assertEquals(
            ServerLabel("Puede no verse en esta tele", "YourUpload"),
            label("YourUpload", "https://www.yourupload.com/embed/x")
        )
    }

    @Test fun `un servidor desconocido no promete calidad`() {
        assertEquals(ServerLabel("Calidad desconocida", "Nuevo"), label("nuevo", "https://otro.cdn/x"))
    }

    @Test fun `lo que fallo hace poco lo dice en la segunda linea`() {
        assertEquals(
            ServerLabel("1080p · Mejor calidad", "Byse · No respondió hace poco"),
            label("Byse", "https://byselapuix.com/e/x", failed = true)
        )
    }
}
