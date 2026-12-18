# 改动范围与回退

源码根目录为 `work/source/Mpv-infinity-2.1.5/app/src`。[完整文件清单](evidence/changed-files.tsv) 包含相对于基线的所有源码和测试路径。主代码和 JVM 测试的 Kotlin 目录以下简写为包名，统一省略 `app.infinity.mpvz` 前缀。

| 目录与文件 | 变更 |
|---|---|
| `mediaSpace/integration` 的 `ConnectedOnlineRepository`、`LocalAudioRepository` | 关联搜索、点播和队列入口，记录冷启动和服务接管阶段，交由会话统一处理在线播放超时。 |
| `main/music` 的 `OnlineMusicRepository`、`OnlineMusicModels`、`MusicUserActions`、`MusicCatalogSearch`、`MusicTimedCache` | 分离前台搜索和跨平台找歌，隔离历史记录、缓存和账号变更，关联搜索追踪。 |
| `MusicRecordingMatch`、`MusicPlaybackPolicy`、`MusicAlternativePolicy` | 共享录音和视频判据，移除固定顺序等待逻辑，保留合集片段支持。 |
| `MusicPlaybackResolver`、`MusicSourcePlan`、`MusicSourceScheduler`、`MusicConnectionPolicy`、`MusicResolutionPolicy`、`MusicResolutionState` | 生成候选、评估共同上游、分阶段并发、限额和失败隔离。 |
| `BilibiliMusicApi`、`BilibiliAudio`、`PlatformMusicApi`、`MusicPlatformPlayback`、`QqAccountPlaybackCodec`、`MusicMvCodec`、`MusicGrantPolicy` | 解析平台授权、账号、MV、分集、章节和可用音轨，校验响应与候选身份。 |
| `LxRuntime`、`MusicScriptDiagnostics`、`MusicScriptExecutionGate`、`MusicSourceNetworkPolicy`、`MusicSourceRedirectInterceptor` 和 `main/assets/music/{sdk,host,musicfree-host}.js` | JS 请求、业务错误及取消归因，内置协议和重定向限制，控制重复请求。 |
| `MusicGateway`、`MusicMediaProxy`、`MusicMediaConnection`、`MusicAudioContentCheck`、`MusicAudioCache`、`MusicMediaLifetime`、`MusicRangeWindow` | 回环票据、网络连接、实际内容校验、字节区间及已完成暂存文件复用。 |
| `MusicPlaybackRequests`、`MusicPlaybackMonitor` 和 `main/ui/player` 的 `MusicPlayerBridge`、`NativeMusicBridge`、`PlaybackSession`、`NativeMedia3Engine`、`PlayerActivity` | 接入 MPV 和显式 MV 的 Media3，统一加载代数、输出证据、故障恢复及自动跳歌。在线 MV 转到后台时，进度与暂停状态由新一代 MPV 加载一起提交。 |
| `main/utils/media/HttpUtils` 和 `PlayerActivity` | 从播放和标题提取日志中移除原始链接、响应文件名和可能带有凭证的异常消息，保留 HTTP 状态及异常类型。 |
| `MusicPlaybackTrace`、`MusicHttpTrace`、`MusicResolutionFailure`、`MusicResolutionHealth`、`MusicRedaction`、`MusicDiagnosticStore` | 逐请求事件、HTTP 阶段计时、脱敏、失败分类、统计与报告存储。 |
| `main/presentation/crash` 的 `MusicDiagnosticsScreen`、`DebugLogsScreen`、`CrashActivity`、`DebugLogRepository`、`GlobalExceptionHandler` 及 `main/ui/preferences/AdvancedPreferencesScreen` | 接入「音源诊断」及本地筛选、健康统计、复制和导出。普通日志与崩溃日志同步脱敏。 |
| `test/java` 的 `music` 及 `ui/player` | 回归测试、模拟接口、本机 HTTP、MPV、资源、恢复与公开授权音频实验。 |
| `test/js`、`test/playback` | JS 契约测试、实际 QuickJS 引擎冒烟测试、旧版编译夹具、Gradle 初始化脚本、MPV 观察脚本与统计工具。 |
| `docs/music-diagnostics` | 架构审查、结果、操作指南、可复现步骤及原始证据。 |

## 迁移

- 继续使用原有歌曲身份、收藏、队列、用户下载、脚本安装和授权设置。未改应用 ID、版本号、签名流程或数据库结构。未执行安装、卸载、清空应用数据或手机备份。
- 本地账号配置新增单调递增的 `music_account_revision`，读取旧配置时默认 0。音频缓存逻辑键改为 `v2/账号版本/音源配置版本/歌曲身份`。旧临时文件缺少有效期，升级后不复用，整理音乐缓存时移除。已下载的用户文件仍按原记录查找。
- 地址、短期健康统计和冷却仅驻留进程。诊断快照使用新的应用私有目录，旧版不读取。升级后统计从空样本开始。启用前复核现有脚本和真实服务的授权状态。
- 先用已授权的测试设备核对登录、播放队列、耳机、后台切歌、恢复和导出，再走原签名的正常构建和发布流程。这里的测试签名包不用于升级已安装的应用。

## 回退

尚未合并时可直接切回原分支。合并后在独立分支撤销这次变更并按原有流程验证和发布，避免重写共享历史。对已部署设备，应使用原应用 ID、原签名和满足原地升级要求的新版本号。若要避免旧实现重新读取过往音乐临时缓存，可在切换前只清理应用内的音乐缓存。保留账号、下载、收藏和其他个人数据。旧代码忽略新增的版本字段和诊断目录，回退前可按需手动导出仍需留存的报告。

### 补丁校验

以独立临时 Git 索引从 `ebaa23f4689b68a71863b787c580756794e2cdf3` 开始，正向应用补丁后的 Git 树与交付提交相同。反向应用后得到原始树 `850597988c2c44a38a38827843060e020454c27d`。该校验覆盖源码和文档，不涉及手机数据。

若采用补丁交付，在干净的基线分支使用 `git apply --check MPR-music.patch` 后再应用。仅在未叠加其他修改的独立测试分支上使用反向补丁。合并后的共享分支按上文所述使用正常的撤销提交。
