package ua.freenav.app.map

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import android.view.animation.DecelerateInterpolator
import androidx.core.content.ContextCompat
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory.lineCap
import org.maplibre.android.style.layers.PropertyFactory.lineColor
import org.maplibre.android.style.layers.PropertyFactory.lineJoin
import org.maplibre.android.style.layers.PropertyFactory.lineOpacity
import org.maplibre.android.style.layers.PropertyFactory.lineWidth
import org.maplibre.android.style.layers.PropertyFactory.circleColor
import org.maplibre.android.style.layers.PropertyFactory.circleOpacity
import org.maplibre.android.style.layers.PropertyFactory.circleRadius
import org.maplibre.android.style.layers.PropertyFactory.circleStrokeColor
import org.maplibre.android.style.layers.PropertyFactory.circleStrokeOpacity
import org.maplibre.android.style.layers.PropertyFactory.circleStrokeWidth
import org.maplibre.android.style.layers.PropertyFactory.iconAllowOverlap
import org.maplibre.android.style.layers.PropertyFactory.iconIgnorePlacement
import org.maplibre.android.style.layers.PropertyFactory.iconImage
import org.maplibre.android.style.layers.PropertyFactory.iconRotate
import org.maplibre.android.style.layers.PropertyFactory.iconSize
import org.maplibre.android.style.layers.PropertyFactory.textAllowOverlap
import org.maplibre.android.style.layers.PropertyFactory.textColor
import org.maplibre.android.style.layers.PropertyFactory.textField
import org.maplibre.android.style.layers.PropertyFactory.textFont
import org.maplibre.android.style.layers.PropertyFactory.textHaloColor
import org.maplibre.android.style.layers.PropertyFactory.textHaloWidth
import org.maplibre.android.style.layers.PropertyFactory.textMaxWidth
import org.maplibre.android.style.layers.PropertyFactory.textSize
import org.maplibre.android.style.layers.PropertyFactory.visibility
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point
import org.maplibre.geojson.Polygon
import ua.freenav.app.location.AngleMath
import ua.freenav.app.location.GeoPoint
import ua.freenav.app.location.PositionFilter
import ua.freenav.app.navigation.Hazard
import ua.freenav.app.navigation.HazardType
import ua.freenav.app.offline.AddressIndex
import ua.freenav.app.route.RouteOption

/**
 * Draws the position arrow and the accuracy circle on the MapLibre map.
 * Position and rotation are animated with short, smooth transitions.
 */
class MapController(private val context: Context) {

    private var map: MapLibreMap? = null
    private var positionSource: GeoJsonSource? = null
    private var accuracySource: GeoJsonSource? = null
    private var arrowLayer: SymbolLayer? = null
    private var accuracyLayer: CircleLayer? = null
    private var routeAltSource: GeoJsonSource? = null
    private var routeSource: GeoJsonSource? = null
    private var destSource: GeoJsonSource? = null
    private var hazardSource: GeoJsonSource? = null
    private var addressSource: GeoJsonSource? = null

    private var positionAnimator: ValueAnimator? = null
    private var bearingAnimator: ValueAnimator? = null

    private var curLat = 0.0
    private var curLon = 0.0
    private var curBearing = 0f
    private var hasPosition = false
    private var styleReady = false

    private val accent = ContextCompat.getColor(context, ua.freenav.app.R.color.fn_accent)
    private val mainHandler = Handler(Looper.getMainLooper())

    /** Map objects and animators must be changed on the main thread only. */
    private fun onMainThread(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else mainHandler.post(block)
    }

    fun attach(map: MapLibreMap) {
        this.map = map
    }

    fun onStyleLoaded(style: Style) {
        style.addImage(ARROW_IMAGE, createArrowBitmap())

        positionSource = GeoJsonSource(SOURCE_POSITION, Feature.fromGeometry(Point.fromLngLat(30.52, 50.45)))
        accuracySource = GeoJsonSource(SOURCE_ACCURACY, Feature.fromGeometry(Point.fromLngLat(30.52, 50.45)))
        style.addSource(positionSource!!)
        style.addSource(accuracySource!!)

        val radius = Expression.interpolate(
            Expression.linear(),
            Expression.zoom(),
            Expression.stop(8, 10f),
            Expression.stop(12, 28f),
            Expression.stop(16, 110f),
            Expression.stop(19, 600f)
        )
        val circleLayer = CircleLayer(LAYER_ACCURACY, SOURCE_ACCURACY).withProperties(
            circleRadius(radius),
            circleColor(accent),
            circleOpacity(0.14f),
            circleStrokeColor(accent),
            circleStrokeOpacity(0.55f),
            circleStrokeWidth(1.5f),
            visibility(Property.NONE)
        )
        style.addLayer(circleLayer)
        accuracyLayer = circleLayer

        val empty = "{\"type\":\"FeatureCollection\",\"features\":[]}"
        routeAltSource = GeoJsonSource(SOURCE_ROUTE_ALT, empty).also { style.addSource(it) }
        routeSource = GeoJsonSource(SOURCE_ROUTE, empty).also { style.addSource(it) }
        destSource = GeoJsonSource(SOURCE_DEST, empty).also { style.addSource(it) }
        hazardSource = GeoJsonSource(SOURCE_HAZARDS, empty).also { style.addSource(it) }
        addressSource = GeoJsonSource(SOURCE_ADDRESSES, empty).also { style.addSource(it) }
        // Traffic lights: amber dots, shown only when zoomed in (radius 0 at low zoom).
        style.addLayer(
            CircleLayer(LAYER_LIGHT, SOURCE_HAZARDS).withProperties(
                circleRadius(
                    Expression.interpolate(
                        Expression.linear(),
                        Expression.zoom(),
                        Expression.stop(12.5, 0f),
                        Expression.stop(13.5, 3.5f),
                        Expression.stop(17, 7f)
                    )
                ),
                circleStrokeWidth(
                    Expression.interpolate(
                        Expression.linear(),
                        Expression.zoom(),
                        Expression.stop(12.5, 0f),
                        Expression.stop(13.5, 1.5f)
                    )
                ),
                circleColor(0xFFE0A100.toInt()),
                circleStrokeColor(Color.WHITE)
            ).withFilter(Expression.eq(Expression.get("kind"), Expression.literal(0)))
        )
        // Speed cameras: red dots, visible from overview zooms.
        style.addLayer(
            CircleLayer(LAYER_CAMERA, SOURCE_HAZARDS).withProperties(
                circleRadius(
                    Expression.interpolate(
                        Expression.linear(),
                        Expression.zoom(),
                        Expression.stop(8, 3.5f),
                        Expression.stop(14, 7f)
                    )
                ),
                circleColor(0xFFD93025.toInt()),
                circleStrokeColor(Color.WHITE),
                circleStrokeWidth(2f)
            ).withFilter(Expression.eq(Expression.get("kind"), Expression.literal(1)))
        )
        // House numbers from addresses.fnuah, shown only on close zooms.
        style.addLayer(
            SymbolLayer(LAYER_ADDRESS, SOURCE_ADDRESSES).withProperties(
                textField(Expression.get("h")),
                textFont(arrayOf("Noto Sans Regular")),
                textSize(
                    Expression.interpolate(
                        Expression.linear(),
                        Expression.zoom(),
                        Expression.stop(15, 8f),
                        Expression.stop(17, 10f),
                        Expression.stop(18, 11f),
                        Expression.stop(19.5, 13f)
                    )
                ),
                textColor(0xFF33383B.toInt()),
                textHaloColor(Color.WHITE),
                textHaloWidth(1.5f),
                textMaxWidth(6f),
                textAllowOverlap(true)
            )
        )
        style.addLayer(
            LineLayer(LAYER_ROUTE_ALT, SOURCE_ROUTE_ALT).withProperties(
                lineColor(0xFF6B7B78.toInt()),
                lineWidth(4f),
                lineOpacity(0.55f),
                lineCap(Property.LINE_CAP_ROUND),
                lineJoin(Property.LINE_JOIN_ROUND)
            )
        )
        style.addLayer(
            LineLayer(LAYER_ROUTE, SOURCE_ROUTE).withProperties(
                lineColor(accent),
                lineWidth(6f),
                lineOpacity(0.95f),
                lineCap(Property.LINE_CAP_ROUND),
                lineJoin(Property.LINE_JOIN_ROUND)
            )
        )
        style.addLayer(
            CircleLayer(LAYER_DEST, SOURCE_DEST).withProperties(
                circleRadius(7f),
                circleColor(0xFFD93025.toInt()),
                circleStrokeColor(Color.WHITE),
                circleStrokeWidth(3f)
            )
        )

        arrowLayer = SymbolLayer(LAYER_ARROW, SOURCE_POSITION).withProperties(
            iconImage(ARROW_IMAGE),
            iconSize(0.5f),
            iconRotate(curBearing),
            iconAllowOverlap(true),
            iconIgnorePlacement(true),
            visibility(Property.NONE)
        )
        style.addLayer(arrowLayer!!)

        styleReady = true
        if (hasPosition) {
            applyMarker()
            applyVisibility()
        }
    }

    /** Moves the arrow to a new position and turns it to [bearingDeg]. */
    fun moveTo(lat: Double, lon: Double, bearingDeg: Float, accuracyM: Float) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { moveTo(lat, lon, bearingDeg, accuracyM) }
            return
        }
        if (!hasPosition) {
            hasPosition = true
            curLat = lat
            curLon = lon
            curBearing = AngleMath.normalize(bearingDeg)
            applyMarker()
            applyAccuracy(lat, lon, accuracyM)
            applyVisibility()
            return
        }
        val startLat = curLat
        val startLon = curLon
        positionAnimator?.cancel()
        positionAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = POSITION_ANIM_MS
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                val f = anim.animatedValue as Float
                curLat = startLat + (lat - startLat) * f
                curLon = startLon + (lon - startLon) * f
                applyMarker()
            }
            start()
        }
        rotateTo(bearingDeg)
        applyAccuracy(lat, lon, accuracyM)
    }

    /** Turns the arrow smoothly to a new heading without moving it. */
    fun rotateTo(bearingDeg: Float, durationMs: Long = BEARING_ANIM_MS) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { rotateTo(bearingDeg, durationMs) }
            return
        }
        if (!hasPosition) {
            curBearing = AngleMath.normalize(bearingDeg)
            return
        }
        val target = AngleMath.normalize(bearingDeg)
        val delta = AngleMath.shortestDelta(curBearing, target)
        if (delta == 0f) return
        val startBearing = curBearing
        bearingAnimator?.cancel()
        bearingAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = durationMs
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                val f = anim.animatedValue as Float
                curBearing = AngleMath.normalize(startBearing + delta * f)
                arrowLayer?.setProperties(iconRotate(curBearing))
            }
            start()
        }
    }

    /** Shows all route variants; the selected one is drawn on top. */
    fun setRoutes(options: List<RouteOption>, selectedIndex: Int, destination: GeoPoint?) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { setRoutes(options, selectedIndex, destination) }
            return
        }
        if (!styleReady) return
        val selected = options.getOrNull(selectedIndex)
        if (selected == null) {
            clearRoute()
            return
        }
        val altFeatures = options.mapIndexedNotNull { i, option ->
            if (i == selectedIndex) null else Feature.fromGeometry(toLine(option))
        }
        routeAltSource?.setGeoJson(FeatureCollection.fromFeatures(altFeatures))
        routeSource?.setGeoJson(Feature.fromGeometry(toLine(selected)))
        val end = destination ?: selected.points.last()
        destSource?.setGeoJson(Feature.fromGeometry(Point.fromLngLat(end.lon, end.lat)))
    }

    fun clearRoute() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { clearRoute() }
            return
        }
        if (!styleReady) return
        val empty = FeatureCollection.fromFeatures(emptyList())
        routeAltSource?.setGeoJson(empty)
        routeSource?.setGeoJson(empty)
        destSource?.setGeoJson(empty)
    }

    /** Shows traffic lights (kind 0) and speed cameras (kind 1) near the user. */
    fun setHazards(hazards: List<Hazard>) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { setHazards(hazards) }
            return
        }
        if (!styleReady) return
        val features = hazards.map { h ->
            Feature.fromGeometry(Point.fromLngLat(h.lon, h.lat)).apply {
                addNumberProperty("kind", if (h.type == HazardType.CAMERA) 1 else 0)
            }
        }
        hazardSource?.setGeoJson(FeatureCollection.fromFeatures(features))
    }

    /** Shows house numbers of the visible area (empty list hides them). */
    fun setAddresses(addresses: List<AddressIndex.MapAddress>) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { setAddresses(addresses) }
            return
        }
        if (!styleReady) return
        val features = addresses.map { a ->
            Feature.fromGeometry(Point.fromLngLat(a.lon, a.lat)).apply {
                addStringProperty("h", a.house)
            }
        }
        addressSource?.setGeoJson(FeatureCollection.fromFeatures(features))
    }

    private fun toLine(option: RouteOption): LineString =
        LineString.fromLngLats(option.points.map { Point.fromLngLat(it.lon, it.lat) })

    fun release() {
        onMainThread {
            positionAnimator?.cancel()
            bearingAnimator?.cancel()
            positionAnimator = null
            bearingAnimator = null
        }
    }

    fun currentLatLng(): LatLng? = if (hasPosition) LatLng(curLat, curLon) else null

    private fun applyMarker() {
        if (!styleReady) return
        positionSource?.setGeoJson(Feature.fromGeometry(Point.fromLngLat(curLon, curLat)))
        arrowLayer?.setProperties(iconRotate(curBearing))
    }

    private fun applyAccuracy(lat: Double, lon: Double, accuracyM: Float) {
        if (!styleReady) return
        if (accuracyM <= 0f) return
        val points = (0 until ACCURACY_POINTS).map { i ->
            val (pLat, pLon) = PositionFilter.offset(lat, lon, accuracyM.toDouble(), i * (360f / ACCURACY_POINTS))
            Point.fromLngLat(pLon, pLat)
        }.toMutableList()
        points.add(points.first())
        accuracySource?.setGeoJson(Feature.fromGeometry(Polygon.fromLngLats(listOf(points))))
    }

    private fun applyVisibility() {
        if (!styleReady || !hasPosition) return
        arrowLayer?.setProperties(visibility(Property.VISIBLE))
        accuracyLayer?.setProperties(visibility(Property.VISIBLE))
    }

    private fun createArrowBitmap(): Bitmap {
        val size = 128
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val c = size / 2f
        val circle = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = accent
            style = Paint.Style.FILL
        }
        val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 6f
        }
        canvas.drawCircle(c, c, c - 8f, circle)
        canvas.drawCircle(c, c, c - 8f, ring)
        val arrow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        }
        val path = Path().apply {
            moveTo(c, c - 38f)
            lineTo(c + 32f, c + 32f)
            lineTo(c, c + 16f)
            lineTo(c - 32f, c + 32f)
            close()
        }
        canvas.drawPath(path, arrow)
        return bitmap
    }

    companion object {
        private const val SOURCE_POSITION = "freenav-position"
        private const val SOURCE_ACCURACY = "freenav-accuracy"
        private const val SOURCE_ROUTE_ALT = "freenav-routes-alt"
        private const val SOURCE_ROUTE = "freenav-route"
        private const val SOURCE_DEST = "freenav-destination"
        private const val SOURCE_HAZARDS = "freenav-hazards"
        private const val SOURCE_ADDRESSES = "freenav-addresses"
        private const val LAYER_ARROW = "freenav-arrow"
        private const val LAYER_ACCURACY = "freenav-accuracy-circle"
        private const val LAYER_ROUTE_ALT = "freenav-routes-alt-line"
        private const val LAYER_ROUTE = "freenav-route-line"
        private const val LAYER_DEST = "freenav-destination-point"
        private const val LAYER_LIGHT = "freenav-hazard-light"
        private const val LAYER_CAMERA = "freenav-hazard-camera"
        private const val LAYER_ADDRESS = "freenav-address-labels"
        private const val ARROW_IMAGE = "freenav-arrow-image"
        private const val POSITION_ANIM_MS = 900L
        private const val BEARING_ANIM_MS = 200L
        private const val ACCURACY_POINTS = 48
    }
}
