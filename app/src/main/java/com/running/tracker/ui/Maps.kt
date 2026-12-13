package com.running.tracker.ui

import android.content.Context
import android.graphics.Color as AndroidColor
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.running.tracker.log.AppLog
import com.running.tracker.model.TrackPoint
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapLibreMapOptions
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point

private const val ROUTE_SOURCE = "route"
private const val ENDS_SOURCE = "route-ends"

/**
 * OpenStreetMap map (MapLibre + OpenFreeMap vector tiles) showing a track.
 *
 * @param interactive pan/zoom with fingers; off for previews inside scrolling screens.
 * @param follow keep the camera on the latest point (live recording) instead of fitting the whole track.
 * @param onFailed called when the map style can't load (e.g. offline), so callers can fall back.
 */
@Composable
fun RouteMap(
    points: List<TrackPoint>,
    styleUrl: String,
    modifier: Modifier = Modifier,
    interactive: Boolean = false,
    follow: Boolean = false,
    onFailed: () -> Unit = {},
    /** Called when the user pans or zooms the map with their fingers. */
    onUserGesture: () -> Unit = {},
) {
    val currentOnUserGesture by rememberUpdatedState(onUserGesture)
    val context = LocalContext.current
    val mapView = rememberMapViewWithLifecycle(context)
    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    var style by remember { mutableStateOf<Style?>(null) }
    var fitted by remember { mutableStateOf(false) }
    val lineColor = MaterialTheme.colorScheme.primary.toArgb()

    DisposableEffect(mapView) {
        val listener = MapView.OnDidFailLoadingMapListener { error ->
            AppLog.w("Map", "Map could not load: $error")
            onFailed()
        }
        mapView.addOnDidFailLoadingMapListener(listener)
        onDispose { mapView.removeOnDidFailLoadingMapListener(listener) }
    }

    LaunchedEffect(mapView, styleUrl) {
        style = null
        fitted = false
        mapView.getMapAsync { m ->
            map = m
            m.uiSettings.setAllGesturesEnabled(interactive)
            m.uiSettings.isCompassEnabled = interactive
            m.uiSettings.isLogoEnabled = false
            m.addOnCameraMoveStartedListener { reason ->
                if (reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) currentOnUserGesture()
            }
            m.setStyle(Style.Builder().fromUri(styleUrl)) { st ->
                addRouteLayers(st, lineColor)
                style = st
            }
        }
    }

    // Update the line whenever points are added (live) or the style finished loading.
    LaunchedEffect(style, points.size, follow) {
        val st = style ?: return@LaunchedEffect
        val m = map ?: return@LaunchedEffect
        st.getSourceAs<GeoJsonSource>(ROUTE_SOURCE)?.setGeoJson(routeFeatures(points))
        st.getSourceAs<GeoJsonSource>(ENDS_SOURCE)?.setGeoJson(endFeatures(points, live = follow))
        if (points.isEmpty()) return@LaunchedEffect
        if (follow) {
            val last = points.last()
            val zoom = if (fitted) m.cameraPosition.zoom else 16.0
            m.easeCamera(CameraUpdateFactory.newCameraPosition(
                CameraPosition.Builder().target(LatLng(last.lat, last.lon)).zoom(zoom).build(),
            ), 600)
            fitted = true
        } else if (!fitted) {
            mapView.post { fitCamera(m, points, mapView) }
            fitted = true
        }
    }

    Box(modifier) {
        AndroidView(factory = { mapView }, modifier = Modifier.matchParentSize())
    }
}

@Composable
private fun rememberMapViewWithLifecycle(context: Context): MapView {
    // TextureView mode: behaves like a normal view inside scrolling screens and rounded corners.
    val mapView = remember {
        MapView(context, MapLibreMapOptions.createFromAttributes(context, null).textureMode(true)).apply { onCreate(null) }
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, mapView) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> mapView.onStart()
                Lifecycle.Event.ON_RESUME -> mapView.onResume()
                Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                Lifecycle.Event.ON_STOP -> mapView.onStop()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) mapView.onPause()
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) mapView.onStop()
            mapView.onDestroy()
        }
    }
    return mapView
}

private fun addRouteLayers(style: Style, lineColor: Int) {
    style.addSource(GeoJsonSource(ROUTE_SOURCE))
    style.addSource(GeoJsonSource(ENDS_SOURCE))
    style.addLayer(
        LineLayer("route-casing", ROUTE_SOURCE).withProperties(
            PropertyFactory.lineColor(AndroidColor.WHITE),
            PropertyFactory.lineWidth(7f),
            PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
            PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
        ),
    )
    style.addLayer(
        LineLayer("route-line", ROUTE_SOURCE).withProperties(
            PropertyFactory.lineColor(lineColor),
            PropertyFactory.lineWidth(4.5f),
            PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
            PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
        ),
    )
    style.addLayer(
        CircleLayer("route-ends", ENDS_SOURCE).withProperties(
            PropertyFactory.circleRadius(7f),
            PropertyFactory.circleColor(org.maplibre.android.style.expressions.Expression.get("color")),
            PropertyFactory.circleStrokeColor(AndroidColor.WHITE),
            PropertyFactory.circleStrokeWidth(2f),
        ),
    )
}

/** One line per recorded segment (no line across a manual pause). */
private fun routeFeatures(points: List<TrackPoint>): FeatureCollection {
    val features = points.groupBy { it.segment }.values
        .filter { it.size >= 2 }
        .map { seg -> Feature.fromGeometry(LineString.fromLngLats(seg.map { Point.fromLngLat(it.lon, it.lat) })) }
    return FeatureCollection.fromFeatures(features)
}

/** Green start dot; red end dot (or blue "you are here" dot while recording). */
private fun endFeatures(points: List<TrackPoint>, live: Boolean): FeatureCollection {
    if (points.isEmpty()) return FeatureCollection.fromFeatures(emptyList())
    val start = Feature.fromGeometry(Point.fromLngLat(points.first().lon, points.first().lat)).apply {
        addStringProperty("color", "#2E7D32")
    }
    val end = Feature.fromGeometry(Point.fromLngLat(points.last().lon, points.last().lat)).apply {
        addStringProperty("color", if (live) "#1565C0" else "#C62828")
    }
    return FeatureCollection.fromFeatures(listOf(start, end))
}

private fun fitCamera(map: MapLibreMap, points: List<TrackPoint>, view: MapView) {
    val distinct = points.map { LatLng(it.lat, it.lon) }.distinct()
    if (distinct.size < 2 || view.width == 0 || view.height == 0) {
        val p = points.last()
        map.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(p.lat, p.lon), 15.0))
        return
    }
    val bounds = LatLngBounds.Builder().includes(distinct).build()
    val padding = (minOf(view.width, view.height) * 0.12).toInt()
    runCatching { map.moveCamera(CameraUpdateFactory.newLatLngBounds(bounds, padding)) }
        .onFailure { AppLog.w("Map", "Could not fit the route: ${it.message}") }
}
