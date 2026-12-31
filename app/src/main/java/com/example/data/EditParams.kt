package com.example.data

import java.util.UUID

enum class FilmSimProfile(
    val displayName: String,
    val shortName: String,
    val badge: String,
    val isMonochrome: Boolean = false,
) {
    NATURAL("Natural / Off", "OFF", "STD"),
    CLASSIC_CHROME("Classic Chrome", "C.CHRM", "DOC"),
    VELVIA_50("Velvia 50", "VEL 50", "SLD"),
    PORTRA_400("Portra 400", "PRT 400", "NEG"),
    KODAK_GOLD_200("Kodak Gold 200", "GLD 200", "WARM"),
    CINESTILL_800T("CineStill 800T", "CS 800T", "TUNG"),
    ACROS_100_II("Acros 100 II", "ACROS", "B&W", isMonochrome = true),
    TRIX_400("Tri-X 400", "TRI-X", "B&W", isMonochrome = true),
    NOSTALGIC_NEGATIVE("Nostalgic Neg", "NOSTALG", "AMBR"),
}

enum class HslBand(val label: String, val centerHueDeg: Float, val colorHex: Long) {
    RED("Red", 0f, 0xFFEF4444),
    ORANGE("Orange", 30f, 0xFFF97316),
    YELLOW("Yellow", 60f, 0xFFEAB308),
    GREEN("Green", 120f, 0xFF22C55E),
    AQUA("Aqua", 180f, 0xFF06B6D4),
    BLUE("Blue", 225f, 0xFF3B82F6),
    PURPLE("Purple", 275f, 0xFFA855F7),
    MAGENTA("Magenta", 325f, 0xFFEC4899),
}

data class HslAdjustment(
    val hue: Float = 0f,        // -100..100
    val saturation: Float = 0f, // -100..100
    val luminance: Float = 0f,  // -100..100
)

data class CurvePoint(
    val x: Float,
    val y: Float,
)

data class ToneCurves(
    val master: List<CurvePoint> = defaultCurve(),
    val red: List<CurvePoint> = defaultCurve(),
    val green: List<CurvePoint> = defaultCurve(),
    val blue: List<CurvePoint> = defaultCurve(),
) {
    companion object {
        fun defaultCurve(): List<CurvePoint> = listOf(
            CurvePoint(0f, 0f),
            CurvePoint(0.25f, 0.25f),
            CurvePoint(0.5f, 0.5f),
            CurvePoint(0.75f, 0.75f),
            CurvePoint(1f, 1f),
        )
    }

    fun isIdentity(): Boolean =
        isCurveIdentity(master) && isCurveIdentity(red) &&
            isCurveIdentity(green) && isCurveIdentity(blue)

    private fun isCurveIdentity(pts: List<CurvePoint>): Boolean =
        pts.all { kotlin.math.abs(it.x - it.y) < 0.004f }
}

data class ColorWheelValue(
    val hueDeg: Float = 0f,     // 0..360
    val saturation: Float = 0f, // 0..1
    val luminance: Float = 0f,  // -1..1
)

data class ColorGrading(
    val shadows: ColorWheelValue = ColorWheelValue(),
    val midtones: ColorWheelValue = ColorWheelValue(),
    val highlights: ColorWheelValue = ColorWheelValue(),
    val balance: Float = 0f, // -100..100
)

enum class MaskType(val label: String) {
    PERSON("Person"),
    FACE_SKIN("Face Skin"),
    BODY_SKIN("Body Skin"),
    HAIR("Hair"),
    CLOTHES("Clothes"),
    SKY("Sky / BG"),
    LUMINANCE_RANGE("Luminance"),
    COLOR_RANGE("Color Range"),
    LINEAR_GRADIENT("Linear Grad"),
    RADIAL_GRADIENT("Radial Grad"),
    BRUSH("Brush"),
}

data class BrushStroke(
    val points: List<Pair<Float, Float>>, // normalized 0..1
    val radius: Float = 0.08f,
    val erase: Boolean = false,
)

data class LocalMask(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val type: MaskType,
    val enabled: Boolean = true,
    val inverted: Boolean = false,
    val amount: Float = 100f,     // 0..100
    val feather: Float = 45f,     // 0..100
    // Geometry / range parameters (normalized 0..1)
    val startX: Float = 0.5f,
    val startY: Float = 0.0f,
    val endX: Float = 0.5f,
    val endY: Float = 0.55f,
    val radiusX: Float = 0.30f,
    val radiusY: Float = 0.35f,
    val rangeMin: Float = 0.45f,
    val rangeMax: Float = 0.95f,
    val targetHueDeg: Float = 210f,
    val hueWidthDeg: Float = 45f,
    val brushStrokes: List<BrushStroke> = emptyList(),
    // Per-mask local adjustments
    val exposure: Float = 0f,     // -3..3 EV
    val contrast: Float = 0f,     // -100..100
    val saturation: Float = 0f,   // -100..100
    val highlights: Float = 0f,   // -100..100
    val shadows: Float = 0f,      // -100..100
    val whites: Float = 0f,       // -100..100
    val blacks: Float = 0f,       // -100..100
    val warmth: Float = 0f,       // -100..100
    val tint: Float = 0f,         // -100..100
    val clarity: Float = 0f,      // -100..100
    val dehaze: Float = 0f,       // -100..100
    val texture: Float = 0f,      // -100..100
) {
    fun deepCopy(): LocalMask = copy(
        id = UUID.randomUUID().toString(),
        brushStrokes = brushStrokes.map { it.copy(points = it.points.toList()) },
    )
}

enum class AspectPreset(val label: String, val ratio: Float?) {
    FREE("Free", null),
    ORIGINAL("Orig", null),
    SQUARE("1:1", 1f),
    RATIO_4_5("4:5", 4f / 5f),
    RATIO_3_2("3:2", 3f / 2f),
    RATIO_4_3("4:3", 4f / 3f),
    RATIO_16_9("16:9", 16f / 9f),
}

data class CropSettings(
    val left: Float = 0f,
    val top: Float = 0f,
    val right: Float = 1f,
    val bottom: Float = 1f,
    val rotationDeg: Int = 0,     // 0, 90, 180, 270
    val straightenDeg: Float = 0f, // -15..15
    val flipHorizontal: Boolean = false,
    val flipVertical: Boolean = false,
    val aspectPreset: AspectPreset = AspectPreset.ORIGINAL,
)

data class EditParams(
    // Profile / Film Simulation / 3D LUT
    val filmSim: FilmSimProfile = FilmSimProfile.NATURAL,
    val filmSimStrength: Float = 100f, // 0..100
    val customLutName: String? = null,
    val customLutPath: String? = null,
    val customLutStrength: Float = 100f,

    // Exposure
    val exposure: Float = 0f,   // -4..4 EV

    // Tone (monotonic C1-smooth zone-isolated)
    val contrast: Float = 0f,   // -100..100
    val highlights: Float = 0f, // -100..100
    val shadows: Float = 0f,    // -100..100
    val whites: Float = 0f,     // -100..100
    val blacks: Float = 0f,     // -100..100

    // Tone Curve
    val toneCurves: ToneCurves = ToneCurves(),

    // White Balance
    val warmth: Float = 0f,     // -100..100
    val tint: Float = 0f,       // -100..100

    // Color
    val vibrance: Float = 0f,   // -100..100
    val saturation: Float = 0f, // -100..100
    val blackAndWhite: Boolean = false,
    val hsl: Map<HslBand, HslAdjustment> = HslBand.entries.associateWith { HslAdjustment() },
    val colorGrading: ColorGrading = ColorGrading(),

    // Effects
    val texture: Float = 0f,         // -100..100
    val clarity: Float = 0f,         // -100..100
    val dehaze: Float = 0f,          // -100..100
    val filmGrain: Float = 0f,       // 0..100
    val halation: Float = 0f,        // 0..100
    val bloom: Float = 0f,           // 0..100
    val bokeh: Float = 0f,           // 0..100
    val vignetteAmount: Float = 0f,  // -100..100
    val vignetteMidpoint: Float = 50f, // 0..100
    val vignetteFeather: Float = 60f,  // 0..100

    // Detail (PureRAW + Classic)
    val pureDenoise: Float = 0f,          // 0..100
    val pureDetail: Float = 0f,           // 0..100
    val sharpen: Float = 0f,              // 0..100
    val noiseReduction: Float = 0f,       // 0..100
    val colorNoiseReduction: Float = 0f,  // 0..100

    // Optics
    val lensDistortion: Float = 0f,       // -100..100
    val chromaticAberration: Float = 0f,  // 0..100

    // Crop / Transform
    val crop: CropSettings = CropSettings(),

    // Local Masks (up to 8)
    val masks: List<LocalMask> = emptyList(),
) {
    fun deepCopy(): EditParams = copy(
        hsl = hsl.mapValues { it.value.copy() },
        toneCurves = ToneCurves(
            master = toneCurves.master.toList(),
            red = toneCurves.red.toList(),
            green = toneCurves.green.toList(),
            blue = toneCurves.blue.toList(),
        ),
        colorGrading = colorGrading.copy(
            shadows = colorGrading.shadows.copy(),
            midtones = colorGrading.midtones.copy(),
            highlights = colorGrading.highlights.copy(),
        ),
        crop = crop.copy(),
        masks = masks.map { it.deepCopy() },
    )

    companion object {
        const val MAX_MASKS = 8
    }
}

enum class CopyField(val label: String, val key: String) {
    PROFILE("Profile / Film Sim", "profile"),
    EXPOSURE("Exposure", "exposure"),
    TONE("Tone (H/S/W/B/C)", "tone"),
    TONE_CURVE("Tone Curve", "toneCurve"),
    WB("White Balance", "wb"),
    COLOR("Color & HSL", "color"),
    EFFECTS("Effects & Grain", "effects"),
    DETAIL("PureRAW & Detail", "detail"),
    OPTICS("Optics", "optics"),
    CROP("Crop & Rotate", "crop"),
    MASKS("Local Masks", "masks"),
}

data class CopySettingsMask(
    val fields: Set<CopyField> = PRESET_LOOK,
) {
    fun includes(field: CopyField): Boolean = field in fields

    companion object {
        val PRESET_ALL: Set<CopyField> = CopyField.entries.toSet()
        val PRESET_LOOK: Set<CopyField> = setOf(
            CopyField.PROFILE,
            CopyField.COLOR,
            CopyField.EFFECTS,
            CopyField.TONE_CURVE,
        )
        val PRESET_TONE: Set<CopyField> = setOf(
            CopyField.EXPOSURE,
            CopyField.TONE,
            CopyField.TONE_CURVE,
        )
        val PRESET_WB_ONLY: Set<CopyField> = setOf(CopyField.WB)
        val PRESET_NONE: Set<CopyField> = emptySet()
    }
}

object SelectiveCopyPaste {
    fun apply(
        source: EditParams,
        target: EditParams,
        mask: CopySettingsMask,
    ): EditParams {
        var result = target.deepCopy()
        if (mask.includes(CopyField.PROFILE)) {
            result = result.copy(
                filmSim = source.filmSim,
                filmSimStrength = source.filmSimStrength,
                customLutName = source.customLutName,
                customLutPath = source.customLutPath,
                customLutStrength = source.customLutStrength,
            )
        }
        if (mask.includes(CopyField.EXPOSURE)) {
            result = result.copy(exposure = source.exposure)
        }
        if (mask.includes(CopyField.TONE)) {
            result = result.copy(
                contrast = source.contrast,
                highlights = source.highlights,
                shadows = source.shadows,
                whites = source.whites,
                blacks = source.blacks,
            )
        }
        if (mask.includes(CopyField.TONE_CURVE)) {
            result = result.copy(
                toneCurves = ToneCurves(
                    master = source.toneCurves.master.toList(),
                    red = source.toneCurves.red.toList(),
                    green = source.toneCurves.green.toList(),
                    blue = source.toneCurves.blue.toList(),
                ),
            )
        }
        if (mask.includes(CopyField.WB)) {
            result = result.copy(
                warmth = source.warmth,
                tint = source.tint,
            )
        }
        if (mask.includes(CopyField.COLOR)) {
            result = result.copy(
                vibrance = source.vibrance,
                saturation = source.saturation,
                blackAndWhite = source.blackAndWhite,
                hsl = source.hsl.mapValues { it.value.copy() },
                colorGrading = source.colorGrading.copy(
                    shadows = source.colorGrading.shadows.copy(),
                    midtones = source.colorGrading.midtones.copy(),
                    highlights = source.colorGrading.highlights.copy(),
                ),
            )
        }
        if (mask.includes(CopyField.EFFECTS)) {
            result = result.copy(
                texture = source.texture,
                clarity = source.clarity,
                dehaze = source.dehaze,
                filmGrain = source.filmGrain,
                halation = source.halation,
                bloom = source.bloom,
                bokeh = source.bokeh,
                vignetteAmount = source.vignetteAmount,
                vignetteMidpoint = source.vignetteMidpoint,
                vignetteFeather = source.vignetteFeather,
            )
        }
        if (mask.includes(CopyField.DETAIL)) {
            result = result.copy(
                pureDenoise = source.pureDenoise,
                pureDetail = source.pureDetail,
                sharpen = source.sharpen,
                noiseReduction = source.noiseReduction,
                colorNoiseReduction = source.colorNoiseReduction,
            )
        }
        if (mask.includes(CopyField.OPTICS)) {
            result = result.copy(
                lensDistortion = source.lensDistortion,
                chromaticAberration = source.chromaticAberration,
            )
        }
        if (mask.includes(CopyField.CROP)) {
            result = result.copy(crop = source.crop.copy())
        }
        if (mask.includes(CopyField.MASKS)) {
            result = result.copy(
                masks = source.masks.take(EditParams.MAX_MASKS).map { it.deepCopy() },
            )
        }
        return result
    }
}

enum class ExportFormat(val label: String, val extension: String, val mimeType: String) {
    JPEG("JPEG", "jpg", "image/jpeg"),
    PNG("PNG", "png", "image/png"),
    WEBP("WebP", "webp", "image/webp"),
}

enum class ResizePreset(val label: String, val maxEdgePx: Int?) {
    FULL("Full Res", null),
    PX_4096("4K (4096)", 4096),
    PX_2560("QHD (2560)", 2560),
    PX_2048("Web (2048)", 2048),
    PX_1600("Share (1600)", 1600),
}

enum class RawDecodeMode(val label: String) {
    FULL_SENSOR("Full Sensor Linear Float"),
}

data class ExportConfig(
    val format: ExportFormat = ExportFormat.JPEG,
    val quality: Int = 92,
    val resizePreset: ResizePreset = ResizePreset.FULL,
    val threadCount: Int = Runtime.getRuntime().availableProcessors().coerceIn(2, 8),
    val rawDecodeMode: RawDecodeMode = RawDecodeMode.FULL_SENSOR,
)

enum class CullFlag(val label: String) {
    UNFLAGGED("Unflagged"),
    PICK("Pick"),
    REJECT("Reject"),
}

enum class BatchFilterMode(val label: String) {
    ALL("All"),
    PICKS("Picks"),
    REJECTED("Rejected"),
    RAW_ONLY("RAW"),
    EDITED("Edited"),
    SELECTED("Selected"),
}

enum class BatchSortMode(val label: String) {
    RECENT("Order"),
    NAME("Name"),
    RATING("Rating"),
    ISO("ISO"),
}

data class PhotoItem(
    val id: String,
    val displayName: String,
    val sourceUri: String? = null,
    val drawableResId: Int? = null,
    val isRaw: Boolean = false,
    val rawFormat: String = "JPEG",
    val cameraModel: String = "Sony ILCE-6400",
    val iso: Int = 400,
    val shutterSpeed: String = "1/250s",
    val aperture: String = "f/2.0",
    val focalLength: String = "35mm",
    val widthPx: Int = 0,
    val heightPx: Int = 0,
    val smartPreviewWidth: Int = 0,
    val smartPreviewHeight: Int = 0,
    val smartPreviewPath: String? = null,
    val isSmartPreviewActive: Boolean = false,
    val statusBadge: String = "READY",
    val autoDiagnosis: String? = null,
    val autoWbDiagnosis: String? = null,
    val cullFlag: CullFlag = CullFlag.UNFLAGGED,
    val starRating: Int = 0,
    val editParams: EditParams = EditParams(),
    val undoStack: List<EditParams> = emptyList(),
    val redoStack: List<EditParams> = emptyList(),
)

object BatchQueueHelper {
    fun isEdited(photo: PhotoItem): Boolean {
        val p = photo.editParams
        return p.filmSim != FilmSimProfile.NATURAL ||
            p.customLutName != null ||
            kotlin.math.abs(p.exposure) > 0.01f ||
            kotlin.math.abs(p.contrast) > 0.5f ||
            kotlin.math.abs(p.highlights) > 0.5f ||
            kotlin.math.abs(p.shadows) > 0.5f ||
            kotlin.math.abs(p.whites) > 0.5f ||
            kotlin.math.abs(p.blacks) > 0.5f ||
            kotlin.math.abs(p.warmth) > 0.5f ||
            kotlin.math.abs(p.tint) > 0.5f ||
            kotlin.math.abs(p.vibrance) > 0.5f ||
            kotlin.math.abs(p.saturation) > 0.5f ||
            p.blackAndWhite ||
            p.pureDenoise > 0.5f ||
            p.pureDetail > 0.5f ||
            p.masks.isNotEmpty() ||
            photo.undoStack.isNotEmpty()
    }

    fun filterAndSort(
        photos: List<PhotoItem>,
        selectedIds: Set<String>,
        filter: BatchFilterMode,
        sort: BatchSortMode,
    ): List<PhotoItem> {
        val filtered = when (filter) {
            BatchFilterMode.ALL -> photos
            BatchFilterMode.PICKS -> photos.filter { it.cullFlag == CullFlag.PICK }
            BatchFilterMode.REJECTED -> photos.filter { it.cullFlag == CullFlag.REJECT }
            BatchFilterMode.RAW_ONLY -> photos.filter { it.isRaw }
            BatchFilterMode.EDITED -> photos.filter { isEdited(it) }
            BatchFilterMode.SELECTED -> photos.filter { it.id in selectedIds }
        }
        return when (sort) {
            BatchSortMode.RECENT -> filtered
            BatchSortMode.NAME -> filtered.sortedBy { it.displayName.lowercase() }
            BatchSortMode.RATING -> filtered.sortedWith(
                compareByDescending<PhotoItem> { it.starRating }
                    .thenByDescending { it.cullFlag == CullFlag.PICK }
                    .thenBy { it.displayName.lowercase() },
            )
            BatchSortMode.ISO -> filtered.sortedWith(
                compareByDescending<PhotoItem> { it.iso }
                    .thenBy { it.displayName.lowercase() },
            )
        }
    }

    fun countByFilter(
        photos: List<PhotoItem>,
        selectedIds: Set<String>,
        filter: BatchFilterMode,
    ): Int = when (filter) {
        BatchFilterMode.ALL -> photos.size
        BatchFilterMode.PICKS -> photos.count { it.cullFlag == CullFlag.PICK }
        BatchFilterMode.REJECTED -> photos.count { it.cullFlag == CullFlag.REJECT }
        BatchFilterMode.RAW_ONLY -> photos.count { it.isRaw }
        BatchFilterMode.EDITED -> photos.count { isEdited(it) }
        BatchFilterMode.SELECTED -> photos.count { it.id in selectedIds }
    }
}
