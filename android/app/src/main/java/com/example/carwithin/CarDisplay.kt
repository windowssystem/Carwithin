package com.example.carwithin

internal data class CarDisplay(val id: Int, val name: String, val width: Int, val height: Int)

internal data class CarDisplayMatch(val id: Int?, val reason: String)

internal fun matchCarDisplay(
    displays: List<CarDisplay>, width: Int, height: Int, standaloneBaidu: Boolean,
): CarDisplayMatch {
    val secondary = displays.filter { it.id > 0 }
    val known = secondary.filter {
        it.name == "Mirage_car_display" || it.name == "com.miui.carlink" ||
            (standaloneBaidu && it.name == "Carlife_Presentation")
    }
    // Baidu's presentation can be rendered at panel density instead of encoded resolution.
    val matching = known.filter {
        it.width == width && it.height == height ||
            (it.name == "Carlife_Presentation" && width > 0 && height > 0 &&
                it.width > 0 && it.height > 0 &&
                kotlin.math.abs(it.width.toLong() * height - it.height.toLong() * width) * 100 <=
                    it.height.toLong() * width)
    }
    val reason = when {
        secondary.isEmpty() -> "系统未向本应用开放其他显示屏"
        known.isEmpty() -> "可见的其他显示屏不属于已识别的车联组件"
        matching.isEmpty() -> "车机显示屏尺寸不匹配，画面 ${width}×$height，屏幕 " +
            known.joinToString(limit = 3) { "${it.width}×${it.height}" }
        matching.size > 1 -> "存在多个匹配的车机显示屏，无法唯一定位"
        else -> ""
    }
    return CarDisplayMatch(matching.singleOrNull()?.id, reason)
}
