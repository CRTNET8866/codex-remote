#Requires -Version 5.1
<#
Codex Remote - PC 端启动器 (start-codex-remote.ps1)

作用：在本机启动 Codex app-server 的局域网 WebSocket 服务，
      让安卓手机上的 Codex Remote App（或浏览器 PWA）查看任务进度、发送消息与指令。

用法：
  .\start-codex-remote.ps1                 # 默认端口 8765
  .\start-codex-remote.ps1 -Port 9000      # 指定端口
  .\start-codex-remote.ps1 -Status         # 仅查看运行状态
  .\start-codex-remote.ps1 -Restart        # 重启服务
#>
param(
    [int]$Port = 8765,
    [switch]$Status,
    [switch]$Restart
)
$ErrorActionPreference = 'Stop'
$remoteDir = Join-Path $env:USERPROFILE '.codex\remote'
$tokenFile = Join-Path $remoteDir 'ws-token.txt'
$pidFile   = Join-Path $remoteDir 'appserver.pid'
$logFile   = Join-Path $remoteDir 'appserver.log'
$errFile   = Join-Path $remoteDir 'appserver.err.log'

function Get-CodexCli {
    $cfg = Join-Path $env:USERPROFILE '.codex\config.toml'
    if (Test-Path $cfg) {
        $line = Get-Content $cfg | Where-Object { $_ -match '^\s*CODEX_CLI_PATH\s*=' } | Select-Object -First 1
        if ($line -and $line -match "=\s*'([^']+)'") {
            $p = $matches[1]
            if (Test-Path $p) { return $p }
        }
    }
    $candidates = @(
        (Join-Path $env:LOCALAPPDATA 'OpenAI\Codex\bin\*\codex.exe'),
        (Join-Path $env:USERPROFILE '.codex\bin\codex.exe'),
        'C:\Program Files\WindowsApps\OpenAI.Codex*\app\resources\codex.exe'
    )
    foreach ($c in $candidates) {
        $f = Get-ChildItem $c -ErrorAction SilentlyContinue | Select-Object -First 1
        if ($f) { return $f.FullName }
    }
    throw '未找到 codex CLI，请先安装 Codex 桌面应用。'
}

function Get-LanIp {
    $cfg = Get-NetIPConfiguration -ErrorAction SilentlyContinue | Where-Object {
        $_.IPv4DefaultGateway -and $_.NetAdapter.Status -eq 'Up' -and
        $_.NetAdapter.InterfaceDescription -notmatch 'VirtualBox|VMware|Hyper-V|Loopback|TAP|Bluetooth|Wintun|WireGuard'
    } | Select-Object -First 1
    if ($cfg) {
        $ip = $cfg.IPv4Address | Where-Object { $_.IPAddress -notlike '169.254.*' } | Select-Object -First 1
        if ($ip) { return $ip.IPAddress }
    }
    $ips = Get-NetIPAddress -AddressFamily IPv4 -ErrorAction SilentlyContinue |
        Where-Object { $_.IPAddress -notlike '127.*' -and $_.IPAddress -notlike '169.254.*' -and $_.PrefixOrigin -ne 'WellKnown' }
    return ($ips | Select-Object -First 1).IPAddress
}

function Get-Token {
    if (-not (Test-Path $tokenFile)) {
        $chars = 'abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789'.ToCharArray()
        $token = -join (1..32 | ForEach-Object { $chars | Get-Random })
        Set-Content -Path $tokenFile -Value $token -NoNewline -Encoding ascii
    }
    return (Get-Content $tokenFile -Raw)
}

function Get-RunningPid {
    if (Test-Path $pidFile) {
        $pid2 = [int](Get-Content $pidFile -Raw)
        $p = Get-Process -Id $pid2 -ErrorAction SilentlyContinue
        if ($p -and $p.ProcessName -match 'codex') { return $pid2 }
    }
    $conn = Get-NetTCPConnection -LocalPort $Port -State Listen -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($conn) {
        $p = Get-Process -Id $conn.OwningProcess -ErrorAction SilentlyContinue
        if ($p -and $p.ProcessName -match 'codex') { return $conn.OwningProcess }
    }
    return $null
}

function Install-QrLib {
    python -m pip install --quiet --disable-pip-version-check "qrcode[pil]" 2>$null
    if ($LASTEXITCODE -ne 0) {
        $oldHttp = $env:HTTP_PROXY; $oldHttps = $env:HTTPS_PROXY
        $env:HTTP_PROXY = 'http://127.0.0.1:7897'; $env:HTTPS_PROXY = 'http://127.0.0.1:7897'
        python -m pip install --quiet --disable-pip-version-check "qrcode[pil]" 2>$null
        $env:HTTP_PROXY = $oldHttp; $env:HTTPS_PROXY = $oldHttps
    }
    return ($LASTEXITCODE -eq 0)
}

function Write-Qr([string]$content) {
    try {
        Install-QrLib | Out-Null
        $env:PYTHONIOENCODING = 'utf-8'
        try { [Console]::OutputEncoding = [System.Text.Encoding]::UTF8 } catch { }
        $qrScript = Join-Path $PSScriptRoot 'qr.py'
        python $qrScript $content
        if ($LASTEXITCODE -eq 0) { return }
    } catch { }
    Write-Host '  (未安装 qrcode 库，无法显示二维码；可在安卓 App 中手动输入地址和令牌。)' -ForegroundColor DarkGray
}

function Ensure-FirewallRule {
    param([int]$FwPort)
    $ruleName = "Codex Remote (TCP ${FwPort})"
    $helper = Join-Path $PSScriptRoot 'add-firewall-rule.ps1'
    $rule = $null
    try { $rule = Get-NetFirewallRule -DisplayName $ruleName -ErrorAction SilentlyContinue } catch { }
    if ($rule) { Write-Host '防火墙入站规则已存在。' -ForegroundColor DarkGray; return $true }
    $isAdmin = ([Security.Principal.WindowsPrincipal][Security.Principal.WindowsIdentity]::GetCurrent()).IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)
    if ($isAdmin) {
        & powershell -NoProfile -ExecutionPolicy Bypass -File $helper -Port $FwPort | Out-Null
        return $true
    }
    Write-Host '需要管理员权限添加防火墙规则，正在请求（如弹出 UAC 请点“是”）...' -ForegroundColor Yellow
    try {
        Start-Process powershell -Verb RunAs -ArgumentList "-NoProfile -ExecutionPolicy Bypass -File `"$helper`" -Port $FwPort" | Out-Null
        Start-Sleep -Seconds 3
        $rule2 = $null
        try { $rule2 = Get-NetFirewallRule -DisplayName $ruleName -ErrorAction SilentlyContinue } catch { }
        if ($rule2) { Write-Host '防火墙入站规则已添加。' -ForegroundColor Green; return $true }
    } catch { }
    Write-Host '未能自动添加防火墙规则。可稍后右键以管理员身份运行 pc\add-firewall-rule.ps1，或手动放行 TCP 端口。' -ForegroundColor Yellow
    return $false
}

if ($Status) {
    $pid2 = Get-RunningPid
    if ($pid2) {
        $lan = Get-LanIp
        $tok = if (Test-Path $tokenFile) { Get-Content $tokenFile -Raw } else { '' }
        Write-Host "Codex Remote 正在运行 (PID $pid2)" -ForegroundColor Green
        Write-Host "  地址: ws://${lan}:$Port"
        Write-Host "  令牌: $tok"
    } else {
        Write-Host 'Codex Remote 未运行。使用 .\start-codex-remote.ps1 启动。' -ForegroundColor Yellow
    }
    exit 0
}

$cli = Get-CodexCli
Write-Host "使用 CLI: $cli" -ForegroundColor DarkGray

if ($Restart) {
    $old = Get-RunningPid
    if ($old) { Stop-Process -Id $old -Force; Write-Host "已停止旧进程 PID $old" }
    Start-Sleep -Milliseconds 800
}

$existing = Get-RunningPid
if ($existing) {
    Write-Host "Codex Remote 已在运行 (PID $existing)。如需重启请加 -Restart。" -ForegroundColor Yellow
} else {
    New-Item -ItemType Directory -Force -Path $remoteDir | Out-Null
    $null = Get-Token
    # 显示所有操作级日志（INFO/WARN/ERROR），压掉每秒刷屏的 remote-control 提示；如需更细可改 RUST_LOG 为 debug/trace
    $env:RUST_LOG = 'info,codex_app_server_transport::transport::remote_control::websocket=warn'
    $args = @('app-server','--listen',"ws://0.0.0.0:${Port}",'--ws-auth','capability-token','--ws-token-file',$tokenFile)
    $p = Start-Process -FilePath $cli -ArgumentList $args -WindowStyle Hidden `
        -RedirectStandardOutput $logFile -RedirectStandardError $errFile -PassThru
    Set-Content -Path $pidFile -Value $p.Id -NoNewline
    Write-Host "正在启动 Codex Remote (PID $($p.Id))，等待就绪..."
    $ready = $false
    for ($i = 0; $i -lt 30; $i++) {
        Start-Sleep -Milliseconds 500
        try {
            $resp = Invoke-WebRequest -Uri "http://127.0.0.1:${Port}/readyz" -UseBasicParsing -TimeoutSec 2
            if ($resp.StatusCode -eq 200) { $ready = $true; break }
        } catch { }
        if ($p.HasExited) { break }
    }
    if (-not $ready) {
        Write-Host '启动失败，日志：' -ForegroundColor Red
        Get-Content $errFile -Tail 10 -ErrorAction SilentlyContinue
        exit 1
    }
    Write-Host 'Codex Remote 启动成功！' -ForegroundColor Green
}

Ensure-FirewallRule -FwPort $Port | Out-Null

$lan = Get-LanIp
$token = Get-Content $tokenFile -Raw
$connStr = "codexremote://${lan}:${Port}?token=$token"
Write-Host ''
Write-Host '========================= 手机连接信息 =========================' -ForegroundColor Cyan
Write-Host "  WebSocket 地址: ws://${lan}:${Port}"
Write-Host "  访问令牌:       $token"
Write-Host '  配置串:         ' -NoNewline; Write-Host $connStr -ForegroundColor DarkGray
Write-Host '----------------------------------------------------------------' -ForegroundColor Cyan
Write-Host '  在安卓 App 的“连接设置”里填入地址和令牌即可。'
Write-Host '  本机所有 IP：'
Get-NetIPAddress -AddressFamily IPv4 -ErrorAction SilentlyContinue | Where-Object { $_.IPAddress -notlike '127.*' } | ForEach-Object { Write-Host "    $($_.IPAddress)  ($($_.InterfaceAlias))" -ForegroundColor Gray }
Write-Host '================================================================' -ForegroundColor Cyan
Write-Host ''

# 自动打开二维码图片（黑底终端里 ASCII 码扫不了，直接看图片最稳）
$qrPng = Join-Path $remoteDir 'qrcode.png'
if (Test-Path $qrPng) {
    try {
        Start-Process $qrPng | Out-Null
        Write-Host '' -NoNewline
        Write-Host "已打开二维码图片：$qrPng （手机对准屏幕扫码）" -ForegroundColor Green
    } catch {
        Write-Host "二维码图片已保存：$qrPng（可手动打开）" -ForegroundColor DarkGray
    }
}
Write-Host ''
Write-Host "日志文件: $errFile"
Write-Host '--- 实时日志（按 Ctrl+C 退出查看；服务仍在后台运行）---' -ForegroundColor DarkGray
try { [Console]::OutputEncoding = [System.Text.Encoding]::UTF8 } catch { }
try {
    Get-Content $errFile -Tail 30 -Wait -Encoding UTF8
} catch { }

# 写入连接信息文件，方便复制到手机“粘贴配置串”
$infoFile = Join-Path $remoteDir 'connect-info.txt'
Set-Content -Path $infoFile -Value ($connStr + [Environment]::NewLine + 'ws://' + $lan + ':' + $Port + [Environment]::NewLine + 'token: ' + $token) -Encoding ascii
Write-Host "连接信息已写入: $infoFile （可在手机 App 点“粘贴配置串”一键填入）" -ForegroundColor DarkGray
