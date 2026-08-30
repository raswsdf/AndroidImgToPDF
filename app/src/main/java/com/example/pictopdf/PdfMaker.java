package com.example.pictopdf;

import android.content.ContentResolver;
import android.content.Context;
import android.graphics.*;
import android.graphics.pdf.PdfDocument;
import android.net.Uri;
import android.util.Log;

import androidx.exifinterface.media.ExifInterface;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.List;

public class PdfMaker {

    private static final float MM_PER_INCH = 25.4f;
    private static final float PDF_POINTS_PER_INCH = 72f;

    // A4·프레젠테이션 600 DPI 허용과 과도한 사용자 크기 차단 기준
    public static final long MAX_RENDER_PIXELS = 40_000_000L;
    private static final long MEMORY_FIXED_OVERHEAD_BYTES = 16L * 1024L * 1024L;
    private static final int PROCESSING_BYTES_PER_PIXEL = 4;
    private static final int ROTATION_EXTRA_BYTES_PER_PIXEL = 2;
    private static final int SAFE_AVAILABLE_HEAP_PERCENT = 60;

    public enum PageOrientation {
        AUTO,
        PORTRAIT,
        LANDSCAPE
    }

    public static final class Settings {
        public final float pageWidthMm;
        public final float pageHeightMm;
        public final int dpi;
        public final PageOrientation orientation;

        // 양수 페이지 크기와 DPI 검증을 포함한 설정 생성
        public Settings(float pageWidthMm, float pageHeightMm, int dpi, PageOrientation orientation) {
            if (pageWidthMm <= 0f || pageHeightMm <= 0f) {
                throw new IllegalArgumentException("Page size must be positive");
            }
            if (dpi <= 0) {
                throw new IllegalArgumentException("DPI must be positive");
            }
            this.pageWidthMm = pageWidthMm;
            this.pageHeightMm = pageHeightMm;
            this.dpi = dpi;
            this.orientation = orientation == null ? PageOrientation.AUTO : orientation;
        }

        // A4 규격 설정 생성
        public static Settings a4(PageOrientation orientation, int dpi) {
            return new Settings(210f, 297f, dpi, orientation);
        }

        // PowerPoint 와이드 16대9 규격 설정 생성
        public static Settings presentation16By9(PageOrientation orientation, int dpi) {
            return new Settings(338.66666f, 190.5f, dpi, orientation);
        }

        // 밀리미터 너비의 DPI 기준 픽셀 변환
        public int pageWidthPixels() {
            return Math.max(1, Math.round(pageWidthMm / MM_PER_INCH * dpi));
        }

        // 밀리미터 높이의 DPI 기준 픽셀 변환
        public int pageHeightPixels() {
            return Math.max(1, Math.round(pageHeightMm / MM_PER_INCH * dpi));
        }

        // 메모리 상한 검사용 전체 페이지 픽셀 수 계산
        public long estimatedRenderPixels() {
            return (long) pageWidthPixels() * pageHeightPixels();
        }
    }

    public enum ProgressStage {
        PROCESSING_IMAGES,
        WRITING_FILE
    }

    public interface ProgressCallback {
        // 이미지 처리와 파일 작성 단계 진행 통지
        void onProgress(ProgressStage stage, int done, int total);
    }

    public static final class InsufficientMemoryException extends IOException {
        // 안전 메모리 예산 초과 예외 생성
        InsufficientMemoryException() {
            super("Insufficient memory for the selected PDF settings");
        }
    }

    public static class Size {
        public final int w, h;
        // 픽셀 너비와 높이 보관
        public Size(int w, int h) { this.w = w; this.h = h; }
    }

    // 모든 이미지 페이지 처리 후 단일 PDF 스트림 기록
    public static void imagesToSinglePdf(
            Context context,
            List<Uri> imageUris,
            OutputStream out,
            Settings settings,
            ProgressCallback cb
    ) throws IOException {

        if (imageUris == null || imageUris.isEmpty()) {
            throw new IllegalArgumentException("imageUris is empty");
        }
        if (settings == null) {
            throw new IllegalArgumentException("settings is null");
        }
        if (settings.estimatedRenderPixels() > MAX_RENDER_PIXELS) {
            throw new IllegalArgumentException("Page size and DPI are too large");
        }

        ContentResolver resolver = context.getContentResolver();

        PdfDocument pdf = new PdfDocument();
        try {
            int totalImages = imageUris.size();
            Size firstDisp = readDisplaySize(resolver, imageUris.get(0));
            Size fixedPage = resolvePagePoints(settings, firstDisp);
            Size decodeTarget = resolveDecodePixels(settings, fixedPage);

            for (int i = 0; i < imageUris.size(); i++) {
                Uri uri = imageUris.get(i);

                Size page = fixedPage; // 문서 전체의 첫 이미지 기준 방향 고정
                Log.d("PDF", "fixedPage=" + fixedPage.w + " x " + fixedPage.h
                        + " points, decodeTarget=" + decodeTarget.w + " x " + decodeTarget.h
                        + ", dpi=" + settings.dpi);

                Bitmap bmp = decodeBitmapUpTo(resolver, uri, decodeTarget.w, decodeTarget.h);
                try {
                    bmp = rotateBitmapIfNeeded(resolver, uri, bmp);

                    PdfDocument.PageInfo pageInfo =
                            new PdfDocument.PageInfo.Builder(page.w, page.h, i + 1).create();
                    PdfDocument.Page p = pdf.startPage(pageInfo);
                    try {
                        drawFitCenterWhite(p.getCanvas(), bmp, page.w, page.h);
                    } finally {
                        pdf.finishPage(p);
                    }
                } finally {
                    if (!bmp.isRecycled()) bmp.recycle();
                }

                if (cb != null) {
                    cb.onProgress(ProgressStage.PROCESSING_IMAGES, i + 1, totalImages);
                }
            }
            if (cb != null) {
                cb.onProgress(ProgressStage.WRITING_FILE, totalImages, totalImages);
            }
            pdf.writeTo(out);
        } finally {
            pdf.close();
        }
    }

    // 자동 방향에서 첫 이미지 비율을 사용하는 PDF 포인트 크기 결정
    private static Size resolvePagePoints(Settings settings, Size firstDisplaySize) {
        int width = Math.max(1, Math.round(settings.pageWidthMm / MM_PER_INCH * PDF_POINTS_PER_INCH));
        int height = Math.max(1, Math.round(settings.pageHeightMm / MM_PER_INCH * PDF_POINTS_PER_INCH));

        boolean landscape;
        switch (settings.orientation) {
            case PORTRAIT:
                landscape = false;
                break;
            case LANDSCAPE:
                landscape = true;
                break;
            case AUTO:
            default:
                landscape = firstDisplaySize.w >= firstDisplaySize.h;
                break;
        }

        int shortSide = Math.min(width, height);
        int longSide = Math.max(width, height);
        return landscape ? new Size(longSide, shortSide) : new Size(shortSide, longSide);
    }

    // 페이지 방향과 DPI 기준 이미지 디코딩 목표 크기 결정
    private static Size resolveDecodePixels(Settings settings, Size pagePoints) {
        int width = Math.max(1, Math.round(settings.pageWidthMm / MM_PER_INCH * settings.dpi));
        int height = Math.max(1, Math.round(settings.pageHeightMm / MM_PER_INCH * settings.dpi));

        int shortSide = Math.min(width, height);
        int longSide = Math.max(width, height);
        return pagePoints.w >= pagePoints.h
                ? new Size(longSide, shortSide)
                : new Size(shortSide, longSide);
    }

    // 픽셀 길이의 DPI 기준 밀리미터 변환
    static double pixelsToMillimeters(double pixels, int dpi) {
        if (dpi <= 0) throw new IllegalArgumentException("DPI must be positive");
        return pixels / dpi * MM_PER_INCH;
    }

    // EXIF 90도 회전을 반영한 디코딩 없는 표시 크기 판독
    private static Size readDisplaySize(ContentResolver resolver, Uri uri) throws IOException {
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inJustDecodeBounds = true;

        try (InputStream is = resolver.openInputStream(uri)) {
            if (is == null) throw new IOException("openInputStream failed: " + uri);
            BitmapFactory.decodeStream(is, null, opts);
        }

        int w = opts.outWidth;
        int h = opts.outHeight;
        if (w <= 0 || h <= 0) throw new IOException("Invalid image size: " + uri);

        int orientation = readExifOrientation(resolver, uri);
        boolean rotated90 = (orientation == ExifInterface.ORIENTATION_ROTATE_90
                || orientation == ExifInterface.ORIENTATION_ROTATE_270);

        if (rotated90) {
            int tmp = w; w = h; h = tmp;
        }
        return new Size(w, h);
    }

    // 읽기 가능한 이미지 중 픽셀 면적 최대 크기 탐색
    public static Size findLargestDisplaySize(Context context, List<Uri> imageUris) throws IOException {
        if (imageUris == null || imageUris.isEmpty()) {
            throw new IllegalArgumentException("imageUris is empty");
        }

        ContentResolver resolver = context.getContentResolver();
        Size largest = null;
        long largestArea = -1L;
        IOException lastError = null;

        for (Uri uri : imageUris) {
            try {
                Size size = readDisplaySize(resolver, uri);
                long area = (long) size.w * size.h;
                if (area > largestArea) {
                    largest = size;
                    largestArea = area;
                }
            } catch (IOException e) {
                lastError = e;
            }
        }

        if (largest != null) return largest;
        if (lastError != null) throw lastError;
        throw new IOException("Unable to read image size");
    }

    // 판독 실패 시 미정 방향을 반환하는 EXIF 방향 확인
    private static int readExifOrientation(ContentResolver resolver, Uri uri) {
        try (InputStream is = resolver.openInputStream(uri)) {
            if (is == null) return ExifInterface.ORIENTATION_UNDEFINED;
            ExifInterface exif = new ExifInterface(is);
            return exif.getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL
            );
        } catch (Exception e) {
            return ExifInterface.ORIENTATION_UNDEFINED;
        }
    }

    // 페이지 목표 크기와 메모리 예산을 적용한 샘플링 디코딩
    private static Bitmap decodeBitmapUpTo(ContentResolver resolver, Uri uri, int targetW, int targetH) throws IOException {
        BitmapFactory.Options b = new BitmapFactory.Options();
        b.inJustDecodeBounds = true;

        try (InputStream is = resolver.openInputStream(uri)) {
            if (is == null) throw new IOException("openInputStream failed: " + uri);
            BitmapFactory.decodeStream(is, null, b);
        }

        int srcW = b.outWidth, srcH = b.outHeight;
        if (srcW <= 0 || srcH <= 0) throw new IOException("Invalid decode bounds: " + uri);

        int orientation = readExifOrientation(resolver, uri);
        boolean rotated90 = orientation == ExifInterface.ORIENTATION_ROTATE_90
                || orientation == ExifInterface.ORIENTATION_ROTATE_270;
        int decodeTargetW = rotated90 ? targetH : targetW;
        int decodeTargetH = rotated90 ? targetW : targetH;

        int inSample = calcInSampleSize(srcW, srcH, decodeTargetW, decodeTargetH);
        Log.d("PDF", "inSample=" + inSample + " target=" + targetW + "x" + targetH + " src=" + srcW + "x" + srcH);

        ensureDecodeMemoryAvailable(
                srcW,
                srcH,
                inSample,
                orientation == ExifInterface.ORIENTATION_ROTATE_90
                        || orientation == ExifInterface.ORIENTATION_ROTATE_180
                        || orientation == ExifInterface.ORIENTATION_ROTATE_270
        );

        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = false;
        o.inSampleSize = inSample;
        o.inPreferredConfig = Bitmap.Config.RGB_565;

        try (InputStream is2 = resolver.openInputStream(uri)) {
            if (is2 == null) throw new IOException("openInputStream failed: " + uri);
            Bitmap bmp = BitmapFactory.decodeStream(is2, null, o);
            if (bmp == null) throw new IOException("Bitmap decode failed: " + uri);
            return bmp;
        }
    }

    // 목표 표시 크기 이하로 내려가지 않는 2의 거듭제곱 샘플 계산
    static int calcInSampleSize(int srcW, int srcH, int reqW, int reqH) {
        if (srcW <= 0 || srcH <= 0 || reqW <= 0 || reqH <= 0) return 1;

        double fitScale = Math.min(reqW / (double) srcW, reqH / (double) srcH);
        if (fitScale >= 1.0) return 1;

        int fittedW = Math.max(1, (int) Math.ceil(srcW * fitScale));
        int fittedH = Math.max(1, (int) Math.ceil(srcH * fitScale));
        int inSample = 1;
        while (srcW / (inSample * 2) >= fittedW
                && srcH / (inSample * 2) >= fittedH) {
            inSample *= 2;
        }
        return inSample;
    }

    // 현재 사용 가능 힙의 60퍼센트 기준 디코딩 허용 검사
    private static void ensureDecodeMemoryAvailable(
            int srcW,
            int srcH,
            int inSample,
            boolean createsRotatedCopy
    ) throws InsufficientMemoryException {
        long estimatedBytes = estimateDecodeWorkingMemoryBytes(
                srcW,
                srcH,
                inSample,
                createsRotatedCopy
        );
        Runtime runtime = Runtime.getRuntime();
        long usedHeapBytes = runtime.totalMemory() - runtime.freeMemory();
        if (exceedsSafeMemoryBudget(estimatedBytes, runtime.maxMemory(), usedHeapBytes)) {
            throw new InsufficientMemoryException();
        }
    }

    // 회전 복사본과 고정 여유분을 포함한 작업 메모리 추정
    static long estimateDecodeWorkingMemoryBytes(
            int srcW,
            int srcH,
            int inSample,
            boolean createsRotatedCopy
    ) {
        if (srcW <= 0 || srcH <= 0) return Long.MAX_VALUE;
        int safeSample = Math.max(1, inSample);
        long decodedW = (srcW + (long) safeSample - 1L) / safeSample;
        long decodedH = (srcH + (long) safeSample - 1L) / safeSample;
        long decodedPixels = saturatedMultiply(decodedW, decodedH);
        int bytesPerPixel = PROCESSING_BYTES_PER_PIXEL
                + (createsRotatedCopy ? ROTATION_EXTRA_BYTES_PER_PIXEL : 0);
        return saturatedAdd(
                saturatedMultiply(decodedPixels, bytesPerPixel),
                MEMORY_FIXED_OVERHEAD_BYTES
        );
    }

    // 현재 남은 힙 기준 안전 예산 초과 여부 판정
    static boolean exceedsSafeMemoryBudget(
            long estimatedBytes,
            long maxHeapBytes,
            long usedHeapBytes
    ) {
        if (estimatedBytes < 0L || maxHeapBytes <= 0L) return true;
        long availableHeapBytes = Math.max(0L, maxHeapBytes - Math.max(0L, usedHeapBytes));
        long safeBudgetBytes = availableHeapBytes / 100L * SAFE_AVAILABLE_HEAP_PERCENT;
        return estimatedBytes > safeBudgetBytes;
    }

    // long 오버플로 시 최댓값 반환 곱셈
    private static long saturatedMultiply(long left, long right) {
        if (left < 0L || right < 0L) return Long.MAX_VALUE;
        if (left == 0L || right == 0L) return 0L;
        if (left > Long.MAX_VALUE / right) return Long.MAX_VALUE;
        return left * right;
    }

    // long 오버플로 시 최댓값 반환 덧셈
    private static long saturatedAdd(long left, long right) {
        if (left < 0L || right < 0L || left > Long.MAX_VALUE - right) {
            return Long.MAX_VALUE;
        }
        return left + right;
    }

    // 90·180·270도 EXIF 방향의 비트맵 회전 적용
    private static Bitmap rotateBitmapIfNeeded(ContentResolver resolver, Uri uri, Bitmap bmp) {
        int orientation = readExifOrientation(resolver, uri);

        Matrix m = new Matrix();
        switch (orientation) {
            case ExifInterface.ORIENTATION_ROTATE_90:  m.postRotate(90f); break;
            case ExifInterface.ORIENTATION_ROTATE_180: m.postRotate(180f); break;
            case ExifInterface.ORIENTATION_ROTATE_270: m.postRotate(270f); break;
            default:
                return bmp;
        }

        Bitmap out = Bitmap.createBitmap(bmp, 0, 0, bmp.getWidth(), bmp.getHeight(), m, true);
        if (out != bmp) bmp.recycle();
        return out;
    }

    // 흰 배경과 잘림 없는 비율 유지 중앙 배치
    private static void drawFitCenterWhite(Canvas canvas, Bitmap bmp, int pageW, int pageH) {
        canvas.drawColor(Color.WHITE);

        float scale = Math.min(pageW / (float) bmp.getWidth(), pageH / (float) bmp.getHeight());
        float drawW = bmp.getWidth() * scale;
        float drawH = bmp.getHeight() * scale;

        float left = (pageW - drawW) / 2f;
        float top  = (pageH - drawH) / 2f;

        RectF dst = new RectF(left, top, left + drawW, top + drawH);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setFilterBitmap(scale < 1.0f);
        paint.setDither(true);
        canvas.drawBitmap(bmp, null, dst, paint);
    }
}
