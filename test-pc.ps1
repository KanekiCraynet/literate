$ErrorActionPreference = "Continue"
$ProgressPreference = "SilentlyContinue"

$ProjectDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$ApkPath = Join-Path $ProjectDir "LITERATE.apk"
$ApkTemp = Join-Path $ProjectDir "LITERATE.apk.tmp"
$OwnerRepo = "Malfurra/literate"
$PublicReleaseUrl = "https://github.com/$OwnerRepo/releases/latest/download/LITERATE.apk"
$ToolsDir = Join-Path $ProjectDir ".tools"
$LocalAdb = Join-Path $ToolsDir "platform-tools\adb.exe"

$BlueStacksPlayer = "C:\Program Files\BlueStacks_nxt\HD-Player.exe"
$BlueStacksAdb = "C:\Program Files\BlueStacks_nxt\HD-Adb.exe"
$BlueStacksConf = "C:\ProgramData\BlueStacks_nxt\bluestacks.conf"

function Get-GitHubToken {
    try {
        $credInput = "protocol=https`nhost=github.com`n`n"
        $out = $credInput | git credential fill 2>$null
        foreach ($line in $out) {
            if ($line -match "^password=(.+)$") {
                return $Matches[1].Trim()
            }
        }
    } catch {}
    return $null
}

function Download-Fast {
    param([string]$Url, [string]$OutFile, [hashtable]$Headers = @{})
    if (Get-Command curl.exe -ErrorAction SilentlyContinue) {
        $curlArgs = @("-L", "--fail", "--connect-timeout", "15", "--max-time", "120", "--progress-bar", "-o", $OutFile)
        foreach ($k in $Headers.Keys) {
            $curlArgs += @("-H", "$($k): $($Headers[$k])")
        }
        $curlArgs += $Url
        & curl.exe @curlArgs
        if ($LASTEXITCODE -eq 0 -and (Test-Path $OutFile) -and (Get-Item $OutFile).Length -gt 0) {
            return
        }
    }
    Invoke-WebRequest -Uri $Url -OutFile $OutFile -Headers $Headers -UseBasicParsing -TimeoutSec 120
}

function Get-BlueStacksInstanceInfo {
    $inst = "Nougat32"
    $port = "5555"
    if (Test-Path $BlueStacksConf) {
        $mInst = Get-Content $BlueStacksConf | Select-String -Pattern 'bst\.instance\.([^.]+)\.status\.adb_port="(\d+)"' | Select-Object -First 1
        if ($mInst -and $mInst.Matches.Groups.Count -gt 2) {
            $inst = $mInst.Matches.Groups[1].Value
            $port = $mInst.Matches.Groups[2].Value
        }
    }
    return @{ Instance = $inst; Port = $port }
}

Write-Host "==========================================" -ForegroundColor Cyan
Write-Host "  LITERATE - Test APK di BlueStacks" -ForegroundColor Cyan
Write-Host "==========================================" -ForegroundColor Cyan
Write-Host ""

# 1. Use local LITERATE.apk if recently built locally; otherwise download from GitHub Releases
$useLocal = (Test-Path $ApkPath) -and (((Get-Date) - (Get-Item $ApkPath).LastWriteTime).TotalHours -lt 12)
if ($useLocal) {
    $sizeMb = [math]::Round((Get-Item $ApkPath).Length / 1MB, 2)
    Write-Host "[1/4] Memakai LITERATE.apk lokal terbaru ($sizeMb MB)..." -ForegroundColor Green
} else {
    Write-Host "[1/4] Mengunduh LITERATE.apk terbaru dari GitHub Releases..." -ForegroundColor Yellow
    Remove-Item $ApkTemp -Force -ErrorAction SilentlyContinue
    $downloaded = $false

    $token = Get-GitHubToken
    if ($token) {
        try {
            $apiHeaders = @{
                "Authorization" = "Bearer $token"
                "Accept"        = "application/vnd.github+json"
                "User-Agent"    = "LiteratePC/1.0"
            }
            $release = Invoke-RestMethod -Uri "https://api.github.com/repos/$OwnerRepo/releases/latest" -Headers $apiHeaders -TimeoutSec 20
            $asset = $release.assets | Where-Object { $_.name -eq "LITERATE.apk" } | Select-Object -First 1
            if ($asset) {
                $dlHeaders = @{
                    "Authorization" = "Bearer $token"
                    "Accept"        = "application/octet-stream"
                    "User-Agent"    = "LiteratePC/1.0"
                }
                Download-Fast -Url $asset.url -OutFile $ApkTemp -Headers $dlHeaders
                $downloaded = $true
            }
        } catch {}
    }

    if (-not $downloaded) {
        try {
            Download-Fast -Url $PublicReleaseUrl -OutFile $ApkTemp
            $downloaded = $true
        } catch {}
    }

    if ($downloaded -and (Test-Path $ApkTemp) -and (Get-Item $ApkTemp).Length -gt 100000) {
        Move-Item -Path $ApkTemp -Destination $ApkPath -Force
        $sizeMb = [math]::Round((Get-Item $ApkPath).Length / 1MB, 2)
        Write-Host "      Berhasil download LITERATE.apk ($sizeMb MB)" -ForegroundColor Green
    } else {
        Remove-Item $ApkTemp -Force -ErrorAction SilentlyContinue
        if (Test-Path $ApkPath) {
            Write-Host "      Memakai LITERATE.apk lokal yang sudah ada." -ForegroundColor DarkYellow
        } else {
            Write-Host "      Gagal download LITERATE.apk dari GitHub Releases." -ForegroundColor Red
            exit 1
        }
    }
}

# 2. Locate ADB (prefer modern platform-tools adb.exe to avoid server version mismatch)
Write-Host "[2/4] Menyiapkan ADB..." -ForegroundColor Yellow
Stop-Process -Name "HD-Adb" -Force -ErrorAction SilentlyContinue
$AdbExe = $null
foreach ($c in @($LocalAdb, "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe", $BlueStacksAdb)) {
    if (Test-Path $c) {
        $AdbExe = $c
        break
    }
}
if (-not $AdbExe) {
    $inPath = Get-Command adb -ErrorAction SilentlyContinue
    if ($inPath) { $AdbExe = $inPath.Source }
}
if (-not $AdbExe) {
    Write-Host "      ADB tidak ditemukan. Silakan drag & drop $ApkPath ke jendela BlueStacks." -ForegroundColor Red
    Start-Process explorer.exe "/select,`"$ApkPath`""
    exit 1
}
Write-Host "      Menggunakan ADB: $AdbExe" -ForegroundColor Gray

# 3. Ensure ADB is enabled in BlueStacks config, launch BlueStacks if needed, then connect
Write-Host "[3/4] Menghubungkan ke BlueStacks..." -ForegroundColor Yellow
$bsInfo = Get-BlueStacksInstanceInfo
$adbJustEnabled = $false
if (Test-Path $BlueStacksConf) {
    $confRaw = [System.IO.File]::ReadAllText($BlueStacksConf).TrimStart([char]0xFEFF)
    if ($confRaw -match 'bst\.enable_adb_access="0"') {
        Write-Host "      Mengaktifkan akses ADB di konfigurasi BlueStacks..." -ForegroundColor Cyan
        $confRaw = $confRaw -replace 'bst\.enable_adb_access="0"', 'bst.enable_adb_access="1"'
        [System.IO.File]::WriteAllText($BlueStacksConf, $confRaw, (New-Object System.Text.UTF8Encoding $false))
        $adbJustEnabled = $true
    }
}

$bsProc = Get-Process -Name "HD-Player" -ErrorAction SilentlyContinue
if ($adbJustEnabled -and $bsProc) {
    Write-Host "      Me-restart BlueStacks agar pengaturan ADB aktif..." -ForegroundColor Cyan
    Stop-Process -Name "HD-Player" -Force -ErrorAction SilentlyContinue
    Start-Sleep -Seconds 3
    $bsProc = $null
}

if (-not $bsProc) {
    if (Test-Path $BlueStacksPlayer) {
        Write-Host "      Membuka BlueStacks ($($bsInfo.Instance))..." -ForegroundColor Cyan
        Start-Process -FilePath $BlueStacksPlayer -ArgumentList "--instance", $bsInfo.Instance
    } else {
        Write-Host "      BlueStacks tidak ditemukan di $BlueStacksPlayer" -ForegroundColor Red
        Start-Process explorer.exe "/select,`"$ApkPath`""
        exit 1
    }
}

& $AdbExe start-server *> $null
$bsPort = $bsInfo.Port
$targetSerial = "127.0.0.1:$bsPort"

Write-Host "      Menunggu BlueStacks siap ($targetSerial)..." -ForegroundColor Yellow
$ready = $false
for ($i = 0; $i -lt 45; $i++) {
    & $AdbExe connect $targetSerial *> $null
    $devList = & $AdbExe devices
    if ($devList | Select-String -Pattern "127\.0\.0\.1:$bsPort\s+device") {
        $bootProp = (& $AdbExe -s $targetSerial shell getprop sys.boot_completed 2>$null)
        if ($bootProp -and $bootProp.Trim() -eq "1") {
            $ready = $true
            break
        }
    }
    Start-Sleep -Seconds 2
    Write-Host "." -NoNewline
}
Write-Host ""

if (-not $ready) {
    Write-Host "      BlueStacks belum merespons ADB di $targetSerial." -ForegroundColor DarkYellow
    Write-Host "      Coba aktifkan 'Android Debug Bridge (ADB)' di Settings > Advanced BlueStacks, atau drag & drop APK:" -ForegroundColor Cyan
    Write-Host "      $ApkPath" -ForegroundColor White
    Start-Process explorer.exe "/select,`"$ApkPath`""
    exit 0
}

# 4. Install and launch LITERATE.apk on BlueStacks
Write-Host "[4/4] Menginstall & membuka LITERATE.apk di BlueStacks..." -ForegroundColor Yellow
& $AdbExe -s $targetSerial install -r -d "$ApkPath"
if ($LASTEXITCODE -ne 0) {
    Write-Host "      Membersihkan versi lama lalu install ulang..." -ForegroundColor DarkYellow
    & $AdbExe -s $targetSerial uninstall com.literate.novel *> $null
    & $AdbExe -s $targetSerial install "$ApkPath"
}

if ($LASTEXITCODE -eq 0) {
    & $AdbExe -s $targetSerial shell am start -n com.literate.novel/.MainActivity
    Write-Host ""
    Write-Host "SELESAI! Aplikasi LITERATE sudah terbuka di BlueStacks." -ForegroundColor Green
} else {
    Write-Host "      Install gagal. Silakan drag & drop $ApkPath langsung ke jendela BlueStacks." -ForegroundColor Red
}
