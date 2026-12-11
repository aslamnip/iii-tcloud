package com.iiisoft.tcloud.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.iiisoft.tcloud.R;
import com.iiisoft.tcloud.db.TCloudDb;
import com.iiisoft.tcloud.td.TdManager;

import java.io.File;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class GalleryAdapter extends RecyclerView.Adapter<GalleryAdapter.VH> {
    public interface Listener {
        void onItemClick(TCloudDb.FileRow item);
        void onSelectionChanged(int count);
    }

    private final Context ctx;
    private final List<TCloudDb.FileRow> items;
    private final Listener listener;
    private final Set<String> selectedIds = new HashSet<>();
    private final ExecutorService thumbExec = Executors.newFixedThreadPool(3);
    private boolean selectionMode = false;

    public GalleryAdapter(Context ctx, List<TCloudDb.FileRow> items, Listener listener) {
        this.ctx = ctx;
        this.items = items;
        this.listener = listener;
    }

    public boolean isSelectionMode() {
        return selectionMode;
    }

    public void clearSelection() {
        selectionMode = false;
        selectedIds.clear();
        notifyDataSetChanged();
        listener.onSelectionChanged(0);
    }

    public void selectAll() {
        selectionMode = true;
        for (TCloudDb.FileRow f : items) selectedIds.add(f.docId);
        notifyDataSetChanged();
        listener.onSelectionChanged(selectedIds.size());
    }

    public List<TCloudDb.FileRow> getSelectedItems() {
        java.util.ArrayList<TCloudDb.FileRow> out = new java.util.ArrayList<>();
        for (TCloudDb.FileRow f : items) {
            if (selectedIds.contains(f.docId)) out.add(f);
        }
        return out;
    }

    @NonNull
    @Override
    public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_gallery_media, parent, false);
        return new VH(v);
    }

    @Override
    public void onBindViewHolder(@NonNull VH h, int pos) {
        TCloudDb.FileRow f = items.get(pos);
        boolean isSel = selectedIds.contains(f.docId);
        h.overlay.setVisibility(isSel ? View.VISIBLE : View.GONE);
        h.check.setVisibility(isSel ? View.VISIBLE : View.GONE);
        h.star.setVisibility(f.starred ? View.VISIBLE : View.GONE);

        if ("VIDEO".equals(f.mediaType) && f.durationSec > 0) {
            int min = f.durationSec / 60;
            int sec = f.durationSec % 60;
            h.dur.setText(String.format(Locale.US, "%d:%02d", min, sec));
            h.dur.setVisibility(View.VISIBLE);
        } else {
            h.dur.setVisibility(View.GONE);
        }

        h.iv.setImageBitmap(null);
        h.iv.setTag(f.docId);
        loadThumbAsync(h.iv, f);

        h.itemView.setOnClickListener(v -> {
            if (selectionMode) {
                toggleSelect(f.docId);
            } else {
                listener.onItemClick(f);
            }
        });

        h.itemView.setOnLongClickListener(v -> {
            if (!selectionMode) selectionMode = true;
            toggleSelect(f.docId);
            return true;
        });
    }

    private void toggleSelect(String docId) {
        if (selectedIds.contains(docId)) selectedIds.remove(docId);
        else selectedIds.add(docId);
        if (selectedIds.isEmpty()) selectionMode = false;
        notifyDataSetChanged();
        listener.onSelectionChanged(selectedIds.size());
    }

    private void loadThumbAsync(ImageView iv, TCloudDb.FileRow f) {
        thumbExec.execute(() -> {
            File tf = null;
            if (f.thumbPath != null && !f.thumbPath.isEmpty()) {
                File c = new File(f.thumbPath);
                if (c.exists()) tf = c;
            }
            if (tf == null && f.thumbFileId != 0) {
                tf = TdManager.getInstance(ctx).downloadFileSync(f.thumbFileId, 10);
            }
            if (tf != null && tf.exists()) {
                BitmapFactory.Options opts = new BitmapFactory.Options();
                opts.inSampleSize = 1;
                Bitmap bmp = BitmapFactory.decodeFile(tf.getAbsolutePath(), opts);
                if (bmp != null) {
                    iv.post(() -> {
                        if (f.docId.equals(iv.getTag())) {
                            iv.setImageBitmap(bmp);
                        }
                    });
                }
            }
        });
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    static class VH extends RecyclerView.ViewHolder {
        final ImageView iv;
        final TextView dur, star, check;
        final View overlay;

        VH(@NonNull View v) {
            super(v);
            iv = v.findViewById(R.id.iv_media_thumb);
            dur = v.findViewById(R.id.tv_video_dur);
            star = v.findViewById(R.id.tv_star_badge);
            check = v.findViewById(R.id.tv_check_badge);
            overlay = v.findViewById(R.id.view_selected_overlay);
        }
    }
}
