# 架构与核心逻辑说明

> 需求见 `doc/REQUIREMENTS.md`，功能模块速查见 `doc/FEATURES.md`，项目概览见根目录 `README.md`。本文档记录模块划分、依赖关系、核心逻辑与模块归纳，供后续 AI/开发者直接索引，无需重读代码。

## 1. 模块依赖图

```
                    ┌─────────┐
                    │  :app   │  壳：LocationApplication / MainActivity / NavHost / di/AppModule(Koin)
                    └────┬────┘
        ┌──────────┬─────┼──────────┬───────────────┐
        ▼          ▼     ▼          ▼               ▼
  :feature:home :feature:map :feature:settings :service:mock
        │          │              │               │
        │          │ (仅 :map:api)│               │
        │          ▼              │               │
        │      :map:api           │               │
        │       │    │            │
        │   :map:baidu :map:osm   │   ← 具体实现仅由 :app 选择并注入
        ▼          ▼              ▼               ▼
            ┌─────────────────────────────┐
            │ :core:ui  :core:data  :core:common │
            └─────────────────────────────┘
```

- feature 之间互不依赖；`:feature:map` 只依赖 `:map:api`；`:map:baidu`/`:map:osm` 只被 `:app` 依赖。
- Koin DI：模块定义只在 `:app`（`di/AppModule.kt`），core/feature 保持框架无关；Room 用 KSP。
- 静态检查：ktlint（行宽 100，`.editorconfig`）+ detekt（函数 ≤40 语句，`config/detekt/detekt.yml`），root `build.gradle.kts` 统一应用到全模块。

## 2. 核心逻辑

### 2.1 权限与启用链路
```
用户开开关 / 点列表项 / 地图页锁定
  → 位置权限(FINE 或 COARSE)？ → 否：运行时申请
  → 模拟定位授权与注册能力？(自 AppOps + 独立 permission_probe 注册验证) → 否：引导检查系统设置
  → (悬浮窗开启时) canDrawOverlays？ → 否：跳 ACTION_MANAGE_OVERLAY_PERMISSION
  → WiFi 已开启？(Toast 软提醒，不阻断，提示后直接启动)
  → MockLocationManager.start(point)
```
- 悬浮窗长按启停走同一校验链，但权限不足只 Toast 不弹窗（`MockLocationManager.tryToggleFromOverlay`）。
- **WiFi 排查提醒**：WiFi/扫描可能参与真实定位，但第三方实际取数路径各异，开启 WLAN 本身不能证明闪回根因。启动前 WLAN 开启时 Toast 软提醒（不阻断）；设置页「WiFi 闪回防护」实时显示 WLAN 与系统「Wi-Fi 扫描」状态（ON_RESUME 刷新），跳 `android.settings.LOCATION_SCANNING_SETTINGS`，机型缺失回落 `ACTION_LOCATION_SOURCE_SETTINGS`。关闭扫描类开关无需断开 WiFi 联网。

### 2.2 注入会话与本机投递验证

- **承载与执行**：沿用 `MockLocationService` 的 location FGS，负责通知、屏幕状态、生命周期和主线程 watchdog；`MockInjectionEngine` 负责一次注入会话。跨 Service 实例共用 `MockInjectionWorker` 的 `HandlerThread("MockLocation")`，配置、注册、注入、订阅、恢复及 provider 清理均排入同一队列。停止先同步标记取消，再异步清理；worker 所有权与会话身份阻止旧清理、旧状态覆盖新会话，不在主线程等待定位 Binder。
- **注入策略保持不变**：设置范围 10–100ms，默认 100ms；息屏 tick 间隔钳制为 ≥1000ms，亮屏恢复设置值。每轮使用同一目标与时间快照，先 Network 后 GPS，再注入已注册的 fused。Location 字段包含 accuracy（GPS/fused=1f、Network=50f）、altitude=55.0、speed=0、bearing=0、time、elapsedRealtimeNanos、satellites=7。换点重置观察窗口；只改频率不重建 provider 或监听。
- **注册与启用**：`TestProviders` 保留 10 参 `addTestProvider`，注册 GPS/Network 后显式 `setTestProviderEnabled(true)`；**`addTestProvider`/`setTestProviderEnabled` 抛异常（SecurityException 等）属授权硬失败，回滚注册由重试/放弃语义处理；但"启用后回读 `isProviderEnabled` 仍报禁用"仅告警不判失败**——华为 ROM 实测系统位置开启时也持久误报 false，而替身投递正常（1.2.9 曾硬失败导致注册永不成功、无限失败循环），真伪由 tick 级落地守卫（mock 标记）裁决。系统已有 fused provider 时尽力替换并显式启用（**26+ 全版本**：26–30 的 GMS/HMS 同名 provider 与 GPS/Network 一样走废弃 10 参重载替换，存在性经 `allProviders` 探测、不新建；**回读误报对三通道一律仅告警**——1.2.9 曾据此把 fused 替身当失败拆除、真实 fused 通道就此恢复，多数 App 经 fused 取位，表现为"虚拟位置上报了但真实位置未移除"）；可选通道失败单独清理。日常检查只修复禁用态或缺失通道，不做 disable→enable 翻转。
- **授权与等待**：`MockLocationAccess.isAppOpAllowed` 只查询自 AppOps，服务低频复核；启动闸门的 `isGranted` 还用独立 `com.chan.location.permission_probe` 验证注册，两个清理调用各自兜底。`MODE_IGNORED` 可能让 API 静默返回，故“未抛异常”不等于成功。系统位置关闭时进入 `WAITING_LOCATION`，暂停注册/注入并清零注册失败计数；重新开启后重置观察窗口、继续尝试。
- **验证与恢复**：服务订阅本机**全部已注册通道（GPS/Network/已注册 fused）**的投递回调；`MockDeliveryHealth` 分通道使用 fix 的 `elapsedRealtimeNanos`，仅当前观察窗口内、非未来且通道内时间戳递增的 mock 样本能更新健康记录（同一注入时刻多通道共享时间戳，单调防线按通道独立），任一通道新鲜即健康、通道静默只算待验证（ROM 可能节流订阅端）。**任一被替换通道收到无 mock 标记的真实位置即泄漏证据（poison）**：即使模糊权限也照常走恢复阶梯，泄漏被同通道新 mock 投递接续时自愈。监听注册失败按节流重试监听、失败通道本期观察内跳过，不因此拆 provider；取消/重绑时递增 listener generation，过滤旧回调。缺少新鲜样本且无泄漏时，COARSE 仅显示 `VERIFYING`，不按秒级无回调自动重注册；FINE 才在观察窗口后启动有上限恢复（先重订阅，再重注册），耗尽后 `ERROR` 并提示一次。新鲜回调、换点或定位/授权条件恢复会重置相应恢复预算。
- **异常与线程监控**：必要 provider 注入抛 `IllegalArgumentException` 时进入恢复注册；其他注入异常进入 `ERROR`，循环仍可重试，提示按会话去重。注册/授权失败按 1s 节流，连续 15 次失败才回滚当前请求并停服；定位关闭等待不计入。watchdog 发现 worker 已死亡时重建；worker 仍存活但停滞时只上报异常，不另开线程并发争抢尚未返回的 Binder。
- **能力边界**：framework `LocationManager.FUSED_PROVIDER` 与 Google Play services `FusedLocationProviderClient` 的 mock mode 是不同 API；本项目没有调用后者的 `setMockMode/setMockLocation`。本机 `INJECTING` 仅表示观测到新鲜 mock 回调（任一已注册通道），不保证所有第三方 App 已采用，也不证明已定位目标 ROM 上“100ms 偶发失效”的现场根因。

#### 注入域时间机制

| 机制 | 当前值 | 行为与边界 |
|---|---|---|
| tick | `intervalMs` 10–100ms，默认 100ms | worker 内 `postDelayed`；调用耗时和调度延迟会影响实际间隔 |
| 息屏降频 | `SCREEN_OFF_MIN_INTERVAL_MS` 1000ms | 保留原策略，tick 间隔钳制到 ≥1s |
| 条件/通道检查、监听重试 | `HEALTH_INTERVAL_MS` 1000ms | tick 到期后复核系统位置、AppOps、provider；监听失败独立重试 |
| 注册失败预算 | 1s 节流，连续 15 次 | 失败达到上限才回滚当前请求并停服；位置关闭期间清零等待 |
| 投递观察与新鲜度 | `OBSERVATION_MS` 10s；fix 年龄 ≤10s | 分通道单调时钟；任一通道新鲜即健康；通道静默（COARSE/节流）只待验证 |
| 无新鲜回调恢复预算 | `MAX_DELIVERY_RECOVERIES` 3 次 | FINE（或任一通道真实位置泄漏）时每轮观察后推进：先重订阅，再至多两次重注册；耗尽后报异常 |
| 主线程 watchdog | 每 2s；无进展 >10s | 区分 worker 死亡与仍存活的停滞；不保证 Binder 能在期限内返回 |

- 上述 worker 检查由 tick 驱动，时间值是调度/观察条件，不是实时执行保证；watchdog 独立在主线程运行。

UI/地图域定时（互不相干）：悬浮球长按 2s（`LONG_PRESS_MS`，进度环 33ms 刷新）、地图页退出延迟销毁 300ms、OSM 中心回报防抖 120ms、百度反地理编码 3s 超时、蓝点定位 5s 一次（`setScanSpan(5000)`，页面离开前台即停）。

### 2.3 坐标转换（:core:common CoordUtils）
- 全链路内部一律 WGS84；仅百度显示边界做 WGS84↔BD09LL。
- 链条：WGS84↔GCJ02↔BD09（`wgs2bd09`/`bd092wgs` 组合封装），纯数学，移植自 Gogogo MapUtils。
- 缺此转换会偏移数百米（国测局加密）。

### 2.4 地图抽象层
```
MapAdapter（一律 WGS84 出入）：
  view / currentZoom / onCenterChanged
  moveCamera(lat,lng,zoom) / zoomIn / zoomOut
  setMyLocationEnabled(bool) / moveToMyLocation(): Boolean
  onResume / onPause / onDestroy
MapAdapterFactory: (context, MapConfig) -> MapAdapter，由 :app 提供实现选择
```
- `MapConfig.source` 决定实现；未同意隐私 → :app 工厂强制回退 osmdroid。
- `onCenterChanged`/`onZoomChanged` 双回调：百度程序化移动（`moveCamera`/`moveToMyLocation`）直接回报精确目标中心并抑制动画期间抖动；Finish 在手势结束时全量回报，程序化落点后只补报缩放（比例尺依赖）——不回写 BD09→WGS 往返换算值，避免米级漂移覆盖已选点精确坐标；OSM 经 MapListener 120ms 防抖回报。
- 蓝点更新不自动移动相机，保留初始选中点/历史点；点击「我的位置」时才将 BD09 定位结果转成 WGS84 并回报。地图生命周期监听页面 ON_RESUME/ON_PAUSE，后台停止定位客户端。
- 百度懒初始化：`BaiduSdkInitializer.ensureInit(context, privacyAgreed, customKey)` 幂等，仅在工厂创建百度 Adapter 时调用，先于 MapView 创建；`setAgreePrivacy(true)` + `initialize` + `setCoordType(BD09LL)`。自定义 Key 经 `MapConfig.baiduKey`（MapScreen 从 DataStore 读取）传入，非空时 `SDKInitializer.setApiKey` 先于 initialize 覆盖内置 Key；SDK 进程级单次初始化，改 Key 重启应用生效。
- 百度显示 `wgs2bd09`、回调 `bd092wgs`；`programmaticMove` 标志抑制程序化相机移动期间的回调抖动，手势起始（`REASON_GESTURE`）强制复位——程序化动画无回调时（已在目标点/缩放极限）标志等不到 Finish 复位，不复位会导致拖动不再回报中心点。
- osmdroid：WGS84 直通；`Configuration` 缓存指向应用私有目录（免存储权限）；中心点回调 120ms 防抖。
- UI（Compose）：`AndroidView` 包 MapView + 中心十字准星 Canvas 覆盖层 + 底部坐标面板 + 右侧缩放按钮 + 标题栏下方比例尺（`MapScaleBar.kt`，墨卡托米/像素公式实时换算），两源共用。入场统一默认 zoom 17（约 200m 级）并居中目标点（选中点/`pid`）；不设近景级别——米级坐标系换算误差（BD09 往返、SDK 蓝点换算常数差异）在近景下肉眼可见。

### 2.5 悬浮窗手势（FloatingButtonView + FloatingControlService）
- `TYPE_APPLICATION_OVERLAY` + NOT_FOCUSABLE|NOT_TOUCH_MODAL，rawX/rawY 差值拖动 + `updateViewLayout`。
- ACTION_DOWN 起 2s 计时（33ms 进度环刷新）；移动超 touchSlop → 判定拖动并取消长按；2s 计满 → 震动 + `tryToggleFromOverlay()`。
- FloatingControlService 为 specialUse FGS（manifest 声明 PROPERTY_SPECIAL_USE_FGS_SUBTYPE）；运行请求与悬浮窗设置均开启时启动，停止后随 reconcile 移除；实际注入效果另看 `runtimeState`。

### 2.6 状态管理与 DI
- `MockLocationManager`（:service:mock 进程级单例）：DataStore 的 `mockEnabled`/`running` 表达用户运行请求，`runtimeState: StateFlow<MockRuntimeState>` 表达当前会话的本机观测，首页状态文案与通知区分启动、等待系统位置、注入、待验证、恢复和异常。启停通过 Mutex 串行处理，并以命令版本及服务会话身份拒绝旧任务的启停、状态更新和失败回滚。进程恢复先读取保存的点位与请求，清理排入共享 worker，再按请求尝试启动；运行中换点/改频率重发 intent。注入 FGS 启动失败回滚运行请求，悬浮窗失败只回滚悬浮窗开关。
- 进程模型：注入/悬浮窗服务在主进程，百度 `com.baidu.location.f` 在 `:remote` 子进程；`LocationApplication.isMainProcess()` 保证 Koin 与 MockLocationManager 仅主进程初始化。百度定位子进程的网络栈依赖 okhttp3。
- Koin（4.x，仅 :app 触碰）：`di/AppModule.kt` 注册 SettingsRepository / PointRepository / MapAdapterFactory 三个单例；`LocationApplication.startKoin` 后经 `MockLocationManager.init(this, get())` 交接；MainActivity 用 `by inject()` 注入后以参数下传，feature 层保持无框架依赖。
- 启停校验链 UI 下沉为 `:core:ui` 的 `MockStartGate`（`rememberMockStartGate`）：主页与地图页共用「权限申请 → 模拟位置/悬浮窗引导弹窗 + WiFi 闪回 Toast 软提醒」。闸门不单独强制开启系统位置；授权/探测失败时引导同时检查位置开关与模拟应用选择，服务启动后可进入等待系统位置状态。

### 2.7 百度 Key 注入链
```
local.properties(BAIDU_MAP_KEY, 不入库) → :app build.gradle 读取 → manifestPlaceholders[baiduMapKey]
  → app manifest <meta-data com.baidu.lbsapi.API_KEY ${baiduMapKey}>
```
- 未申请 Key 时占位值 `PLEASE_APPLY_BAIDU_AK`：百度瓦片空白/定位失败属预期，切 osmdroid 可完整体验。
- release 混淆开启，keep `com.baidu.**`、`org.osmdroid.**`（app/proguard-rules.pro）。

## 3. 模块归纳

| 模块 | 职责 | 关键类（对外接口） | 依赖 |
|---|---|---|---|
| `:app` | 壳：导航、首启隐私弹窗、Koin 模块装配、Key 注入 | `MainActivity`（NavHost: home / map?pid={pid} / settings，条目定位跳转带 pid）、`LocationApplication`（startKoin + MockLocationManager.init）、`di/AppModule`（Repository/MapAdapterFactory 单例） | 全部模块, Koin |
| `:core:common` | 无 Android UI 的纯基础：坐标转换、权限校验、系统跳转 | `GeoLatLng`、`MapSource`(枚举)、`CoordUtils`、`MockLocationAccess`（isGranted/isAppOpAllowed）、`MockCheck`(validate/hasLocationPermission/isWifiEnabled/isWifiScanAlwaysAvailable)、`MockCheckError`、`SystemIntents`(start 支持回落页) | 无 |
| `:core:data` | 持久化与领域模型 | `SettingsRepository`（mapSource/intervalMs/floatingEnabled/privacyAgreed/mockEnabled/selectedPoint + setters）、`PointRepository`(history/favorites/byId/saveHistory/saveFavorite/setFavorite/delete/deleteAll/touch)、`buildPointRepository(context)`、`SavedPoint`/`SelectedPoint`、`local/`(PointEntity/PointDao/AppDatabase) | :core:common |
| `:core:ui` | 主题与通用组件 | `theme/LocationTheme`、`EmptyState`、`ConfirmDialog`、`MockStartFlow`（`MockStartGate`/`rememberMockStartGate`/`rememberPermissionGate`/`JumpGuideDialog`/`jumpDialogFor`）、`OnResumeEffect`、`PrivacyPolicyText`、`PrivacyPolicyDialog`（首启与设置页共用） | :core:common, Compose BOM |
| `:map:api` | 地图抽象（WGS84 契约） | `MapAdapter`（含 `reverseGeocode` 反查地点名，失败返 null 交上层回退）、`MapConfig`、`MapAdapterFactory` | :core:common |
| `:map:baidu` | 百度实现 + SDK 载体（libs/ 内 jar+so，仅 arm64-v8a） | `BaiduSdkInitializer.ensureInit`、`BaiduMapAdapter`（内部 BD09 转换、LocationClient 蓝点 5s 间隔且 onPause 停止）、`baiduReverseGeocode`（GeoCoder 反查，3s 超时兜底） | :map:api, :core:common, BaiduLBS jar |
| `:map:osm` | osmdroid 实现（Maven 依赖，无 Key） | `OsmMapAdapter`（WGS84 直通、120ms 防抖、私有目录缓存） | :map:api, :core:common, osmdroid-android |
| `:service:mock` | 虚拟位置核心：FGS、串行注入会话、悬浮窗、请求与运行状态 | `MockLocationService`（生命周期/通知/watchdog）、`MockInjectionEngine`（配置/注入/恢复）、`MockInjectionWorker`（共享队列/所有权）、`MockDeliveryHealth`（fix 新鲜度）、`TestProviders`（注册/启用/清理）、`RegistrationRetry`、`MockRuntimeState`、`MockLocationManager`（init/start/stop/tryToggleFromOverlay/running/runtimeState）、`FloatingControlService`、`FloatingButtonView` | :core:common, :core:data |
| `:feature:home` | 主页：选中卡片+开关（点击卡片进地图查看）、历史/收藏 Tab、条目标题=名称/副标题=经纬度（点击复制）、多选批量删除、条目定位跳转、空态 | `HomeScreen(pointRepository, settingsRepository, onAddPoint, onOpenMap, onLocateOnMap, onOpenSettings)`、`HomeComponents`(SelectedPointCard/PointListSection/TabsBar/SelectionBar/PointRow)、`HomeSelectionState`(多选状态) | :core:*, :service:mock, icons-extended |
| `:feature:map` | 地图选点：十字准星、缩放、经纬度输入、条目定位跳转+确认使用、锁定/保存/收藏、退出四选一 | `MapScreen(..., focusPointId)`（AskUseDialog 确认使用/仅查看）、`Dialogs.kt`(LatLngInputDialog/NameDialog/reverseGeocode)、`MapComponents`(MapSurface/Crosshair/BottomPanel) | :core:*, :map:api, :service:mock |
| `:feature:settings` | 设置：地图源/注入频率(10–100ms 步进10)/悬浮窗开关/WiFi闪回防护/隐私/开发者选项/关于 | `SettingsScreen(settingsRepository, onBack)` | :core:* |
| `build-logic` | convention plugins | `location.android.library`（minSdk26/Java11）、`location.android.library.compose`（+compose） | AGP9 + compose compiler |

## 4. 构建要点（踩坑记录）

- **仓库镜像**：`settings.gradle.kts` 依赖仓库加了阿里云镜像（public/google 优先，google()/mavenCentral() 兜底）；AGP9 内置 Kotlin（2.2.10）的 `kotlin-compiler-embeddable` 首次直连 Maven Central 下载极慢，无镜像会像"卡死"。
- **KSP1 + AGP9 内置 Kotlin**：需 `gradle.properties` 加 `android.disallowKotlinSourceSets=false`，否则 KSP 注册生成源码时报错。
- **Room 2.6.1 与 Kotlin 2.0 不兼容**（KSP 报 `unexpected jvm signature V`），已升 Room 2.7.2。
- **包路径易错**：`ProviderProperties` 在 `android.location.provider`；`AndroidView` 在 `androidx.compose.ui.viewinterop`；`LocalLifecycleOwner`（lifecycle 2.8+）在 `androidx.lifecycle.compose`。
- **模块签名泄漏**：DataStore `edit{}` 返回 `Preferences`，Repository setter 必须写成块体返回 Unit，否则下游模块被迫依赖 datastore。
- DataStore 属性委托 `preferencesDataStore` 是单例约束：同文件同进程只能有一份（SettingsRepository 持 context 单例使用）。
- `gradle-daemon-jvm.properties` 固定 JDK 21 工具链（foojay 解析）。
- **detekt/ktlint 接入**：detekt 1.23.8 在 Gradle 9.2.1 可用（2.0 尚为 alpha）；`@Composable` 命名需 `.editorconfig` 设 `ktlint_function_naming_ignore_when_annotated_with = Composable`；`EmptyFunctionBlock` 属 `empty-blocks` 规则集（非 style）；MagicNumber 对 Compose UI 字面量是噪音，已关闭。
- **出包命令**：正式包直接 `./gradlew release`（`app/build.gradle.kts` 的快捷任务，= assembleRelease + 自动输出**项目级** `build/outputs/named/云游_<版本>_<yyyyMMdd_HHmmss>_release.apk` 下划线命名副本，版本号见 `appVersionName`）。
- **APK 体积**（release ≈13.5MB，debug ≈31MB 仅自测）：三项手段——① `packaging.jniLibs.useLegacyPackaging = true` 让 so 在 APK 内压缩存储（百度 map so 12.6MB→5.3MB；代价是安装后 so 解压、磁盘占用略增）；② release `isShrinkResources = true`；③ `androidResources.localeFilters += "zh"` 仅保留中文（AGP9 用 localeFilters，旧版 resourceConfigurations 已换名）。debug 大是因不混淆 + dex 未裁剪，交付一律用 release。
- **本地数据保护**：`allowBackup=false`；旧版备份规则与 API 31+ 云备份/设备迁移规则均排除数据库、文件、偏好和外部应用数据，点位与设置不参与系统备份或迁移。
- **地图返回卡顿**：退出地图页时 `onDestroy` 的 GL/JNI 同步释放（百度 MapView）发生在返回动画期间会掉帧；`rememberMapAdapter` 的 onDispose 将 pause+destroy 延迟 300ms 到动画结束后执行（主线程 Handler），期间地图保持渲染。
- **lintVital 阻断 release**：release 编译自动跑 lintVital，`ACCESS_MOCK_LOCATION` 会触发 MockLocation fatal 检查（lint 默认该权限仅限 debug 构建）；已在 manifest 该条目上加 `tools:ignore="MockLocation"` 定向豁免。

## 5. 待办与已知边界

- [ ] 百度 Key 申请后填 `local.properties` 的 `BAIDU_MAP_KEY`（绑定包名 com.chan.location + 签名 SHA1）。
- [ ] 百度 so 仅 arm64-v8a：x86_64 模拟器请切 osmdroid 源。
- [ ] 注入频率改后需重发 intent 生效：设置页改动后若服务运行中，由 MockLocationManager reconcile 的 intervalMs 变化自动重发。
- [ ] 手动验收清单见 `REQUIREMENTS.md` 第 8 节。
