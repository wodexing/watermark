# 水印相机

## 本地重制版

v14：新拍原图、水印图及编辑结果保存在 APP 私有目录，不写入 MediaStore，不通知媒体扫描。APP 内照片列表和 WMS 上传支持选择这些照片，兼容查看旧版公开相册照片。旧照片不会自动迁移或删除。卸载 APP 或清除数据会删除内部照片，请先完成需要的备份。


本工作区在公开的 1.0.0 源码上加入后台生成水印图、自动保存原图、完整预览与独立选框、箭头标注、描边文字和水印二次编辑。安装包使用独立包名 `com.lx.simplewatermarkcamera.rebuilt`，可与已有 1.6.2 APK 并存。新拍摄的水印图会保存对应原图和水印信息，供后续重新编辑。v8 修正地点行被图片边缘裁掉的问题，并让照片预览支持左右滑动切换，选框仍独立操作。拍照按钮旁可扫码打开 WMS 的手机上传页。实际上传由 WMS 网页完成，二维码有时效。已通过编译和签名校验；拍照与编辑流程仍需真机验收。

> 自用、无广告、无弹窗、本地优先的 Android 水印相机。

## 项目目标

解决市面水印相机收费、广告多、弹窗多、隐私不透明的问题。做一个稳定高画质的 Android 本地水印相机：拍照后自动生成带水印照片，并默认同步保留无水印高像素原图。

## 核心功能

- **硬件最大分辨率拍摄**：配置 CameraX 最高画质捕获模式，保持传感器原汁原味细节
- **马克相机排版**：大字时间（`17:22 | 星期二 / 2026-07-23`）、紫色标题 Tag、字段图标（📍、☀️、🌐、🏔️、🧭）
- **短边自适应比例**：以图片短边计算百分比，无论横屏（4000x3000）还是竖屏（3000x4000）均无遮挡、不截断
- **三档字号与透明度**：字号三档调节（0.5x 小号 / 1.0x 标准 / 1.5x 大号），透明度四档调节（100% / 85% / 70% / 50%）
- **内置企业 Logo & 自由定制**：内置京湖集团高清透明 Logo，支持关闭 / 内置 Logo / 个人 Logo 切换；支持 3 种位置排版（上方/左侧/下方）与 6 种指定颜色染色（原色/纯白/京湖蓝/亮金/品牌紫/纯黑）
- **高精度现场数据**：支持详细门牌/街道地址解析（自动清洗中国前缀）、Open-Meteo 天气与 TTL 缓存、0.0m 无效海拔自动过滤、方位角传感器防抖
- **EXIF GPS 元数据写入**：可选将经纬度与海拔直接写入保存的 JPEG EXIF Header
- **默认双版本私密保存**：默认同时保存“带水印版”与“无水印原图”，仅在 APP 内查看，不广播媒体扫描
- **隐私与本地优先**：拍照与编辑在本地处理；只有用户打开 WMS 上传页并选定照片后，照片才会交给 WMS，无广告、无会员、无弹窗

## 技术路线

- Android Native Kotlin + Jetpack Compose
- CameraX (`CAPTURE_MODE_MAXIMIZE_QUALITY`)
- APP 内部文件存储（`files/photos/`）+ 限定照片目录的 `FileProvider`
- Android Bitmap + Canvas 渲染
- Jetpack DataStore Preferences 保存配置
- `ExifInterface` 写入 GPS 元数据
- Android LocationManager + Geocoder / SensorManager / Open-Meteo 天气

## 规划文档

- [开源调研](docs/planning/01-open-source-research.md)
- [PRD 产品需求](docs/planning/02-prd.md)
- [技术方案](docs/planning/03-technical-plan.md)
- [实施任务清单](docs/planning/04-task-list.md)
- [风险与决策](docs/planning/05-risk-and-decisions.md)
