package com.alorwah.surveyor

import android.Manifest
import android.annotation.SuppressLint
import android.graphics.Color as AndroidColor
import android.os.Bundle
import android.preference.PreferenceManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.alorwah.surveyor.engine.LatLngPoint
import com.alorwah.surveyor.engine.SurveyMathEngine
import com.alorwah.surveyor.io.KmzImporter
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import org.osmdroid.config.Configuration
import org.osmdroid.events.MapEventsReceiver
import org.osmdroid.tileprovider.tilesource.OnlineTileSourceBase
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.BoundingBox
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
        Configuration.getInstance().userAgentValue = "Mozilla/5.0 (Android; SmartSurveyor)"

        setContent {
            MaterialTheme {
                SurveyScreen()
            }
        }
    }
}

// خادم صور الأقمار الصناعية عالي الدقة (يدعم التكبير العميق حتى Zoom 20)
val GoogleHybridTileSource = object : OnlineTileSourceBase(
    "GoogleHybrid",
    0, 20, 256, ".jpg",
    arrayOf(
        "https://mt0.google.com/vt/lyrs=y&hl=ar&",
        "https://mt1.google.com/vt/lyrs=y&hl=ar&",
        "https://mt2.google.com/vt/lyrs=y&hl=ar&",
        "https://mt3.google.com/vt/lyrs=y&hl=ar&"
    )
) {
    override fun getTileURLString(pMapTileIndex: Long): String {
        val x = MapTileIndex.getX(pMapTileIndex)
        val y = MapTileIndex.getY(pMapTileIndex)
        val z = MapTileIndex.getZoom(pMapTileIndex)
        return "${baseUrl}x=$x&y=$y&z=$z"
    }
}

val EsriSatelliteTileSource = object : OnlineTileSourceBase(
    "EsriWorldImagery",
    0, 18, 256, ".jpg",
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
    var mapMode by remember { mutableIntStateOf(0) } // 0: Google Hybrid, 1: Esri, 2: OSM
    var mapViewRef by remember { mutableStateOf<MapView?>(null) }

    fun syncInputsWithPoints() {
        while (manualSides.size < gpsPoints.size) manualSides.add("")
        while (manualSides.size > gpsPoints.size) manualSides.removeAt(manualSides.size - 1)

        val requiredDiags = (gpsPoints.size - 2).coerceAtLeast(0)
        while (manualDiagonals.size < requiredDiags) manualDiagonals.add("")
        while (manualDiagonals.size > requiredDiags) manualDiagonals.removeAt(manualDiagonals.size - 1)
    }

    fun addPoint(lat: Double, lng: Double) {
        gpsPoints.add(LatLngPoint(lat, lng))
        syncInputsWithPoints()
        correctedPts = emptyList()
    }

    fun removePointAt(index: Int) {
        if (index in gpsPoints.indices) {
            gpsPoints.removeAt(index)
            syncInputsWithPoints()
            correctedPts = emptyList()
            reportText = ""
        }
    }

    // مستورد ملفات KMZ / KML
    val kmzLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            val imported = KmzImporter.importFromUri(context, uri)
            if (imported.size >= 3) {
                gpsPoints.clear()
                gpsPoints.addAll(imported)
                syncInputsWithPoints()
                correctedPts = emptyList()
                reportText = "تم استيراد ${imported.size} ركن من الملف بنجاح."

                // توجيه الكاميرا لاحتواء المضلع المستورد بالكامل
                mapViewRef?.let { mv ->
                    val box = BoundingBox.fromGeoPoints(imported.map { GeoPoint(it.lat, it.lng) })
                    mv.post { mv.zoomToBoundingBox(box, true, 80) }
                }
            } else {
                Toast.makeText(context, "لم يتم العثور على مضلع صالح في الملف", Toast.LENGTH_LONG).show()
            }
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // 1. نافذة الخريطة مع علامة تصويب دقيقة في المنتصف
        Box(modifier = Modifier.weight(1.25f).fillMaxWidth()) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    MapView(ctx).apply {
                        setTileSource(GoogleHybridTileSource)
                        setMultiTouchControls(true)
                        // منع اختفاء الصورة عند التكبير الزائد
                        isTilesScaledToDpi = true
                        maxZoomLevel = 22.0
                        minZoomLevel = 4.0
                        controller.setZoom(18.0)
                        controller.setCenter(GeoPoint(16.7205, 43.6870))
                        mapViewRef = this
                    }
                },
                update = { mapView ->
                    val targetSource = when (mapMode) {
                        0 -> GoogleHybridTileSource
                        1 -> EsriSatelliteTileSource
                        else -> TileSourceFactory.MAPNIK
                    }
                    if (mapView.tileProvider.tileSource.name() != targetSource.name()) {
                        mapView.setTileSource(targetSource)
                    }
                    mapView.overlays.clear()

                    val eventsOverlay = MapEventsOverlay(object : MapEventsReceiver {
                        override fun singleTapConfirmedHelper(p: GeoPoint): Boolean {
                            addPoint(p.latitude, p.longitude)
                            return true
                        }
                        override fun longPressHelper(p: GeoPoint): Boolean = false
                    })
                    mapView.overlays.add(eventsOverlay)

                    if (gpsPoints.size >= 3) {
                        val gpsPoly = Polygon().apply {
                            points = gpsPoints.map { GeoPoint(it.lat, it.lng) }
                            fillPaint.color = AndroidColor.argb(60, 25, 118, 210)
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

                    // علامات الأركان (قابلة للسحب لتعديل المكان، والنقر للحذف)
                    gpsPoints.forEachIndexed { idx, pt ->
                        val marker = Marker(mapView).apply {
                            position = GeoPoint(pt.lat, pt.lng)
                            title = "ركن ${idx + 1} (اضغط للحذف أو اسحب للتعديل)"
                            setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
                            isDraggable = true
                            setOnMarkerDragListener(object : Marker.OnMarkerDragListener {
                                override fun onMarkerDrag(m: Marker?) {}
                                override fun onMarkerDragStart(m: Marker?) {}
                                override fun onMarkerDragEnd(m: Marker?) {
                                    m?.position?.let { newPos ->
                                        gpsPoints[idx] = LatLngPoint(newPos.latitude, newPos.longitude)
                                        correctedPts = emptyList()
                                    }
                                }
                            })
                            setOnMarkerClickListener { _, _ ->
                                removePointAt(idx)
                                Toast.makeText(context, "تم حذف الركن ${idx + 1}", Toast.LENGTH_SHORT).show()
                                true
                            }
                        }
                        mapView.overlays.add(marker)
                    }

                    mapView.invalidate()
                }
            )

            // علامة تصويب دقيقة في منتصف الشاشة (+)
            Canvas(modifier = Modifier.align(Alignment.Center).size(36.dp)) {
                val stroke = 2.5.dp.toPx()
                drawLine(Color.Yellow, Offset(0f, size.height / 2), Offset(size.width, size.height / 2), stroke)
                drawLine(Color.Yellow, Offset(size.width / 2, 0f), Offset(size.width / 2, size.height), stroke)
                drawCircle(Color.Red, radius = 3.dp.toPx(), center = center)
            }

            // أزرار التحكم العلوية فوق الخريطة
            Row(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Button(
                    onClick = { mapMode = (mapMode + 1) % 3 },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Text(
                        when (mapMode) {
                            0 -> "قمر جوجل"
                            1 -> "قمر Esri"
                            else -> "طرق"
                        }
                    )
                }

                Button(
                    onClick = { kmzLauncher.launch(arrayOf("*/*")) },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00695C)),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Text("استيراد KMZ/KML")
                }
            }

            // زر تثبيت نقطة عند علامة التصويب الوسطى بدقة
            Button(
                onClick = {
                    mapViewRef?.mapCenter?.let { c ->
                        addPoint(c.latitude, c.longitude)
                    }
                },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(8.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFD84315))
            ) {
                Text("+ تثبيت نقطة عند المركز (+)")
            }
        }

        // 2. لوحة التحكم والتمتير اليدوي
        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(Color(0xFFF5F5F5))
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Button(
                        onClick = {
                            if (hasPermission) {
                                fusedLocationClient.getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, null)
                                    .addOnSuccessListener { loc ->
                                        if (loc != null) {
                                            addPoint(loc.latitude, loc.longitude)
                                            mapViewRef?.controller?.animateTo(GeoPoint(loc.latitude, loc.longitude))
                                        }
                                    }
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("رصد GPS (${gpsPoints.size})")
                    }

                    // زر تراجع (حذف آخر نقطة فقط)
                    OutlinedButton(
                        onClick = { if (gpsPoints.isNotEmpty()) removePointAt(gpsPoints.size - 1) },
                        enabled = gpsPoints.isNotEmpty()
                    ) {
                        Text("حذف آخر نقطة")
                    }

                    OutlinedButton(
                        onClick = {
                            gpsPoints.clear()
                            manualSides.clear()
                            manualDiagonals.clear()
                            correctedPts = emptyList()
                            reportText = ""
                        },
                        enabled = gpsPoints.isNotEmpty()
                    ) {
                        Text("مسح الكل")
                    }
                }
            }

            // شريط النقاط المسجلة مع زر حذف لكل نقطة بالاسم
            if (gpsPoints.isNotEmpty()) {
                item {
                    Text(
                        "الأركان المسجلة (${gpsPoints.size}) — انقر على العلامة في الخريطة لحذفها أو اسحبها لتعديل مكانها:",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.DarkGray
                    )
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
                                    appendLine("مساحة الخريطة/GPS: ${"%.2f".format(rep.gpsAreaSqM)} م²")
                                    appendLine("المساحة اليدوية المعتمدة: ${"%.2f".format(rep.manualAreaSqM)} م²")
                                    appendLine("الفرق: ${"%.2f".format(rep.areaDiffSqM)} م² (${"%.1f".format(rep.errorPercentage)}%)")
                                    rep.sideComparisons.forEach { s ->
                                        appendLine("ضلع ${s.sideIndex}: خريطة=${"%.2f".format(s.gpsLengthM)}م | يدوي=${"%.2f".format(s.manualLengthM)}م (فرق ${"%.2f".format(s.diffM)}م)")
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
