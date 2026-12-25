# Builds the four RallyDash apps and puts them up on RallyDash: the same as uploading each on the account site's
# Admin > Apps page, in one go.
#   powershell -ExecutionPolicy Bypass -File .\publish-apks.ps1
#
# What it does:
#   1. builds them (build-apks.ps1: signed with the RallyDash release key; -NoBuild uses apks-<version>\ as it is)
#   2. asks you to confirm (type the version) unless -Yes: every car's controller fetches them within 30 minutes,
#      and the tablets offer the update
#   3. for each app: copies the file into the APK bucket and makes it the current version (the install link, the
#      website downloads and the cars' list of apps all follow)
# It uses your own AWS sign-in (profile rallytracker, as deploy.ps1 does), not an admin login on the site. Needs
# rallydash-cloud 1.19.0 or later deployed (the site step).
param(
    [switch]$NoBuild,
    [switch]$Yes,
    [string[]]$Apps = @("controller", "dash", "trip", "camera"),
    [string]$AwsProfile = "rallytracker",
    [string]$Region = "eu-west-1",
    [string]$ExpectAccount = "781962120734",
    [string]$FunctionName = "rallydash-accounts"
)
$ErrorActionPreference = "Stop"
Set-Location $PSScriptRoot
$names = [ordered]@{ controller = "Controller"; dash = "Dash"; trip = "Trip"; camera = "Camera" }
foreach ($a in $Apps) { if (-not $names.Contains($a)) { throw "No such app: $a (controller, dash, trip, camera)" } }
$version = (Select-String -Path (Join-Path $PSScriptRoot "shared\src\main\java\uk\co\rallytracker\dash\core\Engine.java") -Pattern 'VERSION = "([^"]+)"').Matches[0].Groups[1].Value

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
Write-Host "AWS: account $($id.Account) as $($id.Arn)" -ForegroundColor Green

# ---- build
if (-not $NoBuild) {
    & (Join-Path $PSScriptRoot "build-apks.ps1")
}
$dir = Join-Path $PSScriptRoot "apks-$version"
$files = [ordered]@{}
foreach ($a in $Apps) {
    $f = Join-Path $dir "RallyDash-$($names[$a])-$version.apk"
    if (-not (Test-Path $f)) { throw "Not built: $f (run without -NoBuild)" }
    $files[$a] = $f
}
if (-not (Test-Path (Join-Path $env:USERPROFILE ".rallydash\signing.properties"))) {
    throw "No RallyDash release key on this PC: these APKs aren't signed with it, so they mustn't go up. Run make-release-key.ps1 (once, ever) and build again."
}

# ---- confirm
Write-Host ""
Write-Host "About to put up RallyDash $version for every car:" -ForegroundColor Cyan
foreach ($a in $files.Keys) { Write-Host ("  {0,-11} {1}  ({2} MB)" -f $a, (Split-Path $files[$a] -Leaf), [math]::Round((Get-Item $files[$a]).Length / 1MB, 1)) }
Write-Host "Controllers fetch them within 30 minutes, and the dash and trip tablets offer the update."
if (-not $Yes) {
    $t = Read-Host "Type the version ($version) to go ahead"
    if ($t.Trim() -ne $version) { Write-Host "Nothing put up." -ForegroundColor Yellow; return }
}

# ---- the accounts function: where each file goes, then make it current
$tmp = Join-Path $env:TEMP "rallydash-publish"
New-Item -ItemType Directory -Force -Path $tmp | Out-Null
function Call-Accounts([hashtable]$body) {
    $in = Join-Path $tmp "in.json"; $out = Join-Path $tmp "out.json"
    [IO.File]::WriteAllText($in, ($body | ConvertTo-Json -Compress), (New-Object Text.UTF8Encoding $false))
    Remove-Item $out -ErrorAction SilentlyContinue
    # fileb: the JSON goes as it is (CLI v2 would otherwise expect base64)
    & { $ErrorActionPreference = "Continue"; & aws lambda invoke --function-name $FunctionName --payload "fileb://$in" $out --profile $AwsProfile --region $Region --output json | Out-Null }
    if ($LASTEXITCODE -ne 0 -or -not (Test-Path $out)) { throw "Couldn't reach the accounts function ($FunctionName)." }
    $r = Get-Content $out -Raw | ConvertFrom-Json
    if ($r.errorMessage) { throw "The accounts function failed: $($r.errorMessage) (is rallydash-cloud 1.19.0 or later deployed?)" }
    if (-not $r.ok) { throw "Refused: $($r.error)" }
    return $r
}

$by = "$env:USERNAME@$env:COMPUTERNAME"
$done = @()
foreach ($a in $files.Keys) {
    Write-Host ""
    Write-Host "$($names[$a]) $version" -ForegroundColor Cyan
    $where = Call-Accounts @{ rallydash = "apk_key"; app = $a; version = $version }
    Write-Host "  uploading to s3://$($where.bucket)/$($where.key)"
    & { $ErrorActionPreference = "Continue"; & aws s3 cp $files[$a] "s3://$($where.bucket)/$($where.key)" `
        --content-type "application/vnd.android.package-archive" --profile $AwsProfile --region $Region --only-show-errors }
    if ($LASTEXITCODE -ne 0) { throw "The upload of $($names[$a]) failed (above). The apps before it are up; run again to finish." }
    $r = Call-Accounts @{ rallydash = "apk_done"; app = $a; version = $version; by = $by }
    Write-Host "  $($r.message)" -ForegroundColor Green
    $done += $a
}
Remove-Item $tmp -Recurse -Force -ErrorAction SilentlyContinue
Write-Host ""
Write-Host "RallyDash $version is up: $($done -join ', '). The account site's Admin > Apps shows it." -ForegroundColor Green
