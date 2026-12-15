# Builds the remote VPN engine (libsingbox.so) from a pinned sing-box source.
# The ELF is intentionally not stored in git: it must be reproducible from source.
# NOTE: keep this file ASCII-only: Windows PowerShell 5.1 reads scripts as ANSI.
[CmdletBinding()]
param(
    [string]$GoExe = ''
)

$ErrorActionPreference = 'Stop'
$Tag = 'v1.14.8'
$Commit = 'b5576563db0e9cd475f2140d40c269e99dab0085'
$Toolchain = 'go1.26.0'
$RepoRoot = Split-Path -Parent $PSScriptRoot
$Src = Join-Path $RepoRoot 'build\singbox-src'
$OutRoot = Join-Path $RepoRoot 'app\build\singboxLibs'

if (-not $GoExe) {
    $cmd = Get-Command go -ErrorAction SilentlyContinue
    if ($cmd) { $GoExe = $cmd.Source }
    elseif (Test-Path 'C:\Dev\go\bin\go.exe') { $GoExe = 'C:\Dev\go\bin\go.exe' }
    elseif (Test-Path 'C:\Program Files\Go\bin\go.exe') { $GoExe = 'C:\Program Files\Go\bin\go.exe' }
    else { throw 'Go not found. Install Go 1.26+ or pass -GoExe.' }
}

$sdk = $env:ANDROID_SDK_ROOT
if (-not $sdk) { $sdk = $env:ANDROID_HOME }
if (-not $sdk -and (Test-Path 'C:\Dev\sdk')) { $sdk = 'C:\Dev\sdk' }
$ndk = $env:ANDROID_NDK_ROOT
if (-not $ndk -and $sdk) {
    $fixed = Join-Path $sdk 'ndk\27.0.12077973'
    if (Test-Path -LiteralPath $fixed) {
        $ndk = $fixed
    }
    elseif (Test-Path -LiteralPath (Join-Path $sdk 'ndk')) {
        $ndk = (Get-ChildItem (Join-Path $sdk 'ndk') -Directory | Sort-Object { [version]$_.Name } -Descending | Select-Object -First 1).FullName
    }
}
if (-not $ndk -or -not (Test-Path -LiteralPath $ndk)) {
    throw 'Android NDK not found. Set ANDROID_NDK_ROOT (NDK 27 is required).'
}
$Armv7Clang = Join-Path $ndk 'toolchains\llvm\prebuilt\windows-x86_64\bin\armv7a-linux-androideabi26-clang.cmd'
if (-not (Test-Path -LiteralPath $Armv7Clang)) {
    throw "NDK armv7 clang not found: $Armv7Clang"
}
$ReadElf = Join-Path $ndk 'toolchains\llvm\prebuilt\windows-x86_64\bin\llvm-readelf.exe'

if (-not (Test-Path -LiteralPath (Join-Path $Src 'go.mod'))) {
    if (Test-Path -LiteralPath $Src) { Remove-Item -LiteralPath $Src -Recurse -Force }
    New-Item -ItemType Directory -Force -Path (Split-Path -Parent $Src) | Out-Null
    & git clone --depth 1 --branch $Tag https://github.com/SagerNet/sing-box $Src
    if ($LASTEXITCODE -ne 0) { throw "git clone sing-box failed ($LASTEXITCODE)" }
}

$actual = (& git -C $Src rev-parse HEAD 2>$null).Trim()
if ($actual -ne $Commit) {
    & git -C $Src fetch --depth 1 origin $Commit
    if ($LASTEXITCODE -ne 0) { throw "git fetch sing-box failed ($LASTEXITCODE)" }
    & git -C $Src checkout --detach $Commit
    if ($LASTEXITCODE -ne 0) { throw "git checkout sing-box failed ($LASTEXITCODE)" }
    $actual = (& git -C $Src rev-parse HEAD 2>$null).Trim()
}
if ($actual -ne $Commit) { throw "Wrong sing-box commit: $actual (expected $Commit)" }
$dirty = & git -C $Src status --porcelain --untracked-files=no
if ($dirty) { throw "sing-box source is dirty: $Src" }

# The same reduced feature set as the previously shipped binary. The full
# upstream tag set adds Tailscale, gVisor, OpenVPN and other unused services.
$Tags = 'with_quic,with_utls,with_wireguard'
$BaseLd = (Get-Content (Join-Path $Src 'release\LDFLAGS') -Raw).Trim()
$LdFlags = "-X github.com/sagernet/sing-box/constant.Version=$($Tag.TrimStart('v')) $BaseLd -s -w -buildid="

$saved = @{}
foreach ($name in @('GOOS', 'GOARCH', 'GOARM', 'CGO_ENABLED', 'GOTOOLCHAIN', 'CC', 'CGO_LDFLAGS')) {
    $saved[$name] = [Environment]::GetEnvironmentVariable($name, 'Process')
}

$targets = @(
    @{ Abi = 'arm64-v8a'; GoArch = 'arm64'; GoArm = '' },
    @{ Abi = 'armeabi-v7a'; GoArch = 'arm'; GoArm = '7' }
)

try {
    $env:GOOS = 'android'
    $env:GOTOOLCHAIN = $Toolchain
    foreach ($target in $targets) {
        $outDir = Join-Path $OutRoot $target.Abi
        New-Item -ItemType Directory -Force -Path $outDir | Out-Null
        $out = Join-Path $outDir 'libsingbox.so'
        if (Test-Path -LiteralPath $out) { Remove-Item -LiteralPath $out -Force }
        $env:GOARCH = $target.GoArch
        $env:GOARM = $target.GoArm
        if ($target.Abi -eq 'armeabi-v7a') {
            # Go 1.26 requires external (cgo) linking for android/arm. Only
            # runtime/cgo is used; 16K alignment is passed to the NDK linker.
            $env:CGO_ENABLED = '1'
            $env:CC = $Armv7Clang
            $env:CGO_LDFLAGS = '-Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384'
        }
        else {
            $env:CGO_ENABLED = '0'
            $env:CC = ''
            $env:CGO_LDFLAGS = ''
        }
        Write-Host "==> sing-box $($target.Abi) (GOARCH=$($target.GoArch), CGO_ENABLED=$($env:CGO_ENABLED), GOTOOLCHAIN=$Toolchain)"
        Push-Location $Src
        try {
            & $GoExe build -trimpath -buildvcs=false -tags $Tags '-ldflags' $LdFlags -o $out ./cmd/sing-box
            if ($LASTEXITCODE -ne 0) { throw "go build sing-box failed for $($target.Abi) (exit $LASTEXITCODE)" }
        }
        finally {
            Pop-Location
        }
        if (-not (Test-Path -LiteralPath $out)) { throw "Library was not produced for $($target.Abi)" }
        if (Test-Path -LiteralPath $ReadElf) {
            $segments = & $ReadElf -l $out 2>&1
            foreach ($line in $segments) {
                if ($line -match '^\s+LOAD\s') {
                    $fields = ($line.Trim() -split '\s+')
                    $align = [Convert]::ToInt64($fields[-1].Substring(2), 16)
                    if ($align -lt 16384) {
                        throw "ELF is not 16K-aligned: $out ($($fields[-1]))"
                    }
                }
            }
        }
        $size = [math]::Round((Get-Item -LiteralPath $out).Length / 1MB, 2)
        Write-Host "OK $($target.Abi) -> $out ($size MB)"
    }
}
finally {
    foreach ($name in $saved.Keys) {
        [Environment]::SetEnvironmentVariable($name, $saved[$name], 'Process')
    }
}
