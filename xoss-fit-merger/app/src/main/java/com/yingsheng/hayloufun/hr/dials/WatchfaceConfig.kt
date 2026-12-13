package com.yingsheng.hayloufun.hr.dials

import android.content.Context
import android.graphics.Color
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Complete JSON-serializable multi-layer watchface configuration for VeloPulse Mobile Studio.
 * Covers every Watch 4S (466x466) and Haylou RS5 (410x502) layer, compatible with `.face.zip` bundles.
 */
data class WatchfaceConfig(
    var id: String = "custom_${System.currentTimeMillis()}",
    var name: String = "Custom Studio Dial",
    var bgMode: String = "gradient", // solid | gradient | photo | omnitrix
    var bgColor: Int = Color.parseColor("#0A0D14"),
    var bgColor2: Int = Color.parseColor("#182238"),
    var bgPhotoPath: String = "",
    var bgBrightnessPct: Int = 95,
    var bgVignettePct: Int = 18,
    var omniStyle: String = "alien_force", // alien_force | os | omniverse | 5yl
    var omniColor: Int = Color.parseColor("#39FF14"),

    var bezelEnabled: Boolean = true,
    var bezelStyle: String = "baton_classic", // minimal_dots | baton_classic | diver_indices | roman_numerals | arabic_numbers | tachymeter | neon_ticks | radar_hud
    var bezelColor: Int = Color.parseColor("#E2E8F0"),
    var bezelAccentColor: Int = Color.parseColor("#38BDF8"),
    var bezelInset: Int = 8,
    var bezelMinuteTicks: Boolean = true,

    var clockEnabled: Boolean = true,
    var clockLayout: String = "horizontal", // horizontal | stacked
    var clockX: Int = 233,
    var clockY: Int = 178,
    var clockFontSize: Int = 78,
    var clockColor: Int = Color.WHITE,
    var clockColor2: Int = Color.WHITE,
    var clockStrokeWidth: Int = 0,
    var clockStrokeColor: Int = Color.BLACK,
    var clockGlowRadius: Int = 0,
    var clockFontPath: String = "", // "" = system bold, or path to imported .ttf/.otf
    var clockShowColon: Boolean = true,
    var clockShowSeconds: Boolean = false,
    var clockShowAmPm: Boolean = false,

    var handsEnabled: Boolean = false,
    var handsStyle: String = "dauphine", // custom | minimal_baton | dauphine | diver_mercedes | skeleton | omnitrix | chrono_sport | swiss_leaf | neon_blade
    var handHourColor: Int = Color.WHITE,
    var handMinColor: Int = Color.WHITE,
    var handSecColor: Int = Color.parseColor("#FF5A1F"),
    var handShowSecond: Boolean = true,
    var handCapColor: Int = Color.parseColor("#E2E8F0"),
    var customHandHourPath: String = "",
    var customHandMinPath: String = "",
    var customHandSecPath: String = "",
    var customHandCapPath: String = "",
    var customHandHourY: Int = 105,
    var customHandMinY: Int = 55,
    var customHandSecY: Int = 45,

    var dateEnabled: Boolean = true,
    var dateX: Int = 233,
    var dateY: Int = 106,
    var dateFontSize: Int = 24,
    var dateColor: Int = Color.parseColor("#CBD5E1"),
    var dateShowMonthName: Boolean = true,
    var dateShowDayOnly: Boolean = false,
    var dateShowYear: Boolean = false,
    var weekdayEnabled: Boolean = true,
    var weekdayX: Int = 233,
    var weekdayY: Int = 76,

    var weatherEnabled: Boolean = false,
    var weatherX: Int = 128,
    var weatherY: Int = 280,
    var weatherTempX: Int = 128,
    var weatherTempY: Int = 330,
    var weatherFontSize: Int = 24,
    var weatherColor: Int = Color.WHITE,

    var btEnabled: Boolean = false,
    var btX: Int = 233,
    var btY: Int = 46,
    var btColor: Int = Color.parseColor("#38BDF8"),

    var gaugeEnabled: Boolean = true,
    var gaugeMetric: String = "steps", // steps | battery | calories | distance | active
    var gaugeStyle: String = "arc", // arc | ring | bar | native_bar
    var gaugeX: Int = 233,
    var gaugeY: Int = 233,
    var gaugeSize: Int = 432,
    var gaugeThickness: Int = 12,
    var gaugeColor: Int = Color.parseColor("#34D399"),
    var gaugeTrackColor: Int = Color.parseColor("#2A3346"),

    var telemEnabled: Boolean = true,
    var telemFontSize: Int = 24,
    var telemColor: Int = Color.parseColor("#E2E8F0"),
    var telemShowIcons: Boolean = true,
    var telemSteps: Boolean = true,
    var telemStepsX: Int = 148,
    var telemStepsY: Int = 342,
    var telemHr: Boolean = true,
    var telemHrX: Int = 318,
    var telemHrY: Int = 342,
    var telemCalories: Boolean = false,
    var telemCalX: Int = 233,
    var telemCalY: Int = 388,
    var telemDistance: Boolean = false,
    var telemDistX: Int = 148,
    var telemDistY: Int = 388,
    var telemBattery: Boolean = true,
    var telemBattX: Int = 233,
    var telemBattY: Int = 408,

    var tapSwitchEnabled: Boolean = false,
    var tapSwitchMode: String = "day_night", // day_night | omnitrix_themes | custom_images
    var tapSwitchFramePaths: MutableList<String> = mutableListOf(),

    var animEnabled: Boolean = false,
    var animGifPath: String = "",
    var animFramePaths: MutableList<String> = mutableListOf(),
    var animX: Int = 233,
    var animY: Int = 233,
    var animSize: Int = 240,
    var animFrames: Int = 8,
    var animFps: Int = 5,
    var animCircular: Boolean = true,

    var textLabelEnabled: Boolean = false,
    var textLabel: String = "VELOPULSE",
    var textLabelX: Int = 233,
    var textLabelY: Int = 266,
    var textLabelSize: Int = 20,
    var textLabelColor: Int = Color.parseColor("#94A3B8"),

    var layerOrder: MutableList<String> = DEFAULT_LAYER_ORDER.toMutableList()
) {
    companion object {
        val DEFAULT_LAYER_ORDER = listOf(
            "background", "tap_switch", "bezel", "anim_sprites", "gauges",
            "weather", "bluetooth", "weekday", "date", "clock", "telemetry", "text_labels", "hands"
        )

        val BEZEL_STYLES = listOf(
            "minimal_dots" to "Minimal Dots",
            "baton_classic" to "Baton Classic",
            "diver_indices" to "Diver Indices",
            "roman_numerals" to "Roman Numerals",
            "arabic_numbers" to "Arabic Numbers",
            "tachymeter" to "Tachymeter",
            "neon_ticks" to "Neon Ticks",
            "radar_hud" to "Radar HUD"
        )

        val HAND_STYLES = listOf(
            "custom" to "Original Art",
            "dauphine" to "Dauphine",
            "minimal_baton" to "Minimal Baton",
            "diver_mercedes" to "Diver Mercedes",
            "skeleton" to "Skeleton",
            "chrono_sport" to "Chrono Sport",
            "swiss_leaf" to "Swiss Leaf",
            "neon_blade" to "Neon Blade",
            "omnitrix" to "Omnitrix"
        )

        fun starterTemplates(): List<WatchfaceConfig> = listOf(
            WatchfaceConfig(
                id = "tpl_luma_minimal",
                name = "Luma Obsidian",
                bgMode = "gradient",
                bgColor = Color.parseColor("#080B12"),
                bgColor2 = Color.parseColor("#141E30"),
                bezelEnabled = true,
                bezelStyle = "baton_classic",
                bezelColor = Color.parseColor("#CBD5E1"),
                bezelAccentColor = Color.parseColor("#54C7FC"),
                clockEnabled = true,
                clockFontSize = 84,
                clockY = 186,
                clockColor = Color.WHITE,
                clockColor2 = Color.parseColor("#E2E8F0"),
                dateEnabled = true,
                weekdayEnabled = true,
                gaugeEnabled = true,
                gaugeMetric = "steps",
                gaugeStyle = "arc",
                gaugeColor = Color.parseColor("#34D399"),
                telemEnabled = true,
                telemSteps = true,
                telemHr = true,
                telemBattery = true
            ),
            WatchfaceConfig(
                id = "tpl_swiss_diver",
                name = "Swiss Diver Analog",
                bgMode = "gradient",
                bgColor = Color.parseColor("#040C18"),
                bgColor2 = Color.parseColor("#0D2542"),
                bezelEnabled = true,
                bezelStyle = "diver_indices",
                bezelColor = Color.parseColor("#F1F5F9"),
                bezelAccentColor = Color.parseColor("#FF5A1F"),
                clockEnabled = false,
                handsEnabled = true,
                handsStyle = "diver_mercedes",
                handHourColor = Color.WHITE,
                handMinColor = Color.WHITE,
                handSecColor = Color.parseColor("#FF5A1F"),
                dateEnabled = true,
                dateY = 310,
                weekdayEnabled = false,
                gaugeEnabled = true,
                gaugeMetric = "battery",
                gaugeStyle = "ring",
                gaugeSize = 446,
                gaugeThickness = 8,
                gaugeColor = Color.parseColor("#54C7FC"),
                telemEnabled = false,
                textLabelEnabled = true,
                textLabel = "CHRONOMETER",
                textLabelY = 148,
                textLabelSize = 16
            ),
            WatchfaceConfig(
                id = "tpl_velo_cycling",
                name = "Velo Cycling HUD",
                bgMode = "solid",
                bgColor = Color.BLACK,
                bezelEnabled = true,
                bezelStyle = "tachymeter",
                bezelColor = Color.parseColor("#64748B"),
                bezelAccentColor = Color.parseColor("#FF7336"),
                clockEnabled = true,
                clockLayout = "stacked",
                clockY = 190,
                clockFontSize = 90,
                clockColor = Color.parseColor("#FFFFFF"),
                clockColor2 = Color.parseColor("#FF7336"),
                weatherEnabled = true,
                weatherX = 104,
                weatherY = 200,
                weatherTempX = 104,
                weatherTempY = 246,
                btEnabled = true,
                gaugeEnabled = true,
                gaugeMetric = "steps",
                gaugeStyle = "arc",
                gaugeColor = Color.parseColor("#FF5A1F"),
                telemEnabled = true,
                telemSteps = true,
                telemHr = true,
                telemCalories = true,
                telemBattery = true
            ),
            WatchfaceConfig(
                id = "tpl_omnitrix_core",
                name = "Omnitrix Core",
                bgMode = "omnitrix",
                omniStyle = "alien_force",
                omniColor = Color.parseColor("#39FF14"),
                bezelEnabled = false,
                clockEnabled = false,
                handsEnabled = true,
                handsStyle = "omnitrix",
                handHourColor = Color.parseColor("#39FF14"),
                handMinColor = Color.WHITE,
                handSecColor = Color.parseColor("#9EFF7A"),
                dateEnabled = false,
                weekdayEnabled = false,
                gaugeEnabled = false,
                telemEnabled = false,
                tapSwitchEnabled = true,
                tapSwitchMode = "omnitrix_themes"
            ),
            WatchfaceConfig(
                id = "tpl_tap_themes",
                name = "Tap-to-Switch Neon",
                bgMode = "solid",
                bgColor = Color.parseColor("#060B18"),
                tapSwitchEnabled = true,
                tapSwitchMode = "day_night",
                bezelEnabled = true,
                bezelStyle = "neon_ticks",
                bezelColor = Color.parseColor("#54C7FC"),
                bezelAccentColor = Color.parseColor("#FF4571"),
                clockEnabled = true,
                clockFontSize = 86,
                clockColor = Color.WHITE,
                clockGlowRadius = 6,
                clockShowSeconds = true,
                dateEnabled = true,
                weekdayEnabled = true,
                gaugeEnabled = true,
                gaugeMetric = "battery",
                gaugeStyle = "native_bar",
                gaugeX = 233,
                gaugeY = 398,
                telemEnabled = true,
                telemSteps = true,
                telemHr = true,
                telemBattery = false
            )
        )

        fun fromJson(json: String): WatchfaceConfig {
            val o = JSONObject(json)
            val cfg = WatchfaceConfig()
            cfg.id = o.optString("id", cfg.id)
            cfg.name = o.optString("name", cfg.name)
            cfg.bgMode = o.optString("bgMode", cfg.bgMode)
            cfg.bgColor = o.optInt("bgColor", cfg.bgColor)
            cfg.bgColor2 = o.optInt("bgColor2", cfg.bgColor2)
            cfg.bgPhotoPath = o.optString("bgPhotoPath", "")
            cfg.bgBrightnessPct = o.optInt("bgBrightnessPct", cfg.bgBrightnessPct)
            cfg.bgVignettePct = o.optInt("bgVignettePct", cfg.bgVignettePct)
            cfg.omniStyle = o.optString("omniStyle", cfg.omniStyle)
            cfg.omniColor = o.optInt("omniColor", cfg.omniColor)

            cfg.bezelEnabled = o.optBoolean("bezelEnabled", cfg.bezelEnabled)
            cfg.bezelStyle = o.optString("bezelStyle", cfg.bezelStyle)
            cfg.bezelColor = o.optInt("bezelColor", cfg.bezelColor)
            cfg.bezelAccentColor = o.optInt("bezelAccentColor", cfg.bezelAccentColor)
            cfg.bezelInset = o.optInt("bezelInset", cfg.bezelInset)
            cfg.bezelMinuteTicks = o.optBoolean("bezelMinuteTicks", cfg.bezelMinuteTicks)

            cfg.clockEnabled = o.optBoolean("clockEnabled", cfg.clockEnabled)
            cfg.clockLayout = o.optString("clockLayout", cfg.clockLayout)
            cfg.clockX = o.optInt("clockX", cfg.clockX)
            cfg.clockY = o.optInt("clockY", cfg.clockY)
            cfg.clockFontSize = o.optInt("clockFontSize", cfg.clockFontSize)
            cfg.clockColor = o.optInt("clockColor", cfg.clockColor)
            cfg.clockColor2 = o.optInt("clockColor2", cfg.clockColor2)
            cfg.clockStrokeWidth = o.optInt("clockStrokeWidth", cfg.clockStrokeWidth)
            cfg.clockStrokeColor = o.optInt("clockStrokeColor", cfg.clockStrokeColor)
            cfg.clockGlowRadius = o.optInt("clockGlowRadius", cfg.clockGlowRadius)
            cfg.clockFontPath = o.optString("clockFontPath", "")
            cfg.clockShowColon = o.optBoolean("clockShowColon", cfg.clockShowColon)
            cfg.clockShowSeconds = o.optBoolean("clockShowSeconds", cfg.clockShowSeconds)
            cfg.clockShowAmPm = o.optBoolean("clockShowAmPm", cfg.clockShowAmPm)

            cfg.handsEnabled = o.optBoolean("handsEnabled", cfg.handsEnabled)
            cfg.handsStyle = o.optString("handsStyle", cfg.handsStyle)
            cfg.handHourColor = o.optInt("handHourColor", cfg.handHourColor)
            cfg.handMinColor = o.optInt("handMinColor", cfg.handMinColor)
            cfg.handSecColor = o.optInt("handSecColor", cfg.handSecColor)
            cfg.handShowSecond = o.optBoolean("handShowSecond", cfg.handShowSecond)
            cfg.handCapColor = o.optInt("handCapColor", cfg.handCapColor)
            cfg.customHandHourPath = o.optString("customHandHourPath", "")
            cfg.customHandMinPath = o.optString("customHandMinPath", "")
            cfg.customHandSecPath = o.optString("customHandSecPath", "")
            cfg.customHandCapPath = o.optString("customHandCapPath", "")
            cfg.customHandHourY = o.optInt("customHandHourY", cfg.customHandHourY)
            cfg.customHandMinY = o.optInt("customHandMinY", cfg.customHandMinY)
            cfg.customHandSecY = o.optInt("customHandSecY", cfg.customHandSecY)

            cfg.dateEnabled = o.optBoolean("dateEnabled", cfg.dateEnabled)
            cfg.dateX = o.optInt("dateX", cfg.dateX)
            cfg.dateY = o.optInt("dateY", cfg.dateY)
            cfg.dateFontSize = o.optInt("dateFontSize", cfg.dateFontSize)
            cfg.dateColor = o.optInt("dateColor", cfg.dateColor)
            cfg.dateShowMonthName = o.optBoolean("dateShowMonthName", cfg.dateShowMonthName)
            cfg.dateShowDayOnly = o.optBoolean("dateShowDayOnly", cfg.dateShowDayOnly)
            cfg.dateShowYear = o.optBoolean("dateShowYear", cfg.dateShowYear)
            cfg.weekdayEnabled = o.optBoolean("weekdayEnabled", cfg.weekdayEnabled)
            cfg.weekdayX = o.optInt("weekdayX", cfg.weekdayX)
            cfg.weekdayY = o.optInt("weekdayY", cfg.weekdayY)

            cfg.weatherEnabled = o.optBoolean("weatherEnabled", cfg.weatherEnabled)
            cfg.weatherX = o.optInt("weatherX", cfg.weatherX)
            cfg.weatherY = o.optInt("weatherY", cfg.weatherY)
            cfg.weatherTempX = o.optInt("weatherTempX", cfg.weatherTempX)
            cfg.weatherTempY = o.optInt("weatherTempY", cfg.weatherTempY)
            cfg.weatherFontSize = o.optInt("weatherFontSize", cfg.weatherFontSize)
            cfg.weatherColor = o.optInt("weatherColor", cfg.weatherColor)

            cfg.btEnabled = o.optBoolean("btEnabled", cfg.btEnabled)
            cfg.btX = o.optInt("btX", cfg.btX)
            cfg.btY = o.optInt("btY", cfg.btY)
            cfg.btColor = o.optInt("btColor", cfg.btColor)

            cfg.gaugeEnabled = o.optBoolean("gaugeEnabled", cfg.gaugeEnabled)
            cfg.gaugeMetric = o.optString("gaugeMetric", cfg.gaugeMetric)
            cfg.gaugeStyle = o.optString("gaugeStyle", cfg.gaugeStyle)
            cfg.gaugeX = o.optInt("gaugeX", cfg.gaugeX)
            cfg.gaugeY = o.optInt("gaugeY", cfg.gaugeY)
            cfg.gaugeSize = o.optInt("gaugeSize", cfg.gaugeSize)
            cfg.gaugeThickness = o.optInt("gaugeThickness", cfg.gaugeThickness)
            cfg.gaugeColor = o.optInt("gaugeColor", cfg.gaugeColor)
            cfg.gaugeTrackColor = o.optInt("gaugeTrackColor", cfg.gaugeTrackColor)

            cfg.telemEnabled = o.optBoolean("telemEnabled", cfg.telemEnabled)
            cfg.telemFontSize = o.optInt("telemFontSize", cfg.telemFontSize)
            cfg.telemColor = o.optInt("telemColor", cfg.telemColor)
            cfg.telemShowIcons = o.optBoolean("telemShowIcons", cfg.telemShowIcons)
            cfg.telemSteps = o.optBoolean("telemSteps", cfg.telemSteps)
            cfg.telemStepsX = o.optInt("telemStepsX", cfg.telemStepsX)
            cfg.telemStepsY = o.optInt("telemStepsY", cfg.telemStepsY)
            cfg.telemHr = o.optBoolean("telemHr", cfg.telemHr)
            cfg.telemHrX = o.optInt("telemHrX", cfg.telemHrX)
            cfg.telemHrY = o.optInt("telemHrY", cfg.telemHrY)
            cfg.telemCalories = o.optBoolean("telemCalories", cfg.telemCalories)
            cfg.telemCalX = o.optInt("telemCalX", cfg.telemCalX)
            cfg.telemCalY = o.optInt("telemCalY", cfg.telemCalY)
            cfg.telemDistance = o.optBoolean("telemDistance", cfg.telemDistance)
            cfg.telemDistX = o.optInt("telemDistX", cfg.telemDistX)
            cfg.telemDistY = o.optInt("telemDistY", cfg.telemDistY)
            cfg.telemBattery = o.optBoolean("telemBattery", cfg.telemBattery)
            cfg.telemBattX = o.optInt("telemBattX", cfg.telemBattX)
            cfg.telemBattY = o.optInt("telemBattY", cfg.telemBattY)

            cfg.tapSwitchEnabled = o.optBoolean("tapSwitchEnabled", cfg.tapSwitchEnabled)
            cfg.tapSwitchMode = o.optString("tapSwitchMode", cfg.tapSwitchMode)
            val tsArr = o.optJSONArray("tapSwitchFramePaths")
            if (tsArr != null) {
                cfg.tapSwitchFramePaths = MutableList(tsArr.length()) { i -> tsArr.getString(i) }
            }

            cfg.animEnabled = o.optBoolean("animEnabled", cfg.animEnabled)
            cfg.animGifPath = o.optString("animGifPath", "")
            val anArr = o.optJSONArray("animFramePaths")
            if (anArr != null) {
                cfg.animFramePaths = MutableList(anArr.length()) { i -> anArr.getString(i) }
            }
            cfg.animX = o.optInt("animX", cfg.animX)
            cfg.animY = o.optInt("animY", cfg.animY)
            cfg.animSize = o.optInt("animSize", cfg.animSize)
            cfg.animFrames = o.optInt("animFrames", cfg.animFrames)
            cfg.animFps = o.optInt("animFps", cfg.animFps)
            cfg.animCircular = o.optBoolean("animCircular", cfg.animCircular)

            cfg.textLabelEnabled = o.optBoolean("textLabelEnabled", cfg.textLabelEnabled)
            cfg.textLabel = o.optString("textLabel", cfg.textLabel)
            cfg.textLabelX = o.optInt("textLabelX", cfg.textLabelX)
            cfg.textLabelY = o.optInt("textLabelY", cfg.textLabelY)
            cfg.textLabelSize = o.optInt("textLabelSize", cfg.textLabelSize)
            cfg.textLabelColor = o.optInt("textLabelColor", cfg.textLabelColor)

            val arr = o.optJSONArray("layerOrder")
            if (arr != null && arr.length() > 0) {
                cfg.layerOrder = MutableList(arr.length()) { i -> arr.getString(i) }
            }
            return cfg
        }
    }

    fun toJson(): String {
        val o = JSONObject()
        o.put("id", id)
        o.put("name", name)
        o.put("bgMode", bgMode)
        o.put("bgColor", bgColor)
        o.put("bgColor2", bgColor2)
        o.put("bgPhotoPath", bgPhotoPath)
        o.put("bgBrightnessPct", bgBrightnessPct)
        o.put("bgVignettePct", bgVignettePct)
        o.put("omniStyle", omniStyle)
        o.put("omniColor", omniColor)

        o.put("bezelEnabled", bezelEnabled)
        o.put("bezelStyle", bezelStyle)
        o.put("bezelColor", bezelColor)
        o.put("bezelAccentColor", bezelAccentColor)
        o.put("bezelInset", bezelInset)
        o.put("bezelMinuteTicks", bezelMinuteTicks)

        o.put("clockEnabled", clockEnabled)
        o.put("clockLayout", clockLayout)
        o.put("clockX", clockX)
        o.put("clockY", clockY)
        o.put("clockFontSize", clockFontSize)
        o.put("clockColor", clockColor)
        o.put("clockColor2", clockColor2)
        o.put("clockStrokeWidth", clockStrokeWidth)
        o.put("clockStrokeColor", clockStrokeColor)
        o.put("clockGlowRadius", clockGlowRadius)
        o.put("clockFontPath", clockFontPath)
        o.put("clockShowColon", clockShowColon)
        o.put("clockShowSeconds", clockShowSeconds)
        o.put("clockShowAmPm", clockShowAmPm)

        o.put("handsEnabled", handsEnabled)
        o.put("handsStyle", handsStyle)
        o.put("handHourColor", handHourColor)
        o.put("handMinColor", handMinColor)
        o.put("handSecColor", handSecColor)
        o.put("handShowSecond", handShowSecond)
        o.put("handCapColor", handCapColor)
        o.put("customHandHourPath", customHandHourPath)
        o.put("customHandMinPath", customHandMinPath)
        o.put("customHandSecPath", customHandSecPath)
        o.put("customHandCapPath", customHandCapPath)
        o.put("customHandHourY", customHandHourY)
        o.put("customHandMinY", customHandMinY)
        o.put("customHandSecY", customHandSecY)

        o.put("dateEnabled", dateEnabled)
        o.put("dateX", dateX)
        o.put("dateY", dateY)
        o.put("dateFontSize", dateFontSize)
        o.put("dateColor", dateColor)
        o.put("dateShowMonthName", dateShowMonthName)
        o.put("dateShowDayOnly", dateShowDayOnly)
        o.put("dateShowYear", dateShowYear)
        o.put("weekdayEnabled", weekdayEnabled)
        o.put("weekdayX", weekdayX)
        o.put("weekdayY", weekdayY)

        o.put("weatherEnabled", weatherEnabled)
        o.put("weatherX", weatherX)
        o.put("weatherY", weatherY)
        o.put("weatherTempX", weatherTempX)
        o.put("weatherTempY", weatherTempY)
        o.put("weatherFontSize", weatherFontSize)
        o.put("weatherColor", weatherColor)

        o.put("btEnabled", btEnabled)
        o.put("btX", btX)
        o.put("btY", btY)
        o.put("btColor", btColor)

        o.put("gaugeEnabled", gaugeEnabled)
        o.put("gaugeMetric", gaugeMetric)
        o.put("gaugeStyle", gaugeStyle)
        o.put("gaugeX", gaugeX)
        o.put("gaugeY", gaugeY)
        o.put("gaugeSize", gaugeSize)
        o.put("gaugeThickness", gaugeThickness)
        o.put("gaugeColor", gaugeColor)
        o.put("gaugeTrackColor", gaugeTrackColor)

        o.put("telemEnabled", telemEnabled)
        o.put("telemFontSize", telemFontSize)
        o.put("telemColor", telemColor)
        o.put("telemShowIcons", telemShowIcons)
        o.put("telemSteps", telemSteps)
        o.put("telemStepsX", telemStepsX)
        o.put("telemStepsY", telemStepsY)
        o.put("telemHr", telemHr)
        o.put("telemHrX", telemHrX)
        o.put("telemHrY", telemHrY)
        o.put("telemCalories", telemCalories)
        o.put("telemCalX", telemCalX)
        o.put("telemCalY", telemCalY)
        o.put("telemDistance", telemDistance)
        o.put("telemDistX", telemDistX)
        o.put("telemDistY", telemDistY)
        o.put("telemBattery", telemBattery)
        o.put("telemBattX", telemBattX)
        o.put("telemBattY", telemBattY)

        o.put("tapSwitchEnabled", tapSwitchEnabled)
        o.put("tapSwitchMode", tapSwitchMode)
        val tsArr = JSONArray()
        for (p in tapSwitchFramePaths) tsArr.put(p)
        o.put("tapSwitchFramePaths", tsArr)

        o.put("animEnabled", animEnabled)
        o.put("animGifPath", animGifPath)
        val anArr = JSONArray()
        for (p in animFramePaths) anArr.put(p)
        o.put("animFramePaths", anArr)
        o.put("animX", animX)
        o.put("animY", animY)
        o.put("animSize", animSize)
        o.put("animFrames", animFrames)
        o.put("animFps", animFps)
        o.put("animCircular", animCircular)

        o.put("textLabelEnabled", textLabelEnabled)
        o.put("textLabel", textLabel)
        o.put("textLabelX", textLabelX)
        o.put("textLabelY", textLabelY)
        o.put("textLabelSize", textLabelSize)
        o.put("textLabelColor", textLabelColor)

        val arr = JSONArray()
        for (l in layerOrder) arr.put(l)
        o.put("layerOrder", arr)
        return o.toString(2)
    }

    fun deepCopy(newId: String = id, newName: String = name): WatchfaceConfig {
        val c = fromJson(toJson())
        c.id = newId
        c.name = newName
        return c
    }
}

/**
 * Local storage for user-saved Studio presets, imported fonts/photos/GIFs, and `.face.zip` bundles.
 */
object WatchfacePresetStore {
    private const val PREFS = "velopulse_studio_presets"
    private const val KEY_LIST = "saved_presets_json"

    fun assetsDir(context: Context): File =
        File(context.filesDir, "studio_assets").apply { mkdirs() }

    fun loadSavedPresets(context: Context): List<WatchfaceConfig> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_LIST, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            val out = ArrayList<WatchfaceConfig>(arr.length())
            for (i in 0 until arr.length()) {
                out.add(WatchfaceConfig.fromJson(arr.getString(i)))
            }
            out
        } catch (_: Throwable) {
            emptyList()
        }
    }

    fun savePreset(context: Context, cfg: WatchfaceConfig) {
        val list = loadSavedPresets(context).filterNot { it.id == cfg.id }.toMutableList()
        list.add(0, cfg.deepCopy())
        val arr = JSONArray()
        for (item in list.take(40)) arr.put(item.toJson())
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_LIST, arr.toString()).apply()
    }

    fun deletePreset(context: Context, id: String) {
        val list = loadSavedPresets(context).filterNot { it.id == id }
        val arr = JSONArray()
        for (item in list) arr.put(item.toJson())
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_LIST, arr.toString()).apply()
    }

    /** Export a self-contained `.face.zip` containing `config.json` and any local photo/font/GIF assets. */
    fun exportFaceZip(cfg: WatchfaceConfig): ByteArray {
        val copy = cfg.deepCopy()
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zos ->
            fun packAsset(path: String, entryName: String): String {
                if (path.isBlank()) return ""
                val f = File(path)
                if (!f.isFile) return ""
                zos.putNextEntry(ZipEntry("assets/$entryName"))
                zos.write(f.readBytes())
                zos.closeEntry()
                return "assets/$entryName"
            }
            if (copy.bgPhotoPath.isNotBlank()) copy.bgPhotoPath = packAsset(copy.bgPhotoPath, "bg_photo.png")
            if (copy.clockFontPath.isNotBlank()) copy.clockFontPath = packAsset(copy.clockFontPath, "clock_font.ttf")
            if (copy.animGifPath.isNotBlank()) copy.animGifPath = packAsset(copy.animGifPath, "anim.gif")

            zos.putNextEntry(ZipEntry("config.json"))
            zos.write(copy.toJson().toByteArray(StandardCharsets.UTF_8))
            zos.closeEntry()
        }
        return out.toByteArray()
    }

    /** Import a `.face.zip` bundle into local Studio storage. */
    fun importFaceZip(context: Context, zipBytes: ByteArray): WatchfaceConfig? {
        val dir = File(assetsDir(context), "imp_${System.currentTimeMillis()}").apply { mkdirs() }
        var configJson: String? = null
        val extracted = HashMap<String, String>()
        ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                val name = entry.name.replace("\\", "/")
                if (name.contains("..")) continue
                val data = zis.readBytes()
                if (name == "config.json") {
                    configJson = String(data, StandardCharsets.UTF_8)
                } else if (name.startsWith("assets/")) {
                    val outF = File(dir, name.substringAfterLast('/'))
                    outF.writeBytes(data)
                    extracted[name] = outF.absolutePath
                }
            }
        }
        val raw = configJson ?: return null
        val cfg = WatchfaceConfig.fromJson(raw)
        cfg.id = "imp_${System.currentTimeMillis()}"
        extracted[cfg.bgPhotoPath]?.let { cfg.bgPhotoPath = it }
        extracted[cfg.clockFontPath]?.let { cfg.clockFontPath = it }
        extracted[cfg.animGifPath]?.let { cfg.animGifPath = it }
        savePreset(context, cfg)
        return cfg
    }
}
