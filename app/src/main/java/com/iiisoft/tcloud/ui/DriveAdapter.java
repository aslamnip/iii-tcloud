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
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class DriveAdapter extends RecyclerView.Adapter<DriveAdapter.VH> {
    public static class Entry {
        public final boolean isFolder;
        public final TCloudDb.FolderRow folder;
        public final TCloudDb.FileRow file;

        public Entry(TCloudDb.FolderRow folder) {
            this.isFolder = true;
            this.folder = folder;
            this.file = null;
        }

        public Entry(TCloudDb.FileRow file) {
            this.isFolder = false;
            this.folder = null;
            this.file = file;
        }
    }

    public interface Listener {
        void onFolderClick(TCloudDb.FolderRow folder);
        void onFolderLongClick(TCloudDb.FolderRow folder);
        void onFileClick(TCloudDb.FileRow file);
        void onSelectionChanged(int count);
    }

    private final List<Entry> entries;
    private final Listener listener;
    private final Set<String> selectedDocIds = new HashSet<>();
    private final ExecutorService thumbExec = Executors.newFixedThreadPool(3);
    private boolean selectionMode = false;

    public DriveAdapter(List<Entry> entries, Listener listener) {
        this.entries = entries;
        this.listener = listener;
    }

    public void clearSelection() {
        selectionMode = false;
        selectedDocIds.clear();
        notifyDataSetChanged();
        listener.onSelectionChanged(0);
    }

    public void selectAllFiles() {
        selectionMode = true;
        for (Entry e : entries) {
            if (!e.isFolder && e.file != null) {
                selectedDocIds.add(e.file.docId);
            }
        }
        if (selectedDocIds.isEmpty()) selectionMode = false;
        notifyDataSetChanged();
        listener.onSelectionChanged(selectedDocIds.size());
    }

    public List<TCloudDb.FileRow> getSelectedFiles() {
        List<TCloudDb.FileRow> out = new ArrayList<>();
        for (Entry e : entries) {
            if (!e.isFolder && e.file != null && selectedDocIds.contains(e.file.docId)) {
                out.add(e.file);
            }
        }
        return out;
    }

    @NonNull
    @Override
    public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_drive_entry, parent, false);
        return new VH(v);
    }

    @Override
    public void onBindViewHolder(@NonNull VH h, int pos) {
        Entry e = entries.get(pos);
        if (e.isFolder) {
            h.icon.setTag(null);
            h.icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
            h.icon.setImageResource(R.drawable.ic_folder);
            h.name.setText(e.folder.name);
            h.meta.setText("FORUM_GROUP".equals(e.folder.type) ? "Folder Group (Topics)" : e.folder.type);
            h.check.setVisibility(View.GONE);
            h.itemView.setOnClickListener(v -> {
                if (!selectionMode) listener.onFolderClick(e.folder);
            });
            h.itemView.setOnLongClickListener(v -> {
                if (!selectionMode) listener.onFolderLongClick(e.folder);
                return true;
            });
        } else {
            TCloudDb.FileRow f = e.file;
            h.icon.setTag(f.docId);
            h.icon.setScaleType("PHOTO".equals(f.mediaType) || "VIDEO".equals(f.mediaType)
                    ? ImageView.ScaleType.CENTER_CROP : ImageView.ScaleType.FIT_CENTER);
            h.icon.setImageResource("PHOTO".equals(f.mediaType) || "VIDEO".equals(f.mediaType)
                    ? R.drawable.ic_gallery : R.drawable.ic_backup);

            if (("PHOTO".equals(f.mediaType) || "VIDEO".equals(f.mediaType)) && (f.thumbFileId != 0 || (f.thumbPath != null && !f.thumbPath.isEmpty()))) {
                loadThumbAsync(h.icon, f);
            }

            h.name.setText(f.name);
            String durText = ("VIDEO".equals(f.mediaType) && f.durationSec > 0)
                    ? String.format(Locale.US, " • %d:%02d", f.durationSec / 60, f.durationSec % 60) : "";
            h.meta.setText(f.mediaType + " • " + formatSize(f.sizeBytes) + durText);
            boolean isSel = selectedDocIds.contains(f.docId);
            h.check.setVisibility(isSel ? View.VISIBLE : View.GONE);

            h.itemView.setOnClickListener(v -> {
                if (selectionMode) {
                    toggle(f.docId);
                } else {
                    listener.onFileClick(f);
                }
            });
            h.itemView.setOnLongClickListener(v -> {
                selectionMode = true;
                toggle(f.docId);
                return true;
            });
        }
    }

    private void loadThumbAsync(ImageView iv, TCloudDb.FileRow f) {
        Context ctx = iv.getContext().getApplicationContext();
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
                Bitmap bmp = BitmapFactory.decodeFile(tf.getAbsolutePath());
                if (bmp != null) {
                    iv.post(() -> {
                        if (f.docId.equals(iv.getTag())) {
                            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                            iv.setImageBitmap(bmp);
                        }
                    });
                }
            }
        });
    }

    private void toggle(String docId) {
        if (selectedDocIds.contains(docId)) selectedDocIds.remove(docId);
        else selectedDocIds.add(docId);
        if (selectedDocIds.isEmpty()) selectionMode = false;
        notifyDataSetChanged();
        listener.onSelectionChanged(selectedDocIds.size());
    }

    public static String formatSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format(Locale.US, "%.1f KB", bytes / 1024.0);
        if (bytes < 1024L * 1024L * 1024L) return String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0));
        return String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0));
    }

    @Override
    public int getItemCount() {
        return entries.size();
    }

    static class VH extends RecyclerView.ViewHolder {
        final ImageView icon;
        final TextView name, meta, check;

        VH(@NonNull View v) {
            super(v);
            icon = v.findViewById(R.id.iv_entry_icon);
            name = v.findViewById(R.id.tv_entry_name);
            meta = v.findViewById(R.id.tv_entry_meta);
            check = v.findViewById(R.id.tv_entry_check);
        }
    }
}
