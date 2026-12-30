# MPR

MPR 是一个 Android 媒体播放器与媒体空间，基于 [Mpv-infinity](work/source/Mpv-infinity-2.1.5/README.md) 的播放宿主，使用 Kotlin 和 Jetpack Compose 构建界面。

- **音乐**：浏览音乐、管理收藏和播放队列，通过小播放器控制播放。
- **视频**：浏览本地视频，使用基于 mpv 的播放器播放。
- **媒体空间**：把媒体浏览和播放入口放在同一个 Android 应用里。

在线内容取决于用户配置的音源和服务可用性。本项目不提供音乐或视频内容。

## 1.72 开发入口

唯一正式工程为 [work/source/Mpv-infinity-2.1.5](work/source/Mpv-infinity-2.1.5)，界面集成见 [app/src/mediaSpace](work/source/Mpv-infinity-2.1.5/app/src/mediaSpace)。交付源码为 `8df0815`，`f0e082d` 仅修正 JVM 测试。原型目录保留作设计档案。P116 说明和旧分支专用工作流见 [历史资料](docs/archive)。

## 验证

保留[手动检查](.github/workflows/mpr-release-checks.yml)中的依赖校验、离线 JS 和 JVM 全套测试。启用 PR 与 main 自动触发前先确认预算。验收通过后才推进 main，发布标签对应已验证的源码，构建产物和签名材料独立保管。

在仓库根目录准备好工作流指定的 Gradle 9.6.0、Android SDK、NDK 和校验过的 AAR 后执行

```sh
node --test work/source/Mpv-infinity-2.1.5/app/src/test/js/*.test.*
cd work/source/Mpv-infinity-2.1.5
gradle --offline :app:testStandardMediaSpaceUnitTest -PprototypeUnsigned=true
gradle --offline :app:assembleStandardMediaSpace -PtargetAbi=x86_64 -PprototypeUnsigned=true
```

模拟器验收前检查 AAR 和 APK 中 x86_64 的 MPV、QuickJS 与依赖库。缺失即停止。仅在隔离模拟器使用获准的测试签名安装，核对包名 `app.infinity.mpvz.figmapreview` 和原生库加载日志。验证冷启动、三个首页、设置、重启、本地合成 WAV 播放、搜索、收藏、删除及崩溃记录。普通 debug 不作为验收依据。

## 许可与致谢

Mpv-infinity 宿主保留其 [AGPL-3.0 许可证](work/source/Mpv-infinity-2.1.5/LICENSE)。第三方组件和素材另有各自的许可证与声明，详见[第三方许可证](work/source/Mpv-infinity-2.1.5/THIRD_PARTY_LICENSES)及[界面资源声明](work/development/MediaSpace-Prototype/app/src/main/assets/licenses)。部分预编译库的对应源码和外部素材的再分发授权尚待核对。
