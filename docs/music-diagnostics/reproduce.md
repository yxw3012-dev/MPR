# 可复现验证

从仓库根目录执行。使用 JDK 17、Gradle 9.6.0、Android SDK 36 和 37.0、Build Tools 36.0.0。按 [Android checks](../../.github/workflows/android-checks.yml) 获取和校验 MPV、QuickJS AAR。构建工具、业务签名、音频文件均不随 PR 提交。下文的临时目录不得指向用户数据目录。

## JVM、脚本和 Android 编译

```bash
root=work/source/Mpv-infinity-2.1.5
app=$root/app
base=ebaa23f4689b68a71863b787c580756794e2cdf3
run=$(mktemp -d)
mkdir -p "$run/native/app" "$run/native/subtitle" "$run/legacy-assets"
common=(-p "$root" "-PprebuiltNativeDir=$run/native" -PtargetAbi=arm64-v8a
  -Pandroid.onlyEnableUnitTestForTheTestedBuildType=false
  -Pkotlin.compiler.execution.strategy=in-process --max-workers=2)
gradle "${common[@]}" :app:testStandardMediaSpaceUnitTest
node --test-reporter=tap "$app/src/test/js/music-adapters.test.mjs"
gradle "${common[@]}" :app:lintStandardMediaSpace
gradle "${common[@]}" -I app/src/test/playback/instrumentation.gradle \
  --no-configuration-cache :app:compileStandardMediaSpaceAndroidTestKotlin
```

设备测试编译用初始化脚本将 `testBuildType` 指到当前 MediaSpace 集成变体。没有 Android 设备时，这一步只能检查编译。日常发行构建继续按仓库约定使用完整预编译库和已授权签名流程。本地检查打包时可使用隔离的测试密钥。空的 native 目录仅用于源码编译和打包检查，缺少生产所需的附加本地组件，禁止用该产物覆盖安装。

```bash
keytool -genkeypair -keystore "$run/check.keystore" -alias androiddebugkey \
  -storepass android -keypass android -keyalg RSA -validity 7 \
  -dname 'CN=MPR Local Test Only'
gradle "${common[@]}" :app:assembleStandardMediaSpace \
  "-PprototypeSigningStoreFile=$run/check.keystore"
apk=$(find "$app/build/outputs/apk/standard/mediaSpace" -name '*.apk' -print -quit)
"$ANDROID_HOME/build-tools/36.0.0/apksigner" verify --verbose "$apk"
"$ANDROID_HOME/build-tools/36.0.0/aapt2" dump badging "$apk"
```

脚本对比运行同一组离线响应。旧版预期有失败，包括没有新增错误类型或日志桥的情况。Node VM 测试使用宿主函数替身，只验证打包的 JS 逻辑。不可把旧版本的契约测试通过比例当作播放成功率。

```bash
for file in host.js musicfree-host.js sdk.js; do
  git show "$base:$app/src/main/assets/music/$file" > "$run/legacy-assets/$file"
done
MPR_MUSIC_ASSETS="$run/legacy-assets" node --test-reporter=tap \
  "$app/src/test/js/music-adapters.test.mjs"
```

## 使用有公开授权的样本

曲目为 Kevin MacLeod 的 [Vibe Ace](https://freemusicarchive.org/music/Kevin_MacLeod/Jazz_Sampler/Vibe_Ace)，按 [CC BY 3.0](https://creativecommons.org/licenses/by/3.0/) 授权。使用 [librosa 数据仓库提供的 Ogg](https://github.com/librosa/data/tree/main/audio)。测试用 FFmpeg 转成 44.1 kHz 双声道 320 kbps MP3 和 FLAC，保留同一段音乐。FLAC 由有损样本转换，只用于格式和传输验证。音频不会写入仓库。

主机实验使用 Linux、MPV 0.40.0、FFmpeg、SDL 虚拟音频设备。需能绑定本机回环端口。常规对照实验不调用任何平台的真实搜索、账号或播放接口。只有 `musicLicensedLab` 会请求下方固定 HTTPS 样本。首次下载前确认网络允许访问公开文件。

```bash
export MPR_MPV=$(command -v mpv)
export MPR_OGG="$run/vibe.ogg"
curl --fail --location \
  https://raw.githubusercontent.com/librosa/data/main/audio/Kevin_MacLeod_-_Vibe_Ace.ogg \
  --output "$MPR_OGG"
echo "6c23aed3dd5aa57f2b1652ecab68d15d9b82ad257f54e639eb2880ca09bc118a  $MPR_OGG" | sha256sum --check
lab=(-I app/src/test/playback/lab.gradle --no-configuration-cache)
export MPR_LAB_DIR="$run/metadata"
gradle "${common[@]}" "${lab[@]}" :app:musicMetadataBaseline :app:musicMetadataCandidate
export MPR_LAB_DIR="$run/recovery"
gradle "${common[@]}" "${lab[@]}" :app:musicRecoveryLab :app:musicClipLab :app:musicBiliLab
export MPR_LAB_DIR="$run/stability"
MPR_SELECTIONS=5000 gradle "${common[@]}" "${lab[@]}" :app:musicStabilityLab
export MPR_LAB_DIR="$run/licensed"
gradle "${common[@]}" "${lab[@]}" :app:musicLicensedLab
```

主机实验的初始化脚本只在显式传入时注册测试任务。`musicPrepareBaseline` 从指定提交读取旧实现，需本地存在该提交对象。对照使用真实旧网关、缓存及备用策略，替换 Android 环境和远端 URL 生产者。候选方案使用真实调度器、网关、传输层、监控及健康记录，使用同一个本机 HTTP 源。两侧均启动独立的 MPV 进程，观察脚本只输出已限定的媒体字段。旧版的播放器未增加新的恢复机制。完整 Android 应用启动、系统音频焦点、真实耳机声压均不在这些数据中。

```bash
export MPR_REPEATS=11
for codec in vorbis mp3 flac; do
  export MPR_FORMAT="$codec" MPR_LAB_DIR="$run/compare-$codec"
  MPR_DISK_CACHE=0 gradle "${common[@]}" "${lab[@]}" \
    :app:musicLegacyLab :app:musicPlaybackLab
done
export MPR_FORMAT=mp3 MPR_LAB_DIR="$run/disk/compare-mp3"
MPR_DISK_CACHE=1 gradle "${common[@]}" "${lab[@]}" \
  :app:musicLegacyLab :app:musicPlaybackLab
python3 "$app/src/test/playback/summarize.py" "$run"
python3 "$app/src/test/playback/summarize.py" "$run/disk"
```

计时前先完成 Kotlin 和基线编译，避免同时运行其他 Gradle 任务。重算已提交证据只需 Python 3 标准库。

```bash
python3 "$app/src/test/playback/summarize.py" docs/music-diagnostics/evidence
python3 "$app/src/test/playback/summarize.py" docs/music-diagnostics/evidence/disk
```

原始 CSV 的 `requests` 是模拟解析函数的调用次数，`origins` 是 HTTP 服务实际收到的媒体请求数，`readBytes` 是 OkHttp 读取的有效音频字节数，含重复区间。首包、加载、播放三列均从启动 MPV 进程前开始，依次记录首次读到正确音频字节、文件加载、满足解码器和输出判据且进度向前达到 0.1 秒的时刻。成功还要求退出码 0、最后观测位置超过 0.4 秒。单轮采样长度为 1 秒。RSS 采自该 MPV 进程 `/proc/PID/status` 中的 `VmHWM`，未采到记 0。失败缺失的时间保留 `null`。算耗时只取同条件同轮次都成功的观测，去掉每个条件第一轮。请求总数和启动成功数包含第一轮与失败轮次。

## 可选的 Linux QuickJS 自检

先完成 JVM 编译。在隔离的 Python 环境中使用 `quickjs==1.19.4`。此工具使用编译出的 `JsBindings.staticPolyfillCode`、应用内置音乐资源和实际 QuickJS 引擎。网络、密钥操作和少数 Android 主机函数使用固定替身，没有账号或真实请求。检查结果见 [quickjs-smoke.txt](evidence/quickjs-smoke.txt)。

```bash
classes="$app/build/intermediates/built_in_kotlinc/standardMediaSpace/compileStandardMediaSpaceKotlin/classes"
stdlib=$(find "${GRADLE_USER_HOME:-$HOME/.gradle}/caches/modules-2/files-2.1/org.jetbrains.kotlin/kotlin-stdlib/2.4.10" \
  -name 'kotlin-stdlib-2.4.10.jar' -print -quit)
java -cp "$classes:$stdlib" "$app/src/test/playback/PrintBindings.java" > "$run/bindings.js"
python3 -m venv "$run/venv"
"$run/venv/bin/python" -m pip install --only-binary=:all: quickjs==1.19.4
"$run/venv/bin/python" "$app/src/test/playback/quickjs_smoke.py" "$run/bindings.js"
```
