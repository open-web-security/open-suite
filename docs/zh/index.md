---
layout: default
title: Open Suite
description: 免费开源的 Web 安全测试工具 - 基于 ZAP 引擎的拦截代理与 Web 应用安全测试套件，内置重放器、测试器和协作器。
---

<section class="hero">
  <div class="wrap hero-inner">
    <div>
      <p class="sub">免费开源的 Web 安全测试</p>
      <h1>Open Suite</h1>
      <p class="lead">一个拦截代理，也是一套完整的 Web 应用安全测试工作台。抓取流量、探索站点、重放请求、执行爬虫与审计扫描，全部在一个窗口里完成，并且完全遵循 AGPL 许可证。</p>
      <div class="cta">
        <a class="btn btn-primary" href="{{ site.baseurl }}/zh/download/">下载 Open Suite</a>
        <a class="btn btn-ghost" href="{{ site.baseurl }}/zh/docs/getting-started/">开始使用</a>
        <a class="btn btn-ghost" href="https://github.com/open-web-security/open-suite">在 GitHub 上查看</a>
      </div>
      <p class="hero-note">每个系统只需下载一个自包含的文件。Java、ZAP 引擎和测试浏览器都已打包在内。</p>
    </div>
    <div class="hshot">
      <a href="{{ site.baseurl }}/images/dashboard.png">
        <img src="{{ site.baseurl }}/images/dashboard.png" alt="Open Suite 仪表盘，显示已完成的爬虫、正在运行的审计以及问题列表" width="1920" height="1080">
      </a>
    </div>
  </div>
</section>

<section class="osband" id="software-freedom">
  <div class="wrap">
    <h2>免费且开源</h2>
    <p>Open Suite 以 GNU AGPL v3.0 许可证发布。没有付费版本，也没有功能限制；你使用的工具，任何人都可以阅读和改进。</p>
    <div class="os-logos">
      <a href="https://www.fsf.org/"><img src="{{ site.baseurl }}/images/orgs/fsf.png" alt="自由软件基金会（Free Software Foundation）" loading="lazy"></a>
      <a href="https://www.opensource.org/"><img src="{{ site.baseurl }}/images/orgs/osi.svg" alt="开放源代码促进会（Open Source Initiative）" loading="lazy"></a>
      <a href="https://sfconservancy.org/"><img src="{{ site.baseurl }}/images/orgs/sfc.svg" alt="软件自由保护协会（Software Freedom Conservancy）" loading="lazy"></a>
      <a href="https://www.fsfe.org/"><img src="{{ site.baseurl }}/images/orgs/fsfe.svg" alt="欧洲自由软件基金会（Free Software Foundation Europe）" loading="lazy"></a>
      <a href="https://www.eff.org/"><img src="{{ site.baseurl }}/images/orgs/eff.svg" alt="电子前哨基金会（Electronic Frontier Foundation）" loading="lazy"></a>
    </div>
  </div>
</section>

<section class="band" id="features">
  <div class="wrap">
    <h2>一切尽在一个窗口</h2>
    <p class="intro">以代理为核心的工作流程，周围配齐各种工具：刚拦截到的请求，无需切换应用就能扫描、重放、模糊测试或比较。</p>
    <div class="grid">
      <div class="shot">
        <a href="{{ site.baseurl }}/images/target.png">
          <img src="{{ site.baseurl }}/images/target.png" alt="Open Suite 目标标签页，显示站点地图树和作用域控件" width="1920" height="1080" loading="lazy">
        </a>
      </div>
      <ul class="checks">
        <li>{% include check.html %}<div><strong>完整的代理优先套件。</strong><span>拦截、查看、重放、模糊测试并记录 HTTP 和 WebSocket 流量。</span></div></li>
        <li>{% include check.html %}<div><strong>基于 ZAP 引擎的扫描。</strong><span>通过引导式向导，用广受信任的检测引擎进行爬虫和审计。</span></div></li>
        <li>{% include check.html %}<div><strong>从首次启动开始引导。</strong><span>打开或新建项目，然后按步骤配置并启动扫描。</span></div></li>
        <li>{% include check.html %}<div><strong>适合不同任务的扫描级别。</strong><span>选择 Lightweight、Fast、Balanced 或 Deep，或者构建一个可完全控制深度和强度的 Custom 扫描。</span></div></li>
        <li>{% include check.html %}<div><strong>开放且可扩展。</strong><span>采用 AGPL v3.0，提供有文档说明的工具契约，并可从 jar 加载 Java 扩展。</span></div></li>
        <li>{% include check.html %}<div><strong>公开透明地开发。</strong><span>代码、问题、每个版本以及公开的<a href="https://github.com/open-web-security/open-suite/blob/main/ROADMAP.md">路线图</a>都在 GitHub 上。</span></div></li>
      </ul>
    </div>
  </div>
</section>

<section class="pad" id="screenshots">
  <div class="wrap">
    <div class="section-head">
      <h2>实际效果</h2>
      <p>同一个工作台跟随一个请求，从代理到站点地图、日志记录器和问题列表。</p>
    </div>
    <div class="gallery">
      <a class="card" href="{{ site.baseurl }}/images/target.png">
        <img src="{{ site.baseurl }}/images/target.png" alt="站点地图树，显示筛选后的主机和问题数量" width="1920" height="1080" loading="lazy">
        <span class="cap"><b>目标（Target）</b><span>站点地图、筛选器，以及约束每个工具和扫描的全局作用域。</span></span>
      </a>
      <a class="card" href="{{ site.baseurl }}/images/logger.png">
        <img src="{{ site.baseurl }}/images/logger.png" alt="日志记录器表格，列出应用程序和扫描引擎发出的请求" width="1920" height="1080" loading="lazy">
        <span class="cap"><b>日志记录器（Logger）</b><span>Open Suite 和扫描引擎发出的每个请求，最新的排在最前，并按工具标记。</span></span>
      </a>
    </div>
  </div>
</section>

<section class="pad soft" id="get-started">
  <div class="wrap">
    <div class="section-head">
      <h2>几分钟即可上手</h2>
      <p>选择你的系统，下载这一个文件并运行。无需安装，也不用另外获取运行时。</p>
    </div>
    <div class="download-grid">
      <div class="tile">
        <h3>{% include os-linux.html %} Linux</h3>
        <p class="meta">64 位 x86，glibc 2.25 或更高版本。一个 AppImage。</p>
        <a class="btn btn-primary" href="{{ site.baseurl }}/zh/download/#linux">下载 Linux 版</a>
      </div>
      <div class="tile">
        <h3>{% include os-mac.html %} macOS</h3>
        <p class="meta">Apple Silicon 或 Intel，macOS 12 或更高版本。磁盘映像（.dmg）。</p>
        <a class="btn btn-primary" href="{{ site.baseurl }}/zh/download/#macos">下载 macOS 版</a>
      </div>
      <div class="tile">
        <h3>{% include os-windows.html %} Windows</h3>
        <p class="meta">64 位 Windows 10 或 11。便携版 ZIP。</p>
        <a class="btn btn-primary" href="{{ site.baseurl }}/zh/download/#windows">下载 Windows 版</a>
      </div>
    </div>
    <div class="steps">
      <h3>从终端运行（Linux AppImage）</h3>
      <p>用一条命令获取并启动最新的 Linux AppImage。这个固定链接始终提供最新版本。</p>
      <pre class="copy"><code>f=opensuite-linux-x64.appimage \
  &amp;&amp; wget https://github.com/open-web-security/open-suite/releases/latest/download/$f \
  &amp;&amp; chmod +x $f \
  &amp;&amp; ./$f</code><button type="button" aria-label="复制命令">复制</button></pre>
      <p class="hero-note">想看分步说明？请阅读<a href="{{ site.baseurl }}/zh/docs/getting-started/">快速入门</a>或<a href="{{ site.baseurl }}/zh/download/">下载与校验指南</a>。</p>
    </div>
  </div>
</section>

<section class="pad" id="faq">
  <div class="wrap">
    <div class="section-head">
      <h2>常见问题</h2>
      <p>对大家最常问的问题给出简短回答。<a href="{{ site.baseurl }}/zh/docs/faq/">完整的常见问题</a>有更详细的说明。</p>
    </div>
    <div class="faq">
      <details><summary>Open Suite 可以作为 Burp Suite 的替代品吗？</summary><p>可以。Open Suite 提供以拦截代理为核心的工作流程，包含代理（Proxy）、重放器（Repeater）、测试器（Intruder）、协作器（Collaborator）、序列器（Sequencer）、解码器（Decoder）和比较器（Comparer），采用 AGPL v3.0 许可证，没有付费版本。Burp Suite 是 PortSwigger Ltd. 的商标。Open Suite 是独立项目，与 PortSwigger 没有关联，也未获得其认可。</p></details>
      <details><summary>它和 ZAP 有什么不同？</summary><p>Open Suite 使用 ZAP 引擎进行爬虫和扫描，并在其上提供以代理为核心的界面。所有检测都来自 ZAP。</p></details>
      <details><summary>支持哪些平台？</summary><p>64 位 Linux 通过 AppImage，macOS（Apple Silicon 或 Intel）通过磁盘映像，64 位 Windows 通过便携版 zip。每个包都自带运行时、引擎和浏览器。目前还没有 Linux ARM64、Intel Mac 专用或 32 位的构建。</p></details>
      <details><summary>需要安装什么吗？</summary><p>不需要。Java、扫描引擎和测试浏览器都包含在每个下载包中。在 macOS 上把应用拖到“应用程序”文件夹；在 Windows 上解压 zip 并运行 OpenSuite.exe。</p></details>
      <details><summary>它真的免费吗？</summary><p>是的。Open Suite 以 GNU AGPL v3.0 许可证发布。所有功能都是开放的，没有任何功能保留给付费版本。</p></details>
      <details><summary>我怎样参与贡献？</summary><p>改动通过从 fork 发起的拉取请求提交。请阅读 <a href="https://github.com/open-web-security/open-suite/blob/main/CONTRIBUTING.md">CONTRIBUTING.md</a>，并从<a href="https://github.com/open-web-security/open-suite/blob/main/ROADMAP.md">公开路线图</a>中挑选一项。</p></details>
    </div>
  </div>
</section>
