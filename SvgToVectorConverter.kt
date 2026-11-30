package com.abd.xmlviewer

import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.StringReader
import java.util.Locale

private data class SvgGradStop(val offset: String, val color: String)
private data class SvgLinearGrad(
    val id: String,
    val x1: String,
    val y1: String,
    val x2: String,
    val y2: String,
    val stops: List<SvgGradStop>
)

private data class InheritableStyle(
    val fill: String? = null,
    val stroke: String? = null,
    val strokeWidth: String? = null,
    val fillOpacity: String? = null,
    val strokeOpacity: String? = null,
    val fillRule: String? = null
)

private data class GroupTransform(
    val translateX: Float = 0f,
    val translateY: Float = 0f,
    val scaleX: Float = 1f,
    val scaleY: Float = 1f,
    val rotation: Float = 0f,
    val pivotX: Float = 0f,
    val pivotY: Float = 0f
) {
    fun hasAnyTransform(): Boolean =
        translateX != 0f || translateY != 0f || scaleX != 1f || scaleY != 1f || rotation != 0f
}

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
        val groupStack = arrayListOf<String>()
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
                            val baseStyle = mergeInheritableStyle(parser, InheritableStyle())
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
                                styleStack.add(mergeInheritableStyle(parser, currentStyle))

                                val tr = parseTransform(parser.getAttributeValue(null, "transform"))
                                val indent = "    ".repeat(groupStack.size + 1)
                                appendOpeningGroup(out, indent, tr)
                                groupStack.add(indent)
                            }
                        }
                        else -> {
                            if (!inDefs) {
                                val pathData = tagToPathData(parser)
                                if (!pathData.isNullOrBlank()) {
                                    val shapeTransform = parseTransform(parser.getAttributeValue(null, "transform"))
                                    val inheritedStyle = styleStack.lastOrNull() ?: InheritableStyle()
                                    var pathIndentLevel = groupStack.size + 1

                                    if (shapeTransform.hasAnyTransform()) {
                                        val grpIndent = "    ".repeat(pathIndentLevel)
                                        appendOpeningGroup(out, grpIndent, shapeTransform)
                                        pathIndentLevel++
                                        appendVectorPath(
                                            parser = parser,
                                            pathData = pathData,
                                            gradients = gradients,
                                            cssClasses = cssClasses,
                                            inheritedStyle = inheritedStyle,
                                            out = out,
                                            indentLevel = pathIndentLevel,
                                            defaultFallbackColor = defaultFallbackColor
                                        )
                                        out.append("$grpIndent</group>\n")
                                    } else {
                                        appendVectorPath(
                                            parser = parser,
                                            pathData = pathData,
                                            gradients = gradients,
                                            cssClasses = cssClasses,
                                            inheritedStyle = inheritedStyle,
                                            out = out,
                                            indentLevel = pathIndentLevel,
                                            defaultFallbackColor = defaultFallbackColor
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    when (parser.name) {
                        "defs" -> inDefs = false
                        "g" -> {
                            if (!inDefs) {
                                if (styleStack.size > 1) {
                                    styleStack.removeAt(styleStack.size - 1)
                                }
                                if (groupStack.isNotEmpty()) {
                                    val indent = groupStack.removeAt(groupStack.size - 1)
                                    out.append("$indent</group>\n")
                                }
                            }
                        }
                        "svg" -> {
                            if (styleStack.isNotEmpty()) {
                                styleStack.removeAt(styleStack.size - 1)
                            }
                            while (groupStack.isNotEmpty()) {
                                val indent = groupStack.removeAt(groupStack.size - 1)
                                out.append("$indent</group>\n")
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

    private fun mergeInheritableStyle(parser: XmlPullParser, base: InheritableStyle): InheritableStyle {
        val inlineMap = parseInlineStyle(parser.getAttributeValue(null, "style"))
        return InheritableStyle(
            fill = parser.getAttributeValue(null, "fill")?.trim()?.takeIf { it.isNotEmpty() }
                ?: inlineMap["fill"]
                ?: base.fill,
            stroke = parser.getAttributeValue(null, "stroke")?.trim()?.takeIf { it.isNotEmpty() }
                ?: inlineMap["stroke"]
                ?: base.stroke,
            strokeWidth = parser.getAttributeValue(null, "stroke-width")?.trim()?.takeIf { it.isNotEmpty() }
                ?: inlineMap["stroke-width"]
                ?: base.strokeWidth,
            fillOpacity = parser.getAttributeValue(null, "fill-opacity")?.trim()?.takeIf { it.isNotEmpty() }
                ?: inlineMap["fill-opacity"]
                ?: base.fillOpacity,
            strokeOpacity = parser.getAttributeValue(null, "stroke-opacity")?.trim()?.takeIf { it.isNotEmpty() }
                ?: inlineMap["stroke-opacity"]
                ?: base.strokeOpacity,
            fillRule = parser.getAttributeValue(null, "fill-rule")?.trim()?.takeIf { it.isNotEmpty() }
                ?: inlineMap["fill-rule"]
                ?: base.fillRule
        )
    }

    private fun appendOpeningGroup(out: StringBuilder, indent: String, tr: GroupTransform) {
        out.append("$indent<group\n")
        if (tr.translateX != 0f) out.append("$indent    android:translateX=\"${fmt(tr.translateX)}\"\n")
        if (tr.translateY != 0f) out.append("$indent    android:translateY=\"${fmt(tr.translateY)}\"\n")
        if (tr.scaleX != 1f) out.append("$indent    android:scaleX=\"${fmt(tr.scaleX)}\"\n")
        if (tr.scaleY != 1f) out.append("$indent    android:scaleY=\"${fmt(tr.scaleY)}\"\n")
        if (tr.rotation != 0f) out.append("$indent    android:rotation=\"${fmt(tr.rotation)}\"\n")
        if (tr.pivotX != 0f) out.append("$indent    android:pivotX=\"${fmt(tr.pivotX)}\"\n")
        if (tr.pivotY != 0f) out.append("$indent    android:pivotY=\"${fmt(tr.pivotY)}\"\n")
        out.append("$indent>\n")
    }

    private fun appendVectorPath(
        parser: XmlPullParser,
        pathData: String,
        gradients: Map<String, SvgLinearGrad>,
        cssClasses: Map<String, Map<String, String>>,
        inheritedStyle: InheritableStyle,
        out: StringBuilder,
        indentLevel: Int,
        defaultFallbackColor: String
    ) {
        val indent = "    ".repeat(indentLevel)
        val classMap = mutableMapOf<String, String>()

        val classAttr = parser.getAttributeValue(null, "class").orEmpty()
        if (classAttr.isNotBlank()) {
            classAttr.trim().split(Regex("\\s+")).forEach { cls ->
                cssClasses[cls]?.let { classMap.putAll(it) }
            }
        }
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

        val fillOpacityRaw = (parser.getAttributeValue(null, "fill-opacity")?.trim()?.takeIf { it.isNotEmpty() }
            ?: inlineMap["fill-opacity"]
            ?: classMap["fill-opacity"]
            ?: inheritedStyle.fillOpacity)?.trim()

        val strokeOpacityRaw = (parser.getAttributeValue(null, "stroke-opacity")?.trim()?.takeIf { it.isNotEmpty() }
            ?: inlineMap["stroke-opacity"]
            ?: classMap["stroke-opacity"]
            ?: inheritedStyle.strokeOpacity)?.trim()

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
            }
        }

        fillOpacityRaw?.toFloatOrNull()?.let {
            out.append("\n$indent    android:fillAlpha=\"${fmt(it.coerceIn(0f, 1f))}\"")
        }
        strokeOpacityRaw?.toFloatOrNull()?.let {
            out.append("\n$indent    android:strokeAlpha=\"${fmt(it.coerceIn(0f, 1f))}\"")
        }

        if (fillRuleRaw.equals("evenodd", ignoreCase = true)) {
            out.append("\n$indent    android:fillType=\"evenOdd\"")
        }

        if (gradient != null && gradient.stops.isNotEmpty()) {
            out.append(">\n")
            out.append("$indent    <aapt:attr name=\"android:fillColor\">\n")
            out.append("$indent        <gradient\n")
            out.append("$indent            android:startX=\"${gradient.x1}\"\n")
            out.append("$indent            android:startY=\"${gradient.y1}\"\n")
            out.append("$indent            android:endX=\"${gradient.x2}\"\n")
            out.append("$indent            android:endY=\"${gradient.y2}\"\n")
            out.append("$indent            android:type=\"linear\">\n")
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

    private fun tagToPathData(parser: XmlPullParser): String? {
        return when (parser.name) {
            "path" -> parser.getAttributeValue(null, "d")?.trim()
            "circle" -> {
                val cx = parser.getAttributeValue(null, "cx")?.toFloatOrNull() ?: 0f
                val cy = parser.getAttributeValue(null, "cy")?.toFloatOrNull() ?: 0f
                val r = parser.getAttributeValue(null, "r")?.toFloatOrNull() ?: 0f
                if (r <= 0f) null
                else "M ${fmt(cx - r)},${fmt(cy)} a ${fmt(r)},${fmt(r)} 0 1,0 ${fmt(r * 2)},0 a ${fmt(r)},${fmt(r)} 0 1,0 -${fmt(r * 2)},0 z"
            }
            "ellipse" -> {
                val cx = parser.getAttributeValue(null, "cx")?.toFloatOrNull() ?: 0f
                val cy = parser.getAttributeValue(null, "cy")?.toFloatOrNull() ?: 0f
                val rx = parser.getAttributeValue(null, "rx")?.toFloatOrNull() ?: 0f
                val ry = parser.getAttributeValue(null, "ry")?.toFloatOrNull() ?: 0f
                if (rx <= 0f || ry <= 0f) null
                else "M ${fmt(cx - rx)},${fmt(cy)} a ${fmt(rx)},${fmt(ry)} 0 1,0 ${fmt(rx * 2)},0 a ${fmt(rx)},${fmt(ry)} 0 1,0 -${fmt(rx * 2)},0 z"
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
                    "M ${fmt(x + rxx)},${fmt(y)} L ${fmt(x + w - rxx)},${fmt(y)} " +
                        "Q ${fmt(x + w)},${fmt(y)} ${fmt(x + w)},${fmt(y + ryy)} " +
                        "L ${fmt(x + w)},${fmt(y + h - ryy)} " +
                        "Q ${fmt(x + w)},${fmt(y + h)} ${fmt(x + w - rxx)},${fmt(y + h)} " +
                        "L ${fmt(x + rxx)},${fmt(y + h)} " +
                        "Q ${fmt(x)},${fmt(y + h)} ${fmt(x)},${fmt(y + h - ryy)} " +
                        "L ${fmt(x)},${fmt(y + ryy)} " +
                        "Q ${fmt(x)},${fmt(y)} ${fmt(x + rxx)},${fmt(y)} Z"
                } else {
                    "M ${fmt(x)},${fmt(y)} L ${fmt(x + w)},${fmt(y)} L ${fmt(x + w)},${fmt(y + h)} L ${fmt(x)},${fmt(y + h)} Z"
                }
            }
            "line" -> {
                val x1 = parser.getAttributeValue(null, "x1")?.toFloatOrNull() ?: 0f
                val y1 = parser.getAttributeValue(null, "y1")?.toFloatOrNull() ?: 0f
                val x2 = parser.getAttributeValue(null, "x2")?.toFloatOrNull() ?: 0f
                val y2 = parser.getAttributeValue(null, "y2")?.toFloatOrNull() ?: 0f
                "M ${fmt(x1)},${fmt(y1)} L ${fmt(x2)},${fmt(y2)}"
            }
            "polygon", "polyline" -> {
                val ptsRaw = parser.getAttributeValue(null, "points")?.trim().orEmpty()
                val nums = ptsRaw.split(Regex("[\\s,]+")).mapNotNull { it.toFloatOrNull() }
                if (nums.size < 4) return null
                val sb = StringBuilder()
                sb.append("M ${fmt(nums[0])},${fmt(nums[1])}")
                var i = 2
                while (i + 1 < nums.size) {
                    sb.append(" L ${fmt(nums[i])},${fmt(nums[i + 1])}")
                    i += 2
                }
                if (parser.name == "polygon") sb.append(" Z")
                sb.toString()
            }
            else -> null
        }
    }

    private fun parseGradients(svgContent: String): Map<String, SvgLinearGrad> {
        val map = mutableMapOf<String, SvgLinearGrad>()
        try {
            val parser = Xml.newPullParser()
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
            parser.setInput(StringReader(svgContent))

            var currentId: String? = null
            var x1 = "0"
            var y1 = "0"
            var x2 = "24"
            var y2 = "24"
            val stops = mutableListOf<SvgGradStop>()

            var eventType = parser.eventType
            while (eventType != XmlPullParser.END_DOCUMENT) {
                when (eventType) {
                    XmlPullParser.START_TAG -> {
                        if (parser.name == "linearGradient") {
                            currentId = parser.getAttributeValue(null, "id")
                            x1 = cleanNumber(parser.getAttributeValue(null, "x1") ?: "0")
                            y1 = cleanNumber(parser.getAttributeValue(null, "y1") ?: "0")
                            x2 = cleanNumber(parser.getAttributeValue(null, "x2") ?: "24")
                            y2 = cleanNumber(parser.getAttributeValue(null, "y2") ?: "24")
                            stops.clear()
                        } else if (parser.name == "stop" && currentId != null) {
                            val styleMap = parseInlineStyle(parser.getAttributeValue(null, "style"))
                            val cRaw = parser.getAttributeValue(null, "stop-color") ?: styleMap["stop-color"]
                            val color = normalizeColor(cRaw)
                            val offRaw = (parser.getAttributeValue(null, "offset") ?: styleMap["offset"])
                                ?.trim()?.removeSuffix("%")?.toFloatOrNull()
                            val offset = when {
                                offRaw == null -> stops.size.toFloat()
                                offRaw > 1f -> (offRaw / 100f).coerceIn(0f, 1f)
                                else -> offRaw.coerceIn(0f, 1f)
                            }
                            if (color != null) {
                                stops.add(SvgGradStop(fmt(offset), color))
                            }
                        }
                    }
                    XmlPullParser.END_TAG -> {
                        if (parser.name == "linearGradient") {
                            if (!currentId.isNullOrBlank() && stops.isNotEmpty()) {
                                map[currentId] = SvgLinearGrad(currentId, x1, y1, x2, y2, stops.toList())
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

    private fun parseTransform(transformAttr: String?): GroupTransform {
        if (transformAttr.isNullOrBlank()) return GroupTransform()
        var tx = 0f
        var ty = 0f
        var sx = 1f
        var sy = 1f
        var rot = 0f
        var px = 0f
        var py = 0f

        val regex = Regex("""([a-zA-Z]+)\(([^)]+)\)""")
        regex.findAll(transformAttr).forEach { match ->
            val fn = match.groupValues[1].lowercase(Locale.US)
            val args = match.groupValues[2].split(Regex("[\\s,]+")).mapNotNull { it.toFloatOrNull() }
            when (fn) {
                "translate" -> {
                    if (args.isNotEmpty()) tx += args[0]
                    if (args.size > 1) ty += args[1]
                }
                "scale" -> {
                    if (args.isNotEmpty()) {
                        sx *= args[0]
                        sy *= if (args.size > 1) args[1] else args[0]
                    }
                }
                "rotate" -> {
                    if (args.isNotEmpty()) {
                        rot += args[0]
                        if (args.size >= 3) {
                            px = args[1]
                            py = args[2]
                        }
                    }
                }
            }
        }
        return GroupTransform(tx, ty, sx, sy, rot, px, py)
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
                8 -> "#$hex".uppercase(Locale.US)
                else -> null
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
        val cleaned = raw.trim().replace("px", "").replace("dp", "")
        val num = cleaned.toFloatOrNull() ?: return "${fallbackViewport}dp"
        return "${fmt(num)}dp"
    }

    private fun cleanNumber(raw: String): String {
        val cleaned = raw.trim().replace("px", "").replace("dp", "")
        return cleaned.toFloatOrNull()?.let { fmt(it) } ?: "24"
    }

    private fun fmt(v: Float): String {
        return if (v % 1f == 0f) v.toInt().toString()
        else String.format(Locale.US, "%.2f", v).trimEnd('0').trimEnd('.')
    }

    private fun escapeXmlAttr(s: String): String =
        s.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;")
}
