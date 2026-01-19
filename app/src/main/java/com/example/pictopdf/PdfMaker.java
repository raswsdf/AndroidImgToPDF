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

    // 300 dpi
    private static final int A4_W = 2480;
    private static final int A4_H = 3508;

    public interface ProgressCallback {
        void onProgress(int done, int total); // done: 1..total
    }

    public static class Size {
        public final int w, h;
        public Size(int w, int h) { this.w = w; this.h = h; }
    }

    public static void imagesToSinglePdfA4Fixed(
            Context context,
            List<Uri> imageUris,
            OutputStream out,
            ProgressCallback cb
    ) throws IOException {

        if (imageUris == null || imageUris.isEmpty()) {
            throw new IllegalArgumentException("imageUris is empty");
        }

        ContentResolver resolver = context.getContentResolver();

        // W + H 변경시 여기 !!!
        Size a4Portrait = new Size(A4_W, A4_H);
        Size a4Landscape = new Size(A4_H, A4_W);

        PdfDocument pdf = new PdfDocument();
        try {
            int totalSteps = imageUris.size() + 1;
            Size firstDisp = readDisplaySize(resolver, imageUris.get(0));
            Size fixedPage = (firstDisp.w >= firstDisp.h) ? a4Landscape : a4Portrait;
            for (int i = 0; i < imageUris.size(); i++) {
                Uri uri = imageUris.get(i);

                Size page = fixedPage; // 문서 전체 방향 고정
                Log.d("PDF", "fixedPage=" + fixedPage.w + " x " + fixedPage.h);

                PdfDocument.PageInfo pageInfo =
                        new PdfDocument.PageInfo.Builder(page.w, page.h, i + 1).create();
                PdfDocument.Page p = pdf.startPage(pageInfo);

                Bitmap bmp = decodeBitmapUpTo(resolver, uri, page.w, page.h);
                bmp = rotateBitmapIfNeeded(resolver, uri, bmp);
                drawFitCenterWhite(p.getCanvas(), bmp, page.w, page.h);

                pdf.finishPage(p);
                bmp.recycle();

                if (cb != null) cb.onProgress(i + 1, totalSteps);
            }
            pdf.writeTo(out);
            if (cb != null) cb.onProgress(totalSteps, totalSteps);
        } finally {
            pdf.close();
        }
    }

    // bounds만 읽고 + EXIF 회전이면 w/h swap 해서 표시 기준 크기 반환
    // 첫 장 기준 방향 고정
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

    // EXIF orientation 읽기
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

    // 페이지 크기에 맞춰 필요한 만큼만 샘플링 디코딩
    private static Bitmap decodeBitmapUpTo(ContentResolver resolver, Uri uri, int targetW, int targetH) throws IOException {
        BitmapFactory.Options b = new BitmapFactory.Options();
        b.inJustDecodeBounds = true;

        try (InputStream is = resolver.openInputStream(uri)) {
            if (is == null) throw new IOException("openInputStream failed: " + uri);
            BitmapFactory.decodeStream(is, null, b);
        }

        int srcW = b.outWidth, srcH = b.outHeight;
        if (srcW <= 0 || srcH <= 0) throw new IOException("Invalid decode bounds: " + uri);

        int inSample = calcInSampleSize(srcW, srcH, targetW, targetH);
        Log.d("PDF", "inSample=" + inSample + " target=" + targetW + "x" + targetH + " src=" + srcW + "x" + srcH);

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

    // 샘플링 계산: target에 최대한 맞춰 디코딩(용량 절감)
    private static int calcInSampleSize(int srcW, int srcH, int reqW, int reqH) {
        int inSample = 1;
        while (srcW / inSample > reqW || srcH / inSample > reqH) {
            inSample *= 2; // power-of-two 유지
        }
        return Math.max(1, inSample);
    }

    // EXIF 회전 적용 (필요 시만)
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

    // 흰 배경 + 비율 유지 fit-center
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
