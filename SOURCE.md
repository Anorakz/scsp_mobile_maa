# SCSP MAA 对应源码与重新链接

v1.0.174 在 v1.0.173 的基础上修复了带挖孔屏设备的手动打歌编队识别和设置定位。修改及许可见 [NOTICE.md](NOTICE.md)。代码以 Git 标签为准，可免费取得。修改版不需要也不应使用原发布私钥。

## 源码组成

- [客户端上游](https://github.com/Aliothmoon/MaaFwApp/tree/1736e50deef562dc7bc0addf7c232a64897b55ac) 固定到 1736e50deef562dc7bc0addf7c232a64897b55ac。tools/build_android.py、tools/translation_bundle.py、android-integration 里的补丁、Kotlin、Java 和资源共同组成修改版。android/ 是本机构建目录，不作为完整修改版提交。
- [MaaFramework v5.15.0](https://github.com/MaaXYZ/MaaFramework/tree/v5.15.0) 包含 CMake 构建文件及依赖版本。使用 git clone --recursive --branch v5.15.0 https://github.com/MaaXYZ/MaaFramework.git 获取含子模块的工程。按上游 Android 构建说明编译兼容库。
- [Android Agent 运行包](https://github.com/Aliothmoon/MaaAgentCoreAndroid/releases/tag/3.13.15-maafw5.15.0) 中的 Python 绑定源码随应用分发。在 APK 的 assets/agent/bundle.zip 内，按架构解压 site-packages/pure.zip 中的 maa 目录。修改后的平台适配也在这里。游戏任务源码在 mobile/agent，模板与配置在 mobile/resource、mobile/interface.json。
- [Shizuku](https://github.com/thedjchi/Shizuku) 独立安装包来自固定客户端上游，勿混淆为 SCSP MAA 签名证书。其他组件的许可见 licenses 和 APK 的 assets/licenses。非代码素材见 android-integration/ARTWORK.md。

## 修改后构建

1. 按 README 准备 JDK 21、Android SDK、Python 及依赖，执行 python tools/build_android.py --sdk <SDK路径> 一次，以创建固定版本的 Android 工程和下载依赖。
2. 需要替换原生库时，把 ABI 和接口兼容的 .so 放到 android/app/src/main/jniLibs/arm64-v8a 和 x86_64 对应目录。若要替换 Python 绑定，同步修改 .cache/agent-dist 下对应 ABI 的 pure.zip。不要再运行会刷新依赖的 setup 脚本。
3. 设置 ANDROID_HOME 和 ANDROID_SDK_ROOT 为 SDK 绝对路径，PI_PROFILE 为项目根目录中 pi-profile.yaml 的绝对路径，BUILD_VERSION_NAME 为对应版本。进入 android 运行 gradlew.bat :app:assembleDebug 或 gradlew.bat :app:assembleRelease。未配置签名时 Release 产物为 app/build/outputs/apk/release/app-release-unsigned.apk，需用自己的密钥签名后安装。自行签名不能覆盖不同签名的在用版本，建议在独立测试设备安装。
4. 发布构建使用 README 的 --release 和 RSA 密钥配置。可选的迁移参数 SIGNING_LINEAGE、OLD_KEYSTORE_PATH、OLD_KEY_ALIAS、OLD_STORE_PASSWORD、OLD_KEY_PASSWORD 只用于保留原证书升级路径。脚本调用 Android Build Tools 36.0.0，分 API 验签，拒绝支持系统上的 Android Debug 签名。更新包也需由当前 APK 的 RSA 证书签署。

## 历史版本补充

v1.0.171 与 v1.0.172 的原标签保留不变。两版缺少的汉化插件 Java 源码见 [translation-src](https://github.com/Anorakz/scsp_mobile_maa/tree/v1.0.173/android-integration/translation-src)，配合各自标签内的 plugin.patch 使用。将该目录作为旧构建脚本需要的 android/src，运行数据可直接从对应旧 APK 的 assets 目录提取。参考新版 bundled_data 的七项白名单，替代旧版 stage_translation 中复制 assets、模型和生成 templates.json 的步骤。公开仓库不提供个人签名密钥。
