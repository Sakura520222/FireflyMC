# FireflyMC 第三方组件声明 / Third-party Notices

Fabric 迁移分支保留以下历史声明和许可证。当前 Fabric JAR 未嵌入 JLayer 或 jsoup。

## JLayer 1.0.1 (javazoom:jlayer)

- 用途：点歌系统 MP3 音频解码（以 jarJar 嵌套 jar 原样分发，未修改、未 shade、未 relocate）
- 许可证：GNU Lesser General Public License 2.1 (LGPL-2.1)
- 来源：https://repo1.maven.org/maven2/javazoom/jlayer/1.0.1/
- 版权：Copyright (C) 1999-2008 JavaZOOM

完整 LGPL 2.1 许可证文本随发布 jar 提供（`licenses/jlayer-LGPL-2.1.txt`），
仓库副本见同路径，在线版本：https://www.gnu.org/licenses/old-licenses/lgpl-2.1.html

> 发布核对清单：发布前确认发布物包含 JLayer 嵌套 jar 原件、本声明（NOTICE.md）、
> licenses/jlayer-LGPL-2.1.txt——三者均已由 Gradle jar 任务自动打入 mod jar。

## jsoup (org.jsoup:jsoup)

- 用途：受限网页正文与搜索结果 HTML 解析；不使用其网络访问入口。
- 版本由 `gradle.properties` 的 `jsoup_version` 固定，以 jarJar 原样分发。
- 许可证：MIT；原许可证随发布 JAR 提供于 `licenses/jsoup-MIT.txt`。
- 来源：https://jsoup.org/ ，https://github.com/jhy/jsoup
- 版权：Copyright © 2009–2026 Jonathan Hedley。
