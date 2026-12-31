package com.example.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * Pure Android SDK (org.json) serializer for EditParams.
 * Zero reflection, zero Moshi/Enum-key/Pair crash risks, and fully R8/ProGuard-safe.
 */
object EditParamsSerializer {

    private fun Float.safeDouble(fallback: Double = 0.0): Double =
        if (this.isFinite()) this.toDouble() else fallback

    fun toJson(params: EditParams): String = runCatching {
        val root = JSONObject()
        root.put("filmSim", params.filmSim.name)
        root.put("filmSimStrength", params.filmSimStrength.safeDouble(100.0))
        if (params.customLutName != null) root.put("customLutName", params.customLutName)
        if (params.customLutPath != null) root.put("customLutPath", params.customLutPath)
        root.put("customLutStrength", params.customLutStrength.safeDouble(100.0))

        root.put("exposure", params.exposure.safeDouble())
        root.put("contrast", params.contrast.safeDouble())
        root.put("highlights", params.highlights.safeDouble())
        root.put("shadows", params.shadows.safeDouble())
        root.put("whites", params.whites.safeDouble())
        root.put("blacks", params.blacks.safeDouble())

        val tc = JSONObject().apply {
            put("master", encodeCurve(params.toneCurves.master))
            put("red", encodeCurve(params.toneCurves.red))
            put("green", encodeCurve(params.toneCurves.green))
            put("blue", encodeCurve(params.toneCurves.blue))
        }
        root.put("toneCurves", tc)

        root.put("warmth", params.warmth.safeDouble())
        root.put("tint", params.tint.safeDouble())
        root.put("vibrance", params.vibrance.safeDouble())
        root.put("saturation", params.saturation.safeDouble())
        root.put("blackAndWhite", params.blackAndWhite)

        val hslObj = JSONObject()
        params.hsl.forEach { (band, adj) ->
            hslObj.put(
                band.name,
                JSONObject()
                    .put("h", adj.hue.safeDouble())
                    .put("s", adj.saturation.safeDouble())
                    .put("l", adj.luminance.safeDouble()),
            )
        }
        root.put("hsl", hslObj)

        root.put(
            "colorGrading",
            JSONObject()
                .put("shadows", encodeWheel(params.colorGrading.shadows))
                .put("midtones", encodeWheel(params.colorGrading.midtones))
                .put("highlights", encodeWheel(params.colorGrading.highlights))
                .put("balance", params.colorGrading.balance.safeDouble()),
        )

        root.put("texture", params.texture.safeDouble())
        root.put("clarity", params.clarity.safeDouble())
        root.put("dehaze", params.dehaze.safeDouble())
        root.put("filmGrain", params.filmGrain.safeDouble())
        root.put("halation", params.halation.safeDouble())
        root.put("bloom", params.bloom.safeDouble())
        root.put("bokeh", params.bokeh.safeDouble())
        root.put("vignetteAmount", params.vignetteAmount.safeDouble())
        root.put("vignetteMidpoint", params.vignetteMidpoint.safeDouble(50.0))
        root.put("vignetteFeather", params.vignetteFeather.safeDouble(60.0))

        root.put("pureDenoise", params.pureDenoise.safeDouble())
        root.put("pureDetail", params.pureDetail.safeDouble())
        root.put("sharpen", params.sharpen.safeDouble())
        root.put("noiseReduction", params.noiseReduction.safeDouble())
        root.put("colorNoiseReduction", params.colorNoiseReduction.safeDouble())

        root.put("lensDistortion", params.lensDistortion.safeDouble())
        root.put("chromaticAberration", params.chromaticAberration.safeDouble())

        val c = params.crop
        root.put(
            "crop",
            JSONObject()
                .put("left", c.left.safeDouble(0.0))
                .put("top", c.top.safeDouble(0.0))
                .put("right", c.right.safeDouble(1.0))
                .put("bottom", c.bottom.safeDouble(1.0))
                .put("rotationDeg", c.rotationDeg)
                .put("straightenDeg", c.straightenDeg.safeDouble())
                .put("flipHorizontal", c.flipHorizontal)
                .put("flipVertical", c.flipVertical)
                .put("aspectPreset", c.aspectPreset.name),
        )

        val masksArr = JSONArray()
        params.masks.take(EditParams.MAX_MASKS).forEach { m ->
            masksArr.put(encodeMask(m))
        }
        root.put("masks", masksArr)
        root.toString()
    }.getOrElse { "{}" }

    fun fromJson(json: String): EditParams? = runCatching {
        val root = JSONObject(json)
        val defaults = EditParams()

        val filmSim = root.optString("filmSim", defaults.filmSim.name).let { name ->
            FilmSimProfile.entries.find { it.name == name } ?: defaults.filmSim
        }

        val tcObj = root.optJSONObject("toneCurves")
        val toneCurves = if (tcObj != null) {
            ToneCurves(
                master = decodeCurve(tcObj.optJSONArray("master")),
                red = decodeCurve(tcObj.optJSONArray("red")),
                green = decodeCurve(tcObj.optJSONArray("green")),
                blue = decodeCurve(tcObj.optJSONArray("blue")),
            )
        } else defaults.toneCurves

        val hslObj = root.optJSONObject("hsl")
        val hslMap = HslBand.entries.associateWith { band ->
            val o = hslObj?.optJSONObject(band.name)
            if (o != null) {
                HslAdjustment(
                    hue = o.optDouble("h", 0.0).toFloat(),
                    saturation = o.optDouble("s", 0.0).toFloat(),
                    luminance = o.optDouble("l", 0.0).toFloat(),
                )
            } else HslAdjustment()
        }

        val cgObj = root.optJSONObject("colorGrading")
        val colorGrading = if (cgObj != null) {
            ColorGrading(
                shadows = decodeWheel(cgObj.optJSONObject("shadows")),
                midtones = decodeWheel(cgObj.optJSONObject("midtones")),
                highlights = decodeWheel(cgObj.optJSONObject("highlights")),
                balance = cgObj.optDouble("balance", 0.0).toFloat(),
            )
        } else defaults.colorGrading

        val cObj = root.optJSONObject("crop")
        val crop = if (cObj != null) {
            CropSettings(
                left = cObj.optDouble("left", 0.0).toFloat(),
                top = cObj.optDouble("top", 0.0).toFloat(),
                right = cObj.optDouble("right", 1.0).toFloat(),
                bottom = cObj.optDouble("bottom", 1.0).toFloat(),
                rotationDeg = cObj.optInt("rotationDeg", 0),
                straightenDeg = cObj.optDouble("straightenDeg", 0.0).toFloat(),
                flipHorizontal = cObj.optBoolean("flipHorizontal", false),
                flipVertical = cObj.optBoolean("flipVertical", false),
                aspectPreset = cObj.optString("aspectPreset", AspectPreset.ORIGINAL.name).let { n ->
                    AspectPreset.entries.find { it.name == n } ?: AspectPreset.ORIGINAL
                },
            )
        } else defaults.crop

        val masksArr = root.optJSONArray("masks")
        val masks = ArrayList<LocalMask>()
        if (masksArr != null) {
            for (i in 0 until minOf(masksArr.length(), EditParams.MAX_MASKS)) {
                masksArr.optJSONObject(i)?.let { masks.add(decodeMask(it)) }
            }
        }

        EditParams(
            filmSim = filmSim,
            filmSimStrength = root.optDouble("filmSimStrength", 100.0).toFloat(),
            customLutName = root.optString("customLutName", "").ifBlank { null },
            customLutPath = root.optString("customLutPath", "").ifBlank { null },
            customLutStrength = root.optDouble("customLutStrength", 100.0).toFloat(),
            exposure = root.optDouble("exposure", 0.0).toFloat(),
            contrast = root.optDouble("contrast", 0.0).toFloat(),
            highlights = root.optDouble("highlights", 0.0).toFloat(),
            shadows = root.optDouble("shadows", 0.0).toFloat(),
            whites = root.optDouble("whites", 0.0).toFloat(),
            blacks = root.optDouble("blacks", 0.0).toFloat(),
            toneCurves = toneCurves,
            warmth = root.optDouble("warmth", 0.0).toFloat(),
            tint = root.optDouble("tint", 0.0).toFloat(),
            vibrance = root.optDouble("vibrance", 0.0).toFloat(),
            saturation = root.optDouble("saturation", 0.0).toFloat(),
            blackAndWhite = root.optBoolean("blackAndWhite", false),
            hsl = hslMap,
            colorGrading = colorGrading,
            texture = root.optDouble("texture", 0.0).toFloat(),
            clarity = root.optDouble("clarity", 0.0).toFloat(),
            dehaze = root.optDouble("dehaze", 0.0).toFloat(),
            filmGrain = root.optDouble("filmGrain", 0.0).toFloat(),
            halation = root.optDouble("halation", 0.0).toFloat(),
            bloom = root.optDouble("bloom", 0.0).toFloat(),
            bokeh = root.optDouble("bokeh", 0.0).toFloat(),
            vignetteAmount = root.optDouble("vignetteAmount", 0.0).toFloat(),
            vignetteMidpoint = root.optDouble("vignetteMidpoint", 50.0).toFloat(),
            vignetteFeather = root.optDouble("vignetteFeather", 60.0).toFloat(),
            pureDenoise = root.optDouble("pureDenoise", 0.0).toFloat(),
            pureDetail = root.optDouble("pureDetail", 0.0).toFloat(),
            sharpen = root.optDouble("sharpen", 0.0).toFloat(),
            noiseReduction = root.optDouble("noiseReduction", 0.0).toFloat(),
            colorNoiseReduction = root.optDouble("colorNoiseReduction", 0.0).toFloat(),
            lensDistortion = root.optDouble("lensDistortion", 0.0).toFloat(),
            chromaticAberration = root.optDouble("chromaticAberration", 0.0).toFloat(),
            crop = crop,
            masks = masks,
        )
    }.getOrNull()

    private fun encodeCurve(points: List<CurvePoint>): JSONArray = JSONArray().apply {
        points.forEach { pt ->
            put(JSONObject().put("x", pt.x.safeDouble()).put("y", pt.y.safeDouble()))
        }
    }

    private fun decodeCurve(arr: JSONArray?): List<CurvePoint> {
        if (arr == null || arr.length() < 2) return ToneCurves.defaultCurve()
        val list = ArrayList<CurvePoint>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            list.add(
                CurvePoint(
                    x = o.optDouble("x", 0.0).toFloat().coerceIn(0f, 1f),
                    y = o.optDouble("y", 0.0).toFloat().coerceIn(0f, 1f),
                ),
            )
        }
        return if (list.size >= 2) list else ToneCurves.defaultCurve()
    }

    private fun encodeWheel(w: ColorWheelValue): JSONObject = JSONObject()
        .put("h", w.hueDeg.safeDouble())
        .put("s", w.saturation.safeDouble())
        .put("l", w.luminance.safeDouble())

    private fun decodeWheel(o: JSONObject?): ColorWheelValue = if (o == null) ColorWheelValue() else ColorWheelValue(
        hueDeg = o.optDouble("h", 0.0).toFloat(),
        saturation = o.optDouble("s", 0.0).toFloat(),
        luminance = o.optDouble("l", 0.0).toFloat(),
    )

    private fun encodeMask(m: LocalMask): JSONObject = JSONObject().apply {
        put("id", m.id)
        put("name", m.name)
        put("type", m.type.name)
        put("enabled", m.enabled)
        put("inverted", m.inverted)
        put("amount", m.amount.safeDouble(100.0))
        put("feather", m.feather.safeDouble(45.0))
        put("startX", m.startX.safeDouble(0.5))
        put("startY", m.startY.safeDouble(0.0))
        put("endX", m.endX.safeDouble(0.5))
        put("endY", m.endY.safeDouble(0.55))
        put("radiusX", m.radiusX.safeDouble(0.30))
        put("radiusY", m.radiusY.safeDouble(0.35))
        put("rangeMin", m.rangeMin.safeDouble(0.45))
        put("rangeMax", m.rangeMax.safeDouble(0.95))
        put("targetHueDeg", m.targetHueDeg.safeDouble(210.0))
        put("hueWidthDeg", m.hueWidthDeg.safeDouble(45.0))
        put("exposure", m.exposure.safeDouble())
        put("contrast", m.contrast.safeDouble())
        put("saturation", m.saturation.safeDouble())
        put("highlights", m.highlights.safeDouble())
        put("shadows", m.shadows.safeDouble())
        put("whites", m.whites.safeDouble())
        put("blacks", m.blacks.safeDouble())
        put("warmth", m.warmth.safeDouble())
        put("tint", m.tint.safeDouble())
        put("clarity", m.clarity.safeDouble())
        put("dehaze", m.dehaze.safeDouble())
        put("texture", m.texture.safeDouble())
        val strokes = JSONArray()
        m.brushStrokes.forEach { st ->
            val pts = JSONArray()
            st.points.forEach { (px, py) ->
                pts.put(JSONArray().put(px.safeDouble(0.5)).put(py.safeDouble(0.5)))
            }
            strokes.put(
                JSONObject()
                    .put("radius", st.radius.safeDouble(0.08))
                    .put("erase", st.erase)
                    .put("points", pts),
            )
        }
        put("brushStrokes", strokes)
    }

    private fun decodeMask(o: JSONObject): LocalMask {
        val type = o.optString("type", MaskType.RADIAL_GRADIENT.name).let { n ->
            MaskType.entries.find { it.name == n } ?: MaskType.RADIAL_GRADIENT
        }
        val strokesArr = o.optJSONArray("brushStrokes")
        val strokes = ArrayList<BrushStroke>()
        if (strokesArr != null) {
            for (i in 0 until strokesArr.length()) {
                val so = strokesArr.optJSONObject(i) ?: continue
                val ptsArr = so.optJSONArray("points")
                val pts = ArrayList<Pair<Float, Float>>()
                if (ptsArr != null) {
                    for (j in 0 until ptsArr.length()) {
                        val pa = ptsArr.optJSONArray(j) ?: continue
                        pts.add(pa.optDouble(0, 0.5).toFloat() to pa.optDouble(1, 0.5).toFloat())
                    }
                }
                strokes.add(
                    BrushStroke(
                        points = pts,
                        radius = so.optDouble("radius", 0.08).toFloat(),
                        erase = so.optBoolean("erase", false),
                    ),
                )
            }
        }
        return LocalMask(
            id = o.optString("id").ifBlank { java.util.UUID.randomUUID().toString() },
            name = o.optString("name", type.label),
            type = type,
            enabled = o.optBoolean("enabled", true),
            inverted = o.optBoolean("inverted", false),
            amount = o.optDouble("amount", 100.0).toFloat(),
            feather = o.optDouble("feather", 45.0).toFloat(),
            startX = o.optDouble("startX", 0.5).toFloat(),
            startY = o.optDouble("startY", 0.0).toFloat(),
            endX = o.optDouble("endX", 0.5).toFloat(),
            endY = o.optDouble("endY", 0.55).toFloat(),
            radiusX = o.optDouble("radiusX", 0.30).toFloat(),
            radiusY = o.optDouble("radiusY", 0.35).toFloat(),
            rangeMin = o.optDouble("rangeMin", 0.45).toFloat(),
            rangeMax = o.optDouble("rangeMax", 0.95).toFloat(),
            targetHueDeg = o.optDouble("targetHueDeg", 210.0).toFloat(),
            hueWidthDeg = o.optDouble("hueWidthDeg", 45.0).toFloat(),
            brushStrokes = strokes,
            exposure = o.optDouble("exposure", 0.0).toFloat(),
            contrast = o.optDouble("contrast", 0.0).toFloat(),
            saturation = o.optDouble("saturation", 0.0).toFloat(),
            highlights = o.optDouble("highlights", 0.0).toFloat(),
            shadows = o.optDouble("shadows", 0.0).toFloat(),
            whites = o.optDouble("whites", 0.0).toFloat(),
            blacks = o.optDouble("blacks", 0.0).toFloat(),
            warmth = o.optDouble("warmth", 0.0).toFloat(),
            tint = o.optDouble("tint", 0.0).toFloat(),
            clarity = o.optDouble("clarity", 0.0).toFloat(),
            dehaze = o.optDouble("dehaze", 0.0).toFloat(),
            texture = o.optDouble("texture", 0.0).toFloat(),
        )
    }
}
