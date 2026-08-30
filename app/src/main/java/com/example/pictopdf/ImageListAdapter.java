package com.example.pictopdf;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.bumptech.glide.Glide;
import java.util.Collections;
import java.util.List;

public class ImageListAdapter extends RecyclerView.Adapter<ImageListAdapter.VH> {

    public interface DragStartListener {
        // 드래그 핸들 터치 시작 전달
        void onStartDrag(RecyclerView.ViewHolder viewHolder);
    }

    public interface DeleteListener {
        // 현재 어댑터 위치의 삭제 요청 전달
        void onDeleteRequested(int position);
    }

    public interface PreviewListener {
        // 선택 이미지 URI의 미리보기 요청 전달
        void onPreviewRequested(Uri uri);
    }

    private final DeleteListener deleteListener;
    private final PreviewListener previewListener;

    private static final String PAYLOAD_LIGHTWEIGHT_UPDATE = "lightweight_update";

    private final List<Uri> items; // 목록 표시용 이미지 URI
    private final DragStartListener dragStartListener;
    private boolean editingEnabled = true;

    // 공유 이미지 목록과 사용자 동작 콜백 연결
    public ImageListAdapter(
            List<Uri> items,
            DeleteListener deleteListener,
            DragStartListener dragStartListener,
            PreviewListener previewListener
    ) {
        this.items = items;
        this.deleteListener = deleteListener;
        this.dragStartListener = dragStartListener;
        this.previewListener = previewListener;
    }

    // 이미지 항목 레이아웃 기반 ViewHolder 생성
    @NonNull
    @Override
    public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_image, parent, false);
        return new VH(v);
    }

    // 썸네일 재로딩 없는 정보 및 편집 상태 부분 갱신
    @Override
    public void onBindViewHolder(@NonNull VH h, int position, @NonNull List<Object> payloads) {
        if (!payloads.isEmpty() && payloads.contains(PAYLOAD_LIGHTWEIGHT_UPDATE)) {
            bindInfoOnly(h, position);
            bindEditingState(h);
            return;
        }
        onBindViewHolder(h, position);
    }

    // 썸네일과 미리보기, 삭제, 드래그 동작 전체 바인딩
    @Override
    public void onBindViewHolder(@NonNull VH h, int position) {
        Uri uri = items.get(position);

        bindInfoOnly(h, position);
        bindEditingState(h);

        Glide.with(h.ivThumb)
                .load(uri)
                .fitCenter()
                .into(h.ivThumb);

        h.ivThumb.setOnClickListener(v -> {
            if (!editingEnabled) return;
            previewListener.onPreviewRequested(uri);
        });

        h.btnDelete.setOnClickListener(v -> {
            if (!editingEnabled) return;
            int pos = h.getBindingAdapterPosition();
            if (pos == RecyclerView.NO_POSITION) return;

            if (deleteListener != null) {
                deleteListener.onDeleteRequested(pos);
            }
        });

        // 핸들 누름 동작만 드래그 시작 조건
        h.ivHandle.setOnTouchListener((v, event) -> {
            if (!editingEnabled) return false;
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                dragStartListener.onStartDrag(h);
                return true;
            }
            return false;
        });
    }

    // 선택 순번과 표시 파일명 부분 바인딩
    private void bindInfoOnly(@NonNull VH h, int position) {
        Uri uri = items.get(position);
        h.tvIndex.setText((position + 1) + "번째 선택");
        String name = getDisplayNameOrFallback(h.itemView.getContext(), uri);
        h.tvUri.setText(ellipsize50(name));
    }

    // 저장 상태에 따른 미리보기, 삭제, 드래그 활성화 반영
    private void bindEditingState(@NonNull VH h) {
        h.ivThumb.setEnabled(editingEnabled);
        h.btnDelete.setEnabled(editingEnabled);
        h.btnDelete.setAlpha(editingEnabled ? 0.55f : 0.25f);
        h.ivHandle.setEnabled(editingEnabled);
        h.ivHandle.setAlpha(editingEnabled ? 0.6f : 0.25f);
    }

    // 값 변경 시 가벼운 항목 상태 갱신
    public void setEditingEnabled(boolean enabled) {
        if (editingEnabled == enabled) return;
        editingEnabled = enabled;
        notifyItemRangeChanged(0, items.size(), PAYLOAD_LIGHTWEIGHT_UPDATE);
    }

    // 현재 선택 이미지 개수 반환
    @Override
    public int getItemCount() {
        return items.size();
    }

    // 편집 활성 상태와 유효 위치 조건의 이미지 순서 교환
    public void onItemMove(int fromPosition, int toPosition) {
        if (!editingEnabled) return;
        if (fromPosition < 0 || toPosition < 0 || fromPosition >= items.size() || toPosition >= items.size()) return;
        Collections.swap(items, fromPosition, toPosition);
        notifyItemMoved(fromPosition, toPosition);
    }

    // 드래그 완료 후 선택 순번 전체 부분 갱신
    public void onDragFinishedRefreshPositions() {
        notifyItemRangeChanged(0, items.size(), PAYLOAD_LIGHTWEIGHT_UPDATE);
    }

    static class VH extends RecyclerView.ViewHolder {
        ImageView ivThumb;
        TextView tvIndex;
        TextView tvUri;
        ImageButton btnDelete;
        ImageView ivHandle;

        // 이미지 항목의 화면 참조 보관
        VH(@NonNull View itemView) {
            super(itemView);
            ivThumb = itemView.findViewById(R.id.ivThumb);
            tvIndex = itemView.findViewById(R.id.tvIndex);
            tvUri = itemView.findViewById(R.id.tvUri);
            btnDelete = itemView.findViewById(R.id.btnDelete);
            ivHandle = itemView.findViewById(R.id.ivHandle);
        }
    }

    // 삭제한 항목 복구를 위한 데이터
    public static class RemovedItem {
        public final Uri uri;
        public final int pos;
        // 삭제 URI와 원래 위치 보관
        public RemovedItem(Uri uri, int pos) { this.uri = uri; this.pos = pos; }
    }

    // 유효 위치 삭제와 Undo 복구 정보 반환
    public RemovedItem removeAtForUndo(int pos) {
        if (pos < 0 || pos >= items.size()) return null;
        Uri removed = items.remove(pos);
        notifyItemRemoved(pos);
        notifyItemRangeChanged(pos, Math.max(0, items.size() - pos), PAYLOAD_LIGHTWEIGHT_UPDATE);
        return new RemovedItem(removed, pos);
    }

    // 원래 위치 범위 보정 후 Undo 복원 위치 반환
    public int restore(RemovedItem removedItem) {
        if (removedItem == null) return RecyclerView.NO_POSITION;

        int pos = Math.max(0, Math.min(removedItem.pos, items.size()));
        items.add(pos, removedItem.uri);

        notifyItemInserted(pos);
        notifyItemRangeChanged(pos, Math.max(0, items.size() - pos), PAYLOAD_LIGHTWEIGHT_UPDATE);

        return pos;
    }

    // 50자 초과 문자열의 말줄임 변환
    private static String ellipsize50(String s) {
        if (s == null) return "";
        if (s.length() <= 50) return s;
        return s.substring(0, 47) + "...";
    }

    // 콘텐츠 표시명, 경로 일부, URI 순서로 파일명 대체 판독
    private static String getDisplayNameOrFallback(Context context, Uri uri) {
        // 콘텐츠 URI의 표시명 우선 조회
        if ("content".equalsIgnoreCase(uri.getScheme())) {
            Cursor c = null;
            try {
                c = context.getContentResolver().query(
                        uri,
                        new String[]{OpenableColumns.DISPLAY_NAME},
                        null, null, null
                );
                if (c != null && c.moveToFirst()) {
                    int idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                    if (idx >= 0) {
                        String name = c.getString(idx);
                        if (name != null && !name.isEmpty()) return name;
                    }
                }
            } catch (Exception ignored) {
            } finally {
                if (c != null) c.close();
            }
        }

        // 표시명 없으면 마지막 경로 대체
        String last = uri.getLastPathSegment();
        if (last != null && !last.isEmpty()) return last;

        // 경로 없으면 전체 URI 문자열 대체
        return uri.toString();
    }

}

