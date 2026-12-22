package no.noteng.cano.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import no.noteng.cano.R
import no.noteng.cano.data.Geo
import no.noteng.cano.data.ItemEntity
import no.noteng.cano.data.ItemStatus
import no.noteng.cano.format.PlaceDto
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.location.LocationComponentActivationOptions
import org.maplibre.android.location.modes.RenderMode
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point

/** Free vector tiles, no API key. Can be made configurable later (or self-hosted for offline). */
const val MAP_STYLE_URL = "https://tiles.openfreemap.org/styles/liberty"

private const val ITEMS = "items"
private const val ITEMS_LAYER = "items-circles"
private const val LABELS_LAYER = "items-labels"
private const val BASE = "base"

private fun statusColor(s: ItemStatus): Int = when (s) {
    ItemStatus.WANT -> Color.parseColor("#E0762F")
    ItemStatus.MAYBE -> Color.parseColor("#D9B23A")
    ItemStatus.DONE -> Color.parseColor("#2E8B57")
    ItemStatus.AGAIN -> Color.parseColor("#2E8B57")
    ItemStatus.NO -> Color.parseColor("#9E9E9E")
    ItemStatus.NONE -> Color.parseColor("#0F6E74")
}

private fun itemsCollection(items: List<ItemEntity>): FeatureCollection =
    FeatureCollection.fromFeatures(items.filter { it.lat != null && it.lon != null }.map { i ->
        Feature.fromGeometry(Point.fromLngLat(i.lon!!, i.lat!!)).apply {
            addStringProperty("id", i.id)
            addStringProperty("title", i.title)
            addStringProperty("status", i.status.name)
        }
    })

@Composable
fun MapTab(vm: TripViewModel, base: PlaceDto?, onItem: (String) -> Unit) {
    val context = LocalContext.current
    val items = filteredItems(vm) ?: return
    val me by vm.myLocation.collectAsState()
    var selectedId by remember { mutableStateOf<String?>(null) }
    val selected = items.firstOrNull { it.id == selectedId }
    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    var style by remember { mutableStateOf<Style?>(null) }
    var fitted by remember { mutableStateOf(false) }
    val requestLocation = rememberLocationRequest { granted ->
        if (granted) {
            vm.locate()
            style?.let { s -> map?.let { enableMyLocation(context, it, s) } }
        }
    }

    // Keep the markers in step with the data and filters.
    LaunchedEffect(style, items) {
        val s = style ?: return@LaunchedEffect
        s.getSourceAs<GeoJsonSource>(ITEMS)?.setGeoJson(itemsCollection(items))
        if (!fitted) {
            map?.let { fitToItems(it, items, base) }
            fitted = true
        }
    }
    // Centre on the user once a fix arrives.
    LaunchedEffect(me) {
        val m = map ?: return@LaunchedEffect
        me?.let { m.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(it.lat, it.lon), 12.0)) }
    }

    Column {
        FilterBar(vm, base, showSort = false)
        Box(Modifier.fillMaxSize()) {
            MapLibreView(Modifier.fillMaxSize()) { m ->
                map = m
                m.uiSettings.isRotateGesturesEnabled = false
                m.setStyle(Style.Builder().fromUri(MAP_STYLE_URL)) { s ->
                    addLayers(s, base)
                    if (hasLocationPermission(context)) enableMyLocation(context, m, s)
                    style = s
                }
                m.addOnMapClickListener { point ->
                    val screen = m.projection.toScreenLocation(point)
                    val hit = m.queryRenderedFeatures(screen, ITEMS_LAYER).firstOrNull()
                    selectedId = hit?.getStringProperty("id")
                    hit != null
                }
            }

            SmallFloatingActionButton(
                onClick = { requestLocation() },
                modifier = Modifier.align(Alignment.TopEnd).padding(12.dp),
            ) { Icon(Icons.Outlined.MyLocation, stringResource(R.string.near_me)) }

            selected?.let { item ->
                SelectedCard(
                    item = item,
                    distance = distanceFrom(me ?: base?.let { LatLon(it.lat!!, it.lon!!) }, item),
                    onOpen = { onItem(item.id) },
                    onStatus = { vm.setItemStatus(item.id, it) },
                    onClose = { selectedId = null },
                    modifier = Modifier.align(Alignment.BottomCenter).padding(12.dp),
                )
            }
        }
    }
}

@Composable
private fun SelectedCard(
    item: ItemEntity,
    distance: Double?,
    onOpen: () -> Unit,
    onStatus: (ItemStatus) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier,
) {
    val context = LocalContext.current
    ElevatedCard(modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(categoryIcon(item.category), null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(8.dp))
                Text(item.title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f),
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                StatusButton(item.status, onStatus)
                IconButton(onClick = onClose) { Icon(Icons.Outlined.Close, null) }
            }
            val line = listOfNotNull(distance?.let { Geo.formatDistance(it) }, item.summary).joinToString(" · ")
            if (line.isNotEmpty()) Text(line, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { navigateTo(context, item.lat!!, item.lon!!, item.title) }) {
                    Icon(Icons.Outlined.Directions, null); Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.navigate))
                }
                OutlinedButton(onClick = onOpen) { Text(stringResource(R.string.details)) }
            }
        }
    }
}

private fun addLayers(style: Style, base: PlaceDto?) {
    style.addSource(GeoJsonSource(ITEMS, FeatureCollection.fromFeatures(emptyList())))
    val color = Expression.match(
        Expression.get("status"), Expression.color(statusColor(ItemStatus.NONE)),
        *ItemStatus.entries.map { Expression.stop(it.name, Expression.color(statusColor(it))) }.toTypedArray(),
    )
    style.addLayer(
        CircleLayer(ITEMS_LAYER, ITEMS).withProperties(
            PropertyFactory.circleRadius(8f),
            PropertyFactory.circleColor(color),
            PropertyFactory.circleStrokeWidth(2f),
            PropertyFactory.circleStrokeColor(Color.WHITE),
        )
    )
    style.addLayer(
        SymbolLayer(LABELS_LAYER, ITEMS).withProperties(
            PropertyFactory.textField(Expression.get("title")),
            PropertyFactory.textSize(12f),
            PropertyFactory.textOffset(arrayOf(0f, 1.2f)),
            PropertyFactory.textAnchor("top"),
            PropertyFactory.textOptional(true),
            PropertyFactory.textHaloColor(Color.WHITE),
            PropertyFactory.textHaloWidth(1.5f),
        ).withProperties(PropertyFactory.textFont(arrayOf("Noto Sans Regular")))
    )
    if (base?.lat != null && base.lon != null) {
        style.addSource(GeoJsonSource(BASE, Feature.fromGeometry(Point.fromLngLat(base.lon, base.lat))))
        style.addLayer(
            CircleLayer("base-circle", BASE).withProperties(
                PropertyFactory.circleRadius(10f),
                PropertyFactory.circleColor(Color.parseColor("#263238")),
                PropertyFactory.circleStrokeWidth(3f),
                PropertyFactory.circleStrokeColor(Color.WHITE),
            )
        )
    }
}

private fun fitToItems(map: MapLibreMap, items: List<ItemEntity>, base: PlaceDto?) {
    val points = items.mapNotNull { i -> if (i.lat != null && i.lon != null) LatLng(i.lat, i.lon) else null } +
        listOfNotNull(base?.let { b -> if (b.lat != null && b.lon != null) LatLng(b.lat, b.lon) else null })
    when {
        points.size >= 2 -> map.moveCamera(
            CameraUpdateFactory.newLatLngBounds(LatLngBounds.Builder().includes(points).build(), 80)
        )
        points.size == 1 -> map.moveCamera(CameraUpdateFactory.newLatLngZoom(points[0], 12.0))
    }
}

@SuppressLint("MissingPermission")
private fun enableMyLocation(context: Context, map: MapLibreMap, style: Style) {
    runCatching {
        map.locationComponent.apply {
            if (!isLocationComponentActivated) {
                activateLocationComponent(LocationComponentActivationOptions.builder(context, style).build())
            }
            isLocationComponentEnabled = true
            renderMode = RenderMode.NORMAL
        }
    }
}

/** MapView in Compose, with its lifecycle forwarded. */
@Composable
private fun MapLibreView(modifier: Modifier, onReady: (MapLibreMap) -> Unit) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val mapView = remember {
        MapLibre.getInstance(context)
        MapView(context).apply {
            onCreate(null)
            getMapAsync { onReady(it) }
        }
    }
    DisposableEffect(lifecycle, mapView) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> mapView.onStart()
                Lifecycle.Event.ON_RESUME -> mapView.onResume()
                Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                Lifecycle.Event.ON_STOP -> mapView.onStop()
                else -> {}
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            mapView.onPause()
            mapView.onStop()
            mapView.onDestroy()
        }
    }
    AndroidView(factory = { mapView }, modifier = modifier)
}
