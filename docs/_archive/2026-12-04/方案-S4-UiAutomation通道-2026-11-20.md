# 方案-S4 UiAutomation 兜底通道（独立任务）-2026-11-20

> 状态：**已实现并提交 `5c16b9f`（2026-11-20）**。通道绑定、事件回传、快照、交还与进程泄漏自愈已真机验证；真实开屏广告跳过待专项验收。前置：`41aaafa fix(稳定性): 空窗治理与审查 P0 批量修复`。
> 性质：独立任务。S4 默认关闭，绝不改变现有无障碍主链路的默认行为。
> 实现与验证结果见 §七；剩余验收项见 §7.3。

---

## 一、为什么做

无障碍服务被 vivo 日均移除数十次，S0 把"发现→修复"压到毫秒级，但仍有 7~50 秒空窗（敏感场景门控、系统绑定延迟）。UiAutomation 不受 `enabled_accessibility_services` 约束，可在掉绑期间接管事件与点击，是唯一能"跳出启用列表"的通道。

## 二、可行性探针（2026-11-20，vivo V2618A / Android 17 / SDK 37）

做法：PC 侧编译一个纯 Java 探针 → d8 成 dex → `adb push` → shell uid 下 `app_process` 运行。**不改应用代码**。

```
uid=2000
UiAutomation ctor OK
connect OK (DONT_SUPPRESS)
listener registered
serviceInfo set: eventTypes=2080
rootInActiveWindow=... packageName: com.ltt.gkd ...
rootPackage=com.ltt.gkd
EVENT type=32  pkg=com.android.systemui   (TYPE_WINDOW_CONTENT_CHANGED)
EVENT type=2048 pkg=com.android.systemui  (TYPE_WINDOW_STATE_CHANGED)
disconnect OK
```

结论：
1. shell uid 进程可构造并连接 UiAutomation，**不需要 hidden API bypass**（构造器在 Android 17 上是 public，仅参数类型 @hide，反射可用）。
2. 事件流真实到达，`getRootInActiveWindow` 返回可用节点树。
3. **关键常量**：`FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES = 0x1`；`0x2` 是 `FLAG_DONT_USE_ACCESSIBILITY`（用错会"连接成功但拿不到无障碍事件"，探针已实证）。
4. Android 17 的构造器签名是 `UiAutomation(Looper, IUiAutomationConnection)` / `(Context, IUiAutomationConnection)`；旧版本是 `UiAutomation(IAccessibilityServiceClient)`，需按运行时探测分支。
5. `UiAutomationConnection` 仍是公共无参构造，`connect(IAccessibilityServiceClient, int)`。

## 三、架构选型

不能把 shell 进程里的 `AccessibilityNodeInfo` 直接交给 app 进程使用（节点方法依赖发起进程的 AccessibilityInteractionClient 连接）。两个可选方案：

| 方案 | 做法 | 评价 |
|------|------|------|
| A. 决策前移 | 把 RuleEngine/RuleMatcher/SkipOrchestrator 搬进 UserService，匹配与点击都在 shell 进程内完成 | 规则要跨进程下发、统计/日志要回传，改动面最大；与现有"app 侧单一数据源"冲突 |
| **B. 快照 RPC（选用）** | shell 进程返回扁平节点快照 + 提供 `click(x,y)`；app 侧在快照上跑现有匹配逻辑 | 与项目已有的纯逻辑抽取（SkipOrchestrator / GestureBounds / AdSignalDetector）一致，规则/统计/日志完全不动 |

快照模型（首批字段，够现有护栏用）：
`text / contentDescription / className / viewIdResName / bounds(Rect) / clickable / enabled / visible / indexInParent / parentIndex`
另附：`pkg / className / screenWidth / screenHeight / timestampElapsed`。

app 侧新增一个 `SnapshotRuleMatcher`（或把 `RuleMatcher` 的文本/边界护栏抽成纯函数复用），保持 `textMatches`、`GestureBounds.tooLarge`、单字符精确等既有护栏语义。

## 四、任务拆解

### 阶段 1：特权侧（shell 进程）✅ 已完成
- AIDL：`IUiAutomationService`（`start(callback)` / `stop()` / `snapshot()` / `click(x,y)` / `isConnected()`）。
- `AutomationServiceImpl`（Shizuku UserService，`daemon(false)`，常驻直到 stop）：
  - 版本分支反射构造 UiAutomation + UiAutomationConnection；
  - `connect(0x1)`；`setServiceInfo`（WINDOW_STATE_CHANGED | WINDOW_CONTENT_CHANGED）；
  - 事件只回传 `(pkg, cls, eventType, elapsedRealtime)`，不做匹配；
  - `snapshot()` 遍历 `rootInActiveWindow`（深度/节点数上限，防 IPC 过大）；
  - `click(x,y)` 用 `injectInputEvent(MotionEvent down/up)`；
  - binder 死亡 / `stop()` 时 `disconnect()`。
- 独立于现有 `ShellServiceImpl`（后者仍是"执行一条命令就自杀"）。

### 阶段 2：app 侧桥接 ✅ 已完成
- `AutomationBridge`：绑定/解绑 UserService、事件转 `WindowEventProcessor.handle(pkg, cls, fromWindowState)`、掉线重连。
- `WindowEventProcessor` 增加一个"事件来源"参数（a11y / automation），只影响节点获取与点击实现，决策逻辑不变。
- 节点源抽象：`NodeSource`（`snapshot()` / `click(x,y)`），a11y 实现包装现有 `service.rootInActiveWindow`，automation 实现走 RPC。

### 阶段 3：编排与开关 ✅ 已完成
- 仅在 `SkipAccessibilityService.instance == null` 且 Shizuku 可用时接管；a11y 恢复后立即交还（避免双通道重复点击）。
- 默认关闭，设置页提供"实验：无无障碍兜底"开关；日志 `event=automation_{bind|unbind|event|snapshot|click}`。
- Shizuku binder 死亡 → 立即解绑并回退告警路径。

## 五、风险与回退

| 风险 | 处置 |
|------|------|
| `connect` 抑制现有无障碍 | 必须传 `0x1`；探针已实证该 flag 下事件可用且不抑制（连接期间小狐无障碍仍在连） |
| 双通道重复点击 | 编排层互斥：automation 仅在 a11y 未连接时启用；a11y 一恢复立即 stop |
| 快照 IPC 过大/过慢 | 节点数上限（如 1200）+ 深度上限（如 40）+ 只保留可见节点；实测单次应 < 10ms |
| 旧系统构造器差异 | 运行时按签名探测：优先 `(Looper, IUiAutomationConnection)`，回退 `(IAccessibilityServiceClient)` |
| Shizuku 重启后失效 | `Shizuku.addBinderReceivedListener/DeadListener`；不可用即回退，不静默 |
| 商店政策 | UiAutomation 属测试框架能力，若上架需产品决策；本轮仅本地分发形态考虑 |

## 六、验收标准

1. 关闭无障碍（模拟场景 B）后，automation 通道在 1 秒内接管，开屏广告仍能跳过。
2. 无障碍恢复后 1 秒内交还，日志无重复点击（同一开屏 `skippedThisLaunch` 只成功一次）。
3. S4 关闭时，行为与当前版本逐字节一致（开关默认 false）。
4. 单测：快照匹配纯逻辑覆盖现有 `RuleMatcherTest` 的等价用例；真机：连续 20 次开屏无漏跳/误点。

---

## 七、实现结果（2026-11-20）

### 7.1 与方案的差异

| 方案项 | 实际实现 | 原因 |
|--------|----------|------|
| `WindowEventProcessor` 增加事件来源参数 | **不改**主链路，新增独立 `AutomationSkipController` | a11y 掉绑时 `SkipAccessibilityService.instance == null`，原处理器不可用；独立控制器保证主链路零回归 |
| 节点源抽象 `NodeSource` | app 侧快照模型 `AutomationSnapshot`/`AutomationNode` + `SnapshotMatcher` | 只在 automation 通道内使用，不需要为 a11y 路径引入抽象 |
| 快照匹配复用护栏 | 抽出 `TextMatchGuard`（`RuleMatcher` 同步委托）、复用 `SkipOrchestrator`、`GestureBounds`；系统 UI 清单抽到 `SkipOrchestrator.isSystemUi` | 两条通道判定语义一致，避免双份维护 |
| 事件回调 | `UiAutomation.setOnAccessibilityEventListener` | 公共 API；无需自实现 `IAccessibilityServiceClient` |
| 快照序列化 | Moshi（`AutomationSnapshotJsonAdapter`，已注册到 `GeneratedAdaptersFactory`） | 与项目现有 JSON 体系一致 |

### 7.2 真机验证（vivo V2618A / Android 17 / SDK 37）

已验证通过：

- `event=automation_service_start ok=true` → `automation_bind ok=true` → `automation_activate` → `automation_takeover reason=a11y_down`；
- `event=automation_first_event pkg=com.android.systemui type=2048`：事件真实到达 app；
- `event=automation_first_snapshot pkg=com.android.packageinstaller nodes=17 size=1440x3200`：快照 RPC + JSON 解码 + 屏幕尺寸均正常；
- a11y 恢复：`automation_deactivate` → `automation_service_stop` → `automation_unbind` → `automation_disconnected`，交还成功；
- 单测：`SnapshotMatcherTest`（13 例，覆盖 TEXT/DESC/ID/OCR/护栏/多候选）与 `AutomationSnapshotJsonTest`（JSON 往返）全部通过。

真机暴露并已修复的问题：

1. **构造器参数类型**：Android 17 是 `(Looper, IUiAutomationConnection)`，第二个参数是**接口**，不是 `UiAutomationConnection` 实现类。改为遍历 `declaredConstructors` + `isInstance` 探测，兼容 `(Context, ...)` 变体。
2. **监听注册时机**：`setOnAccessibilityEventListener` 内部 `throwIfNotConnectedLocked`，必须 `connect` 之后再注册。
3. **连接注册泄漏**：`Shizuku.unbindUserService(remove=true)` 在 vivo 上不回收 `daemon(false)` 进程；残留进程一直占着 UiAutomation 注册，下次连接报 `IllegalStateException: UiAutomationService ... already registered!`。
   处置：
   - 客户端解绑前先调 `stop()`（disconnect + 主动退出）；
   - UserService 监听客户端 binder 死亡，客户端进程死亡时自动 disconnect + 退出；
   - `start` 失败且检测到 `already registered` 时，清理其它 `:automation` 残留进程并重试一次（真机实测 `清理历史泄漏进程 count=1，重试连接 ok=true`）。
4. **启动失败残留**：`start` 失败后 500ms 主动自杀，避免重试循环每次多一个特权进程。

### 7.3 尚未完成

- **真实开屏广告的 automation 跳过**尚未取得真机证据：vivo 的 S0 自愈会在 7~15 秒内恢复无障碍，且安装/系统设置页会抢占前台，测试窗口内未能稳定让目标应用的开屏广告处于 automation 通道下。点击路径已由探针（`injectInputEvent`）与单测覆盖，但建议后续在关闭 S0 自愈的测试构建上补一次"连续 20 次开屏"验收。
- 因此本轮合并后仍保持**默认关闭**，不改变任何现有默认行为；开启后若点击路径存在边界问题，可随时在设置页关闭并回退到原告警路径。

### 7.4 开关与日志

- 设置 → 后台保活 → "无无障碍兜底（实验）"，默认关闭；开启时若 Shizuku 已运行未授权，会拉起一次授权框。
- 关键日志：`event=automation_bind|activate|first_event|first_snapshot|skip|yield|deactivate|unbind|shizuku_dead`、`automation 命中规则 ...`。

