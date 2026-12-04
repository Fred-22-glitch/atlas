param(
    [string]$NdkPath = "C:\Android\sdk\ndk\29.0.14206865",
    [string]$CmakeBin = "C:\Android\sdk\cmake\3.31.6\bin",
    [string]$WorkDir = "C:\Users\Alfredo\.gemini\antigravity\scratch\atlas_llama_build"
)

$ErrorActionPreference = "Stop"
$ProjectRoot = Split-Path -Parent $PSScriptRoot
$LlamaDir = Join-Path $WorkDir "llama.cpp"
$SrcDir = Join-Path $WorkDir "jni_src"
$BuildDir = Join-Path $WorkDir "build-arm64-v8a"
$OutDir = Join-Path $ProjectRoot "app\src\main\jniLibs\arm64-v8a"

if (-not (Test-Path $LlamaDir)) {
    git clone --depth 1 https://github.com/ggml-org/llama.cpp.git $LlamaDir
}

New-Item -ItemType Directory -Force -Path $SrcDir | Out-Null
Copy-Item -LiteralPath (Join-Path $ProjectRoot "app\src\main\cpp\CMakeLists.txt") -Destination $SrcDir -Force
Copy-Item -LiteralPath (Join-Path $ProjectRoot "app\src\main\cpp\atlas_llama_jni.cpp") -Destination $SrcDir -Force

$cmake = Join-Path $CmakeBin "cmake.exe"
$ninja = Join-Path $CmakeBin "ninja.exe"
$toolchain = Join-Path $NdkPath "build\cmake\android.toolchain.cmake"

& $cmake -G Ninja `
    -S $SrcDir `
    -B $BuildDir `
    -DCMAKE_MAKE_PROGRAM="$ninja" `
    -DCMAKE_TOOLCHAIN_FILE="$toolchain" `
    -DANDROID_ABI=arm64-v8a `
    -DANDROID_PLATFORM=android-26 `
    -DANDROID_STL=c++_static `
    -DCMAKE_BUILD_TYPE=Release `
    -DLLAMA_CPP_DIR="$LlamaDir"

if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

& $cmake --build $BuildDir --target atlas_llama -j
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

$strip = Join-Path $NdkPath "toolchains\llvm\prebuilt\windows-x86_64\bin\llvm-strip.exe"
$builtSo = Join-Path $BuildDir "libatlas_llama.so"
if (Test-Path $strip) {
    & $strip --strip-unneeded $builtSo
}

New-Item -ItemType Directory -Force -Path $OutDir | Out-Null
Copy-Item -LiteralPath $builtSo -Destination (Join-Path $OutDir "libatlas_llama.so") -Force
Write-Output "Biblioteca compilada em: $(Join-Path $OutDir 'libatlas_llama.so')"
