package com.amaphud.bridge.core

/** 主题保存/应用后的跨组件通知钩子，解耦共享代码与具体服务（full=HudBridgeService，disp5=本地重绘）。 */
object ThemeChangeNotifier {

    /** 由各 flavor 的宿主组件注册；未注册（纯接收端无远端帧）时静默。 */
    @Volatile var onThemeChanged: (() -> Unit)? = null

    fun notify() = onThemeChanged?.invoke()
}
