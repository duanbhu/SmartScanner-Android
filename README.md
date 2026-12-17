# SmartScanner 3.0 · Android

支持 Android API 26 及以上。号码识别可选 PP-OCRv6 Tiny（ONNX Runtime）或 ML Kit，条码识别可选 zxing-cpp 或 ML Kit。

本仓库独立维护 Android。原 SmartScanner 仓库中的 `android/` 目录已移到本仓库根目录。更新本地路径或 CI 时，直接在本仓库执行 Gradle。两个平台各自维护版本、模型和回归数据。[iOS SDK](https://github.com/duanbhu/SmartScanner/tree/codex/ios-only) 仍在原仓库。

## 构建和验证

使用 JDK 17 和 Android SDK 35。设置 `ANDROID_HOME`，或在本地 `local.properties` 中配置 `sdk.dir`。

```sh
./gradlew :scanner-core:test :scanner-capture:testDebugUnitTest
./gradlew :sample-kotlin:assembleDebug :sample-java:assembleDebug
./gradlew publishAllPublicationsToDistributionRepository
```

最后一条命令将 Maven 产物写入本地 `build/repository`。模块组名为 `com.smartscanner`。见 [3.0 接入与迁移说明](docs/migration-v3.md)、[相机采集](docs/android-camera-capture.md) 和 [条码调优](docs/android-barcode-tuning.md)。

## 运行示例

Kotlin Demo 支持六种场景，默认使用 PP-OCRv6 和 ML Kit 条码。Java Demo 演示手机号或虚拟号识别。使用 `./gradlew :sample-kotlin:assembleDebug -PsmartscannerCodeOnly=true` 构建纯扫码版本。

混扫时全屏读码，红线附近识别号码。Kotlin Demo 在缓存目录轮换保存两份 `pair-detail-*.jsonl`，合计最多 300 条，包含明文号码和条码。SDK 默认关闭此诊断回调。
