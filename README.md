<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/images/banner-dark.webp">
  <img width="100%" src="docs/images/banner.webp" alt="Starfold · 舞萌 DX 随身曲库与查分工具">
</picture>

<p align="center">
  <a href="https://github.com/SorrowRain/MaimaiData-ReMaster/releases/latest"><img alt="最新版本" src="https://img.shields.io/github/v/release/SorrowRain/MaimaiData-ReMaster?style=flat&amp;logo=github&amp;label=Release&amp;labelColor=162F4C&amp;color=1573CF"></a>
  <a href="#安装"><img alt="iOS 17+" src="https://img.shields.io/badge/iOS-17%2B-2878C8?style=flat&amp;logo=apple&amp;labelColor=162F4C"></a>
  <a href="#安装"><img alt="Android 8.0+" src="https://img.shields.io/badge/Android-8.0%2B-098467?style=flat&amp;logo=android&amp;logoColor=white&amp;labelColor=162F4C"></a>
  <a href="LICENSE"><img alt="Apache-2.0" src="https://img.shields.io/badge/License-Apache--2.0-7955B7?style=flat&amp;labelColor=162F4C"></a>
</p>

<p align="center">
  <a href="https://github.com/SorrowRain/MaimaiData-ReMaster/releases/latest"><strong>下载 APK / IPA</strong></a> ·
  <a href="#安装">TestFlight 邀请</a> ·
  <a href="https://github.com/SorrowRain/MaimaiData-ReMaster/issues">反馈问题</a>
</p>

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/images/showcase-dark.webp">
  <img width="100%" src="docs/images/showcase.webp" alt="从左到右依次是 Eureka 谱面详情、同步后的 Rating 和用演示档案导出的 B50 成绩图">
</picture>

## 功能

- **查歌**　在国服、国际服和日服之间切换，用曲名、别名、曲师、谱师或 ID 搜索。
- **看谱面**　对照定数和拟合定数，查绝赞数量、判定扣分和分段 Rating，生成谱面分享图。
- **同步成绩**　支持国服直连、落雪和水鱼，可切换多个档案。国服绑定后可免扫码快速同步，也可将成绩回传至已绑定的查分器。
- **看进度**　查看 B35 和 B15 明细，导出 B50，跟踪牌子、等级和段位进度，规划下一首推分曲。

## 安装

- **Android 8.0+**　从 [GitHub Releases](https://github.com/SorrowRain/MaimaiData-ReMaster/releases/latest) 下载已签名的 `.apk` 安装。
- **iOS 17+**　加入 QQ 交流群 **1016143695** 获取 TestFlight 邀请，或下载 `-unsigned.ipa` 自签安装。

请直接覆盖升级以保留已有档案。自签用户请沿用原签名身份和应用标识。

<details>
<summary>致谢与开发</summary>

曲库、曲绘与成绩数据来自[落雪咖啡屋](https://maimai.lxns.net)、[水鱼查分器](https://github.com/Diving-Fish/maimaidx-prober)、[Zetaraku](https://github.com/zetaraku/arcade-songs-fetch) 与 [DXRating](https://github.com/gekichumai/dxrating)。

感谢 [PaperPig / MaimaiData](https://github.com/PaperPig/MaimaiData) 提供早期设计与素材参考。CiRCLE 成绩图参考 [Yuri-YuzuChaN 与 BlueDeer233](https://github.com/Yuri-YuzuChaN/maimaiDX) 的设计与实现。

[iOS 工程](Starfold-iOS/) · [Android 工程](Starfold-Android/) · [构建与测试](AGENTS.md) · [双端规则](SHARED_SPEC.md) · [可选边缘服务](cloudflare-edge/README.md)

</details>

© 2026 SorrowRain · 代码采用 [Apache-2.0](LICENSE) 许可。第三方素材归各自权利人所有。
