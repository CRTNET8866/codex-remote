# Codex Remote —— 用安卓手机远程查看 / 控制电脑上的 Codex

[![支持作者](https://img.shields.io/badge/支持作者-来%20KE1%20工具站-ff6b6b?style=flat-square)](https://ketool.club/support?from=github-codex-remote)

在**同一局域网**或**公网**下，用安卓手机实时查看电脑上 Codex 的任务进度，并发送消息、补充指令、停止任务、批准操作、上传文件、浏览电脑目录。

无需在电脑上额外开发服务：直接使用 Codex 官方自带的 `app-server`，安卓 App 通过 WebSocket 直连（局域网）或经 SSH 隧道（公网）。

## 功能特性

- **任务列表**：标题 / 摘要 / 状态（进行中、空闲、已完成）/ 更新时间，收到通知自动刷新
- **对话详情**：用户消息、Codex 回复（**Markdown 渲染**）、计划、思考摘要、命令执行与输出、文件改动、工具调用
- **发送消息**：任务空闲 → 新开回合；任务进行中 → 补充指令（steer）
- **停止任务**：中断正在运行的回合
- **审批模式**：请求批准 / 帮我批准 / 完全访问（对应电脑端的权限选择），可在新建页选择、详情页随时切换
- **手机上传文件/图片**：相册/文件选择器 → 上传到电脑并作为图片或路径发送给 Codex
- **浏览电脑文件**：手机端浏览整台电脑的磁盘与目录，选工作目录、选文件
- **目标 / 计划模式 / 插件**：新建任务可设目标、开计划模式、勾选启用/禁用插件
- **来源 / 产出**：对话详情展示用户附件（来源）与文件改动（产出）
- **扫码 / 深链**：App 内置扫码页；外部相机扫 `codexremote://` 二维码可直接打开 App 并自动填好连接信息
- **公网远程**：经 SSH 反向隧道 + 服务器中继，手机在任何网络都能连接
- **实时日志**：PC 端脚本窗口实时滚动显示全部级别日志（INFO/WARN/ERROR）

## 架构

```mermaid
flowchart LR
    subgraph PC["电脑"]
        A[Codex 桌面应用 / CLI]
        B[codex app-server<br/>ws://0.0.0.0:8765]
        C[公网隧道 tunnel.py<br/>SSH 反向隧道]
        A <--> B
        B <--> C
    end
    subgraph SVR["公网服务器（可选，仅公网模式）"]
        D[Python 中继<br/>0.0.0.0:8765 -> 127.0.0.1:18765]
    end
    subgraph PHONE["安卓手机"]
        E[Codex Remote App]
    end
    B <-->|"局域网直连 ws://<PC-IP>:8765"| E
    C <-->|SSH| SVR
    SVR <-->|"公网 ws://<服务器IP>:8765"| E
```

- **局域网模式**：手机直接连 `ws://<电脑局域网IP>:8765`
- **公网模式**：手机连 `ws://<服务器IP>:8765` → 服务器中继 → SSH 隧道 → 本机 app-server

## 快速开始

### 1. 电脑端（局域网）

用 PowerShell 运行：

```powershell
powershell -ExecutionPolicy Bypass -File pc\start-codex-remote.ps1
```

脚本会：
- 自动找到 Codex CLI 并启动 `app-server`（默认端口 8765）
- 首次运行生成访问令牌（`~\.codex\remote\ws-token.txt`）
- 自动添加防火墙入站规则（非管理员会弹 UAC）
- 打印局域网连接信息，并**自动打开二维码图片**（`~\.codex\remote\qrcode.png`）
- 窗口保持打开，**实时滚动显示全部日志**（Ctrl+C 退出查看，服务仍在后台运行）

### 2. 手机端

1. 安装 `releases/CodexRemote-v1.1.0.apk`
2. 打开 App → 输入电脑显示的地址和令牌（或用“扫码”/“粘贴配置串”）
3. 连接后可：查看任务列表与详情、发消息、补充指令、停止、上传文件、浏览电脑文件、新建任务

> 如果扫码不灵：打开电脑上的 `~\.codex\remote\connect-info.txt`，把里面的配置串复制到手机，点 App 的“粘贴配置串”→“填入”即可（不依赖摄像头）。

### 3. 公网远程（可选，需一台公网服务器）

> 服务器只需要：能 SSH（root）、有 Python3、开放一个端口即可；**全程不改服务器上的其它服务/项目**。

```powershell
# 1) 先配置服务器信息（服务器IP、SSH账号、密码、端口）
#    配置文件：~\.codex\remote\server-config.json
#    示例见下方“公网模式配置”

# 2) 启动本机服务
powershell -ExecutionPolicy Bypass -File pc\start-codex-remote.ps1

# 3) 启动公网隧道（自动部署服务器中继 + 放行防火墙 + SSH 隧道，断线自动重连）
powershell -ExecutionPolicy Bypass -File pc\start-remote-tunnel.ps1
```

手机端改为连接 `ws://<服务器IP>:8765`（令牌不变）。

### 公网模式配置（server-config.json）

```json
{
  "host": "你的服务器IP",
  "ssh_port": 22,
  "user": "root",
  "password": "你的SSH密码",
  "relay_port": 8765,
  "tunnel_port": 18765,
  "local_port": 8765
}
```

> ⚠️ 服务器上只会新增：一个独立目录 `/opt/codex-remote-relay/` 里的 Python 中继进程、一个防火墙端口（`relay_port`）。停止隧道脚本即可全部移除，不影响其它项目。

## 常用命令

| 命令 | 作用 |
|---|---|
| `pc\start-codex-remote.ps1` | 启动本机服务（实时日志） |
| `pc\stop-codex-remote.ps1` | 停止本机服务 |
| `pc\start-remote-tunnel.ps1` | 启动公网隧道（实时日志） |
| `pc\stop-remote-tunnel.ps1` | 停止公网隧道 |
| `pc\add-firewall-rule.ps1` | 手动添加防火墙规则（右键管理员运行） |

## 安全提醒

- 访问令牌等同密码：**`ws://<IP>:8765` + 令牌 = 可完全控制该电脑**，请勿泄露
- 公网模式下请勿共享令牌；建议定期更换（删除 `~\.codex\remote\ws-token.txt` 后重启服务）
- 局域网为明文 WebSocket，建议仅在可信网络使用
- 服务器上的中继只转发 TCP，不解析内容；公网建议配合防火墙仅放行需要的 IP

## 从源码构建（安卓 App）

前置：Android SDK（platform 35 + build-tools 35.0.1）、JDK 17/21。

```powershell
# 设置环境变量后构建
$env:ANDROID_HOME='你的SDK路径'
gradle -p android :app:assembleDebug
# 或用 Android Studio 打开 android 目录直接构建
```

产物：`android/app/build/outputs/apk/debug/app-debug.apk`

> 本项目不内置 Gradle 发行版与依赖缓存，请使用本机 Gradle/Android Studio（或下载 Gradle 8.9+）。

## 目录结构

```
codex-remote/
├─ pc/                          # 电脑端脚本
│  ├─ start-codex-remote.ps1    # 启动 app-server（令牌/防火墙/二维码/实时日志）
│  ├─ stop-codex-remote.ps1     # 停止
│  ├─ add-firewall-rule.ps1     # 防火墙规则
│  ├─ qr.py                     # 二维码生成
│  ├─ start-remote-tunnel.ps1   # 公网隧道启动（实时日志）
│  ├─ stop-remote-tunnel.ps1    # 公网隧道停止
│  └─ tunnel.py                 # SSH 反向隧道 + 服务器中继部署（断线重连）
├─ android/                     # 安卓 App 源码（Kotlin）
│  └─ app/src/main/java/com/codexremote/app/
│     ├─ CodexClient.kt         # WebSocket 客户端（JSON-RPC，Bearer 认证，自动重连）
│     ├─ CodexApi.kt            # 协议封装：thread/list、read、start、turn/start、steer、interrupt、fs、goal、plugin…
│     ├─ ConnectActivity.kt     # 连接设置（扫码/粘贴/深链）
│     ├─ MainActivity.kt        # 任务列表
│     ├─ ThreadDetailActivity.kt# 对话详情 + 发消息 + 附件 + 来源/产出 + 审批
│     ├─ NewThreadActivity.kt   # 新建任务（目标/计划/审批/插件）
│     ├─ FileBrowserActivity.kt # 电脑文件浏览器（磁盘选择）
│     └─ ScannerActivity.kt     # 自研扫码页（CameraX + zxing）
└─ releases/                    # 预构建 APK
```

## 协议速查（二次开发用）

Codex CLI 自带实验性 app-server：

```powershell
codex app-server --listen ws://0.0.0.0:8765 --ws-auth capability-token --ws-token-file <令牌文件>
```

- 握手：WebSocket 升级请求带 `Authorization: Bearer <token>`，然后 JSON-RPC：`initialize` → `initialized`
- 客户端→服务器：`thread/list`、`thread/read`、`thread/start`、`thread/resume`、`thread/fork`、`thread/goal/set`、`turn/start`、`turn/steer`、`turn/interrupt`、`thread/delete`、`fs/readDirectory`、`fs/writeFile`、`plugin/list`、`config/value/write` 等
- 服务器→客户端通知：`thread/started`、`thread/status/changed`、`turn/started`、`item/agentMessage/delta`、`turn/completed` 等
- 审批：服务器发 `item/commandExecution/requestApproval` 等（带 id），客户端回 `{id, result}`
- 完整协议定义可用 `codex app-server generate-ts --experimental --out <dir>` 生成

## License

MIT License —— 见 [LICENSE](LICENSE)。

## 反馈

有问题欢迎提 [Issues] 或 PR。

## 支持作者

这个项目是 MIT 开源、完全免费的。如果它帮你省了时间，欢迎来 **[KE1 工具站](https://ketool.club/support?from=github-codex-remote)** 看看 ——
那里有几个我每天在用的工具：教育教学资源下载、琴谱下载、PDF 加水印，免费的直接用，
付费的按积分算，就当请我喝杯咖啡。

不花钱的支持同样有用：⭐ Star 这个仓库、提 Issue 报 Bug、把项目转给用得上的人。
