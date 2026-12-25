package ua.freenav.app.offline

import android.content.Context
import ua.freenav.app.navigation.Hazard
import ua.freenav.app.navigation.HazardType
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Traffic lights and speed cameras from assets/offline/hazards.fnuao
 * (built by tools/osm/build_offline_data.py from OpenStreetMap data).
 */
object OfflineHazards {
    private const val ASSET = "offline/hazards.fnuao"
    private const val MAGIC = "FNUAO01\u0000"

    fun load(context: Context): List<Hazard> =
        context.assets.open(ASSET).use { load(it) }

    fun load(stream: InputStream): List<Hazard> {
        val bb = ByteBuffer.wrap(stream.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        val magic = ByteArray(8)
        bb.get(magic)
        if (String(magic, Charsets.ISO_8859_1) != MAGIC) {
            throw IllegalStateException("Пошкоджений файл камер і світлофорів")
        }
        val count = bb.int
        val out = ArrayList<Hazard>(count)
        for (i in 0 until count) {
            val lat = bb.int * 1e-7
            val lon = bb.int * 1e-7
            val type = if ((bb.get().toInt() and 0xFF) == 0) HazardType.TRAFFIC_LIGHT else HazardType.CAMERA
            val speed = bb.get().toInt() and 0xFF
            bb.short // reserved
            out.add(Hazard(lat, lon, type, speed))
        }
        return out
    }
}
