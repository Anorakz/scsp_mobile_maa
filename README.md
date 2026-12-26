<img src="android-integration/res/drawable-nodpi/madoka_chibi.png" width="108" align="right" alt="樋口圆香 Q 版图标">

# SCSP MAA 安卓移植

[下载 Android 安装包](https://github.com/Anorakz/scsp_mobile_maa/releases/latest/download/SCSP-MAA.apk) · [下载任务资源](https://github.com/Anorakz/scsp_mobile_maa/releases/latest/download/SCSP-MAA-resources.zip) · [版本记录](https://github.com/Anorakz/scsp_mobile_maa/releases)

首次使用或从 v170 及更早版本升级，请手动安装 APK。安装后可在首页「更新」选择 GitHub 和稳定渠道检查新版本。APK 已包含全部任务资源，日常使用无需额外下载 ZIP。资源包供开发和兼容 PI V2 的运行环境使用，不含 Android 客户端或 Python 运行时。


将 `scsp_MAA/agent` 的《SHINY COLORS Song for Prism》日服任务接入 MaaFwApp。MaaFwApp 通过 Shizuku 或 Root 启动本机 MaaFramework，负责安卓截图、点击、任务配置、队列和日志。SCSP Agent 复用桌面版的识别和采集逻辑，MV、打歌及育成使用日服移动端界面模板。

- [MAA-Meow](https://github.com/Aliothmoon/MAA-Meow) 是《明日方舟》的安卓 MAA。
- [MaaFwApp](https://github.com/Aliothmoon/MaaFwApp/blob/1736e50deef562dc7bc0addf7c232a64897b55ac/INTEGRATION.md) 提供本项目使用的 AndroidNative 控制器、PI V2 界面和 Python Agent 打包方式。

## 安装与开源说明

需要 Android 9 或以上、64 位 ARM 或 x86 系统。请直接下载安装包，资源 ZIP、源码 ZIP、签名证书不能用于安装。v1.0.173 起使用独立发布密钥，支持系统的签名证书 SHA-256 为 `96c80a68b18a3f7d732465bd1d99a839aaba22a2346f09ea30b562d0f05acf4c`。标准安装包通过 Android v3 密钥轮换保留旧版升级路径。请勿卸载旧包以免丢失配置。

本客户端是 [MaaFwApp](https://github.com/Aliothmoon/MaaFwApp/tree/1736e50deef562dc7bc0addf7c232a64897b55ac) 的修改版，按 [AGPL v3](LICENSE) 提供。使用 [MaaFramework v5.15.0](https://github.com/MaaXYZ/MaaFramework/tree/v5.15.0)（LGPL v3），详见[修改及第三方声明](NOTICE.md)、[许可全文](licenses)和[源码与重新链接说明](SOURCE.md)。

## 独立资源更新

从 v1.0.172 开始，在首页展开「更新」，点击「检查并更新任务资源」。无需手动解压或重装。更新器只接受与当前 APK 版本号匹配、由同一 RSA 证书签名的资源，校验后等待当前队列结束再安装。下一轮任务会重新加载 Python、模板和任务定义。APK 升级后以新安装包内的资源为基础。手动打歌的原生识别、汉化和客户端界面仍通过 APK 更新。

独立资源版本使用 GitHub 预发布标签 `pi-<VERSION_CODE>-<递增序号>`，与正式安装包渠道分开。下面的 PowerShell 示例从已提交的 mobile 目录生成资源包。签名环境与 APK 发布一致。请先推送提交，确保工作目录干净。资源包只允许包含 agent、resource、interface.json 和 LICENSE。

```powershell
$tag = 'pi-172-1'
git archive --format=zip --output=dist/SCSP-MAA-resources.zip HEAD:mobile
$signature = java tools/SignResource.java $tag dist/SCSP-MAA-resources.zip
if ($LASTEXITCODE -eq 0) { gh release create $tag dist/SCSP-MAA-resources.zip --target (git rev-parse HEAD) --prerelease --notes $signature }
```

## 首页与主题

首页顶部显示服务状态、屏幕尺寸和安装版本。常用工具下可直接打开游戏汉化或手动打歌。更新源、渠道与 CDK 收在首页下方的「更新」卡片中。前台模式可在「运行配置」内展开「屏幕分辨率」。

应用回到前台且特权服务已连接时、任务和手动打歌启动前，都会检查主屏实际分辨率。点「修改分辨率」时会先核对并保存修改前的尺寸。再次修改或重开应用不会把 MAA 临时尺寸当成原值。「重置分辨率」和特权服务正常退出时都会尝试恢复之前的自定义尺寸。若期间已在系统中改成其他尺寸，则保留外部修改。仅调整主屏尺寸，不修改 DPI 或后台虚拟屏。

恢复记录由 Shizuku 或 Root 服务保存在本机 `/data/local/tmp/maa_screen_size_com.aliothmoon.maafw.scsp.json`，按设备自然方向记录宽高。若备份无法写入或确认，程序会取消分辨率修改。

桌面图标、启动页和首页使用樋口圆香的 Q 版头像，详见[素材来源与使用说明](android-integration/ARTWORK.md)。

## 任务

登录时如有生日剧情，助手会等待剧情结束，识别到生日横幅和奖励后再继续。遇到日服「最新データダウンロード」时选择「都度ダウンロード」，核对选中状态后再确认。按需下载可能产生网络流量。

| 任务 | 行为 |
| --- | --- |
| 启动并登录 | 启动游戏，找到 `TOUCH TO START` 后点击。识别到主界面时完成，已在主界面时直接完成。 |
| 等待标题画面 | 启动游戏并停在标题画面。已在主界面时会报告 `ALREADY_IN_GAME`。 |
| 观看 MV | 从主界面进入 Live，或在游戏里选好曲后启动任务。支持 2D 和 3D MV，结束后回到主界面。 |
| 自动打歌（跳过） | 可填写日服曲名和 Live 编队号，自动选择最高可打难度。连续打歌可设 1–20 次，默认 1 次。每轮消耗 1 LB 或游戏内最大值，仅首轮允许按配置补药。LB 不足时提前结束，结算未确认时停止。 |
| 自动育成 | 可选偶像组合、已解锁的第 1–3 章和第 1–3 号编队。默认每轮消耗 10 ST，可启用游戏内的最大消耗。每轮结算后核对 ST，确认低于 10 才完成。优先 HARD，可从已识别的进行中画面或结算页续跑。 |
| 采集 MV 截图 | 在主界面确认后开始采集，由你手动操作，按画面变化保存截图。 |
| 交换所兑换 | 在「マネー」分类用金币兑换一件标有「本日あと1回」的物品。用于完成每日交换任务。 |
| 领取奖励 | 领取礼物箱及每日、赛季、主线和可识别的活动任务奖励，完成后返回主界面。赛季奖励使用免费领取按钮。 |

两项任务的药剂补给选项都支持「不使用药剂」。也可在首轮前补到自然上限（20 LB、100 ST），或设置最高 1000 的补给目标。程序读取库存后按面值从大到小贪心选取药剂，补给量受剩余缺口限制。默认在一次任务中体力不足时最多补一瓶。所有选项均禁止使用钻石。

选择「不使用药剂」后，跳过打歌确认 0 LB 时会直接结束本轮。育成每轮结算后回到入口读取 ST，低于 10 时还会在补给窗口复核余额并关闭窗口。

曲名留空时沿用游戏当前曲目。指定曲目时使用游戏内的词语搜索，搜索不到匹配项便停止。输入日文需要 MaaFwApp 的文字输入无障碍权限。

自动流程会识别并关闭换天后的每日签到、升级和奖励到账弹窗。只有匹配到相应的界面和操作点时才点击。等待标题画面时保留游戏画面，手动采集开始后也由玩家自行操作。

MuMu 12 请连接 Shizuku，选用 **前台模式**。日常任务按横屏宽高比缩放并分别定位贴边控件和居中弹窗，无需手动修改系统分辨率。日常任务接受正方形至 32:9 的横屏截图，竖屏与更宽的画面会停止输入。这里的比例指游戏截图，未验证挖孔、铰链遮挡或带黑边的窗口。打歌仍建议 **16:9** 横屏。MuMu 的虚拟显示后台模式曾收到空帧。也可通过应用的日志导出查看 `debug/agent.log`、`debug/last_result.json` 和 `debug/screencap/`。

## 游戏汉化

在 SCSP MAA 首页的「常用工具」中打开「游戏汉化」，点「启动汉化」并接受 Android 的屏幕共享提示。MAA 会打开游戏，使用随 APK 打包的 OCR 模型和本地词库显示中文界面及剧情对白。可以从工具页或通知中停止汉化。自动任务运行时暂停识别和译文显示，结束后沿用当前共享会话恢复。

## 手动打歌

### 技术挑战杯

从游戏主页、选曲列表或技术杯页面打开「常用工具 → 手动打歌」，在「活动打歌 · 技术挑战杯」下选择 EXPERT 或 MASTER。工具会等待技术杯横幅出现，进入后核对难度。开启自动设置时会检查 120 FPS 设置。若横幅没有出现，可以自行进入技术杯页面。

设置关闭后，确认难度和钥匙消耗，再点「スタート」和「TOUCH TO START」。工具接管谱面操作，不会自行消耗钥匙或重试。若已经停在「ARE YOU READY?」页面，可在工具里选择当前难度重新接入，再点「TOUCH TO START」。此时沿用游戏设置，无法切换难度。技术杯没有 LIFE 槽，成绩以游戏的技术分和判定统计为准。

### 普通打歌

在日服游戏内选曲、选难度，进入编队确认页。切换到 SCSP MAA，在首页的「常用工具」中打开「手动打歌」，选好是否关闭并核对特效、是否核对结果，再点「开启并返回游戏」。开启自动设置时，工具会进入「ライブ設定 → 詳細設定」，启用并核对「高品質（120FPS）」帧率上限。关闭「自动关闭特效并核对 120 FPS」时，不进入设置页，沿用游戏已有帧率和特效。该开关会记住上次选择，适用于单曲、列表和技术杯。谱面速度始终沿用游戏当前设置。横屏左侧有挖孔时，工具会分别定位编队页的齿轮和居中的设置弹窗。等待设置窗口关闭后，再点「スタート」进入普通 Live。使用横屏 16:9 和默认音符样式，保留 LIFE 槽显示。在 MuMu 上可把「MV設定」设为「軽量」。

连续打歌时，先在编队页将 Live 消耗设为 0 LB，再从选曲列表或编队页开启「自动打没有成绩记录的曲目」。工具从列表顶部按当前分类、筛选和难度逐首查找无成绩的谱面，每首只打一轮。遇到活动结算页时，工具会核对「EVENT RESULT」和「OK」后确认，等选曲列表加载完成再继续。当前难度全部有成绩时会结束扫描，不会自动切换难度。

工具在谱面上处理点击、同押、长按、沿轨道移动和左右滑键。离开谱面后会释放触点。单曲模式由玩家操作选曲、编队、LB 设置和结算。选择核对时，请保留结算页面，直至工具确认「LIVE CLEAR」和谱面结束前的剩余 LIFE。剩余 LIFE 严格高于 50% 才达标。

MuMu 实测使用 1280×720、默认音符样式、MV「軽量」和 0 LB。EXPERT Lv26 的《Shower of light》在速度 7.0 下以 SS、8 个 MISS 通关，《バベルシティ・グレイス》在速度 5.0 下以 SS、2 个 MISS 通关。《時限式狂騒ワンダーランド》EXPERT Lv27 也在速度 7.0 下重新通关。

《One Live One Love(Mortal Remix)》EXPERT Lv24 在速度 7.0 下以 SS、1 个 MISS 通关，结算前 LIFE 槽为 100%。

未玩曲目模式在 MuMu 自动通关《VOY@GER》MASTER Lv27，结算前 LIFE 槽为 100%，随后返回选曲列表。用同一筛选再次启动，已有成绩的谱面被跳过。

## 构建

发布版本使用 `python tools/build_android.py --release --sdk D:\Android\Sdk`。通过环境变量提供 `KEYSTORE_PATH`（绝对路径）、`KEYSTORE_PASSWORD`、`KEY_ALIAS` 和 `KEY_PASSWORD`。签名文件和凭据需单独保管。版本号取自 `tools/build_android.py` 的 `VERSION_CODE`，GitHub Release 标签使用 `v1.0.<VERSION_CODE>`。发布时上传 `dist/SCSP-MAA.apk` 和从同一 APK 导出的 `dist/SCSP-MAA-resources.zip`。


需要 JDK 17 或 21、Python 3.10 以上及 `packaging`，以及 Android SDK Platform 37、对应 Build Tools、NDK 和 CMake 3.22.1。SDK Manager 中的 Platform 37 包名为 `platforms;android-37.0`。构建脚本按固定版本下载 MaaFwApp、MaaFramework 5.15.0 和双 ABI Python Agent，生成 `dist/SCSP-MAA-debug.apk`。

```powershell
python -m pip install packaging
python tools/build_android.py --sdk D:\Android\Sdk
```

脚本通过 `pi-profile.yaml` 把资源嵌入 APK，应用包名为 `com.aliothmoon.maafw.scsp`。同一构建版本重打资源后，可以在 MaaFwApp 中重新解包项目资源，具体操作见上游接入文档。

仓库已包含汉化插件的 Java 源码与修改补丁。默认从经 SHA-256 核对的 v1.0.172 APK 提取七个数据文件（词库、模板及模型），不会运行下载包中的代码。本地已有该包时可另存为 `.cache/translation-v172.apk`。如有单独的汉化工程，也可指定 `--translation-source`。

如已安装 Gradle 9.4.1，可用 `--gradle D:\gradle-9.4.1\bin\gradle.bat` 指定本机的 Gradle。

## 同步和验证

桌面流程变更后可更新移动端快照。脚本读取源目录当前工作树中的配置、可移植函数和引用到的模板。

```powershell
python tools/sync_desktop.py D:\DMM\scsp_MAA
python -m compileall -q mobile tools
```

`tools/smoke_agent.py` 可离线回放一张安卓主界面截图。运行环境需要 `maafw==5.15.0` 和 `opencv-python`，`MAAFW_BINARY_PATH` 指向该版本的本机动态库目录。回放经过真实 MaaFramework Agent IPC 和模板识别，控制器在内存中记录点击。

```powershell
python tools/smoke_agent.py D:\screenshots\scsp-home.png
```

游戏更新后如果任务停在某一步，可用该步的日志和截图复核模板。在 MuMu 完成前台验证后，切换设备或控制模式时应分别验证各任务。

曲名、编队号和补给数值使用本地 OCR。模型来自 [MaaCommonAssets](https://github.com/MaaXYZ/MaaCommonAssets/tree/dabcd4681ac990dc4361de26416d986abd80e4aa/OCR) 的 PP-OCRv4 检测和 PP-OCRv6 Small 识别资源。
