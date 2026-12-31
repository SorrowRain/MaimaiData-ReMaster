# iOS 开发

遵循[双端规范](../AGENTS.md)。iPhone 竖屏，最低 iOS 17。源码、资源和构建配置变更须同步 `project.yml` 与 Xcode 工程。测试宿主跳过自动初始化和真实网络。

- `Views` 组装页面，`Components` 提供控件，系统能力用 `Bridges`。除现有同步横幅外，组件不依赖页面状态。
- 使用 `AppTheme` 的语义字阶、连续圆角和配色。业务视图不写固定字号或重复叠加字重、等宽样式。图标和状态图提供中文无障碍标签。
- 页面统一用 `appPageBackground`，玻璃效果只走 `appGlass`，长列表避免实时模糊。曲绘只用 `CoverImageView`，禁用 `AsyncImage`。搜索历史随焦点展开，离开页面时重置焦点。
- 仅默认图标使用 Icon Composer，备用款用 1024 像素浅深色 `.appiconset`，同步更新设置预览。自签包从未签名的通用 Release 构建执行 `python3 scripts/package_unsigned_ipa.py <Starfold.app> <output.ipa>`。TestFlight 使用 Xcode 原始归档。
- `SongDetailRoute` 只在 `RatingToolsView` 根部注册。分页动画逐帧状态限制在控件内。图片缩放保持四边和宽高约束，支持双指与双击缩放至 4.5 倍。
- 档案身份与凭据使用 Keychain。每个档案共用一个令牌刷新任务。鉴权使用临时会话，禁用共享 Cookie 与响应缓存。区分认证失败和绑定后首次同步失败。
