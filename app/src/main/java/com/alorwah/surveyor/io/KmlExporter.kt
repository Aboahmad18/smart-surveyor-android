package com.alorwah.surveyor.io

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.alorwah.surveyor.engine.LatLngPoint
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.util.zip.ZipInputStream

data class ImportedFeature(
    val name: String,
    val points: List<LatLngPoint>,
    val isPolygon: Boolean
)

object KmzImporter {

    fun importAllFromUri(context: Context, uri: Uri): List<ImportedFeature> {
        return try {
            val fileDisplayName = resolveFileNameWithoutExt(context, uri)
            val rawBytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                ?: return emptyList()

            val kmlBytes = if (rawBytes.size >= 4 &&
                rawBytes[0] == 0x50.toByte() &&
                rawBytes[1] == 0x4B.toByte()
            ) {
                extractKmlFromKmz(ByteArrayInputStream(rawBytes)) ?: return emptyList()
            } else {
                rawBytes
            }

            val parsed = parseAllPlacemarks(ByteArrayInputStream(kmlBytes))
            if (parsed.size == 1 && fileDisplayName.isNotBlank()) {
                val single = parsed.first()
                val innerLower = single.name.lowercase()
                val useFileName = innerLower.isBlank() ||
                        innerLower.contains("untitled") ||
                        innerLower.contains("بلا عنوان") ||
                        innerLower.contains("مضلع")
                if (useFileName) {
                    return listOf(single.copy(name = fileDisplayName))
                }
            }
            parsed
        } catch (e: Exception) {
            emptyList()
        }
    }

    private fun resolveFileNameWithoutExt(context: Context, uri: Uri): String {
        var name = ""
        try {
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (nameIdx >= 0 && cursor.moveToFirst()) {
                    name = cursor.getString(nameIdx) ?: ""
                }
            }
        } catch (_: Exception) {
        }
        if (name.isBlank()) {
            name = uri.lastPathSegment ?: ""
        }
        return name.substringAfterLast('/').substringBeforeLast('.').trim()
    }

    private fun extractKmlFromKmz(inputStream: InputStream): ByteArray? {
        ZipInputStream(inputStream).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (!entry.isDirectory && entry.name.lowercase().endsWith(".kml")) {
                    return zis.readBytes()
                }
                entry = zis.nextEntry
            }
        }
        return null
    }

    private fun parseAllPlacemarks(kmlStream: InputStream): List<ImportedFeature> {
        val features = mutableListOf<ImportedFeature>()
        val factory = XmlPullParserFactory.newInstance()
        factory.isNamespaceAware = true
        val parser = factory.newPullParser()
        parser.setInput(kmlStream, "UTF-8")

        var insidePlacemark = false
        var currentName = ""
        var insidePolygon = false
        var insideLineString = false
        var counter = 1

        var eventType = parser.eventType
        while (eventType != XmlPullParser.END_DOCUMENT) {
            val tagName = parser.name?.lowercase() ?: ""
            when (eventType) {
                XmlPullParser.START_TAG -> {
                    when (tagName) {
                        "placemark" -> {
                            insidePlacemark = true
                            currentName = ""
                            insidePolygon = false
                            insideLineString = false
                        }
                        "name" -> {
                            if (insidePlacemark) {
                                currentName = parser.nextText().trim()
                            }
                        }
                        "polygon" -> {
                            if (insidePlacemark) insidePolygon = true
                        }
                        "linestring" -> {
                            if (insidePlacemark) insideLineString = true
                        }
                        "coordinates" -> {
                            if (insidePlacemark && (insidePolygon || insideLineString)) {
                                val rawCoords = parser.nextText().trim()
                                val pts = parseCoordinateString(rawCoords, isPolygon = insidePolygon)
                                if (pts.size >= 2) {
                                    val finalName = currentName.ifEmpty {
                                        if (insidePolygon) "مضلع $counter" else "خط $counter"
                                    }
                                    features.add(
                                        ImportedFeature(
                                            name = finalName,
                                            points = pts,
                                            isPolygon = insidePolygon
                                        )
                                    )
                                    counter++
                                }
                            }
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    when (tagName) {
                        "placemark" -> insidePlacemark = false
                        "polygon" -> insidePolygon = false
                        "linestring" -> insideLineString = false
                    }
                }
            }
            eventType = parser.next()
        }
        return features
    }

    private fun parseCoordinateString(raw: String, isPolygon: Boolean): List<LatLngPoint> {
        val result = mutableListOf<LatLngPoint>()
        val tokens = raw.split(Regex("\\s+")).filter { it.isNotBlank() }
        for (token in tokens) {
            val parts = token.split(",")
            if (parts.size >= 2) {
                val lng = parts[0].toDoubleOrNull()
                val lat = parts[1].toDoubleOrNull()
                if (lat != null && lng != null) {
                    result.add(LatLngPoint(lat = lat, lng = lng))
                }
            }
        }
        if (isPolygon && result.size > 3) {
            val first = result.first()
            val last = result.last()
            if (first.lat == last.lat && first.lng == last.lng) {
                result.removeAt(result.lastIndex)
            }
        }
        return result
    }
}
