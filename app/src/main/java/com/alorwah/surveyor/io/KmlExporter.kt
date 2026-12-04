package com.alorwah.surveyor.io

import android.content.Context
import android.content.Intent
import android.graphics.Color as AndroidColor
import androidx.core.content.FileProvider
import com.alorwah.surveyor.engine.LatLngPoint
import com.alorwah.surveyor.engine.VisualPartnerSlice
import java.io.File

object KmlExporter {

    private fun toKmlColor(argb: Int): String {
        val a = AndroidColor.alpha(argb)
        val r = AndroidColor.red(argb)
        val g = AndroidColor.green(argb)
        val b = AndroidColor.blue(argb)
        return "%02x%02x%02x%02x".format(a, b, g, r)
    }

    private fun escapeXml(text: String): String {
        return text.replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
    }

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

        val safeTitle = escapeXml(title)
        val safeDesc = escapeXml(description)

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

        shareKmlString(context, title, kmlContent)
    }

    fun exportPartitionSlicesKml(
        context: Context,
        projectTitle: String,
        slices: List<VisualPartnerSlice>,
        summaryReport: String = ""
    ) {
        if (slices.isEmpty()) return

        val placemarksBuilder = StringBuilder()

        for (idx in slices.indices) {
            val sl = slices[idx]
            if (sl.polygonPoints.size < 3) continue

            val coords = StringBuilder()
            for (pt in sl.polygonPoints) {
                coords.append("${pt.lng},${pt.lat},0 ")
            }
            val first = sl.polygonPoints.first()
            coords.append("${first.lng},${first.lat},0")

            val kmlFill = toKmlColor(sl.fillArgb)
            val kmlStroke = toKmlColor(sl.strokeRgb)
            val sliceName = escapeXml("${idx + 1}. ${sl.partnerName} (${sl.polygonTitle})")
            val sliceDesc = escapeXml(
                "القطعة: ${sl.polygonTitle}\n" +
                "الشريك/السهم: ${sl.partnerName} (${"%.2f".format(sl.sharePercentage)}%)\n" +
                "المساحة الفعلية: ${"%.2f".format(sl.actualAreaSqM)} م²\n" +
                "القيمة المكافئة: ${"%.2f".format(sl.equivalentValueSqM)} م²\n" +
                "طول الحد الأول: ${"%.2f".format(sl.leftSideLengthM)} م | طول الحد الثاني: ${"%.2f".format(sl.rightSideLengthM)} م"
            )

            placemarksBuilder.appendLine(
                """
                <Placemark>
                  <name>$sliceName</name>
                  <description>$sliceDesc</description>
                  <Style>
                    <LineStyle>
                      <color>$kmlStroke</color>
                      <width>3</width>
                    </LineStyle>
                    <PolyStyle>
                      <color>$kmlFill</color>
                    </PolyStyle>
                  </Style>
                  <Polygon>
                    <tessellate>1</tessellate>
                    <outerBoundaryIs>
                      <LinearRing>
                        <coordinates>${coords.toString().trim()}</coordinates>
                      </LinearRing>
                    </outerBoundaryIs>
                  </Polygon>
                </Placemark>
                """.trimIndent()
            )

            // تصدير نقاط علامات الفرز الميدانية (الأوتاد) على طرفي الخط الفاصل
            val p1 = sl.dividerStart
            val p2 = sl.dividerEnd
            if (p1 != null && p2 != null) {
                val peg1Name = escapeXml("علامة فرز (${sl.partnerName}) - حد 1: ${"%.2f".format(sl.cumulativeLeftM)} م")
                val peg2Name = escapeXml("علامة فرز (${sl.partnerName}) - حد 2: ${"%.2f".format(sl.cumulativeRightM)} م")

                placemarksBuilder.appendLine(
                    """
                    <Placemark>
                      <name>$peg1Name</name>
                      <description>المسافة التراكمية من رأس القطعة على الحد الأول = ${"%.2f".format(sl.cumulativeLeftM)} م</description>
                      <Point>
                        <coordinates>${p1.lng},${p1.lat},0</coordinates>
                      </Point>
                    </Placemark>
                    <Placemark>
                      <name>$peg2Name</name>
                      <description>المسافة التراكمية من رأس القطعة على الحد الثاني = ${"%.2f".format(sl.cumulativeRightM)} م</description>
                      <Point>
                        <coordinates>${p2.lng},${p2.lat},0</coordinates>
                      </Point>
                    </Placemark>
                    """.trimIndent()
                )
            }
        }

        val safeProject = escapeXml(projectTitle)
        val safeSummary = escapeXml(summaryReport)

        val kmlContent = """
            <?xml version="1.0" encoding="UTF-8"?>
            <kml xmlns="http://www.opengis.net/kml/2.2">
              <Document>
                <name>$safeProject</name>
                <description>$safeSummary</description>
                $placemarksBuilder
              </Document>
            </kml>
        """.trimIndent()

        shareKmlString(context, projectTitle, kmlContent)
    }

    private fun shareKmlString(context: Context, title: String, kmlContent: String) {
        val exportDir = File(context.cacheDir, "kml_exports")
        if (!exportDir.exists()) exportDir.mkdirs()

        val cleanFileName = title.replace(Regex("[^a-zA-Z0-9\\u0600-\\u06FF_-]"), "_").ifBlank { "survey_partition" }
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
        context.startActivity(Intent.createChooser(shareIntent, "مشاركة مخطط القسمة KML"))
    }
}
