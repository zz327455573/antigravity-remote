# 反重力遥控（Antigravity Remote）

**装在手机里的 Google Antigravity 桌面端遥控器——原生多选交互卡片、全盘文件双向互传、息屏断点下载、实时模型额度切换。**

[![开源协议: MIT](https://img.shields.io/badge/License-MIT-yellow.svg)](LICENSE)
[![支持平台](https://img.shields.io/badge/平台-Windows%20%2B%20Android-blue)](#环境要求)
[![Python](https://img.shields.io/badge/Python-3.9%2B-blue)](#三分钟上手)
[![无需云电脑](https://img.shields.io/badge/云电脑-非必须-success)](#不需要云电脑也能用)

---

## 这是什么？

这是一个**原生安卓客户端 + 本地 Windows 网关**组合工具，让你出门在外也能用手机直接操控电脑上正在运行的 Google Antigravity IDE。代码和环境依然留在你的电脑上，手机就是一个顺手的无线遥控器。

相比只能看网页的简易遥控，它把**电脑全盘文件浏览、双向互传、大文件息屏断点续传、原生多选/单选交互卡片**全都做进了手机 App 里。

> **不想装 App？** 还可以看看配套项目 [**antigravity-gemini-mcp**](https://github.com/zz327455573/antigravity-gemini-mcp)——通过官方自定义 MCP 连接器，直接在 Gemini 手机 App 里远程调度电脑上的 Antigravity。
>
> **也在用 DeepSeek Harness？** 欢迎看同源姊妹项目 [**DeepSeek 遥控器（deepseek-harness-remote）**](https://github.com/zz327455573/deepseek-harness-remote)——可与本网关共用同一条域名和密码，手机端支持 ETag 304 零流量高速同步与全盘文件互传。

---

## v1.4.0 重点更新

- **原生 Markdown 表格与富文本渲染**：彻底解决手机端看 AI 表格变乱的问题！原生网格线、表头主题高亮、斑马纹、左/中/右对齐、宽表丝滑**左右滑动**、顶部一键「📋 复制表格」（直接粘贴到微信/Excel）；同时支持代码块（语言标签 + 一键复制 + 横向滑动）、标题分级、加粗/斜体/删除线、行内代码、有序/无序/任务列表与提示引用框。
- **自定义手机下载保存文件夹**：不再强制写死 `Download/反重力遥控/`！点击对话底部文件卡片或全盘文件浏览器下载时，可直接选择「📁 自定义文件夹并下载...」，也支持在右上角 `⚙ 设置` 中随时指定任意手机目录（基于 Android SAF 持久化授权，兼容 Android 7~15，APK 点击通知栏依然可正常安装）或一键恢复默认。

## v1.3.0 重点更新

- **修复等待态交互卡死 Bug**：当 AI 发起原生 `ask_question` 单选/多选问答（或挂起等待确认）时，旧版直接发文字消息只会被堵在队列里不执行，必须回到电脑端手动点一下才能解锁。
- **新增原生交互按钮卡片**：手机聊天页直接渲染单选/多选卡片，支持多题、自动高亮「推荐」标签、自定义「其他补充说明」、折叠/展开、跳过/取消与一键提交；2.5 秒轮询刷新时不会清空已勾选项。
- **打字自动解锁兜底**：即便不点卡片、直接语音或打字回复，网关也会在发送前自动解锁挂起的 `ask_question` 步骤，确保消息立刻被 AI 消费执行。
- **升级安全防爆破锁**：新增 `auth_guard.py`，连续输错 5 次访问密码自动锁定 24 小时（本机删除 `server/auth_lock.json` 可立即解锁），并改为恒时比对与 fail-close 策略。
- **同步其他近期能力**：原生项目列表与手机端新建项目、官方同款二级模型家族与周/5小时额度实时显示、相册按目录选图/拍照/多附件上传、全盘文件增删改查/复制剪切粘贴。

---

## 核心功能一览

| 功能模块 | 说明 |
|---|---|
| 原生多选/单选卡片 | AI 弹出选项确认时，手机上直接勾选提交或跳过；直接打字也能自动解锁 |
| 项目与会话管理 | 完整继承电脑端原生项目树、支持折叠展开、独立会话、手机端一键新建项目 |
| 模型与额度切换 | 实时同步桌面端可用模型列表，二级家族档位（轻/中/重/超重）与周/5h 剩余额度一目了然 |
| 全盘文件管理器 | 浏览桌面、`C:\`、`D:\` 等任意目录，支持新建文件夹、重命名、复制、剪切粘贴、删除 |
| 双向传输与附件 | 手机相册按文件夹选图、拍照、多附件流式上传；对话里的 `file:///` 链接自动变成预览/下载卡片 |
| 息屏断点续传下载 | 前台服务后台下载大文件，切走或锁屏不断流，支持**自定义手机保存文件夹**（默认 `Download/反重力遥控/`） |
| 安全防爆破 | 网关默认仅监听 `127.0.0.1:18900`，全部接口强制口令校验，输错 5 次锁定 24 小时 |

---

## 不需要云电脑也能用

只要有一台**开着机并能联网的 Windows 电脑**就行——家里台式机、办公室电脑、迷你主机、合不上盖的笔记本、或者云电脑都可以。

只需要让这 3 样东西保持运行：
1. 电脑上的 Google Antigravity IDE 打开着
2. `python gateway.py` 在后台跑着
3. 一条内网穿透隧道（Cloudflare Tunnel、FRP 或 Tailscale 等）

---

## 架构示意

![架构图](docs/architecture.svg)

```text
  手机（Android App）                         你的 Windows 电脑
  ┌─────────────────┐    HTTPS / HTTP    ┌──────────────────────────────┐
  │   反重力遥控 APK │ ─────────────────► │ Cloudflare Tunnel / FRP 隧道 │
  │                 │                    │              │               │
  │ • 对话与多选卡片  │ ◄───────────────── │              ▼               │
  │ • 全盘文件互传    │       实时流       │  gateway.py  (:18900)        │
  │ • 模型额度切换    │                    │       │ (密码 + 防爆破锁)     │
  │ • 息屏断点下载    │                    │       ▼                      │
  └─────────────────┘                    │  Antigravity LS RPC /        │
                                         │  agentapi.bat → 本地 IDE     │
                                         └──────────────────────────────┘
```

---

## 环境要求

| 端 | 要求 |
|---|---|
| 电脑端 | Windows 10/11，Python 3.9+，已安装并运行 Google Antigravity IDE |
| 手机端 | Android 7.0+（推荐 Android 10 及以上） |
| 网络穿透 | Cloudflare Tunnel（免费稳定，推荐）、自建 VPS + FRP、或 Tailscale 组网 |

---

## 三分钟上手

### 第一步：启动电脑端网关

```bash
cd server
pip install -r requirements.txt
copy config.example.json config.json
```

打开 `server/config.json`，把密码改成你自己的强随机密码，工作区路径改成你的实际目录：

```json
{
  "host": "127.0.0.1",
  "port": 18900,
  "auth_token": "请改成你自己的长随机密码",
  "workspace_roots": ["D:\\YourWorkspace"],
  "default_model": "MODEL_PLACEHOLDER_M526"
}
```

先打开电脑上的 Antigravity IDE，然后启动网关：

```bash
python gateway.py
```

> 想要开机静默无黑框后台保活，可以使用仓库自带的 `watch_gateway.py`、`watch_cloudflared.py` 和 `launch_hidden.vbs` 配合 Windows 计划任务运行。`watch_gateway.py` 还会在重启前自动清理已退出的陈旧 `hub_*.json`，避免探测死端口卡顿。

### 第二步：配置外网访问通道

- **快速体验（临时免费地址）**：
  ```bash
  cloudflared tunnel --url http://127.0.0.1:18900
  ```
- **长期固定域名（推荐）**：在 Cloudflare 创建一个名为 `agy-remote` 的命名隧道指向 `http://127.0.0.1:18900`，并绑定自己的域名。
- **FRP / 反向代理**：将本机 `18900` 端口映射到你的公网服务器，强烈建议套一层 HTTPS。

### 第三步：安装手机 App

直接下载 [Releases](https://github.com/zz327455573/antigravity-remote/releases) 中最新编译好的 APK，或者自己本地编译：

```bash
cd android
./gradlew assembleDebug
```

安装打开后，点击右上角 `⚙` 设置：
1. **网关地址**：填入你的隧道域名或 `http://你的IP:端口`
2. **访问密码**：填入你在 `server/config.json` 中设置的 `auth_token`
3. 点「保存并测试」，顶部变成绿色 **● 已连接云电脑** 就可以直接使用了。

---

## 常见问题

**1. 密码连续输错被锁住了怎么办？**
网关默认连续输错 5 次锁 24 小时。直接去电脑端删除 `server/auth_lock.json` 文件即可立刻解除锁定，不用重启网关。

**2. AI 还在思考或正在等我确认选项，直接打字发消息会不会卡住？**
从 v1.3.0 开始不会了：既可以直接在聊天页底部弹出的卡片上勾选并点「提交选择」，也可以直接语音/打字发送，网关会自动解锁等待中的 `ask_question` 步骤。

**3. 怎么让手机上直接弹出文件下载卡片？**
让 AI 在回复里附带 `[文件名](file:///完整路径)` 链接，手机 App 会自动识别并渲染成图片预览 / 一键打开与下载卡片。

**4. 安全提示**
请务必设置足够复杂的 `auth_token`，不要把 `config.json`、`auth_lock.json` 上传到任何公开仓库，也不要在没有鉴权和 HTTPS 的情况下直接把 `18900` 端口裸露到公网。

---

## 开源协议

基于 [MIT License](LICENSE) 开源，欢迎自用与二次开发。
