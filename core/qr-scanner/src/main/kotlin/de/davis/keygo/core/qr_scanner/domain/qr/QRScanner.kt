package de.davis.keygo.core.qr_scanner.domain.qr

import de.davis.keygo.core.qr_scanner.domain.model.camera.Frame

interface QRScanner {

    suspend fun scan(frame: Frame): List<String>

    fun close()
}