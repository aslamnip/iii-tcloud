package com.iiisoft.tcloud.backup;

import android.content.Context;
import android.net.Uri;

import androidx.annotation.NonNull;
import androidx.documentfile.provider.DocumentFile;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import com.iiisoft.tcloud.db.TCloudDb;
import com.iiisoft.tcloud.td.TdManager;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.List;

public class AutoBackupWorker extends Worker {
    public AutoBackupWorker(@NonNull Context context, @NonNull WorkerParameters params) {
        super(context, params);
    }

    @NonNull
    @Override
    public Result doWork() {
        Context ctx = getApplicationContext();
        TdManager td = TdManager.getInstance(ctx);
        if (!"READY".equals(td.getAuthState())) {
            return Result.retry();
        }

        TCloudDb db = TCloudDb.getInstance(ctx);
        List<TCloudDb.BackupRuleRow> rules = db.getBackupRules();
        File cacheDir = new File(ctx.getCacheDir(), "backup_stage");
        if (!cacheDir.exists()) cacheDir.mkdirs();

        for (TCloudDb.BackupRuleRow rule : rules) {
            if (!rule.enabled) continue;
            TCloudDb.FolderRow target = db.getFolder(rule.targetFolderId);
            if (target == null) continue;

            try {
                DocumentFile dir = DocumentFile.fromTreeUri(ctx, Uri.parse(rule.localTreeUri));
                if (dir == null || !dir.isDirectory()) continue;

                for (DocumentFile df : dir.listFiles()) {
                    if (!df.isFile() || df.getName() == null) continue;
                    String fileKey = rule.targetFolderId + "::" + df.getName() + "::" + df.length();
                    if (db.isDuplicateKey(fileKey)) {
                        continue; // Smart Duplicate Skip (0 AI)
                    }

                    File staged = new File(cacheDir, df.getName());
                    try (InputStream is = ctx.getContentResolver().openInputStream(df.getUri());
                         OutputStream os = new FileOutputStream(staged)) {
                        if (is == null) continue;
                        byte[] buf = new byte[16384];
                        int n;
                        while ((n = is.read(buf)) > 0) {
                            os.write(buf, 0, n);
                        }
                    }
                    String mime = df.getType() != null ? df.getType() : "application/octet-stream";
                    td.uploadFile(staged.getAbsolutePath(), target.chatId, target.threadId, mime, df.getName(), null);
                    db.markUploadedKey(fileKey);
                }
            } catch (Exception ignored) {
            }
        }
        return Result.success();
    }
}
