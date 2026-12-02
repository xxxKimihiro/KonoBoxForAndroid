# KonoBox for Android

[![API](https://img.shields.io/badge/API-21%2B-brightgreen.svg?style=flat)](https://android-arsenal.com/api?level=21)
[![Releases](https://img.shields.io/github/v/release/xxxKimihiro/KonoBoxForAndroid)](https://github.com/xxxKimihiro/KonoBoxForAndroid/releases)
[![License: GPL-3.0](https://img.shields.io/badge/license-GPL--3.0-orange.svg)](https://www.gnu.org/licenses/gpl-3.0)

基于 sing-box 的 Android 代理客户端（由 [NekoBox for Android](https://github.com/MatsuriDayo/NekoBoxForAndroid) 衍生）。

A sing-box based Android proxy client, forked from [NekoBox for Android](https://github.com/MatsuriDayo/NekoBoxForAndroid).

## 下载 / Downloads

仅通过 GitHub Releases 发布，**不提供 Google Play 版本**。

Released only via GitHub Releases. **No Google Play build is provided.**

[![GitHub All Releases](https://img.shields.io/github/downloads/xxxKimihiro/KonoBoxForAndroid/total?label=downloads-total&logo=github&style=flat-square)](https://github.com/xxxKimihiro/KonoBoxForAndroid/releases)

→ [GitHub Releases](https://github.com/xxxKimihiro/KonoBoxForAndroid/releases)

手机请优先安装 `arm64-v8a` 包。

Prefer the `arm64-v8a` APK on modern phones.

## 相对上游的主要改动 / Changes from upstream

* 应用更名为 **KonoBox**（`moe.konobox`）
* **Tailscale**：以 endpoint 接入；可在「代理」与「仅 Tailscale」间切换。代理模式下控制面/数据面先经当前订阅节点；仅 Tailscale 模式不走代理，普通上网直连
* **自动出站**：全局「顺序 fallback / 延迟 urltest」（探测复用连接测试 URL）；可自建「自动出站组」子集，支持选中连接或作为路由出站
* **可信 Wi‑Fi**：白名单 SSID 下可选「保持 VPN 并全部直连」，或「直接停掉 VPN」，离开后再恢复
* **节点锁定**：配置卡片右上角钉子可锁定当前节点，测速和自动切换不会改走其他节点；订阅更新按名称跟随锁定
* **自定义路由**：路由页可导入 Clash 规则（YAML / 一行一条）或 sing-box 的 route JSON，按出站名映射到节点或自动出站组
* **订阅体验**：
  * 更新后尽量按节点名跟随已选节点，必要时自动重连
  * 更新结果用 Toast 提示（不再弹 Diff 对话框）
  * 可选「启动时更新订阅」（默认开启）
  * 可选「启动时先走底层网络更新」（默认开启），避免第一次先连上坏节点后卡住
  * 订阅拉取可设置超时秒数（默认 8 秒）；代理路径失败或超时后，默认可走底层网络直连重试

* Rebranded as **KonoBox** (`moe.konobox`)
* **Tailscale** endpoint: switch between Proxy (control/data plane goes through the selected subscription node first) and Tailscale-only (no proxy; regular traffic is Direct)
* **Auto outbound**: global ordered fallback / latency urltest (probes reuse Connection Test URL); custom Auto Outbound Groups usable as the selected profile or a route outbound
* **Trusted Wi‑Fi**: on a whitelisted SSID, either keep the VPN up and send all traffic Direct, or stop the VPN entirely and restore it when leaving
* **Pinned node**: pin icon on the profile card locks that node so speed tests and auto switch will not move off it; subscription updates follow the pin by name
* **Custom routing**: the Route page can import Clash rules (YAML or one rule per line) or sing-box route JSON, mapping named outbounds to a node or Auto Outbound Group
* **Subscriptions**:
  * Prefer following the selected node by name across updates, with reconnect when needed
  * Update results use Toast (no Diff dialog)
  * Optional “Update subscriptions on start” (default on)
  * Optional “Update on the underlying network at start” (default on), so a first connect on a bad node cannot stall the fetch
  * Configurable fetch timeout (default 8 seconds); when the proxy path fails or times out, retry on the underlying network by default

## 支持的代理协议 / Supported Proxy Protocols

* SOCKS (4/4a/5)
* HTTP(S)
* SSH
* Shadowsocks
* VMess
* Trojan
* VLESS
* AnyTLS
* ShadowTLS
* TUIC
* Hysteria 1/2
* WireGuard
* Tailscale（内置 endpoint）
* Trojan-Go / NaïveProxy / Mieru（需对应插件）

部分协议仍依赖插件；本仓库默认不捆绑全部第三方插件。

Some protocols still need plugins; this repo does not ship every third-party plugin by default.

## 支持的订阅格式 / Supported Subscription Format

* 常见格式（如 Shadowsocks、ClashMeta、v2rayN）
* sing-box 出站

仅解析出站节点；分流规则等信息会被忽略。

* Common formats (Shadowsocks, ClashMeta, v2rayN, etc.)
* sing-box outbound

Only outbounds / nodes are parsed; routing rules and similar metadata are ignored.

## Tailscale 简要说明 / Tailscale notes

1. 在全局设置中启用 Tailscale，并填入 auth key（`tskey-...`）
2. 主界面右上角三个点菜单里，URL Test 下面可切换「连接模式」：代理（经当前订阅节点加入 tailnet）或仅 Tailscale（不走代理，普通上网直连）
3. 用右下角按钮连接 VPN。仅 Tailscale 模式不必先选节点；若填写了 Exit node，全部流量会经该出口
4. Control server / Hostname / Accept subnet routes 等一般可留空或保持默认。仅 Tailscale 时，可信 Wi‑Fi「直接停掉 VPN」不会自动断开

1. Enable Tailscale in global settings and paste an auth key (`tskey-...`)
2. On the main screen, open the overflow menu (⋯). Under URL Test, switch Connection mode: Proxy (join the tailnet through the selected subscription node) or Tailscale only (no proxy; regular traffic is Direct)
3. Connect with the FAB. Tailscale-only mode does not require a selected node. If an Exit node is set, all traffic goes through it
4. Control server / Hostname / Accept subnet routes can usually stay empty / default. In Tailscale-only mode, Trusted Wi‑Fi “stop the VPN” will not disconnect automatically

## 可信 Wi‑Fi / Trusted Wi‑Fi

1. 设置 → **可信 Wi‑Fi** → 打开开关
2. 在「可信 SSID」中填入家里/公司等 Wi‑Fi 名称（每行一个，精确匹配）
3. 按提示授予定位 / 附近的 Wi‑Fi 权限（否则可能读不到 SSID）
4. 在「在可信 Wi‑Fi 下」中选择行为：
   * **保持 VPN，全部流量直连**：连上后通知栏标题带 `· Direct`，离开后恢复所选代理
   * **直接停掉 VPN**：连上后停止 VPN，离开后再自动恢复（需要一条低优先级前台通知来监听网络变化）

1. Settings → **Trusted Wi‑Fi** → enable the switch
2. Add home/office SSIDs under “Trusted SSIDs” (one per line, exact match)
3. Grant location / nearby Wi‑Fi permission when prompted (otherwise SSID may be unreadable)
4. Under “On trusted Wi‑Fi” choose the action:
   * **Keep VPN, send all traffic Direct**: the notification title shows `· Direct`; leaving restores the selected proxy
   * **Stop the VPN**: the VPN is torn down on that SSID and restarted when you leave (a low-priority foreground notification keeps the watcher alive)

## 锁定节点 / Pin a node

1. 在配置卡片右上角点钉子图标即可锁定该节点；再点一次取消
2. 锁定期间，延迟测速、自动出站和失败切换都不会改走其他节点
3. 手动点选另一张卡片会解除锁定；订阅更新会按节点名跟随锁定

1. Tap the pin icon at the top-right of a profile card to lock that node; tap again to unpin
2. While pinned, latency tests, auto outbound, and connect failover will not move off that node
3. Selecting another card clears the pin; subscription updates follow the pinned node by name

## 导入路由规则 / Import route rules

1. 路由页菜单 → **导入规则**
2. 粘贴或选择文件：Clash `rules`（YAML 或一行一条，如 `DOMAIN-SUFFIX,google.com,DIRECT`），或 sing-box 的 `route` / `route.rules` JSON
3. 具名出站会匹配同名节点或自动出站组；`DIRECT` / `REJECT` / `PROXY` 分别映射为直连、屏蔽、当前代理；未能匹配的出站会走当前代理
4. 应用不会预置一套默认规则，导入内容完全由你决定

1. Route page menu → **Import rules**
2. Paste or pick a file: Clash `rules` (YAML or one rule per line, e.g. `DOMAIN-SUFFIX,google.com,DIRECT`), or sing-box `route` / `route.rules` JSON
3. Named outbounds map to a node or Auto Outbound Group with the same display name; `DIRECT` / `REJECT` / `PROXY` map to direct, block, and the current proxy; unmatched names use the current proxy
4. The app does not seed default rules; what you import is what you get

## 自动出站 / Auto Outbound

1. 设置 → **自动出站** → 选择「顺序（fallback）」或「延迟（urltest）」：对当前选中分组的节点生效
2. 健康检查 / 延迟探测使用「连接测试链接」（`connectionTestURL`）
3. 自建子集：配置列表 → 添加 → **自动出站组**，挑选成员并选择策略；该配置可选中连接，也可在路由规则里作为出站

1. Settings → **Auto Outbound** → choose “Order (fallback)” or “Latency (urltest)” for the selected group
2. Health / latency probes use the Connection Test URL (`connectionTestURL`)
3. Custom subsets: Profiles → Add → **Auto Outbound Group**, pick members and a strategy; usable as the selected profile or as a route outbound

## Credits

基于 / Based on:

- [MatsuriDayo/NekoBoxForAndroid](https://github.com/MatsuriDayo/NekoBoxForAndroid)

Core:

- [SagerNet/sing-box](https://github.com/SagerNet/sing-box)
- [MatsuriDayo/sing-box](https://github.com/MatsuriDayo/sing-box) / [MatsuriDayo/libneko](https://github.com/MatsuriDayo/libneko) / [MatsuriDayo/gomobile](https://github.com/MatsuriDayo/gomobile)（源码在本仓库 `packages/` 下，保留上游 git 历史）

Android GUI:

- [shadowsocks/shadowsocks-android](https://github.com/shadowsocks/shadowsocks-android)
- [SagerNet/SagerNet](https://github.com/SagerNet/SagerNet)

Web Dashboard:

- [Yacd-meta](https://github.com/MetaCubeX/Yacd-meta)
