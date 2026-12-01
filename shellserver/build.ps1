# Build callcapture-daemon.jar (classes.dex) on Windows using JDK 21 + Android SDK,
# and copy it into app/src/main/assets/callcapture-daemon.jar.
$ErrorActionPreference = 'Stop'

$HERE = Split-Path -Parent $MyInvocation.MyCommand.Path
$ROOT = Split-Path -Parent $HERE
$SDK = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } elseif ($env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT } else { Join-Path $env:LOCALAPPDATA 'Android\Sdk' }

$ANDROID_PLATFORM = if ($env:ANDROID_PLATFORM) { $env:ANDROID_PLATFORM } else { '36' }
$BUILD_TOOLS = if ($env:BUILD_TOOLS) { $env:BUILD_TOOLS } else { '35.0.0' }

$ANDROID_JAR = Join-Path $SDK "platforms\android-$ANDROID_PLATFORM\android.jar"
$D8 = Join-Path $SDK "build-tools\$BUILD_TOOLS\d8.bat"

if (-not (Test-Path $ANDROID_JAR)) { throw "Missing $ANDROID_JAR" }
if (-not (Test-Path $D8)) { throw "Missing $D8" }

$javacCmd = Get-Command javac -ErrorAction SilentlyContinue
if (-not $javacCmd) { throw "javac not found on PATH" }
$JAVAC = $javacCmd.Source
$env:JAVA_HOME = Split-Path -Parent (Split-Path -Parent $JAVAC)

$OUT = Join-Path $HERE 'build'
$CLASSES = Join-Path $OUT 'classes'
$JAR = Join-Path $OUT 'callcapture-daemon.jar'
$ASSET_DIR = Join-Path $ROOT 'app\src\main\assets'
$ASSET_JAR = Join-Path $ASSET_DIR 'callcapture-daemon.jar'

if (Test-Path $OUT) { Remove-Item -Recurse -Force $OUT }
New-Item -ItemType Directory -Force -Path $CLASSES | Out-Null
New-Item -ItemType Directory -Force -Path $ASSET_DIR | Out-Null

$sources = @(Get-ChildItem (Join-Path $HERE 'src') -Recurse -Filter '*.java' | ForEach-Object { $_.FullName })
if ($sources.Count -eq 0) { throw "No Java sources found under $HERE\src" }
$sourcesFile = Join-Path $OUT 'sources.txt'
$sources | Set-Content -Path $sourcesFile -Encoding ascii

Write-Host "Compiling $($sources.Count) Java files against android-$ANDROID_PLATFORM..."
& $JAVAC --release 17 -nowarn -cp $ANDROID_JAR -d $CLASSES "@$sourcesFile"
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

$classFiles = @(Get-ChildItem $CLASSES -Recurse -Filter '*.class' | ForEach-Object { $_.FullName })
$classesFile = Join-Path $OUT 'classes.txt'
$classFiles | Set-Content -Path $classesFile -Encoding ascii

Write-Host "Dexing with build-tools $BUILD_TOOLS..."
& $D8 --lib $ANDROID_JAR --min-api 31 --output $JAR "@$classesFile"
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

Copy-Item -Force $JAR $ASSET_JAR

$size = (Get-Item $JAR).Length
Write-Host "Built $JAR ($size bytes) -> copied to $ASSET_JAR"
