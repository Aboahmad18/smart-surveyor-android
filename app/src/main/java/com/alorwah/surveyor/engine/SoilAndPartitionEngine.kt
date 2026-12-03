package com.alorwah.surveyor.engine

import android.graphics.Color as AndroidColor
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min

enum class SoilType(
    val arabicName: String,
    val defaultWeight: Double,
    val fillArgb: Int,
    val strokeRgb: Int
) {
    CLAY_1("طين درجة أولى", 1.00, AndroidColor.argb(75, 46, 125, 50), AndroidColor.rgb(46, 125, 50)),
    CLAY_2("طين درجة ثانية", 0.80, AndroidColor.argb(75, 104, 159, 56), AndroidColor.rgb(104, 159, 56)),
    CLAY_3("طين درجة ثالثة", 0.60, AndroidColor.argb(75, 192, 202, 51), AndroidColor.rgb(175, 180, 43)),
    MIXED("مختلط (طين وحجر)", 0.40, AndroidColor.argb(75, 239, 108, 0), AndroidColor.rgb(239, 108, 0)),
    STONE("حجر", 0.15, AndroidColor.argb(75, 117, 117, 117), AndroidColor.rgb(97, 97, 97))
}

enum class PartitionDirection(val arabicTitle: String) {
    NORTH_TO_SOUTH("من الشمال إلى الجنوب (خطوط عرضية)"),
    EAST_TO_WEST("من الشرق إلى الغرب (خطوط طولية)")
}

data class SoilZone(val id: Int, val type: SoilType, val areaSqM: Double)

data class SoilPolygonFeature(
    val type: SoilType,
    val points: List<LatLngPoint>
)

data class PartnerShare(val name: String, val shareUnits: Double)

data class PartnerAllocation(
    val partnerName: String,
    val sharePercentage: Double,
    val entitledEquivalentUnits: Double,
    val equivalentAreaInClay1SqM: Double,
    val equivalentAreaInMixedSqM: Double
)

data class VisualPartnerSlice(
    val partnerName: String,
    val sharePercentage: Double,
    val actualAreaSqM: Double,
    val equivalentValueSqM: Double,
    val fillArgb: Int,
    val strokeRgb: Int,
    val polygonPoints: List<LatLngPoint>
)

object SoilAndPartitionEngine {

    private val slicePalette = listOf(
        Pair(AndroidColor.argb(85, 21, 101, 192), AndroidColor.rgb(13, 71, 161)),
        Pair(AndroidColor.argb(85, 156, 39, 176), AndroidColor.rgb(106, 27, 154)),
        Pair(AndroidColor.argb(85, 0, 131, 143), AndroidColor.rgb(0, 96, 100)),
        Pair(AndroidColor.argb(85, 198, 40, 40), AndroidColor.rgb(183, 28, 28)),
        Pair(AndroidColor.argb(85, 230, 81, 0), AndroidColor.rgb(191, 54, 12)),
        Pair(AndroidColor.argb(85, 40, 53, 147), AndroidColor.rgb(26, 35, 126))
    )

    fun detectSoilTypeFromName(rawName: String): SoilType? {
        val n = rawName.trim()
            .replace("أ", "ا").replace("إ", "ا").replace("آ", "ا").replace("ة", "ه")
            .lowercase()
        return when {
            n.contains("مختلط") || n.contains("خليط") -> SoilType.MIXED
            n.contains("حجر") || n.contains("صخر") -> SoilType.STONE
            n.contains("اولى") || n.contains("اول") || n.contains("1") || n.contains("١") -> SoilType.CLAY_1
            n.contains("ثاني") || n.contains("2") || n.contains("٢") -> SoilType.CLAY_2
            n.contains("ثالث") || n.contains("3") || n.contains("٣") -> SoilType.CLAY_3
            n.contains("طين") -> SoilType.CLAY_1
            else -> null
        }
    }

    fun calculatePartitions(
        zones: List<SoilZone>,
        weights: Map<SoilType, Double>,
        partners: List<PartnerShare>
    ): List<PartnerAllocation> {
        val totalShares = partners.sumOf { it.shareUnits }
        if (totalShares <= 0.0 || zones.isEmpty()) return emptyList()
        val totalEquivalentUnits = zones.sumOf { z ->
            val w = weights[z.type] ?: z.type.defaultWeight
            z.areaSqM * w
        }
        val wClay1 = (weights[SoilType.CLAY_1] ?: 1.0).coerceAtLeast(0.01)
        val wMixed = (weights[SoilType.MIXED] ?: 0.4).coerceAtLeast(0.01)
        return partners.map { p ->
            val ratio = p.shareUnits / totalShares
            val entitledUnits = totalEquivalentUnits * ratio
            PartnerAllocation(
                partnerName = p.name,
                sharePercentage = ratio * 100.0,
                entitledEquivalentUnits = entitledUnits,
                equivalentAreaInClay1SqM = entitledUnits / wClay1,
                equivalentAreaInMixedSqM = entitledUnits / wMixed
            )
        }
    }

    // تقسيم المضلع بصرياً إلى شرائح متجاورة مع مراعاة أوزان التربة داخل كل شريحة
    fun generateVisualSlices(
        outerBoundary: List<LatLngPoint>,
        soilPolygons: List<SoilPolygonFeature>,
        weights: Map<SoilType, Double>,
        partners: List<PartnerShare>,
        direction: PartitionDirection
    ): List<VisualPartnerSlice> {
        if (outerBoundary.size < 3 || partners.isEmpty()) return emptyList()
        val totalShares = partners.sumOf { it.shareUnits }
        if (totalShares <= 0.0) return emptyList()

        val lat0 = outerBoundary.map { it.lat }.average()
        val lng0 = outerBoundary.map { it.lng }.average()
        val mPerDegLat = 111132.92
        val mPerDegLng = 111412.84 * cos(Math.toRadians(lat0))

        fun toXY(p: LatLngPoint): Pair<Double, Double> =
            Pair((p.lng - lng0) * mPerDegLng, (p.lat - lat0) * mPerDegLat)

        fun toLatLng(x: Double, y: Double): LatLngPoint =
            LatLngPoint(lat0 + (y / mPerDegLat), lng0 + (x / mPerDegLng))

        val polyXY = outerBoundary.map { toXY(it) }
        val soilPolysXY = soilPolygons.map { sp ->
            Pair(weights[sp.type] ?: sp.type.defaultWeight, sp.points.map { toXY(it) })
        }

        // إذا أردنا التقطيع من الشمال للجنوب، نرتب المحور الأساسي t من الأعلى (أكبر Y) إلى الأسفل (أصغر Y)
        // وإذا أردنا التقطيع من الشرق للغرب، نرتب المحور الأساسي t من اليمين (أكبر X) إلى اليسار (أصغر X)
        fun project(pt: Pair<Double, Double>): Pair<Double, Double> {
            return if (direction == PartitionDirection.NORTH_TO_SOUTH) {
                Pair(-pt.second, pt.first) // t = -y (يزداد كلما اتجهنا جنوباً), u = x
            } else {
                Pair(-pt.first, pt.second) // t = -x (يزداد كلما اتجهنا غرباً), u = y
            }
        }

        fun unproject(t: Double, u: Double): Pair<Double, Double> {
            return if (direction == PartitionDirection.NORTH_TO_SOUTH) {
                Pair(u, -t)
            } else {
                Pair(-t, u)
            }
        }

        val projOuter = polyXY.map { project(it) }
        val minT = projOuter.minOf { it.first }
        val maxT = projOuter.maxOf { it.first }
        val spanT = maxT - minT
        if (spanT <= 0.05) return emptyList()

        // تقسيم المضلع إلى 300 شريط دقيق لحساب المساحة والوزن التكاملي بدقة عالية
        val steps = 300
        val dt = spanT / steps

        data class StripInfo(
            val tStart: Double,
            val tEnd: Double,
            val area: Double,
            val weightedValue: Double
        )

        val strips = ArrayList<StripInfo>(steps)
        for (i in 0 until steps) {
            val t0 = minT + i * dt
            val t1 = t0 + dt
            val tMid = 0.5 * (t0 + t1)

            val intervals = scanlineIntervals(projOuter, tMid)
            var stripArea = 0.0
            var stripWeighted = 0.0

            for ((uA, uB) in intervals) {
                val segLen = (uB - uA).coerceAtLeast(0.0)
                if (segLen <= 0.0) continue
                val segArea = segLen * dt
                stripArea += segArea

                // فحص وزن التربة عند مركز القطعة
                val uMid = 0.5 * (uA + uB)
                val worldMid = unproject(tMid, uMid)
                var localWeight = 1.0
                for ((w, sPoly) in soilPolysXY) {
                    if (isPointInPolygon(worldMid, sPoly)) {
                        localWeight = w
                        break
                    }
                }
                stripWeighted += segArea * localWeight
            }
            strips.add(StripInfo(t0, t1, stripArea, stripWeighted))
        }

        val totalWeighted = strips.sumOf { it.weightedValue }
        if (totalWeighted <= 0.0) return emptyList()

        val result = mutableListOf<VisualPartnerSlice>()
        var currentStripIdx = 0
        var accumulatedTarget = 0.0
        var runningWeighted = 0.0

        for (pIdx in partners.indices) {
            val partner = partners[pIdx]
            val ratio = partner.shareUnits / totalShares
            accumulatedTarget += totalWeighted * ratio

            val sliceStartT = if (currentStripIdx < strips.size) strips[currentStripIdx].tStart else maxT
            var sliceEndT = maxT
            var sliceActualArea = 0.0
            var sliceWeightedVal = 0.0

            while (currentStripIdx < strips.size) {
                val st = strips[currentStripIdx]
                sliceActualArea += st.area
                sliceWeightedVal += st.weightedValue
                runningWeighted += st.weightedValue
                sliceEndT = st.tEnd
                currentStripIdx++

                if (pIdx < partners.lastIndex && runningWeighted >= accumulatedTarget) {
                    break
                }
            }

            // استخراج المضلع الهندسي المقصوص بين sliceStartT و sliceEndT
            val clippedProj = clipPolygonBetweenT(projOuter, sliceStartT, sliceEndT)
            if (clippedProj.size >= 3) {
                val latLngPoly = clippedProj.map { (t, u) ->
                    val (x, y) = unproject(t, u)
                    toLatLng(x, y)
                }
                val colors = slicePalette[pIdx % slicePalette.size]
                result.add(
                    VisualPartnerSlice(
                        partnerName = partner.name,
                        sharePercentage = ratio * 100.0,
                        actualAreaSqM = sliceActualArea,
                        equivalentValueSqM = sliceWeightedVal,
                        fillArgb = colors.first,
                        strokeRgb = colors.second,
                        polygonPoints = latLngPoly
                    )
                )
            }
        }

        return result
    }

    private fun scanlineIntervals(poly: List<Pair<Double, Double>>, t: Double): List<Pair<Double, Double>> {
        val intersections = mutableListOf<Double>()
        for (i in poly.indices) {
            val (t1, u1) = poly[i]
            val (t2, u2) = poly[(i + 1) % poly.size]
            if ((t1 <= t && t2 > t) || (t2 <= t && t1 > t)) {
                val ratio = (t - t1) / (t2 - t1)
                intersections.add(u1 + ratio * (u2 - u1))
            }
        }
        intersections.sort()
        val pairs = mutableListOf<Pair<Double, Double>>()
        var i = 0
        while (i + 1 < intersections.size) {
            pairs.add(Pair(intersections[i], intersections[i + 1]))
            i += 2
        }
        return pairs
    }

    private fun isPointInPolygon(pt: Pair<Double, Double>, poly: List<Pair<Double, Double>>): Boolean {
        var inside = false
        val (x, y) = pt
        for (i in poly.indices) {
            val (xi, yi) = poly[i]
            val (xj, yj) = poly[(i + 1) % poly.size]
            val intersect = ((yi > y) != (yj > y)) &&
                    (x < (xj - xi) * (y - yi) / ((yj - yi) + 1e-12) + xi)
            if (intersect) inside = !inside
        }
        return inside
    }

    // خوارزمية Sutherland-Hodgman لقص المضلع بدقة بين خطي الفرز tMin و tMax
    private fun clipPolygonBetweenT(
        poly: List<Pair<Double, Double>>,
        tMin: Double,
        tMax: Double
    ): List<Pair<Double, Double>> {
        fun clipLower(input: List<Pair<Double, Double>>): List<Pair<Double, Double>> {
            if (input.isEmpty()) return emptyList()
            val out = mutableListOf<Pair<Double, Double>>()
            for (i in input.indices) {
                val curr = input[i]
                val prev = input[(i + input.size - 1) % input.size]
                val currIn = curr.first >= tMin
                val prevIn = prev.first >= tMin
                if (currIn) {
                    if (!prevIn) {
                        val r = (tMin - prev.first) / ((curr.first - prev.first) + 1e-12)
                        out.add(Pair(tMin, prev.second + r * (curr.second - prev.second)))
                    }
                    out.add(curr)
                } else if (prevIn) {
                    val r = (tMin - prev.first) / ((curr.first - prev.first) + 1e-12)
                    out.add(Pair(tMin, prev.second + r * (curr.second - prev.second)))
                }
            }
            return out
        }

        fun clipUpper(input: List<Pair<Double, Double>>): List<Pair<Double, Double>> {
            if (input.isEmpty()) return emptyList()
            val out = mutableListOf<Pair<Double, Double>>()
            for (i in input.indices) {
                val curr = input[i]
                val prev = input[(i + input.size - 1) % input.size]
                val currIn = curr.first <= tMax
                val prevIn = prev.first <= tMax
                if (currIn) {
                    if (!prevIn) {
                        val r = (tMax - prev.first) / ((curr.first - prev.first) + 1e-12)
                        out.add(Pair(tMax, prev.second + r * (curr.second - prev.second)))
                    }
                    out.add(curr)
                } else if (prevIn) {
                    val r = (tMax - prev.first) / ((curr.first - prev.first) + 1e-12)
                    out.add(Pair(tMax, prev.second + r * (curr.second - prev.second)))
                }
            }
            return out
        }

        return clipUpper(clipLower(poly))
    }
}
