# MPR 开发规范

- 只长期维护 main。每项任务从最新 main 创建一个短期分支，例如 `fix/music-retry` 或 `feature/photo-search`。PR 指向 main，列明改动和验证结果。检查通过再合并，确认无其他 PR 依赖后删除已合并分支。
- 只在 `work/source/Mpv-infinity-2.1.5` 开发产品。保留许可证、第三方声明、包名和用户数据。不得自动备份手机、卸载、清空数据或上传签名材料、账号及原始诊断。
- 从仓库根目录运行 `node --test work/source/Mpv-infinity-2.1.5/app/src/test/js/*.test.*`。按 [检查工作流](.github/workflows/mpr-release-checks.yml) 校验 MPV 和 QuickJS 依赖并运行 `:app:testStandardMediaSpaceUnitTest`。工作流只手动触发，先确认运行预算。
- 验收使用 `:app:assembleStandardMediaSpace` 和 `app.infinity.mpvz.figmapreview`。JVM 测试用空原生目录不得用于 APK。模拟器先核对 x86_64 的 MPV、QuickJS 及依赖，并验证实际加载。缺库即停止。用合成 WAV 检查播放，验证冷启动、首页、设置、重启、搜索、收藏和删除，检查崩溃日志。
- 签名、安装和发布单独授权。构建产物不入库。
