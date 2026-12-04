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
        description: String = ""
    ) {
        if (points.size < 2) return

        val coordsBuilder = StringBuilder()
        for (pt in points) {
            coordsBuilder.append("${pt.lng},${pt.lat},0 ")
        }
        if (isPolygon && points.size >= 3) {
            val first = points.first()
            coordsBuilder.append("${first.lng},${first.lat},0")
        }

        val geometryXml = if (isPolygon && points.size >= 3) {
            """
            <Polygon>
              <tessellate>1</tessellate>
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
              <tessellate>1</tessellate>
              <coordinates>${coordsBuilder.toString().trim()}</coordinates>
            </LineString>
            """.trimIndent()
        }

        val safeTitle = title.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        val safeDesc = description.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

        val kmlContent = """
            <?xml version="1.0" encoding="UTF-8"?>
            <kml xmlns="http://www.opengis.net/kml/2.2">
              <Document>
                <name>$safeTitle</name>
                <Placemark>
                  <name>$safeTitle</name>
                  <description>$safeDesc</description>
                  $geometryXml
                </Placemark>
              </Document>
            </kml>
        """.trimIndent()

        val exportDir = File(context.cacheDir, "kml_exports")
        if (!exportDir.exists()) exportDir.mkdirs()

        val cleanFileName = title.replace(Regex("[^a-zA-Z0-9\\u0600-\\u06FF_-]"), "_").ifBlank { "survey_export" }
        val kmlFile = File(exportDir, "$cleanFileName.kml")
        kmlFile.writeText(kmlContent, Charsets.UTF_8)

        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            kmlFile
        )

        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "application/vnd.google-earth.kml+xml"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(shareIntent, "مشاركة ملف KML"))
    }
}
