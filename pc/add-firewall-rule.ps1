#Requires -Version 5.1
# 以管理员身份运行：为 Codex Remote 添加防火墙入站规则
param([int]$Port = 8765)
$ruleName = "Codex Remote (TCP ${Port})"
try {
    if (-not (Get-NetFirewallRule -DisplayName $ruleName -ErrorAction SilentlyContinue)) {
        New-NetFirewallRule -DisplayName $ruleName -Direction Inbound -Protocol TCP -LocalPort $Port -Action Allow -Profile Any | Out-Null
        Write-Output "已添加防火墙规则: $ruleName"
    } else {
        Write-Output "规则已存在: $ruleName"
    }
    exit 0
} catch {
    Write-Output "添加失败: $($_.Exception.Message)"
    exit 1
}
