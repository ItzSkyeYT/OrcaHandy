package dev.skye.orcahandy.core

/*
 * Settings the user just changed, shown at once while the printer catches up.
 * Keys are [CommandQueue.keyOf]'s ("light", "nozzle", "bed", "speed",
 * "fan:<id>"); values are whole numbers (the light is 1 or 0).
 */

/** The value a setting command asks for, or null for print actions. */
fun PrinterCommand.wantedValue(): Int? = when (this) {
    is PrinterCommand.SetFan -> percent
    is PrinterCommand.SetLight -> if (on) 1 else 0
    is PrinterCommand.SetVideoRecording -> if (on) 1 else 0
    is PrinterCommand.SetNozzleTemperature -> celsius
    is PrinterCommand.SetBedTemperature -> celsius
    is PrinterCommand.SetSpeed -> level
    is PrinterCommand.SetAirduct -> mode
    is PrinterCommand.Pause, is PrinterCommand.Resume, is PrinterCommand.Stop -> null
    is PrinterCommand.Motion -> null
    is FilamentCommand -> filamentWantedValue(this)
}

/** What the printer itself last reported for a setting key. */
fun PrinterStatus.reported(key: String): Int? = when {
    key == "light" -> lightOn?.let { if (it) 1 else 0 }
    key == "video_recording" -> videoRecording?.let { if (it) 1 else 0 }
    key == "airduct" -> airductMode
    key == "nozzle" -> nozzleTargetCelsius
    key == "bed" -> bedTargetCelsius
    key == "speed" -> speedLevel
    key.startsWith("fan:") -> key.removePrefix("fan:").toIntOrNull()?.let { id -> fans.firstOrNull { it.id == id }?.percent }
    key.startsWith(AMS_OPTION_KEY) -> reportedAmsOption(key)
    else -> null
}

/** This status with [wanted] settings shown as if the printer had already reported them. */
fun PrinterStatus.withWanted(wanted: Map<String, Int>?): PrinterStatus {
    if (wanted.isNullOrEmpty()) return this
    return copy(
        lightOn = wanted["light"]?.let { it == 1 } ?: lightOn,
        videoRecording = wanted["video_recording"]?.let { it == 1 } ?: videoRecording,
        nozzleTargetCelsius = wanted["nozzle"] ?: nozzleTargetCelsius,
        bedTargetCelsius = wanted["bed"] ?: bedTargetCelsius,
        speedLevel = wanted["speed"] ?: speedLevel,
        fans = fans.map { fan -> wanted["fan:${fan.id}"]?.let { fan.copy(percent = it) } ?: fan },
        filament = filament?.withWantedOptions(wanted),
    )
}
