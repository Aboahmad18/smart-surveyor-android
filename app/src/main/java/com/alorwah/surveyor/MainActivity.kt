package com.alorwah.surveyor

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Color as AndroidColor
import android.graphics.Paint
import android.graphics.drawable.BitmapDrawable
import android.os.Bundle
import android.preference.PreferenceManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.alorwah.surveyor.engine.*
import com.alorwah.surveyor.io.ImportedFeature
import com.alorwah.surveyor.io.KmlExporter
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
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.MapEventsOverlay
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polygon
import org.osmdroid.views.overlay.Polyline
import kotlin.math.hypot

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
                FullScreenSurveyApp()
            }
        }
    }
}

val GoogleHybridTileSource = object : OnlineTileSourceBase(
    "GoogleHybrid", 0, 20, 256, ".jpg",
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
    "EsriWorldImagery", 0, 18, 256, ".jpg",
    arrayOf("https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/")
) {
    override fun getTileURLString(pMapTileIndex: Long): String {
        return baseUrl +
                MapTileIndex.getZoom(pMapTileIndex) + "/" +
                MapTileIndex.getY(pMapTileIndex) + "/" +
                MapTileIndex.getX(pMapTileIndex)
    }
}

fun createTinyVertexDrawable(context: Context, isEditing: Boolean): BitmapDrawable {
    val sizePx = (14 * context.resources.displayMetrics.density).toInt().coerceAtLeast(16)
    val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
    val canvas = AndroidCanvas(bmp)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    val center = sizePx / 2f

    paint.color = AndroidColor.WHITE
    canvas.drawCircle(center, center, center, paint)

    paint.color = if (isEditing) AndroidColor.rgb(255, 87, 34) else AndroidColor.rgb(2, 136, 209)
    canvas.drawCircle(center, center, center * 0.65f, paint)

    return BitmapDrawable(context.resources, bmp)
}

enum class ShapeMode { POLYGON, LINE }

private fun redrawMapOverlays(
    mapView: MapView,
    context: Context,
    mapMode: Int,
    backgroundFeatures: List<ImportedFeature>,
    activeFeatureName: String,
    activePoints: MutableList<LatLngPoint>,
    shapeMode: ShapeMode,
    isEditMode: Boolean,
    correctedPts: List<LatLngPoint>,
    visualSlices: List<VisualPartnerSlice>,
    onAddPoint: (Double, Double) -> Unit,
    onSelectFeature: (ImportedFeature) -> Unit,
    onOpenShapeDialog: () -> Unit,
    onRemovePointAt: (Int) -> Unit,
    onDragPointEnd: (Int, Double, Double) -> Unit
) {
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
            if (isEditMode) {
                onAddPoint(p.latitude, p.longitude)
            } else if (activePoints.size >= 2) {
                onOpenShapeDialog()
            }
            return true
        }

        override fun longPressHelper(p: GeoPoint): Boolean {
            if (activePoints.size >= 2) {
                onOpenShapeDialog()
            }
            return true
        }
    })
    mapView.overlays.add(eventsOverlay)

    // 1. رسم المضلعات والخطوط المستوردة في الخلفية
    for (feat in backgroundFeatures) {
        val isSameAsActive = (feat.name == activeFeatureName && feat.points.size == activePoints.size)
        if (!isSameAsActive) {
            if (feat.isPolygon && feat.points.size >= 3) {
                val soilType = SoilAndPartitionEngine.detectSoilTypeFromName(feat.name)
                val fillCol = soilType?.fillArgb ?: AndroidColor.argb(35, 0, 150, 136)
                val strokeCol = soilType?.strokeRgb ?: AndroidColor.rgb(0, 150, 136)

                val bgPoly = Polygon()
                bgPoly.points = feat.points.map { GeoPoint(it.lat, it.lng) }
                bgPoly.fillPaint.color = fillCol
                bgPoly.outlinePaint.color = strokeCol
                bgPoly.outlinePaint.strokeWidth = 3.5f
                bgPoly.setOnClickListener { _, _, _ ->
                    if (!isEditMode) {
                        onSelectFeature(feat)
                        val label = soilType?.arabicName ?: feat.name
                        Toast.makeText(context, "تحديد: ${feat.name} ($label)", Toast.LENGTH_SHORT).show()
                    }
                    true
                }
                mapView.overlays.add(bgPoly)
            } else if (feat.points.size >= 2) {
                val bgLine = Polyline()
                bgLine.setPoints(feat.points.map { GeoPoint(it.lat, it.lng) })
                bgLine.outlinePaint.color = AndroidColor.rgb(255, 152, 0)
                bgLine.outlinePaint.strokeWidth = 3.5f
                mapView.overlays.add(bgLine)
            }
        }
    }

    // 2. رسم الشكل النشط حالياً
    if (shapeMode == ShapeMode.POLYGON && activePoints.size >= 3) {
        val poly = Polygon()
        poly.points = activePoints.map { GeoPoint(it.lat, it.lng) }
        poly.fillPaint.color = if (visualSlices.isEmpty()) AndroidColor.argb(55, 25, 118, 210) else AndroidColor.argb(15, 25, 118, 210)
        poly.outlinePaint.color = AndroidColor.rgb(25, 118, 210)
        poly.outlinePaint.strokeWidth = 4.5f
        poly.setOnClickListener { _, _, _ ->
            onOpenShapeDialog()
            true
        }
        mapView.overlays.add(poly)
    } else if (activePoints.size >= 2) {
        val line = Polyline()
        line.setPoints(activePoints.map { GeoPoint(it.lat, it.lng) })
        line.outlinePaint.color = AndroidColor.rgb(255, 235, 59)
        line.outlinePaint.strokeWidth = 5f
        mapView.overlays.add(line)
    }

    // 3. رسم شرائح القسمة المقترحة لكل شريك بالألوان والحدود
    for (slice in visualSlices) {
        if (slice.polygonPoints.size >= 3) {
            val slicePoly = Polygon()
            slicePoly.points = slice.polygonPoints.map { GeoPoint(it.lat, it.lng) }
            slicePoly.fillPaint.color = slice.fillArgb
            slicePoly.outlinePaint.color = slice.strokeRgb
            slicePoly.outlinePaint.strokeWidth = 5.5f
            slicePoly.setOnClickListener { _, _, _ ->
                Toast.makeText(
                    context,
                    "${slice.partnerName} (${"%.1f".format(slice.sharePercentage)}%): المساحة الفعلية ${"%.1f".format(slice.actualAreaSqM)} م²",
                    Toast.LENGTH_LONG
                ).show()
                true
            }
            mapView.overlays.add(slicePoly)
        }
    }

    // 4. رسم المضلع المصحح بالأخضر
    if (correctedPts.size >= 3) {
        val corrPoly = Polygon()
        corrPoly.points = correctedPts.map { GeoPoint(it.lat, it.lng) }
        corrPoly.fillPaint.color = AndroidColor.argb(65, 46, 125, 50)
        corrPoly.outlinePaint.color = AndroidColor.rgb(46, 125, 50)
        corrPoly.outlinePaint.strokeWidth = 5f
        corrPoly.setOnClickListener { _, _, _ ->
            onOpenShapeDialog()
            true
        }
        mapView.overlays.add(corrPoly)
    }

    // 5. رسم نقاط الشكل النشط
    val tinyIcon = createTinyVertexDrawable(context, isEditMode)
    for (idx in activePoints.indices) {
        val pt = activePoints[idx]
        val marker = Marker(mapView)
        marker.position = GeoPoint(pt.lat, pt.lng)
        marker.icon = tinyIcon
        marker.setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
        marker.isDraggable = isEditMode
        marker.setOnMarkerDragListener(object : Marker.OnMarkerDragListener {
            override fun onMarkerDrag(m: Marker?) {}
            override fun onMarkerDragStart(m: Marker?) {}
            override fun onMarkerDragEnd(m: Marker?) {
                val pos = m?.position
                if (pos != null) {
                    onDragPointEnd(idx, pos.latitude, pos.longitude)
                }
            }
        })
        marker.setOnMarkerClickListener { _, _ ->
            if (isEditMode) {
                onRemovePointAt(idx)
            } else {
                onOpenShapeDialog()
            }
            true
        }
        mapView.overlays.add(marker)
    }

    mapView.invalidate()
}

@OptIn(ExperimentalMaterial3Api::class)
@SuppressLint("MissingPermission")
@Composable
fun FullScreenSurveyApp() {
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

    val backgroundFeatures = remember { mutableStateListOf<ImportedFeature>() }
    var activeFeatureName by remember { mutableStateOf("شكل جديد") }

    val activePoints = remember { mutableStateListOf<LatLngPoint>() }
    var shapeMode by remember { mutableStateOf(ShapeMode.POLYGON) }
    var isEditMode by remember { mutableStateOf(true) }
    var correctedPts by remember { mutableStateOf<List<LatLngPoint>>(emptyList()) }
    var visualSlices by remember { mutableStateOf<List<VisualPartnerSlice>>(emptyList()) }
    var partitionDirection by remember { mutableStateOf(PartitionDirection.NORTH_TO_SOUTH) }

    val manualSides = remember { mutableStateListOf<String>() }
    val manualDiagonals = remember { mutableStateListOf<String>() }
    var reportText by remember { mutableStateOf("") }
    var approvedAreaSqM by remember { mutableDoubleStateOf(0.0) }

    val soilAreas = remember {
        mutableStateMapOf(
            SoilType.CLAY_1 to "",
            SoilType.CLAY_2 to "",
            SoilType.CLAY_3 to "",
            SoilType.MIXED to "",
            SoilType.STONE to ""
        )
    }
    val soilWeights = remember {
        mutableStateMapOf(
            SoilType.CLAY_1 to "1.0",
            SoilType.CLAY_2 to "0.8",
            SoilType.CLAY_3 to "0.6",
            SoilType.MIXED to "0.4",
            SoilType.STONE to "0.15"
        )
    }
    val partners = remember {
        mutableStateListOf(
            Pair("الشريك 1", "1"),
            Pair("الشريك 2", "1")
        )
    }
    var partitionReport by remember { mutableStateOf("") }
    var detectedSoilSummaryMsg by remember { mutableStateOf("") }

    var showCreateMenu by remember { mutableStateOf(false) }
    var showShapeActionDialog by remember { mutableStateOf(false) }
    var showManualSheet by remember { mutableStateOf(false) }
    var showSoilSheet by remember { mutableStateOf(false) }
    var showFeaturesListSheet by remember { mutableStateOf(false) }

    var mapMode by remember { mutableIntStateOf(0) }
    var mapViewRef by remember { mutableStateOf<MapView?>(null) }

    fun syncInputs() {
        while (manualSides.size < activePoints.size) manualSides.add("")
        while (manualSides.size > activePoints.size) manualSides.removeAt(manualSides.size - 1)
        val reqDiags = (activePoints.size - 2).coerceAtLeast(0)
        while (manualDiagonals.size < reqDiags) manualDiagonals.add("")
        while (manualDiagonals.size > reqDiags) manualDiagonals.removeAt(manualDiagonals.size - 1)
    }

    fun aggregateSoilZonesFromFeatures(features: List<ImportedFeature>): Int {
        val totals = SoilType.values().associateWith { 0.0 }.toMutableMap()
        var matchedCount = 0

        for (feat in features) {
            if (feat.isPolygon && feat.points.size >= 3) {
                val detectedType = SoilAndPartitionEngine.detectSoilTypeFromName(feat.name)
                if (detectedType != null) {
                    val area = SurveyMathEngine.calculatePolygonArea(SurveyMathEngine.toLocalMeters(feat.points))
                    totals[detectedType] = (totals[detectedType] ?: 0.0) + area
                    matchedCount++
                }
            }
        }

        if (matchedCount > 0) {
            SoilType.values().forEach { soil ->
                val sumVal = totals[soil] ?: 0.0
                soilAreas[soil] = if (sumVal > 0.0) "%.2f".format(sumVal) else ""
            }
            detectedSoilSummaryMsg = "تم التعرف التلقائي على $matchedCount مضلع تربة وتجميع مساحاتها."
        } else {
            detectedSoilSummaryMsg = ""
        }
        return matchedCount
    }

    fun selectFeatureAsActive(feature: ImportedFeature) {
        activeFeatureName = feature.name
        activePoints.clear()
        activePoints.addAll(feature.points)
        shapeMode = if (feature.isPolygon) ShapeMode.POLYGON else ShapeMode.LINE
        isEditMode = false
        correctedPts = emptyList()
        visualSlices = emptyList()
        reportText = ""
        syncInputs()
        val local = SurveyMathEngine.toLocalMeters(feature.points)
        approvedAreaSqM = if (feature.isPolygon) SurveyMathEngine.calculatePolygonArea(local) else 0.0
    }

    fun addPoint(lat: Double, lng: Double) {
        if (!isEditMode) {
            Toast.makeText(context, "الشكل مقفل، المس الشكل واختر (تحرير) لإضافة نقاط", Toast.LENGTH_SHORT).show()
            return
        }
        activePoints.add(LatLngPoint(lat, lng))
        syncInputs()
        correctedPts = emptyList()
        visualSlices = emptyList()
    }

    val kmzLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            val importedList = KmzImporter.importAllFromUri(context, uri)
            if (importedList.isNotEmpty()) {
                backgroundFeatures.clear()
                backgroundFeatures.addAll(importedList)

                val soilZonesMatched = aggregateSoilZonesFromFeatures(importedList)

                val primary = importedList
                    .filter { it.isPolygon }
                    .maxByOrNull { SurveyMathEngine.calculatePolygonArea(SurveyMathEngine.toLocalMeters(it.points)) }
                    ?: importedList.first()

                selectFeatureAsActive(primary)

                val toastMsg = if (soilZonesMatched > 0) {
                    "استُورد ${importedList.size} شكل، وصُنّفت $soilZonesMatched مناطق تربة تلقائياً!"
                } else {
                    "تم استيراد ${importedList.size} شكل من المجلد بنجاح"
                }
                Toast.makeText(context, toastMsg, Toast.LENGTH_LONG).show()

                val allGeoPoints = importedList.flatMap { f -> f.points.map { GeoPoint(it.lat, it.lng) } }
                val mv = mapViewRef
                if (mv != null) {
                    if (allGeoPoints.size >= 2) {
                        val box = BoundingBox.fromGeoPoints(allGeoPoints)
                        mv.post { mv.zoomToBoundingBox(box, true, 90) }
                    } else if (allGeoPoints.size == 1) {
                        mv.controller.animateTo(allGeoPoints.first())
                    }
                }
            } else {
                Toast.makeText(context, "لم يتم العثور على إحداثيات صالحة في الملف", Toast.LENGTH_LONG).show()
            }
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                MapView(ctx).apply {
                    setTileSource(GoogleHybridTileSource)
                    setMultiTouchControls(true)
                    zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)
                    isTilesScaledToDpi = true
                    maxZoomLevel = 22.0
                    minZoomLevel = 4.0
                    controller.setZoom(18.0)
                    controller.setCenter(GeoPoint(16.7205, 43.6870))
                    mapViewRef = this
                }
            },
            update = { mapView ->
                redrawMapOverlays(
                    mapView = mapView,
                    context = context,
                    mapMode = mapMode,
                    backgroundFeatures = backgroundFeatures.toList(),
                    activeFeatureName = activeFeatureName,
                    activePoints = activePoints,
                    shapeMode = shapeMode,
                    isEditMode = isEditMode,
                    correctedPts = correctedPts,
                    visualSlices = visualSlices,
                    onAddPoint = { lat, lng -> addPoint(lat, lng) },
                    onSelectFeature = { feat -> selectFeatureAsActive(feat) },
                    onOpenShapeDialog = { showShapeActionDialog = true },
                    onRemovePointAt = { idx ->
                        activePoints.removeAt(idx)
                        syncInputs()
                        Toast.makeText(context, "حُذفت النقطة ${idx + 1}", Toast.LENGTH_SHORT).show()
                    },
                    onDragPointEnd = { idx, lat, lng ->
                        activePoints[idx] = LatLngPoint(lat, lng)
                        correctedPts = emptyList()
                        visualSlices = emptyList()
                    }
                )
            }
        )

        Canvas(modifier = Modifier.align(Alignment.Center).size(32.dp)) {
            val stroke = 2.dp.toPx()
            drawLine(Color.Yellow, Offset(0f, size.height / 2), Offset(size.width, size.height / 2), stroke)
            drawLine(Color.Yellow, Offset(size.width / 2, 0f), Offset(size.width / 2, size.height), stroke)
            drawCircle(Color.Red, radius = 2.5.dp.toPx(), center = center)
        }

        Row(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .padding(10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            FilledTonalButton(
                onClick = { mapMode = (mapMode + 1) % 3 },
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
            ) {
                Text(
                    when (mapMode) {
                        0 -> "قمر جوجل"
                        1 -> "قمر Esri"
                        else -> "طرق"
                    },
                    fontSize = 12.sp
                )
            }

            if (activePoints.size >= 2) {
                val local = SurveyMathEngine.toLocalMeters(activePoints)
                val infoText = if (shapeMode == ShapeMode.POLYGON && activePoints.size >= 3) {
                    val area = if (approvedAreaSqM > 0) approvedAreaSqM else SurveyMathEngine.calculatePolygonArea(local)
                    "$activeFeatureName: ${"%.1f".format(area)} م²"
                } else {
                    var dist = 0.0
                    for (i in 0 until local.size - 1) {
                        dist += hypot(local[i + 1].x - local[i].x, local[i + 1].y - local[i].y)
                    }
                    "$activeFeatureName: ${"%.2f".format(dist)} م"
                }
                Surface(
                    onClick = { if (backgroundFeatures.size > 1) showFeaturesListSheet = true },
                    shape = RoundedCornerShape(16.dp),
                    color = Color(0xCC1B5E20)
                ) {
                    Text(
                        text = if (backgroundFeatures.size > 1) "$infoText ▼" else infoText,
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                }
            }

            FilledTonalButton(
                onClick = {
                    if (hasPermission) {
                        fusedLocationClient.getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, null)
                            .addOnSuccessListener { loc ->
                                if (loc != null) {
                                    mapViewRef?.controller?.animateTo(GeoPoint(loc.latitude, loc.longitude))
                                    if (isEditMode) addPoint(loc.latitude, loc.longitude)
                                }
                            }
                    }
                },
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
            ) {
                Text("موقعي GPS", fontSize = 12.sp)
            }
        }

        Box(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(14.dp)
        ) {
            SmallFloatingActionButton(
                onClick = { showCreateMenu = true },
                containerColor = Color(0xFF00695C),
                contentColor = Color.White
            ) {
                Text("+", fontSize = 22.sp, fontWeight = FontWeight.Bold)
            }

            DropdownMenu(
                expanded = showCreateMenu,
                onDismissRequest = { showCreateMenu = false }
            ) {
                DropdownMenuItem(
                    text = { Text("مضلع جديد (مساحة)") },
                    onClick = {
                        activePoints.clear()
                        correctedPts = emptyList()
                        visualSlices = emptyList()
                        approvedAreaSqM = 0.0
                        activeFeatureName = "مضلع جديد"
                        shapeMode = ShapeMode.POLYGON
                        isEditMode = true
                        syncInputs()
                        showCreateMenu = false
                    }
                )
                DropdownMenuItem(
                    text = { Text("خط قياس مستقيم") },
                    onClick = {
                        activePoints.clear()
                        correctedPts = emptyList()
                        visualSlices = emptyList()
                        approvedAreaSqM = 0.0
                        activeFeatureName = "خط قياس"
                        shapeMode = ShapeMode.LINE
                        isEditMode = true
                        syncInputs()
                        showCreateMenu = false
                    }
                )
                DropdownMenuItem(
                    text = { Text("استيراد ملف KMZ / KML") },
                    onClick = {
                        showCreateMenu = false
                        kmzLauncher.launch(arrayOf("*/*"))
                    }
                )
                if (backgroundFeatures.isNotEmpty()) {
                    DropdownMenuItem(
                        text = { Text("قائمة الأشكال المستوردة (${backgroundFeatures.size})") },
                        onClick = {
                            showCreateMenu = false
                            showFeaturesListSheet = true
                        }
                    )
                }
            }
        }

        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            SmallFloatingActionButton(
                onClick = { showManualSheet = true },
                containerColor = Color(0xFF1565C0),
                contentColor = Color.White
            ) {
                Text("📏", fontSize = 16.sp)
            }

            if (isEditMode) {
                Button(
                    onClick = {
                        mapViewRef?.mapCenter?.let { c -> addPoint(c.latitude, c.longitude) }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFD84315)),
                    shape = RoundedCornerShape(24.dp),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp)
                ) {
                    Text("+ تثبيت نقطة", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                }
            } else {
                OutlinedButton(
                    onClick = { showShapeActionDialog = true },
                    colors = ButtonDefaults.outlinedButtonColors(containerColor = Color(0xEEFFFFFF)),
                    shape = RoundedCornerShape(24.dp)
                ) {
                    Text("خيارات الشكل", fontSize = 13.sp, color = Color.Black)
                }
            }

            SmallFloatingActionButton(
                onClick = { showSoilSheet = true },
                containerColor = Color(0xFF2E7D32),
                contentColor = Color.White
            ) {
                Text("⚖️", fontSize = 16.sp)
            }
        }

        Column(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            SmallFloatingActionButton(
                onClick = { mapViewRef?.controller?.zoomIn() },
                containerColor = Color(0xEEFFFFFF),
                contentColor = Color.Black,
                shape = CircleShape
            ) {
                Text("+", fontSize = 20.sp, fontWeight = FontWeight.Bold)
            }
            SmallFloatingActionButton(
                onClick = { mapViewRef?.controller?.zoomOut() },
                containerColor = Color(0xEEFFFFFF),
                contentColor = Color.Black,
                shape = CircleShape
            ) {
                Text("−", fontSize = 20.sp, fontWeight = FontWeight.Bold)
            }
        }
    }

    if (showFeaturesListSheet) {
        ModalBottomSheet(onDismissRequest = { showFeaturesListSheet = false }) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                item {
                    Text("الأشكال والخطوط المستوردة (${backgroundFeatures.size})", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                }
                items(backgroundFeatures) { feat ->
                    val local = SurveyMathEngine.toLocalMeters(feat.points)
                    val metric = if (feat.isPolygon && feat.points.size >= 3) {
                        "${"%.1f".format(SurveyMathEngine.calculatePolygonArea(local))} م²"
                    } else {
                        var d = 0.0
                        for (i in 0 until local.size - 1) d += hypot(local[i + 1].x - local[i].x, local[i + 1].y - local[i].y)
                        "${"%.2f".format(d)} م"
                    }
                    OutlinedButton(
                        onClick = {
                            selectFeatureAsActive(feat)
                            showFeaturesListSheet = false
                            val mv = mapViewRef
                            if (mv != null) {
                                val box = BoundingBox.fromGeoPoints(feat.points.map { GeoPoint(it.lat, it.lng) })
                                mv.post { mv.zoomToBoundingBox(box, true, 90) }
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("${feat.name} — ($metric)")
                    }
                }
                item { Spacer(modifier = Modifier.height(24.dp)) }
            }
        }
    }

    if (showShapeActionDialog) {
        AlertDialog(
            onDismissRequest = { showShapeActionDialog = false },
            title = { Text("خيارات: $activeFeatureName") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            isEditMode = !isEditMode
                            showShapeActionDialog = false
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(if (isEditMode) "قفل الشكل (إنهاء التحرير)" else "تحرير النقاط (إضافة / سحب / حذف)")
                    }

                    if (isEditMode && activePoints.isNotEmpty()) {
                        OutlinedButton(
                            onClick = {
                                activePoints.removeAt(activePoints.size - 1)
                                syncInputs()
                                showShapeActionDialog = false
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("حذف آخر نقطة")
                        }
                    }

                    OutlinedButton(
                        onClick = {
                            showShapeActionDialog = false
                            showManualSheet = true
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("إدخال التمتير اليدوي والمطابقة")
                    }

                    OutlinedButton(
                        onClick = {
                            showShapeActionDialog = false
                            showSoilSheet = true
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("تقسيم التربة ورسم حدود الأنصبة")
                    }

                    if (visualSlices.isNotEmpty()) {
                        OutlinedButton(
                            onClick = {
                                visualSlices = emptyList()
                                showShapeActionDialog = false
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("إخفاء خطوط القسمة من الخريطة")
                        }
                    }

                    OutlinedButton(
                        onClick = {
                            showShapeActionDialog = false
                            val exportPts = if (correctedPts.size >= 3) correctedPts else activePoints.toList()
                            KmlExporter.exportAndShareKml(
                                context = context,
                                title = activeFeatureName,
                                points = exportPts,
                                isPolygon = (shapeMode == ShapeMode.POLYGON),
                                description = reportText.ifEmpty { "تم التصدير من تطبيق المساح الذكي" }
                            )
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("تصدير ومشاركة كملف KML")
                    }

                    TextButton(
                        onClick = {
                            activePoints.clear()
                            backgroundFeatures.clear()
                            correctedPts = emptyList()
                            visualSlices = emptyList()
                            approvedAreaSqM = 0.0
                            reportText = ""
                            detectedSoilSummaryMsg = ""
                            isEditMode = true
                            showShapeActionDialog = false
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("مسح الخريطة بالكامل", color = Color.Red)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showShapeActionDialog = false }) { Text("إغلاق") }
            }
        )
    }

    if (showManualSheet) {
        ModalBottomSheet(onDismissRequest = { showManualSheet = false }) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                item {
                    Text("التمتير اليدوي ومطابقة: $activeFeatureName", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                }
                if (activePoints.size < 3) {
                    item { Text("يرجى تحديد 3 أركان على الأقل على الخريطة أو استيراد مضلع أولاً.") }
                } else {
                    itemsIndexed(activePoints) { index, _ ->
                        val next = (index + 1) % activePoints.size
                        OutlinedTextField(
                            value = manualSides.getOrElse(index) { "" },
                            onValueChange = { if (index < manualSides.size) manualSides[index] = it },
                            label = { Text("طول الضلع ${index + 1} (ركن ${index + 1} ← ${next + 1}) بالمتر") },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    items(activePoints.size - 2) { dIdx ->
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
                                if (sides.size == activePoints.size && diags.size == activePoints.size - 2) {
                                    val rep = SurveyMathEngine.compareAndCorrect(activePoints, sides, diags)
                                    correctedPts = rep.correctedPolygon
                                    approvedAreaSqM = rep.manualAreaSqM
                                    reportText = buildString {
                                        appendLine("مساحة الخريطة/GPS: ${"%.2f".format(rep.gpsAreaSqM)} م²")
                                        appendLine("المساحة اليدوية المعتمدة: ${"%.2f".format(rep.manualAreaSqM)} م²")
                                        appendLine("الفرق: ${"%.2f".format(rep.areaDiffSqM)} م² (${"%.1f".format(rep.errorPercentage)}%)")
                                        rep.sideComparisons.forEach { s ->
                                            appendLine("ضلع ${s.sideIndex}: خريطة=${"%.2f".format(s.gpsLengthM)}م | يدوي=${"%.2f".format(s.manualLengthM)}م (فرق ${"%.2f".format(s.diffM)}م)")
                                        }
                                    }
                                } else {
                                    reportText = "أكمل إدخال جميع الأضلاع والأقطار بالأرقام."
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("مطابقة وتصحيح المضلع")
                        }
                    }
                    if (reportText.isNotEmpty()) {
                        item {
                            Card(modifier = Modifier.fillMaxWidth()) {
                                Text(reportText, modifier = Modifier.padding(12.dp))
                            }
                        }
                    }
                }
                item { Spacer(modifier = Modifier.height(24.dp)) }
            }
        }
    }

    if (showSoilSheet) {
        ModalBottomSheet(onDismissRequest = { showSoilSheet = false }) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                item {
                    val totalRef = if (approvedAreaSqM > 0) approvedAreaSqM
                    else if (activePoints.size >= 3) SurveyMathEngine.calculatePolygonArea(SurveyMathEngine.toLocalMeters(activePoints))
                    else 0.0
                    Text("تصنيف التربة الخمسة والقسمة البصرية", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                    Text("المساحة الكلية المرجعية: ${"%.2f".format(totalRef)} م²", color = Color(0xFF1B5E20))

                    if (detectedSoilSummaryMsg.isNotEmpty()) {
                        Text(
                            text = detectedSoilSummaryMsg,
                            color = Color(0xFF00695C),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    if (backgroundFeatures.isNotEmpty()) {
                        OutlinedButton(
                            onClick = {
                                val count = aggregateSoilZonesFromFeatures(backgroundFeatures)
                                if (count == 0) {
                                    Toast.makeText(
                                        context,
                                        "لم تُطابق أسماء المضلعات أنواع التربة الخمسة",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("إعادة تجميع المساحات من المضلعات المستوردة")
                        }
                    }
                }

                items(SoilType.values().toList()) { soil ->
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        OutlinedTextField(
                            value = soilAreas[soil] ?: "",
                            onValueChange = { soilAreas[soil] = it },
                            label = { Text("${soil.arabicName} (م²)") },
                            modifier = Modifier.weight(1.5f)
                        )
                        OutlinedTextField(
                            value = soilWeights[soil] ?: soil.defaultWeight.toString(),
                            onValueChange = { soilWeights[soil] = it },
                            label = { Text("الوزن") },
                            modifier = Modifier.weight(0.7f)
                        )
                    }
                }

                item {
                    Divider()
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("الورثة / الشركاء والأسهم:", fontWeight = FontWeight.Bold)
                        TextButton(onClick = { partners.add(Pair("الشريك ${partners.size + 1}", "1")) }) {
                            Text("+ إضافة شريك")
                        }
                    }
                }

                itemsIndexed(partners) { idx, partner ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = partner.first,
                            onValueChange = { partners[idx] = partner.copy(first = it) },
                            label = { Text("الاسم") },
                            modifier = Modifier.weight(1.3f)
                        )
                        OutlinedTextField(
                            value = partner.second,
                            onValueChange = { partners[idx] = partner.copy(second = it) },
                            label = { Text("السهم/النسبة") },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                item {
                    Divider()
                    Text("اتجاه رسم خطوط القسمة على الخريطة:", fontWeight = FontWeight.Bold)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilterChip(
                            selected = (partitionDirection == PartitionDirection.NORTH_TO_SOUTH),
                            onClick = { partitionDirection = PartitionDirection.NORTH_TO_SOUTH },
                            label = { Text("شمال ← جنوب", fontSize = 12.sp) },
                            modifier = Modifier.weight(1f)
                        )
                        FilterChip(
                            selected = (partitionDirection == PartitionDirection.EAST_TO_WEST),
                            onClick = { partitionDirection = PartitionDirection.EAST_TO_WEST },
                            label = { Text("شرق ← غرب", fontSize = 12.sp) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                item {
                    Button(
                        onClick = {
                            val zones = SoilType.values().mapIndexedNotNull { idx, soil ->
                                val a = soilAreas[soil]?.toDoubleOrNull() ?: 0.0
                                if (a > 0) SoilZone(idx, soil, a) else null
                            }
                            val wMap = SoilType.values().associateWith { soil ->
                                soilWeights[soil]?.toDoubleOrNull() ?: soil.defaultWeight
                            }
                            val pList = partners.mapNotNull { (name, s) ->
                                val sv = s.toDoubleOrNull() ?: 0.0
                                if (sv > 0) PartnerShare(name, sv) else null
                            }

                            val totalEnteredSoil = zones.sumOf { it.areaSqM }
                            val allocations = SoilAndPartitionEngine.calculatePartitions(zones, wMap, pList)

                            // تجهيز مضلعات التربة الفرعية لحساب التوزيع البصري الموزون
                            val soilPolys = backgroundFeatures.mapNotNull { feat ->
                                val sType = if (feat.isPolygon && feat.points.size >= 3) {
                                    SoilAndPartitionEngine.detectSoilTypeFromName(feat.name)
                                } else {
                                    null
                                }
                                if (sType != null) SoilPolygonFeature(sType, feat.points) else null
                            }

                            val boundaryToSlice = if (correctedPts.size >= 3) correctedPts else activePoints.toList()
                            val slices = if (boundaryToSlice.size >= 3 && pList.isNotEmpty()) {
                                SoilAndPartitionEngine.generateVisualSlices(
                                    outerBoundary = boundaryToSlice,
                                    soilPolygons = soilPolys,
                                    weights = wMap,
                                    partners = pList,
                                    direction = partitionDirection
                                )
                            } else {
                                emptyList()
                            }
                            visualSlices = slices

                            partitionReport = buildString {
                                appendLine("إجمالي المساحة المصنفة: ${"%.2f".format(totalEnteredSoil)} م²")
                                appendLine("— توزيع الأنصبة العادلة (${partitionDirection.arabicTitle}) —")
                                if (slices.isNotEmpty()) {
                                    slices.forEach { sl ->
                                        appendLine("• ${sl.partnerName} (${"%.1f".format(sl.sharePercentage)}%):")
                                        appendLine("   المساحة المرسومة على الخريطة: ${"%.2f".format(sl.actualAreaSqM)} م²")
                                        appendLine("   القيمة الموزونة المكافئة: ${"%.2f".format(sl.equivalentValueSqM)} وحدة")
                                    }
                                } else {
                                    allocations.forEach { al ->
                                        appendLine("• ${al.partnerName} (${"%.1f".format(al.sharePercentage)}%):")
                                        appendLine("   يعادل ${"%.2f".format(al.equivalentAreaInClay1SqM)} م² في طين درجة أولى")
                                        appendLine("   أو ${"%.2f".format(al.equivalentAreaInMixedSqM)} م² في التربة المختلطة")
                                    }
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("احتساب ورسم حدود القسمة على الخريطة")
                    }
                }

                if (partitionReport.isNotEmpty()) {
                    item {
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Text(partitionReport, modifier = Modifier.padding(12.dp))
                        }
                    }
                }

                item { Spacer(modifier = Modifier.height(24.dp)) }
            }
        }
    }
}
