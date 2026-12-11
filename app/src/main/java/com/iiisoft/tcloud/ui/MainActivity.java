package com.iiisoft.tcloud.ui;

import android.app.AlertDialog;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.provider.OpenableColumns;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.documentfile.provider.DocumentFile;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.work.Constraints;
import androidx.work.ExistingPeriodicWorkPolicy;
import androidx.work.NetworkType;
import androidx.work.OneTimeWorkRequest;
import androidx.work.PeriodicWorkRequest;
import androidx.work.WorkManager;

import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.iiisoft.tcloud.R;
import com.iiisoft.tcloud.backup.AutoBackupWorker;
import com.iiisoft.tcloud.db.TCloudDb;
import com.iiisoft.tcloud.td.TdManager;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

public class MainActivity extends AppCompatActivity implements TdManager.Listener {
    private TdManager td;
    private TCloudDb db;
    private final ExecutorService bgExec = Executors.newSingleThreadExecutor();

    private View layoutAuth, layoutMain;
    private View boxApi, boxPhone, boxCode, boxPassword;
    private TextView tvAuthStatus;
    private EditText etApiId, etApiHash, etPhone, etCode, etPassword;

    private View topBar, selectionBar;
    private TextView tvSelCount;
    private View panelGallery, panelFolders, panelBackup, panelSettings;
    private TextView tvTotalGb, tvCounts, tvBreadcrumb, btnFolderBack, tvSetAccount, tvSetCloudStats;
    private View downloadBanner;
    private TextView tvDlTitle, tvDlPercent;
    private ProgressBar pbDownload;
    private TextView chipAll, chipPhotos, chipVideos, chipStarred;

    private final List<TCloudDb.FileRow> galleryList = new ArrayList<>();
    private GalleryAdapter galleryAdapter;
    private String galleryFilter = "ALL";

    private final List<DriveAdapter.Entry> folderEntries = new ArrayList<>();
    private DriveAdapter driveAdapter;
    private TCloudDb.FolderRow currentFolder = null;

    private final List<TCloudDb.BackupRuleRow> backupRules = new ArrayList<>();
    private BackupRuleAdapter backupAdapter;

    private int activeTab = 0; // 0=Gallery, 1=Folders, 2=Backup, 3=Settings
    private BottomNavigationView bottomNav;
    private long lastBackPressMs = 0;

    private ActivityResultLauncher<String[]> uploadPickerLauncher;
    private ActivityResultLauncher<Uri> folderTreeLauncher;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        db = TCloudDb.getInstance(this);
        td = TdManager.getInstance(this);

        bindViews();
        setupLaunchers();
        setupRecyclers();

        td.addListener(this);
        onAuthStateChanged(td.getAuthState());
        handleIncomingShare(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handleIncomingShare(intent);
    }

    @Override
    public void onBackPressed() {
        if (selectionBar != null && selectionBar.getVisibility() == View.VISIBLE) {
            clearSelections();
            return;
        }
        if (activeTab == 1 && currentFolder != null) {
            navigateFolderBack();
            return;
        }
        if (activeTab != 0 && bottomNav != null) {
            bottomNav.setSelectedItemId(R.id.nav_gallery);
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastBackPressMs < 2000) {
            super.onBackPressed();
        } else {
            lastBackPressMs = now;
            Toast.makeText(this, "Press back again to exit", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onDestroy() {
        td.removeListener(this);
        super.onDestroy();
    }

    private void bindViews() {
        layoutAuth = findViewById(R.id.layout_auth);
        layoutMain = findViewById(R.id.layout_main);
        boxApi = findViewById(R.id.box_api);
        boxPhone = findViewById(R.id.box_phone);
        boxCode = findViewById(R.id.box_code);
        boxPassword = findViewById(R.id.box_password);
        tvAuthStatus = findViewById(R.id.tv_auth_status);

        etApiId = findViewById(R.id.et_api_id);
        etApiHash = findViewById(R.id.et_api_hash);
        etPhone = findViewById(R.id.et_phone);
        etCode = findViewById(R.id.et_code);
        etPassword = findViewById(R.id.et_password);

        findViewById(R.id.btn_save_api).setOnClickListener(v -> {
            try {
                int id = Integer.parseInt(etApiId.getText().toString().trim());
                String hash = etApiHash.getText().toString().trim();
                if (id > 0 && hash.length() >= 10) {
                    td.saveApiCredentials(id, hash);
                } else {
                    Toast.makeText(this, "Please enter a valid API ID & Hash", Toast.LENGTH_SHORT).show();
                }
            } catch (Exception e) {
                Toast.makeText(this, "API ID must be a number", Toast.LENGTH_SHORT).show();
            }
        });

        findViewById(R.id.btn_send_phone).setOnClickListener(v -> {
            String phone = etPhone.getText().toString().trim();
            if (!phone.isEmpty()) td.sendPhoneNumber(phone);
        });
        findViewById(R.id.btn_verify_code).setOnClickListener(v -> {
            String code = etCode.getText().toString().trim();
            if (!code.isEmpty()) td.sendOtpCode(code);
        });
        findViewById(R.id.btn_verify_password).setOnClickListener(v -> {
            String pw = etPassword.getText().toString();
            if (!pw.isEmpty()) td.sendPassword(pw);
        });

        topBar = findViewById(R.id.top_bar);
        selectionBar = findViewById(R.id.selection_bar);
        tvSelCount = findViewById(R.id.tv_sel_count);

        panelGallery = findViewById(R.id.panel_gallery);
        panelFolders = findViewById(R.id.panel_folders);
        panelBackup = findViewById(R.id.panel_backup);
        panelSettings = findViewById(R.id.panel_settings);

        tvTotalGb = findViewById(R.id.tv_total_gb);
        tvCounts = findViewById(R.id.tv_counts);
        tvBreadcrumb = findViewById(R.id.tv_breadcrumb);
        btnFolderBack = findViewById(R.id.btn_folder_back);
        tvSetAccount = findViewById(R.id.tv_set_account);
        tvSetCloudStats = findViewById(R.id.tv_set_cloud_stats);
        downloadBanner = findViewById(R.id.download_banner);
        tvDlTitle = findViewById(R.id.tv_dl_title);
        tvDlPercent = findViewById(R.id.tv_dl_percent);
        pbDownload = findViewById(R.id.pb_download);

        chipAll = findViewById(R.id.chip_all);
        chipPhotos = findViewById(R.id.chip_photos);
        chipVideos = findViewById(R.id.chip_videos);
        chipStarred = findViewById(R.id.chip_starred);

        chipAll.setOnClickListener(v -> setGalleryFilter("ALL"));
        chipPhotos.setOnClickListener(v -> setGalleryFilter("PHOTO"));
        chipVideos.setOnClickListener(v -> setGalleryFilter("VIDEO"));
        chipStarred.setOnClickListener(v -> setGalleryFilter("STARRED"));

        findViewById(R.id.btn_sync).setOnClickListener(v -> {
            td.syncChatsAndTopics();
            Toast.makeText(this, "Syncing Telegram Cloud...", Toast.LENGTH_SHORT).show();
        });
        findViewById(R.id.btn_upload).setOnClickListener(v -> uploadPickerLauncher.launch(new String[]{"*/*"}));
        findViewById(R.id.btn_search).setOnClickListener(v -> showSearchDialog());
        findViewById(R.id.btn_new_folder).setOnClickListener(v -> showNewFolderDialog());
        btnFolderBack.setOnClickListener(v -> navigateFolderBack());

        findViewById(R.id.btn_sel_cancel).setOnClickListener(v -> clearSelections());
        findViewById(R.id.btn_sel_all).setOnClickListener(v -> {
            if (activeTab == 0) galleryAdapter.selectAll();
            else if (activeTab == 1) driveAdapter.selectAllFiles();
        });
        findViewById(R.id.btn_sel_copy).setOnClickListener(v -> promptCopyOrMove(false));
        findViewById(R.id.btn_sel_move).setOnClickListener(v -> promptCopyOrMove(true));
        findViewById(R.id.btn_sel_download).setOnClickListener(v -> downloadSelectedFiles());
        findViewById(R.id.btn_sel_del).setOnClickListener(v -> confirmDeleteSelected());

        findViewById(R.id.btn_add_backup_rule).setOnClickListener(v -> folderTreeLauncher.launch(null));
        findViewById(R.id.btn_run_backup).setOnClickListener(v -> {
            WorkManager.getInstance(this).enqueue(new OneTimeWorkRequest.Builder(AutoBackupWorker.class).build());
            Toast.makeText(this, "Backup started in background...", Toast.LENGTH_SHORT).show();
        });

        findViewById(R.id.btn_logout).setOnClickListener(v -> td.logout());
        Switch swWifi = findViewById(R.id.sw_wifi_only);
        swWifi.setChecked(td.getPrefs().getBoolean("wifi_only", true));
        swWifi.setOnCheckedChangeListener((b, checked) -> {
            td.getPrefs().edit().putBoolean("wifi_only", checked).apply();
            scheduleAutoBackup();
        });
        findViewById(R.id.btn_clear_cache).setOnClickListener(v -> clearCache());
        findViewById(R.id.btn_open_channel).setOnClickListener(v ->
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://t.me/iiisoft"))));

        BottomNavigationView nav = findViewById(R.id.bottom_nav);
        bottomNav = nav;
        nav.setOnItemSelectedListener(item -> {
            clearSelections();
            int id = item.getItemId();
            if (id == R.id.nav_gallery) switchTab(0);
            else if (id == R.id.nav_folders) switchTab(1);
            else if (id == R.id.nav_backup) switchTab(2);
            else if (id == R.id.nav_settings) switchTab(3);
            return true;
        });
    }

    private void switchTab(int tab) {
        activeTab = tab;
        panelGallery.setVisibility(tab == 0 ? View.VISIBLE : View.GONE);
        panelFolders.setVisibility(tab == 1 ? View.VISIBLE : View.GONE);
        panelBackup.setVisibility(tab == 2 ? View.VISIBLE : View.GONE);
        panelSettings.setVisibility(tab == 3 ? View.VISIBLE : View.GONE);
        refreshCurrentTab();
    }

    private void setupLaunchers() {
        uploadPickerLauncher = registerForActivityResult(new ActivityResultContracts.OpenMultipleDocuments(), uris -> {
            if (uris != null && !uris.isEmpty()) {
                if (activeTab == 1 && currentFolder != null && !"FORUM_GROUP".equals(currentFolder.type)) {
                    uploadUrisToFolder(uris, currentFolder);
                } else {
                    promptTargetFolderAndUpload(uris);
                }
            }
        });

        folderTreeLauncher = registerForActivityResult(new ActivityResultContracts.OpenDocumentTree(), treeUri -> {
            if (treeUri != null) {
                getContentResolver().takePersistableUriPermission(treeUri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION);
                DocumentFile df = DocumentFile.fromTreeUri(this, treeUri);
                String localName = df != null && df.getName() != null ? df.getName() : "Folder";
                promptFolderForBackupRule(treeUri.toString(), localName);
            }
        });
    }

    private void setupRecyclers() {
        RecyclerView rvGallery = findViewById(R.id.rv_gallery);
        rvGallery.setLayoutManager(new GridLayoutManager(this, 3));
        galleryAdapter = new GalleryAdapter(this, galleryList, new GalleryAdapter.Listener() {
            @Override
            public void onItemClick(TCloudDb.FileRow item) {
                showFileActionsDialog(item);
            }
            @Override
            public void onSelectionChanged(int count) {
                updateSelectionBar(count);
            }
        });
        rvGallery.setAdapter(galleryAdapter);

        RecyclerView rvFolders = findViewById(R.id.rv_folders);
        rvFolders.setLayoutManager(new LinearLayoutManager(this));
        driveAdapter = new DriveAdapter(folderEntries, new DriveAdapter.Listener() {
            @Override
            public void onFolderClick(TCloudDb.FolderRow folder) {
                currentFolder = folder;
                refreshFolders();
                if ("FORUM_GROUP".equals(folder.type)) {
                    td.loadForumTopics(folder.chatId, folder.folderId);
                } else {
                    td.syncFolderMessages(folder.chatId, folder.threadId, folder.folderId);
                }
            }
            @Override
            public void onFolderLongClick(TCloudDb.FolderRow folder) {
                showFolderOptionsDialog(folder);
            }
            @Override
            public void onFileClick(TCloudDb.FileRow file) {
                showFileActionsDialog(file);
            }
            @Override
            public void onSelectionChanged(int count) {
                updateSelectionBar(count);
            }
        });
        rvFolders.setAdapter(driveAdapter);

        RecyclerView rvBackup = findViewById(R.id.rv_backup_rules);
        rvBackup.setLayoutManager(new LinearLayoutManager(this));
        backupAdapter = new BackupRuleAdapter(backupRules, rule -> {
            db.deleteBackupRule(rule.ruleId);
            refreshBackupRules();
        });
        rvBackup.setAdapter(backupAdapter);
    }

    @Override
    public void onAuthStateChanged(String state) {
        if ("READY".equals(state)) {
            layoutAuth.setVisibility(View.GONE);
            layoutMain.setVisibility(View.VISIBLE);
            tvSetAccount.setText(td.getUserDisplayName() + "\n" + td.getUserPhone());
            refreshCurrentTab();
            scheduleAutoBackup();
        } else {
            layoutMain.setVisibility(View.GONE);
            layoutAuth.setVisibility(View.VISIBLE);
            boxApi.setVisibility("WAIT_API".equals(state) ? View.VISIBLE : View.GONE);
            boxPhone.setVisibility("WAIT_PHONE".equals(state) ? View.VISIBLE : View.GONE);
            boxCode.setVisibility("WAIT_CODE".equals(state) ? View.VISIBLE : View.GONE);
            boxPassword.setVisibility("WAIT_PASSWORD".equals(state) ? View.VISIBLE : View.GONE);
            tvAuthStatus.setText("Status: " + state);
        }
    }

    @Override
    public void onDataUpdated() {
        refreshCurrentTab();
    }

    @Override
    public void onError(String message) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
    }

    private void refreshCurrentTab() {
        if (!"READY".equals(td.getAuthState())) return;
        tvSetAccount.setText(td.getUserDisplayName() + "\n" + td.getUserPhone());
        TCloudDb.StorageStats st = db.getStorageStats();
        long totalFiles = st.photoCount + st.videoCount + st.docCount;
        tvSetCloudStats.setText("Cloud Usage: " + totalFiles + " files • " + DriveAdapter.formatSize(st.totalBytes));
        if (activeTab == 0) refreshGallery();
        else if (activeTab == 1) refreshFolders();
        else if (activeTab == 2) refreshBackupRules();
    }

    private void setGalleryFilter(String f) {
        galleryFilter = f;
        chipAll.setBackgroundResource("ALL".equals(f) ? R.drawable.bg_btn_cyan : R.drawable.bg_btn_dark);
        chipAll.setTextColor("ALL".equals(f) ? 0xFF090D16 : 0xFFF1F5F9);
        chipPhotos.setBackgroundResource("PHOTO".equals(f) ? R.drawable.bg_btn_cyan : R.drawable.bg_btn_dark);
        chipPhotos.setTextColor("PHOTO".equals(f) ? 0xFF090D16 : 0xFFF1F5F9);
        chipVideos.setBackgroundResource("VIDEO".equals(f) ? R.drawable.bg_btn_cyan : R.drawable.bg_btn_dark);
        chipVideos.setTextColor("VIDEO".equals(f) ? 0xFF090D16 : 0xFFF1F5F9);
        chipStarred.setBackgroundResource("STARRED".equals(f) ? R.drawable.bg_btn_cyan : R.drawable.bg_btn_dark);
        chipStarred.setTextColor("STARRED".equals(f) ? 0xFF090D16 : 0xFFF5B041);
        refreshGallery();
    }

    private void refreshGallery() {
        TCloudDb.StorageStats stats = db.getStorageStats();
        tvTotalGb.setText(DriveAdapter.formatSize(stats.totalBytes));
        tvCounts.setText(String.format(Locale.US, "%d Photos • %d Videos • %d Docs",
                stats.photoCount, stats.videoCount, stats.docCount));

        galleryList.clear();
        galleryList.addAll(db.getGalleryMedia(galleryFilter));
        galleryAdapter.notifyDataSetChanged();
    }

    private void refreshFolders() {
        folderEntries.clear();
        if (currentFolder == null) {
            btnFolderBack.setVisibility(View.GONE);
            tvBreadcrumb.setText("Cloud Folders (Channels & Topics)");
            for (TCloudDb.FolderRow f : db.getRootFolders(false)) {
                folderEntries.add(new DriveAdapter.Entry(f));
            }
        } else {
            btnFolderBack.setVisibility(View.VISIBLE);
            tvBreadcrumb.setText(currentFolder.name);
            for (TCloudDb.FolderRow sf : db.getChildFolders(currentFolder.folderId, false)) {
                folderEntries.add(new DriveAdapter.Entry(sf));
            }
            for (TCloudDb.FileRow file : db.getFilesInFolder(currentFolder.folderId)) {
                folderEntries.add(new DriveAdapter.Entry(file));
            }
        }
        driveAdapter.notifyDataSetChanged();
    }

    private void navigateFolderBack() {
        if (currentFolder == null) return;
        if (currentFolder.parentId != null) {
            currentFolder = db.getFolder(currentFolder.parentId);
        } else {
            currentFolder = null;
        }
        refreshFolders();
    }

    private void refreshBackupRules() {
        backupRules.clear();
        backupRules.addAll(db.getBackupRules());
        backupAdapter.notifyDataSetChanged();
    }

    private void updateSelectionBar(int count) {
        if (count > 0) {
            topBar.setVisibility(View.GONE);
            selectionBar.setVisibility(View.VISIBLE);
            tvSelCount.setText(count + " selected");
        } else {
            selectionBar.setVisibility(View.GONE);
            topBar.setVisibility(View.VISIBLE);
        }
    }

    private void clearSelections() {
        galleryAdapter.clearSelection();
        driveAdapter.clearSelection();
        updateSelectionBar(0);
    }

    private List<TCloudDb.FileRow> getSelectedFiles() {
        return activeTab == 0 ? galleryAdapter.getSelectedItems() : driveAdapter.getSelectedFiles();
    }

    private void promptCopyOrMove(boolean isMove) {
        List<TCloudDb.FileRow> selected = getSelectedFiles();
        if (selected.isEmpty()) return;
        List<TCloudDb.FolderRow> targets = db.getUploadTargetFolders();
        if (targets.isEmpty()) return;

        String[] names = new String[targets.size()];
        for (int i = 0; i < targets.size(); i++) names[i] = targets.get(i).name + " (" + targets.get(i).type + ")";

        new AlertDialog.Builder(this)
                .setTitle(isMove ? "Move to Folder" : "Copy to Folder")
                .setItems(names, (d, which) -> {
                    td.copyOrMoveFiles(selected, targets.get(which), isMove, () -> {
                        clearSelections();
                        Toast.makeText(this, isMove ? "Moved!" : "Copied!", Toast.LENGTH_SHORT).show();
                    });
                })
                .show();
    }

    private void confirmDeleteSelected() {
        List<TCloudDb.FileRow> selected = getSelectedFiles();
        if (selected.isEmpty()) return;
        new AlertDialog.Builder(this)
                .setTitle("Delete " + selected.size() + " item(s)?")
                .setMessage("Files will be permanently deleted from your Telegram Cloud.")
                .setPositiveButton("Delete", (d, w) -> {
                    td.deleteFiles(selected, () -> {
                        clearSelections();
                        Toast.makeText(this, "Deleted", Toast.LENGTH_SHORT).show();
                    });
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void downloadSelectedFiles() {
        List<TCloudDb.FileRow> selected = new ArrayList<>(getSelectedFiles());
        if (selected.isEmpty()) return;
        clearSelections();
        downloadFilesToPhone(selected);
    }

    private void downloadFilesToPhone(List<TCloudDb.FileRow> files) {
        if (files == null || files.isEmpty()) return;
        Toast.makeText(this, "Downloading " + files.size() + " file(s)...", Toast.LENGTH_SHORT).show();
        bgExec.execute(() -> {
            File outDir = new File(Environment.getExternalStoragePublicDirectory(
                    Environment.DIRECTORY_DOWNLOADS), "III_TCloud");
            if (!outDir.exists()) outDir.mkdirs();

            int savedCount = 0;
            String lastSavedName = "";
            for (int i = 0; i < files.size(); i++) {
                TCloudDb.FileRow f = files.get(i);
                int idx = i + 1;
                runOnUiThread(() -> {
                    downloadBanner.setVisibility(View.VISIBLE);
                    tvDlTitle.setText(files.size() > 1
                            ? "Downloading (" + idx + "/" + files.size() + "): " + f.name
                            : "Downloading: " + f.name);
                    tvDlPercent.setText("0%");
                    pbDownload.setProgress(0);
                });

                File local = td.downloadFileSync(f.fileId, 32, (fid, done, total, pct) -> {
                    pbDownload.setProgress(pct);
                    String sizeInfo = total > 0
                            ? pct + "% • " + DriveAdapter.formatSize(done) + " / " + DriveAdapter.formatSize(total)
                            : pct + "%";
                    tvDlPercent.setText(sizeInfo);
                });

                if (local != null && local.exists()) {
                    File dst = new File(outDir, f.name);
                    try (InputStream is = new java.io.FileInputStream(local);
                         OutputStream os = new FileOutputStream(dst)) {
                        byte[] buf = new byte[16384];
                        int n;
                        while ((n = is.read(buf)) > 0) os.write(buf, 0, n);
                        savedCount++;
                        lastSavedName = f.name;
                    } catch (Exception ignored) {}
                }
            }

            int finalSaved = savedCount;
            String finalName = lastSavedName;
            runOnUiThread(() -> {
                downloadBanner.setVisibility(View.GONE);
                if (finalSaved == 1) {
                    Toast.makeText(this, "Saved: Download/III_TCloud/" + finalName, Toast.LENGTH_LONG).show();
                } else if (finalSaved > 1) {
                    Toast.makeText(this, "Saved " + finalSaved + " files to Download/III_TCloud/", Toast.LENGTH_LONG).show();
                } else {
                    Toast.makeText(this, "Download failed", Toast.LENGTH_SHORT).show();
                }
            });
        });
    }

    private void showFolderOptionsDialog(TCloudDb.FolderRow folder) {
        if ("SAVED".equals(folder.type)) {
            Toast.makeText(this, "Saved Messages cannot be renamed or deleted", Toast.LENGTH_SHORT).show();
            return;
        }
        String[] opts = {"Rename Folder", "Delete Folder"};
        new AlertDialog.Builder(this)
                .setTitle(folder.name)
                .setItems(opts, (d, which) -> {
                    if (which == 0) {
                        EditText et = new EditText(this);
                        et.setText(folder.name);
                        new AlertDialog.Builder(this)
                                .setTitle("Rename Folder")
                                .setView(et)
                                .setPositiveButton("Save", (dd, ww) -> {
                                    String newName = et.getText().toString().trim();
                                    if (!newName.isEmpty()) {
                                        td.renameFolder(folder, newName, () ->
                                                Toast.makeText(this, "Folder Renamed!", Toast.LENGTH_SHORT).show());
                                    }
                                })
                                .setNegativeButton("Cancel", null)
                                .show();
                    } else if (which == 1) {
                        new AlertDialog.Builder(this)
                                .setTitle("Delete '" + folder.name + "'?")
                                .setMessage("This will permanently delete this folder and its files from Telegram.")
                                .setPositiveButton("Delete", (dd, ww) ->
                                        td.deleteFolder(folder, () ->
                                                Toast.makeText(this, "Folder Deleted!", Toast.LENGTH_SHORT).show()))
                                .setNegativeButton("Cancel", null)
                                .show();
                    }
                })
                .show();
    }

    private void showNewFolderDialog() {
        boolean insideForum = currentFolder != null && "FORUM_GROUP".equals(currentFolder.type);
        if (insideForum) {
            EditText et = new EditText(this);
            et.setHint("Subfolder (Topic) Name");
            new AlertDialog.Builder(this)
                    .setTitle("New Subfolder in " + currentFolder.name)
                    .setView(et)
                    .setPositiveButton("Create", (d, w) -> {
                        String name = et.getText().toString().trim();
                        if (!name.isEmpty()) {
                            td.createTopicFolder(currentFolder.chatId, name, () ->
                                    Toast.makeText(this, "Subfolder Created!", Toast.LENGTH_SHORT).show());
                        }
                    })
                    .setNegativeButton("Cancel", null)
                    .show();
            return;
        }

        String[] types = {"Folder Group (Supports Subfolders / Topics)", "Private Channel (Single Folder)"};
        new AlertDialog.Builder(this)
                .setTitle("Create New Cloud Folder")
                .setItems(types, (d, which) -> {
                    EditText et = new EditText(this);
                    et.setHint("Folder Name");
                    new AlertDialog.Builder(this)
                            .setTitle(which == 0 ? "New Folder Group Name" : "New Private Channel Name")
                            .setView(et)
                            .setPositiveButton("Create", (dd, ww) -> {
                                String name = et.getText().toString().trim();
                                if (name.isEmpty()) return;
                                if (which == 0) {
                                    td.createForumGroupFolder(name, () ->
                                            Toast.makeText(this, "Folder Group Created! Tap it to add Subfolders.", Toast.LENGTH_LONG).show());
                                } else {
                                    td.createChannelFolder(name, () ->
                                            Toast.makeText(this, "Channel Folder Created!", Toast.LENGTH_SHORT).show());
                                }
                            })
                            .setNegativeButton("Cancel", null)
                            .show();
                })
                .show();
    }

    private void showFileActionsDialog(TCloudDb.FileRow f) {
        if ("PHOTO".equals(f.mediaType) || "VIDEO".equals(f.mediaType)) {
            Intent intent = new Intent(this, MediaViewerActivity.class);
            intent.putExtra("doc_id", f.docId);
            startActivity(intent);
            return;
        }
        String[] actions = {
                "Download to Phone (Downloads/III_TCloud)",
                f.starred ? "Remove from Starred" : "★ Add to Starred",
                "Delete from Cloud"
        };
        new AlertDialog.Builder(this)
                .setTitle(f.name + " (" + DriveAdapter.formatSize(f.sizeBytes) + ")")
                .setItems(actions, (d, which) -> {
                    if (which == 0) {
                        List<TCloudDb.FileRow> one = new ArrayList<>();
                        one.add(f);
                        downloadFilesToPhone(one);
                    } else if (which == 1) {
                        db.setStarred(f.docId, !f.starred);
                        refreshCurrentTab();
                    } else if (which == 2) {
                        List<TCloudDb.FileRow> one = new ArrayList<>();
                        one.add(f);
                        td.deleteFiles(one, this::refreshCurrentTab);
                    }
                })
                .show();
    }

    private void showSearchDialog() {
        EditText et = new EditText(this);
        et.setHint("Search files...");
        new AlertDialog.Builder(this)
                .setTitle("Search III TCloud")
                .setView(et)
                .setPositiveButton("Search", (d, w) -> {
                    String q = et.getText().toString().trim();
                    if (q.isEmpty()) return;
                    List<TCloudDb.FileRow> results = db.searchFiles(q);
                    if (results.isEmpty()) {
                        Toast.makeText(this, "No files found", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    String[] titles = new String[results.size()];
                    for (int i = 0; i < results.size(); i++) {
                        titles[i] = results.get(i).name + " (" + DriveAdapter.formatSize(results.get(i).sizeBytes) + ")";
                    }
                    new AlertDialog.Builder(this)
                            .setTitle("Search Results (" + results.size() + ")")
                            .setItems(titles, (dd, idx) -> showFileActionsDialog(results.get(idx)))
                            .show();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void handleIncomingShare(Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        List<Uri> uris = new ArrayList<>();
        if (Intent.ACTION_SEND.equals(action)) {
            Uri u = intent.getParcelableExtra(Intent.EXTRA_STREAM);
            if (u != null) uris.add(u);
        } else if (Intent.ACTION_SEND_MULTIPLE.equals(action)) {
            ArrayList<Uri> list = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
            if (list != null) uris.addAll(list);
        }
        if (!uris.isEmpty() && "READY".equals(td.getAuthState())) {
            promptTargetFolderAndUpload(uris);
        }
    }

    private void promptTargetFolderAndUpload(List<Uri> uris) {
        List<TCloudDb.FolderRow> targets = db.getUploadTargetFolders();
        if (targets.isEmpty()) {
            Toast.makeText(this, "Sync folders first", Toast.LENGTH_SHORT).show();
            return;
        }
        String[] names = new String[targets.size()];
        for (int i = 0; i < targets.size(); i++) names[i] = targets.get(i).name + " (" + targets.get(i).type + ")";

        new AlertDialog.Builder(this)
                .setTitle("Upload " + uris.size() + " file(s) to:")
                .setItems(names, (d, which) -> uploadUrisToFolder(uris, targets.get(which)))
                .show();
    }

    private void uploadUrisToFolder(List<Uri> uris, TCloudDb.FolderRow target) {
        Toast.makeText(this, "Uploading " + uris.size() + " file(s)...", Toast.LENGTH_SHORT).show();
        bgExec.execute(() -> {
            File stageDir = new File(getCacheDir(), "upload_stage");
            if (!stageDir.exists()) stageDir.mkdirs();
            int uploaded = 0, skipped = 0;
            for (Uri u : uris) {
                try {
                    String name = getFileName(u);
                    if (name == null) name = "file_" + System.currentTimeMillis();
                    File dst = new File(stageDir, name);
                    try (InputStream is = getContentResolver().openInputStream(u);
                         OutputStream os = new FileOutputStream(dst)) {
                        byte[] buf = new byte[16384];
                        int n;
                        while ((n = is.read(buf)) > 0) os.write(buf, 0, n);
                    }
                    String key = target.folderId + "::" + name + "::" + dst.length();
                    if (db.isDuplicateKey(key)) {
                        skipped++;
                        continue;
                    }
                    String mime = getContentResolver().getType(u);
                    td.uploadFile(dst.getAbsolutePath(), target.chatId, target.threadId, mime, name, null);
                    db.markUploadedKey(key);
                    uploaded++;
                } catch (Exception ignored) {}
            }
            int finalUp = uploaded, finalSkip = skipped;
            runOnUiThread(() -> Toast.makeText(this,
                    "Queued: " + finalUp + " • Duplicate Skipped: " + finalSkip, Toast.LENGTH_LONG).show());
        });
    }

    private void promptFolderForBackupRule(String treeUri, String localName) {
        List<TCloudDb.FolderRow> targets = db.getUploadTargetFolders();
        if (targets.isEmpty()) return;
        String[] names = new String[targets.size()];
        for (int i = 0; i < targets.size(); i++) names[i] = targets.get(i).name;

        new AlertDialog.Builder(this)
                .setTitle("Backup '" + localName + "' to:")
                .setItems(names, (d, which) -> {
                    TCloudDb.FolderRow t = targets.get(which);
                    db.addBackupRule(treeUri, localName, t.folderId, t.name);
                    refreshBackupRules();
                    scheduleAutoBackup();
                    Toast.makeText(this, "Auto-Backup Rule Added!", Toast.LENGTH_SHORT).show();
                })
                .show();
    }

    private void scheduleAutoBackup() {
        boolean wifiOnly = td.getPrefs().getBoolean("wifi_only", true);
        Constraints constraints = new Constraints.Builder()
                .setRequiredNetworkType(wifiOnly ? NetworkType.UNMETERED : NetworkType.CONNECTED)
                .build();
        PeriodicWorkRequest req = new PeriodicWorkRequest.Builder(AutoBackupWorker.class, 15, TimeUnit.MINUTES)
                .setConstraints(constraints)
                .build();
        WorkManager.getInstance(this).enqueueUniquePeriodicWork(
                "iii_tcloud_autobackup", ExistingPeriodicWorkPolicy.UPDATE, req);
    }

    private void clearCache() {
        deleteDir(getCacheDir());
        Toast.makeText(this, "Local cache cleared!", Toast.LENGTH_SHORT).show();
    }

    private void deleteDir(File dir) {
        if (dir == null || !dir.exists()) return;
        File[] files = dir.listFiles();
        if (files != null) {
            for (File f : files) {
                if (f.isDirectory()) deleteDir(f);
                else f.delete();
            }
        }
    }

    private String getFileName(Uri uri) {
        try (Cursor c = getContentResolver().query(uri, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) return c.getString(idx);
            }
        } catch (Exception ignored) {}
        return uri.getLastPathSegment();
    }
}
