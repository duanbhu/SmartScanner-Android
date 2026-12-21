# SmartScanner 3.0 · Android 迁移

Android API 26 及以上。开启 `requiresOrderNumber` 后，解码器请求多个候选。 按场景分别选择 OCR 和条码引擎。

| 场景 | Kotlin | 业务回调 |
| --- | --- | --- |
| 仅单号 | `ORDER_NUMBER` | 单号通过校验 |
| 单号＋普通号或隐私号 | `ORDER_AND_CONTACT` | 同单单号和任一种号码齐全 |
| 单号＋普通号、隐私号或可选虚拟号 | `ORDER_AND_CONTACT_WITH_OPTIONAL_VIRTUAL` | 同单单号和任一种启用的号码齐全 |
| 普通号或隐私号 | `CONTACT` | 任一种号码确认 |
| 普通号或虚拟转接号 | `PHONE_OR_VIRTUAL` | 任一种号码确认 |
| 条码或二维码 | `CODE` | 任一种码成功解码 |

纯运单和手机号或虚拟号的默认最小识别间隔为 80 ms，其他场景为 200 ms。显式设置 `recognitionIntervalMs` 可以覆盖默认值。实际识别频率受推理耗时和设备热状态影响。

手机号或虚拟号场景按排版区分同列相邻号码，完整转接号优先，备用号降级。多号码或模糊帧需要多帧确认。PP-OCR 每帧最多补读一行，补读须保留主号及分机原有数字顺序。

## 混扫与确认

条码扫描全屏预览，OCR 只处理指定区域。可按业务设置 `barcodeFormats` 和 `orderNumberPattern`，正则匹配整个单号。纯运单默认过滤不足 6 个字符的条码，显式设置的正则优先。混扫默认不限制单号长度。相同内容的多个码每帧只计一次，保留所有位置。条码与号码分别累计证据，回调前须在同一帧内确认唯一匹配。多个单号都能匹配时等待下一帧。换单清除关联。

直接向 `ScanCore` 提交混扫结果时，两个字段都要提供同一坐标系中的有效位置框。条码在号码框上方时，纵坐标可为负。横向重叠至少达到较窄框的四分之一，纵向间隔最多为较宽框宽度的两倍。相邻且对齐的两张面单仍有误配风险，取景时尽量只保留一张。

条码默认首帧确认。PP-OCR 的清晰候选可按置信度直接确认。使用 `phoneLineBreaks` 与 `extensionLineBreaks` 分别启用手机号和分机换行。隐私号按单行处理。虚拟号结果提供 `virtualMainNumber` 和 `extensionNumber`。静态图片只分析一次，成功时 `confirmationCount` 为 1，`confirmationMethod` 为 `singleImage`。

## 接入

所用 Maven 模块统一为 `3.0.0`。内嵌预览使用 `scanner-ui`，使用自定义 UI 可直接依赖 `scanner-camera`，自有拍照页面可单独引入 `scanner-capture`。识别后端按需选 `scanner-onnx`、`scanner-google`、`scanner-barcode` 或 `scanner-barcode-mlkit`。仅扫码页面只需引入相机/UI 与选定条码模块。

```kotlin
val config = ScanScenario.ORDER_AND_CONTACT_WITH_OPTIONAL_VIRTUAL.configuration(
    ocr = OcrEngine.PPOCR,
    barcode = BarcodeEngine.MLKIT,
    allowVirtual = true
).apply {
    phoneLineBreaks = true
    extensionLineBreaks = true
}
session.configure(config)
session.resultListener = ScanResultListener { result ->
    // 订阅整单结果。
}
```

弹窗用 `registerForActivityResult(ScanContract())`，启动时传入同一份配置。处理 `ScanOutcome.Success`、`Failure`、`Cancelled`。Activity 采用单次模式。内嵌 `ScannerView` 的 `setScanRegion` 设置号码框。单次和连续模式均支持，`statusListener` 可提示缺少哪个字段。静态图片在后台调用 `recognizeImage(context, bitmap, config)`。所选的模块缺失时返回明确错误。旧三参数 `configure` 迁移为上述单参数入口；`ONNX/GOOGLE` 改为 `OcrEngine.PPOCR/MLKIT`，`ZXING` 改为 `BarcodeEngine.ZXING_CPP`，引擎枚举从 `com.smartscanner.core` 导入。

## 验收与性能

按同设备、同引擎、同样本记录旧版与新版。按单号、普通号、隐私号、虚拟号、条码或二维码以及混扫统计正确率、漏读率、错配数和 P50/P95。超时样本计入漏读，整单耗时从目标进入取景区域到完整业务回调。至少覆盖同号换单、换行缺字、多码同框、低置信度、分隔符漏读、暂停重入和照片失败。

`parallelRecognition` 可用于对照串行与受限并行。两路同帧结果合并后才进入确认，设备热状态升高时使用串行。局部重试和相机帧的寿命仍受原会话上限限制。分别记录排队、转换、识别、确认、照片及回调耗时。建议先用 30 分钟连续运行比较开始与结束阶段的耗时和内存趋势，清晰单行号码 P95 增幅目标为 10% 以内。
