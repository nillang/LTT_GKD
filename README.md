# 小狐（LTT GKD）— 私有项目

Android 无障碍自动跳过开屏广告的个人项目，仅自用与私下分发。**不是开源项目，不提供任何许可证**；未经作者允许不得再分发、商用或公开源码。

## 功能概览

- 开屏广告跳过：开屏 6 秒窗口内快速查找"跳过"文案、四角倒计时与描述/ID 按钮，安全闸 + 点击复核（不做 OCR）
- 无障碍被系统移除后自动恢复：换到非敏感应用即写回（需 WRITE_SECURE_SETTINGS），自动学习会移除无障碍的场景
- 通知管理：按推送分类、渠道名、标准分类与关键词静默营销通知，验证码/取件码/来电强制放行（需通知使用权）
- 订阅规则（Gist / HTTPS 直链），支持多源与定时更新
- 跳过历史、应用打开记录、诊断日志与诊断包导出

## 构建

```bash
./gradlew assembleDebug        # 调试包
./gradlew assembleRelease      # 发布包
./gradlew testDebugUnitTest    # 单元测试
./gradlew lintDebug            # 静态检查
```

环境：JDK 17、Android SDK Platform 35（`compileSdk = 35`，`targetSdk = 35`，`minSdk = 26`）。

### 版本号与构建身份

- `versionCode = yyMMdd * 100 + seq`，`versionName = 1.0.0.<versionCode>`
- `seq`：CI 传 `BUILD_SEQ`（已对 run number 取模到 0..99），本地取 `git rev-list --count HEAD`
- `BuildConfig.BUILD_GIT_SHA / BUILD_GIT_DIRTY / BUILD_SOURCE_HASH / BUILD_DATE / BUILD_SEQ` 写入 APK，并在启动日志打印 `build identity ...`
- 序号越界（不在 0..99）时 `app/build.gradle.kts` 的 `require(rawBuildSeq in 0..99)` 直接拒绝构建，避免 versionCode 回绕；本地提交数满 100 后可显式传 `BUILD_SEQ` 覆盖

### 签名

`keystore.properties`（本地文件，已 gitignore）字段：

```properties
storeFile=keystore/release.jks
storePassword=...
keyAlias=...
keyPassword=...
```

缺失时 release 构建**直接失败**（`packageRelease` 前置校验抛错），不再回退 debug 签名，杜绝「debug 签名的正式包」流出。CI 侧现场生成一次性临时密钥（不入库）用于冒烟，其产物同样不可作为正式发布包。

## 权限说明

| 权限 | 用途 |
|---|---|
| `BIND_ACCESSIBILITY_SERVICE`（服务声明） | 控件树读取与点击跳过 |
| `POST_NOTIFICATIONS` | 跳过通知、掉线告警、前台保活通知 |
| `FOREGROUND_SERVICE` / `FOREGROUND_SERVICE_SPECIAL_USE` | 保活前台服务（仅双服务不健康时运行） |
| `RECEIVE_BOOT_COMPLETED` | 重启后恢复保活 |
| `INTERNET` / `ACCESS_NETWORK_STATE` | 订阅规则、Gist 上传 |
| `QUERY_ALL_PACKAGES` | 应用列表/白名单展示、桌面与系统浮层判定（非应用商店分发，自用） |
| `PACKAGE_USAGE_STATS` | 判断前台应用（敏感场景门控、换场景即恢复；需用户在系统设置授予） |
| `WRITE_SECURE_SETTINGS` | 无障碍被系统移除后写回启用列表（只能经 adb 或 Shizuku 一次性授予） |
| `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` | 引导加入电池白名单（不静默修改） |

Shizuku 只用于一次性 `pm grant WRITE_SECURE_SETTINGS`，不常驻特权进程。

## 数据与隐私

- 所有规则、设置、通知模式、历史记录均存于应用私有目录（`filesDir` / DataStore），不上传
- GitHub Token 使用 Android Keystore AES-GCM 加密；加密不可用时**拒绝落盘明文**
- 网络请求仅允许 HTTPS（`network_security_config` + `usesCleartextTraffic=false`）
- 诊断包仅在本机生成，由用户手动导出

## 已知限制

- 仅支持竖屏（跳过场景以竖屏为主，横屏适配不在范围内）；仅提供简体中文，不含多语言
- 无法保证 `NotificationListenerService` 永不被系统解绑；掉线后依靠重绑退避 + 告警通知 + 一键重绑
- ColorOS / OriginOS 等 OEM 的后台管控需要用户在系统设置中手动加白；vivo i管家会在设置与支付界面移除未知无障碍应用，离开后自动恢复
- 仅 vivo 机型实测，其他品牌待实机验证（检查清单见 docs）
- 订阅规则禁止 `BACK` 动作；远程正则通过静态 ReDoS 检查
