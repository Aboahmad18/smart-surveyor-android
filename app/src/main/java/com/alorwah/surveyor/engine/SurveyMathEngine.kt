package com.alorwah.surveyor.engine

import kotlin.math.*

data class LatLngPoint(val lat: Double, val lng: Double)
data class LocalPoint(val x: Double, val y: Double)

data class ComparisonReport(
    val gpsAreaSqM: Double,
    val manualAreaSqM: Double,
    val areaDiffSqM: Double,
    val errorPercentage: Double,
    val sideComparisons: List<SideComparison>,
    val correctedPolygon: List<LatLngPoint>
)

data class SideComparison(
    val sideIndex: Int,
    val gpsLengthM: Double,
    val manualLengthM: Double,
    val diffM: Double
)

object SurveyMathEngine {

    private const val EARTH_RADIUS = 6378137.0

    // تحويل إحداثيات GPS إلى نظام إحداثيات متري محلي (X, Y) بالنسبة لأول نقطة
    fun toLocalMeters(points: List<LatLngPoint>): List<LocalPoint> {
        if (points.isEmpty()) return emptyList()
        val origin = points[0]
        val latRad = Math.toRadians(origin.lat)
        return points.map { p ->
            val dx = Math.toRadians(p.lng - origin.lng) * EARTH_RADIUS * cos(latRad)
            val dy = Math.toRadians(p.lat - origin.lat) * EARTH_RADIUS
            LocalPoint(dx, dy)
        }
    }

    // إعادة التحويل من الأمتار المحلية إلى إحداثيات GPS
    fun toLatLng(localPoints: List<LocalPoint>, origin: LatLngPoint): List<LatLngPoint> {
        val latRad = Math.toRadians(origin.lat)
        return localPoints.map { p ->
            val dLng = Math.toDegrees(p.x / (EARTH_RADIUS * cos(latRad)))
            val dLat = Math.toDegrees(p.y / EARTH_RADIUS)
            LatLngPoint(origin.lat + dLat, origin.lng + dLng)
        }
    }

    // حساب مساحة أي مضلع مغلق بصيغة Shoelace
    fun calculatePolygonArea(pts: List<LocalPoint>): Double {
        if (pts.size < 3) return 0.0
        var sum = 0.0
        for (i in pts.indices) {
            val j = (i + 1) % pts.size
            sum += (pts[i].x * pts[j].y) - (pts[j].x * pts[i].y)
        }
        return abs(sum) / 2.0
    }

    // بناء إحداثيات المضلع اليدوي بدقة باستخدام الأضلاع والأقطار المنطلقة من النقطة 0
    // sides: أطوال الأضلاع [P0-P1, P1-P2, P2-P3, ...]
    // diagonalsFromP0: الأقطار من النقطة 0 إلى [P2, P3, ...]
    fun reconstructManualPolygon(
        sides: List<Double>,
        diagonalsFromP0: List<Double>,
        gpsLocalReference: List<LocalPoint>
    ): List<LocalPoint> {
        val n = sides.size
        if (n < 3) return emptyList()

        // اتجاه الضلع الأول P0 -> P1 يُؤخذ من زاوية الـ GPS الأولية لتوجيه المضلع نحو الشمال الحقيقي
        val initialAngle = if (gpsLocalReference.size >= 2) {
            atan2(
                gpsLocalReference[1].y - gpsLocalReference[0].y,
                gpsLocalReference[1].x - gpsLocalReference[0].x
            )
        } else 0.0

        val result = mutableListOf<LocalPoint>()
        result.add(LocalPoint(0.0, 0.0)) // P0
        result.add(LocalPoint(sides[0] * cos(initialAngle), sides[0] * sin(initialAngle))) // P1

        // حساب موقع كل رأس تالٍ (P2, P3...) بتقاطع دائرتين (القطر من P0 والضلع من Pi-1)
        for (i in 2 until n) {
            val r0 = diagonalsFromP0.getOrNull(i - 2) ?: return emptyList() // المسافة من P0 إلى Pi
            val r1 = sides[i - 1] // المسافة من Pi-1 إلى Pi
            val pPrev = result[i - 1]

            val candidates = intersectCircles(LocalPoint(0.0, 0.0), r0, pPrev, r1)
                ?: return emptyList()

            // اختيار النقطة الأقرب لموقع GPS المقابل لمنع انعكاس المثلث للداخل
            val chosen = if (i < gpsLocalReference.size) {
                val gpsTarget = gpsLocalReference[i]
                candidates.minByOrNull { hypot(it.x - gpsTarget.x, it.y - gpsTarget.y) }!!
            } else {
                candidates[0]
            }
            result.add(chosen)
        }
        return result
    }

    private fun intersectCircles(c0: LocalPoint, r0: Double, c1: LocalPoint, r1: Double): List<LocalPoint>? {
        val dx = c1.x - c0.x
        val dy = c1.y - c0.y
        val d = hypot(dx, dy)
        if (d > r0 + r1 || d < abs(r0 - r1) || d == 0.0) return null

        val a = (r0 * r0 - r1 * r1 + d * d) / (2 * d)
        val h = sqrt((r0 * r0 - a * a).coerceAtLeast(0.0))
        val x2 = c0.x + a * (dx / d)
        val y2 = c0.y + a * (dy / d)

        val pA = LocalPoint(x2 + h * (dy / d), y2 - h * (dx / d))
        val pB = LocalPoint(x2 - h * (dy / d), y2 + h * (dx / d))
        return listOf(pA, pB)
    }

    // مقارنة الطريقتين وإنتاج التقرير والمضلع المصحح
    fun compareAndCorrect(
        gpsPoints: List<LatLngPoint>,
        manualSides: List<Double>,
        manualDiagonals: List<Double>
    ): ComparisonReport {
        val gpsLocal = toLocalMeters(gpsPoints)
        val gpsArea = calculatePolygonArea(gpsLocal)

        val manualLocal = reconstructManualPolygon(manualSides, manualDiagonals, gpsLocal)
        val manualArea = if (manualLocal.isNotEmpty()) calculatePolygonArea(manualLocal) else 0.0

        val sideComps = gpsLocal.indices.map { i ->
            val next = (i + 1) % gpsLocal.size
            val gpsLen = hypot(gpsLocal[next].x - gpsLocal[i].x, gpsLocal[next].y - gpsLocal[i].y)
            val manLen = manualSides.getOrElse(i) { 0.0 }
            SideComparison(i + 1, gpsLen, manLen, manLen - gpsLen)
        }

        val correctedLatLng = if (manualLocal.isNotEmpty()) {
            toLatLng(manualLocal, gpsPoints[0])
        } else gpsPoints

        val diff = manualArea - gpsArea
        val errPct = if (manualArea > 0) (abs(diff) / manualArea) * 100.0 else 0.0

        return ComparisonReport(
            gpsAreaSqM = gpsArea,
            manualAreaSqM = manualArea,
            areaDiffSqM = diff,
            errorPercentage = errPct,
            sideComparisons = sideComps,
            correctedPolygon = correctedLatLng
        )
    }
}
