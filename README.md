# AmapHudBridge

独立 Android 应用：读取车机高德地图实时导航数据，投屏到车萝卜 HUD（240×120），并支持手机浏览器免装 App 充当第二块 HUD。单 APK 三角色，全流程零点击自动运行；参考 `wuling_cluster` V2 主题包规范内置主题模式与主题工作室。

> 📖 面向使用者的完整操作手册见 **[docs/USER_GUIDE.md](docs/USER_GUIDE.md)**（快速上手、角色选择、网页控制台、主题系统、排障清单）。

## 1. 角色与运行方式

| 角色 | 职责 |
|---|---|
| 车机采集端 | 读取高德 AIDL / 标准广播，提供 TCP 8899、UDP 8898、HTTP 8890 |
| HUD 显示端 | 局域网自动发现采集端，接收导航帧并绘制 HUD |
| 一体模式 | 同时运行采集与显示，适合单设备直连 HUD |

所有角色共用同一个常驻前台服务 `HudBridgeService`。**首次打开先进入全屏角色向导**（三张大字卡片选角色；<400dp 小屏自动紧凑模式，车萝卜 240×120 一屏可选；选「HUD 显示端」直接全屏大字导航、跳过配置表单）。开启「自动运行」后（组件级开关，对齐 `wuling_cluster` 的 `PackageManager.setComponentEnabledSetting` 机制），车机通电或打开 App 均自动按已保存角色启动；仅修改角色、端口或高德来源后才需点「应用设置」重启生效。

## 2. 高德数据读取

- **主通道**：高德车机版 9.5 `JsonProtocolService` AIDL（`com.autonavi.amapauto.aidl.IJsonProtocolInterface` / `IJsonProtocolReceiveInterface`），事务码 `SEND_REQUEST / REGISTER / UNREGISTER`。
- **兜底通道**：标准广播 `AUTONAVI_STANDARD_BROADCAST_SEND`，安全拷贝最多 64 个 key、单字符串 ≤64 KB。
- **协议覆盖**：`30005` 路线概览、`30200/30201/80063` 状态与定位、`30407` 引导、`30424/30426` 车道与路口矢量、`30435/30436` TMC、`80057` 当前道路、`80105` 电子眼、`80189` 红绿灯；广播 `10001/10019/10056/10065/12110/13011/13012/13019/60021/60073`。
- **仲裁**：AIDL 1.5 秒新鲜优先，超时切广播；`NavGuideArbitrator` 防旧广播回切；`NavReducerPump` 独立线程批量归约（4 ms / 最多 8 条）。
- **导航来源与巡航来源分离**：`AmapTargetResolver` 扫描 `com.autonavi.*` 与声明 `JsonProtocolService` 的包；配置分别指定「导航来源」（AIDL 绑定与导航类广播）与「巡航来源」（巡航广播；留空表示跟随导航来源）。`AmapSourceFilter` 按 `KEY_TYPE` 分类：`10001/13011/60073` 只接受导航来源，其余广播可接受导航或巡航来源；未标注发送包名且 AIDL 活跃时丢弃，AIDL 断开时放行兜底。旧配置 `amap_package` 仍兼容回退。
- **双高德兜底**：巡航来源配置为与导航来源不同的包名时（两个高德并存），另起一个兜底客户端直接绑定巡航来源；主源（高德1）导航中整帧输出主源数据，主源未导航时导航与巡航数据整帧切换到兜底来源（高德2），主源恢复导航立即夺回。仲裁在 `DualSourceArbiter`（纯 Kotlin，整帧切换不混流），切源时状态栏给出提示。
- **双 APK 双版本**（productFlavor `device`）：
  - `full`：`AmapHudBridge.apk`，包名 `com.amaphud.bridge`，**minSdk 26（Android 8+）**，车机采集端/一体模式用；
  - `disp5`：`AmapHudBridge-Display5.apk`，包名 `com.amaphud.bridge.disp5`，**minSdk 21（Android 5+）**，**纯接收端**——源码集只含显示链路（TCP 客户端/局域网发现/HUD 画布/主题），不含高德采集代码，安装即用无角色选择；开机广播固定拉起接收服务；约 150 KB。通知渠道与广播注册已做版本守卫。
- **巡航模式**：`NavMode.CRUISE`，有路名、限速、定位、红绿灯、电子眼、安全预警，无转向/路口矢量/路线概览；HUD 上层改为道路名，其余保持。

### 2.1 可用数据字段清单

**已透传到 HUD 帧（`HudFrame`，三端同步显示；除前 8 组外均可作为主题节点选位/选色）**：

> 主题节点组件全集（12 种）：`GUIDE_ARROW` / `GUIDE_DISTANCE` / `GUIDE_ROAD` / `LANE_ARROWS` / `SPEED_LIMIT` / `SPEED_VALUE` / `TMC_BAR` / `TRAFFIC_LIGHT`（红绿灯·电子眼·安全预警事件区）/ `EXIT_SIGN` / `TURN_PROGRESS` / `ROUTE_INFO`（全程剩余距离 + ETA）/ `GROUP`（分组容器）。

| 字段 | 来源 | 说明 |
|---|---|---|
| road / nextRoad | 30407 / 10001 | 当前道路、下一条道路名 |
| turnIcon | 30407 / 10001 | 转向图标（newIcon 优先，兼容双编码） |
| roundAboutNum | 30407 / 10001 | 环岛出口编号 |
| segRemainDis / routeRemainDis | 30407 / 10001 | 当前路段剩余距离、全程剩余距离 |
| etaText | 30407 / 10001 | 预计到达时间文本 |
| limitedSpeed | 30407 / 10001 | 道路限速 |
| turnProgressPercent | 30407 | 路口进度百分比（兼容高德官方拼写 `nextRoadProgressPrecent`） |
| exitName / exitDirection / exitDistanceMeters | 30407 | 高速出口名、方向、距离 |
| laneIcons / laneAdvised | 30424 / 13011 | 车道图标与推荐车道（≤16 条） |
| lightStatus / lightCountdownSec | 80189 / 13012 | 红绿灯状态与倒计时（含黄灯过渡态 -1） |
| lightDirs / lightItems | 80189 / 13012 | 分方向灯组状态与倒计时（≤8 组，`status*1000+秒`） |
| cameraType / cameraDistanceMeters | 80105 / 13019 | 电子眼类型与距离（含 30407 内嵌电子眼，区间测速防误报） |
| safetyType / safetyDistanceMeters | 30425 / 10065 | 安全设施/预警类型与距离 |
| tmcSegments / tmcTraveledPercent | 30435/30436 / 60073 | 路况色带（0–7，≤64 段）与已行驶百分比 |
| speedKmh / lat / lon / bearingDeg | 30407/80063 / 12110 | 车速、定位、航向 |

**已解析、暂未透传（保留在 `NavGuideData`，可用于后续扩展）**：

| 字段 | 来源 | 说明 |
|---|---|---|
| nextNextRoadName / nextNextTurnIcon | 30407 | 下下条道路名与转向图标 |
| roundAllNum / roundaboutOutAngle | 30407 | 环岛总出口数、出环角度 |
| segRemainTime / nextSegRemainDis | 30407 | 当前路段剩余时间、下一段距离 |
| routeRemainTime / routeAllDis | 30407/30005 | 全程剩余时间、总里程 |
| routeRemainTrafficLightNum | 30407 | 全程剩余红绿灯数 |
| sapaName / sapaDist / sapaType | 30407 | 服务区/收费站名称、距离、类型 |
| endPoiName | 30407 | 终点 POI 名称 |
| roadType | 30407 | 道路类型（高速/国道等，可用于样式切换） |

## 3. 主题模式与主题工作室

主题规格 `ThemeSpec` 随每帧 JSON 同步到车机 HUD、TCP 显示端与手机网页，保证三端画面一致。

- **基础调节**：日夜模式（自动/日间/夜间）、4 种布局（BAND/FULL/MINIMAL/PILL）、13 组强调色、HUD 投影适配（镜像、旋转 180°、亮度、0.5–2.0× 缩放）、TMC 路况条与出口牌开关。
- **内置与自定义主题**：内置主题、自定义编辑主题持久化；支持另存为新主题、删除自定义主题；内置主题与导入的 V2 包不会被原地覆盖。
- **V2 主题包**：兼容 `wuling_cluster` `.wctheme.zip` 的基础结构（`manifest.json` / `layout.json` / `resources.json` / `variants/day` / `variants/night`，`schemaVersion=2`、`minRuntime=2`、资源 SHA-256 校验、节点父子无环与层级上限）。仅渲染 `GROUP`、`GUIDE_ARROW`、`GUIDE_DISTANCE`、`GUIDE_ROAD`、`LANE_ARROWS`、`SPEED_LIMIT`、`SPEED_VALUE`、`TMC_BAR` 8 类基础节点；`IMAGE`、`INSTRUMENT`、`MEDIA` 等未知组件保留在节点树但不绘制。支持导入与导出，示例包见 `examples/sample_theme.wctheme.zip`。
- **主题工作室**（`ThemeStudioActivity` + `ThemeStudioCanvasView` + `ThemeStudioState`，移植自 `wuling_cluster` `ThemeStudioScreen` 的核心工作流，未引入 Compose 与仪表素材库）：
  - 草稿与显式应用隔离：编辑仅改草稿，点「应用草稿」才切换生效；改动可撤销/重做
  - 内置主题进入工作室时自动补齐 7 个默认布局基准节点（与无节点覆盖时的渲染位置一致），空画布可直接点选拖拽
  - 节点树：`parentId` 父子层级、组件选择、可见/锁定、层序、显示条件
  - 画布交互：点选节点、拖拽移动、角点缩放，支持父子相对坐标与画布局部缩放
  - 场景模拟：日/夜与巡航/城市/高速预览；自定义配色与节点属性
  - 保存草稿、另存为新主题、导出 V2 包、重置草稿

> 离线路网（GeoJSON 导入与路网投影）已按需求整体移除，HUD 仅使用高德实时数据与主题节点覆盖。

## 4. 传输、网页与控制 API

| 端口 | 协议 | 用途 |
|---|---|---|
| 8899 | TCP，行分隔 JSON ≤8 KB | 采集端 → 显示端；变化即推 + 1 s 精简心跳 + 10 Hz 限频；TCP_NODELAY；每显示端独立有界发送队列（慢端丢旧帧不阻塞采集）；新接入立即补发最后一帧；显示端 8 s 无数据判定断链并重连，重连严格最多 8 次 |
| 8898 | UDP 广播 | 局域网自动发现与自连，信标携带 TCP 端口与 HTTP 端口，过滤本机地址 |
| 8890 | HTTP/1.1 + SSE | 手机浏览器打开 `http://车机IP:8890/` 免装 App 显示 HUD 与主题编辑面板 |

手机网页支持双向控制（最多 4 个 SSE 网页连接、并发连接 24，路径白名单防目录穿越；JSON 请求 ≤8 KB、V2 主题包 ≤2 MB、主题编辑与工作室草稿 ≤48 KB，响应统一带 `X-Content-Type-Options: nosniff`）：

- `GET /`、`GET /stream`（SSE 推帧）、`GET /health`、`GET /api/state`
- `GET /api/theme`、`GET /api/theme/edit`、`GET /api/theme/export`、`GET /api/studio`
- `POST /api/frame`：下发手动覆盖帧（场景快切或自定义车速、限速、灯态、倒计时、转向、距离、路名、TMC、出口、多方向红绿灯、转弯进度）
- `POST /api/restore`：一键恢复高德实时数据
- `POST /api/config`：修改角色、导航来源 `amapNavPackage`、巡航来源 `amapCruisePackage`、端口、演示数据、自动发现、自动运行并重启生效
- `POST /api/theme`、`POST /api/theme/import`、`POST /api/theme/edit`、`POST /api/theme/delete`：主题切换、V2 导入、主题编辑保存/另存、自定义主题删除
- `POST /api/studio/draft`、`POST /api/studio/apply`、`POST /api/studio/reset`：草稿更新、显式应用、重置草稿

> 高德自身产生的真实导航数据只读；网页能改的是本 App 的 HUD 显示数据与采集端配置。仅限可信局域网使用，无登录鉴权。

## 5. HUD 图形设计

依据 2025–2026 真车挡风玻璃 HUD 实拍（方程豹钛7、极氪7X、小鹏 G7、极狐阿尔法 S5、腾势 N9、车萝卜后装及汽车之家红绿灯倒计时实拍）重构为**中央对称三层带**，替换早期四角堆砌布局：

- **上层**：左侧白色实心转向箭头 + 距离 + 路名；右侧细线车道箭头排，推荐车道青蓝高亮
- **中层**：红圈限速 ｜ 居中超大车速（超速转红）｜ 上红/中黄/下绿三灯圆标 + 大号倒计时
- **下层**：贴地青绿半透明 AR 光毯 + 白色大箭头 + 本车三角
- **扩展信息**：TMC 分段路况条与本车位置标记、巡航多方向红绿灯、高速出口名称/方向/距离牌、转弯进度条
- **巡航**：仅替换上层为道路名与「道路巡航」，撤转向箭头与车道排
- 240×120 与手机网页共用同一套坐标，统一按 240×120 基准等比居中缩放；已移除过时的「精简画布」开关，旧主题/主题包中的 `compact`（`cmp`）字段读取时忽略且不再导出

设计对照见 `preview_compare.html`，1:1 实际像素与 3× 放大渲染见 `hud_screenshot.png`，可交互功能演示见 `app_demo.html`。

## 6. 目录结构

```
app/src/main/java/com/amaphud/bridge/
  MainActivity.kt                设置面板、导航/巡航来源、自动运行入口
  ThemeStudioActivity.kt         独立主题工作室（草稿/节点树/撤销重做/场景预览）
  HudBridgeService.kt            前台服务、覆盖仲裁、帧分发、工作室 API 接入
  BootStartReceiver.kt           开机自启（组件级开关）
  core/                          帧模型、编解码、配置、演示帧、高德来源解析与过滤
  theme/                         主题模型、V2 包编解码、持久化、工作室状态与节点树
  hud/HudCanvasView.kt           240×120 三层带 HUD 画布
  hud/ThemeStudioCanvasView.kt   工作室预览画布（点选/拖拽/角点缩放）
  net/                           TCP 服务端/客户端、UDP 发现、HTTP+SSE 网页服务
app/src/main/java/org/wulingcluster/
  hub/nav/                       复用自 wuling_cluster 的高德 AIDL/广播/归约核心
  sdk/ClusterNavContracts.kt     导航契约
app/src/main/assets/hud.html     手机网页单文件 HUD、控制抽屉与主题编辑面板
app/src/main/res/layout/         设置面板与主题工作室布局
examples/sample_theme.wctheme.zip V2 示例主题包
docs/USER_GUIDE.md               面向使用者的完整操作手册
app/src/test/java/               单元测试
release/AmapHudBridge.apk        已编译成品 APK
```

## 7. 构建与验证

```bash
./gradlew testDebugUnitTest assembleDebug
```

- Java 17 字节码目标（本机构建 JDK 20）、Gradle 8.10.2、AGP 8.6.1、Kotlin 2.0.21、SDK 34
- 单元测试 **60/60 通过**（帧编解码与有界读行、重连上限、UDP 信标与多设备去重、HTTP/SSE 环回与同帧去重及并发配额、写入接口与字段钳制、主题 ID 路径穿越过滤、查询参数解码与安全响应头、自启组件开关与端口钳制、高德来源解析与导航/巡航隔离、主题系统、V2 主题包与日夜变体节点树校验、主题编辑与工作室状态、TCP 链路流水线补发/心跳过滤/慢端非阻塞/同帧去重）
- 成品 APK：`release/AmapHudBridge.apk`（约 2.5 MB，由本次 `assembleDebug` 产物同步）
