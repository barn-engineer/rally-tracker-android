# Builds the four RallyDash apps for uploading (account site › Admin › Apps), signed with the RallyDash release key:
#   powershell -ExecutionPolicy Bypass -File .\build-apks.ps1
# They land in .\apks-<version>\ as RallyDash-Controller-<version>.apk, -Dash-, -Trip-, -Camera-, with a list of
# which to upload as which app, and each file's SHA-256.
param([switch]$AllowDebugKey)
$ErrorActionPreference = "Stop"
$here = $PSScriptRoot
Set-Location $here
$version = (Select-String -Path "shared\src\main\java\uk\co\rallytracker\dash\core\Engine.java" -Pattern 'VERSION = "([^"]+)"').Matches[0].Groups[1].Value
$props = Join-Path $env:USERPROFILE ".rallydash\signing.properties"
if (-not (Test-Path $props) -and -not $AllowDebugKey) {
    throw "No RallyDash release key ($props). If it is in S3 (push-release-key.ps1 on the PC that has it), run pull-release-key.ps1; only if you have never had one, make-release-key.ps1. APKs to upload must all be signed with that one key. (-AllowDebugKey builds anyway, for your own testing only.)"
}
# The Android SDK: local.properties (Android Studio writes it when it opens the project, so a fresh version folder
# has none), else ANDROID_HOME / ANDROID_SDK_ROOT, else Android Studio's usual place; written to local.properties.
$lp = Join-Path $here "local.properties"
if (-not ((Test-Path $lp) -and (Select-String -Path $lp -Pattern '^\s*sdk\.dir\s*=' -Quiet))) {
    $sdk = @($env:ANDROID_HOME, $env:ANDROID_SDK_ROOT, (Join-Path $env:LOCALAPPDATA "Android\Sdk")) |
           Where-Object { $_ -and (Test-Path (Join-Path $_ "platforms")) } | Select-Object -First 1
    if (-not $sdk) {
        throw "Android SDK not found. Open the project once in Android Studio (it writes local.properties), or set ANDROID_HOME to the SDK folder (Android Studio: Settings > Languages & Frameworks > Android SDK)."
    }
    # forward slashes: a .properties file treats \ as an escape
    [IO.File]::WriteAllText($lp, "sdk.dir=$($sdk.Replace('\', '/'))`n", (New-Object Text.UTF8Encoding $false))
    Write-Host "Android SDK: $sdk (written to local.properties)"
}
if (-not $env:JAVA_HOME) {
    $jbr = Join-Path $env:ProgramFiles "Android\Android Studio\jbr"
    if (Test-Path $jbr) { $env:JAVA_HOME = $jbr; Write-Host "Java: Android Studio's ($jbr)" }
}
Write-Host "Building RallyDash $version (all four apps)..." -ForegroundColor Cyan
& .\gradlew.bat --no-daemon assembleRelease
if ($LASTEXITCODE -ne 0) { throw "The build failed (above)." }

$out = Join-Path $here "apks-$version"
New-Item -ItemType Directory -Force -Path $out | Out-Null
$apps = [ordered]@{ controller = "Controller"; dash = "Dash"; trip = "Trip"; camera = "Camera" }
$list = @("RallyDash ${version}: upload each on the account site (Admin > Apps) as the app named, version $version.", "")
foreach ($m in $apps.Keys) {
    $src = Join-Path $here "$m\build\outputs\apk\release\$m-release.apk"
    if (-not (Test-Path $src)) { throw "Not built: $src" }
    $dst = Join-Path $out "RallyDash-$($apps[$m])-$version.apk"
    Copy-Item $src $dst -Force
    $h = (Get-FileHash $dst -Algorithm SHA256).Hash.ToLower()
    $mb = [math]::Round((Get-Item $dst).Length / 1MB, 1)
    $list += "{0,-12} {1}  ({2} MB)  sha256 {3}" -f $m, (Split-Path $dst -Leaf), $mb, $h
}
$list | Set-Content -Encoding utf8 (Join-Path $out "UPLOAD.txt")
Write-Host ""
$list | ForEach-Object { Write-Host $_ }
Write-Host ""
Write-Host "In $out. Signed with: $(if (Test-Path $props) { 'the RallyDash release key' } else { "this PC's DEBUG key (don't upload these)" })" -ForegroundColor Green
