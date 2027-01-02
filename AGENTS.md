# Starfold 双端开发

[SwiftUI](Starfold-iOS/AGENTS.md) 与 [Jetpack Compose](Starfold-Android/AGENTS.md) 各自实现同一套功能。业务规则见 [共享规范](SHARED_SPEC.md)。

1. 改页面或服务前，直接对照两端对应源码，核对组件层级、文案、字段顺序和行为。分工时也要明确要求每位执行者逐块读两端源码。
2. 除非用户明确指定单端特性，功能、文案和规则在同一轮同步交付。数据源、节流、算分、筛选或牌子规则变化时，同步更新共享规范和双端测试。
3. 页面只组装状态和界面。通用控件先复用，新增或修改时下沉到两端组件层。计算、排序、解析放在模型或服务层，补单元测试。
4. 配色、字号、间距和圆角用主题定义。检查浅色、深色及无障碍标签。内嵌行分隔线通栏，选中态不单独加圆角。
5. 中文输入时，关键词不参与筛选摘要的激活判断。页面重绘不取消同步，旧缓存不得覆盖新结果。渲染只读缓存的 B35/B15，成绩、曲库或区服变化时才重算。

## 验证

应用变更须在两个工程目录分别执行以下命令，零警告通过。使用合成数据，不提交凭据、个人档案或本地配置。不要自动下载或安装模拟器镜像。

- iOS（Xcode 26+）单测和界面交互优先使用已安装的模拟器。先用 `xcrun simctl list devices available` 确认目标，再在 `Starfold-iOS/` 运行 `xcodebuild test -project Starfold.xcodeproj -scheme Starfold -destination 'platform=iOS Simulator,id=<模拟器 ID>'`。仅在用户明确要求时操作 iPhone，安装授权不包含反复启动真机测试。模拟器不可用或测试断连时，不自动切换到手机。
- Android（JDK 17 或 21，SDK 35）在 `Starfold-Android/` 运行 `./gradlew testDebugUnitTest assembleDebug`。设备测试只用已连接的真机，缺少设备时停止对应测试并说明。
