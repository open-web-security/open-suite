---
layout: default
title: 工具与参考
description: OSERT Suite 每个工具、项目管理、设置、扩展和本地数据存储的参考。
nav_order: 3
lead: 一个窗口、一个共享上下文，Web 应用测试的每个环节都有对应的工具。
---

# 工具与参考

OSERT Suite 是一个外壳，围绕一个共享上下文承载各个相互独立的工具。代理捕获的流量进入同一个报文存储；站点地图、Logger 和 Dashboard 据此更新。所有检测都来自 ZAP 引擎，OSERT Suite 通过 ZAP 的本地 API 以无界面方式驱动它。正如 [CONTRIBUTING.md](https://github.com/osert-org/osert-suite/blob/main/CONTRIBUTING.md) 所说：“All detection is ZAP's; OSERT Suite keeps none of its own.”（所有检测都由 ZAP 完成，OSERT Suite 不保留自己的检测。）我们自己编写的一个小型附加组件运行在引擎内部，用于处理其 API 没有提供的功能，例如暂存已暂停扫描的请求，以及报告每个地址上审计的进度。

## 工具集

| 工具 | 作用 |
|------|--------------|
| **Dashboard** | 实时任务、问题和事件日志。通过引导式向导启动扫描，可选择从 Lightweight 到 Deep 的配置或 Custom 配置。 |
| **Target** | 站点地图树，每个主机带一个挂锁，提供完整的筛选器，以及约束每个工具并约束扫描引擎的全局作用域（URL 前缀或正则规则）。 |
| **Proxy** | 拦截、可筛选的 HTTP 历史、WebSocket 捕获、HTTP 和 WebSocket 的匹配与替换，以及一个本地证书颁发机构，在访问每个主机时为其签发证书。 |
| **Scanner** | 对目标进行爬虫和审计，或者审计任意历史记录中的单个请求。扫描检查项在**设置 > 工具 > Scanner**中配置，而不在顶部标签栏上。扫描可以使用浏览器的会话或自己的登录保持登录状态，并通过针对应用验证过的会话检查来监控。实时视图显示爬虫过程以及在每个地址上运行的规则；引擎的主动和被动规则可以启用、禁用或设置阈值。 |
| **Logger** | 完整记录 OSERT Suite 和引擎发出的每个请求，最新的排在最前，并按发出请求的工具标记。 |
| **Intruder** | 四种攻击类型，支持载荷集合和载荷处理。 |
| **Repeater** | 在编号标签页中编辑并重新发送请求；可以把标签页分组，并按顺序或并行发送一组请求，以测试竞态条件。 |
| **Collaborator** | 捕获带外交互，用于发现盲漏洞。 |
| **Organizer** | 暂存并注释感兴趣的请求，以备后用。 |
| **Agents** | 让本机上的 AI 工具（如 Claude Code 和 Codex）通过 MCP 使用 OSERT Suite。每个 AI 工具都是一个智能体，拥有自己的令牌、一个暂停它的开关，以及每次调用的记录；会做出更改的调用会先征求确认。智能体可以打开、读取、修改和发送 Repeater 标签页，每次询问时都会显示相应的请求。服务器在 设置 > AI 中配置。 |
| **Locator** | 在项目流量中搜索文本，或者搜索其中的注释、脚本、引用和参数。 |
| **Sequencer** | 通过熵测试分析令牌的随机性。 |
| **Decoder** | 链式的编码、解码和哈希变换。 |
| **Comparer** | 在请求、响应或任意条目之间进行按词和按字节的差异比较。 |
| **Authorisation** | 同时使用多个账户测试访问控制。每个账户在各自的浏览器中登录；主账户的每个请求都会以其他各账户自己的会话再发送一次，并在矩阵中比较响应。来自扩展商店的扩展，随 OSERT Suite 一同安装。 |
| **Extensions** | 从扩展商店安装扩展，从 jar 加载 Java 扩展并作为工具运行，浏览引擎的附加组件目录，阅读模块 API，并维护脚本库和自定义扫描检查项。从工具中运行已保存的脚本已列入路线图。 |
| **Discover** | 入门指南和实时路线图。 |

右键单击任意请求或响应，可以在工具之间发送它。所有工具的设置都位于同一个设置对话框中（顶栏中的齿轮），包括会话处理规则、测试浏览器和扫描配置库。

扫描配置分为从 Lightweight、Fast、Balanced 到 Deep 的几个级别，另有一个 Custom 配置，它有自己的界面，用于设置爬虫深度、攻击强度和测试的输入点。各级别测试的范围相同，区别只在于爬虫走多远、审计探测多深入；它们在检查哪些内容上从不不同。把满意的配置保存到配置库，下次可以继续使用。

## 项目管理

项目保存爬虫获取的页面、你手动捕获的流量，以及每个问题及其完整的请求和响应。默认情况下，审计探测的响应只保存响应头，这样扫描较多的项目也能保持较小。会话打开期间，Logger 仍会列出每个探测请求。

- 启动时、主窗口构建之前，打开或新建项目。
- 把项目保存在你喜欢的任何位置；OSERT Suite 不会替你把项目存放在隐藏文件夹中。
- **项目 > 项目大小**显示项目中的字节用在了哪里。
- **项目 > 保存副本**会写出一个更小的副本，可以只包含作用域内的条目，或者减少部分工具的数据。
- **设置 > 项目 > 日志**可以保留审计探测的响应体，并限制大型响应体的大小；**设置 > 项目 > 作用域**可以让代理停止记录作用域外的流量。

项目级设置保存在项目文件中，因此你分享的项目会带上保存时生效的选项。旧版本保存的项目仍然可以打开。

## 应用设置

每个工具的设置都在**同一个设置对话框**中，可以通过顶栏中的齿轮或从工具本身打开。其中包括项目选项、会话处理规则、测试浏览器及其沙箱选项、扫描配置库、扩展使用的 Java 环境，以及缩放和 Mac 上菜单显示方式等显示选项。

## 配置管理

有两类已保存的配置需要区分：

- **扫描配置**：在 Dashboard 向导中选择一个级别，构建一个可完全控制爬虫深度、攻击强度和测试输入的 Custom 配置，并把它保存到配置库以便重复使用。
- **已保存的设置**：项目级设置，包括保留审计响应体和限制大型响应体等选项，会写入项目文件，并在打开项目时读回。全局首选项保存在 Java 用户首选项（`osertsuite.v1`）中；仅供扩展使用的首选项（`ext.*`）以及未被覆盖的凭据、上游代理和 OAST 配置块不会写入项目文件。扩展列表单独保存在 `~/.osertsuite/extensions.tsv` 中。

## Extensions

**Extensions > Store** 会先列出项目自己的扩展商店 [OSERT Extensions](https://github.com/osert-org/osert-extensions) 中的扩展，然后是引擎的附加组件。每个扩展都以源代码形式保存在那里，经过审查，并由项目自行构建；OSERT Suite 在读取目录之前会先验证其签名，并且只有当下载的扩展的大小和 SHA-256 与目录所列一致时才会保留它。安装和更新无需重启即可加载扩展。有一个扩展已预先安装：[Authorisation Analyser](https://github.com/osert-org/osert-extensions/blob/main/extensions/authorisation-analyser/README.md)，即 **Authorisation** 标签页。它通过商店更新，可以在 **Extensions > 已安装** 中移除；移除后不会再自动安装。商店页面说明了如何提议新的扩展。

你自己的扩展是一个 Java jar，通过**Extensions > 已安装（添加）**加入。[CONTRIBUTING.md](https://github.com/osert-org/osert-suite/blob/main/CONTRIBUTING.md) 描述了这一契约：

> "An extension is the same contract in a jar of its own, in a package outside `osertsuite`. Put the class in a jar and add the jar under Extensions > Installed (Add). Its entry point is the one class that implements `osertsuite.core.ToolModule` and has a public constructor with no arguments; if a jar has several, name the one to run in `META-INF/services/osertsuite.core.ToolModule`."

它的标签页会加入标签栏，它的菜单会加入菜单栏，它声明的 `sink()` 会出现在“发送到”菜单中。它还可以向报文编辑器添加标签页，向右键菜单添加菜单项（位于 **Extensions** 及其名称之下），以及添加一个处理器，查看并可以修改任何工具（包括代理）发送的每个请求和响应。扩展运行在自己的线程上，而不是事件线程上：

> "It gets a thread of its own, `osertsuite-ext-<name>`, and every call into it, and every event the suite raises for it, is made there, one at a time. So `tabs()` and `menus()` build their components before anything is on screen, and anything that has to happen on the event thread is the extension's to post there with `SwingUtilities.invokeLater`."

监听器使用容量为 256 个事件的队列；如果监听器运行超过五秒，扩展会被标记为无响应，新事件会暂停，直到扩展被移除或恢复。套件会等待编辑器标签页、菜单项和流量处理器，各自有时间限制（分别为两秒、一秒和五秒）；超时的会被略过，报文原样继续传递。对于保存的状态，有一条重要限制：

> "A saved state (`saveState()`) may hold only the JDK's value and collection types and the suite's own classes. One that holds a class of the extension's own is left out when the project is saved, and the extension's Errors say so."

扩展的依赖库可以放在 jar 中，也可以放在**设置 > Extensions > 核心扩展设置**（Java 环境）下的文件夹中，该文件夹位于每个扩展的类路径上；扩展自带的库副本优先于套件的副本。

> "The list of extensions is kept in `~/.osertsuite/extensions.tsv`, and they load again at startup when "Automatically reload extensions on startup" and the row's Auto-reload box are both ticked."

要开发扩展，请阅读仓库中的 `CONTRACT.md`，了解完整的工具契约、`SuiteContext` 和共享的 UI 辅助类。欢迎通过拉取请求贡献代码，包括扩展；参见 [CONTRIBUTING.md](https://github.com/osert-org/osert-suite/blob/main/CONTRIBUTING.md)。

## 数据存储与隐私

本地状态保存在 `~/.osertsuite/` 中：

- `engine`：首次使用时从发布包中解压出来的扫描引擎。
- `browser`：内置浏览器的隔离配置文件，以及辅助程序的 `window-icon.log`。
- `ca`：本地生成的证书颁发机构。
- `extensions.tsv`：已安装扩展的列表。
- `logs`：`errors.log`，以及启用调试日志时按日期生成的会话日志。
- 最近的项目，以及可选内存限制等小型启动器状态文件。

全局首选项通过 Java 用户首选项（`osertsuite.v1`）保存，而项目保存在你选择的位置。更新或移除应用时，OSERT Suite 不会删除你的项目或 `~/.osertsuite/` 中的文件。

CA 在首次使用时本地生成，绝不会传输到任何地方。任何能读取它的人都可以拦截这台机器经代理的 TLS 流量，因此请把 CA 的副本当作凭据对待。OSERT Suite 的状态都保存在本地：它不会把你的流量或设置发送给第三方服务，也没有遥测或跟踪。出于设计考虑，它没有任何 AI 功能，因为在这类工具的使用环境中，把流量发送给第三方模型是不可接受的。信任边界和安全使用方法见[安全页面]({{ site.baseurl }}/zh/docs/security/)。
