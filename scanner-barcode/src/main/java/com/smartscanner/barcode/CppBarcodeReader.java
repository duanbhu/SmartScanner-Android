package com.smartscanner.barcode;

import android.annotation.SuppressLint;
import android.graphics.Bitmap;
import android.graphics.ImageFormat;
import android.graphics.Point;
import android.graphics.Rect;
import android.media.Image;
import androidx.camera.core.ImageInfo;
import androidx.camera.core.ImageProxy;
import androidx.camera.core.impl.TagBundle;
import androidx.camera.core.impl.utils.ExifData;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import zxingcpp.BarcodeReader;

/** Calls the official wrapper via its JVM API, independent of its Kotlin compiler version. */
final class CppBarcodeReader {
    private final BarcodeReader reader;

    CppBarcodeReader() {
        BarcodeReader.Options options = new BarcodeReader.Options();
        options.setTryHarder(true);
        options.setTryRotate(true);
        options.setTryInvert(true);
        options.setTryDownscale(true);
        options.setMinLineCount(2);
        options.setMaxNumberOfSymbols(1);
        options.setReturnErrors(false);
        options.setTextMode(BarcodeReader.TextMode.PLAIN);
        reader = new BarcodeReader(options);
    }

    private boolean selectFormats(boolean barcode, boolean qrcode, Set<String> allowed, boolean multiple) {
        EnumSet<BarcodeReader.Format> formats = EnumSet.noneOf(BarcodeReader.Format.class);
        if (barcode) {
            formats.addAll(EnumSet.of(
                BarcodeReader.Format.CODE_128, BarcodeReader.Format.CODE_39_STD,
                BarcodeReader.Format.CODE_93, BarcodeReader.Format.CODABAR,
                BarcodeReader.Format.ITF, BarcodeReader.Format.EAN_13,
                BarcodeReader.Format.EAN_8, BarcodeReader.Format.UPC_A,
                BarcodeReader.Format.UPC_E, BarcodeReader.Format.PDF_417,
                BarcodeReader.Format.DATA_MATRIX, BarcodeReader.Format.AZTEC));
        }
        if (qrcode) formats.add(BarcodeReader.Format.QR_CODE);
        if (!allowed.isEmpty()) {
            formats.removeIf(format -> !allowed.contains(format == BarcodeReader.Format.CODE_39_STD ? "CODE_39" : format.name())
                && !(format == BarcodeReader.Format.EAN_13 && allowed.contains("UPC_A"))
                && !(format == BarcodeReader.Format.AZTEC && allowed.contains("AZTEC")));
        }
        reader.getOptions().setFormats(formats);
        reader.getOptions().setMaxNumberOfSymbols(multiple ? 8 : 1);
        return !formats.isEmpty();
    }

    List<DecodedCode> readBitmap(Bitmap bitmap, boolean barcode, boolean qrcode, Set<String> formats, boolean multiple) {
        if (!selectFormats(barcode, qrcode, formats, multiple)) return new ArrayList<>();
        return convert(reader.read(bitmap, new Rect(), 0));
    }

    List<DecodedCode> readGray(byte[] pixels, int width, int height, boolean barcode, boolean qrcode, Set<String> formats, boolean multiple) {
        if (!selectFormats(barcode, qrcode, formats, multiple)) return new ArrayList<>();
        // JNI requires a direct buffer. The adapter owns it only for this synchronous call.
        ByteBuffer buffer = ByteBuffer.allocateDirect(pixels.length);
        buffer.put(pixels).rewind();
        try (GrayImageProxy image = new GrayImageProxy(buffer, width, height)) {
            return convert(reader.read(image));
        }
    }

    private List<DecodedCode> convert(List<BarcodeReader.Result> results) {
        List<DecodedCode> codes = new ArrayList<>();
        for (BarcodeReader.Result result : results) {
            if (result.getError() != null || result.getText() == null || result.getText().isEmpty()) continue;
            String format = result.getFormat().name();
            // Native subtypes map back to the public format names used by existing callers.
            switch (format) {
                case "CODE_39_STD": case "CODE_39_EXT": format = "CODE_39"; break;
                case "QR_CODE_MODEL_1": case "QR_CODE_MODEL_2": format = "QR_CODE"; break;
                case "AZTEC_CODE": format = "AZTEC"; break;
            }
            String text = result.getText();
            // Java ZXing's default Code 128 reader does not expose FNC1 separators.
            if ("CODE_128".equals(format) && result.getContentType() == BarcodeReader.ContentType.GS1) {
                text = text.replace("\u001d", "");
            }
            // zxing-cpp 3.x renders EAN/UPC contents as EAN-13. Match Java ZXing's UPC output.
            if ("EAN_13".equals(format) && text.length() == 13 && text.charAt(0) == '0') {
                format = "UPC_A";
                text = text.substring(1);
            } else if ("UPC_E".equals(format)) {
                text = compressUPCE(text);
            }
            // Java ZXing omits Codabar's mandatory start/stop guards by default.
            if ("CODABAR".equals(format) && text.length() >= 2
                && "ABCD".indexOf(text.charAt(0)) >= 0 && "ABCD".indexOf(text.charAt(text.length() - 1)) >= 0) {
                text = text.substring(1, text.length() - 1);
            }
            BarcodeReader.Position position = result.getPosition();
            codes.add(new DecodedCode(text, format, result.getLineCount(), new Point[] {
                position.getTopLeft(), position.getTopRight(),
                position.getBottomRight(), position.getBottomLeft()
            }));
        }
        return codes;
    }

    /** Converts the native EAN-13 representation to the canonical eight-digit UPC-E form. */
    private static String compressUPCE(String text) {
        String upca = text.length() == 13 && text.charAt(0) == '0' ? text.substring(1) : text;
        if (upca.length() != 12) throw new IllegalStateException("Invalid native UPC-E representation");
        String manufacturer = upca.substring(1, 6);
        String product = upca.substring(6, 11);
        String digits;
        if ((manufacturer.endsWith("000") || manufacturer.endsWith("100") || manufacturer.endsWith("200")) && product.startsWith("00")) {
            digits = manufacturer.substring(0, 2) + product.substring(2) + manufacturer.charAt(2);
        } else if (manufacturer.endsWith("00") && product.startsWith("000")) {
            digits = manufacturer.substring(0, 3) + product.substring(3) + "3";
        } else if (manufacturer.endsWith("0") && product.startsWith("0000")) {
            digits = manufacturer.substring(0, 4) + product.substring(4) + "4";
        } else if (product.startsWith("0000") && product.charAt(4) >= '5') {
            digits = manufacturer + product.charAt(4);
        } else {
            throw new IllegalStateException("Native UPC-E cannot be compressed");
        }
        return upca.substring(0, 1) + digits + upca.substring(11);
    }

    static final class DecodedCode {
        final String text;
        final String format;
        final int lineCount;
        final Point[] points;

        DecodedCode(String text, String format, int lineCount, Point[] points) {
            this.text = text;
            this.format = format;
            this.lineCount = lineCount;
            this.points = points;
        }
    }

    /** Exposes an already upright, tightly packed owned Y plane to the public wrapper API. */
    // ImageInfo requires these CameraX bookkeeping methods even for an owned synthetic Y frame.
    @SuppressLint("RestrictedApi")
    private static final class GrayImageProxy implements ImageProxy {
        private final int width;
        private final int height;
        private Rect crop;
        private final PlaneProxy[] planes;
        private final ImageInfo info = new ImageInfo() {
            @Override public TagBundle getTagBundle() { return TagBundle.emptyBundle(); }
            @Override public long getTimestamp() { return 0L; }
            @Override public int getRotationDegrees() { return 0; }
            @Override public void populateExifData(ExifData.Builder builder) { }
        };

        GrayImageProxy(ByteBuffer buffer, int width, int height) {
            this.width = width;
            this.height = height;
            crop = new Rect(0, 0, width, height);
            planes = new PlaneProxy[] { new PlaneProxy() {
                @Override public int getRowStride() { return width; }
                @Override public int getPixelStride() { return 1; }
                @Override public ByteBuffer getBuffer() { return buffer; }
            }};
        }

        @Override public void close() { }
        @Override public Rect getCropRect() { return new Rect(crop); }
        @Override public void setCropRect(Rect rect) { crop = rect == null ? new Rect(0, 0, width, height) : new Rect(rect); }
        @Override public int getFormat() { return ImageFormat.YUV_420_888; }
        @Override public int getWidth() { return width; }
        @Override public int getHeight() { return height; }
        @Override public PlaneProxy[] getPlanes() { return planes; }
        @Override public ImageInfo getImageInfo() { return info; }
        @Override @androidx.camera.core.ExperimentalGetImage public Image getImage() { return null; }
    }
}
