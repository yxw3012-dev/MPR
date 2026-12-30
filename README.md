# MPR

Android 媒体播放器，支持音乐、视频、相册与阅读。在线内容取决于用户配置和服务可用性。

**唯一主线为 `main`**。从 [Android 正式工程](work/source/Mpv-infinity-2.1.5) 开始，界面集成在 [mediaSpace](work/source/Mpv-infinity-2.1.5/app/src/mediaSpace)。原型只作设计参考。

1.72 交付源码为 `8df0815`，`f0e082d` 仅修正 JVM 测试。新工作从最新 main 创建 `fix/<简短名称>` 或 `feature/<简短名称>`，测试通过后合回 main 并删除临时分支。

[开发与验证](AGENTS.md) · [手动检查](.github/workflows/mpr-release-checks.yml)

## 许可与致谢

Mpv-infinity 宿主保留其 [AGPL-3.0 许可证](work/source/Mpv-infinity-2.1.5/LICENSE)。第三方组件和素材另有各自的许可证与声明，详见[第三方许可证](work/source/Mpv-infinity-2.1.5/THIRD_PARTY_LICENSES)及[界面资源声明](work/development/MediaSpace-Prototype/app/src/main/assets/licenses)。部分预编译库的对应源码和外部素材的再分发授权尚待核对。
