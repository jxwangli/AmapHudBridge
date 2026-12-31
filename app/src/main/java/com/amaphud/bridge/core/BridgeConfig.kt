package com.amaphud.bridge.core

/** 本地配置键与默认值，供设置界面与开机自启接收器共用，避免键名漂移。 */
object BridgeConfig {
    const val PREFS = "amap_hud_bridge_cfg"
    const val KEY_ROLE = "role"
    const val KEY_HOST = "host"
    const val KEY_PORT = "port"
    /** 导航来源包名（AIDL + 导航广播）；旧配置 KEY_AMAP_PACKAGE 仍作为兼容回退。 */
    const val KEY_AMAP_NAV_PACKAGE = "amap_nav_package"
    /** 巡航来源包名（巡航广播）；留空表示跟随导航来源。 */
    const val KEY_AMAP_CRUISE_PACKAGE = "amap_cruise_package"
    const val KEY_AMAP_PACKAGE = "amap_package"
    const val KEY_DEMO = "demo"
    const val KEY_AUTO_DISCOVER = "auto_discover"
    const val KEY_THEME_SPEC = "theme_spec"
    const val KEY_THEME_ID = "theme_id"

    const val ROLE_COLLECTOR = "collector"
    const val ROLE_DISPLAY = "display"
    const val ROLE_ALL = "all"
    const val DEFAULT_HOST = ""
    const val DEFAULT_PORT = 8899
    const val DEFAULT_AUTO_DISCOVER = true
}
