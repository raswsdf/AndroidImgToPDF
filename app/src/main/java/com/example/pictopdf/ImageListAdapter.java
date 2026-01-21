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

    public interface DragStartListener { // 드래그 시작 요청을 MainActivity로 전달
        void onStartDrag(RecyclerView.ViewHolder viewHolder);
    }

    public interface DeleteListener {
        void onDeleteRequested(int position);
    }

    private final DeleteListener deleteListener;

    // 번호/텍스트만 갱신할 때 사용하는 payload (아이템 전체 바인딩 X ... 썸네일 Glide 재로딩 XXX)
    public static final String PAYLOAD_POS_ONLY = "pos_only";

    private final List<Uri> items; // 리사이클러 뷰에 표시할 이미지 Uri 리스트
    private final DragStartListener dragStartListener;

    public ImageListAdapter(Context context, DeleteListener deleteListener, List<Uri> items, DragStartListener dragStartListener) {
        this.deleteListener = deleteListener;
        this.items = items;
        this.dragStartListener = dragStartListener;
        setHasStableIds(false);
    }

    @NonNull
    @Override
    public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_image, parent, false);
        return new VH(v);
    }

    // payload 지원: 번호만 바뀔 때는 썸네일 재로딩 안 함
    @Override
    public void onBindViewHolder(@NonNull VH h, int position, @NonNull List<Object> payloads) {
        if (!payloads.isEmpty() && payloads.contains(PAYLOAD_POS_ONLY)) {
            bindInfoOnly(h, position);
            return;
        }
        onBindViewHolder(h, position);
    }

    @Override
    public void onBindViewHolder(@NonNull VH h, int position) {
        Uri uri = items.get(position);

        // 1) 번호/텍스트
        bindInfoOnly(h, position);

        // 2) 썸네일
        Glide.with(h.ivThumb)
                .load(uri)
                .fitCenter()
                .into(h.ivThumb);

        // 3) 삭제 버튼
        h.btnDelete.setOnClickListener(v -> {
            int pos = h.getBindingAdapterPosition();
            if (pos == RecyclerView.NO_POSITION) return;

            if (deleteListener != null) {
                deleteListener.onDeleteRequested(pos);
            }
        });

        // 4) 핸들을 잡을 때만 드래그 시작
        h.ivHandle.setOnTouchListener((v, event) -> {
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                dragStartListener.onStartDrag(h);
                return true;
            }
            return false;
        });
    }

    private void bindInfoOnly(@NonNull VH h, int position) {
        Uri uri = items.get(position);
        h.tvIndex.setText((position + 1) + "번째 선택");
        String name = getDisplayNameOrFallback(h.itemView.getContext(), uri);
        h.tvUri.setText(ellipsize50(name)); // tvUri를 "파일명" 표시로 사용
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    // 드래그 이동
    public void onItemMove(int fromPosition, int toPosition) {
        if (fromPosition < 0 || toPosition < 0 || fromPosition >= items.size() || toPosition >= items.size()) return;
        Collections.swap(items, fromPosition, toPosition);
        notifyItemMoved(fromPosition, toPosition);
    }

    // 드래그가 끝났을 때 번호만 전체 갱신
    public void onDragFinishedRefreshPositions() {
        notifyItemRangeChanged(0, items.size(), PAYLOAD_POS_ONLY);
    }

    static class VH extends RecyclerView.ViewHolder {
        ImageView ivThumb;
        TextView tvIndex;
        TextView tvUri;
        ImageButton btnDelete;
        ImageView ivHandle;

        VH(@NonNull View itemView) {
            super(itemView);
            ivThumb = itemView.findViewById(R.id.ivThumb);
            tvIndex = itemView.findViewById(R.id.tvIndex);
            tvUri = itemView.findViewById(R.id.tvUri);
            btnDelete = itemView.findViewById(R.id.btnDelete);
            ivHandle = itemView.findViewById(R.id.ivHandle);
        }
    }

    // 외부(스와이프/버튼) 삭제 공통 처리
    public void removeAt(int pos) {
        if (pos < 0 || pos >= items.size()) return;
        items.remove(pos);
        notifyItemRemoved(pos);
        // 삭제 이후 번호만 빠르게 갱신(썸네일 재로딩 최소화)
        notifyItemRangeChanged(pos, Math.max(0, items.size() - pos), PAYLOAD_POS_ONLY);
    }

    // 삭제한 항목 복구를 위한 데이터
    public static class RemovedItem {
        public final Uri uri;
        public final int pos;
        public RemovedItem(Uri uri, int pos) { this.uri = uri; this.pos = pos; }
    }

    // 스와이프 삭제용: 지운 항목을 반환(Undo에 사용)
    public RemovedItem removeAtForUndo(int pos) {
        if (pos < 0 || pos >= items.size()) return null;
        Uri removed = items.remove(pos);
        notifyItemRemoved(pos);
        notifyItemRangeChanged(pos, Math.max(0, items.size() - pos), PAYLOAD_POS_ONLY);
        return new RemovedItem(removed, pos);
    }

    // Undo 시 복원 + 실제 삽입된 위치 반환
    public int restore(RemovedItem removedItem) {
        if (removedItem == null) return RecyclerView.NO_POSITION;

        int pos = Math.max(0, Math.min(removedItem.pos, items.size()));
        items.add(pos, removedItem.uri);

        notifyItemInserted(pos);
        notifyItemRangeChanged(pos, Math.max(0, items.size() - pos), PAYLOAD_POS_ONLY);

        return pos;
    }

    private static String ellipsize50(String s) {
        if (s == null) return "";
        if (s.length() <= 50) return s;
        return s.substring(0, 47) + "...";
    }

    private static String getDisplayNameOrFallback(Context context, Uri uri) {
        // 1) SAF/갤러리 content:// 인 경우 DISPLAY_NAME 조회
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

        // 2) 마지막 path 조각으로 fallback
        String last = uri.getLastPathSegment();
        if (last != null && !last.isEmpty()) return last;

        // 3) 최후: uri 문자열
        return uri.toString();
    }

}

