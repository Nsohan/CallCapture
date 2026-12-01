<#
.SYNOPSIS
    CallCapture Automated Release Script for PowerShell

.DESCRIPTION
    1. Reads versionName from app/build.gradle.kts (or -Version override).
    2. Builds :shellserver daemon jar (shellserver/build.ps1).
    3. Builds :app:assembleRelease and signs APK with apksigner into dist/.
    4. Reads RELEASE_NOTES_v<version>.md.
    5. Creates annotated git tag v<version> and pushes branch + tag to origin.
    6. Creates GitHub Release and uploads CallCapture-v<version>.apk via GitHub REST API.
#>

[CmdletBinding()]
param(
    [string]$Version,
    [string]$NotesFile,
    [string]$Token,
    [string]$Keystore,
    [string]$KeystorePass = "android",
    [string]$KeyAlias = "androiddebugkey",
    [switch]$Draft,
    [switch]$PreRelease,
    [switch]$SkipBuild,
    [switch]$SkipPush,
    [switch]$DryRun
)

$ErrorActionPreference = "Stop"

function Write-Step { param([string]$msg) Write-Host "`n[+] $msg" -ForegroundColor Cyan }
function Write-Success { param([string]$msg) Write-Host "[OK] $msg" -ForegroundColor Green }
function Write-Warn { param([string]$msg) Write-Host "[!] $msg" -ForegroundColor Yellow }
function Write-Err { param([string]$msg) Write-Host "[X] $msg" -ForegroundColor Red }
function Write-Info { param([string]$msg) Write-Host "    $msg" -ForegroundColor Gray }

$ROOT = Split-Path -Parent $MyInvocation.MyCommand.Path
Set-Location $ROOT

$repoOwner = "Nsohan"
$repoName = "CallCapture"
$productName = "CallCapture"

# 1. Resolve version
if (-not $Version) {
    $gradleContent = Get-Content (Join-Path $ROOT "app\build.gradle.kts") -Raw
    $m = [regex]::Match($gradleContent, 'versionName\s*=\s*"([^"]+)"')
    if (-not $m.Success) { throw "Could not detect versionName from app/build.gradle.kts" }
    $Version = $m.Groups[1].Value.Trim()
}
$tagName = "v$Version"
Write-Step "Preparing release $tagName for $repoOwner/$repoName"

# 2. Build daemon + release APK
$distDir = Join-Path $ROOT "dist"
New-Item -ItemType Directory -Force -Path $distDir | Out-Null
$versionedApk = Join-Path $distDir "$productName-$tagName.apk"
$standardApk = Join-Path $distDir "$productName.apk"

if (-not $SkipBuild) {
    Write-Step "Building :shellserver daemon jar..."
    & powershell -ExecutionPolicy Bypass -File (Join-Path $ROOT "shellserver\build.ps1")
    if ($LASTEXITCODE -ne 0) { throw "shellserver/build.ps1 failed" }

    Write-Step "Building :app:assembleRelease..."
    & .\gradlew.bat :app:assembleRelease --no-daemon
    if ($LASTEXITCODE -ne 0) { throw "Gradle assembleRelease failed" }

    $unsignedApk = Join-Path $ROOT "app\build\outputs\apk\release\app-release-unsigned.apk"
    if (-not (Test-Path $unsignedApk)) { throw "Missing $unsignedApk" }

    $SDK = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } elseif ($env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT } else { Join-Path $env:LOCALAPPDATA 'Android\Sdk' }
    $apksigner = Join-Path $SDK "build-tools\35.0.0\apksigner.bat"
    if (-not (Test-Path $apksigner)) { throw "Missing $apksigner" }

    if (-not $Keystore) {
        $Keystore = Join-Path $env:USERPROFILE ".android\debug.keystore"
    }
    if (-not (Test-Path $Keystore)) {
        throw "Keystore not found at $Keystore"
    }

    Write-Step "Signing release APK with apksigner..."
    Copy-Item -Force $unsignedApk $versionedApk
    & $apksigner sign --ks $Keystore --ks-pass "pass:$KeystorePass" --ks-key-alias $KeyAlias --key-pass "pass:$KeystorePass" --out $versionedApk $versionedApk
    if ($LASTEXITCODE -ne 0) { throw "apksigner failed" }

    Copy-Item -Force $versionedApk $standardApk
    $sizeMb = [math]::Round((Get-Item $versionedApk).Length / 1MB, 2)
    Write-Success "Signed $versionedApk ($sizeMb MB)"
} else {
    if (-not (Test-Path $versionedApk)) { throw "SkipBuild set but $versionedApk does not exist" }
}

# 3. Release notes
if (-not $NotesFile) {
    $NotesFile = Join-Path $ROOT "RELEASE_NOTES_$tagName.md"
}
if (Test-Path $NotesFile) {
    $releaseNotes = Get-Content $NotesFile -Raw -Encoding UTF8
    Write-Info "Loaded release notes from $NotesFile"
} else {
    $releaseNotes = "Release $tagName"
    Write-Warn "No $NotesFile found; using fallback notes."
}

# 4. Tag & Push
$existingTag = git tag -l $tagName
if (-not $existingTag) {
    if ($DryRun) {
        Write-Info "[DryRun] Would create tag $tagName"
    } else {
        git tag -a $tagName -m "Release $tagName"
        Write-Success "Created git tag $tagName"
    }
} else {
    Write-Info "Tag $tagName already exists locally."
}

if ($SkipPush) {
    Write-Info "Skipping push & GitHub Release (-SkipPush)."
    exit 0
}

$currentBranch = (git branch --show-current).Trim()
if (-not $currentBranch) { $currentBranch = "main" }

if ($DryRun) {
    Write-Info "[DryRun] Would push origin/$currentBranch and tag $tagName"
    exit 0
}

Write-Step "Pushing commits and tag $tagName to origin..."
git push origin $currentBranch
git push origin $tagName
if ($LASTEXITCODE -ne 0) {
    git push origin $tagName --force
}
Write-Success "Pushed $currentBranch and $tagName"

# 5. GitHub Release API
Write-Step "Publishing GitHub Release..."
$githubToken = $Token
if (-not $githubToken -and $env:GITHUB_TOKEN) { $githubToken = $env:GITHUB_TOKEN }
if (-not $githubToken -and $env:GH_TOKEN) { $githubToken = $env:GH_TOKEN }
if (-not $githubToken) {
    try {
        $credInput = "protocol=https`nhost=github.com`n`n"
        $credOut = $credInput | git credential fill 2>$null
        $match = [regex]::Match($credOut, 'password=(.+)')
        if ($match.Success) { $githubToken = $match.Groups[1].Value.Trim() }
    } catch {}
}

if (-not $githubToken) {
    throw "No GitHub token found via -Token, GITHUB_TOKEN, or git credential fill"
}

$releaseApiUrl = "https://api.github.com/repos/$repoOwner/$repoName/releases"
$tagApiUrl = "$releaseApiUrl/tags/$tagName"

$existingRelease = $null
$getJson = & curl.exe -s -H "Authorization: Bearer $githubToken" -H "Accept: application/vnd.github+json" "$tagApiUrl"
if ($getJson) {
    try {
        $parsed = $getJson | ConvertFrom-Json
        if ($parsed.id) { $existingRelease = $parsed }
    } catch {}
}

$targetReleaseId = $null
$htmlUrl = $null

if ($null -eq $existingRelease) {
    $payload = @{
        tag_name         = $tagName
        target_commitish = $currentBranch
        name             = "$productName $tagName"
        body             = $releaseNotes
        draft            = [bool]$Draft
        prerelease       = [bool]$PreRelease
    } | ConvertTo-Json -Depth 10

    $tmpJson = [System.IO.Path]::GetTempFileName()
    $respFile = [System.IO.Path]::GetTempFileName()
    [System.IO.File]::WriteAllBytes($tmpJson, ([System.Text.UTF8Encoding]::new($false)).GetBytes($payload))

    curl.exe -s -S -o ($respFile.Replace('\', '/')) `
        -H "Authorization: Bearer $githubToken" `
        -H "User-Agent: CallCapture-Release" `
        -H "Accept: application/vnd.github+json" `
        -H "Content-Type: application/json" `
        --data-binary "@$($tmpJson.Replace('\', '/'))" `
        "$releaseApiUrl"

    $createResp = [System.IO.File]::ReadAllText($respFile, [System.Text.Encoding]::UTF8)
    Remove-Item $tmpJson, $respFile -Force -ErrorAction SilentlyContinue
    $newRel = $createResp | ConvertFrom-Json
    if (-not $newRel.id) { throw "Failed to create release: $createResp" }
    $targetReleaseId = $newRel.id
    $htmlUrl = $newRel.html_url
    Write-Success "Created release ID $targetReleaseId"
} else {
    $targetReleaseId = $existingRelease.id
    $htmlUrl = $existingRelease.html_url
    Write-Info "Using existing release ID $targetReleaseId"
}

# Upload APK assets
$assetsResp = & curl.exe -s -H "Authorization: Bearer $githubToken" -H "Accept: application/vnd.github+json" "$releaseApiUrl/$targetReleaseId/assets"
$existingAssets = @()
try { $existingAssets = $assetsResp | ConvertFrom-Json } catch {}

foreach ($assetPath in @($versionedApk, $standardApk)) {
    $assetName = Split-Path -Leaf $assetPath
    $dup = $existingAssets | Where-Object { $_.name -eq $assetName }
    if ($dup) {
        Write-Info "Deleting existing asset $assetName (ID: $($dup.id))..."
        & curl.exe -s -X DELETE -H "Authorization: Bearer $githubToken" -H "Accept: application/vnd.github+json" "$releaseApiUrl/assets/$($dup.id)" | Out-Null
    }
    Write-Info "Uploading $assetName..."
    $uploadUrl = "https://uploads.github.com/repos/$repoOwner/$repoName/releases/$targetReleaseId/assets?name=$([uri]::EscapeDataString($assetName))"
    $uploadOut = & curl.exe -s -S -X POST `
        -H "Authorization: Bearer $githubToken" `
        -H "User-Agent: CallCapture-Release" `
        -H "Accept: application/vnd.github+json" `
        -H "Content-Type: application/vnd.android.package-archive" `
        --data-binary "@$($assetPath.Replace('\', '/'))" `
        "$uploadUrl"
    $uploaded = $uploadOut | ConvertFrom-Json
    if (-not $uploaded.id) { throw "Failed to upload $assetName`: $uploadOut" }
    Write-Success "Uploaded $assetName ($($uploaded.size) bytes)"
}

Write-Host "`nRelease published: $htmlUrl" -ForegroundColor Green
