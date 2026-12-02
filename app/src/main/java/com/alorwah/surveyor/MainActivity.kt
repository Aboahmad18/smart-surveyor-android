package com.alorwah.surveyor

import android.Manifest
import android.annotation.SuppressLint
import android.graphics.Color as AndroidColor
import android.os.Bundle
import android.preference.PreferenceManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.alorwah.surveyor.engine.LatLngPoint
import com.alorwah.surveyor.engine.SurveyMathEngine
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import org.osmdroid.config.Configuration
import org.osmdroid.events.MapEventsReceiver
import org.osmdroid.tileprovider.tilesource.OnlineTileSourceBase
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.util.MapTileIndex
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.MapEventsOverlay
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polygon

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Configuration.getInstance().load(
            applicationContext,
            PreferenceManager.getDefaultSharedPreferences(applicationContext)
        )
        Configuration.getInstance().userAgentValue = packageName

        setContent {
            MaterialTheme {
                SurveyScreen()
            }
        }
    }
}

val EsriSatelliteTileSource = object : OnlineTileSourceBase(
    "EsriWorldImagery",
    0, 19, 256, ".jpg",
    arrayOf("https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/")
) {
    override fun getTileURLString(pMapTileIndex: Long): String {
        return baseUrl +
                MapTileIndex.getZoom(pMapTileIndex) + "/" +
                MapTileIndex.getY(pMapTileIndex) + "/" +
                MapTileIndex.getX(pMapTileIndex)
    }
}

@SuppressLint("MissingPermission")
@Composable
fun SurveyScreen() {
    val context = LocalContext.current
    val fusedLocationClient = remember { LocationServices.getFusedLocationProviderClient(context) }

    var hasPermission by remember { mutableStateOf(false) }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { perms ->
        hasPermission = perms[Manifest.permission.ACCESS_FINE_LOCATION] == true
    }

    LaunchedEffect(Unit) {
        permissionLauncher.launch(
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        )
    }

    val gpsPoints = remember { mutableStateListOf<LatLngPoint>() }
    val manualSides = remember { mutableStateListOf<String>() }
    val manualDiagonals = remember { mutableStateListOf<String>() }
    var reportText by remember { mutableStateOf("") }
    var correctedPts by remember { mutableStateOf<List<LatLngPoint>>(emptyList()) }
    var useSatellite by remember { mutableStateOf(true) }
    var mapViewRef by remember { mutableStateOf<MapView?>(null) }

    Column(modifier = Modifier.fillMaxSize()) {
        Box(modifier = Modifier.weight(1.2f).fillMaxWidth()) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    MapView(ctx).apply {
                        setTileSource(EsriSatelliteTileSource)
                        setMultiTouchControls(true)
                        controller.setZoom(17.5)
                        controller.setCenter(GeoPoint(16.7205, 43.6870))
                        mapViewRef = this
                    }
                },
                update = { mapView ->
                    mapView.setTileSource(if (useSatellite) EsriSatelliteTileSource else TileSourceFactory.MAPNIK)
                    mapView.overlays.clear()

                    val eventsOverlay = MapEventsOverlay(object : MapEventsReceiver {
                        override fun singleTapConfirmedHelper(p: GeoPoint): Boolean {
                            gpsPoints.add(LatLngPoint(p.latitude, p.longitude))
                            manualSides.add("")
                            if (gpsPoints.size >= 3) manualDiagonals.add("")
                            return true
                        }
                        override fun longPressHelper(p: GeoPoint): Boolean = false
                    })
                    mapView.overlays.add(eventsOverlay)

                    if (gpsPoints.size >= 3) {
                        val gpsPoly = Polygon().apply {
                            points = gpsPoints.map { GeoPoint(it.lat, it.lng) }
                            fillPaint.color = AndroidColor.argb(65, 25, 118, 210)
                            outlinePaint.color = AndroidColor.rgb(25, 118, 210)
                            outlinePaint.strokeWidth = 5f
                        }
                        mapView.overlays.add(gpsPoly)
                    }

                    if (correctedPts.size >= 3) {
                        val corrPoly = Polygon().apply {
                            points = correctedPts.map { GeoPoint(it.lat, it.lng) }
                            fillPaint.color = AndroidColor.argb(75, 46, 125, 50)
                            outlinePaint.color = AndroidColor.rgb(46, 125, 50)
                            outlinePaint.strokeWidth = 6f
                        }
                        mapView.overlays.add(corrPoly)
                    }

                    gpsPoints.forEachIndexed { idx, pt ->
                        val marker = Marker(mapView).apply {
                            position = GeoPoint(pt.lat, pt.lng)
                            title = "ركن ${idx + 1}"
                            setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
                        }
                        mapView.overlays.add(marker)
                    }

                    mapView.invalidate()
                }
            )

            Button(
                onClick = { useSatellite = !useSatellite },
                modifier = Modifier.padding(10.dp)
            ) {
                Text(if (useSatellite) "عرض خريطة الطرق" else "عرض القمر الصناعي")
            }
        }

        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(Color(0xFFF5F5F5))
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            if (hasPermission) {
                                fusedLocationClient.getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, null)
                                    .addOnSuccessListener { loc ->
                                        if (loc != null) {
                                            gpsPoints.add(LatLngPoint(loc.latitude, loc.longitude))
                                            manualSides.add("")
                                            if (gpsPoints.size >= 3) manualDiagonals.add("")
                                            mapViewRef?.controller?.animateTo(GeoPoint(loc.latitude, loc.longitude))
                                        }
                                    }
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("رصد ركن بـ GPS (${gpsPoints.size})")
                    }

                    OutlinedButton(onClick = {
                        gpsPoints.clear()
                        manualSides.clear()
                        manualDiagonals.clear()
                        correctedPts = emptyList()
                        reportText = ""
                    }) {
                        Text("مسح الكل")
                    }
                }
            }

            if (gpsPoints.size >= 3) {
                item {
                    Text("أطوال الأضلاع بالمتر (تمتير يدوي):", fontWeight = FontWeight.Bold)
                }
                itemsIndexed(gpsPoints) { index, _ ->
                    val next = (index + 1) % gpsPoints.size
                    OutlinedTextField(
                        value = manualSides.getOrElse(index) { "" },
                        onValueChange = { if (index < manualSides.size) manualSides[index] = it },
                        label = { Text("الضلع ${index + 1} (من ركن ${index + 1} إلى ${next + 1}) بالمتر") },
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                item {
                    Text("الأقطار من الركن 1 لتثبيت الزوايا (متر):", fontWeight = FontWeight.Bold)
                }
                items(gpsPoints.size - 2) { dIdx ->
                    OutlinedTextField(
                        value = manualDiagonals.getOrElse(dIdx) { "" },
                        onValueChange = { if (dIdx < manualDiagonals.size) manualDiagonals[dIdx] = it },
                        label = { Text("القطر من ركن 1 إلى ركن ${dIdx + 3} بالمتر") },
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                item {
                    Button(
                        onClick = {
                            val sides = manualSides.mapNotNull { it.toDoubleOrNull() }
                            val diags = manualDiagonals.mapNotNull { it.toDoubleOrNull() }
                            if (sides.size == gpsPoints.size && diags.size == gpsPoints.size - 2) {
                                val rep = SurveyMathEngine.compareAndCorrect(gpsPoints, sides, diags)
                                correctedPts = rep.correctedPolygon
                                reportText = buildString {
                                    appendLine("مساحة GPS: ${"%.2f".format(rep.gpsAreaSqM)} م²")
                                    appendLine("المساحة اليدوية المعتمدة: ${"%.2f".format(rep.manualAreaSqM)} م²")
                                    appendLine("الفرق: ${"%.2f".format(rep.areaDiffSqM)} م² (${"%.1f".format(rep.errorPercentage)}%)")
                                    rep.sideComparisons.forEach { s ->
                                        appendLine("ضلع ${s.sideIndex}: GPS=${"%.2f".format(s.gpsLengthM)}م | يدوي=${"%.2f".format(s.manualLengthM)}م (فرق ${"%.2f".format(s.diffM)}م)")
                                    }
                                }
                            } else {
                                reportText = "يرجى إدخال جميع الأضلاع والأقطار بالأرقام الصحيحة."
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("مطابقة وتصحيح المضلع")
                    }
                }
            }

            if (reportText.isNotEmpty()) {
                item {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = reportText,
                            modifier = Modifier.padding(12.dp),
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }
            }
        }
    }
}
