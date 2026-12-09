[CmdletBinding()]
param([string]$SdkRoot = $(if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { $env:ANDROID_SDK_ROOT }))

$ErrorActionPreference = 'Stop'
if (-not $SdkRoot) {
    throw 'Set ANDROID_HOME or pass -SdkRoot with Android platform 35 and build-tools 35.0.0 installed.'
}
$sdk = (Resolve-Path -LiteralPath $SdkRoot).Path
$platform = (Resolve-Path -LiteralPath (Join-Path $sdk 'platforms/android-35/android.jar')).Path
$tools = (Resolve-Path -LiteralPath (Join-Path $sdk 'build-tools/35.0.0')).Path
$jdk = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin' } else { Split-Path (Get-Command javac.exe).Source }
$java = Join-Path $jdk 'java.exe'

function Run([string]$Program) {
    & $Program @args
    if ($LASTEXITCODE -ne 0) { throw "$(Split-Path -Leaf $Program) exited with code $LASTEXITCODE" }
}

$project = $PSScriptRoot
$tempRoot = (Resolve-Path -LiteralPath ([IO.Path]::GetTempPath())).Path
$stage = Join-Path $tempRoot ('houche-build-' + [Guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $stage | Out-Null
$debugKey = Join-Path ([Environment]::GetFolderPath('UserProfile')) '.android/debug.keystore'
if (-not (Test-Path -LiteralPath $debugKey)) {
    New-Item -ItemType Directory -Path (Split-Path -Parent $debugKey) -Force | Out-Null
    Run (Join-Path $jdk 'keytool.exe') '-genkeypair' '-keystore' $debugKey '-alias' 'androiddebugkey' '-storepass' 'android' '-keypass' 'android' '-keyalg' 'RSA' '-keysize' '2048' '-validity' '10000' '-dname' 'CN=Android Debug,O=Android,C=US'
}

Push-Location -LiteralPath $stage
try {
    # Windows SDK executables handle relative input paths when the project path contains non-ASCII characters.
    Copy-Item -Path (Join-Path $project 'app/src/main/*') -Destination '.' -Recurse
    Copy-Item -LiteralPath (Join-Path $project 'licenses') -Destination 'assets/licenses' -Recurse
    New-Item -ItemType Directory -Path 'classes','dex','generated' | Out-Null
    Run (Join-Path $tools 'aapt2.exe') 'compile' '--dir' 'res' '-o' 'compiled.zip'
    Run (Join-Path $tools 'aapt2.exe') 'link' '-I' $platform '--manifest' 'AndroidManifest.xml' '-A' 'assets' '--java' 'generated' '-o' 'unsigned.apk' 'compiled.zip'
    $sources = @(Get-ChildItem -LiteralPath 'java','generated' -Filter '*.java' -Recurse | ForEach-Object {
        Resolve-Path -LiteralPath $_.FullName -Relative
    })
    Run (Join-Path $jdk 'javac.exe') '--release' '8' '-encoding' 'UTF-8' '-cp' $platform '-d' 'classes' @sources
    Run (Join-Path $jdk 'jar.exe') 'cf' 'classes.jar' '-C' 'classes' '.'
    Run $java '-cp' (Join-Path $tools 'lib/d8.jar') 'com.android.tools.r8.D8' '--min-api' '23' '--lib' $platform '--output' 'dex' 'classes.jar'
    Run (Join-Path $jdk 'jar.exe') 'uf' 'unsigned.apk' '-C' 'dex' 'classes.dex'
    Run (Join-Path $tools 'zipalign.exe') '-f' '4' 'unsigned.apk' 'aligned.apk'
    Run $java '-jar' (Join-Path $tools 'lib/apksigner.jar') 'sign' '--ks' $debugKey '--ks-key-alias' 'androiddebugkey' '--ks-pass' 'pass:android' '--key-pass' 'pass:android' '--out' 'houche.apk' 'aligned.apk'
    Run $java '-jar' (Join-Path $tools 'lib/apksigner.jar') 'verify' '--verbose' 'houche.apk'
    $dist = Join-Path $project 'dist'
    New-Item -ItemType Directory -Path $dist -Force | Out-Null
    $manifest = [xml](Get-Content -Raw -Encoding UTF8 -LiteralPath 'AndroidManifest.xml')
    $version = $manifest.DocumentElement.GetAttribute('versionName', 'http://schemas.android.com/apk/res/android')
    $output = Join-Path $dist "houche-android-$version.apk"
    Copy-Item -LiteralPath 'houche.apk' -Destination $output
    Get-Item -LiteralPath $output | Select-Object FullName, Length
} finally {
    Pop-Location
    $resolved = (Resolve-Path -LiteralPath $stage).Path
    if ((Split-Path -Parent $resolved) -eq $tempRoot -and (Split-Path -Leaf $resolved) -match '^houche-build-[a-f0-9]{32}$') {
        Remove-Item -LiteralPath $resolved -Recurse -Force
    }
}
