# Android 条码调优

Android 的 `barcode`、`qrcode` 默认一帧成功返回，仍保留同目标去重；调用方可按类型设置更高确认次数。OCR 的默认 3 次、最少 2 次及高分直出规则保持原状。隐私面单联合识别继续等待号码与条码同时具备，条码单帧不会绕过号码条件。

## 解码与采集

`scanner-barcode` 固定依赖官方 Android AAR `io.github.zxing-cpp:android:3.1.1`，公开引擎选项仍是 `BarcodeEngine.ZXING_CPP`。模块通过 Java 适配层调用官方 JVM API，使用项目现有 Kotlin 2.1 和 CameraX 1.4.2 运行时。官方 AAR 的 Kotlin 2.3 元数据不进入调用方 Kotlin 编译接口。Java ZXing 依赖仅保留在测试包中用于生成样本。

- 每帧以原始分辨率调用原生解码器一次，内部允许旋转、反色和降采样搜索，二值化使用 LocalAverage。启用码制延续已有 Code 128、Code 39、Code 93、Codabar、ITF、EAN-13、EAN-8、UPC-A、UPC-E、PDF417、Data Matrix、Aztec 和按需 QR Code。
- `minLineCount=2` 要求一维码在同一帧内至少两条扫描线支持同一内容，`returnErrors=false` 排除解码错误结果。它降低单线误读风险，不能保证损坏条码绝不误读，也不等于冲突候选一律拒绝。
- 单号场景请求多码检测。混扫按内容去重并结合号码位置排除无关条码。
- 文本采用 Plain 输出，保留既有码制名称和 Codabar 去起止符行为。EAN-13 前导零按原 Java 行为转为 UPC-A；UPC-E 将原生展开内容转为标准八位压缩形式，非标准等价 UPC-E 编码可能归一化为另一组等价八位内容。
- Bitmap 直接交给原生封装处理。正向灰度帧通过一次直通缓冲区复制适配官方 ImageProxy API，不生成 Bitmap。适配层只在同步调用期间持有缓冲区，不缓存上一次条码或相机帧。
- 本帧未解出有效结果时继续扫描新帧。单帧在途、最新帧优先、热状态降频及同目标去重仍由 ScanSession 管理。原生解码为同步调用，耗时通过日志测量。
- AAR 包含 arm64-v8a、armeabi-v7a、x86_64 和 x86 原生库。Demo Debug 打包 arm64-v8a／x86_64，Release 打包 arm64-v8a；宿主的 ABI 过滤决定最终包体。升级依赖时需复核 ELF 段对齐、APK 对齐与混淆后的原生调用。

`ScannerView` 使用的相机控制器仅在纯条码模式请求约 1920×1080，按预览比例排序并保留所有设备回退尺寸，实际分辨率由 CameraX 协商；OCR 模式保持原来的分辨率配置。纯条码模式可点击预览发起 AF／AE，三秒后恢复默认控制，不循环触发对焦或自动拉焦变倍。默认保留相机自身连续自动对焦。

纯条码／二维码 + ZXing 且不要求 ROI 快照时，分析流使用 YUV，直接复制 Y 平面；按 rowStride、pixelStride、缓冲区起始位置和视口裁剪处理，再旋转为正向灰度图。复制完立即释放相机帧，后续解码与场景指纹不生成大图 Bitmap。需要 ROI 快照、选择 ML Kit、包含任意号码识别类型时，保留原有 RGBA／Bitmap 路径。配置切换会取消旧确认代次并重新绑定相机格式，旧 Y 帧不会进入 OCR。自动拍照仍使用独立 ImageCapture，不受灰度分析影响。

## 数值日志

`ScanSession.performanceListener` 不依赖任何条码实现，ZXing 通过可选的 `BarcodeDecodeDiagnostics` 接口补充数值指标。Kotlin Demo 使用 `SmartScannerBarcode` 每秒记录；生成结果的那帧立即记录。指标不含解码文本或图像。

- `barcodeWidth/Height`：实际传入解码器的图像尺寸。
- `barcodeDirectY`：1 表示 Y 平面直读，0 表示原 Bitmap 路径；直读时 `barcodeGrayMs=0`，Y 拷贝和旋转耗时计入 `frameConversionMs`。
- `frameConversionMs`：相机帧裁剪、旋转、Bitmap 转换耗时。
- `barcodeGrayMs`：0，图像处理计入原生调用；`barcodeDecodeMs`：缓冲区适配与原生解码合计耗时；`barcodeTotalMs`：完整后端调用耗时。
- `barcodePath`：5 表示 zxing-cpp 原生解码，`barcodeAttempts=1` 表示一次原生调用，内部搜索次数未单独统计。
- `barcodeNative=1`、`barcodeMinLineCount=2`、`barcodeLineCount` 记录原生引擎标记、配置门槛和本次结果的支持扫描线数。二维码不以此门槛确认。
- `barcodeBudgetDeferred`、`barcodeBudgetEscape` 保留日志字段，当前为 0。
- `barcodeDecoded`、`barcodeCandidates`：后端是否解码成功、结果数量。
- `barcodeFormatCode`：沿用原 Java ZXing 的稳定诊断编号，0 AZTEC、1 CODABAR、2 CODE_39、3 CODE_93、4 CODE_128、5 DATA_MATRIX、6 EAN_8、7 EAN_13、8 ITF、10 PDF_417、11 QR_CODE、14 UPC_A、15 UPC_E；未解码时为 -1。
- `barcodePayloadLength`：结果字符数，既不记录内容也不用于筛选业务号码。
- `barcodePointCount`、`barcodePointLeft/Top/Right/Bottom`：原生结果四角在正向原图中的数量及外接坐标；坐标由官方解码器还原，不作为额外的结果拦截条件。
- `eventCreated`：是否形成可交付事件；`deliveryStateCode`：0 扫描或其他条件、1 等待确认、2 事件待回调、3 同目标重复抑制、4 已交付。
- `frameLatencyMs`：采集到确认处理的耗时；`voteMax`：当前最大票数。单帧成功通常显示 `eventCreated=1`、`deliveryStateCode=2`，随后由结果监听器交付。
- `frameID`：当前会话帧序号；结果监听器返回后再单独记录 `callbackDelivered=1`、`deliveryStateCode=4`、`frameToCallbackMs`，可对应同帧的解码指标，区分“生成事件”和“完成回调”。

`SmartScannerCamera` 在每次相机绑定的首帧记录实际流尺寸、视口裁剪尺寸、旋转角及是否纯条码模式。它比请求的 1080p 更能反映设备实际输入。

部分 vivo 系统关闭应用 logcat；Kotlin Demo 还会在后台写入应用缓存 `barcode-performance.log`，最多保留 300 条数值记录，可通过 `adb shell run-as com.smartscanner.sample.kotlin cat cache/barcode-performance.log` 提取。此数值日志不保存号码、条码文本或图像。混扫示例另有包含明文候选的 `pair-detail-*.jsonl`，详见仓库首页。

## 验证

核心单测覆盖一帧交付、去重、下一目标立即交付、调用方指定两帧及隐私面单联合约束。`LuminanceFrameTest` 覆盖带 padding／pixelStride／非零 position 的 Y 平面、四种旋转、裁剪、相机缓冲区复用和 ROI 场景指纹。

原生解码在 Android 真机运行。`CppBarcodeRegressionTest` 覆盖既有码制的载荷与码制名称、Bitmap／灰度输入一致性、四种方向、反色二维码、细密与全屏偏边条码、换目标、空白与格式限制，并支持通过 instrumentation 参数传入本地实际面单和预期内容文件。实际面单及其内容不写入仓库。`LuminanceBarcodeTest` 覆盖直读单帧回调、混合模式隔离、旧帧失效及 1080p 耗时；`SelectableBackendsTest` 覆盖 Bitmap、回调和隐私面单联合识别。

样本回归与相机现场验收分别记录。速度对比需在同一设备、相同输入上比较首个正确回调的中位数／P95、漏读和错回调数量；只测成功帧解码耗时不能代表业务识别速度。

如果 `barcodeDecoded=0`，检查实际分辨率、对焦及原生解码耗时；如果 `barcodeDecoded=1`、`deliveryStateCode=3`，属于同目标去重；如果产生事件却没有业务响应，继续检查结果监听器与页面后续处理。不要用降低 OCR 置信度阈值修复条码解码失败。
