param(
    [string]$SdkRoot = "",
    [string]$Configuration = "debug"
)

$ErrorActionPreference = "Stop"

if ([string]::IsNullOrWhiteSpace($SdkRoot)) {
    if (![string]::IsNullOrWhiteSpace($env:ANDROID_SDK_ROOT)) {
        $SdkRoot = $env:ANDROID_SDK_ROOT
    } elseif (![string]::IsNullOrWhiteSpace($env:ANDROID_HOME)) {
        $SdkRoot = $env:ANDROID_HOME
    } else {
        throw "Android SDK not found. Set ANDROID_SDK_ROOT or pass -SdkRoot."
    }
}

$ProjectRoot = Split-Path -Parent $MyInvocation.MyCommand.Path
$BuildDir = Join-Path $ProjectRoot "build"
$GeneratedDir = Join-Path $BuildDir "generated"
$ClassesDir = Join-Path $BuildDir "classes"
$ClassesJar = Join-Path $BuildDir "classes.jar"
$DexDir = Join-Path $BuildDir "dex"
$CompiledResDir = Join-Path $BuildDir "compiled-res"
$UnsignedApk = Join-Path $BuildDir "music_decode-unsigned.apk"
$AlignedApk = Join-Path $BuildDir "music_decode-aligned.apk"
$OutputApk = Join-Path $BuildDir "music_decode-debug.apk"
$Keystore = Join-Path $BuildDir "debug.keystore"
$XzJar = Join-Path $ProjectRoot "libs\xz-1.10.jar"

$AndroidJar = Join-Path $SdkRoot "platforms\android-35\android.jar"
$Aapt2 = Join-Path $SdkRoot "build-tools\35.0.0\aapt2.exe"
$D8 = Join-Path $SdkRoot "build-tools\35.0.0\d8.bat"
$Zipalign = Join-Path $SdkRoot "build-tools\35.0.0\zipalign.exe"
$ApkSigner = Join-Path $SdkRoot "build-tools\35.0.0\apksigner.bat"

foreach ($Path in @($AndroidJar, $Aapt2, $D8, $Zipalign, $ApkSigner, $XzJar)) {
    if (!(Test-Path $Path)) {
        throw "Missing Android build tool: $Path"
    }
}

Remove-Item -LiteralPath $BuildDir -Recurse -Force -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force -Path $GeneratedDir, $ClassesDir, $DexDir, $CompiledResDir | Out-Null

Write-Host "[1/6] Compile resources"
& $Aapt2 compile --dir (Join-Path $ProjectRoot "res") -o $CompiledResDir
if ($LASTEXITCODE -ne 0) { throw "aapt2 compile failed" }

Write-Host "[2/6] Link resources"
$FlatResources = Get-ChildItem -LiteralPath $CompiledResDir -Filter *.flat -Recurse | ForEach-Object { $_.FullName }
& $Aapt2 link `
    -o $UnsignedApk `
    -I $AndroidJar `
    --manifest (Join-Path $ProjectRoot "AndroidManifest.xml") `
    --java $GeneratedDir `
    --min-sdk-version 23 `
    --target-sdk-version 35 `
    --version-code 1 `
    --version-name 1.0 `
    -A (Join-Path $ProjectRoot "assets") `
    $FlatResources
if ($LASTEXITCODE -ne 0) { throw "aapt2 link failed" }

Write-Host "[3/6] Compile Java"
$JavaFiles = @()
$JavaFiles += Get-ChildItem -LiteralPath (Join-Path $ProjectRoot "src") -Filter *.java -Recurse | ForEach-Object { $_.FullName }
$JavaFiles += Get-ChildItem -LiteralPath $GeneratedDir -Filter *.java -Recurse | ForEach-Object { $_.FullName }
& javac -encoding UTF-8 -source 1.8 -target 1.8 -bootclasspath $AndroidJar -classpath $XzJar -d $ClassesDir $JavaFiles
if ($LASTEXITCODE -ne 0) { throw "javac failed" }

Write-Host "[4/6] Generate dex"
Push-Location $ClassesDir
try {
    & jar cf $ClassesJar .
    if ($LASTEXITCODE -ne 0) { throw "jar classes failed" }
} finally {
    Pop-Location
}
& $D8 --lib $AndroidJar --min-api 23 --output $DexDir $ClassesJar $XzJar
if ($LASTEXITCODE -ne 0) { throw "d8 failed" }

Write-Host "[5/6] Package APK"
Push-Location $DexDir
try {
    & jar uf $UnsignedApk classes.dex
    if ($LASTEXITCODE -ne 0) { throw "jar update failed" }
} finally {
    Pop-Location
}

& $Zipalign -f 4 $UnsignedApk $AlignedApk
if ($LASTEXITCODE -ne 0) { throw "zipalign failed" }

if (!(Test-Path $Keystore)) {
    Write-Host "[debug] Generate debug signing key"
    & keytool -genkeypair `
        -keystore $Keystore `
        -storepass android `
        -keypass android `
        -alias androiddebugkey `
        -keyalg RSA `
        -keysize 2048 `
        -validity 10000 `
        -dname "CN=Android Debug,O=Android,C=US"
    if ($LASTEXITCODE -ne 0) { throw "keytool failed" }
}

Write-Host "[6/6] Sign APK"
& $ApkSigner sign `
    --ks $Keystore `
    --ks-pass pass:android `
    --key-pass pass:android `
    --out $OutputApk `
    $AlignedApk
if ($LASTEXITCODE -ne 0) { throw "apksigner failed" }

& $ApkSigner verify $OutputApk
if ($LASTEXITCODE -ne 0) { throw "apksigner verify failed" }

Write-Host "APK generated: $OutputApk"
