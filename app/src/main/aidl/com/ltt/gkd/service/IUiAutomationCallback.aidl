// S4：特权侧 UiAutomation 事件回调（跑在 Shizuku UserService，shell 身份）
// oneway：事件只回传包名/类名/类型/时间戳，不阻塞特权进程的无障碍事件分发线程
package com.ltt.gkd.service;

oneway interface IUiAutomationCallback {
    void onEvent(String pkg, String cls, int eventType, long elapsedRealtime);
}
