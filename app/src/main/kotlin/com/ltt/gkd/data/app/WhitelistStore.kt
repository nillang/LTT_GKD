package com.ltt.gkd.data.app

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.ltt.gkd.util.Logger
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * 全局 DataStore 委托（文件级别，整个应用共享一个实例）。
 * 必须定义在顶层，不能放在类内部——否则每次实例化 WhitelistStore
 * 都会创建新的 dataStore 属性，导致 "multiple DataStores active for the same file" 崩溃。
 */
private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "whitelist")  // 顶层 DataStore 委托，名为 "whitelist"

/**
 * 应用白名单存储：持久化"跳过广告时需排除的包名集合"。
 *
 * 设计：
 * - 白名单表示"不对该应用执行跳广告操作"（与李跳跳"默认关闭=白名单"语义一致）
 * - DataStore 持久化 Set<String>；首次安装时只自动保护关键界面应用（§5.62）
 * - 暴露 [whitelist] StateFlow，供 UI 和无障碍服务订阅
 * - 内存 HashSet 缓存保证 O(1) 查询，service 无需每次读 DataStore
 *
 * §5.62 白名单口径变更（v2）：
 * - v1 每次启动把所有 FLAG_SYSTEM 应用并入白名单（vivo 实测 416 个），
 *   连带把系统商城、主题等自带开屏广告的应用也永久排除，用户手动移除后
 *   下次启动还会被重新加回（实测：vivo 商城/主题开屏广告 100% 漏跳）。
 * - v2 只自动保护 [DEFAULT_KEY_APPS] 命中的关键界面（桌面/设置/权限/开机向导/输入法等），
 *   其余系统应用与三方应用一样参与跳过；初始化只做一次，尊重用户手动增删。
 */
class WhitelistStore(private val context: Context) {  // 白名单存储类

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)  // 内部协程作用域，IO 线程 + SupervisorJob

    /** 当前白名单（包名集合）。StateFlow 保证订阅者始终拿到最新值。 */
    val whitelist: StateFlow<Set<String>> = context.dataStore.data  // 从 DataStore 数据 Flow 开始
        .map { it[KEY_WHITELIST] ?: emptySet() }  // 取白名单集合，缺失则空集合
        .stateIn(scope, kotlinx.coroutines.flow.SharingStarted.Eagerly, emptySet())  // 转为热流 StateFlow，立即启动，初始值空集合

    /** 内存快照（非协程场景快速查询，service 事件处理用）。 */
    @Volatile  // 标记 volatile 保证多线程可见
    private var cache: Set<String> = emptySet()  // 内存缓存快照

    init {  // 初始化块
        // 订阅 Flow 同步缓存
        scope.launch {  // 启动协程
            whitelist.collect { cache = it }  // 订阅 StateFlow，最新值同步到内存缓存
        }
        // §5.62：默认白名单只在首次安装/版本升级时初始化一次，之后尊重用户手动增删
        scope.launch { ensureDefaults() }  // 启动协程执行默认白名单初始化（含 v1→v2 迁移）
    }

    /**
     * 判断某包名是否在白名单内（O(1)，供无障碍服务高频调用）。
     *
     * @param packageName 待检测的包名
     * @return 在白名单内返回 true
     */
    fun isWhitelisted(packageName: String): Boolean = cache.contains(packageName)  // 直接查内存缓存

    /**
     * 是否为默认保护的关键界面（§5.63）。
     *
     * 供打开记录页过滤：设置/桌面/权限弹窗等"设计上永不参与跳过"的应用，
     * 不应在记录页提供"加入跳过"入口（会产生误导性操作）。
     *
     * @param packageName 待判定包名
     * @return 命中 [DEFAULT_KEY_APPS] 返回 true
     */
    fun isCriticalInterface(packageName: String): Boolean = isCriticalPackage(packageName)  // 委托纯函数判定

    /**
     * 添加到白名单。
     *
     * @param packageName 待添加的包名，空字符串忽略
     */
    suspend fun add(packageName: String) {  // 添加到白名单方法
        if (packageName.isEmpty()) return  // 包名为空直接返回
        context.dataStore.edit { prefs ->  // 编辑 DataStore
            val set = prefs[KEY_WHITELIST]?.toMutableSet() ?: mutableSetOf()  // 取现有集合或新建
            if (set.add(packageName)) prefs[KEY_WHITELIST] = set  // 添加成功则写回
        }
    }

    /**
     * 从白名单移除。
     *
     * @param packageName 待移除的包名
     */
    suspend fun remove(packageName: String) {  // 从白名单移除方法
        context.dataStore.edit { prefs ->  // 编辑 DataStore
            val set = prefs[KEY_WHITELIST]?.toMutableSet() ?: mutableSetOf()  // 取现有集合或新建
            if (set.remove(packageName)) prefs[KEY_WHITELIST] = set  // 移除成功则写回
        }
    }

    /**
     * 批量切换：加入或移除。
     *
     * @param packageName 目标包名
     * @param whitelist true 表示加入白名单，false 表示移除
     */
    suspend fun toggle(packageName: String, whitelist: Boolean) {  // 切换白名单状态方法
        if (whitelist) add(packageName) else remove(packageName)  // 按参数分发到 add/remove
    }

    /**
     * 清空白名单（恢复到仅关键界面应用）。
     *
     * 调用后 DataStore 中白名单键与口径版本被移除，随后调用 [ensureDefaults] 重新填充默认值。
     */
    suspend fun reset() {  // 清空白名单方法
        context.dataStore.edit {  // 编辑 DataStore
            it.remove(KEY_WHITELIST)  // 移除白名单键
            it.remove(KEY_DEFAULTS_VERSION)  // 重置口径版本，使默认值重新初始化（§5.62）
        }
        ensureDefaults()  // 重新初始化默认应用
    }

    /**
     * 初始化默认白名单（仅首次安装或口径升级时执行一次）。
     *
     * 通过遍历 PackageManager 已安装列表，把包名命中 [DEFAULT_KEY_APPS]
     * 的关键界面应用加入白名单；不再整体收纳 FLAG_SYSTEM 系统应用（§5.62）。
     *
     * 迁移语义（v1 → v2）：旧版本自动加入的非关键系统应用会被剔除，
     * 用户手动加入的非系统应用与关键界面应用保留。迁移后写入口径版本，
     * 后续启动不再改动白名单，避免覆盖用户手动移除。
     */
    private suspend fun ensureDefaults() {  // 初始化默认白名单（含迁移）
        runCatching {  // 捕获异常
            val pm: PackageManager = context.packageManager  // 取 PackageManager
            val flags = PackageManager.GET_META_DATA  // 查询标志
            val raw = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {  // Android 13+ 分支
                pm.getInstalledApplications(PackageManager.ApplicationInfoFlags.of(flags.toLong()))  // 新 API
            } else {  // 旧版本分支
                @Suppress("DEPRECATION")  // 抑制旧 API 弃用警告
                pm.getInstalledApplications(flags)  // 旧 API
            }
            val installed = raw.map { it.packageName }  // 已安装包名（含系统应用）
            val systemPkgs = raw.filter { info ->  // 系统应用集合（迁移时识别旧版自动加入项）
                (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0 ||  // 系统应用
                    (info.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0  // 更新过的系统应用
            }.map { it.packageName }.toSet()  // 取包名集合
            context.dataStore.edit { prefs ->  // 编辑 DataStore
                val version = prefs[KEY_DEFAULTS_VERSION] ?: 0  // 已初始化口径版本（0=从未初始化）
                if (version >= DEFAULTS_VERSION) return@edit  // 已是最新口径，尊重用户当前白名单
                val existing = prefs[KEY_WHITELIST] ?: emptySet()  // 现有白名单
                val migrated = mergeDefaults(existing, installed, systemPkgs)  // 迁移 + 合并默认值
                prefs[KEY_WHITELIST] = migrated  // 写回迁移结果
                prefs[KEY_DEFAULTS_VERSION] = DEFAULTS_VERSION  // 记录口径版本
                Logger.i("白名单初始化 v$DEFAULTS_VERSION：共 ${migrated.size} 条，其中关键界面 ${defaultPackages(installed).size} 个")
            }
        }.onFailure { Logger.w("默认白名单初始化失败", it) }  // 异常输出警告
    }

    companion object {  // 静态常量
        /** DataStore 中白名单集合的键名。 */
        private val KEY_WHITELIST = stringSetPreferencesKey("whitelist_set")  // 白名单集合键

        /** DataStore 中默认白名单口径版本键（§5.62）。 */
        private val KEY_DEFAULTS_VERSION = intPreferencesKey("defaults_version")  // 口径版本键

        /** 当前默认白名单口径版本：1=整包收纳系统应用，2=仅关键界面应用。 */
        internal const val DEFAULTS_VERSION = 2  // 当前口径版本

        /**
         * 关键界面应用包名（前缀语义：精确相等或以 `前缀.` 开头）。
         *
         * 这些界面永不参与跳广告：要么是系统 UI 骨架（桌面/最近任务/系统 UI 插件），
         * 要么带"跳过"类按钮的引导/授权流程（开机向导/权限弹窗），误点会打断用户。
         * 注意：系统商城、主题、浏览器等内容型系统应用不在此列——它们自带开屏广告，需要处理。
         */
        private val DEFAULT_KEY_APPS = listOf(  // 关键默认应用包名前缀列表
            "com.android.settings",        // 设置
            "com.android.contacts",        // 通讯录
            "com.android.dialer",          // 电话
            "com.android.mms",             // 短信
            "com.android.incallui",        // 通话界面
            "com.android.gallery",         // 相册（AOSP）
            "com.android.camera",          // 相机
            "com.android.browser",         // 浏览器（AOSP）
            "com.android.documentsui",     // 文件管理
            "com.android.desktopclock",    // 时钟
            "com.android.calendar",        // 日历
            "com.android.launcher",        // 启动器
            "com.android.systemui",        // 系统UI
            "com.android.permissioncontroller", // 权限授权弹窗
            "com.google.android.apps.maps", // 地图
            "com.google.android.apps.messaging", // Google 短信
            // ---- vivo OriginOS 关键界面（§5.62：系统应用不再整体收纳，逐项列出必须保护的） ----
            "com.bbk.launcher2",           // vivo 桌面
            "com.vivo.recents",            // 最近任务
            "com.vivo.systemuiplugin",     // 系统 UI 插件（状态栏/控制中心）
            "com.vivo.permissionmanager",  // 权限管理弹窗
            "com.vivo.setupwizard",        // 开机向导（含"跳过"按钮）
            "com.vivo.faceui",             // 人脸解锁界面
            "com.vivo.faceunlock",         // 人脸解锁服务
            "com.vivo.fingerprintui",      // 指纹识别界面
            "com.vivo.safecenter",         // i管家（清理/加速）
            "com.vivo.pem",                // 电源管理
            "com.vivo.abe",                // 系统服务
            "com.vivo.upslide",            // 上滑手势引导
            "com.vivo.ai.ime",             // 输入法（前缀覆盖 com.vivo.ai.ime.nex）
        )

        /**
         * 已安装应用中的关键界面子集。
         *
         * @param installed 设备已安装包名
         * @return 命中 [DEFAULT_KEY_APPS] 的包名集合
         */
        internal fun defaultPackages(installed: Collection<String>): Set<String> =
            installed.filterTo(mutableSetOf()) { pkg -> isCriticalPackage(pkg) }  // 逐个匹配关键前缀

        /**
         * 单包名是否命中关键界面清单（纯函数，便于 JVM 单测）。
         *
         * @param pkg 待判定包名
         * @return 精确相等或以 `关键前缀.` 开头返回 true
         */
        internal fun isCriticalPackage(pkg: String): Boolean =
            DEFAULT_KEY_APPS.any { pkg == it || pkg.startsWith("$it.") }  // 精确或子包前缀

        /**
         * 计算迁移后的白名单（纯函数，便于 JVM 单测）。
         *
         * - 剔除"旧版自动加入、但不在关键界面内"的系统应用（vivo 商城/主题等由此重新参与跳过）
         * - 保留用户手动加入的三方应用
         * - 并入本次安装可见的关键界面应用
         *
         * @param existing 迁移前白名单
         * @param installed 设备已安装包名
         * @param systemPkgs 系统应用包名集合（用于识别旧版自动加入项）
         * @return 迁移后的白名单集合
         */
        internal fun mergeDefaults(
            existing: Set<String>,
            installed: Collection<String>,
            systemPkgs: Set<String>
        ): Set<String> {
            val critical = defaultPackages(installed)  // 本次需保护的关键界面
            val kept = existing.filterTo(mutableSetOf()) { pkg ->  // 保留非系统应用 + 关键界面
                pkg !in systemPkgs || pkg in critical  // 旧版自动加入的非关键系统应用被剔除
            }
            kept += critical  // 并入关键界面（幂等）
            return kept  // 返回迁移结果
        }
    }
}
