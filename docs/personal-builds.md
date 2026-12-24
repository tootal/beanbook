# personal 分支：构建与交付约定

本页记录 `personal` 分支上「打一个包发给作者自己用」的固定流程，与应用公开发布（GitHub Release / F-Droid）的流程分开。

## 交付约定（2026-12-21 起）

- **只发 release 包**：日常迭代交给作者的安装包一律来自 `assembleExpertRelease`，不再发 `assembleExpertDebug` 的调试包（除非是为了排查某个只在调试包上才有的问题，并事先说明）。
- **每次只发一个文件**：APK 和 zip 不同时发，只交付其中一个。
- **安装包小于 100 MB 优先发 APK**：直接交付签名后的 `.apk`。当前 arm64 release 约 28 MB（1.0.30 起移除 OpenCV 原生库，1.0.29 约 40 MB），属于这一档。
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

产物（从 1.0.18 起 `gradle.properties` 里 `beanbook.arm64Only=true`，只构建 arm64 手机包；设为 `false` 恢复 arm64 / x86_64 / universal 三包）：

- `app\build\outputs\apk\expert\release\app-expert-arm64-v8a-release-unsigned.apk` —— 手机用这个（1.0.18 约 39.87 MB）

release 构建开启了 R8（`isMinifyEnabled` / `isShrinkResources`），体积约为 debug 包的一半（debug arm64 约 172 MB）。构建会出现大量 R8 关于 Kotlin metadata 的警告，属已知现象，但 R8 后的包每次都应真机冒烟验证。

## 瘦身回归校验

- 打包完成后，`packageExpertRelease` 会自动运行 `:app:verifyExpertReleaseRuntime`（Play 对应 `verifyPlayReleaseRuntime`）：检查 APK 中 `stdlib-common.imy`、`stdlib-arm64-v8a.imy`、`bootstrap.imy`、`requirements-common.imy` 与 JNI 库是否包含启动所需模块，确认 Fava watcher 补丁仍在、`watchfiles`/`anyio`/`lxml` 未被打回，并且 Expert APK 不超过 20.00 MiB。也可以手动运行：

  ```powershell
  .\gradlew.bat :app:verifyExpertReleaseRuntime --console=plain
  ```

- `engine-local/src/test/python/test_slim_runtime.py` 会读取 `app/build.gradle.kts` 的裁剪清单，在子进程中屏蔽被裁模块后实际启动引擎并请求账本页面；`verify.yml` 的 Python 测试任务每次都会跑它。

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
- 体积参考：1.0.18 release arm64 unsigned 约 39.87 MB，签名后约 39.89 MB；1.0.30 起剔除 OpenCV 原生库，由 1.0.29 的 39.93 MB 降至 28.35 MB；均小于 100 MB，按交付约定直接发 APK、不再附带 zip（1.0.16–1.0.17 约 75.80 MB）。
- **1.0.18 起的瘦身手段**（已完成）：
  - `app/build.gradle.kts` 的 `packaging.jniLibs.useLegacyPackaging = !bundling`：`.so` 在 APK 内改为 deflate 压缩存储（16 个 arm64 库 44.44 MB → 约 16.3 MB，省约 28 MB），manifest 为 `extractNativeLibs=true`，安装时解压到 `/data`，运行时占用不变。App Bundle 保持默认不压缩。
  - `gradle.properties` 的 `beanbook.arm64Only=true` 让 `app` 和 `engine-local` 只保留 `arm64-v8a`：不再生成 x86_64 的 Chaquopy 资产、不再出 universal / x86_64 APK，省约 5.5 MB；单 ABI 时 Chaquopy 把带 native 扩展的包直接并进 `requirements-common.imy`，`requirements-arm64-v8a.imy` 只剩一个空壳。
  - `gradle.properties` 的 `beanbook.openCv=false` 让 `app/build.gradle.kts` 从 APK 中排除 `**/libopencv_java*.so`：`libopencv_java5.so` 的 31.19 MB raw / 11.58 MB 压缩后空间被去掉。扫描器代码和 OpenCV 的 Java 包装仍保留，运行时走已有的加载失败降级（普通相机、手动裁剪、原图生 PDF）；`Scanner.available=false` 时扫描页自动隐藏自动裁剪按钮和扫描样式，审阅页隐藏样式选择。**以后要恢复 OpenCV 自动识边/裁剪/滤镜，只需把 `beanbook.openCv` 改回 `true` 重新构建**；运行 `scanner` 的 instrumentation 测试前也要恢复为 `true`。
  - `engine-local/build.gradle.kts` 的 Chaquopy 安装任务在打包前额外删掉 `fava/static/**/*.map`（7 个 source map，压缩后约 0.88 MB）和 `regex/test_regex.py[.pyc]`（约 0.33 MB raw）。
- **安装包只保留中英文语言资源**：`engine-local/build.gradle.kts` 在 Chaquopy 安装任务后删掉 `babel/locale-data` 中除 `en*`、`zh*` 和 `root.dat` 外的 `.dat`，以及 `fava/translations` 中除 `zh`、`zh_Hant_TW` 外的目录；`app/build.gradle.kts` 用 `localeFilters = ["en", "zh-rCN"]` 过滤 Android 资源；`engine.py` 启动时把 Fava 的 `LOCALES` 限制为 `["zh", "zh_Hant_TW"]`，其余语言回退英文。以后若要新增语言，这三处要一起改。

## 体积还能怎么降（备忘）

- `libopencv_java5.so` 已通过 `beanbook.openCv=false` 从个人版 APK 排除（31.19 MB raw / 11.58 MB 压缩后）；原官方全量 AAR 若以后恢复，自编译只含 core/imgproc/geometry 的精简版可再省约 8–10 MB（压缩后口径），工程量大。
- 其余已很小：`classes.dex` 约 6 MB（stored，R8 后正常水平）、`requirements-common.imy` 10.10 MB、`stdlib-common.imy` 4.13 MB、`resources.arsc` 0.34 MB；dex 经 R8 后不易再压。
- 所有 `.so` 均已 strip。