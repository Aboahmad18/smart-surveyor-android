package com.alorwah.surveyor.engine

import android.graphics.Color as AndroidColor

enum class SoilType(
    val arabicName: String,
    val defaultWeight: Double,
    val fillArgb: Int,
    val strokeRgb: Int
) {
    CLAY_1(
        "طين درجة أولى", 1.00,
        AndroidColor.argb(75, 46, 125, 50),
        AndroidColor.rgb(46, 125, 50)
    ),
    CLAY_2(
        "طين درجة ثانية", 0.80,
        AndroidColor.argb(75, 104, 159, 56),
        AndroidColor.rgb(104, 159, 56)
    ),
    CLAY_3(
        "طين درجة ثالثة", 0.60,
        AndroidColor.argb(75, 192, 202, 51),
        AndroidColor.rgb(175, 180, 43)
    ),
    MIXED(
        "مختلط (طين وحجر)", 0.40,
        AndroidColor.argb(75, 239, 108, 0),
        AndroidColor.rgb(239, 108, 0)
    ),
    STONE(
        "حجر", 0.15,
        AndroidColor.argb(75, 117, 117, 117),
        AndroidColor.rgb(97, 97, 97)
    )
}

data class SoilZone(
    val id: Int,
    val type: SoilType,
    val areaSqM: Double
)

data class PartnerShare(
    val name: String,
    val shareUnits: Double
)

data class PartnerAllocation(
    val partnerName: String,
    val sharePercentage: Double,
    val entitledEquivalentUnits: Double,
    val equivalentAreaInClay1SqM: Double,
    val equivalentAreaInMixedSqM: Double
)

object SoilAndPartitionEngine {

    // التعرف التلقائي على نوع التربة من اسم المضلع في Google Earth Pro
    fun detectSoilTypeFromName(rawName: String): SoilType? {
        val n = rawName.trim()
            .replace("أ", "ا")
            .replace("إ", "ا")
            .replace("آ", "ا")
            .replace("ة", "ه")
            .lowercase()

        return when {
            n.contains("مختلط") || n.contains("خليط") -> SoilType.MIXED
            n.contains("حجر") || n.contains("صخر") -> SoilType.STONE
            n.contains("اولى") || n.contains("اول") || n.contains("1") || n.contains("١") -> SoilType.CLAY_1
            n.contains("ثاني") || n.contains("2") || n.contains("٢") -> SoilType.CLAY_2
            n.contains("ثالث") || n.contains("3") || n.contains("٣") -> SoilType.CLAY_3
            n.contains("طين") -> SoilType.CLAY_1 // إذا كُتب "طين" فقط بدون درجة يُعتبر درجة أولى
            else -> null
        }
    }

    fun summarizeSoils(zones: List<SoilZone>): Map<SoilType, Double> {
        val summary = SoilType.values().associateWith { 0.0 }.toMutableMap()
        for (z in zones) {
            summary[z.type] = (summary[z.type] ?: 0.0) + z.areaSqM
        }
        return summary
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
}
