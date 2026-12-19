# MPR

MPR 是一个 Android 媒体播放器与媒体空间，基于 [Mpv-infinity](work/source/Mpv-infinity-2.1.5/README.md) 的播放宿主，使用 Kotlin 和 Jetpack Compose 构建界面。

- **音乐**：浏览音乐、管理收藏和播放队列，通过小播放器控制播放。
- **视频**：浏览本地视频，使用基于 mpv 的播放器播放。
- **媒体空间**：把媒体浏览和播放入口放在同一个 Android 应用里。

在线内容取决于用户配置的音源和服务可用性。本项目不提供音乐或视频内容。

## 源码从哪看

| 模块 | 目录 |
| --- | --- |
| Android 应用与播放宿主 | [Mpv-infinity-2.1.5](work/source/Mpv-infinity-2.1.5) |
| MediaSpace 界面与资源 | [app/src/main](work/development/MediaSpace-Prototype/app/src/main) |
| MediaSpace 与宿主的集成 | [integration-ui](work/development/MediaSpace-Prototype/integration-ui) |

## 开发与构建

先看 [Android 构建说明](work/source/Mpv-infinity-2.1.5/APK_BUILD.md)。仓库的 `Android checks` 工作流负责编译和运行 JVM 单元测试。原生播放、手势以及系统兼容性仍需在 Android 设备上验证。

从源码构建需要 Android 工具链和相应依赖。自行构建时请使用自己的签名；个人签名密钥和私用安装包不作为公开交付物。

## 许可与致谢

Mpv-infinity 宿主保留其 [AGPL-3.0 许可证](work/source/Mpv-infinity-2.1.5/LICENSE)。第三方组件和素材另有各自的许可证与声明，详见[第三方许可证](work/source/Mpv-infinity-2.1.5/THIRD_PARTY_LICENSES)及[界面资源声明](work/development/MediaSpace-Prototype/app/src/main/assets/licenses)。部分预编译库的对应源码和外部素材的再分发授权尚待核对。
