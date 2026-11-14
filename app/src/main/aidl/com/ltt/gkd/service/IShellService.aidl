// Shizuku UserService 壳命令接口（§10.6 P2-3）
// 本接口的实现跑在 Shizuku 服务进程（shell 身份），可执行普通 App 无权限的系统命令
package com.ltt.gkd.service; // 接口包：与实现类同包（Shizuku 要求 AIDL 与实现类可定位）

interface IShellService { // 壳命令执行接口
    // 执行单条 shell 命令并返回退出码（0=成功）
    int exec(String command); // 命令执行方法
}
