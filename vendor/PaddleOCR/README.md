Adapted from PaddleOCR commit dab3fe35379033fdcb2d0e9572fac0b36c9a9ebf,
`deploy/ppocr-android/ppocr-sdk`. See LICENSE and `scanner-onnx/src/main/assets/ThirdPartyNotices.txt`.
PP-OCRv6 Tiny weights and inference YAML are bundled in the scanner-onnx module.
`scanner-onnx/src/main/assets/model-manifest.json` records their SHA-256 hashes.
Changes include verified atomic model installation, CPU session ownership and continuous camera adapters.
