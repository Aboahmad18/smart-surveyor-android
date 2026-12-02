package com.alorwah.surveyor.io

import android.content.Context
import android.net.Uri
import com.alorwah.surveyor.engine.LatLngPoint
import java.io.InputStream
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory

object KmzImporter {

    fun importFromUri(context: Context, uri: Uri): List<LatLngPoint> {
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

    private fun parseKmz(inputStream: InputStream): List<LatLngPoint> {
        ZipInputStream(inputStream).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (!entry.isDirectory && entry.name.lowercase().endsWith(".kml")) {
                    return parseKml(zis)
                }
                entry = zis.nextEntry
            }
        }
        return emptyList()
    }

    private fun parseKml(inputStream: InputStream): List<LatLngPoint> {
        val points = mutableListOf<LatLngPoint>()
        try {
            val factory = DocumentBuilderFactory.newInstance()
            val builder = factory.newDocumentBuilder()
            val doc = builder.parse(inputStream)
            val coordNodes = doc.getElementsByTagName("coordinates")

            for (i in 0 until coordNodes.length) {
                val rawText = coordNodes.item(i).textContent?.trim() ?: continue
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
                // أخذ أول مضلع صالح (Polygon / LineString)
                if (points.size >= 3) break
            }

            // إزالة النقطة الأخيرة إذا كانت مطابقة للأولى (نقطة إغلاق KML)
            if (points.size >= 4) {
                val first = points.first()
                val last = points.last()
                if (kotlin.math.abs(first.lat - last.lat) < 1e-7 &&
                    kotlin.math.abs(first.lng - last.lng) < 1e-7
                ) {
                    points.removeAt(points.size - 1)
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        return points
    }
}
