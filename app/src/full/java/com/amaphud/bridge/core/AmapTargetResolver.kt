package com.amaphud.bridge.core

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager

/**
 * 高德地图来源解析：支持用户指定包名，也支持自动扫描设备上已安装的高德包。
 * 车机同时存在多个高德时，可避免盲目绑定错包。
 */
data class AmapTarget(
    val packageName: String,
    val serviceClass: String? = null,
    val hasProtocolService: Boolean = false,
) {
    /** 协议服务完整类名；未探测到时按高德车机版默认约定推导。 */
    fun serviceClassName(): String = serviceClass ?: "$packageName$PROTOCOL_SERVICE_SUFFIX"

    companion object {
        const val PROTOCOL_ACTION = "com.autonavi.amapauto.aidl.json_protocol_service"
        const val PROTOCOL_SERVICE_SUFFIX = ".protocol.service.JsonProtocolService"
    }
}

object AmapTargetResolver {

    const val DEFAULT_PACKAGE = "com.autonavi.amapauto"
    private val KNOWN_PACKAGES = listOf(
        "com.autonavi.amapauto",
        "com.autonavi.minimap",
        "com.autonavi.amapautolite",
    )
    private val PACKAGE_REGEX = Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+$")

    /** 校验用户输入的包名；返回 null 表示留空（自动识别）或格式非法。 */
    fun normalizePackage(raw: String?): String? {
        val trimmed = raw?.trim().orEmpty()
        return if (trimmed.isEmpty() || !trimmed.matches(PACKAGE_REGEX)) null else trimmed
    }

    /** 扫描设备上已安装的高德相关包，并检测是否提供 JsonProtocolService。 */
    fun discover(context: Context): List<AmapTarget> {
        val pm = context.packageManager
        val installed = runCatching {
            pm.getInstalledPackages(PackageManager.GET_SERVICES)
        }.getOrDefault(emptyList())
        val candidates = LinkedHashSet<String>()
        for (info in installed) {
            val pkg = info.packageName.orEmpty()
            if (pkg.startsWith("com.autonavi")) candidates.add(pkg)
            val services = info.services?.map { it.name }.orEmpty()
            if (services.any { it.contains("JsonProtocolService", ignoreCase = true) }) candidates.add(pkg)
        }
        // 兼容 ACTION 查询（Android 11+ 需要在 Manifest queries 中声明对应 action）
        runCatching {
            pm.queryIntentServices(Intent(AmapTarget.PROTOCOL_ACTION), 0)
        }.getOrElse { emptyList() }.forEach { resolve ->
            resolve.serviceInfo?.packageName?.let { candidates.add(it) }
        }
        for (pkg in KNOWN_PACKAGES) {
            if (isInstalled(context, pkg)) candidates.add(pkg)
        }
        return candidates.map { pkg ->
            val serviceClass = runCatching {
                pm.queryIntentServices(Intent(AmapTarget.PROTOCOL_ACTION).setPackage(pkg), 0)
                    .firstOrNull()?.serviceInfo?.name
            }.getOrNull()
            val hasService = serviceClass != null || runCatching {
                pm.getServiceInfo(
                    android.content.ComponentName(pkg, "$pkg${AmapTarget.PROTOCOL_SERVICE_SUFFIX}"),
                    0,
                )
            }.isSuccess
            AmapTarget(
                packageName = pkg,
                serviceClass = serviceClass,
                hasProtocolService = hasService,
            )
        }.sortedWith(
            compareByDescending<AmapTarget> { it.hasProtocolService }
                .thenBy { KNOWN_PACKAGES.indexOf(it.packageName).let { i -> if (i < 0) 999 else i } }
                .thenBy { it.packageName }
        )
    }

    /** 根据偏好包名挑选目标；返回 null 表示用户指定的包未安装。 */
    fun pickPreferred(discovered: List<AmapTarget>, preferred: String?): AmapTarget? {
        val wanted = normalizePackage(preferred)
        if (wanted != null) {
            return discovered.firstOrNull { it.packageName == wanted }
                ?: AmapTarget(wanted, null, false)
        }
        return discovered.firstOrNull { it.hasProtocolService }
            ?: discovered.firstOrNull()
            ?: AmapTarget(DEFAULT_PACKAGE, null, false)
    }

    fun isInstalled(context: Context, packageName: String): Boolean = runCatching {
        @Suppress("DEPRECATION")
        context.packageManager.getPackageInfo(packageName, 0) != null
    }.getOrDefault(false)
}
