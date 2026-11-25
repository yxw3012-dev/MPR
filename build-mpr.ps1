param([switch]$Offline,[string]$Task=':app:assembleStandardMediaSpace',[string]$TestFilter='')
$ErrorActionPreference = 'Stop'
$projectRoot = $PSScriptRoot
$toolchainFile = Join-Path $projectRoot 'outputs/mpr-branding/toolchain.json'
if (!(Test-Path -LiteralPath $toolchainFile)) { throw '构建环境尚未补齐，请先完成工具安装。' }
$toolchain = Get-Content -LiteralPath $toolchainFile -Raw -Encoding UTF8 | ConvertFrom-Json
$env:JAVA_HOME = $toolchain.javaHome
$env:ANDROID_HOME = $toolchain.sdkRoot
$env:ANDROID_SDK_ROOT = $toolchain.sdkRoot
$env:ANDROID_USER_HOME = Join-Path $projectRoot 'work/android-user-p20'
$gradleLauncher = Join-Path $env:USERPROFILE '.gradle/wrapper/dists/gradle-9.6.0-bin/42k10rwplmzkhuboz9kdazi7s/gradle-9.6.0/bin/gradle.bat'
$originalSigningKey = 'C:/Users/CodexSandboxOffline/.android/debug.keystore'
if (!(Test-Path -LiteralPath $originalSigningKey)) { throw '原签名密钥不可用，停止打包，禁止替换签名。' }
if (!(Test-Path -LiteralPath $gradleLauncher)) { throw 'Gradle 9.6.0 不可用。' }
$buildArguments = @(
  '-p', (Join-Path $projectRoot 'work/source/Mpv-infinity-2.1.5'),
  $Task,
  '-PprebuiltNativeDir=../../native-prebuilt', '-PtargetAbi=arm64-v8a',
  "-PprototypeSigningStoreFile=$originalSigningKey",
  '-Pkotlin.compiler.execution.strategy=in-process',
  '-Dorg.gradle.jvmargs=-Xmx3g -XX:CICompilerCount=2 -XX:ActiveProcessorCount=4 -Dfile.encoding=UTF-8',
  '--no-problems-report', '--no-daemon', '--max-workers=2'
)
if ($Offline) { $buildArguments += '--offline' }
if ($TestFilter) { $buildArguments += @('--tests',$TestFilter) }
& $gradleLauncher @buildArguments
if ($LASTEXITCODE -ne 0) { throw "构建失败，退出码 $LASTEXITCODE" }
# This script only builds. It never exports or backs up phone data.
