package com.iiisoft.tcloud.provider;

import android.content.res.AssetFileDescriptor;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.graphics.Point;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract.Document;
import android.provider.DocumentsContract.Root;
import android.provider.DocumentsProvider;

import com.iiisoft.tcloud.R;
import com.iiisoft.tcloud.db.TCloudDb;
import com.iiisoft.tcloud.td.TdManager;

import java.io.File;
import java.io.FileNotFoundException;
import java.util.List;

public class TCloudDocumentsProvider extends DocumentsProvider {
    private static final String ROOT_ID = "iii_tcloud_root";
    private static final String ROOT_DOC_ID = "root";

    private static final String[] DEFAULT_ROOT_PROJECTION = {
            Root.COLUMN_ROOT_ID,
            Root.COLUMN_MIME_TYPES,
            Root.COLUMN_FLAGS,
            Root.COLUMN_ICON,
            Root.COLUMN_TITLE,
            Root.COLUMN_SUMMARY,
            Root.COLUMN_DOCUMENT_ID
    };

    private static final String[] DEFAULT_DOCUMENT_PROJECTION = {
            Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_MIME_TYPE,
            Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_LAST_MODIFIED,
            Document.COLUMN_FLAGS,
            Document.COLUMN_SIZE
    };

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Cursor queryRoots(String[] projection) {
        MatrixCursor result = new MatrixCursor(projection != null ? projection : DEFAULT_ROOT_PROJECTION);
        TdManager td = TdManager.getInstance(getContext());
        String summary = "READY".equals(td.getAuthState()) && !td.getUserDisplayName().isEmpty()
                ? td.getUserDisplayName()
                : "Telegram Cloud (Tap to setup)";

        MatrixCursor.RowBuilder row = result.newRow();
        row.add(Root.COLUMN_ROOT_ID, ROOT_ID);
        row.add(Root.COLUMN_DOCUMENT_ID, ROOT_DOC_ID);
        row.add(Root.COLUMN_TITLE, "III TCloud");
        row.add(Root.COLUMN_SUMMARY, summary);
        row.add(Root.COLUMN_FLAGS, Root.FLAG_SUPPORTS_RECENTS | Root.FLAG_SUPPORTS_SEARCH);
        row.add(Root.COLUMN_MIME_TYPES, "*/*");
        row.add(Root.COLUMN_ICON, R.drawable.ic_tcloud_launcher);
        return result;
    }

    @Override
    public Cursor queryDocument(String documentId, String[] projection) throws FileNotFoundException {
        MatrixCursor result = new MatrixCursor(projection != null ? projection : DEFAULT_DOCUMENT_PROJECTION);
        TCloudDb db = TCloudDb.getInstance(getContext());

        if (ROOT_DOC_ID.equals(documentId)) {
            addFolderRow(result, ROOT_DOC_ID, "III TCloud");
        } else if (documentId.startsWith("folder_")) {
            String folderId = documentId.substring("folder_".length());
            TCloudDb.FolderRow f = db.getFolder(folderId);
            if (f == null) throw new FileNotFoundException("Folder not found: " + documentId);
            addFolderRow(result, documentId, f.name);
        } else {
            TCloudDb.FileRow f = db.getFile(documentId);
            if (f == null) throw new FileNotFoundException("File not found: " + documentId);
            addFileRow(result, f);
        }
        return result;
    }

    @Override
    public Cursor queryChildDocuments(String parentDocumentId, String[] projection, String sortOrder) throws FileNotFoundException {
        MatrixCursor result = new MatrixCursor(projection != null ? projection : DEFAULT_DOCUMENT_PROJECTION);
        TCloudDb db = TCloudDb.getInstance(getContext());
        TdManager.getInstance(getContext()); // Ensure TDLib client initialized

        if (ROOT_DOC_ID.equals(parentDocumentId)) {
            List<TCloudDb.FolderRow> roots = db.getRootFolders(true);
            for (TCloudDb.FolderRow f : roots) {
                addFolderRow(result, "folder_" + f.folderId, f.name);
            }
        } else if (parentDocumentId.startsWith("folder_")) {
            String folderId = parentDocumentId.substring("folder_".length());
            List<TCloudDb.FolderRow> subFolders = db.getChildFolders(folderId, true);
            for (TCloudDb.FolderRow sf : subFolders) {
                addFolderRow(result, "folder_" + sf.folderId, sf.name);
            }
            List<TCloudDb.FileRow> files = db.getFilesInFolder(folderId);
            for (TCloudDb.FileRow file : files) {
                addFileRow(result, file);
            }
        }
        return result;
    }

    @Override
    public Cursor querySearchDocuments(String rootId, String query, String[] projection) {
        MatrixCursor result = new MatrixCursor(projection != null ? projection : DEFAULT_DOCUMENT_PROJECTION);
        List<TCloudDb.FileRow> matches = TCloudDb.getInstance(getContext()).searchFiles(query);
        for (TCloudDb.FileRow f : matches) {
            addFileRow(result, f);
        }
        return result;
    }

    @Override
    public Cursor queryRecentDocuments(String rootId, String[] projection) {
        MatrixCursor result = new MatrixCursor(projection != null ? projection : DEFAULT_DOCUMENT_PROJECTION);
        List<TCloudDb.FileRow> recents = TCloudDb.getInstance(getContext()).getGalleryMedia("ALL");
        int limit = Math.min(30, recents.size());
        for (int i = 0; i < limit; i++) {
            addFileRow(result, recents.get(i));
        }
        return result;
    }

    @Override
    public AssetFileDescriptor openDocumentThumbnail(String documentId, Point sizeHint, CancellationSignal signal) throws FileNotFoundException {
        TCloudDb.FileRow f = TCloudDb.getInstance(getContext()).getFile(documentId);
        if (f == null) throw new FileNotFoundException("No file for thumbnail");

        File thumbFile = null;
        if (f.thumbPath != null && !f.thumbPath.isEmpty()) {
            File candidate = new File(f.thumbPath);
            if (candidate.exists()) thumbFile = candidate;
        }
        if (thumbFile == null && f.thumbFileId != 0) {
            thumbFile = TdManager.getInstance(getContext()).downloadFileSync(f.thumbFileId, 10);
        }
        if (thumbFile == null || !thumbFile.exists()) {
            throw new FileNotFoundException("Thumbnail unavailable");
        }
        ParcelFileDescriptor pfd = ParcelFileDescriptor.open(thumbFile, ParcelFileDescriptor.MODE_READ_ONLY);
        return new AssetFileDescriptor(pfd, 0, AssetFileDescriptor.UNKNOWN_LENGTH);
    }

    @Override
    public ParcelFileDescriptor openDocument(String documentId, String mode, CancellationSignal signal) throws FileNotFoundException {
        TCloudDb.FileRow f = TCloudDb.getInstance(getContext()).getFile(documentId);
        if (f == null) throw new FileNotFoundException("File not found");

        File local = null;
        if (f.localPath != null && !f.localPath.isEmpty()) {
            File candidate = new File(f.localPath);
            if (candidate.exists() && candidate.length() >= f.sizeBytes) {
                local = candidate;
            }
        }
        if (local == null) {
            local = TdManager.getInstance(getContext()).downloadFileSync(f.fileId, 32);
        }
        if (local == null || !local.exists()) {
            throw new FileNotFoundException("Could not download file from Telegram");
        }
        return ParcelFileDescriptor.open(local, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    private void addFolderRow(MatrixCursor cursor, String docId, String name) {
        MatrixCursor.RowBuilder row = cursor.newRow();
        row.add(Document.COLUMN_DOCUMENT_ID, docId);
        row.add(Document.COLUMN_DISPLAY_NAME, name);
        row.add(Document.COLUMN_MIME_TYPE, Document.MIME_TYPE_DIR);
        row.add(Document.COLUMN_FLAGS, 0);
        row.add(Document.COLUMN_SIZE, 0L);
        row.add(Document.COLUMN_LAST_MODIFIED, System.currentTimeMillis());
    }

    private void addFileRow(MatrixCursor cursor, TCloudDb.FileRow f) {
        int flags = 0;
        if (f.thumbFileId != 0 || "PHOTO".equals(f.mediaType) || "VIDEO".equals(f.mediaType)) {
            flags |= Document.FLAG_SUPPORTS_THUMBNAIL;
        }
        MatrixCursor.RowBuilder row = cursor.newRow();
        row.add(Document.COLUMN_DOCUMENT_ID, f.docId);
        row.add(Document.COLUMN_DISPLAY_NAME, f.name);
        row.add(Document.COLUMN_MIME_TYPE, f.mimeType);
        row.add(Document.COLUMN_FLAGS, flags);
        row.add(Document.COLUMN_SIZE, f.sizeBytes);
        row.add(Document.COLUMN_LAST_MODIFIED, f.createdAt * 1000L);
    }
}
