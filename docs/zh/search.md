---
layout: default
title: 搜索文档
description: 在浏览器本地搜索 OSERT Suite 文档的每一个页面，包括中文和英文页面。
search-exclude: true
---

<section class="page-header">
  <div class="wrap">
    <h1>搜索文档</h1>
    <p class="lead">搜索在浏览器本地进行，使用随站点一起构建的静态索引，可同时检索中文和英文页面。你输入的内容不会发送到任何服务器。</p>
  </div>
</section>

<section class="pad">
  <div class="wrap">
    <div class="prose">
      <form id="search-form" class="search-form" role="search">
        <label class="sr-only" for="search-input">搜索文档</label>
        <input id="search-input" type="search" placeholder="搜索工具、平台或设置" autocomplete="off" spellcheck="false">
        <button class="btn btn-primary" type="submit">搜索</button>
      </form>
      <p id="search-status" role="status">输入词语或短语以搜索文档。</p>
      <ul id="search-results" class="results" aria-label="搜索结果"></ul>
      <p class="hero-note">提示：在本页任意位置按 <kbd>/</kbd> 可聚焦搜索框，用方向键可在结果之间移动。</p>
    </div>
  </div>
</section>
