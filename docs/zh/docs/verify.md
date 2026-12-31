---
layout: default
title: 校验下载文件
description: 如何根据发行说明中的校验和与 GitHub 文件摘要校验 OSERT Suite 下载文件，以及校验和能证明什么。
nav_order: 6
lead: 运行之前，请将下载文件的 SHA-256 摘要与发行说明和 GitHub 的文件摘要进行核对。
---

# 校验下载文件

## 只使用官方来源

请从 [osert-org/osert-suite 的 GitHub 发布页](https://github.com/osert-org/osert-suite/releases/latest)或[下载页面]({{ site.baseurl }}/zh/download/)上的链接下载 OSERT Suite。不要使用第三方镜像或在其他地方分享的副本。固定链接使用 `/releases/latest/download/<asset>`：

- `osert-suite-linux-x64.appimage`
- `osert-suite-macos-arm64.dmg`
- `osert-suite-macos-x64.dmg`
- `osert-suite-windows-x64.zip`
- `osert-suite-linux-arm64.appimage`

`latest/download` 始终提供最新版本，因此在认定自己拿到的是某个特定版本之前，请先查看它指向哪个标签。在 GitHub 上，打开发布页查看最新链接指向的标签，或者打开该链接，查看结果 URL 中的标签。应用标题栏和“关于”对话框中的构建标识是 UTC 时间戳，例如 `20261203-190612`，它同时也是发布标签。

## 核对 SHA-256 摘要

每个版本都提供两个地方来核对下载文件的内容：

1. 发行说明中的 **Checksums (SHA-256)** 一节，每个文件一行 SHA-256。
2. GitHub 计算并直接显示在发布页每个文件旁边的 **SHA-256 摘要**。

在你的机器上计算文件的 SHA-256 摘要，确认全部 64 个十六进制字符都与发布页上的这两个值一致。

在 Linux 上：

```sh
sha256sum osert-suite-linux-x64.appimage
```

在 macOS 上：

```sh
shasum -a 256 osert-suite-macos-arm64.dmg   # or osert-suite-macos-x64.dmg
```

在 Windows 命令提示符中：

```bat
certutil -hashfile osert-suite-windows-x64.zip SHA256
```

或者使用 PowerShell：

```powershell
Get-FileHash -Algorithm SHA256 .\osert-suite-windows-x64.zip
```

将输出的摘要逐字符与 **Checksums (SHA-256)** 中该文件对应的一行以及 GitHub 显示的文件摘要进行比较。

## 校验和能证明什么，不能证明什么

- **校验和**证明**完整性**：你下载的文件与发布页上列出的字节完全一致，传输过程中没有损坏或截断。由于发行说明与发布文件位于同一个 GitHub 页面上，校验和只能防范下载损坏或镜像替换，不能防范账户被攻破。
- **数字签名**证明**真实性**：用受信任的签名密钥生成的签名可以确认发布者身份。这些安装包**没有为真实性进行数字签名**：macOS 应用由构建过程进行临时签名，以便 Apple Silicon 能够运行它，但未经公证；Windows ZIP 则完全没有签名。不要把临时签名当作开发者身份验证。
- **可重现构建**可以让任何人从带标签的源码提交重新构建，并直接比较字节。构建过程在 `tools/versions` 中固定了打包工具及其哈希值，但并不声称发布版本可以逐字节重现。

如果核对不一致，请不要运行该文件。删除它，从官方发布页重新下载；如果问题仍然存在，请[提交 issue](https://github.com/osert-org/osert-suite/issues)，并注明你核对的文件和发布标签。要报告 OSERT Suite 本身的安全问题，请使用[安全页面]({{ site.baseurl }}/zh/docs/security/)上说明的私下渠道。
