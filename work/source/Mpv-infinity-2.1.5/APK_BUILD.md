# V11 统一搜索界面

版本：2.1.5-private.11。已直接覆盖安装，安装命令返回 Success；未卸载或清空数据。

普通搜索和音乐搜索使用同一个 SearchHeader：返回按钮、52dp 起圆角填充输入框、自动聚焦、非空时显示清除按钮，清空后保持焦点；IME 搜索收起键盘，原实时搜索继续执行。系统返回先关闭键盘，再退出搜索；退出时恢复原工具栏、页面和浏览位置。普通搜索没有音乐筛选行，音乐全局搜索只额外增加本地／在线分段选择及平台菜单。

## 修改文件

工程：C:\Users\王雨轩\Documents\Codex\2026-10-18\referenced-chatgpt-conversation-this-is-an\work\source\Mpv-infinity-2.1.5

| 文件（app/src/main/java/app/infinity/mpvz/ 下，另有说明除外） | 改动 |
| --- | --- |
| ui/components/SearchHeader.kt（新增） | 共用 SearchHeader、SearchEmptyState 和 MusicSearchResultRow；主题 Surface、48dp 点击区、180ms 原生淡入，无明显输入边框 |
| ui/library/LibraryBrowser.kt | 所有主模块接入同一搜索栏；搜索隐藏普通主页工具和分组，结果固定横向行；搜索和浏览分别保存滚动状态；输入法留白、统一空状态；原打开、长按选择及批量操作继续复用 |
| ui/browser/music/MusicHomeBrowser.kt | 连接原本地／在线状态；本地只筛选已有 file/content 歌曲，标题／歌手／实际专辑元数据交给原 contains 过滤；仅搜索时使用紧凑歌曲行，原封面加载、收藏与播放回调保留 |
| music/OnlineSearchContent.kt | 本地／在线同一分段容器、可移动的灰阶选中背景；平台菜单读取现有 musicPlatforms；本地禁用平台菜单而不清除所选平台；在线结果复用歌曲行，真实播放／收藏／下载菜单不变；加载、失败、空结果分开显示 |
| music/OnlineMusicViewModel.kt | 仅增加搜索等待和错误展示状态，保留上一批结果减少闪烁，并用原请求代次阻止旧请求回写；搜索仍调用 repo.search，未改分页、音源、账号或播放队列实现 |
| music/MusicPlatformsContent.kt | 只统一已有歌单内搜索栏与搜索结果行，保留原范围、300ms 过滤、分批加载和多选；平台主页函数保持原样 |
| app/build.gradle.kts（工程根目录下） | 仅版本后缀 private.10.2 → private.11 |
| APK_BUILD.md（工程根目录下） | 本次交付说明 |

## 数据与交互

- 相册／阅读继续使用原媒体和书架数据、原匹配方法及原根目录／分类范围；结果复用现有 CollectionFileCard 列表分支和真实缩略图／书籍封面缓存。
- 音乐关键词属于原搜索状态；更换本地／在线或平台只改变原范围状态，不修改关键词。本地模式不会受平台过滤影响，切回在线保留之前平台。
- 平台菜单直接读取项目当前 musicPlatforms 注册表，包含全部平台以及当前真实支持的六个平台，无演示平台或写死三选项。全部平台仍调用原多平台搜索，指定平台仍交给原接口参数处理。
- 音乐全局搜索沿用原 400ms 防抖、搜索历史、加载更多、B站分集和操作取消能力。加载期间保留上一批结果以减少闪烁，但暂时禁用旧行操作，避免切换查询／平台时误用旧结果。网络／接口错误展示原安全错误信息及重试，不把失败当作零结果；部分平台警告仍由原机制提供。
- 本地和在线歌曲封面继续使用 LocalAlbumArtImage／MusicCover 原实现。喜欢按钮调用原收藏回调；更多菜单使用已有播放、下载或本地文件选择操作。
- 歌单内搜索保持当前平台内容范围，不加入改变其业务范围的全网筛选；退出时恢复原歌单滚动位置。
- 音乐主页、平台主页功能顺序、账号登录与切换、JavaScript 音源、MPV、播放队列、相册分类、阅读器、底部导航、主题和文件存储均未重构。180ms 搜索栏／筛选过渡由 Compose 原生动画执行，沿用系统动画缩放。

## 编译与验收

优化 ARM64 APK 编译成功。按用户既有要求只做必要编译及针对本次文件的源码差异检查，没有运行批量测试、真实账号／网络操作、手机 UI 自动验收或试听；不声称这些验收通过。当前没有现成覆盖该搜索界面的定向测试，本次未新增只复述布局的测试。

仍需用户验收：普通搜索、本地歌曲、在线全部／指定平台的真实返回、关键词保留、返回／清空／输入法、浅深主题与不同字号，以及搜索结果播放、收藏、更多操作。接口能否返回结果仍由原平台和音源可用性决定。

APK：Mpv-unified-search-arm64-v11.apk
源码差异：统一搜索V11-v10.2到v11.patch
安装记录：统一搜索V11安装记录.txt
构建日志：work/build-search-v11-final.log

工作区构建：设置 JDK17 和 ANDROID_HOME 后运行 gradlew.bat :app:assembleStandardPrivateOptimized -PprebuiltNativeDir=../../native-prebuilt -PtargetAbi=arm64-v8a -Pkotlin.compiler.execution.strategy=in-process。

本次最新源码位于工作区；最近完整源码 ZIP 仍为 V10.1，V10.2 和 V11 修改分别保存在对应补丁中，未将旧源码 ZIP 标为最新。
