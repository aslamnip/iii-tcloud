package com.iiisoft.tcloud.db;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.util.ArrayList;
import java.util.List;

public class TCloudDb extends SQLiteOpenHelper {
    private static final String DB_NAME = "iii_tcloud.db";
    private static final int DB_VERSION = 1;
    private static TCloudDb instance;

    public static synchronized TCloudDb getInstance(Context ctx) {
        if (instance == null) {
            instance = new TCloudDb(ctx.getApplicationContext());
        }
        return instance;
    }

    private TCloudDb(Context context) {
        super(context, DB_NAME, null, DB_VERSION);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE folders (" +
                "folder_id TEXT PRIMARY KEY," +
                "chat_id INTEGER," +
                "thread_id INTEGER," +
                "name TEXT," +
                "type TEXT," +
                "parent_id TEXT," +
                "show_in_saf INTEGER DEFAULT 1)");

        db.execSQL("CREATE TABLE cloud_files (" +
                "doc_id TEXT PRIMARY KEY," +
                "folder_id TEXT," +
                "chat_id INTEGER," +
                "thread_id INTEGER," +
                "message_id INTEGER," +
                "file_id INTEGER," +
                "remote_unique_id TEXT," +
                "name TEXT," +
                "mime_type TEXT," +
                "size_bytes INTEGER," +
                "media_type TEXT," +
                "duration_sec INTEGER," +
                "thumb_file_id INTEGER," +
                "local_path TEXT," +
                "thumb_path TEXT," +
                "starred INTEGER DEFAULT 0," +
                "created_at INTEGER)");

        db.execSQL("CREATE TABLE backup_rules (" +
                "rule_id INTEGER PRIMARY KEY AUTOINCREMENT," +
                "local_tree_uri TEXT," +
                "local_name TEXT," +
                "target_folder_id TEXT," +
                "target_folder_name TEXT," +
                "enabled INTEGER DEFAULT 1)");

        db.execSQL("CREATE TABLE uploaded_hashes (" +
                "file_key TEXT PRIMARY KEY," +
                "uploaded_at INTEGER)");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        db.execSQL("DROP TABLE IF EXISTS folders");
        db.execSQL("DROP TABLE IF EXISTS cloud_files");
        db.execSQL("DROP TABLE IF EXISTS backup_rules");
        db.execSQL("DROP TABLE IF EXISTS uploaded_hashes");
        onCreate(db);
    }

    public static class FolderRow {
        public String folderId;
        public long chatId;
        public long threadId;
        public String name;
        public String type; // SAVED, CHANNEL, FORUM_GROUP, TOPIC
        public String parentId;
        public boolean showInSaf;
    }

    public static class FileRow {
        public String docId;
        public String folderId;
        public long chatId;
        public long threadId;
        public long messageId;
        public int fileId;
        public String remoteUniqueId;
        public String name;
        public String mimeType;
        public long sizeBytes;
        public String mediaType; // PHOTO, VIDEO, DOCUMENT
        public int durationSec;
        public int thumbFileId;
        public String localPath;
        public String thumbPath;
        public boolean starred;
        public long createdAt;
    }

    public static class BackupRuleRow {
        public long ruleId;
        public String localTreeUri;
        public String localName;
        public String targetFolderId;
        public String targetFolderName;
        public boolean enabled;
    }

    public static class StorageStats {
        public long totalBytes;
        public int photoCount;
        public int videoCount;
        public int docCount;
    }

    public void upsertFolder(FolderRow f) {
        ContentValues cv = new ContentValues();
        cv.put("folder_id", f.folderId);
        cv.put("chat_id", f.chatId);
        cv.put("thread_id", f.threadId);
        cv.put("name", f.name);
        cv.put("type", f.type);
        cv.put("parent_id", f.parentId);
        cv.put("show_in_saf", f.showInSaf ? 1 : 0);
        getWritableDatabase().insertWithOnConflict("folders", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
    }

    public List<FolderRow> getRootFolders(boolean safOnly) {
        return getChildFolders(null, safOnly);
    }

    public List<FolderRow> getChildFolders(String parentId, boolean safOnly) {
        List<FolderRow> list = new ArrayList<>();
        String where = (parentId == null ? "parent_id IS NULL" : "parent_id=?")
                + (safOnly ? " AND show_in_saf=1" : "");
        String[] args = parentId == null ? null : new String[]{parentId};
        try (Cursor c = getReadableDatabase().query("folders", null, where, args, null, null,
                "CASE type WHEN 'SAVED' THEN 0 WHEN 'FORUM_GROUP' THEN 1 WHEN 'CHANNEL' THEN 2 ELSE 3 END, name ASC")) {
            while (c.moveToNext()) {
                list.add(readFolder(c));
            }
        }
        return list;
    }

    public List<FolderRow> getUploadTargetFolders() {
        List<FolderRow> list = new ArrayList<>();
        try (Cursor c = getReadableDatabase().query("folders", null,
                "type IN ('SAVED','CHANNEL','TOPIC')", null, null, null, "name ASC")) {
            while (c.moveToNext()) {
                list.add(readFolder(c));
            }
        }
        return list;
    }

    public FolderRow getFolder(String folderId) {
        try (Cursor c = getReadableDatabase().query("folders", null, "folder_id=?",
                new String[]{folderId}, null, null, null)) {
            if (c.moveToFirst()) return readFolder(c);
        }
        return null;
    }

    private FolderRow readFolder(Cursor c) {
        FolderRow f = new FolderRow();
        f.folderId = c.getString(c.getColumnIndexOrThrow("folder_id"));
        f.chatId = c.getLong(c.getColumnIndexOrThrow("chat_id"));
        f.threadId = c.getLong(c.getColumnIndexOrThrow("thread_id"));
        f.name = c.getString(c.getColumnIndexOrThrow("name"));
        f.type = c.getString(c.getColumnIndexOrThrow("type"));
        f.parentId = c.getString(c.getColumnIndexOrThrow("parent_id"));
        f.showInSaf = c.getInt(c.getColumnIndexOrThrow("show_in_saf")) == 1;
        return f;
    }

    public void upsertFile(FileRow f) {
        ContentValues cv = new ContentValues();
        cv.put("doc_id", f.docId);
        cv.put("folder_id", f.folderId);
        cv.put("chat_id", f.chatId);
        cv.put("thread_id", f.threadId);
        cv.put("message_id", f.messageId);
        cv.put("file_id", f.fileId);
        cv.put("remote_unique_id", f.remoteUniqueId);
        cv.put("name", f.name);
        cv.put("mime_type", f.mimeType);
        cv.put("size_bytes", f.sizeBytes);
        cv.put("media_type", f.mediaType);
        cv.put("duration_sec", f.durationSec);
        cv.put("thumb_file_id", f.thumbFileId);
        cv.put("local_path", f.localPath);
        cv.put("thumb_path", f.thumbPath);
        cv.put("starred", f.starred ? 1 : 0);
        cv.put("created_at", f.createdAt);
        getWritableDatabase().insertWithOnConflict("cloud_files", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
    }

    public List<FileRow> getFilesInFolder(String folderId) {
        List<FileRow> list = new ArrayList<>();
        try (Cursor c = getReadableDatabase().query("cloud_files", null, "folder_id=?",
                new String[]{folderId}, null, null, "created_at DESC")) {
            while (c.moveToNext()) list.add(readFile(c));
        }
        return list;
    }

    public List<FileRow> getGalleryMedia(String filterType) {
        List<FileRow> list = new ArrayList<>();
        String where = "media_type IN ('PHOTO','VIDEO')";
        if ("PHOTO".equals(filterType)) where = "media_type='PHOTO'";
        else if ("VIDEO".equals(filterType)) where = "media_type='VIDEO'";
        else if ("STARRED".equals(filterType)) where = "starred=1";
        try (Cursor c = getReadableDatabase().query("cloud_files", null, where,
                null, null, null, "created_at DESC")) {
            while (c.moveToNext()) list.add(readFile(c));
        }
        return list;
    }

    public List<FileRow> searchFiles(String query) {
        List<FileRow> list = new ArrayList<>();
        try (Cursor c = getReadableDatabase().query("cloud_files", null, "name LIKE ?",
                new String[]{"%" + query + "%"}, null, null, "created_at DESC LIMIT 100")) {
            while (c.moveToNext()) list.add(readFile(c));
        }
        return list;
    }

    public FileRow getFile(String docId) {
        try (Cursor c = getReadableDatabase().query("cloud_files", null, "doc_id=?",
                new String[]{docId}, null, null, null)) {
            if (c.moveToFirst()) return readFile(c);
        }
        return null;
    }

    public void deleteFileRecord(String docId) {
        getWritableDatabase().delete("cloud_files", "doc_id=?", new String[]{docId});
    }

    public void setStarred(String docId, boolean starred) {
        ContentValues cv = new ContentValues();
        cv.put("starred", starred ? 1 : 0);
        getWritableDatabase().update("cloud_files", cv, "doc_id=?", new String[]{docId});
    }

    public StorageStats getStorageStats() {
        StorageStats stats = new StorageStats();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT media_type, COUNT(*), COALESCE(SUM(size_bytes),0) FROM cloud_files GROUP BY media_type", null)) {
            while (c.moveToNext()) {
                String t = c.getString(0);
                int cnt = c.getInt(1);
                long bytes = c.getLong(2);
                stats.totalBytes += bytes;
                if ("PHOTO".equals(t)) stats.photoCount += cnt;
                else if ("VIDEO".equals(t)) stats.videoCount += cnt;
                else stats.docCount += cnt;
            }
        }
        return stats;
    }

    private FileRow readFile(Cursor c) {
        FileRow f = new FileRow();
        f.docId = c.getString(c.getColumnIndexOrThrow("doc_id"));
        f.folderId = c.getString(c.getColumnIndexOrThrow("folder_id"));
        f.chatId = c.getLong(c.getColumnIndexOrThrow("chat_id"));
        f.threadId = c.getLong(c.getColumnIndexOrThrow("thread_id"));
        f.messageId = c.getLong(c.getColumnIndexOrThrow("message_id"));
        f.fileId = c.getInt(c.getColumnIndexOrThrow("file_id"));
        f.remoteUniqueId = c.getString(c.getColumnIndexOrThrow("remote_unique_id"));
        f.name = c.getString(c.getColumnIndexOrThrow("name"));
        f.mimeType = c.getString(c.getColumnIndexOrThrow("mime_type"));
        f.sizeBytes = c.getLong(c.getColumnIndexOrThrow("size_bytes"));
        f.mediaType = c.getString(c.getColumnIndexOrThrow("media_type"));
        f.durationSec = c.getInt(c.getColumnIndexOrThrow("duration_sec"));
        f.thumbFileId = c.getInt(c.getColumnIndexOrThrow("thumb_file_id"));
        f.localPath = c.getString(c.getColumnIndexOrThrow("local_path"));
        f.thumbPath = c.getString(c.getColumnIndexOrThrow("thumb_path"));
        f.starred = c.getInt(c.getColumnIndexOrThrow("starred")) == 1;
        f.createdAt = c.getLong(c.getColumnIndexOrThrow("created_at"));
        return f;
    }

    public boolean isDuplicateKey(String fileKey) {
        try (Cursor c = getReadableDatabase().query("uploaded_hashes", new String[]{"file_key"},
                "file_key=?", new String[]{fileKey}, null, null, null)) {
            return c.moveToFirst();
        }
    }

    public void markUploadedKey(String fileKey) {
        ContentValues cv = new ContentValues();
        cv.put("file_key", fileKey);
        cv.put("uploaded_at", System.currentTimeMillis());
        getWritableDatabase().insertWithOnConflict("uploaded_hashes", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
    }

    public void addBackupRule(String treeUri, String localName, String folderId, String folderName) {
        ContentValues cv = new ContentValues();
        cv.put("local_tree_uri", treeUri);
        cv.put("local_name", localName);
        cv.put("target_folder_id", folderId);
        cv.put("target_folder_name", folderName);
        cv.put("enabled", 1);
        getWritableDatabase().insert("backup_rules", null, cv);
    }

    public List<BackupRuleRow> getBackupRules() {
        List<BackupRuleRow> list = new ArrayList<>();
        try (Cursor c = getReadableDatabase().query("backup_rules", null, null, null, null, null, "rule_id DESC")) {
            while (c.moveToNext()) {
                BackupRuleRow r = new BackupRuleRow();
                r.ruleId = c.getLong(c.getColumnIndexOrThrow("rule_id"));
                r.localTreeUri = c.getString(c.getColumnIndexOrThrow("local_tree_uri"));
                r.localName = c.getString(c.getColumnIndexOrThrow("local_name"));
                r.targetFolderId = c.getString(c.getColumnIndexOrThrow("target_folder_id"));
                r.targetFolderName = c.getString(c.getColumnIndexOrThrow("target_folder_name"));
                r.enabled = c.getInt(c.getColumnIndexOrThrow("enabled")) == 1;
                list.add(r);
            }
        }
        return list;
    }

    public void deleteBackupRule(long ruleId) {
        getWritableDatabase().delete("backup_rules", "rule_id=?", new String[]{String.valueOf(ruleId)});
    }

    public void clearAllData() {
        SQLiteDatabase db = getWritableDatabase();
        db.delete("folders", null, null);
        db.delete("cloud_files", null, null);
        db.delete("uploaded_hashes", null, null);
    }
}
