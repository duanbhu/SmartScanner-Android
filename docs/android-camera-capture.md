# Android 相机采集底座

`com.smartscanner:scanner-capture:3.0.0` 是独立相机模块，最低 Android API 26。
只依赖 CameraX、AndroidX 与 Kotlin 协程，不依赖 ONNX、ML Kit、ZXing 或模型。
调用方自行选择识别引擎，并负责相机权限与业务交付门禁。
`scanner-camera` 通过 API 依赖导出此模块，其原有高层会话仍保留兼容。

## 接口与线程

- `CameraCaptureController.bind(owner, previewView)`：在主线程调用，等待布局后绑定自身的预览、分析和可选静态拍照用例。使用后置相机、1 倍缩放，保留 CameraX 自动对焦与曝光。
- `CaptureOptions`：配置是否分析、是否拍照、镜头、分析间隔和目标像素量。`shouldAnalyze` 在转换像素前执行，可暂停分析并保留预览。
- `onFrame(CameraFrame)`：串行 worker 回调。`bitmap` 是视口裁剪并转正后的借用图，回调结束即回收；需要保留时必须复制。号码 ROI 由调用方映射，条码可继续使用同帧全图。
- `mapPreviewRegion`：将 FILL_CENTER 预览中的归一化区域映射到转正帧，不根据设备型号硬编码裁切。
- `postIfCurrent(frame.ticket)`：仅当会话仍有效、页面至少 STARTED 时在主线程交付结果。
- `onInvalidated`、`releaseOnWorker`：在同一 worker 上按顺序执行，供调用方清空确认状态与关闭引擎。
- `takePhoto`：主线程交付调用方拥有的 `CapturedPhoto`，使用后必须 `close()`。失败返回 null；失效走单独取消回调。
- `savePhoto(File, ...)`：CameraX 直接保存 JPEG 到独立临时文件，通过有效性检查后才替换调用方提供的唯一目标文件。应用不解码、不二次压缩；方向由 CameraX JPEG/EXIF 保存。
- `savePhoto(PhotoOutput, ...)`：支持 ContentResolver 等输出流，使用受尺寸限制的 Bitmap 转换。`open` 在 worker 调用，`discard` 可能在主线程或 worker 调用，必须幂等且仅清理本次唯一目标。

`CaptureOptions.photoSizeLimit` 默认长边 2048、总像素 2048×1536，单张 ARGB 图最多约 12 MiB。
拍照尺寸协商优先选择上限内尺寸，并保留全部设备候选用于回退；超限候选优先较小尺寸。没有上限内尺寸时也不会仅因此阻断相机绑定。
需要 Bitmap 的 `takePhoto` / `PhotoOutput` 路径先读 JPEG 尺寸、计算二次幂采样，再解码、映射采样后的 cropRect 并旋转；不会先解码全图再缩小。
该上限对解码 Bitmap 是硬限制，对相机 JPEG 流是尺寸偏好。直接文件保存可能使用更大的设备回退尺寸，仍不经过应用 Bitmap 转换；预览及识别帧分辨率参数不变。

同一控制器最多一笔拍照在途，结果只结算一次。模式、识别区域或业务上下文变化时，调用方必须调用 `invalidate()`。
ON_STOP、尺寸变化、重新绑定、stop/close 也会取消旧结果及旧照片；`onCancelled` 必须释放宿主“正在拍照”等状态，不应提交业务。
`close()` 幂等且不等待推理完成；引擎在已入队任务之后释放。
失效后，worker 完成 `onInvalidated` 清理前不接纳新版本帧；较早一轮的清理不能放行更新一轮的帧。清理失败通过 `onError` 通知，不继续使用旧确认池。
预览宽高比变化时立即取消旧结果/照片并暂停帧和拍照，布局稳定 150 ms 后仅重绑本控制器的用例，更新共享 ViewPort；stop/close 会移除待执行的重绑。
等比例尺寸变化及约一像素的整数取整不重绑；零尺寸时暂停，恢复有效尺寸后再判断是否需要更新 ViewPort。首次绑定或异步重绑遇到零尺寸布局时保留等待状态，不报相机错误；相机服务就绪且布局有效后仅绑定一次。stop/close 取消等待，旧视图的迟到布局回调不能启动新会话。

预览、分析和静态照片使用同一 CameraX ViewPort。RGBA 按 rowStride 逐行读取，兼容末行省略填充；先按 cropRect 裁剪，再旋转。
分辨率按预览形状及传感器方向选择比例、按目标像素量排序，保留 CameraX 支持的全部回退尺寸，不承诺每台设备固定输出 720p。

## ksdj 接入边界

公共 `VideoOcrController` 及收餐 `FoodPhotoCamera`、拍照通知 `CapturePhotoCamera`、配送 `DeliveryCamera` 改为相机底座适配层。
原有号码/条码引擎选择、确认次数、同帧组合、连续扫描门禁、作业上下文及提交逻辑保留。
推理异常先在 worker 释放失败或部分初始化的引擎，永久失败状态仅在票据仍有效的主线程回调内设置。
后台或 ROI 变化导致的旧帧错误被丢弃时，不会禁用下一会话；有效会话的真实错误继续通知业务。
本轮没有启用 SDK 高层 ScanSession 的场景指纹、局部重识别，也没有新增边缘像素判断。
收餐保留约 1080p 分析目标，公共扫描与其它入口保留约 720p 目标，识别频率沿用调用方设置。

## 日志与验证

`ScannerGeometry` 在绑定时记录实际流尺寸、视口和旋转。开启 `log.tag.ScannerCapture=DEBUG` 后，每至多两秒记录转换耗时 `convertMs` 与调用方处理耗时 `clientMs`。
日志不包含号码、识别原文或照片。`clientMs` 包含宿主推理与确认，不能当作纯模型耗时。

自动化覆盖分辨率回退、ROI 映射、会话失效、排队帧与清池交错、多次失效、视口宽高比变化、拍照单次结算及迟到资源回收。
`CameraCaptureLayoutTest` 使用实际控制器和布局监听、模拟 Android 服务与 CameraX 绑定边界，覆盖零尺寸恢复、服务延迟就绪、停止/关闭取消等待与旧布局回调失效。
`ScannerCameraGeometryTest` 仪器测试覆盖不同形状、行填充、0/90/180/270 度旋转及 JPEG 视口裁剪。
编译通过不等于真机验收；仍需验证各入口连续识别、后台恢复、上下文切换、拍照失败和长时间运行。
