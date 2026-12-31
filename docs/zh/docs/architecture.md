---
layout: default
title: 架构
description: "OSERT Suite 的组成方式 - 共享上下文、工具模块、ZAP 引擎和浏览器、项目存储、扩展以及发布流水线。"
nav_order: 8
lead: OSERT Suite 是一个外壳，围绕一个共享上下文承载各个相互独立的工具。下面的示意图描述的是仓库当前的实际情况。
---

# 架构

<p>该应用是一个 Java Swing 桌面程序。一个小型外壳构建窗口，每个工具向窗口贡献标签页，所有共享状态都保存在一个对象中。检测工作交给内置的 ZAP 引擎；OSERT Suite 不实现自己的扫描规则。</p>

<h2>主要组件</h2>

<figure class="figure">
  <img src="{{ site.baseurl }}/assets/diagrams/components.svg" alt="示意图：Swing 外壳包含一排工具标签页，围绕中央的 SuiteContext，并有一个共享的设置对话框" loading="lazy">
  <figcaption>外壳、工具模块和共享上下文。工具之间不直接通信。</figcaption>
</figure>

<p><code>SuiteContext</code> 是中枢。它保存包含所有已捕获流量的报文存储、目标作用域、设置、问题列表、扫描任务和 Collaborator。工具在 <code>init(ctx)</code> 中接收它一次，然后通过 <code>tabs()</code> 贡献组件。内置工具在 <code>Bootstrap.registerTools</code> 中注册；Java 扩展在窗口构建之后通过 <code>ToolHost</code> 贡献它的标签页。</p>

<h2>共享上下文与数据流</h2>

<figure class="figure">
  <img src="{{ site.baseurl }}/assets/diagrams/context-data-flow.svg" alt="示意图：流量从代理流入报文存储，再传给更新站点地图、Logger 和 Dashboard 的监听器，扫描器把发现的问题写回共享上下文" loading="lazy">
  <figcaption>流量单向流入存储；监听器更新各个视图；扫描器把引擎发现的问题映射为问题列表。</figcaption>
</figure>

<p>代理把一次交互捕获到 <code>ctx.store()</code> 中。存储会通知监听器，站点地图、Logger 和 Dashboard 根据这些事件更新。扫描工作交给 <code>osertsuite.engine</code>，它负责爬虫和审计，并把 ZAP 发现的问题映射到共享的问题列表，把它的流量映射到 Logger。</p>

<h2>Java 应用、浏览器与 ZAP</h2>

<figure class="figure">
  <img src="{{ site.baseurl }}/assets/diagrams/runtime-integration.svg" alt="示意图：内置 Java 运行时运行 OSERT Suite，另有一个带 OSERT Suite 附加组件的独立无界面 ZAP JVM、使用隔离配置文件并经代理转发的 Chromium，以及一个回环 REST API" loading="lazy">
  <figcaption>应用、内嵌浏览器和扫描引擎作为独立进程运行，由内置的 Java 运行时启动。</figcaption>
</figure>

<p>扫描引擎在自己的 JVM 中以无界面方式运行，位于 <code>~/.osertsuite/engine</code>，首次使用时从发布 jar 中解压一次。OSERT Suite 自己的一个小型附加组件（由 <code>tools/build-gate.sh</code> 构建）运行在引擎内部，用于处理其 API 没有提供的功能，例如暂存已暂停扫描的请求，以及接收实时审计检查所需的代理流量副本。引擎发送的一切都经过同一台机器上 OSERT Suite 中的一个中继，因此网络设置对它的爬虫和审计同样有效，就像对代理一样。测试浏览器是固定版本的 Chromium 构建，使用隔离的配置文件，已经通过代理转发，并且已经信任 OSERT Suite 唯一的本地证书颁发机构（它在访问每个主机时为其签发证书）。界面通过 ZAP 的内部 HTTP API（<code>osertsuite.engine.ZapApi</code>）驱动引擎，同时 OSERT Suite 也提供自己的回环 REST API（在设置中启用时，<code>osertsuite.core.RestApi</code> 监听 <code>127.0.0.1:1337/v0.1</code>），端到端冒烟测试会用它针对本地测试环境进行测试。</p>

<h2>项目存储与扩展</h2>

<figure class="figure">
  <img src="{{ site.baseurl }}/assets/diagrams/project-storage.svg" alt="示意图：保存的项目文件包含报文存储、作用域、问题、设置和任务；旁边是保存引擎、CA、浏览器配置文件和扩展列表的 ~/.osertsuite 目录；一个 jar 扩展加入标签栏" loading="lazy">
  <figcaption>项目文件保存会话；<code>~/.osertsuite/</code> 保存本机状态；扩展是实现同一工具契约的 jar。</figcaption>
</figure>

<p>项目保存爬虫结果、手动发出的请求，以及每个问题及其完整的请求和响应。默认情况下，审计探测的响应只保存响应头，这样扫描较多的项目也能保持较小。<code>~/.osertsuite/</code> 下的本地状态包括解压出来的引擎、本地生成的证书颁发机构、浏览器配置文件、最近的项目和扩展列表，而全局首选项保存在 Java 用户首选项中。从 jar 加载的扩展运行在自己的线程上，它保存的状态只能包含 JDK 的值类型和套件自身的类。</p>

<h2>构建与发布流水线</h2>

<figure class="figure">
  <img src="{{ site.baseurl }}/assets/diagrams/build-pipeline.svg" alt="示意图：固定版本提供给获取脚本，release.sh 构建自包含的 jar，各平台打包脚本、冒烟测试和草稿版本，最后由维护者发布固定下载链接" loading="lazy">
  <figcaption>一个源码版本、固定的输入、各平台的安装包，以及由维护者控制的发布。</figcaption>
</figure>

<p><code>tools/versions</code> 固定了 Java、ZAP、Chromium、appimagetool 和内置依赖库的确切内容；获取脚本在使用前会校验它们的哈希值。<code>release.sh</code> 构建一个内嵌引擎的自包含 jar，各平台脚本再把它打包成 AppImage、macOS 磁盘映像或 Windows zip。持续集成在 Linux、macOS 和 Windows 上编译和测试；macOS 和 Windows 工作流还会运行端到端冒烟测试，AppImage 工作流在 Linux 上同样如此。</p>

<h2>发布完整性</h2>

<figure class="figure">
  <img src="{{ site.baseurl }}/assets/diagrams/release-integrity.svg" alt="示意图：构建产物通过冒烟测试，发布的版本在发行说明中显示 Checksums (SHA-256) 一节，同时显示 GitHub 为每个文件计算的摘要，用户将本地 SHA-256 哈希与两者核对" loading="lazy">
  <figcaption>每个版本都会在发行说明中发布 Checksums (SHA-256) 列表，同时 GitHub 会在每个文件上显示摘要。</figcaption>
</figure>

<p>具体命令以及校验和能证明什么，见<a href="{{ site.baseurl }}/zh/docs/verify/">校验下载文件</a>。只有通过端到端冒烟测试的产物才会附加到草稿版本中，何时发布由维护者决定。</p>
