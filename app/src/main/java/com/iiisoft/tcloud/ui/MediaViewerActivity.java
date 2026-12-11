package com.iiisoft.tcloud.ui;

import android.app.AlertDialog;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.view.View;
import android.widget.ImageView;
import android.widget.MediaController;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.VideoView;

import androidx.appcompat.app.AppCompatActivity;

import com.iiisoft.tcloud.R;
import com.iiisoft.tcloud.db.TCloudDb;
import com.iiisoft.tcloud.td.TdManager;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Collections;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MediaViewerActivity extends AppCompatActivity {
    private ImageView ivPhoto;
    private VideoView vvVideo;
    private ProgressBar progress;
    private TextView btnStar, tvTitle;
    private TCloudDb db;
    private TdManager td;
    private TCloudDb.FileRow fileRow;
    private File loadedFile;
    private final ExecutorService exec = Executors.newSingleThreadExecutor();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_media_viewer);

        ivPhoto = findViewById(R.id.iv_full_photo);
        vvVideo = findViewById(R.id.vv_full_video);
        progress = findViewById(R.id.viewer_progress);
        btnStar = findViewById(R.id.btn_viewer_star);
        tvTitle = findViewById(R.id.tv_viewer_title);

        db = TCloudDb.getInstance(this);
        td = TdManager.getInstance(this);

        String docId = getIntent().getStringExtra("doc_id");
        fileRow = docId != null ? db.getFile(docId) : null;
        if (fileRow == null) {
            finish();
            return;
        }

        tvTitle.setText(fileRow.name);
        updateStarLabel();

        findViewById(R.id.btn_viewer_back).setOnClickListener(v -> finish());
        btnStar.setOnClickListener(v -> {
            fileRow.starred = !fileRow.starred;
            db.setStarred(fileRow.docId, fileRow.starred);
            updateStarLabel();
        });
        findViewById(R.id.btn_viewer_save).setOnClickListener(v -> saveToDownloads());
        findViewById(R.id.btn_viewer_delete).setOnClickListener(v -> confirmDelete());

        loadMedia();
    }

    private void updateStarLabel() {
        btnStar.setText(fileRow.starred ? "★ Starred" : "☆ Star");
    }

    private void loadMedia() {
        progress.setVisibility(View.VISIBLE);
        exec.execute(() -> {
            File local = null;
            if (fileRow.localPath != null && !fileRow.localPath.isEmpty()) {
                File c = new File(fileRow.localPath);
                if (c.exists() && c.length() >= fileRow.sizeBytes) local = c;
            }
            if (local == null) {
                local = td.downloadFileSync(fileRow.fileId, 32, (fid, done, total, pct) ->
                        tvTitle.setText(fileRow.name + " (" + pct + "%)"));
            }
            loadedFile = local;
            runOnUiThread(() -> {
                progress.setVisibility(View.GONE);
                tvTitle.setText(fileRow.name);
                if (loadedFile == null || !loadedFile.exists()) {
                    Toast.makeText(this, "Failed to load media", Toast.LENGTH_SHORT).show();
                    return;
                }
                if ("VIDEO".equals(fileRow.mediaType)) {
                    vvVideo.setVisibility(View.VISIBLE);
                    MediaController mc = new MediaController(this);
                    mc.setAnchorView(vvVideo);
                    vvVideo.setMediaController(mc);
                    vvVideo.setVideoURI(Uri.fromFile(loadedFile));
                    vvVideo.setOnPreparedListener(mp -> vvVideo.start());
                } else {
                    ivPhoto.setVisibility(View.VISIBLE);
                    BitmapFactory.Options opts = new BitmapFactory.Options();
                    opts.inSampleSize = 1;
                    Bitmap bmp = BitmapFactory.decodeFile(loadedFile.getAbsolutePath(), opts);
                    ivPhoto.setImageBitmap(bmp);
                }
            });
        });
    }

    private void saveToDownloads() {
        if (loadedFile == null || !loadedFile.exists()) {
            Toast.makeText(this, "Still loading...", Toast.LENGTH_SHORT).show();
            return;
        }
        exec.execute(() -> {
            File outDir = new File(Environment.getExternalStoragePublicDirectory(
                    Environment.DIRECTORY_DOWNLOADS), "III_TCloud");
            if (!outDir.exists()) outDir.mkdirs();
            File dst = new File(outDir, fileRow.name);
            try (InputStream is = new FileInputStream(loadedFile);
                 OutputStream os = new FileOutputStream(dst)) {
                byte[] buf = new byte[16384];
                int n;
                while ((n = is.read(buf)) > 0) os.write(buf, 0, n);
                runOnUiThread(() -> Toast.makeText(this,
                        "Saved to Download/III_TCloud/" + fileRow.name, Toast.LENGTH_LONG).show());
            } catch (Exception e) {
                runOnUiThread(() -> Toast.makeText(this, "Save failed", Toast.LENGTH_SHORT).show());
            }
        });
    }

    private void confirmDelete() {
        new AlertDialog.Builder(this)
                .setTitle("Delete " + fileRow.name + "?")
                .setMessage("This will permanently delete the file from Telegram Cloud.")
                .setPositiveButton("Delete", (d, w) ->
                        td.deleteFiles(Collections.singletonList(fileRow), () -> {
                            Toast.makeText(this, "Deleted", Toast.LENGTH_SHORT).show();
                            finish();
                        }))
                .setNegativeButton("Cancel", null)
                .show();
    }
}
