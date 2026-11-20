// S4：UiAutomation 兜底通道（Shizuku UserService，常驻直到 stop）
// 与 IShellService（执行一条命令即自杀）相互独立，避免影响既有特权命令通道。
package com.ltt.gkd.service;

import com.ltt.gkd.service.IUiAutomationCallback;

interface IUiAutomationService {
    // 建立 UiAutomation 连接并注册事件回调；true=已连接
    boolean start(IUiAutomationCallback callback);
    // 断开 UiAutomation（不结束进程，结束由客户端 unbind(remove=true) 负责）
    void stop();
    // 当前是否已连接
    boolean isConnected();
    // 取当前活动窗口的扁平节点快照（JSON；null=未连接/无窗口）
    String snapshot();
    // 按快照下标点击节点（优先 ACTION_CLICK，回退坐标注入）
    boolean clickNode(int index);
    // 坐标注入点击（MotionEvent down/up）
    boolean tap(int x, int y);
    // 注入返回键（弹窗型广告）
    boolean back();
}
