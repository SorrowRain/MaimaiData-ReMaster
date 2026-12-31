# Android 开发

遵循[双端规范](../AGENTS.md)。最低 Android 8.0。正式构建使用本机签名配置，密钥库和签名参数不得入库。

- `views` 组装页面，`components` 不依赖页面状态，系统能力用 `bridges`。颜色和字阶取自 `AppTheme`、`MaterialTheme` 与 `AppTypography`。内嵌行使用 `AppInsetGroup` 和 `appInsetRowHighlight`。
- 分段控件复用 `AppSegmentedTrack`。`AppSegmentedPager` 支持受控与非受控模式，首帧定位初始页，滑动停稳后再回写选择。横向边距只设一次，提供选中语义。
- 图片资源经 `drawableMap` 显式引用，避免 R8 移除按名称查找的资源。曲绘磁盘缓存区分来源，解码失败继续尝试下一源。
- 同步由 Store 独立调度。凭据用 Android Keystore 保护，原子写入并兼容旧格式。按档案互斥刷新令牌。浏览器授权须处理启动失败、进程回收和迟到回调。
