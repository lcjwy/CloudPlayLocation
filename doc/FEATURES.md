# 云游 · 功能模块文档

> 按功能模块归纳：功能点、行为与边界、代码入口。需求细则见 `REQUIREMENTS.md`，实现原理见 `ARCHITECTURE.md`。坐标除特别说明外一律 WGS84。

## 1. 首页（:feature:home）

**代码入口**：`HomeScreen.kt`（装配与 HomeController）、`HomeComponents.kt`（列表与卡片）、`HomeSelectionState.kt`（多选状态）

- **选中位置卡片**：显示当前选中点名称（空名显示"未命名位置"）与经纬度；右侧开关表达运行请求，状态文案独立显示启动中、等待系统位置、正在注入、待验证、恢复或异常。
  - 点击开关：未选点 Toast"请先选择位置"；已选点走校验链（见 §6）后启动。
  - 点击卡片本体：已选点 → 进入地图查看当前虚拟位置（默认 200m 级视角居中该点）；未选点 → 与「添加点位」一致先过权限闸门。
- **历史 / 收藏双 Tab**：历史为**全部点位**按 lastUsedAt 倒序（同位置约 11m 内去重合并；收藏条目仍保留在历史中，收藏只是标记不搬家）；收藏为 isFavorite 子集，同一条目可同时出现在两个 Tab。
- **条目操作**：点击条目 = 设为选中并立即启用（校验链通过后）；「地图定位」携带点位 id 跳地图居中该点并弹"使用该点"确认；收藏星标切换；删除单条（无确认）；副标题经纬度点击复制。名称最多两行（超出省略）。
- **多选批量删除**：列表右上进入多选模式，支持全选/取消全选、删除前确认弹窗；切 Tab 自动退出多选，列表删空自动退出。
- **数据一致性**：`HomeData` 持有 `State<T>` 而非取值快照——remember 闭包捕获首帧实例后仍读到实时值（曾因值快照出现"已选点却提示请先选择"的过期读）。

## 2. 地图选点页（:feature:map）

**代码入口**：`MapScreen.kt`（装配/MapController）、`MapComponents.kt`（画布与控件）、`MapDialogs.kt`（弹窗族）、`MapScaleBar.kt`（比例尺）、`Dialogs.kt`（命名/坐标输入/反查）

- **选点交互**：屏幕中心固定十字准星，拖动即选点；底部面板实时显示中心坐标（WGS84）与"未保存"状态（与已提交点比较，1e-6 度内视为已保存）。
- **比例尺**：标题栏下方右侧，按中心纬度 + 缩放级别实时换算（墨卡托米/像素公式），显示值取 1/2/5×10ⁿ 整数；缩放级别经 `MapAdapter.onZoomChanged` 回调驱动，两地图源共用组件。
- **入场视角**：统一 zoom 17（约 200m 级）并居中目标点（选中点 / `pid` 定位点）；不设近景级别（米级坐标系换算误差近景可见）。程序化落点（`moveCamera`/回到我的位置）直接回报精确目标坐标，Finish 不回写 BD09 往返换算值。
- **经纬度输入**：±90/±180 范围校验；坐标系可选 WGS84（默认）/ BD09（自动转 WGS84）；确定后相机动画移动。
- **锁定虚拟位置**：名称弹窗（默认名走反查链）→ 确认后落历史 + 启动注入 + 提交为已保存。
- **保存 / 收藏**：各自弹窗可编辑名称；反查链 = 百度反地理编码（当前地图源）→ 系统 Geocoder → 坐标兜底；两层均失败重存同位置时保留原名称不被坐标串覆盖。**不确认不落库**。
- **退出保护**：有未保存选点时返回键/标题栏返回弹四选一（保存到历史 / 保存并收藏 / 不保存 / 取消）。
- **蓝点（真实位置）**：已同意隐私且有定位权限时显示；百度 5s 一次定位、页面离开前台即停（耗电优化）；「我的位置」按钮一键回位。
- **性能**：退出页时地图实例的 onPause/onDestroy 延迟 300ms，避开返回动画期间的 GL/JNI 同步释放掉帧。

## 3. 虚拟位置服务（:service:mock）

**代码入口**：`MockLocationService.kt`（现有 FGS/通知/watchdog）、`MockInjectionEngine.kt`（注入会话）、`MockInjectionWorker.kt`（共享串行队列）、`MockDeliveryHealth.kt`（回调新鲜度）、`TestProviders.kt`（通道管理）、`MockLocationManager.kt` / `MockRuntimeState.kt`（请求与运行状态）

- **执行与频率**：沿用 location FGS；跨 Service 实例共享一个 `HandlerThread`，配置、注册、注入、订阅、恢复和清理串行执行。范围仍为 10–100ms、默认 100ms；息屏钳制到 ≥1000ms，亮屏恢复设置值。每轮 Network/GPS/已注册 fused 使用同一目标与时间快照；实际调度间隔受调用耗时与系统调度影响。
- **provider 生命周期**：GPS/Network 注册后显式启用，必要通道失败回滚；API31+ 仅对系统已有的 framework fused 尽力注册并启用。健康检查只修复禁用或缺失状态，不做 disable→enable 翻转。停止立即取消当前会话，随后在共享队列退订并清理；所有权与会话身份过滤旧清理/旧回调对新会话的影响。
- **授权校验**：自 AppOps 查询仅 `MODE_ALLOWED` 通过；启动探测另用独立 `permission_probe`，确认它已注册并复查授权。API 未抛异常不等于授权或注入成功；探测清理的两个调用分别兜底，不覆盖授权判定。运行中低频复核自 AppOps。
- **本机投递自检**：订阅 GPS 回调，不再用 lastKnown 与目标比对。仅当前观察窗口内、时间戳递增且非未来的 mock fix 更新健康记录，按 `elapsedRealtimeNanos` 判断 10s 新鲜度，缓存/重复样本不续期。监听失败独立重试，重绑/取消后过滤旧代次回调；COARSE 下无新鲜回调只显示待验证，FINE 下才按观察窗口执行有上限恢复（先重订阅、再重注册，最多 3 次恢复动作），耗尽进入异常并提示一次。
- **条件等待与异常**：系统位置关闭时显示等待、暂停注册/注入并清零注册失败计数；位置重新开启后继续尝试。注册/授权失败每 1s 节流，连续 15 次才回滚当前运行请求并停服；普通注入异常显示异常并继续重试，必要 provider 丢失进入恢复。主线程 watchdog 每 2s 检查 worker：已死亡则重建，仍存活但超过 10s 无进展只上报异常，不另开线程与未返回的 Binder 并发操作 provider。
- **请求与状态分离**：DataStore 运行开关表示用户意图；`runtimeState` 表示当前会话的启动、等待、注入、验证、恢复、异常或停止。首页与通知展示实际状态；`INJECTING` 也只代表本机观测。启停用 Mutex、命令版本与会话身份隔离旧任务；FGS 启动失败回滚运行请求，悬浮窗失败只回滚悬浮窗设置。进程重新启动后，按保存的请求与点位尝试恢复；换点/改频率重发 intent。
- **覆盖与验证边界**：framework fused test provider 不等同于 Google Play services 的 `FusedLocationProviderClient.setMockMode/setMockLocation`，本项目未调用后者。第三方 App 是否采用模拟位置仍须逐应用验证；本轮实现不宣称已证实目标 ROM 的现场失效根因。

## 4. 悬浮窗（:service:mock）

**代码入口**：`FloatingControlService.kt`（承载服务）、`FloatingButtonView.kt`（按钮视图）

- 单图标按钮（56dp，十字准星图案），`TYPE_APPLICATION_OVERLAY` 全局显示，可拖动（范围钳制在屏幕内）。
- **长按 2 秒切换启停**：按住显示进度环，移动超 touchSlop 判定拖动并取消长按；触发经 `MockLocationManager.tryToggleFromOverlay` 统一校验，失败 Toast 原因。
- 运行请求开启且悬浮窗设置开启时存在，停止后随启停状态协调移除；服务 `START_NOT_STICKY`（进程被杀不自动复活，避免幽灵按钮）。
- 视图脱离窗口时清理挂起的长按/进度回调。

## 5. 设置页（:feature:settings）

**代码入口**：`SettingsScreen.kt`（装配）、`SettingsSections.kt`（各分区）

- **地图源**：百度 / 开源地图（OSM）；未同意隐私时选百度先引导同意。
- **注入频率**：10–100ms 刻度滑杆（步进 10ms，默认 100ms），附耗电说明与档位文案（高刷新/均衡/省电）。
- **悬浮窗按钮**：未授权时跳系统"显示在其他应用上层"授权页，返回自动完成开启（OnResumeEffect）。
- **WiFi 闪回防护**：实时显示 WLAN 与系统 Wi-Fi 扫描状态，跳转扫描设置页（缺失机型回落位置信息页）；说明"关闭扫描无需断网"。
- **隐私政策**：随时复查全文（与首启同一弹窗组件）；显示当前同意状态。
- **关于**：云游 v版本号 · 坐标系说明；开发者选项快捷跳转。

## 6. 权限与引导（:core:ui）

**代码入口**：`MockStartFlow.kt`（MockStartGate 校验闸门）、`PrivacyDialog.kt` / `PrivacySection.kt`（隐私政策）

- **统一校验链**（首页/地图/悬浮窗共用）：位置权限（FINE 或 COARSE）→ 自 AppOps 与独立 probe 注册校验 → 悬浮窗权限（按需）。失败逐项引导检查系统位置与开发者选项等设置；probe 清理异常不覆盖判定。
- **WiFi 软提醒**：启动时 WLAN 开启则 Toast 提示闪回风险（不阻断）。
- **隐私政策**：首启不可跳过（不同意则百度源不可用、强制 OSM、无蓝点）；分段展示，重点段（AI 生成声明/风险免责/使用限制）加粗加大；同意后百度 SDK 才懒初始化。

## 7. 数据存储（:core:data）

**代码入口**：`PointDao.kt` / `PointRepository.kt` / `SettingsRepository.kt`

- **Room 表 `points`**：id、name、wgsLat/wgsLng（主坐标）、bdLat/bdLng（冗余）、isFavorite、createdAt、lastUsedAt。同位置（约 11m）重存合并；批量删除空列表防御（IN () 非法 SQL）。
- **DataStore 键**：地图源、注入频率、悬浮窗开关、隐私同意、运行请求、选中点快照（名称+经纬度，防列表删除后丢失）；进程启动时按保存的请求尝试恢复服务，实际运行状态不持久化。
- 仓库层对上层屏蔽 Room 类型；`IN (:ids)` 空列表由仓库层保证非空。

## 8. 地图双源抽象（:map:api / :map:baidu / :map:osm）

**代码入口**：`map/api/MapAdapter.kt`（接口）、`BaiduMapAdapter.kt`、`OsmMapAdapter.kt`、`AppModule.kt`（工厂）

- **接口约定**：出入参一律 WGS84，各实现内部完成显示坐标系转换（百度 wgs↔bd09）；`onCenterChanged`/`onZoomChanged` 双回调驱动准星坐标与比例尺；`currentZoom`/`moveCamera`/`zoomIn`/`zoomOut`/蓝点/反地理编码/生命周期。
- **百度实现**：显示层 BD09LL；程序化动画抑制中心回调防抖动，手势起始强制复位（`REASON_GESTURE`）防标志卡死，Finish 无条件补报；反地理编码 3s 超时兜底（AK 无效/断网时回调可能不触发）。
- **OSM 实现**：WGS84 直通；瓦片缓存指向应用私有目录（免存储权限）；中心回报 120ms 防抖。
- **工厂选择**（:app）：百度源要求已同意隐私且 SDK 初始化成功，否则回退 OSM；百度 Key 缺失仅瓦片空白不影响逻辑。
- **坐标转换**（:core:common `CoordUtils`）：全国统一近似算法（Gogogo 同源）；GCJ02 层境外直通，BD09 层全球应用（百度瓦片全球 BD09 语义）；单元测试 `CoordUtilsTest` 以往返一致性 + 物理合理性兜底。

## 9. 公共基础（:core:common / :core:ui / build-logic）

- `SystemIntents`：开发者选项/位置信息/WiFi 扫描/悬浮窗授权等系统页安全跳转（ActivityNotFound 兜底）。
- `MockCheck`：校验项与 WiFi 闪回检测（含 `isScanAlwaysAvailable` 容错）。
- `MockLocationAccess`：`isAppOpAllowed` 只查询自授权状态；`isGranted` 使用独立 probe 验证注册能力，不读取位置。
- `core:ui` 组件：ConfirmDialog、EmptyState、OnResumeEffect、PrivacyDialog、MockStartGate。
- build-logic：`location.android.library(.compose)` convention 插件统一 minSdk/Java 11/Compose 开关；根项目统一 ktlint（行宽 100）与 detekt（函数 ≤40 语句）。
