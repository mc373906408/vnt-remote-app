# Agent Note: 安卓配置异步写盘

Status: implemented

## Problem

配置保存由界面操作触发，同步 commit 会等待磁盘写入。用户明确选择异步保存，不再要求保存方法返回时确认配置已写入磁盘；原有提交结果检查和 UseKtx 例外需要一起调整。

## Decision

SecureStore.save 使用 AndroidX Core KTX 的 edit 默认行为，通过 SharedPreferences.Editor.apply 立即更新进程内配置并异步写盘。保存后立即读取仍获得新值，保存方法返回只表示密文已提交给 SharedPreferences，不提供后台写盘失败通知。

加密在提交前完成，沿用 Android Keystore、AES/GCM 和原配置格式；加密或密钥访问异常仍按原调用路径传播。移除只为保留 commit 返回值设置的 UseKtx 豁免，开发文档同步说明新的保存语义。

## 关联笔记审计

检索活跃笔记中的 SecureStore、commit、UseKtx、配置和加密：[安卓构建警告](../bug-fix/2026-12-13-android-build-warnings.md)部分重叠，本篇替代其中同步提交及 lint 例外的决定，它继续持有备份排除、窗口边界及构建警告修复。[安卓 0.2.0 适配](../feature/2026-12-12-android-0.2.0.md)只涉及连接配置内容、协议与打包，与本次写盘机制无关，无需改写。没有对应的活跃提案或被拒方案。

## Alternatives considered

- 保留同步 commit 能立即确认持久化结果，但会让界面保存操作等待写盘，不符合本次异步保存选择。
- 将 commit 放入后台队列并回传结果，可以同时异步执行和报告写盘失败，但需要增加队列、状态与回调契约；当前不要求保存结果确认，采用系统提供的 apply。

## Testing

保存路径使用 KTX edit 默认的 apply，没有同步 commit 或 UseKtx 豁免。运行 `:app:assembleDebug :app:testDebugUnitTest :app:assembleDebugAndroidTest :app:lintDebug -Pvnt.splitApks=true` 通过，23 项 Kotlin 单测通过，lint 报告为 No issues found，继续开启 warningsAsErrors。

Android 36 / x86_64 / 16 KB 页大小模拟器运行既有加密配置测试及 EditorInstrumentedTest，共 4 项通过（10.81 秒），验证中文配置立即解密读取、SharedPreferences 中不含明文密码，以及设备和网络配置保存。测试没有验证磁盘失败反馈，也不能把同进程内立即读回当作持久化完成证据。

两个架构的 APK 均通过 JNI 导出、MediaCodec 链接、ELF/APK 16 KB 对齐与签名验证，交付目录为 build/delivery/0.2.0。复用已有 Rust 产物，本次没有更改或重新运行原生协议及媒体测试。

构建与回归日志为 build/tools/warnings/async-settings-gradle-final.log 和 async-settings-instrumentation.log。首轮构建使用了本机未安装平台的默认 SDK 路径，失败记录保留在 async-settings-gradle.log；改用前次构建的已安装 SDK 后完成验证。

## Consequences

保存调用不再主动等待 commit，调用方仍能立即读取新配置，加密格式与原有数据兼容。apply 不报告磁盘写入失败，保存返回也不保证已持久化。系统在组件生命周期切换时可能等待未完成的写盘；加密和密钥访问仍在调用线程执行。若产品后续要求可靠的持久化确认，应重新评估后台提交与结果反馈。
