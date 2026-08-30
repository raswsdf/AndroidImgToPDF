package com.example.pictopdf;

import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioGroup;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

final class PdfSettingsDialog {

    interface Listener {
        // 유효성 검증 완료 설정 전달
        void onSettingsConfirmed(PdfMaker.Settings settings);
    }

    private final AppCompatActivity activity;
    private final List<Uri> imageUris;
    private final Listener listener;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    // 이미지 목록 복사본과 설정 확정 콜백 보관
    PdfSettingsDialog(
            AppCompatActivity activity,
            List<Uri> imageUris,
            Listener listener
    ) {
        this.activity = activity;
        this.imageUris = new ArrayList<>(imageUris);
        this.listener = listener;
    }

    // 페이지·방향·DPI·사용자 크기 설정 창 구성
    void show() {
        View dialogView = activity.getLayoutInflater().inflate(R.layout.dialog_pdf_settings, null);

        RadioGroup pageSizeGroup = dialogView.findViewById(R.id.rgPageSize);
        RadioGroup orientationGroup = dialogView.findViewById(R.id.rgOrientation);
        RadioGroup dpiGroup = dialogView.findViewById(R.id.rgDpi);
        LinearLayout customSizeContainer = dialogView.findViewById(R.id.customSizeContainer);
        EditText customWidth = dialogView.findViewById(R.id.etCustomWidth);
        EditText customHeight = dialogView.findViewById(R.id.etCustomHeight);
        Button autoCustomSizeButton = dialogView.findViewById(R.id.btnAutoCustomSize);
        TextView highDpiWarning = dialogView.findViewById(R.id.tvHighDpiWarning);
        TextView outputSummary = dialogView.findViewById(R.id.tvOutputSummary);
        PdfMaker.Size[] largestImageSize = new PdfMaker.Size[1];
        boolean[] applyingAutomaticSize = {false};
        boolean[] customSizeIsAutomatic = {false};

        Runnable applyAutomaticSize = () -> {
            if (largestImageSize[0] == null) return;

            applyingAutomaticSize[0] = true;
            try {
                applyLargestImageSize(
                        customWidth,
                        customHeight,
                        largestImageSize[0],
                        readDpi(dpiGroup)
                );
                customSizeIsAutomatic[0] = true;
            } finally {
                applyingAutomaticSize[0] = false;
            }
        };

        Runnable refreshSummary = () -> updateOutputSummary(
                pageSizeGroup,
                orientationGroup,
                dpiGroup,
                customWidth,
                customHeight,
                outputSummary
        );

        pageSizeGroup.setOnCheckedChangeListener((group, checkedId) -> {
            boolean custom = checkedId == R.id.rbPageCustom;
            customSizeContainer.setVisibility(custom ? View.VISIBLE : View.GONE);

            if (custom
                    && largestImageSize[0] != null
                    && TextUtils.isEmpty(customWidth.getText())
                    && TextUtils.isEmpty(customHeight.getText())) {
                applyAutomaticSize.run();
            }

            if (checkedId == R.id.rbPagePresentation) {
                orientationGroup.check(R.id.rbOrientationLandscape);
            } else if (checkedId == R.id.rbPageA4) {
                orientationGroup.check(R.id.rbOrientationAuto);
            }
            refreshSummary.run();
        });

        orientationGroup.setOnCheckedChangeListener((group, checkedId) -> refreshSummary.run());

        dpiGroup.setOnCheckedChangeListener((group, checkedId) -> {
            highDpiWarning.setVisibility(
                    checkedId == R.id.rbDpi600 ? View.VISIBLE : View.GONE
            );
            if (pageSizeGroup.getCheckedRadioButtonId() == R.id.rbPageCustom
                    && customSizeIsAutomatic[0]) {
                applyAutomaticSize.run();
            }
            refreshSummary.run();
        });

        TextWatcher customSizeWatcher = new TextWatcher() {
            // 변경 전 처리 없음
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) { }

            // 수동 입력 전환과 출력 규격 갱신
            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                if (!applyingAutomaticSize[0]) {
                    customSizeIsAutomatic[0] = false;
                }
                refreshSummary.run();
            }

            // 변경 후 처리 없음
            @Override
            public void afterTextChanged(Editable s) { }
        };
        customWidth.addTextChangedListener(customSizeWatcher);
        customHeight.addTextChangedListener(customSizeWatcher);

        autoCustomSizeButton.setOnClickListener(v -> applyAutomaticSize.run());
        refreshSummary.run();

        AlertDialog dialog = new AlertDialog.Builder(activity)
                .setView(dialogView)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.choose_save_location, null)
                .create();

        dialog.setOnShowListener(ignored -> {
            if (dialog.getWindow() != null) {
                dialog.getWindow().setBackgroundDrawable(new ColorDrawable(Color.WHITE));
            }

            dialog.getButton(AlertDialog.BUTTON_NEGATIVE)
                    .setTextColor(activity.getColor(R.color.burgundy));
            dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                    .setTextColor(activity.getColor(R.color.burgundy));
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                PdfMaker.Settings settings = readSettings(
                        pageSizeGroup,
                        orientationGroup,
                        dpiGroup,
                        customWidth,
                        customHeight
                );
                if (settings == null) return;

                if (settings.estimatedRenderPixels() > PdfMaker.MAX_RENDER_PIXELS) {
                    Toast.makeText(
                            activity,
                            R.string.pdf_settings_too_large,
                            Toast.LENGTH_LONG
                    ).show();
                    return;
                }

                dialog.dismiss();
                listener.onSettingsConfirmed(settings);
            });
        });

        dialog.show();
        loadLargestImageSize(dialog, pageSizeGroup, customWidth, customHeight,
                autoCustomSizeButton, largestImageSize, applyAutomaticSize);
    }

    // 선택된 규격의 유효 PDF 설정 생성
    private PdfMaker.Settings readSettings(
            RadioGroup pageSizeGroup,
            RadioGroup orientationGroup,
            RadioGroup dpiGroup,
            EditText customWidth,
            EditText customHeight
    ) {
        PdfMaker.PageOrientation orientation = readOrientation(orientationGroup);
        int dpi = readDpi(dpiGroup);
        int selectedPageSize = pageSizeGroup.getCheckedRadioButtonId();

        if (selectedPageSize == R.id.rbPagePresentation) {
            return PdfMaker.Settings.presentation16By9(orientation, dpi);
        }
        if (selectedPageSize == R.id.rbPageCustom) {
            Float widthMm = parseCustomMillimeters(customWidth);
            Float heightMm = parseCustomMillimeters(customHeight);
            if (widthMm == null || heightMm == null) return null;
            return new PdfMaker.Settings(widthMm, heightMm, dpi, orientation);
        }
        return PdfMaker.Settings.a4(orientation, dpi);
    }

    // 다이얼로그 생존 조건의 최대 이미지 크기 비동기 판독
    private void loadLargestImageSize(
            AlertDialog dialog,
            RadioGroup pageSizeGroup,
            EditText customWidth,
            EditText customHeight,
            Button autoCustomSizeButton,
            PdfMaker.Size[] largestImageSize,
            Runnable applyAutomaticSize
    ) {
        new Thread(() -> {
            try {
                PdfMaker.Size size = PdfMaker.findLargestDisplaySize(activity, imageUris);
                mainHandler.post(() -> {
                    if (!dialog.isShowing()) return;

                    largestImageSize[0] = size;
                    autoCustomSizeButton.setEnabled(true);
                    autoCustomSizeButton.setText(R.string.auto_custom_size);

                    if (pageSizeGroup.getCheckedRadioButtonId() == R.id.rbPageCustom
                            && TextUtils.isEmpty(customWidth.getText())
                            && TextUtils.isEmpty(customHeight.getText())) {
                        applyAutomaticSize.run();
                    }
                });
            } catch (Exception e) {
                mainHandler.post(() -> {
                    if (!dialog.isShowing()) return;
                    autoCustomSizeButton.setEnabled(false);
                    autoCustomSizeButton.setText(R.string.auto_custom_size_failed);
                });
            }
        }, "pdf-image-size-reader").start();
    }

    // 렌더 픽셀과 999밀리미터 상한을 적용한 자동 크기 입력
    private void applyLargestImageSize(
            EditText widthInput,
            EditText heightInput,
            PdfMaker.Size imageSize,
            int dpi
    ) {
        double scale = 1.0;
        double imagePixels = (double) imageSize.w * imageSize.h;
        double safePixelLimit = PdfMaker.MAX_RENDER_PIXELS * 0.975;
        if (imagePixels > safePixelLimit) {
            scale = Math.sqrt(safePixelLimit / imagePixels);
        }

        double widthMm = PdfMaker.pixelsToMillimeters(imageSize.w * scale, dpi);
        double heightMm = PdfMaker.pixelsToMillimeters(imageSize.h * scale, dpi);
        double longestSideMm = Math.max(widthMm, heightMm);
        if (longestSideMm > 999.0) {
            double sizeScale = 999.0 / longestSideMm;
            widthMm *= sizeScale;
            heightMm *= sizeScale;
        }

        widthInput.setText(formatMillimeters((float) widthMm));
        heightInput.setText(formatMillimeters((float) heightMm));
    }

    // 현재 선택값 기반 밀리미터·픽셀 출력 요약 갱신
    private void updateOutputSummary(
            RadioGroup pageSizeGroup,
            RadioGroup orientationGroup,
            RadioGroup dpiGroup,
            EditText customWidth,
            EditText customHeight,
            TextView outputSummary
    ) {
        String pageName;
        float widthMm;
        float heightMm;
        int dpi = readDpi(dpiGroup);
        PdfMaker.PageOrientation orientation = readOrientation(orientationGroup);

        int selectedPageSize = pageSizeGroup.getCheckedRadioButtonId();
        if (selectedPageSize == R.id.rbPagePresentation) {
            PdfMaker.Settings preset = PdfMaker.Settings.presentation16By9(orientation, dpi);
            pageName = activity.getString(R.string.page_presentation);
            widthMm = preset.pageWidthMm;
            heightMm = preset.pageHeightMm;
        } else if (selectedPageSize == R.id.rbPageCustom) {
            pageName = activity.getString(R.string.page_custom);
            Float customWidthMm = parseMillimetersForSummary(customWidth);
            Float customHeightMm = parseMillimetersForSummary(customHeight);
            if (customWidthMm == null || customHeightMm == null) {
                outputSummary.setText(R.string.custom_summary_prompt);
                return;
            }
            widthMm = customWidthMm;
            heightMm = customHeightMm;
        } else {
            PdfMaker.Settings preset = PdfMaker.Settings.a4(orientation, dpi);
            pageName = activity.getString(R.string.page_a4_name);
            widthMm = preset.pageWidthMm;
            heightMm = preset.pageHeightMm;
        }

        PdfMaker.Settings preview = new PdfMaker.Settings(widthMm, heightMm, dpi, orientation);
        int widthPx = preview.pageWidthPixels();
        int heightPx = preview.pageHeightPixels();

        if (orientation == PdfMaker.PageOrientation.AUTO) {
            outputSummary.setText(activity.getString(
                    R.string.output_summary_auto,
                    pageName,
                    formatMillimeters(widthMm),
                    formatMillimeters(heightMm),
                    widthPx,
                    heightPx,
                    dpi
            ));
            return;
        }

        boolean landscape = orientation == PdfMaker.PageOrientation.LANDSCAPE;
        float outputWidthMm = landscape ? Math.max(widthMm, heightMm) : Math.min(widthMm, heightMm);
        float outputHeightMm = landscape ? Math.min(widthMm, heightMm) : Math.max(widthMm, heightMm);
        int outputWidthPx = landscape ? Math.max(widthPx, heightPx) : Math.min(widthPx, heightPx);
        int outputHeightPx = landscape ? Math.min(widthPx, heightPx) : Math.max(widthPx, heightPx);

        outputSummary.setText(activity.getString(
                R.string.output_summary_fixed,
                pageName,
                activity.getString(landscape ? R.string.orientation_landscape : R.string.orientation_portrait),
                formatMillimeters(outputWidthMm),
                formatMillimeters(outputHeightMm),
                outputWidthPx,
                outputHeightPx,
                dpi
        ));
    }

    // 오류 표시 없는 출력 요약용 양수 밀리미터 파싱
    private Float parseMillimetersForSummary(EditText input) {
        String value = input.getText() == null ? "" : input.getText().toString().trim();
        if (TextUtils.isEmpty(value)) return null;

        try {
            float millimeters = Float.parseFloat(value);
            return millimeters > 0f ? millimeters : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    // 정수 근삿값 또는 소수점 한 자리 밀리미터 형식화
    private String formatMillimeters(float millimeters) {
        if (Math.abs(millimeters - Math.round(millimeters)) < 0.05f) {
            return String.valueOf(Math.round(millimeters));
        }
        return String.format(Locale.KOREA, "%.1f", millimeters);
    }

    // 미선택 상태의 자동 방향 기본값 판독
    private PdfMaker.PageOrientation readOrientation(RadioGroup orientationGroup) {
        int checkedId = orientationGroup.getCheckedRadioButtonId();
        if (checkedId == R.id.rbOrientationPortrait) {
            return PdfMaker.PageOrientation.PORTRAIT;
        }
        if (checkedId == R.id.rbOrientationLandscape) {
            return PdfMaker.PageOrientation.LANDSCAPE;
        }
        return PdfMaker.PageOrientation.AUTO;
    }

    // 미선택 상태의 300 DPI 기본값 판독
    private int readDpi(RadioGroup dpiGroup) {
        int checkedId = dpiGroup.getCheckedRadioButtonId();
        if (checkedId == R.id.rbDpi150) return 150;
        if (checkedId == R.id.rbDpi600) return 600;
        return 300;
    }

    // 1~1000밀리미터 범위와 입력 오류 표시를 포함한 파싱
    private Float parseCustomMillimeters(EditText input) {
        String value = input.getText() == null ? "" : input.getText().toString().trim();
        if (TextUtils.isEmpty(value)) {
            input.setError(activity.getString(R.string.custom_size_required));
            input.requestFocus();
            return null;
        }

        try {
            float millimeters = Float.parseFloat(value);
            if (millimeters < 1f || millimeters > 1000f) {
                input.setError(activity.getString(R.string.custom_size_range));
                input.requestFocus();
                return null;
            }
            return millimeters;
        } catch (NumberFormatException e) {
            input.setError(activity.getString(R.string.custom_size_required));
            input.requestFocus();
            return null;
        }
    }
}
