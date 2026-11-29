# MyGo Music v5.64.0 更新说明

## 暮色留声

在播放页打开主题中心，选择暮色留声。横屏左侧展示封面，右侧集中放置歌曲信息、进度和播放控件，竖屏采用上下排列。深色背景可随封面色彩变化。主题新增前进和后退 10 秒，适用于有明确时长的歌曲。暂停时跳转会保持暂停。切换主题时沿用当前播放进度。

配色参考了 Gramophone 的封面取色思路，控件布局参考了 Auxio 的简洁设计。[Gramophone](https://github.com/AkaneTan/Gramophone) · [Auxio](https://github.com/OxygenCobalt/Auxio)

## 播放体验

经典播放页和主题播放页在准备音频和缓冲期间会显示播放状态。这时也能暂停或继续，按钮随操作更新。窄横屏的本地音乐列表会按可用空间调整卡片高度，避免缓存歌曲的标题被截掉。

## 覆盖安装

适用于 Android 13 及以上。包名为 com.mygo.music，版本代码为 114。发布证书与 v5.63.0 一致。备用 ZIP 与单独下载的 APK 字节一致。

GitHub Actions 完成发布构建。Android 13 模拟器通过完整回归，覆盖 11 套主题、5 种屏幕尺寸、暮色留声的定步跳转、快速切歌、队列定位和离线播放。尚未在用户手机上实装。[构建与测试记录](https://github.com/nmm26301-maker/mygo-music/actions/runs/46209094786)

APK SHA-256 为 0f32e78dc0cbeebe43b70f5d181ce038871db1b87b9d1ff4d81b366f09924f9c。
