---
layout: default
title: 安装
description: 如何安装 OSERT Suite 的 AppImage、macOS 磁盘映像或 Windows ZIP，包括平台要求和启动故障排查。
nav_order: 4
lead: 每个平台一个下载包，Java 运行时、扫描引擎和测试浏览器都已包含在内。
---

# 安装

每个版本都是一个自包含的下载包。Java 运行时、ZAP 扫描引擎和 Chromium 测试浏览器都已打包在内，因此不需要另外安装任何东西，使用发布包时之后也不会再获取任何组件。

可以从[下载页面]({{ site.baseurl }}/zh/download/)或 [GitHub 发布页](https://github.com/osert-org/osert-suite/releases/latest)获取文件。固定下载链接使用 `/releases/latest/download/<asset>`，始终提供最新版本；如何查看链接当前指向哪个版本，见[校验下载文件]({{ site.baseurl }}/zh/docs/verify/)。

## 支持的平台和安装包

| 平台 | 安装包 | 文件 | 要求 |
|----------|---------|-------|--------------|
| Linux x86-64 | AppImage | `osert-suite-linux-x64.appimage` | glibc 2.25 或更高版本 |
| macOS 12 或更高版本，Apple Silicon | 磁盘映像 | `osert-suite-macos-arm64.dmg` | Apple Silicon（arm64） |
| macOS 12 或更高版本，Intel | 磁盘映像 | `osert-suite-macos-x64.dmg` | Intel（x86-64） |
| 64 位 Windows 10 或 11 | 便携版 ZIP | `osert-suite-windows-x64.zip` | 64 位 Windows |
| Linux ARM64 | AppImage | `osert-suite-linux-arm64.appimage` | 发行版提供的 Chromium 和 chromedriver，且两者版本相同 |

**没有 32 位的发布构建**。代码是可移植的 Java，但打包的运行时和浏览器是按平台固定的。Linux ARM64 AppImage（`osert-suite-linux-arm64.appimage`，或用 `./package-appimage.sh` 从源码构建）包含运行时和扫描引擎，但不包含浏览器，因为没有为 ARM64 Linux 构建的 Chromium 快照：请安装发行版的 Chromium 及其驱动程序（例如 Debian 上的 `chromium` 和 `chromium-driver`），OSERT Suite 会使用它们。

## Linux（AppImage）

下载 `osert-suite-linux-x64.appimage`。Linux 在你允许之前不会运行刚下载的文件，因此请先给它加上可执行权限。

使用文件管理器，无需终端：

1. 右键单击 **osert-suite-linux-x64.appimage**，选择**属性**。
2. 在**权限**选项卡中，勾选**允许作为程序执行文件**。
3. 关闭对话框，双击文件启动 OSERT Suite。

或者在终端中：

```sh
wget https://github.com/osert-org/osert-suite/releases/latest/download/osert-suite-linux-x64.appimage
chmod +x osert-suite-linux-x64.appimage
./osert-suite-linux-x64.appimage
```

不会安装任何东西，浏览器和引擎都在 AppImage 内部。由于内置运行时基于较旧的 glibc 构建，它可以在主流发行版上运行。

## macOS

Apple Silicon 下载 `osert-suite-macos-arm64.dmg`，Intel Mac 下载 `osert-suite-macos-x64.dmg`，打开后把 **OSERT Suite** 拖到“应用程序”。它自带 Java 运行时、扫描引擎和浏览器。

应用使用临时签名（ad hoc），而不是 Apple Developer ID 签名，并且未经 Apple 公证。因此 macOS 会在首次启动时拒绝一次。打开**系统设置 > 隐私与安全性**，点击关于 OSERT Suite 的提示旁边的**仍要打开**并确认。之后即可正常启动。

在 Mac 上，每个快捷键中的 Cmd 相当于 Ctrl，菜单位于窗口内、系统标题栏下方。如果你希望把菜单合并到 OSERT Suite 自己的标题栏中，请使用**设置 > 用户界面 > 显示**。

## Windows（64 位）

下载 `osert-suite-windows-x64.zip`，解压到任意位置，运行 **OSERTSuite** 文件夹中的 **OSERTSuite.exe**。不会安装任何东西：该文件夹自带 Java 运行时、包含引擎的发布 jar 以及浏览器，解压到哪里都能运行。

程序未签名，因此 Windows SmartScreen 会在首次启动前询问一次。点击**更多信息**，然后点击**仍要运行**。之后即可正常启动。

## 常见启动问题

- **双击 AppImage 没有任何反应。** 它还没有可执行权限。请按上文使用文件管理器的属性对话框，或者运行 `chmod +x osert-suite-linux-x64.appimage`。
- **macOS 提示无法打开应用。** 首次启动时这是正常的，因为应用是临时签名且未经公证。请使用**系统设置 > 隐私与安全性 > 仍要打开**。
- **SmartScreen 阻止了 Windows 程序。** 点击**更多信息**，然后点击**仍要运行**。ZIP 未签名。
- **在平铺式合成器下出现空白的白色窗口。** 在 sway、i3、Hyprland、river、dwl、bspwm 和 labwc 下，Java 的 X11 工具包需要一个提示。AppImage 和开发启动器会为这些桌面自动设置 `_JAVA_AWT_WM_NONREPARENTING=1`；如果你用其他方式启动应用，请在启动前自行设置该环境变量。
- **文字或控件看起来太小或太大。** 缩放比例在启动时检测并应用，可以在**设置 > 用户界面 > 显示**中更改。
- **内置浏览器无法启动。** 某些系统（包括较新的 Ubuntu 版本）限制非特权用户命名空间。请勾选**设置 > 工具 > 浏览器 > “允许 OSERT Suite 内置浏览器在无沙箱模式下运行”**，然后重启浏览器。
- **似乎缺少某个组件。** 发布包是完整的：引擎、浏览器、驱动程序和运行时都已打包，只有 Linux ARM64 AppImage 使用系统的 Chromium 和 chromedriver。如果你运行的是从源码构建的开发版本，请用 `./fetch-zap.sh`、`./fetch-browser.sh` 和 `./fetch-jdk.sh` 获取固定版本的引擎、浏览器和 JDK。没有安装浏览器的普通开发 jar 在第一次打开浏览器时，可能会提供在应用内下载浏览器的选项。
- **你的平台不在列表中。** 没有 32 位的发布构建。请使用上面列出的受支持平台之一。

## 无窗口运行

使用 `--headless` 启动 OSERT Suite，可以在没有窗口的情况下运行，适用于服务器或构建机器。代理监听器、扫描引擎、REST API 和 MCP 服务器会像有窗口时一样启动，智能体可以通过 MCP 或 REST 完成同样的操作。指定一个项目文件即可打开它；如果文件尚不存在，则会创建它；不指定时，会话是临时的。

```sh
./osert-suite-linux-x64.appimage --headless work.osertsuite                        # Linux
/Applications/OSERTSuite.app/Contents/MacOS/OSERTSuite --headless work.osertsuite  # macOS
OSERTSuite.exe --headless work.osertsuite                                         # Windows
```

- **先在应用中完成设置。** 无窗口启动使用与有窗口启动相同的设置：先在窗口中，在**设置 > 套件**下打开 REST API，并在**设置 > AI** 下添加一个智能体。然后再以无窗口方式启动。
- **准备就绪时**，它会打印一行 `osertsuite-headless-ready`，其中包含代理端口、REST API 端口和 MCP 地址。
- **没有人能回答询问。** 如果智能体请求的更改在窗口模式下需要确认，该更改会被拒绝。重新打开的项目中的扫描和实时任务会等待恢复，与启动对话框的默认行为相同。
- **用 Ctrl+C 或系统的停止信号停止它。** 退出时会保存项目，与关闭窗口时一样。Windows 会立即结束被强制终止的进程，没有机会保存；不过项目在使用过程中仍会持续写入文件。
- **在 Windows 上，程序没有自己的控制台。** 把输出重定向到文件才能看到就绪信息（`OSERTSuite.exe --headless work.osertsuite > osertsuite.log`），并用 `taskkill /IM OSERTSuite.exe /F` 或任务管理器结束它。
- **它不会自行重启。** 窗口版本会重新启动以应用内存限制或显示缩放；无窗口启动从不这样做，因此服务管理器会一直管理它启动的那个进程。用 `JAVA_TOOL_OPTIONS=-Xmx4g` 设置内存限制。
- **不是项目文件的名称会阻止启动**并报错：项目文件以 `.osertsuite` 结尾。不保存到任何地方的会话会丢失工作成果，而且没有人能看到。
- **它会边运行边保存**，有更改时每 30 秒保存一次，与有窗口时一样。
- **因为没有窗口而被略过的功能：** 扩展（它们的标签页和菜单无处放置），以及服务器要求平台身份验证时的凭据提示，这类请求会被拒绝。

## 诊断

未捕获的错误会保存在 `~/.osertsuite/logs/errors.log` 中，即使应用是从没有控制台的桌面图标启动的也一样。如需更完整的跟踪信息，请用 `--debug` 参数启动应用：每次会话都会写入一个带日期的文件，例如 `~/.osertsuite/logs/osertsuite-20261203-190612.log`，并在控制台打印相同的内容。日志会在启动时记录 OSERT Suite 版本、Java 版本和操作系统。

如果问题仍然存在，请[提交 issue](https://github.com/osert-org/osert-suite/issues)，并说明你运行的版本（标题栏中的时间戳）以及平台和操作系统版本。macOS 和 Windows 版本比 Linux 版本更新，因此来自这些平台的报告尤其有用。关于下载安全性的问题，见[校验下载文件]({{ site.baseurl }}/zh/docs/verify/)。
