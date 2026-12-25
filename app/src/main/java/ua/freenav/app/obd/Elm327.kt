package ua.freenav.app.obd

/** Parses text replies of an ELM327 OBD-II adapter. Pure logic, no Android imports. */
object Elm327 {
    const val CMD_SPEED = "010D"
    const val CMD_RPM = "010C"
    const val CMD_COOLANT = "0105"

    /** Commands sent once after connecting: reset, echo off, linefeeds off, spaces off. */
    val INIT_COMMANDS = listOf("ATZ", "ATE0", "ATL0", "ATS0", "ATH1")

    /** Bytes after "41 <pid>" in every matching reply line. */
    fun payloadBytes(response: String, pid: Int): List<List<Int>> {
        val marker = "41" + pid.toString(16).uppercase().padStart(2, '0')
        return response.split('\n', '\r').mapNotNull { raw ->
            val upper = raw.uppercase()
            if (SKIP_ANSWERS.any { upper.contains(it) }) return@mapNotNull null
            val hex = upper.filter { it in '0'..'9' || it in 'A'..'F' }
            // Reply looks like "41 0D 32" or "7E8 04 41 0D 32". With a 3-nibble header
            // or a line index the marker can start at an odd position, but the bytes
            // after it are still aligned to the marker end.
            val idx = hex.indexOf(marker)
            if (idx < 0) return@mapNotNull null
            val data = hex.substring(idx + marker.length)
            val bytes = data.chunked(2).filter { it.length == 2 }.map { it.toInt(16) }
            bytes.takeIf { it.isNotEmpty() }
        }
    }

    private val SKIP_ANSWERS = listOf("SEARCHING", "NO DATA", "UNABLE", "BUS INIT", "ERROR", "STOPPED", "CAN ERROR")

    /** Speed in km/h: PID 0D, one byte A. */
    fun parseSpeed(response: String): Int? = payloadBytes(response, 0x0D).firstOrNull()?.get(0)

    /** Engine speed in rpm: PID 0C, two bytes (A * 256 + B) / 4. */
    fun parseRpm(response: String): Int? {
        val b = payloadBytes(response, 0x0C).firstOrNull() ?: return null
        if (b.size < 2) return null
        return (b[0] * 256 + b[1]) / 4
    }

    /** Coolant temperature in °C: PID 05, one byte A, offset -40. */
    fun parseCoolantC(response: String): Int? = payloadBytes(response, 0x05).firstOrNull()?.get(0)?.minus(40)
}
