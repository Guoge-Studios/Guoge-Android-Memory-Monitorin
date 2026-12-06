# Guoge Android Memory Monitoring

GAMM 是面向 Android 12 及以上版本的本机内存监控工具。包名为 `com.ges.gamm`，目标平台为 Android 15（API 35）。© 2026 Guoge Studios。

| 授权 | 可用功能 |
| --- | --- |
| 本机预览 | RAM 总量、已用、可用、系统低内存状态、设备可读的内存明细和会话曲线 |
| ADB / Shizuku 13+ | 进程列表、PSS 和 RSS 排序、系统 UID 过滤、进程详情、内存压力和 ZRAM、应用 PSS 排名与异常提示 |
| Root | 上述监控、可读的 `smaps_rollup` 和 `oom_score_adj`、可逆批量冻结与恢复 |

在 Shizuku 中通过无线调试启动服务，然后在 GAMM 顶部选择「ADB · Shizuku」并授权。Root 模式通过设备的 `su` 管理器授权。设备的内核、系统权限和厂商限制决定哪些指标可读。系统进程列表会标出无可用 PSS 的条目。采集在应用可见时运行，RAM 曲线保留最近 60 个会话采样。应用排名按 UID 和进程名称归并主进程和带冒号后缀的子进程，再汇总可读的 PSS。异常提示在应用内显示。

界面采用 Material Design 3 的配色、卡片、导航栏和状态反馈，支持系统深浅主题。图标使用 Android VectorDrawable，曲线由 Canvas 绘制。

## 简洁版与专业版

在「设置」页面切换简洁版或专业版。简洁版突出可用内存和用户应用排名；专业版显示完整进程列表、系统进程筛选、RSS／PSS 排序、详细内存指标和采样时间。专业版的进程页可以将当前授权下采集的全部进程保存为 CSV，不受列表搜索、筛选和分页影响。设置和表格帮助文档保存在应用内，无需网络。

首页的内存构成图使用同一轮可读取的进程 PSS 汇总系统与用户软件占用。未知占用按「总 RAM − 可用 RAM − 系统进程 PSS − 用户软件进程 PSS」计算。若估算的进程总和大于设备报告的已用 RAM，未知占用保持为零，并说明估算超出的部分。

## 冻结和恢复

- 冻结按 GAMM 所在的 Android 用户停用选中的第三方应用。列表根据安装应用信息展示，不要求应用提供桌面图标。系统应用、共享 UID 应用和检测到的关键角色或服务应用受保护。
- 每个目标在写入系统前记入 SQLite，操作后复查实际状态。再次打开或刷新冻结页时会核对中断记录，检测到应用被重新安装或状态已被外部更改时会记录冲突。
- 在冻结页可单个恢复或一键恢复全部。恢复会使用冻结前的默认或显式启用状态。中途部分失败时，其余目标仍分别记录结果。
- 日志页可以导出完整 CSV，其中包含包名、Android 用户、批次编号、操作前后的启用状态和结果。卸载 GAMM 或清除其数据前，应先恢复已冻结的应用，避免丢失可供恢复的原状态记录。

## 构建和 GitHub Actions

本地需要 JDK 17、Android SDK Platform 35 和 Build Tools 34.0.0。

```bash
./gradlew testDebugUnitTest lintDebug assembleDebug
```

推送分支、提交 PR 或手动触发后，Android CI 会运行测试、Lint、Debug 和 Release 构建。运行结束后可在 GitHub Actions 的 Artifacts 中下载 `GAMM-debug-APK`，其中包含可安装的 Debug APK 和 SHA-256。GitHub 托管运行器会生成 Debug 签名。签名不同时，Android 会拒绝直接覆盖安装之前的 APK。

发布版签名在 GitHub 仓库的 Actions secrets 中配置以下变量，然后推送与版本号一致的 `v*` 标签。CI 会构建并验证签名 APK，将 APK 和 SHA-256 校验和发布到 GitHub Release，也会上传 `GAMM-release-APK` 构建产物。

| Secret | 用途 |
| --- | --- |
| `GAMM_KEYSTORE_BASE64` | Base64 编码的发布签名库 |
| `GAMM_STORE_PASSWORD` | 签名库密码 |
| `GAMM_KEY_ALIAS` | 签名密钥别名 |
| `GAMM_KEY_PASSWORD` | 签名密钥密码 |

`gradle.properties` 中的 `gammVersionName` 与 `gammVersionCode` 是唯一版本来源。每次发版需同时更新这两个值，`versionCode` 必须比上一个版本更大。发版标签使用 `v<gammVersionName>` 格式，例如 `v1.0.0`。CI 会在签名发布构建前核对标签与应用版本是否一致。连续版本应复用同一个签名密钥。
