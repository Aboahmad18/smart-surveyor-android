package com.alorwah.surveyor.io

import android.content.Context
import android.net.Uri
import com.alorwah.surveyor.engine.LatLngPoint
import org.w3c.dom.Element
import java.io.InputStream
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.abs

data class ImportedFeature(
    val name: String,
    val points: List<LatLngPoint>,
    val isPolygon: Boolean
)

object KmzImporter {

    fun importAllFromUri(context: Context, uri: Uri): List<ImportedFeature> {
        val inputStream = context.contentResolver.openInputStream(uri) ?: return emptyList()
        val fileName = uri.lastPathSegment?.lowercase() ?: ""

        return inputStream.use { stream ->
            if (fileName.endsWith(".kmz") || isZipStream(context, uri)) {
                parseKmz(stream)
            } else {
                parseKml(stream)
            }
        }
    }

    private fun isZipStream(context: Context, uri: Uri): Boolean {
        return try {
            context.contentResolver.openInputStream(uri)?.use { s ->
                val header = ByteArray(2)
                s.read(header) == 2 && header[0] == 0x50.toByte() && header[1] == 0x4B.toByte()
            } ?: false
        } catch (e: Exception) {
            false
        }
    }

    private fun parseKmz(inputStream: InputStream): List<ImportedFeature> {
        val allFeatures = mutableListOf<ImportedFeature>()
        ZipInputStream(inputStream).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (!entry.isDirectory && entry.name.lowercase().endsWith(".kml")) {
                    // منع إغلاق مجرى ZipInputStream عند قراءة كل ملف KML داخلي
                    val bytes = zis.readBytes()
                    allFeatures.addAll(parseKml(bytes.inputStream()))
                }
                entry = zis.nextEntry
            }
        }
        return allFeatures
    }

    private fun parseKml(inputStream: InputStream): List<ImportedFeature> {
        val features = mutableListOf<ImportedFeature>()
        try {
            val factory = DocumentBuilderFactory.newInstance()
            val builder = factory.newDocumentBuilder()
            val doc = builder.parse(inputStream)
            val placemarks = doc.getElementsByTagName("Placemark")

            for (i in 0 until placemarks.length) {
                val pm = placemarks.item(i) as? Element ?: continue
                val nameNode = pm.getElementsByTagName("name").item(0)
                val featureName = nameNode?.textContent?.trim()?.takeIf { it.isNotEmpty() }
                    ?: "شكل ${i + 1}"

                val hasPolygonTag = pm.getElementsByTagName("Polygon").length > 0
                val coordNodes = pm.getElementsByTagName("coordinates")

                for (c in 0 until coordNodes.length) {
                    val rawText = coordNodes.item(c).textContent?.trim() ?: continue
                    val pts = parseCoordinateString(rawText)
                    if (pts.size >= 2) {
                        val isPoly = hasPolygonTag || (pts.size >= 3 && isClosedRing(pts))
                        val cleanedPts = removeClosingDuplicate(pts)
                        if (cleanedPts.size >= 2) {
                            features.add(
                                ImportedFeature(
                                    name = featureName,
                                    points = cleanedPts,
                                    isPolygon = isPoly && cleanedPts.size >= 3
                                )
                            )
                        }
                    }
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        return features
    }

    private fun parseCoordinateString(rawText: String): MutableList<LatLngPoint> {
        val points = mutableListOf<LatLngPoint>()
        val tokens = rawText.split(Regex("\\s+"))
        for (token in tokens) {
            val parts = token.split(",")
            if (parts.size >= 2) {
                val lng = parts[0].toDoubleOrNull()
                val lat = parts[1].toDoubleOrNull()
                if (lat != null && lng != null) {
                    points.add(LatLngPoint(lat, lng))
                }
            }
        }
        return points
    }

    private fun isClosedRing(points: List<LatLngPoint>): Boolean {
        if (points.size < 4) return false
        val first = points.first()
        val last = points.last()
        return abs(first.lat - last.lat) < 1e-7 && abs(first.lng - last.lng) < 1e-7
    }

    private fun removeClosingDuplicate(points: MutableList<LatLngPoint>): List<LatLngPoint> {
        if (points.size >= 4 && isClosedRing(points)) {
            points.removeAt(points.size - 1)
        }
        return points
    }
}
