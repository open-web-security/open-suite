---
layout: default
title: 更新与卸载
description: 确认你的 OSERT Suite 版本，替换 AppImage、macOS 应用或 Windows 文件夹，并在不丢失工作成果的情况下移除应用。
nav_order: 5
lead: 发布版本是自包含的文件，因此更新就是替换文件，卸载就是删除文件。
---

# 更新与卸载

OSERT Suite 没有安装程序，也没有卸载程序。一个版本就是一个可以删除的文件或文件夹。你的项目和本地状态单独保存，替换或删除应用时不会被移除。

## 我用的是哪个版本？

构建标识是 UTC 时间戳，格式为 `YYYYMMDD-HHMMSS`，例如 `20261203-190612`。它显示在窗口标题栏和“关于”对话框中，也是 GitHub 上的发布标签。如果标题栏显示 `dev`，说明你运行的是开发构建，而不是发布版本。

## 更新

固定链接使用 `/releases/latest/download/<asset>`，始终提供最新版本。下载前，请查看 [GitHub 发布页](https://github.com/osert-org/osert-suite/releases/latest)，确认链接当前指向哪个标签。

### Linux AppImage

下载新的 `osert-suite-linux-x64.appimage` 覆盖旧文件，如果你的文件管理器不保留可执行权限，请重新给它加上，然后运行新文件。文件名保持不变，因此固定链接始终提供最新构建。已经在运行的旧 AppImage 会继续从自己的文件运行；重启它即可使用新构建。

### macOS 磁盘映像

下载新的磁盘映像（`osert-suite-macos-arm64.dmg`，Intel Mac 用 `osert-suite-macos-x64.dmg`），打开它，把新的 **OSERT Suite** 应用拖到“应用程序”，替换旧版本。如果旧应用正在运行导致 macOS 不允许替换，请先退出旧应用，把它移到废纸篓，再复制新应用进去。由于应用是临时签名且未经公证，替换后的应用首次启动时可能再次需要**系统设置 > 隐私与安全性 > 仍要打开**。

### Windows ZIP

下载新的 `osert-suite-windows-x64.zip` 并解压，然后用新的 **OSERTSuite** 文件夹替换现有文件夹。请先退出旧应用。该文件夹是便携的：可以放在任何位置，安装程序不会向系统写入任何内容。Windows 可能会对新的可执行文件再次弹出 SmartScreen 提示；请选择**更多信息**，然后选择**仍要运行**。

## 卸载

不需要通过操作系统卸载任何东西：

- **Linux**：删除 AppImage 文件。
- **macOS**：退出 OSERT Suite，把“应用程序”中的 **OSERT Suite.app** 移到废纸篓。
- **Windows**：退出 OSERT Suite，删除解压出来的 **OSERTSuite** 文件夹。

这些步骤都不会影响你的项目或 `~/.osertsuite/`。

## 会留下什么

- **项目**保存在你选择的位置。OSERT Suite 不会移动或删除它们。创建或保存项目时由你选择位置。
- **`~/.osertsuite/`** 保存解压出来的扫描引擎（`~/.osertsuite/engine`）、内置浏览器的配置文件（`~/.osertsuite/browser`）、已保存的设置、位于 `~/.osertsuite/ca/` 的本地生成 CA、位于 `~/.osertsuite/extensions.tsv` 的扩展列表，以及 `~/.osertsuite/logs/` 下的日志。
- `~/.osertsuite/` 下的其他小文件，例如启动时使用的可选内存限制，也会保留。

应用在更新或移除时不会删除这些文件。如果你有意删除 `~/.osertsuite/`，OSERT Suite 会恢复到首次运行的状态：生成新的 CA，重新解压引擎，浏览器也会获得全新的配置文件。

## 升级时保留你的工作成果

替换或移除某个版本之前，请备份：

1. 你的项目文件，无论保存在哪里；
2. 整个 `~/.osertsuite/` 目录，如果你使用扩展，还包括 `ca/` 和 `extensions.tsv`。

如果你把应用复制到了另一台机器，或者想恢复设置，请在安装新版本后把备份复制回来。新版本读取相同的位置，因此通常不需要恢复任何东西：你的项目和 `~/.osertsuite/` 文件会原样保留。

关于新下载文件完整性的问题，见[校验下载文件]({{ site.baseurl }}/zh/docs/verify/)。
