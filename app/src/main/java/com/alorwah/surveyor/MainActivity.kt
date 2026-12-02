package com.alorwah.surveyor

import android.Manifest
import android.annotation.SuppressLint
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

// رسم أيقونة نقطة دائرية صغيرة جداً ودقيقة بدلاً من الدبوس الكبير
fun createTinyVertexDrawable(context: android.content.Context, isEditing: Boolean): BitmapDrawable {
    val sizePx = (14 * context.resources.displayMetrics.density).toInt().coerceAtLeast(16)
    val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
    val canvas = AndroidCanvas(bmp)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    val center = sizePx / 2f

    // إطار أبيض رفيع للتباين فوق القمر الصناعي
    paint.color = AndroidColor.WHITE
    canvas.drawCircle(center, center, center, paint)

    // قلب النقطة (برتقالي عند التحرير، أزرق سماوي عند القفل)
    paint.color = if (isEditing) AndroidColor.rgb(255, 87, 34) else AndroidColor.rgb(2, 136, 209)
    canvas.drawCircle(center, center, center * 0.65f, paint)

    return BitmapDrawable(context.resources, bmp)
}

enum class ShapeMode { POLYGON, LINE }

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

    // حالة الشكل الهندسي
    val points = remember { mutableStateListOf<LatLngPoint>() }
    var shapeMode by remember { mutableStateOf(ShapeMode.POLYGON) }
    var isEditMode by remember { mutableStateOf(true) }
    var correctedPts by remember { mutableStateOf<List<LatLngPoint>>(emptyList()) }

    // بيانات التمتير اليدوي
    val manualSides = remember { mutableStateListOf<String>() }
    val manualDiagonals = remember { mutableStateListOf<String>() }
    var reportText by remember { mutableStateOf("") }
    var approvedAreaSqM by remember { mutableDoubleStateOf(0.0) }

    // بيانات التربة الخمسة والأنصبة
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

    // النوافذ والحوارات المنبثقة
    var showCreateMenu by remember { mutableStateOf(false) }
    var showShapeActionDialog by remember { mutableStateOf(false) }
    var showManualSheet by remember { mutableStateOf(false) }
    var showSoilSheet by remember { mutableStateOf(false) }

    var mapMode by remember { mutableIntStateOf(0) }
    var mapViewRef by remember { mutableStateOf<MapView?>(null) }

    fun syncInputs() {
        while (manualSides.size < points.size) manualSides.add("")
        while (manualSides.size > points.size) manualSides.removeAt(manualSides.size - 1)
        val reqDiags = (points.size - 2).coerceAtLeast(0)
        while (manualDiagonals.size < reqDiags) manualDiagonals.add("")
        while (manualDiagonals.size > reqDiags) manualDiagonals.removeAt(manualDiagonals.size - 1)
    }

    fun addPoint(lat: Double, lng: Double) {
        if (!isEditMode) {
            Toast.makeText(context, "الشكل مقفل، المس الشكل واختر (تحرير) لإضافة نقاط", Toast.LENGTH_SHORT).show()
            return
        }
        points.add(LatLngPoint(lat, lng))
        syncInputs()
        correctedPts = emptyList()
    }

    val kmzLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            val imported = KmzImporter.importFromUri(context, uri)
            if (imported.size >= 2) {
                points.clear()
                points.addAll(imported)
                shapeMode = if (imported.size >= 3) ShapeMode.POLYGON else ShapeMode.LINE
                isEditMode = false // مقفل افتراضياً بعد الاستيراد للحفاظ على دقة الحدود
                syncInputs()
                correctedPts = emptyList()
                val local = SurveyMathEngine.toLocalMeters(imported)
                approvedAreaSqM = SurveyMathEngine.calculatePolygonArea(local)
                Toast.makeText(context, "تم استيراد ${imported.size} نقطة (مقفل - المسه للخيارات)", Toast.LENGTH_LONG).show()
                mapViewRef?.let { mv ->
                    val box = BoundingBox.fromGeoPoints(imported.map { GeoPoint(it.lat, it.lng) })
                    mv.post { mv.zoomToBoundingBox(box, true, 90) }
                }
            } else {
                Toast.makeText(context, "لم يتم العثور على إحداثيات صالحة في الملف", Toast.LENGTH_LONG).show()
            }
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        // 1. خريطة ملء الشاشة (100%)
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                MapView(ctx).apply {
                    setTileSource(GoogleHybridTileSource)
                    setMultiTouchControls(true)
                    // إخفاء أزرار التكبير الافتراضية للمكتبة لنضع أزرارنا العمودية المخصصة في الركن السفلي الأيمن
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
                val targetSource = when (mapMode) {
                    0 -> GoogleHybridTileSource
                    1 -> EsriSatelliteTileSource
                    else -> TileSourceFactory.MAPNIK
                }
                if (mapView.tileProvider.tileSource.name() != targetSource.name()) {
                    mapView.setTileSource(targetSource)
                }
                mapView.overlays.clear()

                // النقر على الخريطة
                val eventsOverlay = MapEventsOverlay(object : MapEventsReceiver {
                    override fun singleTapConfirmedHelper(p: GeoPoint): Boolean {
                        if (isEditMode) {
                            addPoint(p.latitude, p.longitude)
                        } else if (points.size >= 2) {
                            // إذا كان الشكل مقفلاً، النقر يفتح قائمة خيارات الشكل
                            showShapeActionDialog = true
                        }
                        return true
                    }
                    override fun longPressHelper(p: GeoPoint): Boolean {
                        if (points.size >= 2) showShapeActionDialog = true
                        return true
                    }
                })
                mapView.overlays.add(eventsOverlay)

                // رسم الشكل (مضلع أو خط مستقيم)
                if (shapeMode == ShapeMode.POLYGON && points.size >= 3) {
                    val poly = Polygon().apply {
                        this.points = points.map { GeoPoint(it.lat, it.lng) }
                        fillPaint.color = AndroidColor.argb(55, 25, 118, 210)
                        outlinePaint.color = AndroidColor.rgb(25, 118, 210)
                        outlinePaint.strokeWidth = 4f
                        setOnClickListener { _, _, _ ->
                            showShapeActionDialog = true
                            true
                        }
                    }
                    mapView.overlays.add(poly)
                } else if (points.size >= 2) {
                    val line = Polyline().apply {
                        setPoints(points.map { GeoPoint(it.lat, it.lng) })
                        outlinePaint.color = AndroidColor.rgb(255, 193, 7)
                        outlinePaint.strokeWidth = 5f
                        setOnClickListener { _, _, _ ->
                            showShapeActionDialog = true
                            true
                        }
                    }
                    mapView.overlays.add(line)
                }

                // رسم المضلع المصحح بالأخضر
                if (correctedPts.size >= 3) {
                    val corrPoly = Polygon().apply {
                        this.points = correctedPts.map { GeoPoint(it.lat, it.lng) }
                        fillPaint.color = AndroidColor.argb(65, 46, 125, 50)
                        outlinePaint.color = AndroidColor.rgb(46, 125, 50)
                        outlinePaint.strokeWidth = 5f
                        setOnClickListener { _, _, _ ->
                            showShapeActionDialog = true
                            true
                        }
                    }
                    mapView.overlays.add(corrPoly)
                }

                // رسم النقاط الدائرية الدقيقة جداً
                val tinyIcon = createTinyVertexDrawable(context, isEditMode)
                points.forEachIndexed { idx, pt ->
                    val marker = Marker(mapView).apply {
                        position = GeoPoint(pt.lat, pt.lng)
                        icon = tinyIcon
                        setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                        isDraggable = isEditMode
                        setOnMarkerDragListener(object : Marker.OnMarkerDragListener {
                            override fun onMarkerDrag(m: Marker?) {}
                            override fun onMarkerDragStart(m: Marker?) {}
                            override fun onMarkerDragEnd(m: Marker?) {
                                m?.position?.let { newPos ->
                                    points[idx] = LatLngPoint(newPos.latitude, newPos.longitude)
                                    correctedPts = emptyList()
                                }
                            }
                        })
                        setOnMarkerClickListener { _, _ ->
                            if (isEditMode) {
                                points.removeAt(idx)
                                syncInputs()
                                Toast.makeText(context, "حُذفت النقطة ${idx + 1}", Toast.LENGTH_SHORT).show()
                            } else {
                                showShapeActionDialog = true
                            }
                            true
                        }
                    }
                    mapView.overlays.add(marker)
                }

                mapView.invalidate()
            }
        )

        // 2. علامة تصويب دقيقة في المنتصف (+)
        Canvas(modifier = Modifier.align(Alignment.Center).size(32.dp)) {
            val stroke = 2.dp.toPx()
            drawLine(Color.Yellow, Offset(0f, size.height / 2), Offset(size.width, size.height / 2), stroke)
            drawLine(Color.Yellow, Offset(size.width / 2, 0f), Offset(size.width / 2, size.height), stroke)
            drawCircle(Color.Red, radius = 2.5.dp.toPx(), center = center)
        }

        // 3. الشريط العلوي الخفيف (نوع الخريطة + المساحة الفورية + زر GPS)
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

            // شارة المساحة أو الطول الفوري
            if (points.size >= 2) {
                val local = SurveyMathEngine.toLocalMeters(points)
                val infoText = if (shapeMode == ShapeMode.POLYGON && points.size >= 3) {
                    val area = if (approvedAreaSqM > 0) approvedAreaSqM else SurveyMathEngine.calculatePolygonArea(local)
                    "المساحة: ${"%.1f".format(area)} م²"
                } else {
                    var dist = 0.0
                    for (i in 0 until local.size - 1) {
                        dist += hypot(local[i + 1].x - local[i].x, local[i + 1].y - local[i].y)
                    }
                    "الطول: ${"%.2f".format(dist)} م"
                }
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = Color(0xCC1B5E20)
                ) {
                    Text(
                        text = infoText,
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp,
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

        // 4. الركن السفلي الأيسر: أيقونة (+) لإنشاء ملف جديد أو استيراد KMZ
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
                        points.clear()
                        correctedPts = emptyList()
                        approvedAreaSqM = 0.0
                        shapeMode = ShapeMode.POLYGON
                        isEditMode = true
                        syncInputs()
                        showCreateMenu = false
                    }
                )
                DropdownMenuItem(
                    text = { Text("خط قياس مستقيم") },
                    onClick = {
                        points.clear()
                        correctedPts = emptyList()
                        approvedAreaSqM = 0.0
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
            }
        }

        // 5. المنتصف السفلي: زر تثبيت نقطة عند المركز + أيقونة منسدلة للتمتير اليدوي + أيقونة التربة والأنصبة
        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // أيقونة فتح نافذة التمتير اليدوي المنسدلة
            SmallFloatingActionButton(
                onClick = { showManualSheet = true },
                containerColor = Color(0xFF1565C0),
                contentColor = Color.White
            ) {
                Text("📏", fontSize = 16.sp)
            }

            // اللافتة الحمراء لتثبيت نقطة عند المركز (تظهر في وضع التحرير)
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

            // أيقونة تقسيم التربة والأنصبة
            SmallFloatingActionButton(
                onClick = { showSoilSheet = true },
                containerColor = Color(0xFF2E7D32),
                contentColor = Color.White
            ) {
                Text("⚖️", fontSize = 16.sp)
            }
        }

        // 6. الركن السفلي الأيمن: زرا التكبير والتصغير بشكل عمودي أحدهما فوق الآخر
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

    // حوار خيارات الشكل عند اللمس عليه
    if (showShapeActionDialog) {
        AlertDialog(
            onDismissRequest = { showShapeActionDialog = false },
            title = { Text("خيارات الشكل المحدد") },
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

                    if (isEditMode && points.isNotEmpty()) {
                        OutlinedButton(
                            onClick = {
                                points.removeAt(points.size - 1)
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
                        Text("تقسيم التربة وحساب الأنصبة")
                    }

                    OutlinedButton(
                        onClick = {
                            showShapeActionDialog = false
                            val exportPts = if (correctedPts.size >= 3) correctedPts else points.toList()
                            KmlExporter.exportAndShareKml(
                                context = context,
                                title = "مساحة_أرض",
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
                            points.clear()
                            correctedPts = emptyList()
                            approvedAreaSqM = 0.0
                            reportText = ""
                            isEditMode = true
                            showShapeActionDialog = false
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("حذف الشكل بالكامل", color = Color.Red)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showShapeActionDialog = false }) { Text("إغلاق") }
            }
        )
    }

    // النافذة السفلية المنسدلة للتمتير اليدوي والمطابقة
    if (showManualSheet) {
        ModalBottomSheet(onDismissRequest = { showManualSheet = false }) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                item {
                    Text("التمتير اليدوي ومطابقة المضلع", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                }
                if (points.size < 3) {
                    item { Text("يرجى تحديد 3 أركان على الأقل على الخريطة أو استيراد ملف KMZ أولاً.") }
                } else {
                    itemsIndexed(points) { index, _ ->
                        val next = (index + 1) % points.size
                        OutlinedTextField(
                            value = manualSides.getOrElse(index) { "" },
                            onValueChange = { if (index < manualSides.size) manualSides[index] = it },
                            label = { Text("طول الضلع ${index + 1} (ركن ${index + 1} ← ${next + 1}) بالمتر") },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    items(points.size - 2) { dIdx ->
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
                                if (sides.size == points.size && diags.size == points.size - 2) {
                                    val rep = SurveyMathEngine.compareAndCorrect(points, sides, diags)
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

    // النافذة السفلية المنسدلة لتقسيم أنواع التربة الخمسة وحساب الأنصبة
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
                    else if (points.size >= 3) SurveyMathEngine.calculatePolygonArea(SurveyMathEngine.toLocalMeters(points))
                    else 0.0
                    Text("تصنيف التربة الخمسة وقسمة الأنصبة", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                    Text("المساحة الكلية المرجعية: ${"%.2f".format(totalRef)} م²", color = Color(0xFF1B5E20))
                }

                // إدخال مساحة ووزن كل نوع من أنواع التربة الخمسة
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
                    HorizontalDivider()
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

                            partitionReport = buildString {
                                appendLine("إجمالي المساحة المصنفة: ${"%.2f".format(totalEnteredSoil)} م²")
                                appendLine("— توزيع الأنصبة العادلة —")
                                allocations.forEach { al ->
                                    appendLine("• ${al.partnerName} (${"%.1f".format(al.sharePercentage)}%):")
                                    appendLine("   يعادل ${"%.2f".format(al.equivalentAreaInClay1SqM)} م² في طين درجة أولى")
                                    appendLine("   أو ${"%.2f".format(al.equivalentAreaInMixedSqM)} م² في التربة المختلطة")
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("احتساب القسمة العادلة")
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
