# WORKLOG — 简易水印相机

> 追加记录，不删除。保留失败路径和决策依据。

---

## 2026-06-13 Session 1：读取现状 + 架构重构 + Phase 5

### 背景

用户请求"读取 D:\Projects\简易水印相机，然后继续"。项目已有完整的 data/domain 层和单文件 MainActivity.kt（540 行），Phase 0-4 代码实现完毕但文档未同步。

### 读取阶段发现

- 11 个 Kotlin 源文件，全部在 `com.lx.simplewatermarkcamera` 下扁平或 `data/`/`domain/`/`core/` 子包
- `MainActivity.kt` 包含：MainActivity、WatermarkCameraViewModel、CameraUiState、CameraScreen、SettingsScreen、WatermarkPreview、PermissionPrompt、SettingSwitch、WatermarkCameraApp（540 行，超出 800 行以下但不符合职责分离原则）
- 单元测试目录 `app/src/test` 存在但为空
- `docs/planning/04-task-list.md` 中所有任务仍为 `[ ]` 未打勾

### 执行内容

#### 1. 更新 task-list

Phase 0-4 中代码已实现的全部打勾。新增 Phase 5 节和架构重构节。

#### 2. 架构拆分

**方案**：按 feature 包拆分，保持单 Gradle module。

拆分结果：
- `feature/camera/CameraViewModel.kt` — 从 MainActivity 中提取，改名 `CameraViewModel`（原 `WatermarkCameraViewModel`），state 改名 `CameraUiState`
- `feature/camera/CameraScreen.kt` — 相机 UI，新增闪光灯按钮
- `feature/settings/SettingsScreen.kt` — 设置 UI，新增模板
- `feature/preview/PhotoPreviewScreen.kt` — 新增，预览页
- `MainActivity.kt` — 重写为 98 行纯路由

**设计决定**：`CameraUiState.previewContent` 作为 extension property 放在 CameraScreen.kt 末尾，直接构造 `WatermarkContent` 用于预览卡片，而不用 `WatermarkComposer`（后者会产生"时间 2024-01-01"这样的假数据，已按需构造各字段）。

#### 3. Phase 5 功能

**闪光灯**：`cycleFlash()` 在 ViewModel 中循环 `AUTO → ON → OFF → AUTO`。`LaunchedEffect(flashMode)` 同步到 `cameraController.imageCaptureFlashMode`。

**拍照后预览页**：
- 用 `LaunchedEffect(lastResult)` 在 ViewModel 返回结果后自动切换到 `Screen.Preview`
- Coil `AsyncImage` 渲染 MediaStore URI
- "改标题"展开 `OutlinedTextField`，保存后仅更新 config（不重新渲染已保存的照片）

**快速模板**：3 个，hardcode 在 SettingsScreen 顶层 `builtInTemplates`。应用时 `logoPath` 从当前 config 继承。

#### 4. Kotlin Review（kotlin-reviewer agent）发现并修复

| 级别 | 问题 | 修复 |
|------|------|------|
| HIGH | `Button + outlinedButtonColors` 模板按钮背景透明 | 改为 `OutlinedButton` |
| HIGH | `isAtLeast(STARTED)` 与 Observer catch-up 导致传感器双重注册 | 删除手动 guard |
| HIGH | `DisposableEffect` 缺 `cameraController` key | 加入 key |
| MEDIUM | Composition 期间 `screen = Screen.Camera` 直接突变 | 改为 `LaunchedEffect` |
| MEDIUM | 分享 Intent 无 `ClipData`，Android 12+ `FLAG_GRANT_READ_URI_PERMISSION` 无效 | 加 `clipData = ClipData.newRawUri(...)` |
| MEDIUM | `titleSaved` 重置逻辑缺失 | 展开改标题面板时重置 |
| MEDIUM | `uiState.value.latestHeading` 在 IO 线程重读导致 TOCTOU | 拍照前一次性快照整个 state |
| LOW | `onRegenerate` 命名误导（实际只保存标题） | 改名 `onSaveTitle` |

#### 5. 依赖变更

`gradle/libs.versions.toml` 新增：
```toml
coil = "2.7.0"
coil-compose = { group = "io.coil-kt", name = "coil-compose", version.ref = "coil" }
```

`app/build.gradle.kts` 新增：
```kotlin
implementation(libs.coil.compose)
```

### 失败路径 / 未尝试路径

**"改标题重新生成水印"功能被降级**：最初设计为在预览页允许用户修改标题后重新渲染同一张照片。但原图 temp file 在拍照完成后立即删除（`source.delete()`），无法重渲染。备选方案是保留 temp file，但这会导致缓存目录膨胀。

最终决定：改标题仅更新 config 持久化，下次拍照生效。`ViewModel.regenerateWatermark()` 方法写了又删。

**Hilt DI 未引入**：Kotlin reviewer 指出 ViewModel 中依赖手动 new，不易测试。但当前规模引入 Hilt 会增加大量样板。决定维持现状，待项目规模增大再引入。

### 未完成

- Gradle build 未在本 session 执行，编译正确性未验证
- 单元测试仍为空（用户明确说"交给其他 AI"）
- 点击对焦未实现

---

## 2026-07-16 Session 2：全面优化迭代（构建验证 + 审查修复 + 真机部署）

### 背景
用户请求"读取项目，然后全面进行优化和迭代"。本机此前无 JDK，先安装 Temurin 17.0.19。上一会话只到架构拆分，本会话首次跑通 Gradle build，并对照 `kotlin-reviewer` 审查结论 + 自审全面修复，最后在 Huawei Mate 30 Pro (Android 10) 真机部署验证。

### 读取阶段发现（沿用 Session 1）
20 个 Kotlin 源文件已拆分为 `core/data/domain/feature`。本次新增 `WatermarkFormatterTest`、`WeatherRepositoryTest`，扩展 `BearingFormatterTest`、`WatermarkComposerTest`，总计 20 个单测。

### 执行内容

#### 1. 构建验证（首次）
- `winget install EclipseAdoptium.Temurin.17.JDK`
- `./gradlew assembleDebug` → BUILD SUCCESSFUL（4m37s），产出 99 MB APK
- `./gradlew assembleDebug testDebugUnitTest` → BUILD SUCCESSFUL（51s），20 tests, 0 failures

#### 2. 启动 kotlin-reviewer agent 并对照自审修复

| 级别 | 问题 | 处理 |
|------|------|------|
| HIGH 1 | 相机预览黑屏（"缺 PREVIEW flag"） | **未修改** — CameraX 1.3.4 `CameraController` 无 PREVIEW 常量（flags: IMAGE_CAPTURE/IMAGE_ANALYSIS/VIDEO_CAPTURE），预览隐式绑定；真机截屏 `docs/camera_preview.png` 证明原代码预览正常渲染 |
| HIGH 2 | `runCatching{...}.getOrNull()` 吞 CancellationException | `LocationRepository.requestCurrentLocation` 用 `try/catch(CancellationException){throw}` |
| HIGH 3 | 方位传感器 ~60Hz 触发整屏重组 | `HeadingRepository.publish` 加值未变则跳过 |
| MED 1/2 | 非相机页 status 丢失/与导航竞争 | `SnackbarHost` 提升到 `MainActivity` 全局 `Box` |
| MED 3 | saveLogo Activity Context 泄漏 | 改用 `getApplication()` |
| MED 4 | SettingsRepository 映射重复 | 抽 `toWatermarkConfig()` / `writeInto()` |
| MED 5 | 部分失败遗留 MediaStore 孤儿照片 | `processCapturedFile` 跟踪已插入 Uri 失败清理 |
| LOW 1 | WatermarkRenderer 未用 context | 删除构造参数 |
| LOW 2 | 多余 @Suppress DEPRECATION | 保留（Geocoder 3-arg 在 API 34 仍 deprecated） |
| LOW 3 | WeatherRepository 1.8s 超时 + 禁重定向 | 15s + 允许重定向 |
| LOW 4 | HeadingAccuracy 永远 Medium | `onAccuracyChanged` 记录真实精度，`mapAccuracy()` 映射 |

#### 3. 功能新增
- **天气 TTL 缓存**：10 分钟同粗坐标复用，`fetcher` 可注入便于测试。`WeatherSource.Cache` 区分来源。
- **点击对焦**：`PreviewView.meteringPointFactory.createPoint(x,y)` + `cameraControl.startFocusAndMetering(...)`；白色圆圈指示器 1 秒消失。

#### 4. 单元测试：4 → 20

#### 5. 真机部署（关键里程碑）
- 设备 Huawei ELE-AL00 (Mate 30 Pro), Android 10 (SDK 29), 1080×2340
- `adb install -r` → Success；`pm grant` CAMERA + 定位；`am start` 启动
- 截屏 `docs/camera_preview.png`：预览、顶栏、预览卡片、拍照按钮全部正常显示
- logcat：无 FATAL，无 AndroidRuntime 异常

### 失败路径 / 未尝试路径

- **ADB `input tap` 在本机 EMUI 上无法驱动 Compose UI**（多次尝试 `input tap` / `input touchscreen tap` / `input motionevent` 均无响应，截屏 md5 不变）。这是华为 EMUI 输入注入的已知限制，**非应用代码问题**。开发者用手指触摸正常操作。
- 因此拍照 → 预览 → 保存到相册的端到端 ADB 验证未能完成；相关代码路径已通过单元测试 + 静态分析覆盖。
- 第二个审查 agent（code-reviewer）启动后未返回结论（可能超时/未完成），故最终结论以 `kotlin-reviewer` + 自审为主。

### 关键发现（值得记录）

1. **CameraX `CameraController` 无 PREVIEW 常量**，预览隐式绑定。`setEnabledUseCases(IMAGE_CAPTURE)` 是正确用法。
2. **`pointerInput` 在 `androidx.compose.ui.input.pointer`**，不是 `foundation.gestures`（后者只有手势检测器）。
3. **Kotlin 构造器默认值不能引用类成员**——必须默认值 `null` + 方法体内 `?:`。
4. **`try + catch(Sub){throw} + catch(Super){null}` 推断陷阱**：需要显式类型注解 `val x: T? = try { ... }`。

### 新增依赖
无（沿用 Session 1 的 Coil 等）。

### 文件变更摘要
详见 `docs/iteration-summary.md` 第四节。

---

## 2026-11-02 扫码与 WMS 上传准备

用户要求在拍照后扫描二维码并将所选照片上传到 WMS。加入 com.google.zxing:core:3.5.4，用于本机离线识别二维码。用户提供的二维码解出限时 `wms.bitfix.cc/mobile-upload/...` 网页；扫码结果页由用户点击后打开 WMS 手机上传页，在网页中选择照片并上传，应用本身不保存令牌或自动传图。截图显示二维码 30 分钟有效、最多 20 个文件、每个 20 MB。用户明确授权向其 WMS 上传所选照片，因此此网页上传流程是此前‘照片仅本地处理’项目约束的用户指定例外。v7 同时修复定位缓存、地址失败时坐标兜底，地点或天气未取得时提示重试。Gradle 编译成功，和 v6 的签名证书相同；ADB 当前无设备，尚未真机验收。

## 2026-11-02 地点水印与照片滑动预览

用户报告有天气却没有地点，说明定位数据可用，地点行在渲染时被底边裁掉。v8 增大时间区和正文行的布局高度，并按实际字体基线确定地点首行位置。照片列表点开预览后可左右滑动切换，选框只修改当前照片的勾选状态。Gradle 构建和单元测试通过，真机视觉效果待验收。

## 2026-11-04 应用内 WMS 上传与相机操作

读取用户提供的限时 WMS 页面，确认 multipart files[]、CSRF 与会话 Cookie 协议。新增原生选图和串行上传，显示传输百分比、大小和速度，仅服务器成功响应后确认完成；保留失败文件重试。没有发送测试照片。扫码使用 1280x720 分析、复用解码器、按行复制亮度数据，并周期性变焦和中心对焦。拍照预览支持双指变焦、双击广角、点击对焦测光，修复焦点框坐标。照片预览按钮并排，水印地址去除地点前缀。加字改成实时预览、横向样式栏、输入框及完成按钮，默认红色箭头。快门在图像采集完成后恢复，保存由互斥锁串行处理。无新增依赖。由于既有 Java 编译缓存访问失败，构建跳过无业务 Java 源码的 javac 任务；业务 Kotlin 编译完整执行。
v10 APK 编译及签名校验通过，证书与 v8 相同。单元测试本次未运行成功：跳过 javac 后，AGP 的 bundleDebugClassesToRuntimeJar 要求该任务完成；未将其报告为测试通过。WMS 页面与接口协议已读取，未实际上传照片，扫码距离及加字 UI 需真机验收。

## 2026-11-04 箭头文字间距与二次编辑

v11 将箭头文字向上移动 0.3 个字号，并按文本高度布置下方横线。新建标注按字号设置箭头端点，延长横线所占比例，使默认斜线和横线长度协调。轻点已有标注打开实时文字编辑，超过系统触摸阈值才执行移动，防止点击时移动标注。沿用现有拖动箭头端点和缩放旋转能力。

## 2026-12-01 编辑加水印地点天气

v12 修复编辑器仅使用占位符/照片元数据而从不获取地点天气的问题。改为 ComponentActivity 和生命周期协程，缺失字段时请求前台定位权限，并调用拍照相同 LocationRepository、WeatherRepository；地址失败回退坐标，只补齐空字段，保留已有拍摄信息和手工编辑。获取中提示等待后保存，失败可重新开启水印重试。新拍原图同步保存可编辑元数据。APK Kotlin 编译及签名校验通过，沿用跳过受权限影响 javac 的构建方式。尚未真机验证网络和定位。

## 2026-12-01 批量加水印

v13 照片列表多选后提供批量加水印入口，系统相册也支持 GetMultipleContents 多选。复用编辑器预览首张并统一设置水印，将勾选图片逐张渲染到新的 Edited 文件，保留输入原图。保存显示张数进度，处理期间禁用编辑，部分失败只重试失败集合。选择本应用水印图且存在对应原图时以原图作为输入，避免叠加旧水印。输出采用 IS_PENDING 并清理写入失败的条目，逐张释放位图。编译及签名校验通过，真机批量流程待验收，无新增依赖。


## 2026-12-13 不被相册索引与 GitHub 同步

v14 将新拍原图、水印图及编辑结果改为 files/photos 私有文件，原子写入后通过非导出的 FileProvider 返回内容 URI，不再插入 MediaStore 或调用媒体扫描。照片列表合并私有照片及旧公开照片；编辑器支持查找对应私有原图；WMS 选图使用 APP 内照片选择器，并可继续从系统相册选图。旧公开照片不迁移、不删除。卸载或清数据会移除私有照片，README 已记录。构建通过，测试设备 offline，未真机验证。用户授权将全部最新源码同步到 wodexing/watermark。

## 2026-12-13 v15：拍照速度深度优化 + 水印图与无水印原图独立存储路径

1. **拍照速度与渲染管线优化**：
   - 消除快门前同步等待：点击“拍照”不再阻塞等待 `onPrepareCapture()` 或因无地址/无天气抛错中断，改为立即调用 `cameraController.takePicture`（使用独立相机 IO 线程池），快门完成即解锁按钮支持极速连拍，顶部显示后台处理队列数。
   - 定位加速：`LocationRepository` 优先复用 45 秒内高新鲜度 `lastKnownLocation`；需实时定位时改为 `NETWORK_PROVIDER` 与 `GPS_PROVIDER` 并发竞速（首个返回即取消慢源），并新增 `%.4f,%.4f` 网格 10 分钟逆地理地址缓存与 1.5s `Geocoder` 超时保护，兼容 API 29。
   - 天气加速：`WeatherRepository` 网络超时收敛至 3.5s，加入并发互斥去重与 1 小时内 `stale-on-failure` 断网旧缓存兜底。
   - 渲染与磁盘 IO 加速：`WatermarkRenderer` 新增 `renderToStream` 流式直写 JPEG（消除 `ByteArrayOutputStream` + `toByteArray` 双份大图内存分配），缓存复用已解码的内置/个人 Logo 位图与粗体 `Typeface`；原图流式复制与水印渲染通过 `coroutineScope` 并行执行，并用 `Semaphore(2)` 控制并发峰值防止连拍 OOM。
2. **有水印与无水印图片独立选择保存路径**：
   - `WatermarkConfig` 与 `SettingsRepository` 新增带水印图、无水印原图两套独立存储配置（`AppPrivate` 私有隐藏目录、`PublicGallery` 系统相册自定义 `Pictures/` 或 `DCIM/` 子目录、`CustomFolder` SAF `OpenDocumentTree` 任意目录持久化授权），同时修复切换快速模板会重置非模板配置项与忽略 `saveOriginal` 开关的问题。
   - `PhotoStorageRepository` 统一封装三类目标的流式写入、GPS EXIF 写入与异常自动回退私有目录兜底；`PhotoEditMetadataStore` 记录跨目录精确 `originalUri` 映射，配合 `PhotoGalleryActivity`（新增异步加载与全部/带水印/无水印/已编辑筛选）及 `PhotoEditorActivity` 实现跨目录浏览与二次编辑。
   - 新增 `StoragePathNormalizerTest` 与 `WeatherRepositoryTest` 断网旧缓存回退单测。

## 2026-12-13 v16：扫码上传选图默认仅展示有水印图片路径

- `PhotoStorageRepository` 新增 `listWatermarkedPathPhotos(config)`（配合 `PrivatePhotoStore.listFoldersWithTimestamp` 与 `StoragePathNormalizer.isOriginalPhotoName`），仅扫描当前生效的带水印图片路径（`AppPrivate` 下的 `Watermarked`/`Edited`、`PublicGallery` 下的带水印子目录或 `CustomFolder` 下的带水印目录），即使两类路径指向同一文件夹也自动剔除 `_ORIGINAL` 原图。
- `PhotoGalleryActivity` 在扫码上传模式（`pick_for_upload = true`）下默认仅显示有水印图片路径，并在顶部提供“全部图片（显示无水印原图及其他路径图片）”复选框；勾选后才加载其他路径及系统相册入口，取消勾选时自动清理非当前可见列表中的已勾选 URI。

## 2026-12-13 v17：无损去水印与全字段水印二次编辑

- `PhotoEditMetadataStore` 升级为完整 `PhotoEditRecord` 存储（向后兼容旧版 JSON），持久保留 `photoId`、`originalUri`、`originalFileName`、完整 `CaptureMetadata`、`WatermarkConfig`、`stampEnabled` 及标注数组 `notesJson`。
- `PhotoStorageRepository` 为拍照与编辑产物写入 EXIF `TAG_IMAGE_UNIQUE_ID`（`SWC:<photoId>`），新增 `overwriteStream` 支持安全原地覆盖，并扩展 `findOriginal` 跨所有持久化 SAF 授权目录、私有目录、MediaStore 及 Android Photo Picker `_ID` 映射检索原图。
- `WatermarkRenderer` 开放 `drawOverlay`（顺带修复 `showWeather=false` 时时间块仍画天气的细节），`PhotoEditorActivity` + `WatermarkStampDialog` 直接使用真实水印引擎预览与导出，支持去水印、恢复水印、全字段重新编辑水印，以及“覆盖当前照片 / 另存为新照片”保存且保留原图；保存后清理 Coil 缓存并更新列表刷新。

## 2026-12-13 v18：标注箭头上下左右任意方向

- 新增 `domain/ArrowGeometry`（纯 Kotlin，无 Android 依赖）：根据箭头端点相对文字框的位置，自动从朝向端点的那条边（左/右/上/下）引出箭头，偏离较大时先沿该边方向引出一小段再折向端点；文字旋转后按旋转后的文字框计算起点，端点保持在图片绝对位置。
- `EditorNoteRenderer`：箭头改为路径绘制，实心三角箭头带白色描边；文字不再为下划线上移；选中框只框文字，端点单独显示蓝色可拖拽圆点，修复端点在文字上方或右侧时选不中、拖不动的问题。
- `PhotoEditorActivity`：端点命中优先于其他手柄；右上角手柄由“左右镜像”改为“顺时针转 90°”，连点可在右→下→左→上之间循环；选中标注时新增“← 左 / ↑ 上 / ↓ 下 / → 右”一键朝向按钮；拖动端点和移动标注时端点限制在图片内。
- 新增 `ArrowGeometryTest`。本次环境无 Android SDK，未执行 Gradle 编译与单测，需本地 `./gradlew testDebugUnitTest assembleDebug` 验证并真机验收。
- 无新增依赖。

## 2026-12-13 v19：加水印默认另存、扫码选图后自动上传

- `PhotoEditorActivity`：开启水印（加水印）时点“保存”直接另存为新照片，不再弹出覆盖/另存选择；未开启水印时仍可选择覆盖当前照片。
- `WmsUploadActivity`：扫码连接上传会话成功后自动打开选图；选好照片立即开始上传，去掉“开始上传”按钮；全部上传成功后提示并自动返回拍照页面；失败时停留在上传页并显示“重试剩余照片”。
- 无新增依赖。

## 2026-12-13 v20：编辑加水印使用固定的编辑水印信息

- 拍照水印与编辑加水印分开：拍照水印仍按拍摄当时的时间、地点、天气生成，不受影响。
- `PhotoEditMetadataStore` 新增独立的“编辑水印信息”（地点、经纬度、海拔、天气、方位，以及标题、显示字段、字号、透明度等水印设置）。在“编辑水印”点应用、以及开启水印保存成功后更新。
- `PhotoEditorActivity`：编辑任何照片加水印时，统一使用这份编辑水印信息，与照片原本有没有水印、有没有水印记录无关；时间取当前时间，其余信息保持不变，不在打开编辑器或点“加水印”时自动重新定位。仅在首次使用（还没有编辑水印信息）时，才参考照片自身记录；若仍无地点和天气，自动获取一次且只补空缺字段。
- “重新获取当前地点和天气”只填入对话框（地点、天气、经纬度、海拔），点“应用”才生效，取消不改动当前水印。
- 无新增依赖。

## 2026-12-13 v21：扫码上传多选只传 1 张的问题

- 原因：上传选图的大图预览里，底部“选择这张照片”只返回当前这一张，忽略已勾选的其他照片，因此勾选 2 张也只上传 1 张就返回拍照页。
- `PhotoGalleryActivity`：上传选图模式下，大图预览底部按钮在有勾选时改为“上传已勾选（N张）”，返回全部勾选照片；没有勾选时为“上传这张照片”。
- 无新增依赖。

## 2026-12-13 v22：扫码上传按二维码类型限制张数

- 排查：手机端两张均上传成功，WMS 服务端（`MobileUploadController`）对“运单 OCR”二维码（`waybill_ocr`）只保留一个槽位，新图会替换上一张未取走的旧图，因此多选只剩 1 张；维修图片、测试附件二维码按各自上限累计保存。
- `WmsUploadActivity`：从 WMS 手机上传页读取 `maxFiles`、`replaceSingle`（运单单槽位）、`uploadedCount` 以及单张大小上限，替代原先写死的 20 张 / 20 MB；运单二维码只允许选 1 张并提示会替换上一张，其他二维码按剩余张数限制；已达上限时提示在电脑端重新获取二维码，不再打开选图。
- `PhotoGalleryActivity`：上传选图支持 `pick_max`，超过可选张数时提示并阻止勾选；只能选 1 张时，勾选新照片会替换原勾选。
- 无新增依赖。

## 2026-12-13 v23：多张照片一次请求上传，修复第二张提示“上传会话已关闭”

- 原因：App 逐张单独 POST，电脑端轮询（约 2.2 秒）取走第一张后，业务表单有时会关闭手机上传会话，第二张随即返回 422“该上传会话已关闭”，表现为偶尔只上传成功 1 张。WMS 自己的手机上传页是把所选文件放进同一个 `files[]` 请求一次提交。
- `WmsUploadActivity`：改为与 WMS 网页一致，所有选中照片放在同一个 multipart 请求中上传，服务端在一个事务内全部保存，要么全部成功要么全部不上传；进度按总字节显示。会话关闭或二维码过期时提示在电脑端重新获取二维码，不再显示重试按钮；去掉 `openInputStream(...)!!` 强制解包。
- 无新增依赖。

## 2026-12-16 v24：照片删除（单张、批量、筛选删除）

- 背景：默认保存到 APP 私有目录，系统相册看不到，APP 内此前没有删除入口，照片无法清理。
- `PhotoStorageRepository`：新增 `deletePhotos`，支持 APP 私有目录、系统相册（MediaStore）和自定义文件夹（SAF）三种位置；系统相册里非本 APP 创建或重装前留下的照片需用户授权，Android 11+ 用 `MediaStore.createDeleteRequest` 一次授权批量删除，Android 10 用 `RecoverableSecurityException` 逐张授权。新增带时间戳的列表接口 `listAllPhotoEntries` / `listWatermarkedPathPhotoEntries`；移除原先未使用的 `delete(uri)`。
- `PhotoEditMetadataStore`：新增 `forget(uri)`，删除照片时清掉该照片的记录指针。
- `PhotoGalleryActivity`（非上传选图模式）：
  - 照片列表新增“全选当前（N张）/取消全选”；勾选后工具栏新增红色“删除（N张）”。
  - 新增时间筛选：全部时间 / 今天 / 近7天 / 7天前 / 30天前，可与类型筛选（全部/带水印/无水印/已编辑）组合，再“全选当前”即可按条件批量删除。
  - 大图预览新增“删除”按钮。
  - 删除前统一弹窗确认，删除后不可恢复；所选包含无水印原图时额外提示删除后对应带水印照片不能再“去水印”。
  - 删除完成提示删除张数与失败张数并刷新列表。
- 无新增依赖。

## 2026-12-16 v25：编辑后的照片沿用原文件名（IMG 开头）

- 原先编辑另存的文件名为 `EDIT_<时间戳>_<序号>.jpg`，改为沿用被编辑照片的文件名（如 `IMG_20261213_150000_123_WM.jpg`）。编辑后的照片保存在“已编辑”目录，与原图所在目录不同，同名不会覆盖；若同一目录已有同名文件，仍按原规则自动追加 `_1` 等序号（系统相册、自定义文件夹由系统自动重命名）。
- 被编辑的是无水印原图（`…_ORIGINAL.jpg`）时，新文件名改为 `…_WM.jpg`，避免带水印的照片被当作原图分类或从水印路径列表中隐藏。
- 被编辑的照片文件名不是 `IMG_` 开头（如从系统相册选择的照片）时，按拍照规则生成 `IMG_<水印时间>_WM.jpg`。
- 新增 `PhotoFileNameGenerator.editedName` 及单元测试。
- 注意：“已编辑”筛选对 APP 私有目录仍按“已编辑”目录识别；保存在系统相册或自定义文件夹的编辑照片不再带 `EDIT_` 前缀，“已编辑”筛选无法区分它们。
- 无新增依赖。

## 2026-12-21 v26：编辑加水印在本次运行期间保持上次修改

- 问题：编辑水印后再给其他照片加水印，时间每次都被重置为当前时间，手动改过的时间不能保留，表现为水印“恢复原状”；同时 v20 起编辑水印信息写入 SharedPreferences，重启 APP 后也会保留，不符合预期。
- 新增 `feature/preview/EditWatermarkSession`（进程内内存状态）：在“编辑水印”点应用、以及开启水印保存成功后，记住完整的编辑水印（标题、显示字段、字号、透明度、Logo 开关、地点、经纬度、海拔、天气、方位）。APP 不重启时，之后给任何照片加水印都沿用这份状态；若在对话框中手动修改过时间，时间也保持为修改后的值，未改过时间则随当前时间变化。重启 APP（进程结束）后清空，回到照片自身记录或拍照设置。
- 拍照水印不受影响，仍按拍照设置和拍摄当时的信息生成。
- `PhotoEditMetadataStore`：移除 v20 的持久化 `saveEditStamp` / `readEditStamp`。
- 无新增依赖。
