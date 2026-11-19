package com.ltt.gkd.service

/**
 * Shizuku UserService 实现类（§10.6 P2-3）。
 *
 * 本类由 Shizuku 以 shell 身份实例化并运行在 Shizuku 服务进程中（非小狐进程），
 * 因此拥有 shell 级权限——可执行 pm grant / settings put 等普通 App 无权的命令。
 *
 * 设计约束（Shizuku UserService 规范）：
 * 1. 必须有无参构造（Shizuku 通过反射实例化）；
 * 2. 实现必须极简——运行在特权进程，任何异常/资源泄漏代价高；
 * 3. 不持有任何 Android UI/Context 依赖。
 */
class ShellServiceImpl : IShellService.Stub() { // 壳命令服务实现（跑在 Shizuku 进程）

    override fun exec(command: String): Int { // 执行命令并返回退出码
        val code = runCatching { // 全程护栏：特权进程绝不能被异常打崩
            val process = ProcessBuilder("sh", "-c", command) // 构造 shell 命令
                .redirectErrorStream(true) // 合并标准错误（防缓冲区写满阻塞）
                .start() // 启动进程
            // 必须读完输出再 waitFor：子进程输出缓冲区满时 process.waitFor() 会永久挂起
            process.inputStream.use { it.readBytes() } // 读完丢弃（只要退出码）
            val exit = process.waitFor() // 等待退出
            process.destroy() // 释放资源
            exit // 返回退出码
        }.getOrDefault(-1) // 异常按非 0 退出码处理（调用方按失败处理）
        // vivo 实测：客户端 unbindUserService(remove=true) 与 daemon(false) 都不会回收本进程，
        // 每次绑定都会残留一个 ~200MB 的 :shell 特权进程。延迟 200ms（等 binder 回包送达客户端）
        // 后自杀，保证"用完即走"。
        Thread {
            runCatching { Thread.sleep(200L) }
            android.os.Process.killProcess(android.os.Process.myPid())
        }.start()
        return code // 返回退出码
    }
}
