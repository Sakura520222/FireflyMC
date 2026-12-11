# FireflyMC Fabric

FireflyMC 模组的 Fabric 迁移分支。当前分支的 Minecraft 版本、Fabric Loader、Fabric API 与模组版本见 [gradle.properties](gradle.properties)。需要 Java 25。

- [迁移功能范围、运行验证与已知限制](docs/fabric-migration.md)
- [FireflyMC 官网](https://mc.firefly520.top)

```powershell
.\gradlew.bat clean build
.\gradlew.bat runClientGameTest
```

Linux 使用 `./gradlew`。成品位于 `build/libs/`，文件名为 `FireflyMC-{Minecraft 版本}-fabric-{模组版本}.jar`。客户端与服务端使用同一个成品，并安装对应版本的 Fabric Loader 和 Fabric API。

GitHub Releases 的预览版使用 `{Minecraft 版本}-fabric-v{模组版本}` tag，下载附件为 `fireflymc-{Minecraft 版本}-fabric-{模组版本}.jar`。文件名保留模组版本的大小写。

项目代码及资源保留所有权利。第三方组件声明见 [NOTICE.md](NOTICE.md)。
