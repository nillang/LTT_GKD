# archive/

被替换下来的旧实现归档（压缩包），**不参与构建**，只用于查阅与回滚。每个压缩包内附 README 说明替换原因与回滚方式。

| 压缩包 | 内容 | 归档日期 |
|---|---|---|
| `legacy-splash-2026-12-03.zip` | 旧版开屏判定（按服务实例保存开屏状态 + §5.41 空闲重入 + 文本包含匹配），被 `SplashSession` + 严格按钮文案判定取代 | 2026-12-03 |
| `legacy-engine-ocr-s4-2026-12-04.zip` | 旧跳过引擎（全树 DFS 的 RuleMatcher、多候选验证、开屏复扫）、OCR 模块（MLKit）、S4 无无障碍兜底（Shizuku UiAutomation）、新旧并存开关（SkipEngineFlags / RecoveryFlags）；被新跳过引擎与换场景恢复取代。包内为删除/修改前的原文件（git archive 自提交 576b48a） | 2026-12-04 |

## legacy-engine-ocr-s4-2026-12-04.zip

- **删除原因**：7 天诊断包显示 OCR 因无截图能力从未真正识别；S4 接管 354 次仅跳过 15 次，且换场景恢复已把断开窗口缩到约 1 秒；旧引擎试用期确认被新引擎取代。
- **回滚**：`git checkout 576b48a -- <路径>`，或解压本包覆盖对应文件；需同时恢复 `app/build.gradle.kts`（MLKit 依赖）与 `proguard-rules.pro`。
| `legacy-ui-2026-12-04.zip` | 旧设置页（6 分区）、保活体检页（KeepAliveGuideActivity）、服务健康页（ListenerHealthActivity）、设置页组件与保活提示、首页「查看/重置」按钮；被统一组件 FoxDesign、4 卡片设置页与合并后的服务状态页取代 | 2026-12-04 |
