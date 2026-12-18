# SCSP MAA · 开源声明

SCSP MAA 由 Anorakz 修改，2026-12-17。非官方项目，无担保。保留上游著作权声明和许可。客户端和汉化集成代码按 GNU AGPL v3 发布。独立的 mobile 任务代码保留 GNU LGPL v3 许可。游戏画面、角色、词库、模型及第三方组件不因此获得新的授权。

* [SCSP MAA 源码与构建脚本](https://github.com/Anorakz/scsp_mobile_maa) · [发行记录](https://github.com/Anorakz/scsp_mobile_maa/releases)。应用版本 v1.0.N 对应同名 Git 标签。资源包使用 pi-N-R 标签。
* 客户端基于 [Aliothmoon/MaaFwApp](https://github.com/Aliothmoon/MaaFwApp/tree/1736e50deef562dc7bc0addf7c232a64897b55ac)，GNU AGPL v3。修改涉及前台控制、资源热更新、显示恢复、界面、任务执行、手动打歌和汉化集成。修改记录见 android-integration 及 tools/build_android.py。
* 本应用使用 [MaaXYZ/MaaFramework v5.15.0](https://github.com/MaaXYZ/MaaFramework/tree/v5.15.0)，GNU LGPL v3。Android 端动态加载共享库，未修改原生库。允许更换兼容的修改版库并为调试这些修改进行逆向工程。可按 README 说明重新构建及自行签名。
* [Aliothmoon/MaaAgentCoreAndroid](https://github.com/Aliothmoon/MaaAgentCoreAndroid/releases/tag/3.13.15-maafw5.15.0) 提供 CPython、NumPy、StrEnum 及适配 Android 平台名的 MaaFramework Python 源码。源码见 APK 内 assets/agent/bundle.zip 中的 site-packages/pure.zip。
* [MaaCommonAssets](https://github.com/MaaXYZ/MaaCommonAssets/tree/dabcd4681ac990dc4361de26416d986abd80e4aa) 的识别资源保留 MIT 声明，Copyright (c) 2023 MAA。
* Shizuku API 13.1.5（MIT），随上游附带的 [Shizuku 13.6.0.r1318-thedjchi](https://github.com/thedjchi/Shizuku)（Apache-2.0），JNA 5.18.1（Apache-2.0）。ONNX Runtime 1.29.0（MIT），OpenCV、FastDeploy、PaddleOCR、ncnn 等详见各组件声明。

客户端的许可证全文和第三方声明随 APK 放在 assets/licenses/，也可在[项目许可目录](https://github.com/Anorakz/scsp_mobile_maa/tree/main/licenses)查阅。源码与自签名构建无需原发布私钥。
