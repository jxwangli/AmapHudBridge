package com.amaphud.bridge.core

/** 高德转向图标 ID → HUD 箭头语义（沿用 wuling_cluster 实车校准白名单）。 */
enum class HudTurnGlyph {
    STRAIGHT, LEFT, RIGHT, SLIGHT_LEFT, SLIGHT_RIGHT, SHARP_LEFT, SHARP_RIGHT,
    U_TURN_LEFT, U_TURN_RIGHT, ROUNDABOUT, KEEP_LEFT, KEEP_RIGHT, DESTINATION, UNKNOWN;

    companion object {
        fun fromIcon(iconId: Int, roundAboutNum: Int = 0): HudTurnGlyph = when (iconId) {
            2 -> LEFT
            3 -> RIGHT
            4 -> SLIGHT_LEFT
            5 -> SLIGHT_RIGHT
            6 -> SHARP_LEFT
            7 -> SHARP_RIGHT
            8 -> U_TURN_LEFT
            9, 20 -> STRAIGHT
            11, 12, 17, 18 -> ROUNDABOUT
            15 -> DESTINATION
            19 -> U_TURN_RIGHT
            65 -> KEEP_LEFT
            66 -> KEEP_RIGHT
            else -> if (roundAboutNum > 0) ROUNDABOUT else UNKNOWN
        }
    }
}
