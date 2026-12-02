package com.alorwah.surveyor.engine

enum class SoilType(val arabicName: String, val defaultWeight: Double, val colorHex: Int) {
    CLAY_1("طين درجة أولى", 1.00, 0x662E7D32),
    CLAY_2("طين درجة ثانية", 0.80, 0x66558B2F),
    CLAY_3("طين درجة ثالثة", 0.60, 0x669E9D24),
    MIXED("مختلط (طين وحجر)", 0.40, 0x66EF6C00),
    STONE("حجر", 0.15, 0x66616161)
}

data class SoilZone(
    val id: Int,
    val type: SoilType,
    val areaSqM: Double
)

data class PartnerShare(
    val name: String,
    val shareUnits: Double // أسهم أو نسب (مثلاً 2، 1، أو نسبة مئوية)
)

data class PartnerAllocation(
    val partnerName: String,
    val sharePercentage: Double,
    val entitledEquivalentUnits: Double,
    val equivalentAreaInClay1SqM: Double,
    val equivalentAreaInMixedSqM: Double
)

object SoilAndPartitionEngine {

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

        // حساب إجمالي الوحدات القياسية للأرض بناءً على وزن كل نوع تربة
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
