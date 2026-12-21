# personal 分支：构建与交付约定

本页记录 `personal` 分支上「打一个包发给作者自己用」的固定流程，与应用公开发布（GitHub Release / F-Droid）的流程分开。

## 交付约定（2026-12-21 起）

- **只发 release 包**：日常迭代交给作者的安装包一律来自 `assembleExpertRelease`，不再发 `assembleExpertDebug` 的调试包（除非是为了排查某个只在调试包上才有的问题，并事先说明）。
- **每次只发一个文件**：APK 和 zip 不同时发，只交付其中一个。
- **安装包小于 100 MB 优先发 APK**：直接交付签名后的 `.apk`。当前 arm64 release 约 80 MB，属于这一档。
- **达到或超过 100 MB（或 APK 发不出来）再压 zip**：用 7-Zip 的 Deflate 最高压缩级别（`7z a -tzip -mx=9 -mm=Deflate`）压成一个 `.zip` 后只交付 zip，不用系统自带 `Compress-Archive`（实测同一 release APK：前者 50.18 MB，后者 54.47 MB）。
- **交付渠道是豆包会话的文件卡片**：构建好的单个文件通过豆包发给作者，不走 GitHub Release 分发开发包。
- 文件名带版本与构建类型，例如 `beanbook-<version>-release-arm64-debugsigned.apk`（需要压缩时为同名 `.zip`）；发出去时一并说明该文件大小与 SHA-256。
- **大小用人类可读单位**：交付回复里统一换算成 `KB` / `MB` / `GB`（按 1024 进制，保留两位小数，如 `75.80 MB`），不要只报原始字节数（如 `79480895 B`）。

## 构建

```powershell
cd C:\Users\TOOTAL\Documents\beanbook
.\gradlew.bat :app:assembleExpertRelease `
  "-Pbeancount.buildPython=C:\Users\TOOTAL\AppData\Local\Programs\Python\Python313\python.exe" `
  --dependency-verification=off --console=plain
```

产物（按 ABI 拆分）：

- `app\build\outputs\apk\expert\release\app-expert-arm64-v8a-release-unsigned.apk` —— 手机用这个（约 90 MB）
- `app-expert-universal-release-unsigned.apk`（约 179 MB）
- `app-expert-x86_64-release-unsigned.apk`（约 132 MB）

release 构建开启了 R8（`isMinifyEnabled` / `isShrinkResources`），体积约为 debug 包的一半（debug arm64 约 172 MB）。构建会出现大量 R8 关于 Kotlin metadata 的警告，属已知现象，但 R8 后的包每次都应真机冒烟验证。

## 签名（临时方案）

仓库目前没有配置 release keystore（`BCA_KEYSTORE*` 之类环境变量未设置），`assembleExpertRelease` 产出的是 **unsigned** APK，不能直接安装。当前做法是用本机调试证书签名，使其可侧载：

```powershell
$bt  = "C:\Users\TOOTAL\AppData\Local\Android\Sdk\build-tools\36.0.0"
$apk = "app\build\outputs\apk\expert\release\app-expert-arm64-v8a-release-unsigned.apk"

& "$bt\zipalign.exe" -p -f 4 $apk aligned.apk
& "$bt\apksigner.bat" sign `
  --ks "$env:USERPROFILE\.android\debug.keystore" --ks-pass pass:android `
  --ks-key-alias androiddebugkey --key-pass pass:android `
  --out beanbook-<version>-release-arm64-debugsigned.apk aligned.apk
& "$bt\apksigner.bat" verify --print-certs beanbook-<version>-release-arm64-debugsigned.apk
```

- 签名证书 SHA-256：`149a55a3d61bb186bd35866edbd1aa0d1831f5db914773c44916a7c713bbe433`（与调试包同一张调试证书）。
- 以后若配置了正式 release keystore，应改用正式签名并更新本页。

## 打包并交付

只有 APK 达到或超过 100 MB，或 APK 单文件发不出来时，才需要额外压成 zip：

```powershell
7z a -tzip -mx=9 -mm=Deflate -y beanbook-<version>-release-arm64-debugsigned.zip `
  beanbook-<version>-release-arm64-debugsigned.apk
```

然后用豆包的文件工具只发一个文件（小于 100 MB 发 APK，否则发 zip）给作者，并用 KB/MB/GB 说明大小、附上 SHA-256。

## 注意

- **release 与 debug 是两个独立应用**：release 的包名是 `io.github.pintofi.beanbook.expert`（无 `.debug` 后缀），与调试版 `…expert.debug` 可以并存，互不覆盖，数据也不互通。切换安装等于全新空数据。
- **更新日志中英双语**：`CHANGELOG.md` 保持英文为源，`CHANGELOG.zh-CN.md` 是对应中文翻译；两者版本号、日期、分组（`Added/Changed/Fixed/...` 标题保留英文）和条目数必须一致，`WhatsNewTest` 会校验。应用按当前语言选择资产：中文取 `CHANGELOG.zh-CN.md`，其他语言取 `CHANGELOG.md`，中文资产缺失时回退英文。新增日志条目时两份都要加；仅专家版条目在英文以 `Expert edition:`、中文以 `专家版：` 开头。
- 关于页版本行会标明构建类型（`BuildConfig.DEBUG` → 中文「调试版 / 正式版」，英文「Debug / Release」），收到包后可在「更多 → 关于」核对。
- 体积参考（1.0.16 / 构建 171）：release arm64 unsigned 约 75.78 MB，签名后约 75.80 MB，小于 100 MB，按交付约定直接发 APK、不再附带 zip。1.0.14 时 7z zip 最高压缩后约 41.03 MB。
- **安装包只保留中英文语言资源**：`engine-local/build.gradle.kts` 在 Chaquopy 安装任务后删掉 `babel/locale-data` 中除 `en*`、`zh*` 和 `root.dat` 外的 `.dat`，以及 `fava/translations` 中除 `zh`、`zh_Hant_TW` 外的目录；`app/build.gradle.kts` 用 `localeFilters = ["en", "zh-rCN"]` 过滤 Android 资源；`engine.py` 启动时把 Fava 的 `LOCALES` 限制为 `["zh", "zh_Hant_TW"]`，其余语言回退英文。以后若要新增语言，这三处要一起改。

## 体积还能怎么降（备忘）

- arm64 分包里仍混入了 x86_64 的 Chaquopy 资产（`requirements-x86_64.imy`、`stdlib-x86_64.imy`、`bootstrap-native/x86_64/**`），约 5.9 MB，可考虑裁掉。
- `fava` 静态资源的 `.js.map` source map 约 0.92 MB（压缩后），可删。
- `libopencv_java5.so` 32.7 MB（压缩后 12.1 MB）是官方全量 AAR；自编译只含 core/imgproc/geometry 的精简版可再省约 8–10 MB，工程量大。
- 所有 `.so` 均已 strip；dex 经 R8 后仅约 3.2 MB（压缩后）。