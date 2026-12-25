package ua.freenav.app.car

import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.view.Surface
import androidx.car.app.CarContext
import androidx.car.app.SurfaceCallback
import androidx.car.app.SurfaceContainer
import ua.freenav.app.location.GeoPoint
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Draws a simple map on the car screen: the route, the destination and the
 * position arrow. The view is heading-up while navigating and shows the whole
 * route in overview.
 */
class CarMapSurface(private val carContext: CarContext) : SurfaceCallback {

    @Volatile
    var state: CarNavState = CarNavState()

    private var surface: Surface? = null
    private var width = 0
    private var height = 0
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()

    override fun onSurfaceAvailable(surfaceContainer: SurfaceContainer) {
        surface = surfaceContainer.surface
        width = surfaceContainer.width
        height = surfaceContainer.height
        draw()
    }

    override fun onSurfaceDestroyed(surfaceContainer: SurfaceContainer) {
        surface = null
    }

    /** Redraws the map when the surface is ready. */
    fun draw() {
        val s = surface ?: return
        if (width <= 0 || height <= 0) return
        val st = state
        val night = (carContext.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        val canvas: Canvas = try {
            s.lockCanvas(null)
        } catch (_: Exception) {
            return
        } ?: return
        try {
            drawMap(canvas, st, night)
        } finally {
            try {
                s.unlockCanvasAndPost(canvas)
            } catch (_: Exception) {
                // The surface went away, nothing to post.
            }
        }
    }

    private fun drawMap(canvas: Canvas, st: CarNavState, night: Boolean) {
        canvas.drawColor(if (night) 0xFF1B1D1C.toInt() else 0xFFF3F1EC.toInt())
        val route = st.route
        val pos = st.position
        val following = st.navigating && pos != null
        val rotation = if (following) st.headingDeg else 0f

        val center: GeoPoint
        val metersPerPx: Double
        if (following && pos != null) {
            center = pos
            metersPerPx = (FOLLOW_RADIUS_M * 2) / maxOf(1, min(width, height)).toDouble()
        } else if (route.size >= 2) {
            var minLat = Double.MAX_VALUE
            var maxLat = -Double.MAX_VALUE
            var minLon = Double.MAX_VALUE
            var maxLon = -Double.MAX_VALUE
            for (p in route) {
                if (p.lat < minLat) minLat = p.lat
                if (p.lat > maxLat) maxLat = p.lat
                if (p.lon < minLon) minLon = p.lon
                if (p.lon > maxLon) maxLon = p.lon
            }
            center = GeoPoint((minLat + maxLat) / 2.0, (minLon + maxLon) / 2.0)
            val cosC = cos(Math.toRadians(center.lat))
            val rangeX = (maxLon - minLon) * cosC * M_PER_DEG
            val rangeY = (maxLat - minLat) * M_PER_DEG
            metersPerPx = max(
                rangeX / maxOf(1, width - 80).toDouble(),
                rangeY / maxOf(1, height - 80).toDouble()
            ).coerceAtLeast(0.2)
        } else if (pos != null) {
            center = pos
            metersPerPx = (FOLLOW_RADIUS_M * 2) / maxOf(1, min(width, height)).toDouble()
        } else {
            return
        }

        val cx = width / 2f
        val cy = height / 2f
        val cosLat = cos(Math.toRadians(center.lat))
        val rad = Math.toRadians(rotation.toDouble())
        val cosR = cos(rad)
        val sinR = sin(rad)
        val screen = FloatArray(2)
        fun project(p: GeoPoint) {
            val east = (p.lon - center.lon) * cosLat * M_PER_DEG
            val north = (p.lat - center.lat) * M_PER_DEG
            val e2 = east * cosR - north * sinR
            val n2 = east * sinR + north * cosR
            screen[0] = (cx + e2 / metersPerPx).toFloat()
            screen[1] = (cy - n2 / metersPerPx).toFloat()
        }

        // Route line.
        if (route.size >= 2) {
            path.reset()
            route.forEachIndexed { i, p ->
                project(p)
                if (i == 0) path.moveTo(screen[0], screen[1]) else path.lineTo(screen[0], screen[1])
            }
            paint.style = Paint.Style.STROKE
            paint.color = if (night) 0xFF7FD1B9.toInt() else 0xFF2E7D6B.toInt()
            paint.strokeWidth = max(10f, width / 42f)
            paint.strokeCap = Paint.Cap.ROUND
            paint.strokeJoin = Paint.Join.ROUND
            canvas.drawPath(path, paint)
        }

        // Destination marker.
        st.destination?.let { d ->
            project(d)
            val r = max(9f, width / 55f)
            paint.style = Paint.Style.FILL
            paint.color = 0xFFD93025.toInt()
            canvas.drawCircle(screen[0], screen[1], r, paint)
            paint.style = Paint.Style.STROKE
            paint.color = Color.WHITE
            paint.strokeWidth = 4f
            canvas.drawCircle(screen[0], screen[1], r, paint)
        }

        // Position arrow. In heading-up mode it always points up.
        pos?.let { p ->
            project(p)
            drawArrow(canvas, screen[0], screen[1], if (following) 0f else st.headingDeg)
        }
    }

    private fun drawArrow(canvas: Canvas, x: Float, y: Float, bearingDeg: Float) {
        val r = max(16f, width / 34f)
        canvas.save()
        canvas.rotate(bearingDeg, x, y)
        paint.style = Paint.Style.FILL
        paint.color = 0xFF2E7D6B.toInt()
        canvas.drawCircle(x, y, r, paint)
        paint.style = Paint.Style.STROKE
        paint.color = Color.WHITE
        paint.strokeWidth = max(3f, r / 6f)
        canvas.drawCircle(x, y, r, paint)
        paint.style = Paint.Style.FILL
        paint.color = Color.WHITE
        path.reset()
        path.moveTo(x, y - r * 0.72f)
        path.lineTo(x + r * 0.55f, y + r * 0.58f)
        path.lineTo(x, y + r * 0.28f)
        path.lineTo(x - r * 0.55f, y + r * 0.58f)
        path.close()
        canvas.drawPath(path, paint)
        canvas.restore()
    }

    companion object {
        private const val FOLLOW_RADIUS_M = 900.0
        private const val M_PER_DEG = 111_320.0
    }
}
