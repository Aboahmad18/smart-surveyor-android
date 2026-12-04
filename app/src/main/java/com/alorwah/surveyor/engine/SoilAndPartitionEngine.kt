package com.alorwah.surveyor.engine

import android.graphics.Color as AndroidColor
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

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
    ALONG_LAND_AXIS("مستوٍ مع امتداد الأرض (متعامد مع الطول)"),
    PARALLEL_TO_FIRST_EDGE("موازٍ للحد الأول (الضلع 1-2)"),
    NORTH_TO_SOUTH("من الشمال إلى الجنوب (أفقي)"),
    EAST_TO_WEST("من الشرق إلى الغرب (عمودي)")
}

data class SoilZone(val id: Int, val type: SoilType, val areaSqM: Double)

data class NamedSoilPolygon(
    val name: String,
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
    val polygonTitle: String,
    val partnerName: String,
    val sharePercentage: Double,
    val actualAreaSqM: Double,
    val equivalentValueSqM: Double,
    val rightSideLengthM: Double,
    val leftSideLengthM: Double,
    val cumulativeRightM: Double,
    val cumulativeLeftM: Double,
    val dividerStart: LatLngPoint?,
    val dividerEnd: LatLngPoint?,
    val fillArgb: Int,
    val strokeRgb: Int,
    val polygonPoints: List<LatLngPoint>
)

object SoilAndPartitionEngine {

    private val slicePalette = listOf(
        Pair(AndroidColor.argb(90, 21, 101, 192), AndroidColor.rgb(13, 71, 161)),
        Pair(AndroidColor.argb(90, 156, 39, 176), AndroidColor.rgb(106, 27, 154)),
        Pair(AndroidColor.argb(90, 0, 131, 143), AndroidColor.rgb(0, 96, 100)),
        Pair(AndroidColor.argb(90, 198, 40, 40), AndroidColor.rgb(183, 28, 28)),
        Pair(AndroidColor.argb(90, 230, 81, 0), AndroidColor.rgb(191, 54, 12)),
        Pair(AndroidColor.argb(90, 40, 53, 147), AndroidColor.rgb(26, 35, 126)),
        Pair(AndroidColor.argb(90, 0, 105, 92), AndroidColor.rgb(0, 77, 64)),
        Pair(AndroidColor.argb(90, 173, 20, 87), AndroidColor.rgb(136, 14, 79)),
        Pair(AndroidColor.argb(90, 85, 139, 47), AndroidColor.rgb(51, 105, 30)),
        Pair(AndroidColor.argb(90, 109, 76, 65), AndroidColor.rgb(62, 39, 35)),
        Pair(AndroidColor.argb(90, 2, 119, 189), AndroidColor.rgb(1, 87, 155))
    )

    // التعرف الذكي على نوع التربة مع تجاهل أرقام الترقيم في بداية الاسم مثل "1- طين درجة أولى" أو "2- حجر"
    fun detectSoilTypeFromName(rawName: String): SoilType? {
        val cleaned = rawName.trim()
            .replace(Regex("^[0-9٠-٩]+\\s*[-–—_.)]+\\s*"), "")
            .replace("أ", "ا")
            .replace("إ", "ا")
            .replace("آ", "ا")
            .replace("ة", "ه")
            .lowercase()

        return when {
            cleaned.contains("مختلط") || cleaned.contains("خليط") -> SoilType.MIXED
            cleaned.contains("حجر") || cleaned.contains("صخر") -> SoilType.STONE
            cleaned.contains("اولى") || cleaned.contains("اول") || cleaned.contains("درجه 1") || cleaned.contains("طين 1") || cleaned.contains("١") -> SoilType.CLAY_1
            cleaned.contains("ثاني") || cleaned.contains("درجه 2") || cleaned.contains("طين 2") || cleaned.contains("٢") -> SoilType.CLAY_2
            cleaned.contains("ثالث") || cleaned.contains("درجه 3") || cleaned.contains("طين 3") || cleaned.contains("٣") -> SoilType.CLAY_3
            cleaned.contains("طين") -> SoilType.CLAY_1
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

    // تحليل وتوليد خطة القرعة العادلة للأنصبة المتفاوتة
    fun buildLotteryRecommendation(partners: List<PartnerShare>, totalWeightedUnits: Double): String {
        val totalShares = partners.sumOf { it.shareUnits }
        if (totalShares <= 0.0 || partners.isEmpty()) return ""

        // البحث عن أفضل عدد حصص قرعة متساوية (من 3 إلى 12 حصة) يطابق نسب الشركاء بأقل فرق
        var bestDivisor = 5
        var bestError = Double.MAX_VALUE
        for (div in 3..12) {
            var err = 0.0
            for (p in partners) {
                val exactLots = (p.shareUnits / totalShares) * div
                err += abs(exactLots - exactLots.roundToInt())
            }
            if (err < bestError) {
                bestError = err
                bestDivisor = div
            }
        }

        val unitValue = totalWeightedUnits / bestDivisor
        return buildString {
            appendLine("🎲 مقترح إجراء القرعة العادلة (توحيد السهام):")
            appendLine("• تُقسّم القيمة الكلية للأرض إلى ($bestDivisor) وحدات قرعة متساوية تماماً، قيمة كل وحدة = ${"%.2f".format(unitValue)} م² مكافئ (طين درجة أولى).")
            for (p in partners) {
                val pct = (p.shareUnits / totalShares) * 100.0
                val exactLots = (p.shareUnits / totalShares) * bestDivisor
                val wholeLots = exactLots.roundToInt()
                val diffLots = exactLots - wholeLots
                val diffDesc = when {
                    abs(diffLots) < 0.03 -> "مطابق تماماً"
                    diffLots > 0 -> "يُضاف له ${"%.2f".format(diffLots)} وحدة ملاصقة بعد السحب"
                    else -> "يُخصم منه ${"%.2f".format(abs(diffLots))} وحدة من طرف حصته"
                }
                appendLine("  - ${p.name} (${"%.2f".format(pct)}%): يستحق ${"%.2f".format(exactLots)} وحدة ← يسحب ($wholeLots) أسهم بالقرعة ($diffDesc).")
            }
            appendLine("• طريقة السحب: تُكتب أرقام الوحدات (1 إلى $bestDivisor) أو اتجاه البداية (من رأس القطعة الأولى)، ومن تخرج له القرعة يأخذ وحداته متجاورة (مضمومة) على التوالي.")
        }
    }

    private fun computePrincipalAxisAngle(polyXY: List<Pair<Double, Double>>): Double {
        val cx = polyXY.map { it.first }.average()
        val cy = polyXY.map { it.second }.average()
        var sxx = 0.0
        var syy = 0.0
        var sxy = 0.0
        for ((x, y) in polyXY) {
            val dx = x - cx
            val dy = y - cy
            sxx += dx * dx
            syy += dy * dy
            sxy += dx * dy
        }
        val angle = 0.5 * atan2(2.0 * sxy, sxx - syy)
        val dirX = cos(angle)
        val dirY = sin(angle)
        return if (dirY > 0.1 || (abs(dirY) <= 0.1 && dirX < 0)) {
            angle + Math.PI
        } else {
            angle
        }
    }

    // تقسيم مجموعة مضلعات متعددة التربة كوحدة واحدة متكاملة
    fun generateMultiPolygonVisualSlices(
        polygons: List<NamedSoilPolygon>,
        weights: Map<SoilType, Double>,
        partners: List<PartnerShare>,
        direction: PartitionDirection
    ): List<VisualPartnerSlice> {
        val validPolys = polygons.filter { it.points.size >= 3 }
        if (validPolys.isEmpty() || partners.isEmpty()) return emptyList()
        val totalShares = partners.sumOf { it.shareUnits }
        if (totalShares <= 0.0) return emptyList()

        data class StripItem(
            val polyIdx: Int,
            val polyName: String,
            val tStart: Double,
            val tEnd: Double,
            val area: Double,
            val weightedValue: Double
        )

        data class PolyContext(
            val polyIdx: Int,
            val name: String,
            val weight: Double,
            val projOuter: List<Pair<Double, Double>>,
            val minT: Double,
            val maxT: Double,
            val cosT: Double,
            val sinT: Double,
            val lat0: Double,
            val lng0: Double,
            val mPerDegLat: Double,
            val mPerDegLng: Double
        )

        val contexts = mutableListOf<PolyContext>()
        val allStrips = mutableListOf<StripItem>()

        for (pIdx in validPolys.indices) {
            val np = validPolys[pIdx]
            val w = weights[np.type] ?: np.type.defaultWeight
            val lat0 = np.points.map { it.lat }.average()
            val lng0 = np.points.map { it.lng }.average()
            val mPerDegLat = 111132.92
            val mPerDegLng = 111412.84 * cos(Math.toRadians(lat0))

            val polyXY = np.points.map {
                Pair((it.lng - lng0) * mPerDegLng, (it.lat - lat0) * mPerDegLat)
            }

            val theta = when (direction) {
                PartitionDirection.ALONG_LAND_AXIS -> computePrincipalAxisAngle(polyXY)
                PartitionDirection.PARALLEL_TO_FIRST_EDGE -> {
                    val p0 = polyXY[0]
                    val p1 = polyXY[1]
                    val edgeAngle = atan2(p1.second - p0.second, p1.first - p0.first)
                    val perp1 = edgeAngle + Math.PI / 2.0
                    val perp2 = edgeAngle - Math.PI / 2.0
                    val cx = polyXY.map { it.first }.average() - p0.first
                    val cy = polyXY.map { it.second }.average() - p0.second
                    if (cx * cos(perp1) + cy * sin(perp1) >= 0) perp1 else perp2
                }
                PartitionDirection.NORTH_TO_SOUTH -> -Math.PI / 2.0
                PartitionDirection.EAST_TO_WEST -> Math.PI
            }

            val cosT = cos(theta)
            val sinT = sin(theta)
            val projOuter = polyXY.map { (x, y) ->
                Pair(x * cosT + y * sinT, -x * sinT + y * cosT)
            }

            val minT = projOuter.minOf { it.first }
            val maxT = projOuter.maxOf { it.first }
            val spanT = maxT - minT
            if (spanT <= 0.05) continue

            val ctx = PolyContext(pIdx, np.name, w, projOuter, minT, maxT, cosT, sinT, lat0, lng0, mPerDegLat, mPerDegLng)
            contexts.add(ctx)

            val steps = 300
            val dt = spanT / steps
            for (i in 0 until steps) {
                val t0 = minT + i * dt
                val t1 = t0 + dt
                val tMid = 0.5 * (t0 + t1)
                val intervals = scanlineIntervals(projOuter, tMid)
                var stripArea = 0.0
                for ((uA, uB) in intervals) {
                    stripArea += (uB - uA).coerceAtLeast(0.0) * dt
                }
                allStrips.add(StripItem(pIdx, np.name, t0, t1, stripArea, stripArea * w))
            }
        }

        val totalWeighted = allStrips.sumOf { it.weightedValue }
        if (totalWeighted <= 0.0) return emptyList()

        val result = mutableListOf<VisualPartnerSlice>()
        var stripCursor = 0
        var accumulatedTarget = 0.0
        var runningWeighted = 0.0

        for (partnerIdx in partners.indices) {
            val partner = partners[partnerIdx]
            val ratio = partner.shareUnits / totalShares
            accumulatedTarget += totalWeighted * ratio
            val colors = slicePalette[partnerIdx % slicePalette.size]

            // قد يمتد نصيب الشريك الواحد داخل مضلع واحد أو يعبر من مضلع إلى المضلع الذي يليه
            val partnerStrips = mutableListOf<StripItem>()
            while (stripCursor < allStrips.size) {
                val st = allStrips[stripCursor]
                partnerStrips.add(st)
                runningWeighted += st.weightedValue
                stripCursor++
                if (partnerIdx < partners.lastIndex && runningWeighted >= accumulatedTarget) {
                    break
                }
            }

            // تجميع شرائح هذا الشريك حسب كل مضلع لمسه
            val byPoly = partnerStrips.groupBy { it.polyIdx }
            for ((polyIdx, pStrips) in byPoly) {
                val ctx = contexts.firstOrNull { it.polyIdx == polyIdx } ?: continue
                val sliceStartT = pStrips.minOf { it.tStart }
                val sliceEndT = pStrips.maxOf { it.tEnd }
                val sliceArea = pStrips.sumOf { it.area }
                val sliceWeightVal = pStrips.sumOf { it.weightedValue }

                fun unprojectToLatLng(t: Double, u: Double): LatLngPoint {
                    val x = t * ctx.cosT - u * ctx.sinT
                    val y = t * ctx.sinT + u * ctx.cosT
                    return LatLngPoint(ctx.lat0 + (y / ctx.mPerDegLat), ctx.lng0 + (x / ctx.mPerDegLng))
                }

                val startIntervals = scanlineIntervals(ctx.projOuter, (sliceStartT + 0.02).coerceAtMost(ctx.maxT - 0.01))
                val endIntervals = scanlineIntervals(ctx.projOuter, (sliceEndT - 0.02).coerceAtLeast(ctx.minT + 0.01))

                var rightLenM = sliceEndT - sliceStartT
                var leftLenM = sliceEndT - sliceStartT
                var divStartLatLng: LatLngPoint? = null
                var divEndLatLng: LatLngPoint? = null

                // حساب المسافة التراكمية من بداية هذا المضلع إلى نهاية الشريحة
                val polyStartIntervals = scanlineIntervals(ctx.projOuter, (ctx.minT + 0.02).coerceAtMost(ctx.maxT - 0.01))
                var cumLeft = sliceEndT - ctx.minT
                var cumRight = sliceEndT - ctx.minT

                if (startIntervals.isNotEmpty() && endIntervals.isNotEmpty()) {
                    val uLeftStart = startIntervals.first().first
                    val uRightStart = startIntervals.last().second
                    val uLeftEnd = endIntervals.first().first
                    val uRightEnd = endIntervals.last().second

                    leftLenM = hypot(sliceEndT - sliceStartT, uLeftEnd - uLeftStart)
                    rightLenM = hypot(sliceEndT - sliceStartT, uRightEnd - uRightStart)

                    if (polyStartIntervals.isNotEmpty()) {
                        cumLeft = hypot(sliceEndT - ctx.minT, uLeftEnd - polyStartIntervals.first().first)
                        cumRight = hypot(sliceEndT - ctx.minT, uRightEnd - polyStartIntervals.last().second)
                    }

                    // نرسم خط الفرز إذا لم يصل إلى نهاية المضلع الكاملة
                    if (sliceEndT < ctx.maxT - 0.15) {
                        divStartLatLng = unprojectToLatLng(sliceEndT, uLeftEnd)
                        divEndLatLng = unprojectToLatLng(sliceEndT, uRightEnd)
                    }
                }

                val clippedProj = clipPolygonBetweenT(ctx.projOuter, sliceStartT, sliceEndT)
                if (clippedProj.size >= 3) {
                    val latLngPoly = clippedProj.map { (t, u) -> unprojectToLatLng(t, u) }
                    result.add(
                        VisualPartnerSlice(
                            polygonTitle = ctx.name,
                            partnerName = partner.name,
                            sharePercentage = ratio * 100.0,
                            actualAreaSqM = sliceArea,
                            equivalentValueSqM = sliceWeightVal,
                            rightSideLengthM = rightLenM,
                            leftSideLengthM = leftLenM,
                            cumulativeRightM = cumRight,
                            cumulativeLeftM = cumLeft,
                            dividerStart = divStartLatLng,
                            dividerEnd = divEndLatLng,
                            fillArgb = colors.first,
                            strokeRgb = colors.second,
                            polygonPoints = latLngPoly
                        )
                    )
                }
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
