package app.prosensor.core.capability

/** A plain-text copy of the assessment, for sharing when testing the app across different phones. */
object ReportText {
    fun build(r: CapabilityReport): String = buildString {
        val d = r.device
        appendLine("${d.manufacturer} ${d.model}, Android ${d.androidRelease} (API ${d.sdk})")
        appendLine()
        r.features.groupBy { it.feature.group }.forEach { (group, items) ->
            appendLine(group.title)
            items.forEach { appendLine("  [${it.support}] ${it.feature.title}: ${it.detail}") }
        }
        appendLine()
        appendLine("Video modes (main camera)")
        r.videoModes.forEach { appendLine("  ${it.size} at ${it.fps} fps${if (it.highSpeed) " high speed" else ""} ${it.mimes.sorted()}") }
        d.cameras.forEach { c ->
            appendLine()
            appendLine("Camera ${c.id} ${c.facing} ${c.hardwareLevel}${if (c.openable) "" else " (reached through a logical camera)"}")
            appendLine("  capabilities=${c.capabilities} physical=${c.physicalIds}")
            appendLine("  sensor=${c.sensorSizeMm} active=${c.activeArray} pixels=${c.pixelArray} max=${c.maxResolutionPixelArray} orientation=${c.sensorOrientation}")
            appendLine("  focal=${c.focalLengthsMm} equivalent=${c.equivalentFocalLengthMm} aperture=${c.apertures}")
            appendLine("  minFocus=${c.minFocusDistanceDiopters} (${c.focusDistanceQuality}) af=${c.hasAutoFocus} afRegions=${c.maxAfRegions}")
            appendLine("  iso=${c.isoRange} exposureNs=${c.exposureTimeRangeNs} ev=${c.evIndexRange} step ${c.evStep}")
            appendLine("  zoom=${c.zoomRatioRange} digital=${c.maxDigitalZoom} inSensorCrop=${c.hasInSensorCrop}")
            appendLine("  ois=${c.hasOis} eis=${c.hasEis} flash=${c.hasFlash} extensions=${c.extensions} tenBit=${c.tenBitFormats}")
            appendLine("  jpeg=${c.jpegSizes.firstOrNull()} heic=${c.heicSizes.firstOrNull()} raw=${c.rawSizes} ultraHdr=${c.ultraHdrSizes.firstOrNull()} maxRes=${c.maxResolutionJpegSizes.firstOrNull()}")
        }
        d.unreadable.forEach { (id, why) -> appendLine(); appendLine("Camera $id could not be read: $why") }
    }
}
