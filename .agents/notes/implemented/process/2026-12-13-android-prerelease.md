# Agent Note: 安卓与桌面同步预发布

Status: implemented

## Problem

安卓打包流程为所有版本标签创建普通 Release。桌面与安卓同步发布 Beta 6 时，这会让预发布进入正式更新渠道。桌面下载表按完整标签查找安卓附件，应用版本、发布标签和 Rust 核心也需要能相互核对。

## Decision

两个仓库使用相同的 `v0.2.0-beta.6` 标签。安卓 `versionCode` 递增至 3，直接编译桌面标签中已包含两项原生修复的核心，不再向检出的源码应用补丁。保留手动指定核心的入口，构建记录写入实际提交。上传前从两个 ABI 的 APK 读取 `versionName` 并与标签比较。创建和重跑预发布时使用 `--prerelease --latest=false`，不影响正式版的发布流程。

## 关联笔记审计

检索安卓活跃笔记中的版本、补丁与发布约束。[安卓 0.2.0 适配](../feature/2026-12-12-android-0.2.0.md)和[安卓构建警告](../bug-fix/2026-12-13-android-build-warnings.md)部分重叠，保留各自的行为和验证依据，同步更新核心来源。[安卓配置异步写盘](../simplification/2026-12-12-android-async-settings.md)与发布渠道无关。没有待取代的提案。

## Alternatives considered

- 先按正式版发布再人工改成预发布可以复用原工作流，但两次操作之间正式版用户可能收到 Beta 更新。
- 继续使用 Beta 5 加补丁能重现本地联调结果，但桌面 Beta 6 已包含两项修改，重复维护源码副本会增加后续发布的核对成本。

## Testing

桌面标签指向 `a11e59f4ecc8fbe8307827300171aa9d7698741f`。两个旧补丁在该提交的反向检查通过。使用该核心构建的两个 Debug APK 均为 `0.2.0-beta.6`，版本号 3，JNI、MediaCodec 链接和 16 KB 对齐检查通过。Gradle 9.9.4 单测 23 项通过，lint 无问题；集成测试 APK 亦通过编译。本地工作流版本检查接受两个 Beta ABI，并拒绝不匹配的正式标签。模拟执行创建和重跑分支，验证预发布、正式版及带构建元数据的正式版标记。

首次 Android 线上构建执行到 `lintDebug` 时，AGP 9.5.3 判定 Gradle 9.6 早于要求的 9.9.4 并失败；构建同时显示预装 `ANDROID_NDK_ROOT` 与指定的 `ANDROID_NDK_HOME` 指向不同 NDK，且 `setup-android@v3` 触发 Node.js 20 弃用通知。将 Wrapper 升至 SHA-256 校验的 Gradle 9.9.4，同时传递一致的两个 NDK 路径，升级 `setup-android@v4` 后，本机重跑 Debug 与仪器测试 APK 构建、23 项 Kotlin 单测和 `warningsAsErrors` lint 均通过，lint 为零问题。Gradle 问题报告仍记录 15 项由 AGP 9.5.3 引入的 `Configuration.setVisible()` 弃用提示；报告的位置全部指向 Android Gradle Plugin，而不是应用或构建脚本。Android SDK 当前只提供 9.6 预览版，因此不以预览版 AGP 替代稳定版本。

首次桌面 Release Draft 显示 `untagged-*`：已存在于远端的 Beta 6 标签没有通过 `gh release create --verify-tag` 绑定。其七项桌面附件完整上传，签名的 Windows 更新包使用仓库公钥验证。发布前应将桌面 Draft 绑定到已核实的 `v0.2.0-beta.6`，并修复 Release 工作流以拒绝缺失标签。

APK 的 16 KB 和 JNI 构建校验通过，正式签名包的上传与更新渠道还须在远端发布流水线完成后核验。Android 手动配置页的语义分类与行级版本检查已通过；实体 Android 设备仍待验收。桌面工作流在安卓 Release 发布后查询同名标签，并在生成下载表时更新两种 ABI 的 Android APK 链接。

## Consequences

预发布不改变正式版用户的更新渠道，用户可从预发布页面手动下载安装。安卓构建依赖核心标签先存在，覆盖核心版本时需要额外核对兼容性。Wrapper 升级后 CI 和本机共同使用 AGP 支持的 Gradle 版本；CI 使用的 `setup-android` v4 与构建脚本固定相同的 NDK 根路径，避免依赖运行器默认变量。
