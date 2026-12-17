package com.smartscanner.barcode;

import android.graphics.Bitmap;
import android.graphics.Point;
import com.smartscanner.core.Box;
import com.smartscanner.core.LuminanceFrame;
import com.smartscanner.core.ScanCandidate;
import com.smartscanner.core.ScanKind;
import com.smartscanner.engine.BarcodeDecodeDiagnostics;
import com.smartscanner.engine.BarcodeRecognitionBackend;
import com.smartscanner.engine.LuminanceBarcodeBackend;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Worker-owned zxing-cpp reader. No input images or previous payloads are retained. */
public final class BarcodeDecoder implements BarcodeRecognitionBackend, BarcodeDecodeDiagnostics, LuminanceBarcodeBackend {
    private final CppBarcodeReader reader = new CppBarcodeReader();
    private Map<String, Double> lastDecodeMetrics = Collections.emptyMap();

    // Existing numeric log codes stay stable across the decoder migration.
    private static int formatCode(String format) {
        switch (format) {
            case "AZTEC": return 0;
            case "CODABAR": return 1;
            case "CODE_39": return 2;
            case "CODE_93": return 3;
            case "CODE_128": return 4;
            case "DATA_MATRIX": return 5;
            case "EAN_8": return 6;
            case "EAN_13": return 7;
            case "ITF": return 8;
            case "PDF_417": return 10;
            case "QR_CODE": return 11;
            case "UPC_A": return 14;
            case "UPC_E": return 15;
            default: return -1;
        }
    }

    @Override public Map<String, Double> getLastDecodeMetrics() { return lastDecodeMetrics; }

    @Override public List<ScanCandidate> decodeCodes(Bitmap bitmap, Set<? extends ScanKind> kinds, Set<String> formats, boolean multiple) {
        if (!enabled(kinds)) return Collections.emptyList();
        long started = System.nanoTime();
        List<CppBarcodeReader.DecodedCode> codes = reader.readBitmap(
            bitmap, kinds.contains(ScanKind.barcode), kinds.contains(ScanKind.qrcode), formats, multiple);
        return finish(codes, bitmap.getWidth(), bitmap.getHeight(), false, started);
    }

    @Override public List<ScanCandidate> decodeLuminance(LuminanceFrame image, Set<? extends ScanKind> kinds, Set<String> formats, boolean multiple) {
        if (!enabled(kinds)) return Collections.emptyList();
        long started = System.nanoTime();
        List<CppBarcodeReader.DecodedCode> codes = reader.readGray(image.getPixels(), image.getWidth(), image.getHeight(),
            kinds.contains(ScanKind.barcode), kinds.contains(ScanKind.qrcode), formats, multiple);
        return finish(codes, image.getWidth(), image.getHeight(), true, started);
    }

    private boolean enabled(Set<? extends ScanKind> kinds) {
        lastDecodeMetrics = Collections.emptyMap();
        return kinds.contains(ScanKind.barcode) || kinds.contains(ScanKind.qrcode);
    }

    private List<ScanCandidate> finish(List<CppBarcodeReader.DecodedCode> codes, int width, int height, boolean directY, long started) {
        CppBarcodeReader.DecodedCode first = codes.isEmpty() ? null : codes.get(0);
        Point[] points = first == null ? new Point[0] : first.points;
        double left = width, top = height, right = 0, bottom = 0;
        for (Point point : points) {
            left = Math.min(left, point.x);
            top = Math.min(top, point.y);
            right = Math.max(right, point.x);
            bottom = Math.max(bottom, point.y);
        }
        Map<String, Double> metrics = new LinkedHashMap<>();
        metrics.put("barcodeWidth", (double) width);
        metrics.put("barcodeHeight", (double) height);
        metrics.put("barcodeGrayMs", 0.0);
        metrics.put("barcodeDirectY", directY ? 1.0 : 0.0);
        metrics.put("barcodeDecodeMs", (System.nanoTime() - started) / 1_000_000.0);
        metrics.put("barcodePath", 5.0);
        metrics.put("barcodeAttempts", 1.0);
        metrics.put("barcodeDecoded", codes.isEmpty() ? 0.0 : 1.0);
        metrics.put("barcodeBudgetDeferred", 0.0);
        metrics.put("barcodeBudgetEscape", 0.0);
        metrics.put("barcodeNative", 1.0);
        metrics.put("barcodeMinLineCount", 2.0);
        metrics.put("barcodeLineCount", first == null ? 0.0 : (double) first.lineCount);
        metrics.put("barcodeFormatCode", first == null ? -1.0 : (double) formatCode(first.format));
        metrics.put("barcodePayloadLength", first == null ? 0.0 : (double) first.text.length());
        metrics.put("barcodePointCount", (double) points.length);
        metrics.put("barcodePointLeft", points.length == 0 ? 0.0 : left);
        metrics.put("barcodePointTop", points.length == 0 ? 0.0 : top);
        metrics.put("barcodePointRight", right);
        metrics.put("barcodePointBottom", bottom);
        lastDecodeMetrics = Collections.unmodifiableMap(metrics);
        List<ScanCandidate> candidates = new ArrayList<>();
        for (CppBarcodeReader.DecodedCode code : codes) {
            candidates.add(new ScanCandidate("QR_CODE".equals(code.format) ? ScanKind.qrcode : ScanKind.barcode,
                code.text, 1.0, false, bounds(code.points, width, height), code.format));
        }
        return candidates;
    }

    private static Box bounds(Point[] points, int width, int height) {
        if (points.length == 0) return new Box();
        int left = width, top = height, right = 0, bottom = 0;
        for (Point point : points) {
            left = Math.min(left, point.x);
            top = Math.min(top, point.y);
            right = Math.max(right, point.x);
            bottom = Math.max(bottom, point.y);
        }
        // Some 1D results describe a single scanline.
        return new Box(left, top, Math.max(1, right-left), Math.max(1, bottom-top));
    }

    @Override public void close() { lastDecodeMetrics = Collections.emptyMap(); }
}
