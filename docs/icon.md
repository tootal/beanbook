# The app icon

**Danbo in Balanced Columns**：保留原图标的白色与浅青双括号和一对等长横线，把中央换成一只正面朝向的纸箱机器人 Danbo 头像。

![the icon](store/play-icon-512.png)

左右两个圆角方括号来自原来的 Balanced Columns 标志，继续表达"复式记账的两栏"；中间是参考纸箱机器人照片重新绘制的扁平纸箱头部（暖卡其色纸箱、黑色圆眼、黑色三角嘴、纸箱顶盖折缝），下方仍是一白一浅青两条等长横线，呼应原标志并充当机器人的小底座。背景沿用品牌主色 `#006A6A`，与浅色括号和暖棕纸箱形成对比，48 px 下仍能一眼认出机器人脸和括号。

## What is in the project

| File | Purpose |
|---|---|
| `app/src/main/res/drawable-{mdpi,hdpi,xhdpi,xxhdpi,xxxhdpi}/ic_launcher_foreground.png` | 透明底彩色前景：括号、纸箱机器人头部和两条横线 |
| `app/src/main/res/drawable-{mdpi,hdpi,xhdpi,xxhdpi,xxxhdpi}/ic_launcher_monochrome.png` | 同形状的单色剪影，供主题图标着色 |
| `app/src/main/res/values/ic_launcher_background.xml` | `#006A6A`，固定背景色 |
| `app/src/main/res/mipmap-anydpi-v26/ic_launcher{,_round}.xml` | 绑定背景、前景与单色图层的自适应图标 |
| `docs/store/play-icon-512.png` | 应用商店 512×512 图标，完全不透明 |
| `fastlane/metadata/android/en-US/images/icon.png` | Fastlane 使用的商店图标（与上者相同） |
| `site/assets/icon.svg` | 站点 favicon / 页头标志，圆角矩形底 + 内嵌透明前景 |

**No raster launcher icons for pre-API 26 ship.** 系统最低版本 minSdk 29，只需要 API 26+ 的自适应图标；前景与单色层按各密度提供 PNG。

## 自适应图标缩放

图形按 512×512 成品图设计，标志约占成品宽度的 56%。自适应图标只能看到 108dp 画布中央的 72dp，因此各密度前景图把整张设计缩放到中央 72/108 区域（例如 xxxhdpi 画布 432 px，其中标志区域按 288 px 渲染后居中），这样启动器裁切后的最终观感与 512×512 商店图标一致。

`docs/store/play-icon-512.png` 由 1536 px 原稿抠出透明前景后合成到纯色 `#006A6A` 上并缩放到 512 px，保证商店图、站点图标和启动器图标是同一套图形。

## What is checked

`LauncherIconTest` asks `PackageManager` for the icon a launcher would get, draws it through
`AdaptiveIconDrawable`, which applies the **device's own mask**, and looks at the pixels:

- all three layers are present, including monochrome, so a themed launcher does not fall back
  to the full-colour icon;
- the mark is visible against its background, by counting safe-zone pixels that differ from
  `#006A6A`;
- **nothing of the mark reaches the icon's edge**, where a circular mask would slice the
  brackets.

Verified on a Galaxy A16 (arm64, API 36) under Samsung's squircle mask, and on an API 36
emulator. The render is written to the app's cache so a person can look at it, which is still
the only way to judge whether an icon is any good.

应用内 About / 欢迎页使用的 `BeanbookMark` 仍是原来的纯代码矢量双括号标志，未随启动图标改动。