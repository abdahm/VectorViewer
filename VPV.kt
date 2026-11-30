
package com.abd.xmlviewer

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.util.Xml
import android.view.View
import androidx.core.graphics.PathParser
import org.xmlpull.v1.XmlPullParser
import java.io.StringReader
import java.util.Locale
import kotlin.math.min

private data class ViewGradStop(val offset: Float, val color: Int)
private data class ViewGradSpec(
    val id: String? = null,
    val startX: Float,
    val startY: Float,
    val endX: Float,
    val endY: Float,
    val stops: List<ViewGradStop>
)
private data class ViewPathItem(
    val path: Path,
    val fillColor: Int?,
    val fillGradient: ViewGradSpec?,
    val strokeColor: Int?,
    val strokeWidth: Float,
    val strokeCap: Paint.Cap = Paint.Cap.ROUND,
    val strokeJoin: Paint.Join = Paint.Join.ROUND
)
private data class GroupStyleState(
    val fill: String?,
    val stroke: String?,
    val strokeWidth: Float?,
    val strokeCap: Paint.Cap?,
    val strokeJoin: Paint.Join?,
    val matrix: Matrix
)

class VectorPreviewView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var viewportX = 0f
    private var viewportY = 0f
    private var viewportWidth = 24f
    private var viewportHeight = 24f
    private val items = mutableListOf<ViewPathItem>()
    private var errorMessage: String? = null

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val errorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.RED
        textSize = 36f
        textAlign = Paint.Align.CENTER
    }

    fun renderVectorXml(xmlContent: String) {
        items.clear()
        errorMessage = null
        viewportX = 0f
        viewportY = 0f
        viewportWidth = 24f
        viewportHeight = 24f

        if (xmlContent.isBlank()) {
            invalidate()
            return
        }

        try {
            val defsGradients = parseSvgDefsGradients(xmlContent)
            val cssClasses = parseSvgStyleClasses(xmlContent)

            val parser = Xml.newPullParser()
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
            parser.setInput(StringReader(xmlContent))

            var isSvgDocument = false
            var inDefs = false
            val groupStack = ArrayDeque<GroupStyleState>()

            var currentPath: Path? = null
            var currentFillColor: Int? = null
            var currentFillGradient: ViewGradSpec? = null
            var currentStrokeColor: Int? = null
            var currentStrokeWidth = 1f
            var currentStrokeCap = Paint.Cap.ROUND
            var currentStrokeJoin = Paint.Join.ROUND
            var insideFillAttr = false

            var inGradient = false
            var gradStartX = 0f
            var gradStartY = 0f
            var gradEndX = 0f
            var gradEndY = 0f
            val gradStops = mutableListOf<ViewGradStop>()

            fun finalizeCurrentPath() {
                val p = currentPath ?: return
                val finalGrad = if (gradStops.isNotEmpty()) {
                    ViewGradSpec(
                        startX = gradStartX,
                        startY = gradStartY,
                        endX = gradEndX,
                        endY = gradEndY,
                        stops = gradStops.sortedBy { it.offset }.toList()
                    )
                } else currentFillGradient

                items.add(
                    ViewPathItem(
                        path = p,
                        fillColor = if (finalGrad == null) currentFillColor else null,
                        fillGradient = finalGrad,
                        strokeColor = currentStrokeColor,
                        strokeWidth = currentStrokeWidth,
                        strokeCap = currentStrokeCap,
                        strokeJoin = currentStrokeJoin
                    )
                )

                currentPath = null
                currentFillColor = null
                currentFillGradient = null
                currentStrokeColor = null
                currentStrokeWidth = 1f
                currentStrokeCap = Paint.Cap.ROUND
                currentStrokeJoin = Paint.Join.ROUND
                insideFillAttr = false
                inGradient = false
                gradStops.clear()
            }

            fun inheritedFill(): String? {
                for (g in groupStack.asReversed()) {
                    if (!g.fill.isNullOrBlank()) return g.fill
                }
                return null
            }

            fun inheritedStroke(): String? {
                for (g in groupStack.asReversed()) {
                    if (!g.stroke.isNullOrBlank()) return g.stroke
                }
                return null
            }

            fun inheritedStrokeWidth(): Float {
                for (g in groupStack.asReversed()) {
                    if (g.strokeWidth != null) return g.strokeWidth
                }
                return 1f
            }

            fun inheritedStrokeCap(): Paint.Cap {
                for (g in groupStack.asReversed()) {
                    if (g.strokeCap != null) return g.strokeCap
                }
                return Paint.Cap.ROUND
            }

            fun inheritedStrokeJoin(): Paint.Join {
                for (g in groupStack.asReversed()) {
                    if (g.strokeJoin != null) return g.strokeJoin
                }
                return Paint.Join.ROUND
            }

            fun inheritedMatrix(): Matrix {
                val combined = Matrix()
                for (g in groupStack) {
                    if (!g.matrix.isIdentity) {
                        combined.preConcat(g.matrix)
                    }
                }
                return combined
            }

            fun startShapePath(path: Path) {
                finalizeCurrentPath()

                val transformMatrix = parseSvgTransform(parser.getAttributeValue(null, "transform"))
                if (!transformMatrix.isIdentity) {
                    path.transform(transformMatrix)
                }

                val parentMatrix = inheritedMatrix()
                if (!parentMatrix.isIdentity) {
                    path.transform(parentMatrix)
                }

                val classAttr = parser.getAttributeValue(null, "class").orEmpty()
                val mergedClassStyles = mutableMapOf<String, String>()
                if (classAttr.isNotBlank()) {
                    classAttr.trim().split(Regex("\\s+")).forEach { cls ->
                        cssClasses[cls]?.let { mergedClassStyles.putAll(it) }
                    }
                }

                val inlineStyleMap = parseStyle(parser.getAttributeValue(null, "style"))
                val styleMap = mergedClassStyles + inlineStyleMap

                val fillTypeAttr = parser.getAttributeValue(null, "fillType")
                    ?: parser.getAttributeValue(null, "fill-rule")
                    ?: styleMap["fill-rule"]
                path.fillType = if (
                    fillTypeAttr.equals("evenOdd", ignoreCase = true) ||
                    fillTypeAttr.equals("evenodd", ignoreCase = true)
                ) {
                    Path.FillType.EVEN_ODD
                } else {
                    Path.FillType.WINDING
                }

                val rawFill = (
                    parser.getAttributeValue(null, "fillColor")
                        ?: parser.getAttributeValue(null, "fill")
                        ?: styleMap["fill"]
                        ?: inheritedFill()
                    )?.trim()

                val gradId = extractUrlId(rawFill)
                if (gradId != null && defsGradients.containsKey(gradId)) {
                    currentFillGradient = defsGradients[gradId]
                    currentFillColor = null
                } else if (rawFill == null && isSvgDocument) {
                    currentFillColor = Color.BLACK
                    currentFillGradient = null
                } else {
                    currentFillColor = parseColorSafe(rawFill, isSvgDocument)
                    currentFillGradient = null
                }

                val rawStroke = (
                    parser.getAttributeValue(null, "strokeColor")
                        ?: parser.getAttributeValue(null, "stroke")
                        ?: styleMap["stroke"]
                        ?: inheritedStroke()
                    )?.trim()
                currentStrokeColor = parseColorSafe(rawStroke, isSvgDocument)

                val rawStrokeWidth = (
                    parser.getAttributeValue(null, "strokeWidth")
                        ?: parser.getAttributeValue(null, "stroke-width")
                        ?: styleMap["stroke-width"]
                    )?.replace("px", "")?.toFloatOrNull()
                currentStrokeWidth = rawStrokeWidth ?: inheritedStrokeWidth()

                val capRaw = parser.getAttributeValue(null, "strokeLineCap")
                    ?: styleMap["stroke-linecap"]
                currentStrokeCap = parseStrokeCap(capRaw) ?: inheritedStrokeCap()

                val joinRaw = parser.getAttributeValue(null, "strokeLineJoin")
                    ?: styleMap["stroke-linejoin"]
                currentStrokeJoin = parseStrokeJoin(joinRaw) ?: inheritedStrokeJoin()

                currentPath = path
            }

            var eventType = parser.eventType
            while (eventType != XmlPullParser.END_DOCUMENT) {
                when (eventType) {
                    XmlPullParser.START_TAG -> {
                        when (parser.name) {
                            "defs" -> inDefs = true
                            "vector" -> {
                                isSvgDocument = false
                                viewportX = 0f
                                viewportY = 0f
                                viewportWidth = parser.getAttributeValue(null, "viewportWidth")?.toFloatOrNull() ?: 24f
                                viewportHeight = parser.getAttributeValue(null, "viewportHeight")?.toFloatOrNull() ?: 24f
                            }
                            "svg" -> {
                                isSvgDocument = true
                                val viewBox = parser.getAttributeValue(null, "viewBox")
                                if (!viewBox.isNullOrBlank()) {
                                    val parts = viewBox.trim().split(Regex("[\\s,]+"))
                                    if (parts.size == 4) {
                                        viewportX = parts[0].toFloatOrNull() ?: 0f
                                        viewportY = parts[1].toFloatOrNull() ?: 0f
                                        viewportWidth = (parts[2].toFloatOrNull() ?: 24f).coerceAtLeast(1f)
                                        viewportHeight = (parts[3].toFloatOrNull() ?: 24f).coerceAtLeast(1f)
                                    }
                                } else {
                                    viewportX = 0f
                                    viewportY = 0f
                                    viewportWidth = (parser.getAttributeValue(null, "width")?.replace("px", "")?.toFloatOrNull() ?: 24f).coerceAtLeast(1f)
                                    viewportHeight = (parser.getAttributeValue(null, "height")?.replace("px", "")?.toFloatOrNull() ?: 24f).coerceAtLeast(1f)
                                }
                            }
                            "g", "group" -> {
                                if (!inDefs) {
                                    val styleMap = parseStyle(parser.getAttributeValue(null, "style"))
                                    val groupMatrix = Matrix()

                                    val svgTransform = parser.getAttributeValue(null, "transform")
                                    if (!svgTransform.isNullOrBlank()) {
                                        groupMatrix.preConcat(parseSvgTransform(svgTransform))
                                    }

                                    val pivotX = parser.getAttributeValue(null, "pivotX")?.toFloatOrNull() ?: 0f
                                    val pivotY = parser.getAttributeValue(null, "pivotY")?.toFloatOrNull() ?: 0f
                                    val rotation = parser.getAttributeValue(null, "rotation")?.toFloatOrNull() ?: 0f
                                    val scaleX = parser.getAttributeValue(null, "scaleX")?.toFloatOrNull() ?: 1f
                                    val scaleY = parser.getAttributeValue(null, "scaleY")?.toFloatOrNull() ?: 1f
                                    val translateX = parser.getAttributeValue(null, "translateX")?.toFloatOrNull() ?: 0f
                                    val translateY = parser.getAttributeValue(null, "translateY")?.toFloatOrNull() ?: 0f

                                    if (translateX != 0f || translateY != 0f) {
                                        groupMatrix.preTranslate(translateX, translateY)
                                    }
                                    if (rotation != 0f) {
                                        groupMatrix.preRotate(rotation, pivotX, pivotY)
                                    }
                                    if (scaleX != 1f || scaleY != 1f) {
                                        groupMatrix.preScale(scaleX, scaleY, pivotX, pivotY)
                                    }

                                    groupStack.addLast(
                                        GroupStyleState(
                                            fill = parser.getAttributeValue(null, "fill") ?: styleMap["fill"],
                                            stroke = parser.getAttributeValue(null, "stroke") ?: styleMap["stroke"],
                                            strokeWidth = (parser.getAttributeValue(null, "stroke-width") ?: styleMap["stroke-width"])
                                                ?.replace("px", "")?.toFloatOrNull(),
                                            strokeCap = parseStrokeCap(styleMap["stroke-linecap"]),
                                            strokeJoin = parseStrokeJoin(styleMap["stroke-linejoin"]),
                                            matrix = groupMatrix
                                        )
                                    )
                                }
                            }
                            "path" -> {
                                if (!inDefs) {
                                    val d = parser.getAttributeValue(null, "pathData")
                                        ?: parser.getAttributeValue(null, "d")
                                    if (!d.isNullOrBlank()) {
                                        startShapePath(PathParser.createPathFromPathData(d))
                                    }
                                }
                            }
                            "circle" -> {
                                if (!inDefs) {
                                    val cx = parser.getAttributeValue(null, "cx")?.toFloatOrNull() ?: 0f
                                    val cy = parser.getAttributeValue(null, "cy")?.toFloatOrNull() ?: 0f
                                    val r = parser.getAttributeValue(null, "r")?.toFloatOrNull() ?: 0f
                                    if (r > 0f) {
                                        startShapePath(Path().apply { addCircle(cx, cy, r, Path.Direction.CW) })
                                    }
                                }
                            }
                            "ellipse" -> {
                                if (!inDefs) {
                                    val cx = parser.getAttributeValue(null, "cx")?.toFloatOrNull() ?: 0f
                                    val cy = parser.getAttributeValue(null, "cy")?.toFloatOrNull() ?: 0f
                                    val rx = parser.getAttributeValue(null, "rx")?.toFloatOrNull() ?: 0f
                                    val ry = parser.getAttributeValue(null, "ry")?.toFloatOrNull() ?: 0f
                                    if (rx > 0f && ry > 0f) {
                                        startShapePath(
                                            Path().apply {
                                                addOval(RectF(cx - rx, cy - ry, cx + rx, cy + ry), Path.Direction.CW)
                                            }
                                        )
                                    }
                                }
                            }
                            "rect" -> {
                                if (!inDefs) {
                                    val x = parser.getAttributeValue(null, "x")?.toFloatOrNull() ?: 0f
                                    val y = parser.getAttributeValue(null, "y")?.toFloatOrNull() ?: 0f
                                    val w = parser.getAttributeValue(null, "width")?.toFloatOrNull() ?: 0f
                                    val h = parser.getAttributeValue(null, "height")?.toFloatOrNull() ?: 0f
                                    val rx = parser.getAttributeValue(null, "rx")?.toFloatOrNull() ?: 0f
                                    val ry = parser.getAttributeValue(null, "ry")?.toFloatOrNull() ?: rx
                                    if (w > 0f && h > 0f) {
                                        startShapePath(
                                            Path().apply {
                                                addRoundRect(RectF(x, y, x + w, y + h), rx, ry, Path.Direction.CW)
                                            }
                                        )
                                    }
                                }
                            }
                            "line" -> {
                                if (!inDefs) {
                                    val x1 = parser.getAttributeValue(null, "x1")?.toFloatOrNull() ?: 0f
                                    val y1 = parser.getAttributeValue(null, "y1")?.toFloatOrNull() ?: 0f
                                    val x2 = parser.getAttributeValue(null, "x2")?.toFloatOrNull() ?: 0f
                                    val y2 = parser.getAttributeValue(null, "y2")?.toFloatOrNull() ?: 0f
                                    startShapePath(
                                        Path().apply {
                                            moveTo(x1, y1)
                                            lineTo(x2, y2)
                                        }
                                    )
                                }
                            }
                            "polygon", "polyline" -> {
                                if (!inDefs) {
                                    val pts = parser.getAttributeValue(null, "points")
                                        ?.trim()
                                        ?.split(Regex("[\\s,]+"))
                                        ?.mapNotNull { it.toFloatOrNull() }
                                        .orEmpty()
                                    if (pts.size >= 4) {
                                        val p = Path().apply {
                                            moveTo(pts[0], pts[1])
                                            var i = 2
                                            while (i + 1 < pts.size) {
                                                lineTo(pts[i], pts[i + 1])
                                                i += 2
                                            }
                                            if (parser.name == "polygon") close()
                                        }
                                        startShapePath(p)
                                    }
                                }
                            }
                            "attr" -> {
                                val attrName = parser.getAttributeValue(null, "name").orEmpty()
                                if (attrName.endsWith("fillColor")) {
                                    insideFillAttr = true
                                }
                            }
                            "gradient" -> {
                                if (insideFillAttr) {
                                    inGradient = true
                                    gradStartX = parser.getAttributeValue(null, "startX")?.toFloatOrNull() ?: 0f
                                    gradStartY = parser.getAttributeValue(null, "startY")?.toFloatOrNull() ?: 0f
                                    gradEndX = parser.getAttributeValue(null, "endX")?.toFloatOrNull() ?: viewportWidth
                                    gradEndY = parser.getAttributeValue(null, "endY")?.toFloatOrNull() ?: viewportHeight
                                    gradStops.clear()
                                }
                            }
                            "item" -> {
                                if (inGradient) {
                                    val itemColor = parseColorSafe(parser.getAttributeValue(null, "color"), isSvgDocument)
                                    val offRaw = parser.getAttributeValue(null, "offset")?.toFloatOrNull()
                                        ?: gradStops.size.toFloat()
                                    if (itemColor != null) {
                                        gradStops.add(ViewGradStop(offRaw.coerceIn(0f, 1f), itemColor))
                                    }
                                }
                            }
                        }
                    }

                    XmlPullParser.END_TAG -> {
                        when (parser.name) {
                            "defs" -> inDefs = false
                            "g", "group" -> if (!inDefs && groupStack.isNotEmpty()) groupStack.removeLast()
                            "gradient" -> inGradient = false
                            "attr" -> {
                                val attrName = parser.getAttributeValue(null, "name").orEmpty()
                                if (attrName.endsWith("fillColor")) {
                                    insideFillAttr = false
                                    inGradient = false
                                }
                            }
                            "path", "circle", "ellipse", "rect", "line", "polygon", "polyline" -> finalizeCurrentPath()
                        }
                    }
                }
                eventType = parser.next()
            }

            finalizeCurrentPath()

            if (items.isEmpty()) {
                errorMessage = "রেন্ডার করার মতো কোনো SVG/Vector শেপ পাওয়া যায়নি"
            }
        } catch (_: Throwable) {
            errorMessage = "SVG/XML পার্স ত্রুটি"
        }

        invalidate()
    }

    private fun parseStrokeCap(raw: String?): Paint.Cap? {
        return when (raw?.trim()?.lowercase(Locale.US)) {
            "butt" -> Paint.Cap.BUTT
            "square" -> Paint.Cap.SQUARE
            "round" -> Paint.Cap.ROUND
            else -> null
        }
    }

    private fun parseStrokeJoin(raw: String?): Paint.Join? {
        return when (raw?.trim()?.lowercase(Locale.US)) {
            "miter" -> Paint.Join.MITER
            "bevel" -> Paint.Join.BEVEL
            "round" -> Paint.Join.ROUND
            else -> null
        }
    }

    private fun parseSvgStyleClasses(xmlContent: String): Map<String, Map<String, String>> {
        val classMap = mutableMapOf<String, MutableMap<String, String>>()
        val styleBlockRegex = Regex("""<style[^>]*>(.*?)</style>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
        val ruleRegex = Regex("""\.([a-zA-Z0-9_-]+)\s*\{([^}]*)\}""")

        styleBlockRegex.findAll(xmlContent).forEach { styleMatch ->
            val cssText = styleMatch.groupValues[1]
            ruleRegex.findAll(cssText).forEach { ruleMatch ->
                val className = ruleMatch.groupValues[1].trim()
                val declarations = parseStyle(ruleMatch.groupValues[2])
                val existing = classMap.getOrPut(className) { mutableMapOf() }
                existing.putAll(declarations)
            }
        }
        return classMap
    }

    private fun parseSvgTransform(transformStr: String?): Matrix {
        val result = Matrix()
        if (transformStr.isNullOrBlank()) return result

        val fnRegex = Regex("""([a-zA-Z]+)\s*\(([^)]*)\)""")
        fnRegex.findAll(transformStr).forEach { match ->
            val fnName = match.groupValues[1].lowercase(Locale.US)
            val args = match.groupValues[2]
                .split(Regex("[\\s,]+"))
                .mapNotNull { it.toFloatOrNull() }

            val step = Matrix()
            when (fnName) {
                "matrix" -> {
                    if (args.size >= 6) {
                        step.setValues(
                            floatArrayOf(
                                args[0], args[2], args[4],
                                args[1], args[3], args[5],
                                0f, 0f, 1f
                            )
                        )
                    }
                }
                "translate" -> {
                    if (args.isNotEmpty()) {
                        val tx = args[0]
                        val ty = args.getOrElse(1) { 0f }
                        step.setTranslate(tx, ty)
                    }
                }
                "rotate" -> {
                    if (args.isNotEmpty()) {
                        val angle = args[0]
                        if (args.size >= 3) {
                            step.setRotate(angle, args[1], args[2])
                        } else {
                            step.setRotate(angle)
                        }
                    }
                }
                "scale" -> {
                    if (args.isNotEmpty()) {
                        val sx = args[0]
                        val sy = args.getOrElse(1) { sx }
                        step.setScale(sx, sy)
                    }
                }
            }
            if (!step.isIdentity) {
                result.preConcat(step)
            }
        }
        return result
    }

    private fun parseSvgDefsGradients(xmlContent: String): Map<String, ViewGradSpec> {
        val result = mutableMapOf<String, ViewGradSpec>()
        try {
            val parser = Xml.newPullParser()
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
            parser.setInput(StringReader(xmlContent))

            var gradId: String? = null
            var x1 = 0f
            var y1 = 0f
            var x2 = viewportWidth
            var y2 = viewportHeight
            val stops = mutableListOf<ViewGradStop>()

            var eventType = parser.eventType
            while (eventType != XmlPullParser.END_DOCUMENT) {
                when (eventType) {
                    XmlPullParser.START_TAG -> {
                        if (parser.name == "linearGradient") {
                            gradId = parser.getAttributeValue(null, "id")
                            x1 = parser.getAttributeValue(null, "x1")?.removeSuffix("%")?.toFloatOrNull() ?: 0f
                            y1 = parser.getAttributeValue(null, "y1")?.removeSuffix("%")?.toFloatOrNull() ?: 0f
                            x2 = parser.getAttributeValue(null, "x2")?.removeSuffix("%")?.toFloatOrNull() ?: viewportWidth
                            y2 = parser.getAttributeValue(null, "y2")?.removeSuffix("%")?.toFloatOrNull() ?: viewportHeight
                            stops.clear()
                        } else if (parser.name == "stop" && gradId != null) {
                            val styleMap = parseStyle(parser.getAttributeValue(null, "style"))
                            val c = parseColorSafe(
                                parser.getAttributeValue(null, "stop-color") ?: styleMap["stop-color"],
                                isSvg = true
                            )
                            val offRaw = (parser.getAttributeValue(null, "offset") ?: styleMap["offset"])
                                ?.removeSuffix("%")?.toFloatOrNull()
                            val offset = when {
                                offRaw == null -> stops.size.toFloat()
                                offRaw > 1f -> offRaw / 100f
                                else -> offRaw
                            }
                            if (c != null) {
                                stops.add(ViewGradStop(offset.coerceIn(0f, 1f), c))
                            }
                        }
                    }
                    XmlPullParser.END_TAG -> {
                        if (parser.name == "linearGradient") {
                            if (!gradId.isNullOrBlank() && stops.isNotEmpty()) {
                                result[gradId] = ViewGradSpec(gradId, x1, y1, x2, y2, stops.sortedBy { it.offset })
                            }
                            gradId = null
                        }
                    }
                }
                eventType = parser.next()
            }
        } catch (_: Throwable) {
        }
        return result
    }

    private fun parseStyle(style: String?): Map<String, String> {
        if (style.isNullOrBlank()) return emptyMap()
        val map = mutableMapOf<String, String>()
        style.split(";").forEach { part ->
            val idx = part.indexOf(':')
            if (idx > 0) {
                map[part.substring(0, idx).trim().lowercase(Locale.US)] = part.substring(idx + 1).trim()
            }
        }
        return map
    }

    private fun extractUrlId(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        return Regex("""url\(\s*#([^)\s]+)\s*\)""").find(raw)?.groupValues?.getOrNull(1)
    }

    private fun parseColorSafe(colorStr: String?, isSvg: Boolean = false): Int? {
        if (colorStr.isNullOrBlank()) return null
        val t = colorStr.trim().lowercase(Locale.US)
        if (t == "none" || t == "transparent") return null
        if (t.startsWith("#")) {
            val hex = t.removePrefix("#")
            val normalized = when (hex.length) {
                3 -> "#FF${hex[0]}${hex[0]}${hex[1]}${hex[1]}${hex[2]}${hex[2]}"
                6 -> "#FF$hex"
                8 -> if (isSvg) {
                    "#${hex.substring(6, 8)}${hex.substring(0, 6)}"
                } else {
                    "#$hex"
                }
                else -> return null
            }
            return try {
                Color.parseColor(normalized)
            } catch (_: Throwable) {
                null
            }
        }
        return when (t) {
            "black" -> Color.BLACK
            "white" -> Color.WHITE
            "red" -> Color.RED
            "green" -> Color.GREEN
            "blue" -> Color.BLUE
            "yellow" -> Color.YELLOW
            else -> null
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        if (errorMessage != null) {
            canvas.drawText(errorMessage!!, width / 2f, height / 2f, errorPaint)
            return
        }

        if (items.isEmpty()) return

        val padding = 32f
        val availW = (width - padding * 2).coerceAtLeast(1f)
        val availH = (height - padding * 2).coerceAtLeast(1f)

        val scale = min(availW / viewportWidth, availH / viewportHeight)
        val dx = (width - viewportWidth * scale) / 2f - viewportX * scale
        val dy = (height - viewportHeight * scale) / 2f - viewportY * scale

        canvas.save()
        canvas.translate(dx, dy)
        canvas.scale(scale, scale)

        for (item in items) {
            if (item.fillGradient != null) {
                val g = item.fillGradient
                fillPaint.shader = LinearGradient(
                    g.startX, g.startY, g.endX, g.endY,
                    g.stops.map { it.color }.toIntArray(),
                    g.stops.map { it.offset }.toFloatArray(),
                    Shader.TileMode.CLAMP
                )
                fillPaint.color = Color.WHITE
                canvas.drawPath(item.path, fillPaint)
                fillPaint.shader = null
            } else if (item.fillColor != null) {
                fillPaint.shader = null
                fillPaint.color = item.fillColor
                canvas.drawPath(item.path, fillPaint)
            }

            item.strokeColor?.let {
                strokePaint.color = it
                strokePaint.strokeWidth = item.strokeWidth
                strokePaint.strokeCap = item.strokeCap
                strokePaint.strokeJoin = item.strokeJoin
                canvas.drawPath(item.path, strokePaint)
            }
        }

        canvas.restore()
    }
}
