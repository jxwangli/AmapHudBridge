# AmapHudBridge

独立 Android 应用：读取车机高德地图实时导航数据，投屏到车萝卜 HUD（240×120），并支持手机浏览器免装 App 充当第二块 HUD。单 APK 三角色，全流程零点击自动运行。

## 1. 角色与运行方式

| 角色 | 职责 |
|---|---|
| 车机采集端 | 读取高德 AIDL / 标准广播，提供 TCP 8899、UDP 8898、HTTP 8890 |
| HUD 显示端 | 局域网自动发现采集端，接收导航帧并绘制 HUD |
| 一体模式 | 同时运行采集与显示，适合单设备直连 HUD |

所有角色共用同一个常驻前台服务 `HudBridgeService`。开启「自动运行」后（组件级开关，对齐 `wuling_cluster` 的 `PackageManager.setComponentEnabledSetting` 机制），车机通电或打开 App 均自动按已保存角色启动；仅修改角色、端口或高德来源后才需点「应用设置」重启生效。

## 2. 高德数据读取

- **主通道**：高德车机版 9.5 `com.autonavi.amapauto` 的 `JsonProtocolService` AIDL（`com.autonavi.amapauto.aidl.IJsonProtocolInterface` / `IJsonProtocolReceiveInterface`），事务码 `SEND_REQUEST / REGISTER / UNREGISTER`。
- **兜底通道**：标准广播 `AUTONAVI_STANDARD_BROADCAST_SEND`，安全拷贝最多 64 个 key、单字符串 ≤64 KB。
- **协议覆盖**：`30005` 路线概览、`30200/30201/80063` 状态与定位、`30407` 引导、`30424/30426` 车道与路口矢量、`30435/30436` TMC、`80057` 当前道路、`80105` 电子眼、`80189` 红绿灯；广播 `10001/10019/10056/10065/12110/13011/13012/13019/60021/60073`。
- **仲裁**：AIDL 1.5 秒新鲜优先，超时切广播；`NavGuideArbitrator` 防旧广播回切；`NavReducerPump` 独立线程批量归约（4 ms / 最多 8 条）。
- **双高德防串数据**：`AmapTargetResolver` 扫描 `com.autonavi.*` 与声明 `JsonProtocolService` 的包，可指定目标包名；AIDL 绑定指定包，广播按来源过滤，无名广播在 AIDL 活跃时丢弃。
- **巡航模式**：`NavMode.CRUISE`，有路名、限速、定位、红绿灯、电子眼、安全预警，无转向/路口矢量/路线概览；HUD 上层改为道路名，其余保持。

## 3. 传输与手机网页

| 端口 | 协议 | 用途 |
|---|---|---|
| 8899 | TCP，行分隔 JSON ≤8 KB | 采集端 → 显示端；变化即推 + 1 s 心跳 + 10 Hz 限频；显示端重连严格最多 8 次 |
| 8898 | UDP 广播 | 局域网自动发现与自连，信标携带 TCP 端口与 HTTP 端口，过滤本机地址 |
| 8890 | HTTP/1.1 + SSE | 手机浏览器打开 `http://车机IP:8890/` 免装 App 显示 HUD |

手机网页支持双向控制（最多 4 个网页连接，路径白名单防目录穿越，请求体上限 8 KB）：

- `GET /`、`GET /stream`（SSE 推帧）、`GET /health`、`GET /api/state`
- `POST /api/frame`：下发手动覆盖帧（场景快切或自定义车速、限速、灯态、倒计时、转向、距离、路名），`HudBridgeService.deliver()` 统一仲裁，覆盖期间车机 HUD、TCP 显示端与其他网页同步显示同一组数据
- `POST /api/restore`：一键恢复高德实时数据
- `POST /api/config`：修改角色、指定高德包名、端口、演示数据、自动发现、自动运行并重启生效

> 高德自身产生的真实导航数据只读；网页能改的是本 App 的 HUD 显示数据与采集端配置。仅限可信局域网使用，无登录鉴权。

## 4. HUD 图形设计

依据 2025–2026 真车挡风玻璃 HUD 实拍（方程豹钛7、极氪7X、小鹏 G7、极狐阿尔法 S5、腾势 N9、车萝卜后装及汽车之家红绿灯倒计时实拍）重构为**中央对称三层带**，替换早期四角堆砌布局：

- **上层**：左侧白色实心转向箭头 + 距离 + 路名；右侧细线车道箭头排，推荐车道青蓝高亮
- **中层**：红圈限速 ｜ 居中超大车速（超速转红）｜ 上红/中黄/下绿三灯圆标 + 大号倒计时
- **下层**：贴地青绿半透明 AR 光毯 + 白色大箭头 + 本车三角
- **巡航**：仅替换上层为道路名与「道路巡航」，撤转向箭头与车道排
- 240×120 与手机网页共用同一套坐标，统一按 240×120 基准等比居中缩放；已移除过时的「精简画布」开关

设计对照见 `preview_compare.html`，1:1 实际像素与 3× 放大渲染见 `hud_screenshot.png`，可交互功能演示见 `app_demo.html`。

## 5. 目录结构

```
app/src/main/java/com/amaphud/bridge/
  MainActivity.kt             设置面板与自动运行入口
  HudBridgeService.kt         前台服务、覆盖仲裁、帧分发
  BootStartReceiver.kt        开机自启（组件级开关）
  core/                       帧模型、编解码、配置、演示帧、高德来源解析与过滤
  hud/HudCanvasView.kt        240×120 三层带 HUD 画布
  net/                        TCP 服务端/客户端、UDP 发现、HTTP+SSE 网页服务
app/src/main/java/org/wulingcluster/
  hub/nav/                    复用自 wuling_cluster 的高德 AIDL/广播/归约核心
  sdk/ClusterNavContracts.kt  导航契约
app/src/main/assets/hud.html  手机网页单文件 HUD 与控制抽屉
app/src/test/java/            27 项单元测试
release/AmapHudBridge.apk     已编译成品 APK
```

## 6. 构建与验证

```bash
./gradlew testDebugUnitTest assembleDebug
```

- JDK 20、Gradle 8.10.2、AGP 8.6.1、Kotlin 2.0.21、SDK 34
- 单元测试 **27/27 通过**（帧编解码、重连上限、UDP 信标、HTTP/SSE 环回、写入接口与字段钳制、自启组件开关、高德来源解析）
- 成品 APK：`release/AmapHudBridge.apk`（约 2.3 MB）
