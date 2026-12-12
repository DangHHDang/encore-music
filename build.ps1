# Builds EncoreMusic.apk for the BlackBerry 10 Android runtime (Android 4.3 / API 18).
# The user version (v1) is packaged as com.encoremusic, so it installs next to the internal build (v2, com.tune10).
# Usage: powershell -ExecutionPolicy Bypass -File build.ps1
$ErrorActionPreference = 'Stop'

$Root  = $PSScriptRoot
$Jdk   = 'D:\android\jdk-17.0.21.1+2'
$Sdk   = 'D:\android\sdk'
$Bt    = "$Sdk\build-tools\35.0.1"
$AndroidJar = "$Sdk\platforms\android-18\android.jar"
$App   = "$Root\app"
$Out   = "$Root\build"
$Keystore = "$Root\keystore\tune10-debug.keystore"
$KsPass = 'tune10debug'
$VersionCode = 48
$VersionName = '0.6.39'

function Invoke-Tool {
    param([string]$Exe, [string[]]$ToolArgs)
    & $Exe @ToolArgs
    if ($LASTEXITCODE -ne 0) { throw "$([IO.Path]::GetFileName($Exe)) failed with exit code $LASTEXITCODE" }
}

$env:JAVA_HOME = $Jdk
$java = "$Jdk\bin\java.exe"

if (Test-Path $Out) { Remove-Item -Recurse -Force $Out }
New-Item -ItemType Directory -Force "$Out\gen", "$Out\classes", "$Out\dex" | Out-Null

Write-Host '[1/6] Compiling resources'
Invoke-Tool "$Bt\aapt2.exe" @('compile', '--dir', "$App\res", '-o', "$Out\res.zip")
Invoke-Tool "$Bt\aapt2.exe" @('link', '-o', "$Out\app.unaligned.apk", '-I', $AndroidJar,
    '--manifest', "$App\AndroidManifest.xml", '--rename-manifest-package', 'com.encoremusic', '--java', "$Out\gen",
    '--min-sdk-version', '18', '--target-sdk-version', '18',
    '--version-code', "$VersionCode", '--version-name', $VersionName, "$Out\res.zip")

Write-Host '[2/6] Compiling Java (against the API 18 android.jar, so newer APIs fail to compile)'
$sources = @(Get-ChildItem -Recurse "$App\src", "$Out\gen" -Filter *.java | ForEach-Object { $_.FullName })
$sources | Set-Content -Encoding ascii "$Out\sources.txt"
Invoke-Tool "$Jdk\bin\javac.exe" @('-source', '8', '-target', '8', '-Xlint:-options', '-encoding', 'UTF-8',
    '-bootclasspath', $AndroidJar, '-classpath', "$Bt\core-lambda-stubs.jar",
    '-d', "$Out\classes", "@$Out\sources.txt")

Write-Host '[3/6] Dexing'
$classes = @(Get-ChildItem -Recurse "$Out\classes" -Filter *.class | ForEach-Object { $_.FullName })
$classes | Set-Content -Encoding ascii "$Out\classes.txt"
Invoke-Tool $java @('-cp', "$Bt\lib\d8.jar", 'com.android.tools.r8.D8', '--release', '--min-api', '18',
    '--lib', $AndroidJar, '--output', "$Out\dex", "@$Out\classes.txt")

Write-Host '[4/6] Packaging'
Add-Type -AssemblyName System.IO.Compression, System.IO.Compression.FileSystem
$zip = [IO.Compression.ZipFile]::Open("$Out\app.unaligned.apk", 'Update')
try {
    [IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, "$Out\dex\classes.dex", 'classes.dex') | Out-Null
} finally { $zip.Dispose() }
Invoke-Tool "$Bt\zipalign.exe" @('-f', '-p', '4', "$Out\app.unaligned.apk", "$Out\app.aligned.apk")

Write-Host '[5/6] Signing'
if (-not (Test-Path $Keystore)) {
    New-Item -ItemType Directory -Force (Split-Path $Keystore) | Out-Null
    Invoke-Tool "$Jdk\bin\keytool.exe" @('-genkeypair', '-keystore', $Keystore, '-storepass', $KsPass,
        '-keypass', $KsPass, '-alias', 'tune10', '-keyalg', 'RSA', '-keysize', '2048', '-validity', '10000',
        '-dname', 'CN=Tune10 Debug')
}
# --min-sdk-version 17 forces SHA-1 JAR (v1) signatures, the scheme the BB10 runtime is sure to verify.
Invoke-Tool $java @('-jar', "$Bt\lib\apksigner.jar", 'sign', '--ks', $Keystore, '--ks-pass', "pass:$KsPass",
    '--ks-key-alias', 'tune10', '--min-sdk-version', '17', '--v1-signing-enabled', 'true',
    '--v2-signing-enabled', 'true', '--out', "$Out\EncoreMusic.apk", "$Out\app.aligned.apk")

Write-Host '[6/6] Verifying'
Invoke-Tool $java @('-jar', "$Bt\lib\apksigner.jar", 'verify', '--min-sdk-version', '17', "$Out\EncoreMusic.apk")

$apk = Get-Item "$Out\EncoreMusic.apk"
Write-Host ("Done: {0} ({1:N0} KB)" -f $apk.FullName, ($apk.Length / 1KB))
