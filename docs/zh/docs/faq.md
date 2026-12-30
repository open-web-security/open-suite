---
layout: default
title: 常见问题
description: 关于 Open Suite 及其工具、平台、扩展、更新和本地数据的常见问题解答。
nav_order: 9
lead: 简短的回答，并附上详细说明页面的链接。
---

# 常见问题

## Open Suite 可以作为 Burp Suite 的替代品吗？

可以。Open Suite 提供以拦截代理为核心的工作流程，包含代理（Proxy）、HTTP 历史、重放器（Repeater）、测试器（Intruder）、协作器（Collaborator）、序列器（Sequencer）、解码器（Decoder）和比较器（Comparer），采用 GNU AGPL v3.0 许可证，没有付费版本，也没有功能限制。可以从[快速入门]({{ site.baseurl }}/zh/docs/getting-started/)开始。

Burp Suite 是 PortSwigger Ltd. 的商标。Open Suite 是独立项目，与 PortSwigger 没有关联，也未获得其认可。

## Open Suite 与 ZAP 是什么关系？

Open Suite 使用 ZAP 引擎进行爬虫和扫描，并在其上提供以代理为核心的界面和工作流程。ZAP 作为独立进程以无界面方式运行；所有检测都来自它，它发现的问题会被映射到 Open Suite 的问题视图中。如果你信任 ZAP 的检测能力，但想要一个以代理为核心的工作台，Open Suite 就是这样一个前端。我们自己编写的一个小型附加组件运行在引擎内部，用于处理其 API 没有提供的功能。见[工具与参考]({{ site.baseurl }}/zh/docs/tools/)。

## 它支持哪些工具和平台？

工具集包括仪表盘（Dashboard）、目标（Target）、代理（Proxy）、日志记录器（Logger）、测试器（Intruder）、重放器（Repeater）、协作器（Collaborator）、序列器（Sequencer）、解码器（Decoder）、比较器（Comparer）、整理器（Organizer）、扩展（Extensions）和探索（Discover）（扫描器检查项位于设置中）。它可以在 Linux x86-64（glibc 2.25 或更高版本）、Apple Silicon 或 Intel 上的 macOS 12 或更高版本，以及 64 位 Windows 10 或 11 上运行。没有 Linux ARM64 或 32 位构建。见[工具]({{ site.baseurl }}/zh/docs/tools/)和[安装]({{ site.baseurl }}/zh/docs/install/)。

## 下载包中包含什么？

每个版本都是一个自包含的文件或文件夹，包含自己的 Java 25 运行时、ZAP 扫描引擎和 Chromium 测试浏览器。引擎在首次使用时解压一次到 `~/.opensuite/engine`，浏览器使用 `~/.opensuite/browser` 下的隔离配置文件运行，已经通过代理转发并信任该 CA。使用发布包时之后不会再下载任何东西。见[快速入门]({{ site.baseurl }}/zh/docs/getting-started/)。

## 为什么浏览器需要首次运行设置，或者拒绝启动？

内置浏览器已经为代理配置好了。在限制非特权用户命名空间的系统上（例如较新的 Ubuntu 版本），只有勾选**设置 > 工具 > 浏览器 > “允许 Open Suite 内置浏览器在无沙箱模式下运行”**后它才会启动。在 macOS 上，*应用*首次启动被拒绝是出于另一个原因：它是临时签名且未经公证的，因此需要**系统设置 > 隐私与安全性 > 仍要打开**。在 Windows 上，在 SmartScreen 中点击**更多信息**，然后点击**仍要运行**。见[安装]({{ site.baseurl }}/zh/docs/install/)。

## Mac 应用经过公证了吗？Windows ZIP 有签名吗？

没有。macOS 应用经过临时签名，以便 Mac 能够运行它，但未经 Apple 公证。Windows ZIP 没有签名。请只从官方 GitHub 发布页下载，并核对公布的摘要。详情见[校验下载文件]({{ site.baseurl }}/zh/docs/verify/)。

## 窗口右下角的数字是什么意思？

它是 Open Suite 运行的所有内容的内存总量：应用程序、扫描引擎、它启动的浏览器以及内存中保存的扫描数据，并与电脑的内存一起显示。将鼠标悬停在上面可以查看明细。在 Linux 上它从 `/proc` 读取比例占用内存（PSS）；在 macOS 和 Windows 上读取进程常驻内存，只有在无法读取进程信息时才退回到 JVM 堆内存。

## 项目文件会有多大？

相对于它保存的内容来说很小。项目保存爬虫获取的每个页面、你手动完成的所有操作，以及每个问题及其完整的请求和响应。审计会对每个端点发送数千个探测请求，这些探测响应默认只保存响应头，因此扫描较多的项目大约只有原本大小的十分之一。会话打开期间，日志记录器仍会列出每个探测请求。**设置 > 项目 > 日志**可以保留探测响应体并限制大型响应体的大小，**设置 > 项目 > 作用域**可以停止记录作用域外的流量。**项目 > 项目大小**显示字节用在了哪里，**项目 > 保存副本**会写出一个只包含作用域内条目的较小副本。

## 它真的免费吗？

是的。Open Suite 以 GNU AGPL v3.0 许可证发布，所有功能都是开放的，没有任何功能保留给付费版本。你可以使用、研究、修改和分享它；如果你分发修改后的版本，或者将其作为网络服务运行，你需要以相同的许可证发布你的更改。

## 我可以编写扩展吗？

可以。扩展是通过**扩展 > 已安装**添加的 jar，其入口点是一个实现 `opensuite.core.ToolModule` 的类。它运行在自己的线程上，它的标签页会加入标签栏，它声明的 sink 会出现在“发送到”菜单中。它可以向报文编辑器添加标签页，向右键菜单添加菜单项，以及添加一个查看并可以修改每个请求和响应的处理器。保存的状态只能包含 JDK 的值类型和集合类型以及套件自身的类。扩展列表保存在 `~/.opensuite/extensions.tsv` 中，当全局自动重新加载选项和该行的“自动重新加载”复选框都勾选时，扩展会在启动时重新加载。见[工具]({{ site.baseurl }}/zh/docs/tools/)以及项目的 `CONTRACT.md` 和 `CONTRIBUTING.md`。

## 如何更新或移除 Open Suite？

没有安装程序或卸载程序。用新版本替换 AppImage、“应用程序”中的应用或解压出来的 Windows 文件夹；要移除它，删除该文件或文件夹即可。你的项目保存在你选择的位置，`~/.opensuite/`（设置、CA、引擎、浏览器配置文件和扩展列表）不会被改动。如果想留一份安全副本，请在升级前备份这两者。见[更新与卸载]({{ site.baseurl }}/zh/docs/update-uninstall/)。

## 设置和其他数据存放在哪里？

每个工具的设置都在通过顶栏齿轮打开的同一个设置对话框中：项目级设置写入项目文件，而全局首选项保存在 Java 用户首选项（`opensuite.v1`）中。本地状态保存在 `~/.opensuite/` 中：解压出来的引擎、浏览器配置文件、`ca/` 中的 CA、`extensions.tsv` 中的扩展列表，以及 `logs/` 下的日志。CA 在首次使用时本地生成，绝不会被传输；请把它当作凭据对待。没有遥测。见[工具]({{ site.baseurl }}/zh/docs/tools/)。

## 如何参与贡献？还有哪些功能尚未完成？

欢迎任何规模的贡献，从一行修复到一整个工具，每项更改都会经过审查、合并并署名致谢。[路线图](https://github.com/open-web-security/open-suite/blob/main/ROADMAP.md)列出了界面中已经布局但尚未实现的功能，每项都有一个参考编号；应用中的 探索 > 路线图 标签页显示同样的列表。入门请参见 [CONTRIBUTING.md](https://github.com/open-web-security/open-suite/blob/main/CONTRIBUTING.md)。发现 Open Suite 本身的安全问题？请使用[安全页面]({{ site.baseurl }}/zh/docs/security/)上说明的私下渠道。
