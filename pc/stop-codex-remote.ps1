#Requires -Version 5.1
<#
Codex Remote - 停止服务
用法: .\stop-codex-remote.ps1 [-Port 8765]
#>
param([int]$Port = 8765)
$ErrorActionPreference = 'Stop'
$remoteDir = Join-Path $env:USERPROFILE '.codex\remote'
$pidFile = Join-Path $remoteDir 'appserver.pid'
$stopped = $false
if (Test-Path $pidFile) {
    $pid2 = [int](Get-Content $pidFile -Raw)
    $p = Get-Process -Id $pid2 -ErrorAction SilentlyContinue
    if ($p) { Stop-Process -Id $pid2 -Force; Write-Host "已停止 PID $pid2"; $stopped = $true }
    Remove-Item $pidFile -Force -ErrorAction SilentlyContinue
}
if (-not $stopped) {
    $conn = Get-NetTCPConnection -LocalPort $Port -State Listen -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($conn) { $p = Get-Process -Id $conn.OwningProcess -ErrorAction SilentlyContinue; if ($p -and $p.ProcessName -match 'codex') { Stop-Process -Id $conn.OwningProcess -Force; Write-Host "已停止 PID $($conn.OwningProcess)"; $stopped = $true } }
}
if (-not $stopped) { Write-Host 'Codex Remote 未在运行。' -ForegroundColor Yellow }
