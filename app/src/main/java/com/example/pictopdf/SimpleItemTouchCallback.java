package com.example.pictopdf;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.ItemTouchHelper;
import androidx.recyclerview.widget.RecyclerView;

public class SimpleItemTouchCallback extends ItemTouchHelper.Callback {

    public interface SwipeListener {
        void onItemSwiped(int position);
    }

    private final ImageListAdapter adapter;
    private final SwipeListener swipeListener;

    public SimpleItemTouchCallback(ImageListAdapter adapter, SwipeListener swipeListener) {
        this.adapter = adapter;
        this.swipeListener = swipeListener;
    }

    @Override public boolean isLongPressDragEnabled() { return false; }
    @Override public boolean isItemViewSwipeEnabled() { return true; }

    @Override
    public int getMovementFlags(@NonNull RecyclerView recyclerView, @NonNull RecyclerView.ViewHolder viewHolder) {
        int dragFlags = ItemTouchHelper.UP | ItemTouchHelper.DOWN;
        int swipeFlags = ItemTouchHelper.START | ItemTouchHelper.END;
        return makeMovementFlags(dragFlags, swipeFlags);
    }

    @Override
    public boolean onMove(@NonNull RecyclerView recyclerView,
                          @NonNull RecyclerView.ViewHolder viewHolder,
                          @NonNull RecyclerView.ViewHolder target) {
        adapter.onItemMove(viewHolder.getBindingAdapterPosition(), target.getBindingAdapterPosition());
        return true;
    }

    @Override
    public void onSwiped(@NonNull RecyclerView.ViewHolder viewHolder, int direction) {
        int pos = viewHolder.getBindingAdapterPosition();
        swipeListener.onItemSwiped(pos);
    }

    @Override
    public void clearView(@NonNull RecyclerView recyclerView, @NonNull RecyclerView.ViewHolder viewHolder) {
        super.clearView(recyclerView, viewHolder);
        adapter.onDragFinishedRefreshPositions();
    }
}
