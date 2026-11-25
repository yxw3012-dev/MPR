# MPR 正式版 1.1

正式版 1.1 采用已安装并核对的 P125，Android 版本为 26000153 / 1.25-about-licenses。应用 ID 为 app.infinity.mpvz.figmapreview，沿用原签名。P116 对应历史基线 1.0。

## 开发入口

- Android 宿主：work/source/Mpv-infinity-2.1.5
- 前端：work/development/MediaSpace-Prototype，通过 integration-ui 接入宿主。
- 日常开发使用 GitHub 分支和 Pull Request。推送 `main`、提交 PR 或手动运行 `Android checks` 后，GitHub Actions 编译 MPR 并运行 JVM 单元测试。测试报告可在运行页面下载。
- 日常检查只生成测试报告。需要验证原生播放、手势或其他设备行为时，再明确安排真机验收。
- 需要交付 APK 时，可在本机用项目根目录的 `build-mpr.ps1 -Offline` 构建。原签名密钥、本机 SDK、工具链和交付产物在电脑上保留。Actions 按校验值从上游取得编译依赖。
- 真机覆盖安装保留数据。按项目约定，不在电脑上备份手机数据，不卸载或清空应用。

## 交付

- 本地 APK：outputs/backend-M3-P125/MPR-P125-1.25.apk
- APK SHA-256：81B7C10C34945380B6553F77845AE3DDF6B53549E356A49D27E3B3857A2459DF
- 部分预编译库的完整对应源码及外部素材的再分发授权仍待确认。
