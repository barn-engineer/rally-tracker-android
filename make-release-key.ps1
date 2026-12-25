# Makes the RallyDash release key: the one key every RallyDash APK you upload is signed with. Run it ONCE, ever:
#   powershell -ExecutionPolicy Bypass -File .\make-release-key.ps1
#
# Android installs an update only over an app signed with the same key. Every phone and tablet that installs a
# RallyDash app from the account site or a controller is then tied to this key: if it is lost, no update can be
# installed over those apps again (each would have to be uninstalled, losing its settings). So:
#   - BACK IT UP: copy %USERPROFILE%\.rallydash\rallydash-release.jks and signing.properties somewhere safe and
#     separate (a password manager, an encrypted USB stick), not only this PC.
#   - Never put it in a version folder, a zip you send, or GitHub.
# It makes:
#   %USERPROFILE%\.rallydash\rallydash-release.jks      the key (PKCS12, RSA 4096, valid 30 years)
#   %USERPROFILE%\.rallydash\signing.properties         where it is and its password, read by signing.gradle
param([string]$Name = "RallyDash")
$ErrorActionPreference = "Stop"
$dir = Join-Path $env:USERPROFILE ".rallydash"
New-Item -ItemType Directory -Force -Path $dir | Out-Null
$jks = Join-Path $dir "rallydash-release.jks"
$props = Join-Path $dir "signing.properties"
if ((Test-Path $jks) -or (Test-Path $props)) {
    throw "There is already a release key ($jks). Keep using it: a new key would stop updates installing over apps signed with the old one."
}

# keytool comes with Java: Android Studio's own, JAVA_HOME's, or one on the PATH
$kt = @(
    (Join-Path $env:ProgramFiles "Android\Android Studio\jbr\bin\keytool.exe"),
    $(if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME "bin\keytool.exe" }),
    $((Get-Command keytool -ErrorAction SilentlyContinue).Source)
) | Where-Object { $_ -and (Test-Path $_) } | Select-Object -First 1
if (-not $kt) { throw "keytool not found: install Android Studio (or Java 17), or set JAVA_HOME." }

Write-Host "Choose a password for the release key (at least 8 characters). You need it only if this PC is replaced:"
Write-Host "keep it with the backup of the key." -ForegroundColor Yellow
do {
    $a = [Runtime.InteropServices.Marshal]::PtrToStringAuto([Runtime.InteropServices.Marshal]::SecureStringToBSTR((Read-Host "Password" -AsSecureString)))
    $b = [Runtime.InteropServices.Marshal]::PtrToStringAuto([Runtime.InteropServices.Marshal]::SecureStringToBSTR((Read-Host "Again" -AsSecureString)))
    if ($a -ne $b) { Write-Host "They don't match." -ForegroundColor Yellow; continue }
    if ($a.Length -lt 8) { Write-Host "At least 8 characters." -ForegroundColor Yellow; continue }
    if ($a -match '[\\\r\n]') { Write-Host "No backslashes, please." -ForegroundColor Yellow; continue }
    break
} while ($true)

& $kt -genkeypair -keystore $jks -storetype PKCS12 -alias rallydash -keyalg RSA -keysize 4096 -validity 10950 `
      -storepass $a -keypass $a -dname "CN=$Name, O=$Name, C=GB" | Out-Null
if ($LASTEXITCODE -ne 0 -or -not (Test-Path $jks)) { throw "keytool didn't make the key." }
# forward slashes: a .properties file treats \ as an escape
$p = "storeFile=$($jks.Replace('\', '/'))`nstorePassword=$a`nkeyAlias=rallydash`nkeyPassword=$a`n"
[IO.File]::WriteAllText($props, $p, (New-Object Text.UTF8Encoding $false))
# only you may read them
icacls $jks /inheritance:r /grant:r "$($env:USERNAME):(F)" | Out-Null
icacls $props /inheritance:r /grant:r "$($env:USERNAME):(F)" | Out-Null

$fp = (& $kt -list -v -keystore $jks -storepass $a -alias rallydash | Select-String "SHA256:" | Select-Object -First 1).ToString().Trim()
Write-Host ""
Write-Host "Made the RallyDash release key: $jks" -ForegroundColor Green
Write-Host "  $fp"
Write-Host "Builds now sign with it (signing.gradle reads $props)."
Write-Host "Back up both files now, somewhere other than this PC (push-release-key.ps1 puts them in a private S3 bucket for your other PCs)." -ForegroundColor Yellow
