package com.abd.xmlviewer

import android.graphics.Color
import android.graphics.Matrix
import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.StringReader
import java.util.Locale
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

private data class SvgGradStop(val offset: String, val color: String)

private sealed class SvgGradSpec {
    abstract val id: String
    abstract val stops: List<SvgGradStop>

    data class Linear(
        override val id: String,
        val x1: String,
        val y1: String,
        val x2: String,
        val y2: String,
        override val stops: List<SvgGradStop>
    ) : SvgGradSpec()

    data class Radial(
        override val id: String,
        val centerX: String,
        val centerY: String,
        val gradientRadius: String,
        override val stops: List<SvgGradStop>
    ) : SvgGradSpec()
}

private data class InheritableStyle(
    val fill: String? = null,
    val stroke: String? = null,
    val strokeWidth: String? = null,
    val strokeLineCap: String? = null,
    val strokeLineJoin: String? = null,
    val opacity: Float = 1f,
    val fillOpacity: String? = null,
    val strokeOpacity: String? = null,
    val fillRule: String? = null,
    val matrix: Matrix = Matrix()
)

object SvgToVectorConverter {

    fun convert(svgContent: String, defaultFallbackColor: String = "#FF000000"): String {
        if (svgContent.isBlank()) {
            throw IllegalArgumentException("SVG কোড খালি")
        }

        val gradients = parseGradients(svgContent)
        val cssClasses = parseStyleClasses(svgContent)

        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
        parser.setInput(StringReader(svgContent))

        var viewportWidth = "24"
        var viewportHeight = "24"
        var widthAttr = "24dp"
        var heightAttr = "24dp"

        val out = StringBuilder()
        val styleStack = arrayListOf<InheritableStyle>()
        var inDefs = false

        var eventType = parser.eventType
        while (eventType != XmlPullParser.END_DOCUMENT) {
            when (eventType) {
                XmlPullParser.START_TAG -> {
                    when (parser.name) {
                        "defs" -> {
                            inDefs = true
                        }
                        "svg" -> {
                            val baseStyle = mergeInheritableStyle(parser, InheritableStyle(), cssClasses)
                            styleStack.add(baseStyle)

                            val viewBox = parser.getAttributeValue(null, "viewBox")
                            val wRaw = parser.getAttributeValue(null, "width")?.trim()
                            val hRaw = parser.getAttributeValue(null, "height")?.trim()

                            if (!viewBox.isNullOrBlank()) {
                                val parts = viewBox.trim().split(Regex("[\\s,]+"))
                                if (parts.size == 4) {
                                    viewportWidth = cleanNumber(parts[2])
                                    viewportHeight = cleanNumber(parts[3])
                                }
                            } else {
                                viewportWidth = cleanNumber(wRaw ?: "24")
                                viewportHeight = cleanNumber(hRaw ?: "24")
                            }

                            widthAttr = toDp(wRaw, viewportWidth)
                            heightAttr = toDp(hRaw, viewportHeight)

                            out.append("<vector xmlns:android=\"http://schemas.android.com/apk/res/android\"\n")
                            if (gradients.isNotEmpty()) {
                                out.append("    xmlns:aapt=\"http://schemas.android.com/aapt\"\n")
                            }
                            out.append("    android:width=\"$widthAttr\"\n")
                            out.append("    android:height=\"$heightAttr\"\n")
                            out.append("    android:viewportWidth=\"$viewportWidth\"\n")
                            out.append("    android:viewportHeight=\"$viewportHeight\">\n\n")
                        }
                        "g" -> {
                            if (!inDefs) {
                                val currentStyle = styleStack.lastOrNull() ?: InheritableStyle()
                                styleStack.add(mergeInheritableStyle(parser, currentStyle, cssClasses))
                            }
                        }
                        else -> {
                            if (!inDefs) {
                                val inheritedStyle = styleStack.lastOrNull() ?: InheritableStyle()
                                val combinedMatrix = Matrix(inheritedStyle.matrix)
                                val shapeMatrix = parseTransformMatrix(parser.getAttributeValue(null, "transform"))
                                if (!shapeMatrix.isIdentity) {
                                    combinedMatrix.preConcat(shapeMatrix)
                                }

                                val pathData = tagToPathData(parser, combinedMatrix)
                                if (!pathData.isNullOrBlank()) {
                                    appendVectorPath(
                                        parser = parser,
                                        pathData = pathData,
                                        gradients = gradients,
                                        cssClasses = cssClasses,
                                        inheritedStyle = inheritedStyle,
                                        out = out,
                                        indentLevel = 1,
                                        defaultFallbackColor = defaultFallbackColor
                                    )
                                }
                            }
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    when (parser.name) {
                        "defs" -> inDefs = false
                        "g" -> {
                            if (!inDefs && styleStack.size > 1) {
                                styleStack.removeAt(styleStack.size - 1)
                            }
                        }
                        "svg" -> {
                            if (styleStack.isNotEmpty()) {
                                styleStack.removeAt(styleStack.size - 1)
                            }
                            out.append("</vector>")
                        }
                    }
                }
            }
            eventType = parser.next()
        }

        val result = out.toString().trim()
        if (!result.startsWith("<vector")) {
            throw IllegalArgumentException("সঠিক <svg> ট্যাগ বা শেপ পাওয়া যায়নি")
        }
        return result
    }

    private fun collectClassMap(parser: XmlPullParser, cssClasses: Map<String, Map<String, String>>): Map<String, String> {
        val classAttr = parser.getAttributeValue(null, "class").orEmpty()
        if (classAttr.isBlank() || cssClasses.isEmpty()) return emptyMap()
        val map = mutableMapOf<String, String>()
        classAttr.trim().split(Regex("\\s+")).forEach { cls ->
            cssClasses[cls]?.let { map.putAll(it) }
        }
        return map
    }

    private fun parseOpacityValue(raw: String?): Float? {
        return raw?.trim()?.toFloatOrNull()?.coerceIn(0f, 1f)
    }

    private fun mergeInheritableStyle(
        parser: XmlPullParser,
        base: InheritableStyle,
        cssClasses: Map<String, Map<String, String>>
    ): InheritableStyle {
        val classMap = collectClassMap(parser, cssClasses)
        val inlineMap = parseInlineStyle(parser.getAttributeValue(null, "style"))
        val nextMatrix = Matrix(base.matrix)
        val nodeMatrix = parseTransformMatrix(parser.getAttributeValue(null, "transform"))
        if (!nodeMatrix.isIdentity) {
            nextMatrix.preConcat(nodeMatrix)
        }

        val nodeOpacity = parseOpacityValue(
            parser.getAttributeValue(null, "opacity")
                ?: inlineMap["opacity"]
                ?: classMap["opacity"]
        ) ?: 1f

        return InheritableStyle(
            fill = parser.getAttributeValue(null, "fill")?.trim()?.takeIf { it.isNotEmpty() }
                ?: inlineMap["fill"]
                ?: classMap["fill"]
                ?: base.fill,
            stroke = parser.getAttributeValue(null, "stroke")?.trim()?.takeIf { it.isNotEmpty() }
                ?: inlineMap["stroke"]
                ?: classMap["stroke"]
                ?: base.stroke,
            strokeWidth = parser.getAttributeValue(null, "stroke-width")?.trim()?.takeIf { it.isNotEmpty() }
                ?: inlineMap["stroke-width"]
                ?: classMap["stroke-width"]
                ?: base.strokeWidth,
            strokeLineCap = parser.getAttributeValue(null, "stroke-linecap")?.trim()?.takeIf { it.isNotEmpty() }
                ?: inlineMap["stroke-linecap"]
                ?: classMap["stroke-linecap"]
                ?: base.strokeLineCap,
            strokeLineJoin = parser.getAttributeValue(null, "stroke-linejoin")?.trim()?.takeIf { it.isNotEmpty() }
                ?: inlineMap["stroke-linejoin"]
                ?: classMap["stroke-linejoin"]
                ?: base.strokeLineJoin,
            opacity = (base.opacity * nodeOpacity).coerceIn(0f, 1f),
            fillOpacity = parser.getAttributeValue(null, "fill-opacity")?.trim()?.takeIf { it.isNotEmpty() }
                ?: inlineMap["fill-opacity"]
                ?: classMap["fill-opacity"]
                ?: base.fillOpacity,
            strokeOpacity = parser.getAttributeValue(null, "stroke-opacity")?.trim()?.takeIf { it.isNotEmpty() }
                ?: inlineMap["stroke-opacity"]
                ?: classMap["stroke-opacity"]
                ?: base.strokeOpacity,
            fillRule = parser.getAttributeValue(null, "fill-rule")?.trim()?.takeIf { it.isNotEmpty() }
                ?: inlineMap["fill-rule"]
                ?: classMap["fill-rule"]
                ?: base.fillRule,
            matrix = nextMatrix
        )
    }

    private fun appendVectorPath(
        parser: XmlPullParser,
        pathData: String,
        gradients: Map<String, SvgGradSpec>,
        cssClasses: Map<String, Map<String, String>>,
        inheritedStyle: InheritableStyle,
        out: StringBuilder,
        indentLevel: Int,
        defaultFallbackColor: String
    ) {
        val indent = "    ".repeat(indentLevel)
        val classMap = collectClassMap(parser, cssClasses)
        val inlineMap = parseInlineStyle(parser.getAttributeValue(null, "style"))

        val fillRaw = (parser.getAttributeValue(null, "fill")?.trim()?.takeIf { it.isNotEmpty() }
            ?: inlineMap["fill"]
            ?: classMap["fill"]
            ?: inheritedStyle.fill)?.trim()

        val strokeRaw = (parser.getAttributeValue(null, "stroke")?.trim()?.takeIf { it.isNotEmpty() }
            ?: inlineMap["stroke"]
            ?: classMap["stroke"]
            ?: inheritedStyle.stroke)?.trim()

        val strokeWidthRaw = (parser.getAttributeValue(null, "stroke-width")?.trim()?.takeIf { it.isNotEmpty() }
            ?: inlineMap["stroke-width"]
            ?: classMap["stroke-width"]
            ?: inheritedStyle.strokeWidth)?.trim()

        val strokeLineCapRaw = (parser.getAttributeValue(null, "stroke-linecap")?.trim()?.takeIf { it.isNotEmpty() }
            ?: inlineMap["stroke-linecap"]
            ?: classMap["stroke-linecap"]
            ?: inheritedStyle.strokeLineCap)?.trim()?.lowercase(Locale.US)

        val strokeLineJoinRaw = (parser.getAttributeValue(null, "stroke-linejoin")?.trim()?.takeIf { it.isNotEmpty() }
            ?: inlineMap["stroke-linejoin"]
            ?: classMap["stroke-linejoin"]
            ?: inheritedStyle.strokeLineJoin)?.trim()?.lowercase(Locale.US)

        val selfOpacity = parseOpacityValue(
            parser.getAttributeValue(null, "opacity")
                ?: inlineMap["opacity"]
                ?: classMap["opacity"]
        ) ?: 1f
        val effectiveOpacity = (inheritedStyle.opacity * selfOpacity).coerceIn(0f, 1f)

        val fillOpacityAttr = (parser.getAttributeValue(null, "fill-opacity")?.trim()?.takeIf { it.isNotEmpty() }
            ?: inlineMap["fill-opacity"]
            ?: classMap["fill-opacity"]
            ?: inheritedStyle.fillOpacity)?.trim()?.toFloatOrNull()?.coerceIn(0f, 1f) ?: 1f

        val strokeOpacityAttr = (parser.getAttributeValue(null, "stroke-opacity")?.trim()?.takeIf { it.isNotEmpty() }
            ?: inlineMap["stroke-opacity"]
            ?: classMap["stroke-opacity"]
            ?: inheritedStyle.strokeOpacity)?.trim()?.toFloatOrNull()?.coerceIn(0f, 1f) ?: 1f

        val finalFillAlpha = (effectiveOpacity * fillOpacityAttr).coerceIn(0f, 1f)
        val finalStrokeAlpha = (effectiveOpacity * strokeOpacityAttr).coerceIn(0f, 1f)

        val fillRuleRaw = (parser.getAttributeValue(null, "fill-rule")?.trim()?.takeIf { it.isNotEmpty() }
            ?: inlineMap["fill-rule"]
            ?: classMap["fill-rule"]
            ?: inheritedStyle.fillRule)?.trim()

        val gradId = extractUrlId(fillRaw)
        val gradient = if (gradId != null) gradients[gradId] else null

        val hasExplicitStroke = strokeRaw != null &&
            !strokeRaw.equals("none", ignoreCase = true) &&
            !strokeRaw.equals("transparent", ignoreCase = true)
        val isExplicitNoneFill = fillRaw.equals("none", ignoreCase = true) ||
            fillRaw.equals("transparent", ignoreCase = true)

        out.append("$indent<path\n")
        out.append("$indent    android:pathData=\"${escapeXmlAttr(pathData)}\"")

        if (gradient == null && !isExplicitNoneFill) {
            val hex = when {
                fillRaw.isNullOrBlank() && !hasExplicitStroke -> defaultFallbackColor
                fillRaw.equals("currentColor", ignoreCase = true) -> defaultFallbackColor
                else -> normalizeColor(fillRaw) ?: defaultFallbackColor
            }
            out.append("\n$indent    android:fillColor=\"$hex\"")
        }

        if (hasExplicitStroke) {
            val strokeHex = if (strokeRaw.equals("currentColor", ignoreCase = true)) {
                defaultFallbackColor
            } else {
                normalizeColor(strokeRaw)
            }
            if (strokeHex != null) {
                out.append("\n$indent    android:strokeColor=\"$strokeHex\"")
                val sw = cleanNumber(strokeWidthRaw ?: "1")
                out.append("\n$indent    android:strokeWidth=\"$sw\"")
                if (strokeLineCapRaw in listOf("butt", "round", "square")) {
                    out.append("\n$indent    android:strokeLineCap=\"$strokeLineCapRaw\"")
                }
                if (strokeLineJoinRaw in listOf("miter", "round", "bevel")) {
                    out.append("\n$indent    android:strokeLineJoin=\"$strokeLineJoinRaw\"")
                }
            }
        }

        if (finalFillAlpha < 0.9999f) {
            out.append("\n$indent    android:fillAlpha=\"${fmt(finalFillAlpha)}\"")
        }
        if (finalStrokeAlpha < 0.9999f) {
            out.append("\n$indent    android:strokeAlpha=\"${fmt(finalStrokeAlpha)}\"")
        }

        if (fillRuleRaw.equals("evenodd", ignoreCase = true)) {
            out.append("\n$indent    android:fillType=\"evenOdd\"")
        }

        if (gradient != null && gradient.stops.isNotEmpty()) {
            out.append(">\n")
            out.append("$indent    <aapt:attr name=\"android:fillColor\">\n")
            when (gradient) {
                is SvgGradSpec.Linear -> {
                    out.append("$indent        <gradient\n")
                    out.append("$indent            android:startX=\"${gradient.x1}\"\n")
                    out.append("$indent            android:startY=\"${gradient.y1}\"\n")
                    out.append("$indent            android:endX=\"${gradient.x2}\"\n")
                    out.append("$indent            android:endY=\"${gradient.y2}\"\n")
                    out.append("$indent            android:type=\"linear\">\n")
                }
                is SvgGradSpec.Radial -> {
                    out.append("$indent        <gradient\n")
                    out.append("$indent            android:centerX=\"${gradient.centerX}\"\n")
                    out.append("$indent            android:centerY=\"${gradient.centerY}\"\n")
                    out.append("$indent            android:gradientRadius=\"${gradient.gradientRadius}\"\n")
                    out.append("$indent            android:type=\"radial\">\n")
                }
            }
            for (stop in gradient.stops) {
                out.append("$indent            <item android:offset=\"${stop.offset}\" android:color=\"${stop.color}\" />\n")
            }
            out.append("$indent        </gradient>\n")
            out.append("$indent    </aapt:attr>\n")
            out.append("$indent</path>\n")
        } else {
            out.append(" />\n")
        }
    }

    private fun applyStopOpacity(hexColor: String, stopOpacity: Float): String {
        if (stopOpacity >= 0.9999f) return hexColor
        return try {
            val baseInt = Color.parseColor(hexColor)
            val newAlpha = (Color.alpha(baseInt) * stopOpacity).roundToInt().coerceIn(0, 255)
            String.format(
                Locale.US,
                "#%02X%02X%02X%02X",
                newAlpha,
                Color.red(baseInt),
                Color.green(baseInt),
                Color.blue(baseInt)
            )
        } catch (_: Throwable) {
            hexColor
        }
    }

    private fun mapPoint(matrix: Matrix, x: Float, y: Float): Pair<Float, Float> {
        if (matrix.isIdentity) return x to y
        val pts = floatArrayOf(x, y)
        matrix.mapPoints(pts)
        return pts[0] to pts[1]
    }

    private fun transformPathData(d: String, matrix: Matrix): String {
        if (matrix.isIdentity || d.isBlank()) return d.trim()

        val tokens = mutableListOf<String>()
        val tokenRegex = Regex("""([a-zA-Z])|([+-]?(?:\d+\.?\d*|\.\d+)(?:[eE][+-]?\d+)?)""")
        tokenRegex.findAll(d).forEach { m ->
            tokens.add(m.value)
        }

        val outCmds = mutableListOf<String>()
        var idx = 0
        var cmd = ""

        var curX = 0f
        var curY = 0f
        var startX = 0f
        var startY = 0f
        var lastCtrlX = 0f
        var lastCtrlY = 0f
        var lastCmd = ""

        fun isCmd(s: String): Boolean = s.length == 1 && s[0].isLetter()

        fun nextFloat(): Float? {
            if (idx >= tokens.size || isCmd(tokens[idx])) return null
            return tokens[idx++].toFloatOrNull()
        }

        fun nextFlag(): Float? {
            if (idx >= tokens.size || isCmd(tokens[idx])) return null
            val raw = tokens[idx++]
            return raw.toFloatOrNull()
        }

        fun emitMappedPoint(prefix: String, x: Float, y: Float) {
            val (tx, ty) = mapPoint(matrix, x, y)
            outCmds.add("$prefix ${fmt(tx)},${fmt(ty)}")
        }

        while (idx < tokens.size) {
            if (isCmd(tokens[idx])) {
                cmd = tokens[idx++]
            } else if (cmd.isEmpty()) {
                idx++
                continue
            }

            when (cmd) {
                "M", "m" -> {
                    val isRel = cmd == "m"
                    var firstPair = true
                    while (true) {
                        val xVal = nextFloat() ?: break
                        val yVal = nextFloat() ?: break
                        val nx = if (isRel) curX + xVal else xVal
                        val ny = if (isRel) curY + yVal else yVal
                        curX = nx
                        curY = ny
                        if (firstPair) {
                            startX = nx
                            startY = ny
                            emitMappedPoint("M", nx, ny)
                            firstPair = false
                        } else {
                            emitMappedPoint("L", nx, ny)
                        }
                        lastCtrlX = curX
                        lastCtrlY = curY
                    }
                    lastCmd = cmd
                }
                "L", "l" -> {
                    val isRel = cmd == "l"
                    while (true) {
                        val xVal = nextFloat() ?: break
                        val yVal = nextFloat() ?: break
                        curX = if (isRel) curX + xVal else xVal
                        curY = if (isRel) curY + yVal else yVal
                        emitMappedPoint("L", curX, curY)
                        lastCtrlX = curX
                        lastCtrlY = curY
                    }
                    lastCmd = cmd
                }
                "H", "h" -> {
                    val isRel = cmd == "h"
                    while (true) {
                        val xVal = nextFloat() ?: break
                        curX = if (isRel) curX + xVal else xVal
                        emitMappedPoint("L", curX, curY)
                        lastCtrlX = curX
                        lastCtrlY = curY
                    }
                    lastCmd = cmd
                }
                "V", "v" -> {
                    val isRel = cmd == "v"
                    while (true) {
                        val yVal = nextFloat() ?: break
                        curY = if (isRel) curY + yVal else yVal
                        emitMappedPoint("L", curX, curY)
                        lastCtrlX = curX
                        lastCtrlY = curY
                    }
                    lastCmd = cmd
                }
                "C", "c" -> {
                    val isRel = cmd == "c"
                    while (true) {
                        val x1v = nextFloat() ?: break
                        val y1v = nextFloat() ?: break
                        val x2v = nextFloat() ?: break
                        val y2v = nextFloat() ?: break
                        val xv = nextFloat() ?: break
                        val yv = nextFloat() ?: break

                        val x1 = if (isRel) curX + x1v else x1v
                        val y1 = if (isRel) curY + y1v else y1v
                        val x2 = if (isRel) curX + x2v else x2v
                        val y2 = if (isRel) curY + y2v else y2v
                        val x = if (isRel) curX + xv else xv
                        val y = if (isRel) curY + yv else yv

                        val (tx1, ty1) = mapPoint(matrix, x1, y1)
                        val (tx2, ty2) = mapPoint(matrix, x2, y2)
                        val (tx, ty) = mapPoint(matrix, x, y)
                        outCmds.add("C ${fmt(tx1)},${fmt(ty1)} ${fmt(tx2)},${fmt(ty2)} ${fmt(tx)},${fmt(ty)}")

                        lastCtrlX = x2
                        lastCtrlY = y2
                        curX = x
                        curY = y
                    }
                    lastCmd = cmd
                }
                "S", "s" -> {
                    val isRel = cmd == "s"
                    while (true) {
                        val x2v = nextFloat() ?: break
                        val y2v = nextFloat() ?: break
                        val xv = nextFloat() ?: break
                        val yv = nextFloat() ?: break

                        val x1 = if (lastCmd in listOf("C", "c", "S", "s")) {
                            2f * curX - lastCtrlX
                        } else curX
                        val y1 = if (lastCmd in listOf("C", "c", "S", "s")) {
                            2f * curY - lastCtrlY
                        } else curY

                        val x2 = if (isRel) curX + x2v else x2v
                        val y2 = if (isRel) curY + y2v else y2v
                        val x = if (isRel) curX + xv else xv
                        val y = if (isRel) curY + yv else yv

                        val (tx1, ty1) = mapPoint(matrix, x1, y1)
                        val (tx2, ty2) = mapPoint(matrix, x2, y2)
                        val (tx, ty) = mapPoint(matrix, x, y)
                        outCmds.add("C ${fmt(tx1)},${fmt(ty1)} ${fmt(tx2)},${fmt(ty2)} ${fmt(tx)},${fmt(ty)}")

                        lastCtrlX = x2
                        lastCtrlY = y2
                        curX = x
                        curY = y
                        lastCmd = cmd
                    }
                }
                "Q", "q" -> {
                    val isRel = cmd == "q"
                    while (true) {
                        val x1v = nextFloat() ?: break
                        val y1v = nextFloat() ?: break
                        val xv = nextFloat() ?: break
                        val yv = nextFloat() ?: break

                        val x1 = if (isRel) curX + x1v else x1v
                        val y1 = if (isRel) curY + y1v else y1v
                        val x = if (isRel) curX + xv else xv
                        val y = if (isRel) curY + yv else yv

                        val (tx1, ty1) = mapPoint(matrix, x1, y1)
                        val (tx, ty) = mapPoint(matrix, x, y)
                        outCmds.add("Q ${fmt(tx1)},${fmt(ty1)} ${fmt(tx)},${fmt(ty)}")

                        lastCtrlX = x1
                        lastCtrlY = y1
                        curX = x
                        curY = y
                    }
                    lastCmd = cmd
                }
                "T", "t" -> {
                    val isRel = cmd == "t"
                    while (true) {
                        val xv = nextFloat() ?: break
                        val yv = nextFloat() ?: break

                        val x1 = if (lastCmd in listOf("Q", "q", "T", "t")) {
                            2f * curX - lastCtrlX
                        } else curX
                        val y1 = if (lastCmd in listOf("Q", "q", "T", "t")) {
                            2f * curY - lastCtrlY
                        } else curY

                        val x = if (isRel) curX + xv else xv
                        val y = if (isRel) curY + yv else yv

                        val (tx1, ty1) = mapPoint(matrix, x1, y1)
                        val (tx, ty) = mapPoint(matrix, x, y)
                        outCmds.add("Q ${fmt(tx1)},${fmt(ty1)} ${fmt(tx)},${fmt(ty)}")

                        lastCtrlX = x1
                        lastCtrlY = y1
                        curX = x
                        curY = y
                        lastCmd = cmd
                    }
                }
                "A", "a" -> {
                    val isRel = cmd == "a"
                    while (true) {
                        val rxv = nextFloat() ?: break
                        val ryv = nextFloat() ?: break
                        val rotDeg = nextFloat() ?: break
                        val largeArc = (nextFlag() ?: break) != 0f
                        val sweep = (nextFlag() ?: break) != 0f
                        val xv = nextFloat() ?: break
                        val yv = nextFloat() ?: break

                        val x2 = if (isRel) curX + xv else xv
                        val y2 = if (isRel) curY + yv else yv

                        val cubics = arcToCubics(
                            x1 = curX,
                            y1 = curY,
                            rxIn = rxv,
                            ryIn = ryv,
                            angleDeg = rotDeg,
                            largeArcFlag = largeArc,
                            sweepFlag = sweep,
                            x2 = x2,
                            y2 = y2
                        )
                        for (c in cubics) {
                            val (tc1x, tc1y) = mapPoint(matrix, c[0], c[1])
                            val (tc2x, tc2y) = mapPoint(matrix, c[2], c[3])
                            val (tp2x, tp2y) = mapPoint(matrix, c[4], c[5])
                            outCmds.add("C ${fmt(tc1x)},${fmt(tc1y)} ${fmt(tc2x)},${fmt(tc2y)} ${fmt(tp2x)},${fmt(tp2y)}")
                        }

                        curX = x2
                        curY = y2
                        lastCtrlX = curX
                        lastCtrlY = curY
                    }
                    lastCmd = cmd
                }
                "Z", "z" -> {
                    outCmds.add("Z")
                    curX = startX
                    curY = startY
                    lastCtrlX = curX
                    lastCtrlY = curY
                    lastCmd = cmd
                }
                else -> idx++
            }
        }

        return outCmds.joinToString(" ")
    }

    private fun arcToCubics(
        x1: Float,
        y1: Float,
        rxIn: Float,
        ryIn: Float,
        angleDeg: Float,
        largeArcFlag: Boolean,
        sweepFlag: Boolean,
        x2: Float,
        y2: Float
    ): List<FloatArray> {
        var rx = abs(rxIn).toDouble()
        var ry = abs(ryIn).toDouble()
        if (rx == 0.0 || ry == 0.0) {
            return listOf(floatArrayOf(x1, y1, x2, y2, x2, y2))
        }
        if (x1 == x2 && y1 == y2) {
            return emptyList()
        }

        val phi = Math.toRadians(angleDeg.toDouble())
        val cosPhi = cos(phi)
        val sinPhi = sin(phi)

        val dx2 = (x1 - x2) / 2.0
        val dy2 = (y1 - y2) / 2.0

        val x1p = cosPhi * dx2 + sinPhi * dy2
        val y1p = -sinPhi * dx2 + cosPhi * dy2

        val rxSq = rx * rx
        val rySq = ry * ry
        val x1pSq = x1p * x1p
        val y1pSq = y1p * y1p

        val lambda = x1pSq / rxSq + y1pSq / rySq
        if (lambda > 1.0) {
            val scale = sqrt(lambda)
            rx *= scale
            ry *= scale
        }

        val rx2 = rx * rx
        val ry2 = ry * ry
        val num = (rx2 * ry2 - rx2 * y1pSq - ry2 * x1pSq).coerceAtLeast(0.0)
        val den = rx2 * y1pSq + ry2 * x1pSq
        val factor = if (den > 0.0) sqrt(num / den) else 0.0
        val sign = if (largeArcFlag == sweepFlag) -1.0 else 1.0

        val cxp = sign * factor * (rx * y1p / ry)
        val cyp = sign * factor * (-ry * x1p / rx)

        val cx = cosPhi * cxp - sinPhi * cyp + (x1 + x2) / 2.0
        val cy = sinPhi * cxp + cosPhi * cyp + (y1 + y2) / 2.0

        fun angleBetween(ux: Double, uy: Double, vx: Double, vy: Double): Double {
            val dot = ux * vx + uy * vy
            val len = sqrt(ux * ux + uy * uy) * sqrt(vx * vx + vy * vy)
            if (len == 0.0) return 0.0
            val c = (dot / len).coerceIn(-1.0, 1.0)
            val ang = acos(c)
            return if (ux * vy - uy * vx < 0.0) -ang else ang
        }

        val ux = (x1p - cxp) / rx
        val uy = (y1p - cyp) / ry
        val vx = (-x1p - cxp) / rx
        val vy = (-y1p - cyp) / ry

        val startAngle = angleBetween(1.0, 0.0, ux, uy)
        var deltaAngle = angleBetween(ux, uy, vx, vy)

        if (!sweepFlag && deltaAngle > 0.0) {
            deltaAngle -= 2.0 * Math.PI
        } else if (sweepFlag && deltaAngle < 0.0) {
            deltaAngle += 2.0 * Math.PI
        }

        val segments = ceil(abs(deltaAngle) / (Math.PI / 2.0)).toInt().coerceAtLeast(1)
        val stepAngle = deltaAngle / segments
        val result = ArrayList<FloatArray>(segments)

        var curAngle = startAngle
        for (i in 0 until segments) {
            val nextAngle = curAngle + stepAngle
            val alpha = (4.0 / 3.0) * kotlin.math.tan((nextAngle - curAngle) / 4.0)

            val cosA = cos(curAngle)
            val sinA = sin(curAngle)
            val cosB = cos(nextAngle)
            val sinB = sin(nextAngle)

            val p1x = cosA
            val p1y = sinA
            val c1x = cosA - alpha * sinA
            val c1y = sinA + alpha * cosA
            val c2x = cosB + alpha * sinB
            val c2y = sinB - alpha * cosB
            val p2x = cosB
            val p2y = sinB

            fun toWorld(px: Double, py: Double): Pair<Float, Float> {
                val sx = px * rx
                val sy = py * ry
                val wx = cx + cosPhi * sx - sinPhi * sy
                val wy = cy + sinPhi * sx + cosPhi * sy
                return wx.toFloat() to wy.toFloat()
            }

            val (_, _) = toWorld(p1x, p1y)
            val (w1x, w1y) = toWorld(c1x, c1y)
            val (w2x, w2y) = toWorld(c2x, c2y)
            val (w3x, w3y) = toWorld(p2x, p2y)

            result.add(floatArrayOf(w1x, w1y, w2x, w2y, w3x, w3y))
            curAngle = nextAngle
        }

        return result
    }

    private fun parseStyleClasses(svgContent: String): Map<String, Map<String, String>> {
        val classMap = mutableMapOf<String, MutableMap<String, String>>()
        val styleBlockRegex = Regex("""<style[^>]*>(.*?)</style>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
        val ruleRegex = Regex("""\.([a-zA-Z0-9_-]+)\s*\{([^}]*)\}""")

        styleBlockRegex.findAll(svgContent).forEach { styleMatch ->
            val cssText = styleMatch.groupValues[1]
            ruleRegex.findAll(cssText).forEach { ruleMatch ->
                val className = ruleMatch.groupValues[1].trim()
                val declarations = parseInlineStyle(ruleMatch.groupValues[2])
                val existing = classMap.getOrPut(className) { mutableMapOf() }
                existing.putAll(declarations)
            }
        }
        return classMap
    }

    private fun tagToPathData(parser: XmlPullParser, matrix: Matrix): String? {
        return when (parser.name) {
            "path" -> {
                val rawD = parser.getAttributeValue(null, "d")?.trim() ?: return null
                transformPathData(rawD, matrix)
            }
            "circle" -> {
                val cx = parser.getAttributeValue(null, "cx")?.toFloatOrNull() ?: 0f
                val cy = parser.getAttributeValue(null, "cy")?.toFloatOrNull() ?: 0f
                val r = parser.getAttributeValue(null, "r")?.toFloatOrNull() ?: 0f
                if (r <= 0f) null
                else {
                    val (p1x, p1y) = mapPoint(matrix, cx - r, cy)
                    val (p2x, p2y) = mapPoint(matrix, cx + r, cy)
                    val (p3x, p3y) = mapPoint(matrix, cx - r, cy)
                    val (rx1, ry1) = mapPoint(matrix, cx, cy)
                    val radX = abs(rx1 - p1x).coerceAtLeast(r)
                    val radY = abs(ry1 - p1y).coerceAtLeast(r)
                    "M ${fmt(p1x)},${fmt(p1y)} " +
                        "A ${fmt(radX)},${fmt(radY)} 0 1,0 ${fmt(p2x)},${fmt(p2y)} " +
                        "A ${fmt(radX)},${fmt(radY)} 0 1,0 ${fmt(p3x)},${fmt(p3y)} Z"
                }
            }
            "ellipse" -> {
                val cx = parser.getAttributeValue(null, "cx")?.toFloatOrNull() ?: 0f
                val cy = parser.getAttributeValue(null, "cy")?.toFloatOrNull() ?: 0f
                val rx = parser.getAttributeValue(null, "rx")?.toFloatOrNull() ?: 0f
                val ry = parser.getAttributeValue(null, "ry")?.toFloatOrNull() ?: 0f
                if (rx <= 0f || ry <= 0f) null
                else {
                    val (p1x, p1y) = mapPoint(matrix, cx - rx, cy)
                    val (p2x, p2y) = mapPoint(matrix, cx + rx, cy)
                    val (p3x, p3y) = mapPoint(matrix, cx - rx, cy)
                    "M ${fmt(p1x)},${fmt(p1y)} " +
                        "A ${fmt(rx)},${fmt(ry)} 0 1,0 ${fmt(p2x)},${fmt(p2y)} " +
                        "A ${fmt(rx)},${fmt(ry)} 0 1,0 ${fmt(p3x)},${fmt(p3y)} Z"
                }
            }
            "rect" -> {
                val x = parser.getAttributeValue(null, "x")?.toFloatOrNull() ?: 0f
                val y = parser.getAttributeValue(null, "y")?.toFloatOrNull() ?: 0f
                val w = parser.getAttributeValue(null, "width")?.toFloatOrNull() ?: 0f
                val h = parser.getAttributeValue(null, "height")?.toFloatOrNull() ?: 0f
                val rx = parser.getAttributeValue(null, "rx")?.toFloatOrNull() ?: 0f
                val ry = parser.getAttributeValue(null, "ry")?.toFloatOrNull() ?: rx
                if (w <= 0f || h <= 0f) null
                else if (rx > 0f || ry > 0f) {
                    val rxx = rx.coerceAtMost(w / 2f)
                    val ryy = ry.coerceAtMost(h / 2f)
                    val pts = floatArrayOf(
                        x + rxx, y,
                        x + w - rxx, y,
                        x + w, y,
                        x + w, y + ryy,
                        x + w, y + h - ryy,
                        x + w, y + h,
                        x + w - rxx, y + h,
                        x + rxx, y + h,
                        x, y + h,
                        x, y + h - ryy,
                        x, y + ryy,
                        x, y
                    )
                    if (!matrix.isIdentity) matrix.mapPoints(pts)
                    "M ${fmt(pts[0])},${fmt(pts[1])} L ${fmt(pts[2])},${fmt(pts[3])} " +
                        "Q ${fmt(pts[4])},${fmt(pts[5])} ${fmt(pts[6])},${fmt(pts[7])} " +
                        "L ${fmt(pts[8])},${fmt(pts[9])} " +
                        "Q ${fmt(pts[10])},${fmt(pts[11])} ${fmt(pts[12])},${fmt(pts[13])} " +
                        "L ${fmt(pts[14])},${fmt(pts[15])} " +
                        "Q ${fmt(pts[16])},${fmt(pts[17])} ${fmt(pts[18])},${fmt(pts[19])} " +
                        "L ${fmt(pts[20])},${fmt(pts[21])} " +
                        "Q ${fmt(pts[22])},${fmt(pts[23])} ${fmt(pts[0])},${fmt(pts[1])} Z"
                } else {
                    val pts = floatArrayOf(
                        x, y,
                        x + w, y,
                        x + w, y + h,
                        x, y + h
                    )
                    if (!matrix.isIdentity) matrix.mapPoints(pts)
                    "M ${fmt(pts[0])},${fmt(pts[1])} L ${fmt(pts[2])},${fmt(pts[3])} " +
                        "L ${fmt(pts[4])},${fmt(pts[5])} L ${fmt(pts[6])},${fmt(pts[7])} Z"
                }
            }
            "line" -> {
                val x1 = parser.getAttributeValue(null, "x1")?.toFloatOrNull() ?: 0f
                val y1 = parser.getAttributeValue(null, "y1")?.toFloatOrNull() ?: 0f
                val x2 = parser.getAttributeValue(null, "x2")?.toFloatOrNull() ?: 0f
                val y2 = parser.getAttributeValue(null, "y2")?.toFloatOrNull() ?: 0f
                val pts = floatArrayOf(x1, y1, x2, y2)
                if (!matrix.isIdentity) matrix.mapPoints(pts)
                "M ${fmt(pts[0])},${fmt(pts[1])} L ${fmt(pts[2])},${fmt(pts[3])}"
            }
            "polygon", "polyline" -> {
                val ptsRaw = parser.getAttributeValue(null, "points")?.trim().orEmpty()
                val nums = ptsRaw.split(Regex("[\\s,]+")).mapNotNull { it.toFloatOrNull() }
                if (nums.size < 4) return null
                val pts = nums.toFloatArray()
                if (!matrix.isIdentity) matrix.mapPoints(pts)
                val sb = StringBuilder()
                sb.append("M ${fmt(pts[0])},${fmt(pts[1])}")
                var i = 2
                while (i + 1 < pts.size) {
                    sb.append(" L ${fmt(pts[i])},${fmt(pts[i + 1])}")
                    i += 2
                }
                if (parser.name == "polygon") sb.append(" Z")
                sb.toString()
            }
            else -> null
        }
    }

    private fun parseGradients(svgContent: String): Map<String, SvgGradSpec> {
        val map = mutableMapOf<String, SvgGradSpec>()
        try {
            val parser = Xml.newPullParser()
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
            parser.setInput(StringReader(svgContent))

            var currentId: String? = null
            var isRadial = false
            var x1 = "0"
            var y1 = "0"
            var x2 = "24"
            var y2 = "24"
            var rawCx = 0f
            var rawCy = 0f
            var rawR = 1f
            var gradMatrix = Matrix()
            val stops = mutableListOf<SvgGradStop>()

            var eventType = parser.eventType
            while (eventType != XmlPullParser.END_DOCUMENT) {
                when (eventType) {
                    XmlPullParser.START_TAG -> {
                        if (parser.name == "linearGradient" || parser.name == "radialGradient") {
                            currentId = parser.getAttributeValue(null, "id")
                            isRadial = (parser.name == "radialGradient")
                            val gTransform = parser.getAttributeValue(null, "gradientTransform")
                            gradMatrix = if (!gTransform.isNullOrBlank()) {
                                parseTransformMatrix(gTransform)
                            } else {
                                Matrix()
                            }

                            if (isRadial) {
                                rawCx = parser.getAttributeValue(null, "cx")?.trim()?.removeSuffix("%")?.toFloatOrNull() ?: 0f
                                rawCy = parser.getAttributeValue(null, "cy")?.trim()?.removeSuffix("%")?.toFloatOrNull() ?: 0f
                                rawR = parser.getAttributeValue(null, "r")?.trim()?.removeSuffix("%")?.toFloatOrNull() ?: 1f
                            } else {
                                x1 = cleanNumber(parser.getAttributeValue(null, "x1") ?: "0")
                                y1 = cleanNumber(parser.getAttributeValue(null, "y1") ?: "0")
                                x2 = cleanNumber(parser.getAttributeValue(null, "x2") ?: "24")
                                y2 = cleanNumber(parser.getAttributeValue(null, "y2") ?: "24")
                            }
                            stops.clear()
                        } else if (parser.name == "stop" && currentId != null) {
                            val styleMap = parseInlineStyle(parser.getAttributeValue(null, "style"))
                            val cRaw = parser.getAttributeValue(null, "stop-color") ?: styleMap["stop-color"]
                            val baseColor = normalizeColor(cRaw)
                            val stopOpacity = parseOpacityValue(
                                parser.getAttributeValue(null, "stop-opacity") ?: styleMap["stop-opacity"]
                            ) ?: 1f

                            val offRaw = (parser.getAttributeValue(null, "offset") ?: styleMap["offset"])
                                ?.trim()?.removeSuffix("%")?.toFloatOrNull()
                            val offset = when {
                                offRaw == null -> if (stops.isEmpty()) 0f else 1f
                                offRaw > 1f -> (offRaw / 100f).coerceIn(0f, 1f)
                                else -> offRaw.coerceIn(0f, 1f)
                            }
                            if (baseColor != null) {
                                val finalColor = applyStopOpacity(baseColor, stopOpacity)
                                stops.add(SvgGradStop(fmt(offset), finalColor))
                            }
                        }
                    }
                    XmlPullParser.END_TAG -> {
                        if (parser.name == "linearGradient" || parser.name == "radialGradient") {
                            if (!currentId.isNullOrBlank() && stops.isNotEmpty()) {
                                if (isRadial) {
                                    val (mappedCx, mappedCy) = mapPoint(gradMatrix, rawCx, rawCy)
                                    val (pEdgeX, pEdgeY) = mapPoint(gradMatrix, rawCx + rawR, rawCy)
                                    val (pEdgeX2, pEdgeY2) = mapPoint(gradMatrix, rawCx, rawCy + rawR)
                                    val d1 = hypotFloat(pEdgeX - mappedCx, pEdgeY - mappedCy)
                                    val d2 = hypotFloat(pEdgeX2 - mappedCx, pEdgeY2 - mappedCy)
                                    val mappedR = max(d1, d2).coerceAtLeast(0.1f)

                                    map[currentId] = SvgGradSpec.Radial(
                                        id = currentId,
                                        centerX = fmt(mappedCx),
                                        centerY = fmt(mappedCy),
                                        gradientRadius = fmt(mappedR),
                                        stops = stops.toList()
                                    )
                                } else {
                                    map[currentId] = SvgGradSpec.Linear(
                                        id = currentId,
                                        x1 = x1,
                                        y1 = y1,
                                        x2 = x2,
                                        y2 = y2,
                                        stops = stops.toList()
                                    )
                                }
                            }
                            currentId = null
                        }
                    }
                }
                eventType = parser.next()
            }
        } catch (_: Throwable) {
        }
        return map
    }

    private fun hypotFloat(dx: Float, dy: Float): Float {
        return sqrt((dx * dx + dy * dy).toDouble()).toFloat()
    }

    private fun parseTransformMatrix(transformAttr: String?): Matrix {
        val result = Matrix()
        if (transformAttr.isNullOrBlank()) return result

        val regex = Regex("""([a-zA-Z]+)\s*\(([^)]+)\)""")
        regex.findAll(transformAttr).forEach { match ->
            val fn = match.groupValues[1].lowercase(Locale.US)
            val args = match.groupValues[2].split(Regex("[\\s,]+")).mapNotNull { it.toFloatOrNull() }
            val step = Matrix()
            when (fn) {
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
                        step.setTranslate(args[0], args.getOrElse(1) { 0f })
                    }
                }
                "scale" -> {
                    if (args.isNotEmpty()) {
                        val sx = args[0]
                        val sy = args.getOrElse(1) { sx }
                        step.setScale(sx, sy)
                    }
                }
                "rotate" -> {
                    if (args.isNotEmpty()) {
                        if (args.size >= 3) {
                            step.setRotate(args[0], args[1], args[2])
                        } else {
                            step.setRotate(args[0])
                        }
                    }
                }
            }
            if (!step.isIdentity) {
                result.preConcat(step)
            }
        }
        return result
    }

    private fun parseInlineStyle(style: String?): Map<String, String> {
        if (style.isNullOrBlank()) return emptyMap()
        val result = mutableMapOf<String, String>()
        style.split(";").forEach { part ->
            val idx = part.indexOf(':')
            if (idx > 0) {
                val k = part.substring(0, idx).trim().lowercase(Locale.US)
                val v = part.substring(idx + 1).trim()
                result[k] = v
            }
        }
        return result
    }

    private fun extractUrlId(value: String?): String? {
        if (value.isNullOrBlank()) return null
        val m = Regex("""url\(\s*#([^)\s]+)\s*\)""").find(value)
        return m?.groupValues?.getOrNull(1)
    }

    private fun normalizeColor(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val t = raw.trim().lowercase(Locale.US)
        if (t == "none" || t == "transparent") return null

        if (t.startsWith("#")) {
            val hex = t.removePrefix("#")
            return when (hex.length) {
                3 -> "#FF${hex[0]}${hex[0]}${hex[1]}${hex[1]}${hex[2]}${hex[2]}".uppercase(Locale.US)
                6 -> "#FF$hex".uppercase(Locale.US)
                8 -> {
                    val rrggbb = hex.substring(0, 6)
                    val aa = hex.substring(6, 8)
                    "#$aa$rrggbb".uppercase(Locale.US)
                }
                else -> null
            }
        }

        if (t.startsWith("rgb(") || t.startsWith("rgba(")) {
            val inner = t.substringAfter("(").substringBeforeLast(")")
            val parts = inner.split(Regex("[\\s,/]+")).filter { it.isNotBlank() }
            if (parts.size >= 3) {
                fun parseChannel(token: String): Int? {
                    return if (token.endsWith("%")) {
                        val pct = token.removeSuffix("%").toFloatOrNull() ?: return null
                        ((pct / 100f) * 255f).roundToInt().coerceIn(0, 255)
                    } else {
                        token.toFloatOrNull()?.roundToInt()?.coerceIn(0, 255)
                    }
                }
                val r = parseChannel(parts[0]) ?: return null
                val g = parseChannel(parts[1]) ?: return null
                val b = parseChannel(parts[2]) ?: return null
                val a = if (parts.size >= 4) {
                    val aToken = parts[3]
                    if (aToken.endsWith("%")) {
                        val pct = aToken.removeSuffix("%").toFloatOrNull() ?: 100f
                        ((pct / 100f) * 255f).roundToInt().coerceIn(0, 255)
                    } else {
                        val f = aToken.toFloatOrNull() ?: 1f
                        if (f <= 1f) (f * 255f).roundToInt().coerceIn(0, 255) else f.roundToInt().coerceIn(0, 255)
                    }
                } else {
                    255
                }
                return String.format(Locale.US, "#%02X%02X%02X%02X", a, r, g, b)
            }
        }

        return when (t) {
            "black" -> "#FF000000"
            "white" -> "#FFFFFFFF"
            "red" -> "#FFFF0000"
            "green" -> "#FF00FF00"
            "blue" -> "#FF0000FF"
            "yellow" -> "#FFFFFF00"
            else -> null
        }
    }

    private fun toDp(raw: String?, fallbackViewport: String): String {
        if (raw.isNullOrBlank()) return "${fallbackViewport}dp"
        val cleaned = raw.trim().replace("px", "").replace("dp", "").replace("pt", "")
        val num = cleaned.toFloatOrNull() ?: return "${fallbackViewport}dp"
        return "${fmt(num)}dp"
    }

    private fun cleanNumber(raw: String): String {
        val cleaned = raw.trim().replace("px", "").replace("dp", "").replace("pt", "")
        return cleaned.toFloatOrNull()?.let { fmt(it) } ?: "24"
    }

    private fun fmt(v: Float): String {
        return if (v % 1f == 0f) v.toInt().toString()
        else String.format(Locale.US, "%.2f", v).trimEnd('0').trimEnd('.')
    }

    private fun escapeXmlAttr(s: String): String =
        s.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;")
}
