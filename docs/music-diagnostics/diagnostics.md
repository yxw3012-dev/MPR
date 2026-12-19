# 读取音源诊断

## 在应用中排查一首歌

从「设置 → 扩展功能与诊断 → 日志 → 导出日志」进入现有调试日志查看器，选择「音源诊断」。按曲名、歌手、歌曲指纹、追踪 ID 或来源标识搜索。平台筛选同时检查原歌曲平台和实际尝试的平台。时间可以选最近 1 小时、24 小时、3 天或全部。错误筛选也能找到曾失败、后来靠备用源恢复的播放。

打开一条记录可查看各路线、实际媒体参数和事件时间线。复制按钮获取紧凑 JSON，导出按钮通过 Android 文件选择器写入完整的可读 JSON。Android 对剪贴板事务大小有限制，出现截断提示时使用文件导出。健康统计页给出当前进程最近 15 分钟的样本量、成功率、启动均值、P95、连续失败和错误分布。

## 先看结果，再定位原因

| 字段 | 如何理解 |
|---|---|
| `traceId`、`generation` | 一次点播的随机 UUID 和最新加载代数。同一首重载沿用 UUID。`QUEUE` 记录每次代数，`queueIndex` 从 0 起。通过 `relatedTraceId` 关联先前搜索或自动跳过后的下一次请求。 |
| `played`、`result` | `played` 表示本次请求至少一次满足了实际播放证据。`PLAYING` 为已启动，`RECOVERED` 为恢复后已重新启动，`ENDED` 表示播放已结束或已被替换。检查 END 的原因区分自然结束与切歌。`FAILED`、`SKIPPED` 可发生在已经播放过的曲目上。`CANCELLED` 是确认播放前被取消。`SEARCHED` 是独立搜索。 |
| `selected`、`selectedPlatform`、`selectedQuality` | 最后交给播放器的候选。必须结合 `played` 和 `result` 判断。来源 ID、请求音质和实际媒体码率分别保留。 |
| `attempts` | 按 `operation` 汇总平台、来源、请求音质、分值、排序理由、执行耗时、第一包及最终状态。失败时给出阶段、错误类别、HTTP 状态和可用的业务码。一次路线可能依次尝试多个链接，细节在 `events` 中。 |
| `events` | `atMs` 相对请求起点，`durationMs` 是该步骤自身的计时，阶段可能嵌套或并发。`http` 关联一次 HTTP 调用。DNS、TCP、TLS、响应头和响应体分开记录。复用连接没有新的 DNS/TLS 计时。`FIRST_BYTE` 是从打开媒体开始到读取第一字节，后续还要检验内容。 |
| `media`、`startupMs` | 容器、解码器、实际输出、采样率、码率与时长。没有读到的值保留空。可变码率是采样时刻的值。启动时间从追踪起点到首次满足播放证据，包含搜索等待和重试。健康统计按当前渲染器加载计时，扣除观察到的主动暂停。 |
| `HANDOFF` | 在线 MV 从 Media3 转到 MPV 时记录原进度与暂停意图。查看后续 `QUEUE`、`MPV_LOADED`、`AUDIO_OUTPUT` 和 `PLAYBACK` 判断新播放器是否真正启动。正常交接不增加异常恢复次数。 |
| `retries`、`recoveries` | 所有 `RETRY` 事件数与重新加载次数。备用调度也可能产生重试事件。不能简单相加。检查 `RECOVERY`、`SKIP`、`END` 确定是否恢复或跳歌。 |
| `level`、`error` | 事件分 DEBUG、INFO、WARN 和 ERROR。`error.layer` 标明上游、脚本、缓存、代理、调度或播放器。`error.kind` 标明故障类别。错误详情包含脱敏消息、异常类型和最多四个相关栈帧。取消事件不生成音源故障。 |

一条路径的 `SEARCH` 失败可能是网络错误、服务错误、超时、鉴权、限流或业务失败。`SEARCH_EMPTY` 说明搜索正常返回但没有项目。`MATCH_REJECTED` 说明存在结果却没有录音满足约束。检查 `MATCH` 事件的分值和拒绝原因。`DETAIL`、`AUDIO` 或 `JS_RESULT` 失败属于元数据或地址解析阶段，`CONNECT`、`FIRST_BYTE` 和 `STREAM` 定位实际内容传输。`MPV_LOADED` 之后仍需看 `DECODE`、`AUDIO_OUTPUT` 和 `PLAYBACK`。若 MPV 零退出却提前结束，检查中断事件及其之前的 Range 请求。该判断方法同样适用于 B 站、账号、MV 及脚本。

## 真实记录节选

以下均由测试实际运行写出。完整文件保留了所有事件。测试中的 `account.tx`、`bilibili` 等为模拟提供者标签。它们不表示使用了真实商业平台或账号。

[断流恢复记录](evidence/recovery-drop.json) 中主路已播放，流被截断，后续请求收到 HTTP 503。重载时第一条候选收到 HTTP 502，另一路才恢复。下列字段直接取自其报告。

```json
{
  "traceId": "88621fc4-22bf-4d01-a17e-4f3ae0c4194a",
  "generation": 2,
  "result": "RECOVERED",
  "played": true,
  "selected": "bilibili",
  "startupMs": 302,
  "httpRequests": 7,
  "retries": 2,
  "recoveries": 1
}
```

| 完整 JSON | 可核查内容 |
|---|---|
| [真实 HTTPS 测试](evidence/licensed-https.json) | 固定的 CC BY 曲目，DNS、TCP、TLS、HTTP 206、首包、Vorbis 解码、输出、码率和结束事件。测试地址生产者映射为匿名 JS 类标识，未执行第三方脚本。 |
| [B 站多候选](evidence/bili.json) | 对受控响应执行实际搜索、匹配和音轨解析，首个视频的媒体无效后尝试第二个。 |
| [合集片段](evidence/clip.json) | 实际 MPV 识别 EDL 及 3 秒的播放时长。 |
| [HTTP 502](evidence/502.json) | 原路连接失败，独立候选接管，播放成功。 |
| [错误页伪装为音频](evidence/document.json) | HTTP 200 和音频 MIME 通过后，前缀检查拒绝 JSON，切换并播放。 |
| [全部失败](evidence/exhausted.json) | HTTP 502 后收到 403，没有选中来源，未报播放成功。 |
| [解码失败](evidence/recovery-corrupt.json) | MPV 无法识别文件，原生解码失败和上游请求分别记录。 |
| [启动前截断](evidence/recovery-truncated.json) | 未观测到播放进度，切换后从零开始。 |
| [播放中断流](evidence/recovery-drop.json) | 已观测输出和进度，恢复使用实际断点。 |

## 保留与隐私

报告在应用私有 `noBackupFilesDir/music_diagnostics` 内。按 ID 原子替换，同一请求从启动到结束占一份记录。写入和 JSON 编码在 IO 协程执行，队列最多 32 个快照，繁忙时优先淘汰旧快照。界面显示未写入的快照数。单份磁盘文件上限 768 KiB，总量上限 4 MiB，最多保留 64 份、7 天，读写时清理。单条追踪最多保留 320 个事件，合并短时间重复项。容量紧张时优先保留请求、路由、失败和播放结果，`suppressed` 记录精简次数。

事件入队前即去掉媒体地址、签名参数、Cookie、鉴权头、本地代理能力地址及疑似密钥。脚本和歌曲内部标识使用短指纹。HTTP 不保留原始请求或响应体。调试日志、异常导出一并处理敏感头和续行。诊断不自动上传。**歌曲名、歌手和搜索词仍可能反映个人偏好**，分享导出的文件前应复核。
