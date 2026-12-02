package com.alorwah.surveyor.gps

import android.location.Location

data class AveragedPoint(
    val latitude: Double,
    val longitude: Double,
    val estimatedAccuracyMeters: Float,
    val sampleCount: Int
)

class GpsAverager {
    private val samples = mutableListOf<Location>()

    fun clear() = samples.clear()

    fun addSample(location: Location) {
        // تجاهل القراءات الضعيفة جداً (> 15 متر)
        if (location.accuracy <= 15f) {
            samples.add(location)
        }
    }

    fun computeWeightedAverage(): AveragedPoint? {
        if (samples.isEmpty()) return null
        var sumWeight = 0.0
        var weightedLat = 0.0
        var weightedLng = 0.0
        var bestAccuracy = Float.MAX_VALUE

        for (loc in samples) {
            val acc = loc.accuracy.coerceAtLeast(0.5f).toDouble()
            val weight = 1.0 / (acc * acc)
            weightedLat += loc.latitude * weight
            weightedLng += loc.longitude * weight
            sumWeight += weight
            if (loc.accuracy < bestAccuracy) bestAccuracy = loc.accuracy
        }

        // تحسن الدقة يتناسب عكسياً مع الجذر التربيعي لعدد العينات
        val improvedAcc = (bestAccuracy / kotlin.math.sqrt(samples.size.toDouble())).toFloat()

        return AveragedPoint(
            latitude = weightedLat / sumWeight,
            longitude = weightedLng / sumWeight,
            estimatedAccuracyMeters = improvedAcc,
            sampleCount = samples.size
        )
    }
}
