#Requires -Version 5.1
<#
Codex Remote - 公网隧道启动器 (start-remote-tunnel.ps1)
通过 SSH 反向隧道把本机 app-server 暴露到公网服务器，手机用 ws://<服务器IP>:8765 远程连接。
依赖：Python + paramiko（自动安装）
配置：~/.codex/remote/server-config.json
#>
$ErrorActionPreference = 'Stop'
$scriptDir = $PSScriptRoot
$remoteDir = Join-Path $env:USERPROFILE '.codex\remote'
$pidFile = Join-Path $remoteDir 'tunnel.pid'
$logFile = Join-Path $remoteDir 'tunnel.log'
$errFile = Join-Path $remoteDir 'tunnel.err.log'
$cfgFile = Join-Path $remoteDir 'server-config.json'

# 1) 依赖
python -c "import paramiko" 2>$null
if ($LASTEXITCODE -ne 0) {
    Write-Host '正在安装 paramiko...'
    $env:HTTP_PROXY = 'http://127.0.0.1:7897'; $env:HTTPS_PROXY = 'http://127.0.0.1:7897'
    python -m pip install --quiet --disable-pip-version-check paramiko
    Remove-Item Env:HTTP_PROXY -ErrorAction SilentlyContinue
    Remove-Item Env:HTTPS_PROXY -ErrorAction SilentlyContinue
}
if (-not (Test-Path $cfgFile)) { Write-Host '缺少 server-config.json' -ForegroundColor Red; exit 1 }
$cfg = Get-Content $cfgFile -Raw | ConvertFrom-Json

# 2) 停旧隧道
$old = $null
if (Test-Path $pidFile) {
    $old = [int](Get-Content $pidFile -Raw)
    $p = Get-Process -Id $old -ErrorAction SilentlyContinue
    if ($p) { Stop-Process -Id $old -Force -ErrorAction SilentlyContinue }
}
$conn = Get-NetTCPConnection -LocalPort $cfg.tunnel_port -State Listen -ErrorAction SilentlyContinue | Select-Object -First 1
# (本地无监听，隧道在服务器侧)

# 3) 启动隧道
$p = Start-Process -FilePath 'python' -ArgumentList @("$scriptDir\tunnel.py") -WindowStyle Hidden `
    -RedirectStandardOutput $logFile -RedirectStandardError $errFile -PassThru
Set-Content -Path $pidFile -Value $p.Id -NoNewline
Write-Host "隧道进程已启动 (PID $($p.Id))，正在建立连接..."

# 4) 等待公网就绪
$ready = $false
for ($i = 0; $i -lt 40; $i++) {
    Start-Sleep -Milliseconds 500
    try {
        $r = Invoke-WebRequest -Uri "http://$($cfg.host):$($cfg.relay_port)/readyz" -UseBasicParsing -TimeoutSec 3
        if ($r.StatusCode -eq 200) { $ready = $true; break }
    } catch { }
    if ($p.HasExited) { break }
}
if (-not $ready) {
    Write-Host '公网隧道未就绪，日志：' -ForegroundColor Red
    Get-Content $logFile -Tail 10 -ErrorAction SilentlyContinue
    Get-Content $errFile -Tail 5 -ErrorAction SilentlyContinue
    exit 1
}
Write-Host '公网隧道已就绪！' -ForegroundColor Green

# 5) 输出连接信息 + 二维码
$token = Get-Content (Join-Path $remoteDir 'ws-token.txt') -Raw
$connStr = "codexremote://$($cfg.host):$($cfg.relay_port)?token=$token"
Write-Host ''
Write-Host '================ 公网远程连接信息 ================' -ForegroundColor Cyan
Write-Host "  WebSocket 地址: ws://$($cfg.host):$($cfg.relay_port)"
Write-Host "  访问令牌:       $token"
Write-Host "  配置串:         $connStr"
Write-Host '  手机 App 用这个地址即可（局域网/4G/任何网络）' 
Write-Host '====================================================' -ForegroundColor Cyan

$qrPng = Join-Path $remoteDir 'qrcode.png'
if (Test-Path $qrPng) {
    try { Start-Process $qrPng | Out-Null; Write-Host "已打开二维码图片：$qrPng" -ForegroundColor Green } catch { }
}
Write-Host ''
Write-Host "隧道日志: $logFile"
Write-Host ''
Write-Host '--- 隧道实时日志（按 Ctrl+C 退出查看；隧道仍在后台运行）---' -ForegroundColor DarkGray
try { [Console]::OutputEncoding = [System.Text.Encoding]::UTF8 } catch { }
try {
    Get-Content $logFile -Tail 30 -Wait -Encoding UTF8
} catch { }
