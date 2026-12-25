# Fetches the RallyDash release key from its private S3 bucket (put there by push-release-key.ps1 on the PC that had
# it) into %USERPROFILE%\.rallydash\, so this PC's builds are signed with it. Run it once on each PC you build on:
#   powershell -ExecutionPolicy Bypass -File .\pull-release-key.ps1
# It writes signing.properties with this PC's path to the key, and lets only you read both files. If this PC already
# has a key, it checks it's the same one and changes nothing.
param(
    [string]$AwsProfile = "rallytracker",
    [string]$Region = "eu-west-1",
    [string]$ExpectAccount = "781962120734"
)
$ErrorActionPreference = "Stop"
$dir = Join-Path $env:USERPROFILE ".rallydash"
$jks = Join-Path $dir "rallydash-release.jks"
$props = Join-Path $dir "signing.properties"

# ---- AWS: signed in, to the right account
if (-not (Get-Command aws -ErrorAction SilentlyContinue)) { throw "The AWS CLI isn't installed (version 2.32 or later)." }
# Windows PowerShell 5.1 turns anything an AWS CLI command writes to stderr into a stopping error when
# $ErrorActionPreference is Stop (even with 2>$null): so every aws call runs with Continue and checks its exit code.
function Who { $o = & { $ErrorActionPreference = "Continue"; & aws sts get-caller-identity --profile $AwsProfile --output json 2>$null }
    if ($LASTEXITCODE -eq 0) { $o | ConvertFrom-Json } }
$id = Who
if (-not $id) {
    Write-Host "Signing in to AWS (profile $AwsProfile): pick the rally tracker account in the browser."
    & { $ErrorActionPreference = "Continue"; & aws login --profile $AwsProfile }
    $id = Who
}
if (-not $id) { throw "Not signed in to AWS: run aws login --profile $AwsProfile" }
if ($id.Account -ne $ExpectAccount) { throw "Signed in to AWS account $($id.Account), not $ExpectAccount (the rally tracker's)." }
$bucket = "rallydash-keys-$($id.Account)"

$tmp = Join-Path ([IO.Path]::GetTempPath()) ("rdkey-" + [Guid]::NewGuid().ToString("N"))
New-Item -ItemType Directory -Path $tmp | Out-Null
try {
    $k = Join-Path $tmp "rallydash-release.jks"
    $p = Join-Path $tmp "signing.properties"
    & { $ErrorActionPreference = "Continue"; & aws s3 cp "s3://$bucket/release/rallydash-release.jks" $k --profile $AwsProfile --region $Region --only-show-errors }
    if ($LASTEXITCODE -ne 0) { throw "No release key in s3://$bucket/release/ yet: run push-release-key.ps1 on the PC that has it." }
    & { $ErrorActionPreference = "Continue"; & aws s3 cp "s3://$bucket/release/signing.properties" $p --profile $AwsProfile --region $Region --only-show-errors }
    if ($LASTEXITCODE -ne 0) { throw "The key's settings (signing.properties) aren't in s3://$bucket/release/: run push-release-key.ps1 again on the PC that has the key." }
    $theirs = (Get-FileHash $k -Algorithm SHA256).Hash

    if (Test-Path $jks) {
        if ((Get-FileHash $jks -Algorithm SHA256).Hash -eq $theirs -and (Test-Path $props)) {
            Write-Host "This PC already has the release key (the same one): nothing to do." -ForegroundColor Green
            return
        }
        if ((Get-FileHash $jks -Algorithm SHA256).Hash -ne $theirs) {
            throw "This PC has a DIFFERENT release key ($jks). Move it somewhere safe first if you mean to use the one in S3 instead."
        }
    }

    New-Item -ItemType Directory -Force -Path $dir | Out-Null
    Copy-Item $k $jks -Force
    # its settings, with this PC's path (forward slashes: a .properties file treats \ as an escape)
    $lines = @("storeFile=$($jks.Replace('\', '/'))") + @(Get-Content $p | Where-Object { $_ -and $_ -notmatch '^\s*storeFile\s*=' })
    [IO.File]::WriteAllText($props, (($lines -join "`n") + "`n"), (New-Object Text.UTF8Encoding $false))
    # only you may read them
    icacls $jks /inheritance:r /grant:r "$($env:USERNAME):(F)" | Out-Null
    icacls $props /inheritance:r /grant:r "$($env:USERNAME):(F)" | Out-Null
    Write-Host "The release key is on this PC: $jks" -ForegroundColor Green
    Write-Host "  SHA-256 of the key file: $theirs (the same as push-release-key.ps1 showed)"
    Write-Host "Builds now sign with it: build-apks.ps1 or publish-apks.ps1."
}
finally {
    # the downloaded copies (the temporary folder): only the ones in .rallydash stay
    Remove-Item -Recurse -Force $tmp -ErrorAction SilentlyContinue
}
