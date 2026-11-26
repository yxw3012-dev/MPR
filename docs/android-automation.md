# MPR Android 自动化开发、测试与无线部署

## 当前项目和流程

MPR 在私有仓库 `yxw3012-dev/MPR` 中开发，以 `main` 为默认分支。P125 是当前确认的正式版 1.1 基线。GitHub 源码为后续 P158，Android 版本 `26000186 / 1.58-multi-select`。分支构建和测试产物可独立于正式版保留。

| 项目 | 本项目配置 |
| --- | --- |
| 宿主和模块 | `work/source/Mpv-infinity-2.1.5`，`:app`、`:subtitle-libass`、`:mediaspace-ui` |
| 集成前端 | `work/development/MediaSpace-Prototype/integration-ui` |
| APK 变体和包名 | `standardMediaSpace`，`app.infinity.mpvz.figmapreview`，`arm64-v8a` |
| SDK | `minSdk 26`，`targetSdk 36`，宿主和 UI 用 `compileSdk 37`，字幕库用 36 |
| 工具 | Windows x64，PowerShell 7，JDK 17，Gradle 9.6.0，SDK `android-36`、`android-37.0`，Build Tools 36.0.0，ADB 37.0.1 已核对 |
| 签名 | `MPR Windows APK` 的 Artifact 使用临时测试证书。PKT110 部署步骤在 Windows 本机签名，并核对既有发布证书的 SHA-256 |

| 工作流 | 何时运行 | 输出 |
| --- | --- | --- |
| `Android checks` | PR 指向 `main`、推送 `main` 或手动 | GitHub 托管 Ubuntu 上的 Android Lint、MPR 和 libass JVM 测试，HTML/XML 报告 |
| `MPR Windows APK` | 所有者手动选择 `validate` 或 `build`。仓库变量 `MPR_WINDOWS_CI_ENABLED=true` 后，所有者推送 `main` 也运行 | Windows 检查、JVM 测试、arm64 APK、构建 SHA-256 和版本、测试报告 |
| `MPR deploy to PKT110` | 所有者从 `main` 手动运行，默认 `preflight` | 设备检查或覆盖安装、启动验证和 JSON 结果。本机保留经筛选的诊断日志和按需截图 |

## GitHub 权限和分支

1. 确认仓库设为 **Private**。在 **Settings → Collaborators** 核对写权限。目前只有仓库所有者拥有写权限，私有 fork 的工作流已关闭。
2. 在 **Settings → Actions → General** 保持 fork PR 工作流关闭，使用只读工作流令牌。发布前核对 PR 的工作流、脚本、Gradle 配置和第三方 Actions 的提交 SHA。可用时要求 `Android lint and JVM tests` 通过才合入 `main`。
3. 当前个人私有仓库的分支保护和规则集 API 返回 403。在设置页面可用时为 `main` 配置保护；现有专用 Runner 仅在所有写权限持有者都可信的仓库运行。Runner 标签用于路由，任何能提交工作流的人也能指定标签。需要接受不可信协作者时，先停本机 Runner，并迁移到仅可信人员可写的私有部署仓库，或改用可限制访问工作流的组织级 Runner 组。
4. 在 **Settings → Secrets and variables → Actions → Variables** 创建 `MPR_WINDOWS_CI_ENABLED`，值设为 `true`，即可开放 `main` 的自动 Windows 构建。先完成手动环境检查和 APK 构建。GitHub 在工作流文件进入默认分支后显示 `Run workflow`。
5. Runner 使用独有标签 `mpr-windows-android` 和 `--no-default-labels`。托管 PR 工作流运行在 Ubuntu。Windows 任务还校验仓库标识、`main` 和触发者。APK 与部署任务共用此 Runner 的一个执行槽。

[GitHub 的 Self-hosted Runner 安全说明](https://docs.github.com/en/actions/reference/security/secure-use)

## Windows Runner 安装、注册与启动

本机已注册 `mpr-windows-pkt110`，程序在 `D:\projects\MPR\work\mpr-actions-runner`。重装或复用到其他电脑时，按以下步骤操作。

1. 打开仓库 **Settings → Actions → Runners → New self-hosted runner**，选择 **Windows → x64**。使用页面当时给出的官方下载链接与 SHA-256，在仓库外或忽略目录下载和解压。首次验证使用 2.338.2。
2. 用平时运行 ADB 的普通 Windows 登录账户打开 PowerShell 7。按页面配置命令注册，在命令末尾加入 `--labels mpr-windows-android --no-default-labels`。将 Runner 消息中的 Windows Service 选项选为否。注册令牌只在这次终端操作使用。
3. 核对 `git --version` 和 `$PSVersionTable.PSVersion`。本机 SDK、JDK、AAR、arm64 预编译库和离线源码 ZIP 继续使用原位置。脚本检查这些文件的版本和摘要。原签名文件保留在系统本地。
4. 在干净的 GitHub 检出中启动下面的脚本，保留进程。现有工作区 `D:\projects\MPR` 用作本机工具和资源来源。需要使用 Windows 已配置的 HTTP 代理时，在命令后加 `-Proxy ('http://' + (Get-ItemProperty 'HKCU:/Software/Microsoft/Windows/CurrentVersion/Internet Settings').ProxyServer)`。该选项同时传给 Runner 网络栈和 Gradle。本机实测代理无法稳定完成 Artifact 注册，Azure Blob 上传也需要直连，需加 `-DirectArtifactStorage` 让现有代理绕过 `.blob.core.windows.net` 和 `results-receiver.actions.githubusercontent.com`。本机首次预热完成后，可加 `-Offline`。

~~~powershell
& ./.github/scripts/Start-MprRunner.ps1 -RunnerDirectory 'D:/projects/MPR/work/mpr-actions-runner' -MprWorkspace 'D:/projects/MPR'
~~~

5. 当输出显示 `Listening for Jobs`，仓库的 Runners 页面会显示 `Idle` 或 `Busy`。在 Actions 中手动运行 **MPR Windows APK → validate**，确认 **Verify the interactive Windows environment** 通过。再运行 `build` 并下载测试 Artifact。
6. 前台运行时用 `Ctrl+C` 停止。日常自动任务需要电脑保持开机、可联网且 Runner 在线。通过 Windows 任务管理器可以结束本次启动的 `Runner.Listener` 进程。恢复时重新运行上述脚本。移除注册使用 GitHub Runners 页生成的移除命令；Runner 配置和凭据文件留在本机 Runner 目录。

JDK 17 在此电脑读取含中文的 Gradle Worker 参数路径时复现了 `ClassNotFoundException: worker.org.gradle.process.internal.worker.GradleWorkerMain`。启动脚本为构建单独使用 `work/mpr-runner-gradle`、`work/mpr-runner-temp`，两者位于纯 ASCII 路径。本机 XML 报告已验证这一设置可运行测试。第一次缓存未就绪时联通 Google Maven、Maven Central 和项目所需 JitPack 后在线运行。SDK 平台在目录中的名称分别是 `android-36`、`android-37.0`。

[GitHub Runner 安装](https://docs.github.com/en/actions/how-tos/manage-runners/self-hosted-runners/add-runners) · [Runner 联网和防火墙要求](https://docs.github.com/en/actions/reference/runners/self-hosted-runners)

## PKT110 无线配对和重连

1. 手机打开 **设置 → 关于本机**，按系统提示连续点按版本号开启开发者选项。进入 **开发者选项 → 无线调试**，同意当前可信局域网。Android 11 及以上支持这套配对。手机和电脑必须互相可达。
2. 打开 **使用配对码配对设备**，记下该对话框的 IP 和配对端口。在与 Runner 相同的 Windows 用户终端执行以下命令，配对码直接在终端输入。接着返回手机无线调试首页，查看 **IP 地址和端口**，使用这个连接端口。

~~~powershell
$adb = 'D:/projects/MPR/work/android-sdk/platform-tools/adb.exe'
& $adb pair '手机IP:配对端口'
& $adb connect '手机IP:连接端口'
& $adb devices -l
& $adb mdns services
~~~

3. 找到本次连接的设备标识，用以下命令确认型号是 `PKT110` 并读取 `ro.serialno`。把它放入启动 Runner 的 PowerShell 环境，随新进程继承。本机才保存这一身份。安装任务还需要同一进程环境里的 `MPR_SIGNING_KEYSTORE`，指定既有签名文件。非标准调试密钥可以在本机设置 `MPR_SIGNING_ALIAS`、`MPR_SIGNING_STORE_PASS`、`MPR_SIGNING_KEY_PASS`；现有调试密钥已核对默认别名和口令。环境配置完成后重启已运行的 Runner。

~~~powershell
$transport = 'adb devices -l 显示的无线标识'
& $adb -s $transport shell getprop ro.product.model
$env:MPR_DEVICE_SERIAL = (& $adb -s $transport shell getprop ro.serialno).Trim()
$env:MPR_SIGNING_KEYSTORE = '本机原签名文件的完整路径'
~~~

4. 平时保持相同 Windows 账户和 ADB 授权。脚本优先用已连接的 Wi-Fi 设备；断线时按登记的硬件序列号查找 `_adb-tls-connect._tcp`，连接当前端口，再核对 `ro.serialno`、型号、ADB 授权、Android API 和 ABI。脚本默认约 35 秒内重试；未达到安装条件时给出中断原因。
5. mDNS 被路由器隔离时，查看手机无线调试首页，并在同账户终端运行 `adb connect IP:当前连接端口`；也可在启动 Runner 前指定临时 `MPR_ADB_ENDPOINT`。系统撤销配对后才需要重新授权。临时使用 USB 时先在手机确认 USB 调试，再在手动部署输入勾选 `allow_usb`。仍需匹配同一个硬件序列号。

[Android 官方 ADB 无线调试](https://developer.android.com/tools/adb#connect-to-a-device-over-wi-fi)

## 取 APK、安装与反馈

1. 从 Actions 选择成功的 **MPR Windows APK** 运行，在 Artifacts 下载 `mpr-test-apk-<提交>-<attempt>`，其中 `build.json` 记录包名、版本、ABI 对应的 APK、证书和本次提交。这是临时签名的测试包，适合空白测试设备。
2. 先从 **MPR deploy to PKT110 → Run workflow** 选择 `main` 和 `preflight`。读取结果中的传输方式、已安装版本与授权状态。
3. 覆盖安装须选 `install`，填写成功构建页面 URL 尾部的数字 ID，并输入 `INSTALL PKT110`。部署核对构建属于当前 `main` 提交，并确认同一提交的托管检查成功。若 `main` 已推进，先验证最新提交。
4. Runner 下载并校验 Artifact，在本机使用原签名产出临时安装文件，核对原证书和版本后运行 `adb install -r`。Android 拒绝签名不同时，报告签名不兼容并停止。Android 拒绝降级时应给修复提交分配更高的 `versionCode`。现有 APK、应用私有数据和手机文件原件继续留在手机。部署步骤无需卸载、清空数据或备份。
5. 安装后核对版本，启动 MPR 主 Activity，验证进程和 Activity 在前台保持至少 8 秒，并查询本次启动窗口内的 MPR 崩溃或 ANR。勾选 `capture_local_screenshot` 时，成功启动后在本机保存截图。只对确认可截取的画面启用。安全摘要 `result.json` 上传至私有 Actions；原始安装、启动日志及截图在 Windows `outputs/mpr-automation/pkt110`。
6. 失败时先打开 Actions 中红色步骤，再下载 JVM/Lint 或部署摘要。把运行链接、失败步骤和复现条件交给 Codex；需要时补充经过检查的本机日志。Codex 建分支提交修复，复跑检查和设备验收。GitHub Actions 执行和报告任务，人工决定修复范围、合并和真实使用验收。

## 测试范围与版本交付

| 范围 | 已有或接入的检查 | 设备验收 |
| --- | --- | --- |
| 本地文件、图片、书架与配置 | JVM 规则、文件操作、缓存、索引和持久化。已有资料库、图片 Instrumentation 入口 | SAF 授权、图像渲染、手势、迁移和实际文件保留 |
| 播放状态、音乐、歌词 | JVM 播放策略、异常、请求与歌词解析。现有 `MusicPlaybackValidationRunner` 覆盖样本音频、初始暂停与原生解码 | 前后台、音频焦点、蓝牙、歌词实时同步和锁屏控制 |
| 视频、MPV、字幕 | APK 核对 arm64 MPV、QuickJS、yt-dlp 与 libass。libass 配置 JVM 用例 | 设备解码、硬件加速、HDR、外部字幕和不同媒体容器 |
| 网络、磁力与 BT | JVM 请求、协议选择、目录来源和流聚合逻辑 | 使用获授权的固定 HTTP/SMB/WebDAV 资源和受控 BT 种子，检查超时、seek、速度与断网恢复 |
| 启动、页面与动效 | 手动部署中的 ADB 前台进程、Activity、崩溃/ANR 检查。无线设备筛选脚本含离线、换端口、序列号不符和 USB 回退测试 | 使用独立测试机或模拟器，从音乐切至相册和阅读，再往返设置，检查手势、亮暗主题、权限和动效。视觉与媒体实测独立记录 |

现有 `androidTest` 的默认目标是 `standardPrivateOptimized` 与 `MusicPlaybackValidationRunner`，面向独立、可处置的 arm64 测试机。可用 `:app:assembleStandardPrivateOptimized` 与 `:app:assembleStandardPrivateOptimizedAndroidTest` 生成测试用包，在测试机用 `adb shell am instrument -w app.infinity.mpvz.debug.test/app.infinity.mpvz.validation.MusicPlaybackValidationRunner` 运行。图片、资料库与其他自定义 Runner 需先确认其 Instrumentation 注册及测试样本。PKT110 的常规部署只操作获授权的 MPR 正式包名。设备回归成绩按实际运行记录，未运行的项目标记待测。

Android Lint 继续输出所有发现。P158 审计报告含 522 项已有的 Error/Fatal 发现，目前记录了文件和规则下的既有计数。新增文件出现 Error/Fatal 或原文件的同一规则计数上升时，检查失败。修复既有问题后可审核并收紧基线。不要因新错误重录基线。

开发版本用提交 SHA 和 PR 标记。测试包用 Windows Artifact 与测试证书标记。正式交付由用户验收后核对原证书、版本、提交和 SHA-256，再创建带注释的 Git Tag，例如 `git tag -a mpr-v1.x <已确认提交> -m 'MPR 正式版 1.x'`，随后推送指定 Tag。保留已确认的正式 APK 与测试记录。需要回退时用 `git revert` 建新 PR。真机以更高的版本号安装回退修复并沿用原签名，以满足 Android 更新规则。

## 排查与复用

| 现象 | 检查 |
| --- | --- |
| Runner 离线或任务排队 | 查看 `run.cmd` 输出和 Runner `_diag`，核对 443/HTTPS、系统代理、仓库标签和动作下载/上传地址。出站连接恢复后重新启动 |
| 任务被跳过 | 核对触发者为所有者、分支为 `main`，自动 Windows 构建时确认变量为 `true` |
| Gradle 找不到依赖 | 去掉启动脚本的 `-Offline` 并恢复官方仓库访问。校验 `JAVA_HOME`、`ANDROID_HOME`、本机版本和 ASCII Gradle 缓存路径 |
| ADB `offline`/`unauthorized` | 解锁手机，检查无线调试、本机账户和授权，确认状态为 `device`。配对端口与连接端口分开使用 |
| 找不到 mDNS 或地址变更 | 同局域网关闭访客网络客户端隔离，查看 `adb mdns services`，用手机首页最新连接端口手工连接 |
| 安装版本或签名不匹配 | 检查 `build.json`、已安装 `versionCode`、本机签名路径与账户权限。确认失败原因后重新运行预检 |
| 安装成功但启动检查失败 | 解锁手机，查看前台权限提示及本机日志。之后可重跑启动验收。启动冒烟只能覆盖观察窗口内的前台和崩溃状态 |

复用于新项目时，复制托管检查、可信 Windows 构建和手动部署的职责划分。更新 Gradle 根目录、模块、任务、SDK、ABI、应用 ID、入口 Activity、证书指纹及本机设备白名单。替换 MPR 特有的 AAR/原生库/源码 ZIP 校验。为新私有仓库设置单独 Runner 标签和权限，按托管检查、Windows 构建、无线预检、部署的顺序逐项验证。移动媒体回归沿用空白测试设备和已获授权的固定样本。
