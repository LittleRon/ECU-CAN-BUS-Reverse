$ErrorActionPreference = 'Stop'

$jdkCandidates = @(
    $env:JAVA_HOME,
    'C:\Program Files\Android\Android Studio\jbr',
    'C:\Program Files\Eclipse Adoptium\jdk-17*',
    'E:\PyCharm\PyCharm Community Edition 2022.3.3\jbr',
    'E:\jdk17'
)
$jdk = $jdkCandidates | Where-Object { $_ -and (Test-Path (Join-Path $_ 'bin\java.exe')) } | Select-Object -First 1
if (-not $jdk) { throw '需要 JDK 17。请安装 Android Studio 或 Temurin JDK 17。' }
$env:JAVA_HOME = $jdk

$sdk = @($env:ANDROID_HOME, $env:ANDROID_SDK_ROOT, "$env:LOCALAPPDATA\Android\Sdk", 'E:\AndroidSDK') |
    Where-Object { $_ -and (Test-Path (Join-Path $_ 'platform-tools')) } | Select-Object -First 1
if (-not $sdk) { throw '需要 Android SDK。请安装 Android SDK Platform 35 和 Build Tools。' }
$env:ANDROID_HOME = $sdk
$env:ANDROID_SDK_ROOT = $sdk

$gradle = Get-Command gradle -ErrorAction SilentlyContinue
if ($gradle) {
    & $gradle.Source assembleDebug
} else {
    & (Join-Path $PSScriptRoot 'gradlew.bat') assembleDebug
}
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
Write-Host "APK: $PSScriptRoot\app\build\outputs\apk\debug\app-debug.apk"
