package com.iiisoft.tcloud.td;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import com.iiisoft.tcloud.db.TCloudDb;

import org.drinkless.tdlib.Client;
import org.drinkless.tdlib.TdApi;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

public class TdManager {
    private static final String PREFS = "iii_tcloud_prefs";
    private static TdManager instance;

    private final Context appCtx;
    private final TCloudDb db;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private Client client;

    private String authState = "INIT"; // WAIT_API, WAIT_PHONE, WAIT_CODE, WAIT_PASSWORD, READY
    private String userDisplayName = "";
    private String userPhone = "";
    private long myUserId = 0;

    private final List<Listener> listeners = new ArrayList<>();
    private final java.util.Map<Long, String> pendingUploadFolders = new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.Map<Long, Long> pendingUploadThreads = new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.Map<Integer, DownloadProgressListener> downloadListeners = new java.util.concurrent.ConcurrentHashMap<>();

    public interface Listener {
        void onAuthStateChanged(String state);
        void onDataUpdated();
        void onError(String message);
    }

    public interface DownloadProgressListener {
        void onProgress(int fileId, long downloaded, long total, int percent);
    }

    public static synchronized TdManager getInstance(Context ctx) {
        if (instance == null) {
            instance = new TdManager(ctx.getApplicationContext());
        }
        return instance;
    }

    private TdManager(Context ctx) {
        this.appCtx = ctx;
        this.db = TCloudDb.getInstance(ctx);
        initClient();
    }

    public void addListener(Listener l) {
        synchronized (listeners) {
            if (!listeners.contains(l)) listeners.add(l);
        }
    }

    public void removeListener(Listener l) {
        synchronized (listeners) {
            listeners.remove(l);
        }
    }

    public String getAuthState() {
        return authState;
    }

    public String getUserDisplayName() {
        return userDisplayName;
    }

    public String getUserPhone() {
        return userPhone;
    }

    public SharedPreferences getPrefs() {
        return appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public boolean hasApiCredentials() {
        SharedPreferences p = getPrefs();
        return p.getInt("api_id", 0) > 0 && !p.getString("api_hash", "").isEmpty();
    }

    public void saveApiCredentials(int apiId, String apiHash) {
        getPrefs().edit().putInt("api_id", apiId).putString("api_hash", apiHash).apply();
        sendTdlibParameters();
    }

    private synchronized void initClient() {
        if (client != null) return;
        try {
            Client.execute(new TdApi.SetLogVerbosityLevel(0));
        } catch (Exception ignored) {}
        client = Client.create(object -> {
            if (object instanceof TdApi.UpdateAuthorizationState) {
                handleAuthUpdate(((TdApi.UpdateAuthorizationState) object).authorizationState);
            } else if (object instanceof TdApi.UpdateMessageSendSucceeded) {
                TdApi.UpdateMessageSendSucceeded upd = (TdApi.UpdateMessageSendSucceeded) object;
                db.deleteFileRecord("msg_" + upd.message.chatId + "_" + upd.oldMessageId);
                String fid = pendingUploadFolders.remove(upd.oldMessageId);
                Long tid = pendingUploadThreads.remove(upd.oldMessageId);
                if (fid != null) {
                    indexMessageMedia(upd.message, fid, tid != null ? tid : 0L);
                    notifyDataUpdated();
                }
            } else if (object instanceof TdApi.UpdateFile) {
                TdApi.File f = ((TdApi.UpdateFile) object).file;
                DownloadProgressListener dl = downloadListeners.get(f.id);
                if (dl != null && f.local != null) {
                    long total = f.expectedSize > 0 ? f.expectedSize : f.size;
                    long done = f.local.downloadedSize;
                    int pct = total > 0 ? (int) Math.min(100, (done * 100L) / total)
                            : (f.local.isDownloadingCompleted ? 100 : 0);
                    mainHandler.post(() -> dl.onProgress(f.id, done, total, pct));
                }
            }
        }, null, null);
    }

    private void handleAuthUpdate(TdApi.AuthorizationState state) {
        if (state instanceof TdApi.AuthorizationStateWaitTdlibParameters) {
            if (hasApiCredentials()) {
                sendTdlibParameters();
            } else {
                authState = "WAIT_API";
                notifyAuth();
            }
        } else if (state instanceof TdApi.AuthorizationStateWaitPhoneNumber) {
            authState = "WAIT_PHONE";
            notifyAuth();
        } else if (state instanceof TdApi.AuthorizationStateWaitCode) {
            authState = "WAIT_CODE";
            notifyAuth();
        } else if (state instanceof TdApi.AuthorizationStateWaitPassword) {
            authState = "WAIT_PASSWORD";
            notifyAuth();
        } else if (state instanceof TdApi.AuthorizationStateReady) {
            authState = "READY";
            notifyAuth();
            loadMeAndSync();
        } else if (state instanceof TdApi.AuthorizationStateClosed) {
            client = null;
            initClient();
        }
    }

    private void sendTdlibParameters() {
        if (client == null || !hasApiCredentials()) return;
        SharedPreferences p = getPrefs();
        int apiId = p.getInt("api_id", 0);
        String apiHash = p.getString("api_hash", "");
        File tdDir = new File(appCtx.getFilesDir(), "tdlib");
        if (!tdDir.exists()) tdDir.mkdirs();

        TdApi.SetTdlibParameters req = new TdApi.SetTdlibParameters();
        req.databaseDirectory = tdDir.getAbsolutePath();
        req.useMessageDatabase = true;
        req.useSecretChats = false;
        req.apiId = apiId;
        req.apiHash = apiHash;
        req.systemLanguageCode = "en";
        req.deviceModel = Build.MODEL;
        req.systemVersion = Build.VERSION.RELEASE;
        req.applicationVersion = "1.0.1";
        req.useFileDatabase = true;
        req.useChatInfoDatabase = true;

        client.send(req, res -> {
            if (res instanceof TdApi.Error) {
                notifyError(((TdApi.Error) res).message);
            }
        });
    }

    public void sendPhoneNumber(String phone) {
        if (client == null) return;
        client.send(new TdApi.SetAuthenticationPhoneNumber(phone, null), res -> {
            if (res instanceof TdApi.Error) notifyError(((TdApi.Error) res).message);
        });
    }

    public void sendOtpCode(String code) {
        if (client == null) return;
        client.send(new TdApi.CheckAuthenticationCode(code), res -> {
            if (res instanceof TdApi.Error) notifyError(((TdApi.Error) res).message);
        });
    }

    public void sendPassword(String password) {
        if (client == null) return;
        client.send(new TdApi.CheckAuthenticationPassword(password), res -> {
            if (res instanceof TdApi.Error) notifyError(((TdApi.Error) res).message);
        });
    }

    public void logout() {
        if (client == null) return;
        db.clearAllData();
        client.send(new TdApi.LogOut(), res -> {});
    }

    private void loadMeAndSync() {
        client.send(new TdApi.GetMe(), res -> {
            if (res instanceof TdApi.User) {
                TdApi.User u = (TdApi.User) res;
                myUserId = u.id;
                userDisplayName = (u.firstName + " " + u.lastName).trim();
                userPhone = u.phoneNumber != null ? "+" + u.phoneNumber : "";

                // Ensure Saved Messages folder exists
                TCloudDb.FolderRow saved = new TCloudDb.FolderRow();
                saved.folderId = "chat_" + myUserId;
                saved.chatId = myUserId;
                saved.threadId = 0;
                saved.name = "Saved Messages";
                saved.type = "SAVED";
                saved.parentId = null;
                saved.showInSaf = true;
                db.upsertFolder(saved);

                syncChatsAndTopics();
            }
        });
    }

    public void syncChatsAndTopics() {
        if (client == null || !"READY".equals(authState)) return;
        if (myUserId != 0) {
            syncFolderMessages(myUserId, 0, "chat_" + myUserId);
        }
        client.send(new TdApi.LoadChats(new TdApi.ChatListMain(), 100), loadRes ->
                client.send(new TdApi.GetChats(new TdApi.ChatListMain(), 100), res -> {
                    if (res instanceof TdApi.Chats) {
                        long[] chatIds = ((TdApi.Chats) res).chatIds;
                        for (long cid : chatIds) {
                            inspectAndIndexChat(cid);
                        }
                    }
                }));
    }

    private void inspectAndIndexChat(long chatId) {
        client.send(new TdApi.GetChat(chatId), res -> {
            if (!(res instanceof TdApi.Chat)) return;
            TdApi.Chat chat = (TdApi.Chat) res;
            if (chat.id == myUserId) {
                syncFolderMessages(chat.id, 0, "chat_" + chat.id);
                return;
            }
            if (chat.type instanceof TdApi.ChatTypeSupergroup) {
                long sgId = ((TdApi.ChatTypeSupergroup) chat.type).supergroupId;
                boolean isChannel = ((TdApi.ChatTypeSupergroup) chat.type).isChannel;
                client.send(new TdApi.GetSupergroup(sgId), sgRes -> {
                    if (!(sgRes instanceof TdApi.Supergroup)) return;
                    TdApi.Supergroup sg = (TdApi.Supergroup) sgRes;
                    boolean isOwnedOrAdmin = sg.status instanceof TdApi.ChatMemberStatusCreator
                            || sg.status instanceof TdApi.ChatMemberStatusAdministrator;
                    if (!isOwnedOrAdmin) {
                        db.getWritableDatabase().delete("folders", "chat_id=?", new String[]{String.valueOf(chat.id)});
                        db.getWritableDatabase().delete("cloud_files", "chat_id=?", new String[]{String.valueOf(chat.id)});
                        notifyDataUpdated();
                        return;
                    }
                    if (sg.isForum) {
                        TCloudDb.FolderRow fg = new TCloudDb.FolderRow();
                        fg.folderId = "chat_" + chat.id;
                        fg.chatId = chat.id;
                        fg.threadId = 0;
                        fg.name = chat.title;
                        fg.type = "FORUM_GROUP";
                        fg.parentId = null;
                        fg.showInSaf = true;
                        db.upsertFolder(fg);
                        loadForumTopics(chat.id, fg.folderId);
                    } else if (isChannel) {
                        TCloudDb.FolderRow ch = new TCloudDb.FolderRow();
                        ch.folderId = "chat_" + chat.id;
                        ch.chatId = chat.id;
                        ch.threadId = 0;
                        ch.name = chat.title;
                        ch.type = "CHANNEL";
                        ch.parentId = null;
                        ch.showInSaf = true;
                        db.upsertFolder(ch);
                        syncFolderMessages(chat.id, 0, ch.folderId);
                    } else {
                        TCloudDb.FolderRow gr = new TCloudDb.FolderRow();
                        gr.folderId = "chat_" + chat.id;
                        gr.chatId = chat.id;
                        gr.threadId = 0;
                        gr.name = chat.title;
                        gr.type = "GROUP";
                        gr.parentId = null;
                        gr.showInSaf = true;
                        db.upsertFolder(gr);
                        syncFolderMessages(chat.id, 0, gr.folderId);
                    }
                    notifyDataUpdated();
                });
            } else if (chat.type instanceof TdApi.ChatTypeBasicGroup) {
                long bgId = ((TdApi.ChatTypeBasicGroup) chat.type).basicGroupId;
                client.send(new TdApi.GetBasicGroup(bgId), bgRes -> {
                    if (!(bgRes instanceof TdApi.BasicGroup)) return;
                    TdApi.BasicGroup bg = (TdApi.BasicGroup) bgRes;
                    boolean isOwnedOrAdmin = bg.status instanceof TdApi.ChatMemberStatusCreator
                            || bg.status instanceof TdApi.ChatMemberStatusAdministrator;
                    if (!isOwnedOrAdmin) return;
                    TCloudDb.FolderRow ch = new TCloudDb.FolderRow();
                    ch.folderId = "chat_" + chat.id;
                    ch.chatId = chat.id;
                    ch.threadId = 0;
                    ch.name = chat.title;
                    ch.type = "GROUP";
                    ch.parentId = null;
                    ch.showInSaf = true;
                    db.upsertFolder(ch);
                    syncFolderMessages(chat.id, 0, ch.folderId);
                    notifyDataUpdated();
                });
            }
        });
    }

    public void loadForumTopics(long chatId, String parentFolderId) {
        if (client == null || !"READY".equals(authState)) return;
        client.send(new TdApi.GetForumTopics(chatId, "", 0, 0, 0, 50), res -> {
            if (res instanceof TdApi.ForumTopics) {
                TdApi.ForumTopic[] topics = ((TdApi.ForumTopics) res).topics;
                if (topics != null) {
                    for (TdApi.ForumTopic t : topics) {
                        TCloudDb.FolderRow tf = new TCloudDb.FolderRow();
                        tf.folderId = "topic_" + chatId + "_" + t.info.forumTopicId;
                        tf.chatId = chatId;
                        tf.threadId = t.info.forumTopicId;
                        tf.name = t.info.name;
                        tf.type = "TOPIC";
                        tf.parentId = parentFolderId;
                        tf.showInSaf = true;
                        db.upsertFolder(tf);
                        syncFolderMessages(chatId, t.info.forumTopicId, tf.folderId);
                    }
                    notifyDataUpdated();
                }
            } else if (res instanceof TdApi.Error) {
                String msg = ((TdApi.Error) res).message;
                android.util.Log.e("IIITCloud", "GetForumTopics err: " + msg);
                if (msg != null && msg.contains("not a forum")) {
                    ensureForumEnabled(chatId, () -> loadForumTopics(chatId, parentFolderId));
                }
            }
        });
    }

    private void ensureForumEnabled(long chatId, Runnable onEnabled) {
        client.send(new TdApi.GetChat(chatId), cRes -> {
            if (cRes instanceof TdApi.Chat) {
                TdApi.Chat c = (TdApi.Chat) cRes;
                if (c.type instanceof TdApi.ChatTypeSupergroup) {
                    TdApi.ChatTypeSupergroup sgType = (TdApi.ChatTypeSupergroup) c.type;
                    if (sgType.isChannel) {
                        TCloudDb.FolderRow ch = db.getFolder("chat_" + chatId);
                        if (ch != null) {
                            ch.type = "CHANNEL";
                            db.upsertFolder(ch);
                            notifyDataUpdated();
                        }
                        return;
                    }
                    client.send(new TdApi.ToggleSupergroupIsForum(sgType.supergroupId, true, false), tRes -> {
                        if (tRes instanceof TdApi.Ok) {
                            if (onEnabled != null) onEnabled.run();
                        } else if (tRes instanceof TdApi.Error) {
                            notifyError(((TdApi.Error) tRes).message);
                        }
                    });
                }
            }
        });
    }

    public void syncFolderMessages(long chatId, long threadId, String folderId) {
        syncFolderMessagesPaged(chatId, threadId, folderId, 0, 5);
    }

    private void syncFolderMessagesPaged(long chatId, long threadId, String folderId, long fromMsgId, int pagesLeft) {
        if (client == null || !"READY".equals(authState) || pagesLeft <= 0) return;
        TdApi.Function<TdApi.Messages> req = threadId > 0
                ? new TdApi.GetForumTopicHistory(chatId, (int) threadId, fromMsgId, 0, 60)
                : new TdApi.GetChatHistory(chatId, fromMsgId, 0, 60, false);

        client.send(req, res -> {
            if (res instanceof TdApi.Messages) {
                TdApi.Message[] msgs = ((TdApi.Messages) res).messages;
                if (msgs != null && msgs.length > 0) {
                    long oldestId = fromMsgId;
                    for (TdApi.Message m : msgs) {
                        indexMessageMedia(m, folderId, threadId);
                        oldestId = m.id;
                    }
                    notifyDataUpdated();
                    if (msgs.length >= 40 && oldestId != fromMsgId) {
                        syncFolderMessagesPaged(chatId, threadId, folderId, oldestId, pagesLeft - 1);
                    }
                }
            }
        });
    }

    private void indexMessageMedia(TdApi.Message m, String folderId, long threadId) {
        TCloudDb.FileRow row = null;
        if (m.content instanceof TdApi.MessageDocument) {
            TdApi.Document d = ((TdApi.MessageDocument) m.content).document;
            row = new TCloudDb.FileRow();
            row.name = d.fileName != null && !d.fileName.isEmpty() ? d.fileName : "doc_" + m.id;
            row.mimeType = d.mimeType != null && !d.mimeType.isEmpty() ? d.mimeType : "application/octet-stream";
            row.mediaType = row.mimeType.startsWith("image/") ? "PHOTO" : (row.mimeType.startsWith("video/") ? "VIDEO" : "DOCUMENT");
            row.fileId = d.document.id;
            row.sizeBytes = d.document.size;
            row.remoteUniqueId = d.document.remote != null ? d.document.remote.uniqueId : "";
            row.localPath = d.document.local != null ? d.document.local.path : "";
            if (d.thumbnail != null) row.thumbFileId = d.thumbnail.file.id;
        } else if (m.content instanceof TdApi.MessageVideo) {
            TdApi.Video v = ((TdApi.MessageVideo) m.content).video;
            row = new TCloudDb.FileRow();
            row.name = v.fileName != null && !v.fileName.isEmpty() ? v.fileName : "VID_" + m.id + ".mp4";
            row.mimeType = v.mimeType != null && !v.mimeType.isEmpty() ? v.mimeType : "video/mp4";
            row.mediaType = "VIDEO";
            row.durationSec = v.duration;
            row.fileId = v.video.id;
            row.sizeBytes = v.video.size;
            row.remoteUniqueId = v.video.remote != null ? v.video.remote.uniqueId : "";
            row.localPath = v.video.local != null ? v.video.local.path : "";
            if (v.thumbnail != null) row.thumbFileId = v.thumbnail.file.id;
        } else if (m.content instanceof TdApi.MessagePhoto) {
            TdApi.Photo p = ((TdApi.MessagePhoto) m.content).photo;
            if (p.sizes != null && p.sizes.length > 0) {
                TdApi.PhotoSize best = p.sizes[p.sizes.length - 1];
                TdApi.PhotoSize small = p.sizes[0];
                row = new TCloudDb.FileRow();
                row.name = "IMG_" + m.id + ".jpg";
                row.mimeType = "image/jpeg";
                row.mediaType = "PHOTO";
                row.fileId = best.photo.id;
                row.sizeBytes = best.photo.size;
                row.remoteUniqueId = best.photo.remote != null ? best.photo.remote.uniqueId : "";
                row.localPath = best.photo.local != null ? best.photo.local.path : "";
                row.thumbFileId = small.photo.id;
                row.thumbPath = small.photo.local != null ? small.photo.local.path : "";
            }
        }

        if (row != null) {
            row.docId = "msg_" + m.chatId + "_" + m.id;
            row.folderId = folderId;
            row.chatId = m.chatId;
            row.threadId = threadId;
            row.messageId = m.id;
            row.createdAt = m.date;
            db.upsertFile(row);
        }
    }

    public void createTopicFolder(long chatId, String folderName, Runnable onDone) {
        if (client == null) return;
        TdApi.ForumTopicIcon icon = new TdApi.ForumTopicIcon(0x6FB9F0, 0);
        client.send(new TdApi.CreateForumTopic(chatId, folderName, false, icon), res -> {
            if (res instanceof TdApi.ForumTopicInfo) {
                TdApi.ForumTopicInfo info = (TdApi.ForumTopicInfo) res;
                TCloudDb.FolderRow tf = new TCloudDb.FolderRow();
                tf.folderId = "topic_" + chatId + "_" + info.forumTopicId;
                tf.chatId = chatId;
                tf.threadId = info.forumTopicId;
                tf.name = info.name;
                tf.type = "TOPIC";
                tf.parentId = "chat_" + chatId;
                tf.showInSaf = true;
                db.upsertFolder(tf);
                notifyDataUpdated();
                if (onDone != null) mainHandler.post(onDone);
            } else if (res instanceof TdApi.Error) {
                notifyError(((TdApi.Error) res).message);
            }
        });
    }

    public void createForumGroupFolder(String title, Runnable onDone) {
        if (client == null) return;
        client.send(new TdApi.CreateNewBasicGroupChat(new long[0], title, 0), bgRes -> {
            if (bgRes instanceof TdApi.CreatedBasicGroupChat) {
                long bgChatId = ((TdApi.CreatedBasicGroupChat) bgRes).chatId;
                client.send(new TdApi.UpgradeBasicGroupChatToSupergroupChat(bgChatId), upRes -> {
                    if (upRes instanceof TdApi.Chat) {
                        TdApi.Chat chat = (TdApi.Chat) upRes;
                        long sgId = ((TdApi.ChatTypeSupergroup) chat.type).supergroupId;
                        client.send(new TdApi.ToggleSupergroupIsForum(sgId, true, false), fRes -> {
                            TCloudDb.FolderRow fg = new TCloudDb.FolderRow();
                            fg.folderId = "chat_" + chat.id;
                            fg.chatId = chat.id;
                            fg.threadId = 0;
                            fg.name = chat.title;
                            fg.type = "FORUM_GROUP";
                            fg.parentId = null;
                            fg.showInSaf = true;
                            db.upsertFolder(fg);
                            loadForumTopics(chat.id, fg.folderId);
                            notifyDataUpdated();
                            if (onDone != null) mainHandler.post(onDone);
                        });
                    } else if (upRes instanceof TdApi.Error) {
                        notifyError(((TdApi.Error) upRes).message);
                    }
                });
            } else if (bgRes instanceof TdApi.Error) {
                notifyError(((TdApi.Error) bgRes).message);
            }
        });
    }

    public void createChannelFolder(String title, Runnable onDone) {
        if (client == null) return;
        TdApi.CreateNewSupergroupChat req = new TdApi.CreateNewSupergroupChat();
        req.title = title;
        req.isForum = false;
        req.isChannel = true;
        req.description = "III TCloud Folder";
        client.send(req, res -> {
            if (res instanceof TdApi.Chat) {
                TdApi.Chat chat = (TdApi.Chat) res;
                TCloudDb.FolderRow ch = new TCloudDb.FolderRow();
                ch.folderId = "chat_" + chat.id;
                ch.chatId = chat.id;
                ch.threadId = 0;
                ch.name = chat.title;
                ch.type = "CHANNEL";
                ch.parentId = null;
                ch.showInSaf = true;
                db.upsertFolder(ch);
                notifyDataUpdated();
                if (onDone != null) mainHandler.post(onDone);
            } else if (res instanceof TdApi.Error) {
                notifyError(((TdApi.Error) res).message);
            }
        });
    }

    public void renameFolder(TCloudDb.FolderRow folder, String newName, Runnable onDone) {
        if (client == null || folder == null || "SAVED".equals(folder.type)) return;
        TdApi.Function<TdApi.Ok> req = "TOPIC".equals(folder.type)
                ? new TdApi.EditForumTopic(folder.chatId, (int) folder.threadId, newName, false, 0)
                : new TdApi.SetChatTitle(folder.chatId, newName);
        client.send(req, res -> {
            if (res instanceof TdApi.Ok) {
                folder.name = newName;
                db.upsertFolder(folder);
                notifyDataUpdated();
                if (onDone != null) mainHandler.post(onDone);
            } else if (res instanceof TdApi.Error) {
                notifyError(((TdApi.Error) res).message);
            }
        });
    }

    public void deleteFolder(TCloudDb.FolderRow folder, Runnable onDone) {
        if (client == null || folder == null || "SAVED".equals(folder.type)) return;
        TdApi.Function<TdApi.Ok> req = "TOPIC".equals(folder.type)
                ? new TdApi.DeleteForumTopic(folder.chatId, (int) folder.threadId)
                : new TdApi.DeleteChat(folder.chatId);
        client.send(req, res -> {
            if (res instanceof TdApi.Ok) {
                db.getWritableDatabase().delete("folders", "folder_id=? OR parent_id=?",
                        new String[]{folder.folderId, folder.folderId});
                db.getWritableDatabase().delete("cloud_files", "folder_id=?",
                        new String[]{folder.folderId});
                notifyDataUpdated();
                if (onDone != null) mainHandler.post(onDone);
            } else if (res instanceof TdApi.Error) {
                notifyError(((TdApi.Error) res).message);
            }
        });
    }

    public void copyOrMoveFiles(List<TCloudDb.FileRow> files, TCloudDb.FolderRow dest, boolean isMove, Runnable onDone) {
        if (client == null || files.isEmpty() || dest == null) return;
        long srcChatId = files.get(0).chatId;
        long[] msgIds = new long[files.size()];
        for (int i = 0; i < files.size(); i++) {
            msgIds[i] = files.get(i).messageId;
        }
        TdApi.MessageSendOptions opts = new TdApi.MessageSendOptions();
        TdApi.MessageTopic topic = dest.threadId > 0 ? new TdApi.MessageTopicForum((int) dest.threadId) : null;
        client.send(new TdApi.ForwardMessages(dest.chatId, topic, srcChatId, msgIds, opts, true, false), res -> {
            if (res instanceof TdApi.Messages) {
                if (isMove) {
                    client.send(new TdApi.DeleteMessages(srcChatId, msgIds, true), delRes -> {
                        for (TCloudDb.FileRow f : files) db.deleteFileRecord(f.docId);
                        syncFolderMessages(dest.chatId, dest.threadId, dest.folderId);
                        if (onDone != null) mainHandler.post(onDone);
                    });
                } else {
                    syncFolderMessages(dest.chatId, dest.threadId, dest.folderId);
                    if (onDone != null) mainHandler.post(onDone);
                }
            } else if (res instanceof TdApi.Error) {
                notifyError(((TdApi.Error) res).message);
            }
        });
    }

    public void deleteFiles(List<TCloudDb.FileRow> files, Runnable onDone) {
        if (client == null || files.isEmpty()) return;
        long chatId = files.get(0).chatId;
        long[] msgIds = new long[files.size()];
        for (int i = 0; i < files.size(); i++) msgIds[i] = files.get(i).messageId;
        client.send(new TdApi.DeleteMessages(chatId, msgIds, true), res -> {
            for (TCloudDb.FileRow f : files) db.deleteFileRecord(f.docId);
            notifyDataUpdated();
            if (onDone != null) mainHandler.post(onDone);
        });
    }

    public void uploadFile(String localPath, long chatId, long threadId, String mimeType, String caption, Runnable onQueued) {
        if (client == null || !"READY".equals(authState)) return;
        TdApi.InputFileLocal input = new TdApi.InputFileLocal(localPath);
        TdApi.FormattedText cap = new TdApi.FormattedText(caption != null ? caption : "", null);
        TdApi.InputMessageContent content;
        if (mimeType != null && mimeType.startsWith("image/")) {
            content = new TdApi.InputMessagePhoto(input, null, null, 0, 0, cap, false, null, false);
        } else if (mimeType != null && mimeType.startsWith("video/")) {
            content = new TdApi.InputMessageVideo(input, null, null, 0, null, 0, 0, 0, true, cap, false, null, false);
        } else {
            content = new TdApi.InputMessageDocument(input, null, true, cap);
        }

        TdApi.MessageTopic topic = threadId > 0 ? new TdApi.MessageTopicForum((int) threadId) : null;
        client.send(new TdApi.SendMessage(chatId, topic, null, null, null, content), res -> {
            if (res instanceof TdApi.Message) {
                TdApi.Message m = (TdApi.Message) res;
                String fid = threadId > 0 ? "topic_" + chatId + "_" + threadId : "chat_" + chatId;
                if (m.sendingState != null) {
                    pendingUploadFolders.put(m.id, fid);
                    pendingUploadThreads.put(m.id, threadId);
                }
                indexMessageMedia(m, fid, threadId);
                notifyDataUpdated();
                if (onQueued != null) mainHandler.post(onQueued);
            } else if (res instanceof TdApi.Error) {
                notifyError(((TdApi.Error) res).message);
            }
        });
    }

    public File downloadFileSync(int fileId, int priority) {
        return downloadFileSync(fileId, priority, null);
    }

    public File downloadFileSync(int fileId, int priority, DownloadProgressListener progressListener) {
        if (client == null || fileId == 0) return null;
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<String> pathRef = new AtomicReference<>(null);
        if (progressListener != null) {
            downloadListeners.put(fileId, progressListener);
        }

        client.send(new TdApi.DownloadFile(fileId, priority, 0, 0, true), res -> {
            if (res instanceof TdApi.File) {
                TdApi.File f = (TdApi.File) res;
                if (f.local != null && f.local.path != null && !f.local.path.isEmpty()) {
                    pathRef.set(f.local.path);
                    if (progressListener != null) {
                        long total = f.expectedSize > 0 ? f.expectedSize : f.size;
                        mainHandler.post(() -> progressListener.onProgress(fileId, total, total, 100));
                    }
                }
            }
            latch.countDown();
        });

        try {
            latch.await(300, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
        } finally {
            if (progressListener != null) {
                downloadListeners.remove(fileId);
            }
        }

        String p = pathRef.get();
        return p != null ? new File(p) : null;
    }

    private void notifyAuth() {
        mainHandler.post(() -> {
            synchronized (listeners) {
                for (Listener l : listeners) l.onAuthStateChanged(authState);
            }
        });
    }

    private void notifyDataUpdated() {
        mainHandler.post(() -> {
            synchronized (listeners) {
                for (Listener l : listeners) l.onDataUpdated();
            }
        });
    }

    private void notifyError(String msg) {
        android.util.Log.e("IIITCloud", "TD Error: " + msg);
        mainHandler.post(() -> {
            synchronized (listeners) {
                for (Listener l : listeners) l.onError(msg);
            }
        });
    }
}
