$ErrorActionPreference = 'Stop'

$root = Split-Path -Parent $PSScriptRoot
$rustManifest = Join-Path $root "rust\verdeck-core\Cargo.toml"
$androidDir = Join-Path $root "android"
$keystorePropsPath = Join-Path $androidDir "keystore.properties"
$distDir = Join-Path $root "dist"

$env:JAVA_HOME = if ($env:JAVA_HOME) { $env:JAVA_HOME } else { "$env:USERPROFILE\.local\jdk-17" }
$env:ANDROID_HOME = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { "$env:LOCALAPPDATA\Android\Sdk" }
$env:ANDROID_SDK_ROOT = $env:ANDROID_HOME

$cargoBin = "$env:USERPROFILE\.cargo\bin"
$mingwBin = "$env:USERPROFILE\.local\mingw64\bin"
$gradleBin = "$env:USERPROFILE\.local\gradle-8.10.2\bin"
$env:Path = "$env:JAVA_HOME\bin;$cargoBin;$mingwBin;$gradleBin;$env:ANDROID_HOME\platform-tools;$env:Path"

$ndkRoot = Get-ChildItem (Join-Path $env:ANDROID_HOME "ndk") -Directory | Sort-Object Name -Descending | Select-Object -First 1
if (-not $ndkRoot) {
    throw "Android NDK not found under $env:ANDROID_HOME\ndk"
}
$llvmBin = Join-Path $ndkRoot.FullName "toolchains\llvm\prebuilt\windows-x86_64\bin"
$cc = Join-Path $llvmBin "aarch64-linux-android26-clang.cmd"
$ar = Join-Path $llvmBin "llvm-ar.exe"
if (-not (Test-Path $cc)) { throw "NDK clang not found: $cc" }
if (-not (Test-Path $ar)) { throw "NDK llvm-ar not found: $ar" }

$env:CC_aarch64_linux_android = $cc
$env:AR_aarch64_linux_android = $ar
$env:CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER = $cc
$env:CARGO_TARGET_AARCH64_LINUX_ANDROID_RUSTFLAGS = "-C link-arg=-Wl,-z,max-page-size=16384"

# Read signing configuration from android/keystore.properties or environment variables
$signingProps = @{}
if (Test-Path $keystorePropsPath) {
    Get-Content $keystorePropsPath | ForEach-Object {
        $line = $_.Trim()
        if ($line -and -not $line.StartsWith('#') -and $line.Contains('=')) {
            $idx = $line.IndexOf('=')
            $k = $line.Substring(0, $idx).Trim()
            $v = $line.Substring($idx + 1).Trim()
            $signingProps[$k] = $v
        }
    }
}

$storePathRaw = if ($signingProps['storeFile']) { $signingProps['storeFile'] } elseif ($env:VERDECK_KEYSTORE_PATH) { $env:VERDECK_KEYSTORE_PATH } else { $null }
$storePass = if ($signingProps['storePassword']) { $signingProps['storePassword'] } elseif ($env:VERDECK_STORE_PASSWORD) { $env:VERDECK_STORE_PASSWORD } else { $null }
$keyAlias = if ($signingProps['keyAlias']) { $signingProps['keyAlias'] } elseif ($env:VERDECK_KEY_ALIAS) { $env:VERDECK_KEY_ALIAS } else { "verdeck" }
$keyPass = if ($signingProps['keyPassword']) { $signingProps['keyPassword'] } elseif ($env:VERDECK_KEY_PASSWORD) { $env:VERDECK_KEY_PASSWORD } else { $storePass }

$keystoreFile = if ($storePathRaw) {
    if ([System.IO.Path]::IsPathRooted($storePathRaw)) { $storePathRaw } else { [System.IO.Path]::GetFullPath((Join-Path $androidDir $storePathRaw)) }
} else {
    Join-Path $root "keystore\verdeck-release.jks"
}

Write-Output "[1/5] Running Rust unit tests and clippy..."
& cargo test --manifest-path $rustManifest
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
& cargo clippy --manifest-path $rustManifest --all-targets -- -D warnings
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

Write-Output "[2/5] Cross-compiling Rust core for aarch64-linux-android (release)..."
& cargo build --manifest-path $rustManifest --release --target aarch64-linux-android
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

$soSource = Join-Path $root "rust\verdeck-core\target\aarch64-linux-android\release\libverdeck_core.so"
$jniOutDir = Join-Path $androidDir "app\src\main\jniLibs\arm64-v8a"
New-Item -ItemType Directory -Force -Path $jniOutDir | Out-Null
Copy-Item -Force $soSource (Join-Path $jniOutDir "libverdeck_core.so")
Write-Output ("Copied .so ({0:N2} MB)" -f ((Get-Item (Join-Path $jniOutDir "libverdeck_core.so")).Length / 1MB))

Write-Output "[3/5] Checking release signing keystore..."
if (-not (Test-Path $keystoreFile)) {
    if ([string]::IsNullOrWhiteSpace($storePass) -or [string]::IsNullOrWhiteSpace($keyPass)) {
        Write-Warning "Keystore not found ($keystoreFile) and no signing passwords configured in android/keystore.properties or VERDECK_STORE_PASSWORD. Building unsigned release APK."
    } else {
        New-Item -ItemType Directory -Force -Path (Split-Path -Parent $keystoreFile) | Out-Null
        & "$env:JAVA_HOME\bin\keytool.exe" -genkeypair -v `
            -keystore $keystoreFile `
            -storepass $storePass `
            -alias $keyAlias `
            -keypass $keyPass `
            -keyalg RSA -keysize 2048 -validity 10000 `
            -dname "CN=VerDeck, OU=Mobile, O=VerDeck, L=Local, S=Local, C=CN"
        if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
    }
}

Write-Output "[4/5] Running Android unit tests, lint, and Release APK build..."
Push-Location $androidDir
try {
    $gradlew = Join-Path $androidDir "gradlew.bat"
    if (Test-Path $gradlew) {
        & $gradlew --no-daemon testDebugUnitTest lintRelease assembleRelease
    } else {
        & gradle --no-daemon testDebugUnitTest lintRelease assembleRelease
    }
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
} finally {
    Pop-Location
}

Write-Output "[5/5] Packaging final APK to dist/..."
New-Item -ItemType Directory -Force -Path $distDir | Out-Null
$apkSigned = Join-Path $androidDir "app\build\outputs\apk\release\app-release.apk"
$apkUnsigned = Join-Path $androidDir "app\build\outputs\apk\release\app-release-unsigned.apk"
$apkSource = if (Test-Path $apkSigned) { $apkSigned } elseif (Test-Path $apkUnsigned) { $apkUnsigned } else { throw "No release APK found under app\build\outputs\apk\release" }
$outName = if (Test-Path $apkSigned) { "verdeck-release.apk" } else { "verdeck-release-unsigned.apk" }
$apkDist = Join-Path $distDir $outName
Copy-Item -Force $apkSource $apkDist

$item = Get-Item $apkDist
$hash = (Get-FileHash $apkDist -Algorithm SHA256).Hash
Write-Output ("APK ready: {0}" -f $apkDist)
Write-Output ("Size: {0:N2} MB ({1} bytes)" -f ($item.Length / 1MB), $item.Length)
Write-Output ("SHA256: {0}" -f $hash)
