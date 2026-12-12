// Inside M11AtmosService.kt — replace applyCinemaProfile(forceRebuild: Boolean) with this safer version:
private fun applyCinemaProfile(forceRebuild: Boolean) {
    if (forceRebuild) {
        releaseAll()
    }

    val targetDb = when (currentMode) {
        "Sony360" -> floatArrayOf(2.5f, -3.0f, 0.5f, 3.0f, 3.8f)
        "DTSX" -> floatArrayOf(3.8f, -2.5f, 0.0f, 2.5f, 3.2f)
        "Tube" -> floatArrayOf(2.5f, 2.0f, 1.2f, -0.5f, -2.2f)
        "IMAX" -> floatArrayOf(5.0f, -1.5f, -0.5f, 2.0f, 2.5f)
        else -> floatArrayOf(2.5f, -3.0f, 0.5f, 3.0f, 3.8f)
    }.copyOf()

    if (tubeWarmthOn && currentMode != "Tube") {
        targetDb[0] += 0.8f
        targetDb[1] += 1.2f
        targetDb[2] += 0.5f
        targetDb[4] -= 0.8f
    }

    var eqSuccess = false
    try {
        val eq = equalizer ?: Equalizer(Int.MAX_VALUE, 0).also { equalizer = it }
        if (!eq.enabled) eq.enabled = true
        val numBands = eq.numberOfBands.toInt()
        val range = eq.bandLevelRange
        val minMb = range[0].toInt()
        val maxMb = range[1].toInt()

        for (i in 0 until numBands) {
            val db = targetDb[i.coerceAtMost(targetDb.size - 1)]
            val mb = (db * 100f).toInt().coerceIn(minMb, maxMb).toShort()
            eq.setBandLevel(i.toShort(), mb)
        }
        eqSuccess = true
    } catch (_: Exception) {
        try { equalizer?.release() } catch (_: Exception) {}
        equalizer = null
    }

    try {
        val virt = virtualizer ?: Virtualizer(Int.MAX_VALUE, 0).also { virtualizer = it }
        if (!virt.enabled) virt.enabled = true
        if (virt.strengthSupported) {
            val safeWidth = ((customWidth / 1000f) * 750f).toInt().coerceIn(0, 750).toShort()
            virt.setStrength(safeWidth)
        }
    } catch (_: Exception) {
        try { virtualizer?.release() } catch (_: Exception) {}
        virtualizer = null
    }

    try {
        val bass = bassBoost ?: BassBoost(Int.MAX_VALUE, 0).also { bassBoost = it }
        if (!bass.enabled) bass.enabled = true
        if (bass.strengthSupported) {
            val safeBass = ((customBass / 1000f) * 550f).toInt().coerceIn(0, 550).toShort()
            bass.setStrength(safeBass)
        }
    } catch (_: Exception) {
        try { bassBoost?.release() } catch (_: Exception) {}
        bassBoost = null
    }

    statusMessage = if (eqSuccess) {
        "${displayName(currentMode)} (Clean DSP) Active"
    } else {
        "Start playing music first, then tap Switch"
    }
}
