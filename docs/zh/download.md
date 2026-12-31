---
layout: default
title: 下载 Open Suite
description: 下载适用于 Linux、macOS 或 Windows 的 Open Suite，包含系统要求、安装步骤和校验和验证。
---

<section class="page-header">
  <div class="wrap">
    <h1>下载 Open Suite</h1>
    <p class="lead">选择你的系统。每个下载包都是自包含的，内置自己的 Java 25 运行时、ZAP 扫描引擎和 Chromium 测试浏览器。</p>
  </div>
</section>

<section class="pad">
  <div class="wrap">
    <div class="download-grid">
      <div class="tile" id="linux">
        <h2>{% include os-linux.html %} Linux x86-64</h2>
        <p class="meta">AppImage。glibc 2.25 或更高版本，64 位 x86。</p>
        <ul>
          <li>便携的单个文件，无需安装</li>
          <li>可在主流发行版上运行</li>
          <li>内置 Java、ZAP 引擎和浏览器</li>
        </ul>
        <a class="btn btn-primary" href="https://github.com/open-web-security/open-suite/releases/latest/download/opensuite-linux-x64.appimage">下载 AppImage</a>
        <a class="btn btn-primary" href="https://github.com/open-web-security/open-suite/releases/latest/download/opensuite-linux-arm64.appimage">ARM64 AppImage</a>
      </div>
      <div class="tile" id="macos">
        <h2>{% include os-mac.html %} macOS</h2>
        <p class="meta">磁盘映像（.dmg）。macOS 12 或更高版本，Apple Silicon 或 Intel。</p>
        <ul>
          <li>把 Open Suite 拖到“应用程序”</li>
          <li>临时签名（ad hoc），未经 Apple 公证</li>
          <li>内置 Java、ZAP 引擎和浏览器</li>
        </ul>
        <a class="btn btn-primary" href="https://github.com/open-web-security/open-suite/releases/latest/download/opensuite-macos-arm64.dmg">Apple Silicon DMG</a>
        <a class="btn btn-primary" href="https://github.com/open-web-security/open-suite/releases/latest/download/opensuite-macos-x64.dmg">Intel DMG</a>
      </div>
      <div class="tile" id="windows">
        <h2>{% include os-windows.html %} Windows x64</h2>
        <p class="meta">便携版 ZIP。64 位 Windows 10 或 11。</p>
        <ul>
          <li>解压到任意位置并运行 OpenSuite.exe</li>
          <li>未签名，因此 SmartScreen 会询问一次</li>
          <li>内置 Java、ZAP 引擎和浏览器</li>
        </ul>
        <a class="btn btn-primary" href="https://github.com/open-web-security/open-suite/releases/latest/download/opensuite-windows-x64.zip">下载 ZIP</a>
      </div>
    </div>

    <div class="notice">
      <p><strong>当前平台范围：</strong>没有 32 位构建。Linux ARM64 AppImage 不自带浏览器：它使用系统的 Chromium 和 chromedriver。系统要求和启动说明见<a href="{{ site.baseurl }}/zh/docs/install/">安装与故障排查</a>。</p>
    </div>
  </div>
</section>

<section class="pad soft">
  <div class="wrap">
    <div class="prose">
      <h2>系统要求</h2>
      <div class="table-wrap">
        <table>
          <thead><tr><th>系统</th><th>安装包</th><th>最低要求</th></tr></thead>
          <tbody>
            <tr><td>Linux x86-64</td><td><code>opensuite-linux-x64.appimage</code></td><td>glibc 2.25 或更高版本；支持 FUSE 或可解压 AppImage 的桌面环境</td></tr>
            <tr><td>macOS Apple Silicon</td><td><code>opensuite-macos-arm64.dmg</code></td><td>Apple Silicon 上的 macOS 12 或更高版本</td></tr>
            <tr><td>macOS Intel</td><td><code>opensuite-macos-x64.dmg</code></td><td>Intel Mac 上的 macOS 12 或更高版本</td></tr>
            <tr><td>Windows x64</td><td><code>opensuite-windows-x64.zip</code></td><td>64 位 Windows 10 或 11</td></tr>
            <tr><td>Linux ARM64</td><td><code>opensuite-linux-arm64.appimage</code></td><td>发行版提供的 Chromium 和 chromedriver，且两者版本相同</td></tr>
          </tbody>
        </table>
      </div>
      <p>除 Linux ARM64 AppImage 使用系统的 Chromium 外，每个安装包都自带 Java 25 运行时、扫描引擎和测试浏览器。你不需要在系统中安装 Java，安装后也不会再下载任何组件。</p>

      <h2>安装</h2>
      <h3>Linux</h3>
      <p>给 AppImage 加上可执行权限并启动它。在文件管理器中，右键单击文件，打开“属性”，然后在“权限”选项卡中勾选<em>允许作为程序执行文件</em>。也可以使用终端：</p>
      <pre class="copy"><code>f=opensuite-linux-x64.appimage \
  &amp;&amp; wget https://github.com/open-web-security/open-suite/releases/latest/download/$f \
  &amp;&amp; chmod +x $f \
  &amp;&amp; ./$f</code><button type="button" aria-label="复制这些命令">复制</button></pre>
      <p>在限制非特权用户命名空间的发行版上，内置浏览器需要勾选 设置 &gt; 工具 &gt; 浏览器 &gt; <em>允许 Open Suite 内置浏览器在无沙箱模式下运行</em>。</p>

      <h3>macOS</h3>
      <p>打开磁盘映像，把 <strong>Open Suite</strong> 拖到“应用程序”。应用经过临时签名但未经公证，因此首次启动可能需要 <strong>系统设置 &gt; 隐私与安全性 &gt; 仍要打开</strong>。之后即可正常启动。</p>

      <h3>Windows</h3>
      <p>把 zip 解压到任意位置，运行 <code>OpenSuite</code> 文件夹中的 <code>OpenSuite.exe</code>。程序未签名，因此 SmartScreen 可能会询问一次：选择 <strong>更多信息</strong>，然后选择 <strong>仍要运行</strong>。</p>

      <h2>校验下载文件</h2>
      <p>下载文件来自 <a href="https://github.com/open-web-security/open-suite/releases">官方 GitHub 发布页</a>，每个版本的说明中都有 <em>Checksums (SHA-256)</em> 一节，同时 GitHub 也会为每个文件显示 SHA-256 摘要。各平台的校验步骤见<a href="{{ site.baseurl }}/zh/docs/verify/">校验下载文件</a>。</p>

      <h2>发行说明和旧版本</h2>
      <p><a href="https://github.com/open-web-security/open-suite/releases">发布页</a>列出了每个版本及其说明和所有文件，包括旧版本。上面的 <code>latest/download</code> 链接始终指向最新版本；需要特定版本时，请在发布页上查看标签。各格式的更新和卸载方法见<a href="{{ site.baseurl }}/zh/docs/update-uninstall/">更新与卸载</a>。</p>
    </div>
  </div>
</section>
