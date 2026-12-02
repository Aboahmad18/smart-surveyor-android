package com.alorwah.surveyor.io

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.alorwah.surveyor.engine.LatLngPoint
import java.io.File

object KmlExporter {

    fun exportAndShareKml(
        context: Context,
        title: String,
        points: List<LatLngPoint>,
        isPolygon: Boolean,
        description: String
    ) {
        if (points.isEmpty()) return

        val coordsBuilder = StringBuilder()
        points.forEach { pt ->
            coordsBuilder.append("${pt.lng},${pt.lat},0 ")
        }
        if (isPolygon && points.size >= 3) {
            coordsBuilder.append("${points[0].lng},${points[0].lat},0")
        }

        val geometryTag = if (isPolygon) {
            """
            <Polygon>
              <outerBoundaryIs>
                <LinearRing>
                  <coordinates>${coordsBuilder.toString().trim()}</coordinates>
                </LinearRing>
              </outerBoundaryIs>
            </Polygon>
            """.trimIndent()
        } else {
            """
            <LineString>
              <coordinates>${coordsBuilder.toString().trim()}</coordinates>
            </LineString>
            """.trimIndent()
        }

        val kmlContent = """
            <?xml version="1.0" encoding="UTF-8"?>
            <kml xmlns="http://www.opengis.net/kml/2.2">
              <Document>
                <name>$title</name>
                <Placemark>
                  <name>$title</name>
                  <description><![CDATA[$description]]></description>
                  $geometryTag
                </Placemark>
              </Document>
            </kml>
        """.trimIndent()

        val exportDir = File(context.cacheDir, "exports").apply { mkdirs() }
        val file = File(exportDir, "${title.replace(" ", "_")}.kml")
        file.writeText(kmlContent, Charsets.UTF_8)

        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file
        )

        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "application/vnd.google-earth.kml+xml"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(shareIntent, "تصدير / مشاركة ملف KML"))
    }
}
