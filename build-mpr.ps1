param(
  [switch]$Offline,
  [string[]]$Task=@(':app:assembleStandardMediaSpace'),
  [string]$TestFilter='',
  [switch]$Ci
)
$ErrorActionPreference = 'Stop'
$projectRoot = $PSScriptRoot
if ($Ci) {
  . (Join-Path $projectRoot '.github/scripts/MprAndroid.ps1')
  $toolchain = Get-MprAndroidTools
  $gradleLauncher = $toolchain.Gradle
  $signingKey = Assert-MprFile $env:MPR_CI_KEYSTORE 'temporary CI signing key'
  if (!$env:MPR_NATIVE_DIR -or !(Test-Path -LiteralPath $env:MPR_NATIVE_DIR -PathType Container)) {
    throw 'Set MPR_NATIVE_DIR to the validated local prebuilt native directory.'
  }
  $nativeDir = (Resolve-Path -LiteralPath $env:MPR_NATIVE_DIR).Path
  $env:ANDROID_SDK_ROOT = $env:ANDROID_HOME
} else {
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
  $nativeDir = '../../native-prebuilt'
  $signingKey = $originalSigningKey
}
$buildArguments = @(
  '-p', (Join-Path $projectRoot 'work/source/Mpv-infinity-2.1.5')
) + $Task + @(
  "-PprebuiltNativeDir=$nativeDir", '-PtargetAbi=arm64-v8a',
  "-PprototypeSigningStoreFile=$signingKey",
  '-Pkotlin.compiler.execution.strategy=in-process',
  '-Dorg.gradle.jvmargs=-Xmx3g -XX:CICompilerCount=2 -XX:ActiveProcessorCount=4 -Dfile.encoding=UTF-8',
  '--no-problems-report', '--no-daemon', '--max-workers=2'
)
if ($Ci) {
  $buildArguments += @('-Pandroid.onlyEnableUnitTestForTheTestedBuildType=false', '--stacktrace')
  if ($env:MPR_GRADLE_PROXY_HOST -or $env:MPR_GRADLE_PROXY_PORT) {
    if ($env:MPR_GRADLE_PROXY_HOST -cnotmatch '\A[a-zA-Z0-9.-]+\z' -or $env:MPR_GRADLE_PROXY_PORT -cnotmatch '\A\d{1,5}\z') {
      throw 'Invalid Gradle proxy endpoint.'
    }
    $buildArguments += @(
      "-Dhttps.proxyHost=$env:MPR_GRADLE_PROXY_HOST", "-Dhttps.proxyPort=$env:MPR_GRADLE_PROXY_PORT",
      "-Dhttp.proxyHost=$env:MPR_GRADLE_PROXY_HOST", "-Dhttp.proxyPort=$env:MPR_GRADLE_PROXY_PORT"
    )
  }
}
if ($Offline) { $buildArguments += '--offline' }
if ($TestFilter) { $buildArguments += @('--tests',$TestFilter) }
& $gradleLauncher @buildArguments
if ($LASTEXITCODE -ne 0) { throw "构建失败，退出码 $LASTEXITCODE" }
# This script only builds. It never exports or backs up phone data.
