# Puts the RallyDash release key into its own private S3 bucket, so your other PCs can fetch it (pull-release-key.ps1)
# instead of copying it by hand. Run it on the PC that HAS the key:
#   powershell -ExecutionPolicy Bypass -File .\push-release-key.ps1
#
# The bucket, rallydash-keys-<account> (eu-west-1), is made the first time:
#   - no public access at all (the account-wide block, and a policy that refuses anything not over https)
#   - encrypted with KMS (the account's aws/s3 key), and every object is
#   - versioned, so an upload can never lose the key that was there (old versions are kept)
# Anyone who can sign in to the rally tracker's AWS account as an administrator can read it: that's the point, and
# also the risk. Nothing else can: the cars, the functions and the website have no access to this bucket.
#
# It won't put up a DIFFERENT key over the one already there (that would split your builds between two keys):
# -Replace does, only if you really mean to retire the old key.
param(
    [switch]$Replace,
    [string]$AwsProfile = "rallytracker",
    [string]$Region = "eu-west-1",
    [string]$ExpectAccount = "781962120734"
)
$ErrorActionPreference = "Stop"
$dir = Join-Path $env:USERPROFILE ".rallydash"
$jks = Join-Path $dir "rallydash-release.jks"
$props = Join-Path $dir "signing.properties"
if (-not (Test-Path $jks) -or -not (Test-Path $props)) {
    throw "No release key on this PC ($jks and $props). Run this on the PC that has it."
}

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
function Invoke-Aws { $ErrorActionPreference = "Continue"; & aws @args --profile $AwsProfile --region $Region; if ($LASTEXITCODE -ne 0) { throw "aws $($args -join ' ') failed" } }

$bucket = "rallydash-keys-$($id.Account)"
$tmp = Join-Path ([IO.Path]::GetTempPath()) ("rdkey-" + [Guid]::NewGuid().ToString("N"))
New-Item -ItemType Directory -Path $tmp | Out-Null
try {
    # ---- the bucket, locked down (every setting is put again each time, in case one was changed)
    & { $ErrorActionPreference = "Continue"; & aws s3api head-bucket --bucket $bucket --profile $AwsProfile --region $Region 2>$null | Out-Null }
    if ($LASTEXITCODE -ne 0) {
        Invoke-Aws s3api create-bucket --bucket $bucket --create-bucket-configuration "LocationConstraint=$Region" | Out-Null
        Write-Host "Made the private bucket $bucket"
    }
    Invoke-Aws s3api put-public-access-block --bucket $bucket --public-access-block-configuration `
        "BlockPublicAcls=true,IgnorePublicAcls=true,BlockPublicPolicy=true,RestrictPublicBuckets=true"
    Invoke-Aws s3api put-bucket-ownership-controls --bucket $bucket --ownership-controls "Rules=[{ObjectOwnership=BucketOwnerEnforced}]"
    Invoke-Aws s3api put-bucket-versioning --bucket $bucket --versioning-configuration "Status=Enabled"
    $enc = Join-Path $tmp "enc.json"
    [IO.File]::WriteAllText($enc, '{"Rules":[{"ApplyServerSideEncryptionByDefault":{"SSEAlgorithm":"aws:kms"},"BucketKeyEnabled":true}]}')
    Invoke-Aws s3api put-bucket-encryption --bucket $bucket --server-side-encryption-configuration "file://$enc"
    $pol = Join-Path $tmp "policy.json"
    [IO.File]::WriteAllText($pol, (@{ Version = "2012-10-17"; Statement = @(@{ Sid = "HttpsOnly"; Effect = "Deny"; Principal = "*"; Action = "s3:*"
        Resource = @("arn:aws:s3:::$bucket", "arn:aws:s3:::$bucket/*"); Condition = @{ Bool = @{ "aws:SecureTransport" = "false" } } }) } | ConvertTo-Json -Depth 8))
    Invoke-Aws s3api put-bucket-policy --bucket $bucket --policy "file://$pol"

    # ---- already there? the same key is fine; a different one needs -Replace
    $mine = (Get-FileHash $jks -Algorithm SHA256).Hash
    $there = Join-Path $tmp "there.jks"
    & { $ErrorActionPreference = "Continue"; & aws s3 cp "s3://$bucket/release/rallydash-release.jks" $there --profile $AwsProfile --region $Region --only-show-errors 2>$null }
    if ($LASTEXITCODE -eq 0 -and (Test-Path $there)) {
        if ((Get-FileHash $there -Algorithm SHA256).Hash -eq $mine) {
            Write-Host "The key in $bucket is already this one: nothing to do." -ForegroundColor Green
            return
        }
        if (-not $Replace) {
            throw "$bucket holds a DIFFERENT release key. Builds signed with two keys can't update each other's apps. Use pull-release-key.ps1 to take that one, or -Replace if you really mean to retire it (the old one is kept as an older version)."
        }
        Write-Host "Replacing the key in $bucket (the old one stays as an older version)." -ForegroundColor Yellow
    }

    # ---- put it up: the key, and its settings without this PC's path (pull-release-key.ps1 writes its own)
    $p = Get-Content $props | Where-Object { $_ -notmatch '^\s*storeFile\s*=' }
    $p2 = Join-Path $tmp "signing.properties"
    [IO.File]::WriteAllText($p2, (($p -join "`n") + "`n"), (New-Object Text.UTF8Encoding $false))
    Invoke-Aws s3 cp $jks "s3://$bucket/release/rallydash-release.jks" --sse aws:kms --only-show-errors
    Invoke-Aws s3 cp $p2 "s3://$bucket/release/signing.properties" --sse aws:kms --only-show-errors
    Write-Host ""
    Write-Host "The release key is in s3://$bucket/release/ (private, encrypted, versioned)." -ForegroundColor Green
    Write-Host "  SHA-256 of the key file: $mine"
    Write-Host "On another PC: pull-release-key.ps1"
}
finally {
    Remove-Item -Recurse -Force $tmp -ErrorAction SilentlyContinue
}
