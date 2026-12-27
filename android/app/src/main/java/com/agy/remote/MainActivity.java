package com.agy.remote;

import android.Manifest;
import android.app.AlertDialog;
import android.content.ContentResolver;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.view.View;
import android.webkit.MimeTypeMap;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.core.content.FileProvider;
import androidx.core.view.GravityCompat;
import androidx.drawerlayout.widget.DrawerLayout;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.button.MaterialButton;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.URLEncoder;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import okhttp3.Call;
import okhttp3.Request;
import okhttp3.Response;

public class MainActivity extends AppCompatActivity {

    private ApiClient api;
    private DrawerLayout drawerLayout;
    private TextView tvTitle, tvSubtitle, tvRunningBanner, tvEmptyHint, tvAttachmentName;
    private LinearLayout layoutAttachment;
    private LinearLayout layoutContextBadge;
    private ContextRingView viewContextRing;
    private TextView tvContextPercent;
    private JSONObject currentContextUsage = null;
    private LinearLayout layoutPendingInteraction, containerInteractionQuestions, layoutInteractionActions;
    private ScrollView scrollInteractionBody;
    private TextView tvInteractionHeader, btnToggleInteraction;
    private MaterialButton btnSkipInteraction, btnSubmitInteraction;
    private RecyclerView rvMessages, rvSidebar;
    private EditText etPrompt;
    private MaterialButton btnModel, btnSend;

    private Adapters.SidebarAdapter sidebarAdapter;
    private Adapters.MessageAdapter msgAdapter;

    private final List<Adapters.ProjectItem> allProjects = new ArrayList<>();
    private final List<Adapters.ConversationItem> allConversations = new ArrayList<>();
    private final List<Adapters.ModelItem> allModels = new ArrayList<>();
    private final List<Adapters.QuotaGroup> quotaGroups = new ArrayList<>();
    private final List<Adapters.ModelFamily> modelFamilies = new ArrayList<>();
    private ModelPickerSheet activeModelPickerSheet = null;
    private final Set<String> expandedProjectPaths = new HashSet<>();

    private static class PendingAttachment {
        final String path;
        final String name;
        final boolean fromCloud;

        PendingAttachment(String path, String name, boolean fromCloud) {
            this.path = path;
            this.name = name;
            this.fromCloud = fromCloud;
        }
    }

    private String targetNewConvProjectId = "";
    private String targetNewConvProjectPath = "";
    private String currentConversationId = "";
    private final List<PendingAttachment> pendingAttachments = new ArrayList<>();
    private String currentTransferDir = "";
    private String fileClipPath = "";
    private boolean fileClipIsCut = false;
    private boolean isSending = false;

    private String activeInteractionKey = "";
    private JSONObject activeInteractionJson = null;
    private boolean interactionCollapsed = false;
    private boolean isSubmittingInteraction = false;
    private final List<Set<String>> interactionSelections = new ArrayList<>();
    private final List<EditText> interactionWriteIns = new ArrayList<>();

    private Uri pendingCameraUri = null;
    private boolean cameraForTransferDir = false;
    private boolean albumForTransferDir = false;

    private final Handler pollHandler = new Handler(Looper.getMainLooper());
    private final Runnable pollRunnable = new Runnable() {
        @Override
        public void run() {
            if (!currentConversationId.isEmpty()) {
                loadMessages(currentConversationId, false);
            }
            pollHandler.postDelayed(this, 2500);
        }
    };

    private final ActivityResultLauncher<String[]> filePickerLauncher =
            registerForActivityResult(new ActivityResultContracts.OpenDocument(), uri -> {
                if (uri != null) {
                    uploadSelectedFile(uri);
                }
            });

    private final ActivityResultLauncher<String[]> transferUploadLauncher =
            registerForActivityResult(new ActivityResultContracts.OpenDocument(), uri -> {
                if (uri != null) {
                    uploadFileToTransferDir(uri);
                }
            });

    private final ActivityResultLauncher<Intent> albumPickerLauncher =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
                if (result.getResultCode() == RESULT_OK && result.getData() != null) {
                    String uriStr = result.getData().getStringExtra(AlbumPickerActivity.EXTRA_SELECTED_URI);
                    if (uriStr != null && !uriStr.isEmpty()) {
                        Uri uri = Uri.parse(uriStr);
                        if (albumForTransferDir) {
                            uploadFileToTransferDir(uri);
                        } else {
                            uploadSelectedFile(uri);
                        }
                    }
                }
            });

    private String pendingDownloadRemotePath = null;
    private TextView tvSettingsDownloadDir = null;

    private final ActivityResultLauncher<Intent> downloadDirPickerLauncher =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
                String pendingPath = pendingDownloadRemotePath;
                pendingDownloadRemotePath = null;
                if (result.getResultCode() == RESULT_OK && result.getData() != null) {
                    Uri treeUri = result.getData().getData();
                    if (treeUri != null) {
                        int flags = Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
                        try {
                            getContentResolver().takePersistableUriPermission(treeUri, flags);
                        } catch (Exception ignored) {
                        }
                        String label = ApiClient.formatTreeUriLabel(treeUri);
                        api.saveDownloadTreeUri(treeUri.toString(), label);
                        if (tvSettingsDownloadDir != null) {
                            tvSettingsDownloadDir.setText("当前位置：" + api.getDownloadDirDisplayName());
                        }
                        if (pendingPath != null && !pendingPath.isEmpty()) {
                            downloadRemoteFile(pendingPath);
                        } else {
                            Toast.makeText(this, "已设置下载文件夹：" + label, Toast.LENGTH_LONG).show();
                        }
                    }
                }
            });

    private void launchDownloadDirPicker(String downloadPathAfterPick) {
        pendingDownloadRemotePath = downloadPathAfterPick;
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            String curTree = api.getDownloadTreeUri();
            if (curTree != null && !curTree.isEmpty()) {
                try {
                    intent.putExtra(DocumentsContract.EXTRA_INITIAL_URI, Uri.parse(curTree));
                } catch (Exception ignored) {
                }
            }
        }
        try {
            downloadDirPickerLauncher.launch(intent);
        } catch (Exception e) {
            pendingDownloadRemotePath = null;
            Toast.makeText(this, "系统不支持文件夹选择: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private final ActivityResultLauncher<Uri> cameraLauncher =
            registerForActivityResult(new ActivityResultContracts.TakePicture(), success -> {
                if (Boolean.TRUE.equals(success) && pendingCameraUri != null) {
                    Uri captured = pendingCameraUri;
                    pendingCameraUri = null;
                    if (cameraForTransferDir) {
                        uploadFileToTransferDir(captured);
                    } else {
                        uploadSelectedFile(captured);
                    }
                } else {
                    pendingCameraUri = null;
                }
            });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        if (savedInstanceState != null) {
            String savedCam = savedInstanceState.getString("pendingCameraUri", "");
            if (!savedCam.isEmpty()) {
                pendingCameraUri = Uri.parse(savedCam);
            }
            cameraForTransferDir = savedInstanceState.getBoolean("cameraForTransferDir", false);
            albumForTransferDir = savedInstanceState.getBoolean("albumForTransferDir", false);
            currentTransferDir = savedInstanceState.getString("currentTransferDir", "");
        }

        api = new ApiClient(this);
        initViews();
        updateModelButton();
        requestNotifPermissionIfNeeded();

        checkConnectionAndLoad();
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        if (pendingCameraUri != null) {
            outState.putString("pendingCameraUri", pendingCameraUri.toString());
        }
        outState.putBoolean("cameraForTransferDir", cameraForTransferDir);
        outState.putBoolean("albumForTransferDir", albumForTransferDir);
        outState.putString("currentTransferDir", currentTransferDir);
    }

    private void requestNotifPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= 33) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED) {
                ActivityCompat.requestPermissions(this, new String[]{Manifest.permission.POST_NOTIFICATIONS}, 101);
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        pollHandler.postDelayed(pollRunnable, 2500);
    }

    @Override
    protected void onPause() {
        super.onPause();
        pollHandler.removeCallbacks(pollRunnable);
    }

    private void initViews() {
        drawerLayout = findViewById(R.id.drawerLayout);
        tvTitle = findViewById(R.id.tvTitle);
        tvSubtitle = findViewById(R.id.tvSubtitle);
        tvRunningBanner = findViewById(R.id.tvRunningBanner);
        tvEmptyHint = findViewById(R.id.tvEmptyHint);
        tvAttachmentName = findViewById(R.id.tvAttachmentName);
        layoutAttachment = findViewById(R.id.layoutAttachment);
        layoutContextBadge = findViewById(R.id.layoutContextBadge);
        viewContextRing = findViewById(R.id.viewContextRing);
        tvContextPercent = findViewById(R.id.tvContextPercent);
        if (layoutContextBadge != null) {
            layoutContextBadge.setOnClickListener(v ->
                    ContextRingView.showDetailDialog(this, currentContextUsage, 0xFF1A73E8));
        }
        layoutPendingInteraction = findViewById(R.id.layoutPendingInteraction);
        scrollInteractionBody = findViewById(R.id.scrollInteractionBody);
        containerInteractionQuestions = findViewById(R.id.containerInteractionQuestions);
        layoutInteractionActions = findViewById(R.id.layoutInteractionActions);
        tvInteractionHeader = findViewById(R.id.tvInteractionHeader);
        btnToggleInteraction = findViewById(R.id.btnToggleInteraction);
        btnSkipInteraction = findViewById(R.id.btnSkipInteraction);
        btnSubmitInteraction = findViewById(R.id.btnSubmitInteraction);
        rvMessages = findViewById(R.id.rvMessages);
        rvSidebar = findViewById(R.id.rvSidebar);
        etPrompt = findViewById(R.id.etPrompt);
        btnModel = findViewById(R.id.btnModel);
        btnSend = findViewById(R.id.btnSend);

        rvMessages.setLayoutManager(new LinearLayoutManager(this));
        msgAdapter = new Adapters.MessageAdapter(api, this::showFileActionDialog);
        rvMessages.setAdapter(msgAdapter);

        rvSidebar.setLayoutManager(new LinearLayoutManager(this));
        sidebarAdapter = new Adapters.SidebarAdapter(new Adapters.SidebarListener() {
            @Override
            public void onToggleProject(Adapters.ProjectItem project) {
                String key = projectKey(project);
                if (expandedProjectPaths.contains(key)) {
                    expandedProjectPaths.remove(key);
                } else {
                    expandedProjectPaths.add(key);
                    if (project.path != null && !project.path.isEmpty()) {
                        api.setSelectedProject(project.name, project.path);
                    }
                }
                rebuildSidebar();
            }

            @Override
            public void onNewConvInProject(Adapters.ProjectItem project) {
                startNewConversation(project.id, project.path, project.name);
            }

            @Override
            public void onSelectConversation(Adapters.ConversationItem conv) {
                drawerLayout.closeDrawer(GravityCompat.START);
                clearPendingInteraction();
                currentConversationId = conv.id;
                if (conv.workspacePath != null && !conv.workspacePath.isEmpty()) {
                    api.setSelectedProject(conv.workspaceName, conv.workspacePath);
                }
                tvTitle.setText(conv.title);
                loadMessages(conv.id, true);
                rebuildSidebar();
            }
        });
        rvSidebar.setAdapter(sidebarAdapter);

        findViewById(R.id.btnMenu).setOnClickListener(v -> {
            loadProjects();
            loadConversations();
            drawerLayout.openDrawer(GravityCompat.START);
        });

        findViewById(R.id.btnRefresh).setOnClickListener(v -> {
            checkConnectionAndLoad();
            if (!currentConversationId.isEmpty()) {
                loadMessages(currentConversationId, true);
            }
        });

        findViewById(R.id.btnSettings).setOnClickListener(v -> showSettingsDialog());

        findViewById(R.id.btnNewConversation).setOnClickListener(v -> showNewConvProjectPicker());

        findViewById(R.id.btnNewProject).setOnClickListener(v -> showNewProjectDialog());

        btnModel.setOnClickListener(v -> showModelPickerDialog());
        findViewById(R.id.btnAttach).setOnClickListener(v -> showAttachBottomSheet());
        tvAttachmentName.setOnClickListener(v -> showPendingAttachmentsDialog());
        findViewById(R.id.btnRemoveAttachment).setOnClickListener(v -> clearAttachment());
        findViewById(R.id.btnFiles).setOnClickListener(v -> showProjectFilesDialog(false));
        btnSend.setOnClickListener(v -> sendPrompt());

        btnToggleInteraction.setOnClickListener(v -> {
            interactionCollapsed = !interactionCollapsed;
            applyInteractionCollapseState();
        });
        btnSkipInteraction.setOnClickListener(v -> submitPendingInteraction(true));
        btnSubmitInteraction.setOnClickListener(v -> submitPendingInteraction(false));
    }

    private void showAttachBottomSheet() {
        BottomSheetDialog sheet = new BottomSheetDialog(this);
        View view = getLayoutInflater().inflate(R.layout.dialog_attach_menu, null);

        view.findViewById(R.id.optAlbum).setOnClickListener(v -> {
            sheet.dismiss();
            launchAlbumPicker(false);
        });
        view.findViewById(R.id.optCamera).setOnClickListener(v -> {
            sheet.dismiss();
            launchCameraCapture(false);
        });
        view.findViewById(R.id.optSystemFile).setOnClickListener(v -> {
            sheet.dismiss();
            filePickerLauncher.launch(new String[]{"*/*"});
        });
        view.findViewById(R.id.optCloudPcFile).setOnClickListener(v -> {
            sheet.dismiss();
            showProjectFilesDialog(true);
        });

        sheet.setContentView(view);
        sheet.show();
    }

    private void showTransferUploadOptions() {
        String[] opts = {
                "🖼️ 手机相册（按文件夹选图/视频）",
                "📷 现场拍照上传",
                "📁 手机文件 / 云盘"
        };
        new AlertDialog.Builder(this)
                .setTitle("选择上传方式")
                .setItems(opts, (d, which) -> {
                    if (which == 0) {
                        launchAlbumPicker(true);
                    } else if (which == 1) {
                        launchCameraCapture(true);
                    } else {
                        transferUploadLauncher.launch(new String[]{"*/*"});
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void launchAlbumPicker(boolean forTransferDir) {
        albumForTransferDir = forTransferDir;
        Intent intent = new Intent(this, AlbumPickerActivity.class);
        albumPickerLauncher.launch(intent);
    }

    private void launchCameraCapture(boolean forTransferDir) {
        try {
            File camDir = new File(getCacheDir(), "camera");
            if (!camDir.exists()) camDir.mkdirs();

            // 顺手清理超过 24 小时的临时拍照缓存
            File[] oldFiles = camDir.listFiles();
            if (oldFiles != null) {
                long cutoff = System.currentTimeMillis() - 24L * 3600L * 1000L;
                for (File f : oldFiles) {
                    if (f.isFile() && f.lastModified() < cutoff) {
                        //noinspection ResultOfMethodCallIgnored
                        f.delete();
                    }
                }
            }

            String stamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(new Date());
            File photoFile = new File(camDir, "IMG_" + stamp + ".jpg");
            Uri photoUri = FileProvider.getUriForFile(this, "com.agy.remote.fileprovider", photoFile);

            pendingCameraUri = photoUri;
            cameraForTransferDir = forTransferDir;
            cameraLauncher.launch(photoUri);
        } catch (Exception e) {
            pendingCameraUri = null;
            Toast.makeText(this, "无法启动相机: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private String projectKey(Adapters.ProjectItem p) {
        if (p == null) return "";
        if (p.id != null && !p.id.isEmpty()) return "id:" + p.id;
        return "path:" + (p.path != null ? p.path.toLowerCase() : p.name);
    }

    private String normPath(String p) {
        if (p == null) return "";
        String s = p.trim().replace('/', '\\').toLowerCase();
        while (s.endsWith("\\") && s.length() > 3) {
            s = s.substring(0, s.length() - 1);
        }
        return s;
    }

    private void showNewConvProjectPicker() {
        if (allProjects.isEmpty()) {
            startNewConversation("", "", "独立小任务");
            return;
        }
        String[] labels = new String[allProjects.size() + 1];
        labels[0] = "💬 无项目（独立会话）";
        for (int i = 0; i < allProjects.size(); i++) {
            labels[i + 1] = "📁 " + allProjects.get(i).name;
        }
        new AlertDialog.Builder(this)
                .setTitle("选择新会话归属项目")
                .setItems(labels, (d, which) -> {
                    if (which == 0) {
                        startNewConversation("", "", "独立小任务");
                    } else {
                        Adapters.ProjectItem p = allProjects.get(which - 1);
                        startNewConversation(p.id, p.path, p.name);
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void startNewConversation(String projectId, String projectPath, String projectName) {
        currentConversationId = "";
        targetNewConvProjectId = projectId == null ? "" : projectId;
        targetNewConvProjectPath = projectPath == null ? "" : projectPath;
        if (!targetNewConvProjectId.isEmpty() || !targetNewConvProjectPath.isEmpty()) {
            if (!targetNewConvProjectPath.isEmpty()) {
                api.setSelectedProject(projectName, targetNewConvProjectPath);
            }
            tvTitle.setText("新建会话 · " + projectName);
        } else {
            tvTitle.setText("新建独立会话");
        }
        msgAdapter.setItems(new ArrayList<>());
        clearPendingInteraction();
        currentContextUsage = null;
        ContextRingView.bindBadge(layoutContextBadge, viewContextRing, tvContextPercent, null, 0xFF1A73E8);
        rvMessages.setVisibility(View.GONE);
        tvEmptyHint.setVisibility(View.VISIBLE);
        tvRunningBanner.setVisibility(View.GONE);
        drawerLayout.closeDrawer(GravityCompat.START);
        rebuildSidebar();
    }

    private void checkConnectionAndLoad() {
        api.get("/api/ping", new ApiClient.JsonCallback() {
            @Override
            public void onSuccess(JSONObject json) {
                String ver = json.optString("version", "");
                tvSubtitle.setText("● 已连接云电脑 (v" + ver + ")");
                tvSubtitle.setTextColor(getColor(R.color.status_idle));
                loadModels();
                loadProjects();
                loadConversations();
            }

            @Override
            public void onError(String message) {
                tvSubtitle.setText("● 连接失败，请点右上角 ⚙ 设置");
                tvSubtitle.setTextColor(0xFFEF4444);
            }
        });
    }

    private void loadModels() {
        loadModels(null);
    }

    private void loadModels(Runnable onComplete) {
        api.get("/api/models", new ApiClient.JsonCallback() {
            @Override
            public void onSuccess(JSONObject json) {
                JSONArray arr = json.optJSONArray("models");
                allModels.clear();
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject o = arr.optJSONObject(i);
                        if (o == null) continue;
                        Adapters.ModelItem m = new Adapters.ModelItem();
                        m.id = o.optString("id");
                        m.name = o.optString("name");
                        m.shortName = o.optString("shortName", m.name);
                        m.quotaGroupId = o.optString("quotaGroupId", "");
                        m.fiveHourQuota = o.optInt("fiveHourQuota", o.optInt("quota", 100));
                        m.weeklyQuota = o.isNull("weeklyQuota") ? -1 : o.optInt("weeklyQuota", -1);
                        allModels.add(m);
                    }
                }

                quotaGroups.clear();
                JSONArray qgArr = json.optJSONArray("quotaGroups");
                if (qgArr != null) {
                    for (int i = 0; i < qgArr.length(); i++) {
                        JSONObject go = qgArr.optJSONObject(i);
                        if (go == null) continue;
                        Adapters.QuotaGroup g = new Adapters.QuotaGroup();
                        g.groupId = go.optString("groupId", "");
                        g.displayName = go.optString("displayName", "");
                        g.weekly = parseQuotaBucket(go.optJSONObject("weekly"));
                        g.fiveHour = parseQuotaBucket(go.optJSONObject("fiveHour"));
                        quotaGroups.add(g);
                    }
                }

                modelFamilies.clear();
                JSONArray famArr = json.optJSONArray("modelFamilies");
                if (famArr != null) {
                    for (int i = 0; i < famArr.length(); i++) {
                        JSONObject fo = famArr.optJSONObject(i);
                        if (fo == null) continue;
                        Adapters.ModelFamily fam = new Adapters.ModelFamily();
                        fam.familyId = fo.optString("familyId", "");
                        fam.displayName = fo.optString("displayName", "");
                        fam.quotaGroupId = fo.optString("quotaGroupId", "");
                        fam.tag = fo.optString("tag", "");
                        fam.description = fo.optString("description", "");
                        fam.hasThinkingLevels = fo.optBoolean("hasThinkingLevels", false);
                        JSONArray vArr = fo.optJSONArray("variants");
                        if (vArr != null) {
                            for (int j = 0; j < vArr.length(); j++) {
                                JSONObject vo = vArr.optJSONObject(j);
                                if (vo == null) continue;
                                Adapters.ModelVariant v = new Adapters.ModelVariant();
                                v.id = vo.optString("id", "");
                                v.modelId = vo.optString("modelId", "");
                                v.label = vo.optString("label", "");
                                v.tierKey = vo.optString("tierKey", "");
                                v.tierName = vo.optString("tierName", "");
                                v.tierEn = vo.optString("tierEn", "");
                                v.tierDesc = vo.optString("tierDesc", "");
                                v.isDefault = vo.optBoolean("isDefault", false);
                                fam.variants.add(v);
                            }
                        }
                        if (!fam.variants.isEmpty()) {
                            modelFamilies.add(fam);
                        }
                    }
                }

                updateModelButton();
                if (activeModelPickerSheet != null && activeModelPickerSheet.isShowing()) {
                    activeModelPickerSheet.updateData(quotaGroups, modelFamilies, allModels, api.getSelectedModel());
                }
                if (onComplete != null) onComplete.run();
            }

            @Override
            public void onError(String message) {
                if (onComplete != null) onComplete.run();
            }
        });
    }

    private Adapters.QuotaBucket parseQuotaBucket(JSONObject bo) {
        if (bo == null) return null;
        Adapters.QuotaBucket b = new Adapters.QuotaBucket();
        b.bucketId = bo.optString("bucketId", "");
        b.percent = bo.optInt("percent", 100);
        b.resetTime = bo.optString("resetTime", "");
        b.resetText = bo.optString("resetText", "");
        return b;
    }

    private void loadProjects() {
        api.get("/api/projects", new ApiClient.JsonCallback() {
            @Override
            public void onSuccess(JSONObject json) {
                JSONArray arr = json.optJSONArray("projects");
                allProjects.clear();
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject o = arr.optJSONObject(i);
                        Adapters.ProjectItem p = new Adapters.ProjectItem();
                        p.id = o.optString("id", "");
                        p.name = o.optString("name");
                        p.path = o.optString("path", "");
                        allProjects.add(p);
                    }
                }
                rebuildSidebar();
            }

            @Override
            public void onError(String message) {
            }
        });
    }

    private void loadConversations() {
        api.get("/api/conversations", new ApiClient.JsonCallback() {
            @Override
            public void onSuccess(JSONObject json) {
                JSONArray arr = json.optJSONArray("conversations");
                allConversations.clear();
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject o = arr.optJSONObject(i);
                        Adapters.ConversationItem item = new Adapters.ConversationItem();
                        item.id = o.optString("id");
                        item.title = o.optString("title", "未命名会话");
                        item.status = o.optString("status", "");
                        item.stepCount = o.optInt("stepCount", 0);
                        item.projectId = o.optString("projectId", "");
                        item.workspacePath = o.optString("workspacePath", "");
                        item.workspaceName = o.optString("workspaceName", "");
                        item.lastModifiedTime = o.optString("lastModifiedTime", "");
                        item.sortTs = o.optDouble("sortTs", 0.0);
                        allConversations.add(item);
                    }
                }
                rebuildSidebar();
            }

            @Override
            public void onError(String message) {
                Toast.makeText(MainActivity.this, message, Toast.LENGTH_SHORT).show();
            }
        });
    }

    private void rebuildSidebar() {
        List<Adapters.SidebarNode> nodes = new ArrayList<>();
        Set<String> assignedConvIds = new HashSet<>();

        // 1. 项目手风琴树（优先按原生 projectId 精确归属，其次按规范化路径兜底）
        for (Adapters.ProjectItem p : allProjects) {
            List<Adapters.ConversationItem> childConvs = new ArrayList<>();
            String normProjPath = normPath(p.path);
            for (Adapters.ConversationItem c : allConversations) {
                if (assignedConvIds.contains(c.id)) continue;
                boolean matchById = p.id != null && !p.id.isEmpty()
                        && c.projectId != null && p.id.equals(c.projectId);
                boolean matchByPath = (c.projectId == null || c.projectId.isEmpty())
                        && !normProjPath.isEmpty()
                        && normProjPath.equals(normPath(c.workspacePath));
                if (matchById || matchByPath) {
                    childConvs.add(c);
                    assignedConvIds.add(c.id);
                }
            }
            boolean isExpanded = expandedProjectPaths.contains(projectKey(p));

            Adapters.SidebarNode pNode = new Adapters.SidebarNode();
            pNode.type = Adapters.SidebarNode.TYPE_PROJECT;
            pNode.project = p;
            pNode.projectConvCount = childConvs.size();
            pNode.expanded = isExpanded;
            nodes.add(pNode);

            if (isExpanded) {
                for (Adapters.ConversationItem c : childConvs) {
                    Adapters.SidebarNode cNode = new Adapters.SidebarNode();
                    cNode.type = Adapters.SidebarNode.TYPE_CONVERSATION;
                    cNode.conversation = c;
                    cNode.indented = true;
                    nodes.add(cNode);
                }
            }
        }

        // 2. 独立会话（未归属到任何项目的会话）
        List<Adapters.ConversationItem> standalone = new ArrayList<>();
        for (Adapters.ConversationItem c : allConversations) {
            if (!assignedConvIds.contains(c.id)) {
                standalone.add(c);
            }
        }
        if (!standalone.isEmpty()) {
            Adapters.SidebarNode hdr = new Adapters.SidebarNode();
            hdr.type = Adapters.SidebarNode.TYPE_HEADER;
            hdr.headerTitle = "独立会话 (" + standalone.size() + ")";
            nodes.add(hdr);

            for (Adapters.ConversationItem c : standalone) {
                Adapters.SidebarNode cNode = new Adapters.SidebarNode();
                cNode.type = Adapters.SidebarNode.TYPE_CONVERSATION;
                cNode.conversation = c;
                cNode.indented = false;
                nodes.add(cNode);
            }
        }

        sidebarAdapter.setNodes(nodes, currentConversationId);
    }

    private void loadMessages(String cid, boolean scrollToBottom) {
        api.get("/api/conversations/" + cid + "/messages", new ApiClient.JsonCallback() {
            @Override
            public void onSuccess(JSONObject json) {
                String status = json.optString("status", "CASCADE_RUN_STATUS_IDLE");
                boolean running = status.contains("RUNNING");
                JSONObject pending = json.optJSONObject("pendingInteraction");
                currentContextUsage = json.optJSONObject("contextUsage");
                ContextRingView.bindBadge(layoutContextBadge, viewContextRing, tvContextPercent, currentContextUsage, 0xFF1A73E8);

                String title = json.optString("title", "");
                if (!title.isEmpty()) {
                    tvTitle.setText(title);
                }

                JSONArray arr = json.optJSONArray("messages");
                List<Adapters.MessageItem> list = new ArrayList<>();
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject o = arr.optJSONObject(i);
                        Adapters.MessageItem m = new Adapters.MessageItem();
                        m.role = o.optString("role", "assistant");
                        m.content = o.optString("content", "");
                        m.thinking = o.optString("thinking", "");
                        m.status = o.optString("status", "DONE");
                        m.createdAt = o.optString("createdAt", "");

                        JSONArray toolsArr = o.optJSONArray("tools");
                        if (toolsArr != null && toolsArr.length() > 0) {
                            StringBuilder sb = new StringBuilder();
                            for (int j = 0; j < toolsArr.length(); j++) {
                                if (j > 0) sb.append(", ");
                                sb.append(toolsArr.optString(j));
                            }
                            m.toolsSummary = sb.toString();
                        }
                        list.add(m);
                    }
                }

                if (list.isEmpty()) {
                    tvEmptyHint.setVisibility(View.VISIBLE);
                    rvMessages.setVisibility(View.GONE);
                } else {
                    tvEmptyHint.setVisibility(View.GONE);
                    rvMessages.setVisibility(View.VISIBLE);
                    msgAdapter.setItems(list);
                    if (scrollToBottom) {
                        rvMessages.scrollToPosition(list.size() - 1);
                    }
                }

                if (pending != null && "ask_question".equals(pending.optString("type"))) {
                    tvRunningBanner.setText("⏸ AI 正在等待您选择下方选项（也可直接打字回复）");
                    tvRunningBanner.setVisibility(View.VISIBLE);
                    String newKey = cid + ":" + pending.optInt("stepIndex", -1);
                    if (!newKey.equals(activeInteractionKey)) {
                        activeInteractionKey = newKey;
                        interactionCollapsed = false;
                        renderPendingInteraction(pending);
                        if (!list.isEmpty()) {
                            rvMessages.scrollToPosition(list.size() - 1);
                        }
                    }
                } else if (pending != null) {
                    clearPendingInteraction();
                    tvRunningBanner.setText("⏸ AI 正在等待桌面端确认操作...");
                    tvRunningBanner.setVisibility(View.VISIBLE);
                } else {
                    clearPendingInteraction();
                    tvRunningBanner.setText("云电脑正在干活中，您可以放心切走或关闭APP...");
                    tvRunningBanner.setVisibility(running ? View.VISIBLE : View.GONE);
                }
            }

            @Override
            public void onError(String message) {
            }
        });
    }

    private void sendPrompt() {
        if (isSending) return;
        String text = etPrompt.getText().toString().trim();
        if (text.isEmpty() && pendingAttachments.isEmpty()) {
            Toast.makeText(this, "请输入指令内容", Toast.LENGTH_SHORT).show();
            return;
        }
        String finalPrompt = buildFinalPromptWithAttachments(text);

        isSending = true;
        btnSend.setEnabled(false);
        btnSend.setText("发送中");

        try {
            if (currentConversationId.isEmpty()) {
                JSONObject body = new JSONObject();
                body.put("prompt", finalPrompt);
                body.put("model", api.getSelectedModel());
                String titleHint = text.isEmpty() ? pendingAttachments.get(0).name : text;
                if (titleHint.length() > 24) titleHint = titleHint.substring(0, 24);
                body.put("title", titleHint);
                if (!targetNewConvProjectId.isEmpty()) {
                    body.put("project_id", targetNewConvProjectId);
                }
                if (!targetNewConvProjectPath.isEmpty()) {
                    body.put("project_path", targetNewConvProjectPath);
                }

                api.post("/api/conversations", body, new ApiClient.JsonCallback() {
                    @Override
                    public void onSuccess(JSONObject json) {
                        resetSendState();
                        etPrompt.setText("");
                        clearAttachment();
                        String cid = json.optString("conversationId", "");
                        String pid = json.optString("projectId", targetNewConvProjectId);
                        if (pid != null && !pid.isEmpty()) {
                            expandedProjectPaths.add("id:" + pid);
                        }
                        if (!cid.isEmpty()) {
                            currentConversationId = cid;
                            tvRunningBanner.setVisibility(View.VISIBLE);
                            loadConversations();
                            loadMessages(cid, true);
                        }
                    }

                    @Override
                    public void onError(String message) {
                        resetSendState();
                        Toast.makeText(MainActivity.this, message, Toast.LENGTH_LONG).show();
                    }
                });
            } else {
                JSONObject body = new JSONObject();
                body.put("content", finalPrompt);
                body.put("model", api.getSelectedModel());
                api.post("/api/conversations/" + currentConversationId + "/messages", body, new ApiClient.JsonCallback() {
                    @Override
                    public void onSuccess(JSONObject json) {
                        resetSendState();
                        etPrompt.setText("");
                        clearAttachment();
                        clearPendingInteraction();
                        tvRunningBanner.setText("云电脑正在干活中，您可以放心切走或关闭APP...");
                        tvRunningBanner.setVisibility(View.VISIBLE);
                        loadMessages(currentConversationId, true);
                    }

                    @Override
                    public void onError(String message) {
                        resetSendState();
                        Toast.makeText(MainActivity.this, message, Toast.LENGTH_LONG).show();
                    }
                });
            }
        } catch (Exception e) {
            resetSendState();
            Toast.makeText(this, "构造请求失败: " + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private void resetSendState() {
        isSending = false;
        btnSend.setEnabled(true);
        btnSend.setText("发送");
    }

    private int dp(int val) {
        return Math.round(val * getResources().getDisplayMetrics().density);
    }

    private void applyInteractionCollapseState() {
        if (interactionCollapsed) {
            scrollInteractionBody.setVisibility(View.GONE);
            layoutInteractionActions.setVisibility(View.GONE);
            btnToggleInteraction.setText("展开");
        } else {
            scrollInteractionBody.setVisibility(View.VISIBLE);
            layoutInteractionActions.setVisibility(View.VISIBLE);
            btnToggleInteraction.setText("收起");
        }
    }

    private void clearPendingInteraction() {
        activeInteractionKey = "";
        activeInteractionJson = null;
        isSubmittingInteraction = false;
        interactionCollapsed = false;
        interactionSelections.clear();
        interactionWriteIns.clear();
        if (containerInteractionQuestions != null) {
            containerInteractionQuestions.removeAllViews();
        }
        if (layoutPendingInteraction != null) {
            layoutPendingInteraction.setVisibility(View.GONE);
        }
        if (btnSubmitInteraction != null) {
            btnSubmitInteraction.setEnabled(true);
            btnSubmitInteraction.setText("提交选择");
        }
        if (btnSkipInteraction != null) {
            btnSkipInteraction.setEnabled(true);
        }
    }

    private void renderPendingInteraction(JSONObject pending) {
        activeInteractionJson = pending;
        interactionSelections.clear();
        interactionWriteIns.clear();
        containerInteractionQuestions.removeAllViews();

        JSONArray questions = pending.optJSONArray("questions");
        if (questions == null || questions.length() == 0) {
            clearPendingInteraction();
            return;
        }

        tvInteractionHeader.setText(questions.length() > 1
                ? "🙋 AI 需要你确认 (" + questions.length() + " 题)"
                : "🙋 AI 需要你确认");

        for (int qIdx = 0; qIdx < questions.length(); qIdx++) {
            JSONObject qObj = questions.optJSONObject(qIdx);
            if (qObj == null) continue;
            final String qText = qObj.optString("question", "");
            final boolean isMulti = qObj.optBoolean("isMultiSelect", false);
            JSONArray opts = qObj.optJSONArray("options");

            final Set<String> selectedIds = new HashSet<>();
            interactionSelections.add(selectedIds);

            TextView tvQ = new TextView(this);
            String prefix = questions.length() > 1 ? ((qIdx + 1) + ". ") : "";
            tvQ.setText(prefix + qText + (isMulti ? "（多选）" : "（单选）"));
            tvQ.setTextColor(ContextCompat.getColor(this, R.color.text_primary));
            tvQ.setTextSize(13.5f);
            tvQ.setTypeface(null, android.graphics.Typeface.BOLD);
            LinearLayout.LayoutParams qLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            if (qIdx > 0) qLp.topMargin = dp(12);
            qLp.bottomMargin = dp(6);
            tvQ.setLayoutParams(qLp);
            containerInteractionQuestions.addView(tvQ);

            final List<LinearLayout> rowViews = new ArrayList<>();
            final List<TextView> checkViews = new ArrayList<>();
            final List<String> rowOptIds = new ArrayList<>();

            if (opts != null) {
                for (int oIdx = 0; oIdx < opts.length(); oIdx++) {
                    JSONObject opt = opts.optJSONObject(oIdx);
                    if (opt == null) continue;
                    final String optId = opt.optString("id", String.valueOf(oIdx + 1));
                    String rawText = opt.optString("text", "").trim();
                    boolean isRec = false;
                    if (rawText.startsWith("(Recommended)")) {
                        isRec = true;
                        rawText = rawText.substring("(Recommended)".length()).trim();
                    } else if (rawText.startsWith("（推荐）")) {
                        isRec = true;
                        rawText = rawText.substring("（推荐）".length()).trim();
                    }

                    LinearLayout row = new LinearLayout(this);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    row.setGravity(android.view.Gravity.CENTER_VERTICAL);
                    row.setBackgroundResource(R.drawable.bg_option_normal);
                    row.setPadding(dp(10), dp(9), dp(10), dp(9));
                    LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                    rowLp.bottomMargin = dp(6);
                    row.setLayoutParams(rowLp);

                    TextView tvMark = new TextView(this);
                    tvMark.setText(isMulti ? "☐" : "○");
                    tvMark.setTextSize(16f);
                    tvMark.setTextColor(ContextCompat.getColor(this, R.color.text_secondary));
                    LinearLayout.LayoutParams markLp = new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                    markLp.setMarginEnd(dp(8));
                    tvMark.setLayoutParams(markLp);
                    row.addView(tvMark);

                    TextView tvLabel = new TextView(this);
                    tvLabel.setText(rawText);
                    tvLabel.setTextSize(13f);
                    tvLabel.setTextColor(ContextCompat.getColor(this, R.color.text_primary));
                    tvLabel.setLayoutParams(new LinearLayout.LayoutParams(
                            0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                    row.addView(tvLabel);

                    if (isRec) {
                        TextView tvRec = new TextView(this);
                        tvRec.setText("推荐");
                        tvRec.setTextSize(10.5f);
                        tvRec.setTextColor(android.graphics.Color.parseColor("#065F46"));
                        tvRec.setBackgroundColor(android.graphics.Color.parseColor("#D1FAE5"));
                        tvRec.setPadding(dp(6), dp(2), dp(6), dp(2));
                        LinearLayout.LayoutParams recLp = new LinearLayout.LayoutParams(
                                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                        recLp.setMarginStart(dp(6));
                        tvRec.setLayoutParams(recLp);
                        row.addView(tvRec);
                    }

                    rowViews.add(row);
                    checkViews.add(tvMark);
                    rowOptIds.add(optId);

                    final int capturedIndex = rowViews.size() - 1;
                    row.setOnClickListener(v -> {
                        if (isMulti) {
                            if (selectedIds.contains(optId)) {
                                selectedIds.remove(optId);
                                row.setBackgroundResource(R.drawable.bg_option_normal);
                                tvMark.setText("☐");
                                tvMark.setTextColor(ContextCompat.getColor(this, R.color.text_secondary));
                            } else {
                                selectedIds.add(optId);
                                row.setBackgroundResource(R.drawable.bg_option_selected);
                                tvMark.setText("☑");
                                tvMark.setTextColor(ContextCompat.getColor(this, R.color.accent_blue));
                            }
                        } else {
                            selectedIds.clear();
                            selectedIds.add(optId);
                            for (int k = 0; k < rowViews.size(); k++) {
                                boolean sel = (k == capturedIndex);
                                rowViews.get(k).setBackgroundResource(
                                        sel ? R.drawable.bg_option_selected : R.drawable.bg_option_normal);
                                checkViews.get(k).setText(sel ? "●" : "○");
                                checkViews.get(k).setTextColor(ContextCompat.getColor(
                                        this, sel ? R.color.accent_blue : R.color.text_secondary));
                            }
                        }
                    });

                    containerInteractionQuestions.addView(row);
                }
            }

            EditText etOther = new EditText(this);
            etOther.setHint("其他补充说明（选填）");
            etOther.setTextSize(13f);
            etOther.setSingleLine(true);
            etOther.setBackgroundResource(R.drawable.bg_option_normal);
            etOther.setPadding(dp(10), dp(8), dp(10), dp(8));
            etOther.setTextColor(ContextCompat.getColor(this, R.color.text_primary));
            etOther.setHintTextColor(ContextCompat.getColor(this, R.color.text_secondary));
            LinearLayout.LayoutParams otherLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            otherLp.topMargin = dp(2);
            etOther.setLayoutParams(otherLp);
            interactionWriteIns.add(etOther);
            containerInteractionQuestions.addView(etOther);
        }

        // 限制卡片内容区最大高度，防止多选项时挤掉消息流
        layoutPendingInteraction.setVisibility(View.VISIBLE);
        applyInteractionCollapseState();
        scrollInteractionBody.post(() -> {
            int maxH = Math.round(getResources().getDisplayMetrics().heightPixels * 0.42f);
            int measured = containerInteractionQuestions.getHeight();
            LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) scrollInteractionBody.getLayoutParams();
            int targetH = (measured > maxH) ? maxH : LinearLayout.LayoutParams.WRAP_CONTENT;
            if (lp.height != targetH) {
                lp.height = targetH;
                scrollInteractionBody.setLayoutParams(lp);
            }
        });
    }

    private void submitPendingInteraction(boolean cancelled) {
        if (isSubmittingInteraction || activeInteractionJson == null || currentConversationId.isEmpty()) {
            return;
        }

        JSONArray responsesArr = new JSONArray();
        if (!cancelled) {
            boolean hasAnyAnswer = false;
            JSONArray questions = activeInteractionJson.optJSONArray("questions");
            int qCount = questions != null ? questions.length() : 0;
            for (int i = 0; i < qCount; i++) {
                JSONObject qObj = questions.optJSONObject(i);
                if (qObj == null) continue;
                Set<String> selIds = i < interactionSelections.size() ? interactionSelections.get(i) : new HashSet<>();
                String writeIn = i < interactionWriteIns.size()
                        ? interactionWriteIns.get(i).getText().toString().trim() : "";
                boolean answered = !selIds.isEmpty() || !writeIn.isEmpty();
                if (answered) hasAnyAnswer = true;
                try {
                    JSONObject item = new JSONObject();
                    item.put("question", qObj.optString("question", ""));
                    JSONArray opts = qObj.optJSONArray("options");
                    item.put("options", opts != null ? opts : new JSONArray());
                    item.put("isMultiSelect", qObj.optBoolean("isMultiSelect", false));
                    JSONArray selArr = new JSONArray();
                    for (String id : selIds) {
                        selArr.put(id);
                    }
                    item.put("selectedOptionIds", selArr);
                    item.put("writeInResponse", writeIn);
                    item.put("skipped", !answered);
                    responsesArr.put(item);
                } catch (Exception ignored) {
                }
            }
            if (!hasAnyAnswer) {
                Toast.makeText(this, "请至少选择一项，或填写补充说明", Toast.LENGTH_SHORT).show();
                return;
            }
        }

        isSubmittingInteraction = true;
        btnSubmitInteraction.setEnabled(false);
        btnSkipInteraction.setEnabled(false);
        btnSubmitInteraction.setText(cancelled ? "取消中..." : "提交中...");

        try {
            JSONObject body = new JSONObject();
            body.put("trajectoryId", activeInteractionJson.optString("trajectoryId", ""));
            body.put("stepIndex", activeInteractionJson.optInt("stepIndex", -1));
            body.put("type", "ask_question");
            body.put("cancelled", cancelled);
            body.put("responses", responsesArr);

            final String targetCid = currentConversationId;
            api.post("/api/conversations/" + targetCid + "/interaction", body, new ApiClient.JsonCallback() {
                @Override
                public void onSuccess(JSONObject json) {
                    clearPendingInteraction();
                    tvRunningBanner.setText("云电脑正在干活中，您可以放心切走或关闭APP...");
                    tvRunningBanner.setVisibility(View.VISIBLE);
                    Toast.makeText(MainActivity.this, cancelled ? "已跳过该问题" : "已提交选择，AI 继续执行", Toast.LENGTH_SHORT).show();
                    pollHandler.postDelayed(() -> {
                        if (targetCid.equals(currentConversationId)) {
                            loadMessages(targetCid, true);
                        }
                    }, 300);
                }

                @Override
                public void onError(String message) {
                    isSubmittingInteraction = false;
                    btnSubmitInteraction.setEnabled(true);
                    btnSkipInteraction.setEnabled(true);
                    btnSubmitInteraction.setText("提交选择");
                    Toast.makeText(MainActivity.this, "提交失败: " + message, Toast.LENGTH_LONG).show();
                }
            });
        } catch (Exception e) {
            isSubmittingInteraction = false;
            btnSubmitInteraction.setEnabled(true);
            btnSkipInteraction.setEnabled(true);
            btnSubmitInteraction.setText("提交选择");
            Toast.makeText(this, "构造交互请求失败: " + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private void uploadSelectedFile(Uri uri) {
        String uploadProj = !targetNewConvProjectPath.isEmpty()
                ? targetNewConvProjectPath : api.getSelectedProjectPath();
        uploadUriWithProgress(uri, uploadProj, null, false);
    }

    private void uploadFileToTransferDir(Uri uri) {
        if (currentTransferDir.isEmpty()) return;
        uploadUriWithProgress(uri, null, currentTransferDir, true);
    }

    private void uploadUriWithProgress(Uri uri, String projectPath, String targetDir, boolean refreshBrowser) {
        String filename = queryFileName(uri);
        long totalSize = queryFileSize(uri);

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(48, 32, 48, 24);
        TextView tvProg = new TextView(this);
        tvProg.setText("准备上传...");
        tvProg.setTextSize(13);
        ProgressBar pb = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        pb.setMax(100);
        pb.setIndeterminate(totalSize <= 0);
        LinearLayout.LayoutParams pbLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        pbLp.topMargin = 20;
        pb.setLayoutParams(pbLp);
        box.addView(tvProg);
        box.addView(pb);

        final Call[] callRef = new Call[1];
        AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle("正在上传 " + filename)
                .setView(box)
                .setCancelable(false)
                .setNegativeButton("取消", (d, w) -> {
                    if (callRef[0] != null) callRef[0].cancel();
                })
                .show();

        callRef[0] = api.uploadStreamWithProgress(
                getContentResolver(), uri, filename, totalSize, projectPath, targetDir,
                (uploaded, total) -> {
                    if (total > 0) {
                        int pct = (int) (uploaded * 100 / total);
                        pb.setIndeterminate(false);
                        pb.setProgress(pct);
                        tvProg.setText(formatSize(uploaded) + " / " + formatSize(total) + " (" + pct + "%)");
                    } else {
                        tvProg.setText("已上传 " + formatSize(uploaded));
                    }
                },
                new ApiClient.JsonCallback() {
                    @Override
                    public void onSuccess(JSONObject json) {
                        dlg.dismiss();
                        if (refreshBrowser) {
                            Toast.makeText(MainActivity.this, "上传成功: " + json.optString("filename"), Toast.LENGTH_LONG).show();
                            browseFolder(targetDir, false);
                        } else {
                            String uploadedPath = json.optString("path", "");
                            String uploadedName = json.optString("filename", filename);
                            addAttachment(uploadedPath, uploadedName, false);
                            Toast.makeText(MainActivity.this, "已传到云电脑，可继续点 + 追加或直接发送", Toast.LENGTH_SHORT).show();
                        }
                    }

                    @Override
                    public void onError(String message) {
                        dlg.dismiss();
                        if (!message.contains("Canceled")) {
                            Toast.makeText(MainActivity.this, message, Toast.LENGTH_LONG).show();
                        }
                    }
                }
        );
    }

    private long queryFileSize(Uri uri) {
        ContentResolver cr = getContentResolver();
        try (Cursor cursor = cr.query(uri, null, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int idx = cursor.getColumnIndex(OpenableColumns.SIZE);
                if (idx >= 0 && !cursor.isNull(idx)) {
                    return cursor.getLong(idx);
                }
            }
        } catch (Exception ignored) {
        }
        return -1;
    }

    private String queryFileName(Uri uri) {
        String name = "file_" + System.currentTimeMillis();
        ContentResolver cr = getContentResolver();
        try (Cursor cursor = cr.query(uri, null, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) {
                    name = cursor.getString(idx);
                }
            }
        } catch (Exception ignored) {
        }
        return name;
    }

    private String buildFinalPromptWithAttachments(String text) {
        if (pendingAttachments.isEmpty()) return text;
        if (pendingAttachments.size() == 1) {
            PendingAttachment att = pendingAttachments.get(0);
            if (att.fromCloud) {
                return (text.isEmpty() ? "请查看并处理云电脑上的文件：" : text + "\n\n云电脑附件文件：") + att.path;
            }
            return (text.isEmpty() ? "请查看并处理我上传的文件：" : text + "\n\n附件文件位于云电脑：") + att.path;
        }
        StringBuilder sb = new StringBuilder();
        if (text.isEmpty()) {
            sb.append("请查看并处理以下云电脑上的文件：");
        } else {
            sb.append(text).append("\n\n附件文件位于云电脑：");
        }
        for (PendingAttachment att : pendingAttachments) {
            sb.append("\n- ").append(att.path);
        }
        return sb.toString();
    }

    private void addAttachment(String remotePath, String displayName, boolean fromCloud) {
        if (remotePath == null || remotePath.trim().isEmpty()) return;
        String cleanPath = remotePath.trim();
        for (PendingAttachment existing : pendingAttachments) {
            if (existing.path.equalsIgnoreCase(cleanPath)) {
                refreshAttachmentBar();
                return;
            }
        }
        String name = (displayName == null || displayName.trim().isEmpty())
                ? extractRemoteFileName(cleanPath) : displayName.trim();
        pendingAttachments.add(new PendingAttachment(cleanPath, name, fromCloud));
        refreshAttachmentBar();
    }

    private void refreshAttachmentBar() {
        if (pendingAttachments.isEmpty()) {
            layoutAttachment.setVisibility(View.GONE);
            return;
        }
        layoutAttachment.setVisibility(View.VISIBLE);
        if (pendingAttachments.size() == 1) {
            PendingAttachment att = pendingAttachments.get(0);
            String prefix = att.fromCloud ? "💻 " : "📎 ";
            String suffix = att.fromCloud ? " (云电脑)" : "";
            tvAttachmentName.setText(prefix + att.name + suffix);
        } else {
            StringBuilder names = new StringBuilder();
            for (int i = 0; i < pendingAttachments.size(); i++) {
                if (i > 0) names.append("、");
                names.append(pendingAttachments.get(i).name);
            }
            tvAttachmentName.setText("📎 已选 " + pendingAttachments.size() + " 个文件（点此管理）：" + names);
        }
    }

    private void showPendingAttachmentsDialog() {
        if (pendingAttachments.isEmpty()) return;
        String[] items = new String[pendingAttachments.size()];
        for (int i = 0; i < pendingAttachments.size(); i++) {
            PendingAttachment att = pendingAttachments.get(i);
            items[i] = (att.fromCloud ? "💻 " : "📎 ") + att.name + "\n" + att.path;
        }
        new AlertDialog.Builder(this)
                .setTitle("已附加的文件（点击某项可移除）")
                .setItems(items, (d, which) -> {
                    if (which >= 0 && which < pendingAttachments.size()) {
                        PendingAttachment removed = pendingAttachments.remove(which);
                        refreshAttachmentBar();
                        Toast.makeText(this, "已移除: " + removed.name, Toast.LENGTH_SHORT).show();
                    }
                })
                .setPositiveButton("+ 继续添加", (d, w) -> showAttachBottomSheet())
                .setNeutralButton("清空全部", (d, w) -> clearAttachment())
                .setNegativeButton("关闭", null)
                .show();
    }

    private void clearAttachment() {
        pendingAttachments.clear();
        layoutAttachment.setVisibility(View.GONE);
    }

    private String extractRemoteFileName(String path) {
        if (path == null) return "";
        String p = path.trim();
        while (p.length() > 1 && (p.endsWith("\\") || p.endsWith("/"))) {
            p = p.substring(0, p.length() - 1);
        }
        int slash = Math.max(p.lastIndexOf('\\'), p.lastIndexOf('/'));
        if (slash >= 0 && slash < p.length() - 1) {
            return p.substring(slash + 1);
        }
        return p;
    }

    private void showSettingsDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(48, 24, 48, 8);

        EditText etUrl = new EditText(this);
        etUrl.setHint("云电脑网关地址 (支持任意域名或 IP:端口)");
        etUrl.setText(api.getBaseUrl());
        box.addView(etUrl);

        LinearLayout quickRow = new LinearLayout(this);
        quickRow.setOrientation(LinearLayout.HORIZONTAL);
        quickRow.setPadding(0, 8, 0, 12);

        MaterialButton btnCf = new MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        btnCf.setText("☁ Cloudflare");
        btnCf.setTextSize(12);
        btnCf.setOnClickListener(v -> etUrl.setText("https://your-tunnel-domain.example.com"));

        MaterialButton btnFrp = new MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        btnFrp.setText("🖥 FRP 备用");
        btnFrp.setTextSize(12);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMarginStart(16);
        btnFrp.setLayoutParams(lp);
        btnFrp.setOnClickListener(v -> etUrl.setText("http://your-vps-ip:18900"));

        quickRow.addView(btnCf);
        quickRow.addView(btnFrp);
        box.addView(quickRow);

        EditText etToken = new EditText(this);
        etToken.setHint("访问密码（与服务端 config.json 一致）");
        etToken.setText(api.getToken());
        box.addView(etToken);

        TextView tvDlTitle = new TextView(this);
        tvDlTitle.setText("📁 手机下载保存文件夹");
        tvDlTitle.setTextSize(13f);
        tvDlTitle.setTextColor(0xFF1F2937);
        tvDlTitle.setPadding(0, 24, 0, 4);
        box.addView(tvDlTitle);

        TextView tvDlDir = new TextView(this);
        tvDlDir.setText("当前位置：" + api.getDownloadDirDisplayName());
        tvDlDir.setTextSize(12f);
        tvDlDir.setTextColor(0xFF6B7280);
        tvDlDir.setPadding(0, 0, 0, 8);
        box.addView(tvDlDir);
        tvSettingsDownloadDir = tvDlDir;

        LinearLayout dlBtnRow = new LinearLayout(this);
        dlBtnRow.setOrientation(LinearLayout.HORIZONTAL);
        dlBtnRow.setPadding(0, 0, 0, 8);

        MaterialButton btnPickDlDir = new MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        btnPickDlDir.setText("📂 选择文件夹");
        btnPickDlDir.setTextSize(12);
        btnPickDlDir.setOnClickListener(v -> launchDownloadDirPicker(null));

        MaterialButton btnResetDlDir = new MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        btnResetDlDir.setText("↩ 恢复默认");
        btnResetDlDir.setTextSize(12);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rlp.setMarginStart(16);
        btnResetDlDir.setLayoutParams(rlp);
        btnResetDlDir.setOnClickListener(v -> {
            api.clearDownloadTreeUri();
            tvDlDir.setText("当前位置：" + api.getDownloadDirDisplayName());
            Toast.makeText(this, "已恢复默认下载目录", Toast.LENGTH_SHORT).show();
        });

        dlBtnRow.addView(btnPickDlDir);
        dlBtnRow.addView(btnResetDlDir);
        box.addView(dlBtnRow);

        AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle("连接云电脑设置")
                .setView(box)
                .setPositiveButton("保存并测试", (d, w) -> {
                    api.saveServerConfig(etUrl.getText().toString(), etToken.getText().toString());
                    checkConnectionAndLoad();
                })
                .setNegativeButton("取消", null)
                .create();
        dlg.setOnDismissListener(d -> tvSettingsDownloadDir = null);
        dlg.show();
    }

    private String formatModelTierLabel(String raw, boolean compactForButton) {
        if (raw == null) return "";
        String tierTag = "";
        String base = raw;
        if (raw.contains("(XHigh)") || raw.contains("(xhigh)") || raw.contains("(Extra High)")) {
            tierTag = compactForButton ? "[超重]" : "〔超重度·XHigh〕";
            base = raw.replace("(XHigh)", "").replace("(xhigh)", "").replace("(Extra High)", "").trim();
        } else if (raw.contains("(Low)") || raw.contains("(low)")) {
            tierTag = compactForButton ? "[轻]" : "〔轻度·Low〕";
            base = raw.replace("(Low)", "").replace("(low)", "").trim();
        } else if (raw.contains("(Medium)") || raw.contains("(medium)")) {
            tierTag = compactForButton ? "[中]" : "〔中度·Med〕";
            base = raw.replace("(Medium)", "").replace("(medium)", "").trim();
        } else if (raw.contains("(High)") || raw.contains("(high)")) {
            tierTag = compactForButton ? "[重]" : "〔重度·High〕";
            base = raw.replace("(High)", "").replace("(high)", "").trim();
        }
        if (compactForButton) {
            if (base.startsWith("Gemini 4 ")) {
                base = base.substring("Gemini 4 ".length()).trim();
            } else if (base.startsWith("Claude ")) {
                base = base.substring("Claude ".length()).trim();
            }
            int maxBase = tierTag.isEmpty() ? 14 : 11;
            if (base.length() > maxBase) {
                base = base.substring(0, maxBase) + "…";
            }
            return tierTag.isEmpty() ? base : (base + " " + tierTag);
        }
        return tierTag.isEmpty() ? base : (base + " " + tierTag);
    }

    private int findSelectedModelWeeklyPercent() {
        String selId = api.getSelectedModel();
        String targetGroupId = "";
        for (Adapters.ModelFamily f : modelFamilies) {
            for (Adapters.ModelVariant v : f.variants) {
                if (selId.equals(v.id)) {
                    targetGroupId = f.quotaGroupId;
                    break;
                }
            }
            if (!targetGroupId.isEmpty()) break;
        }
        if (targetGroupId.isEmpty()) {
            for (Adapters.ModelItem m : allModels) {
                if (selId.equals(m.id)) {
                    if (m.weeklyQuota >= 0) return m.weeklyQuota;
                    targetGroupId = m.quotaGroupId;
                    break;
                }
            }
        }
        for (Adapters.QuotaGroup g : quotaGroups) {
            if (g.groupId.equals(targetGroupId) && g.weekly != null) {
                return g.weekly.percent;
            }
        }
        return -1;
    }

    private void showModelPickerDialog() {
        activeModelPickerSheet = new ModelPickerSheet(
                this,
                quotaGroups,
                modelFamilies,
                allModels,
                api.getSelectedModel(),
                (modelId, label) -> {
                    api.setSelectedModel(modelId, label);
                    updateModelButton();
                    Toast.makeText(this, "已切换模型：" + formatModelTierLabel(label, false), Toast.LENGTH_SHORT).show();
                },
                onDone -> loadModels(onDone)
        );
        activeModelPickerSheet.show();
    }

    private void updateModelButton() {
        String label = formatModelTierLabel(api.getSelectedModelLabel(), true);
        int weeklyPct = findSelectedModelWeeklyPercent();
        if (weeklyPct >= 0) {
            btnModel.setText(label + " · 周" + weeklyPct + "% ▾");
            int tint = weeklyPct <= 20
                    ? android.graphics.Color.parseColor("#DC2626")
                    : (weeklyPct < 50
                    ? android.graphics.Color.parseColor("#D97706")
                    : ContextCompat.getColor(this, R.color.accent_blue));
            btnModel.setTextColor(tint);
            btnModel.setStrokeColor(android.content.res.ColorStateList.valueOf(tint));
        } else {
            btnModel.setText(label + " ▾");
            int blue = ContextCompat.getColor(this, R.color.accent_blue);
            btnModel.setTextColor(blue);
            btnModel.setStrokeColor(android.content.res.ColorStateList.valueOf(blue));
        }
    }

    private void showNewProjectDialog() {
        EditText et = new EditText(this);
        et.setHint("输入新项目文件夹名称");
        LinearLayout box = new LinearLayout(this);
        box.setPadding(48, 24, 48, 8);
        box.addView(et);

        new AlertDialog.Builder(this)
                .setTitle("在云电脑新建项目")
                .setView(box)
                .setPositiveButton("创建", (d, w) -> {
                    String name = et.getText().toString().trim();
                    if (name.isEmpty()) return;
                    try {
                        JSONObject body = new JSONObject();
                        body.put("name", name);
                        api.post("/api/projects", body, new ApiClient.JsonCallback() {
                            @Override
                            public void onSuccess(JSONObject json) {
                                String n = json.optString("name");
                                String p = json.optString("path");
                                api.setSelectedProject(n, p);
                                expandedProjectPaths.add(p.toLowerCase());
                                loadProjects();
                                Toast.makeText(MainActivity.this, "已新建项目: " + n, Toast.LENGTH_SHORT).show();
                            }

                            @Override
                            public void onError(String message) {
                                Toast.makeText(MainActivity.this, message, Toast.LENGTH_LONG).show();
                            }
                        });
                    } catch (Exception ignored) {
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showProjectFilesDialog(boolean pickForChat) {
        api.get("/api/drives", new ApiClient.JsonCallback() {
            @Override
            public void onSuccess(JSONObject json) {
                JSONArray arr = json.optJSONArray("shortcuts");
                List<String> labels = new ArrayList<>();
                List<String> paths = new ArrayList<>();

                String curProj = !targetNewConvProjectPath.isEmpty()
                        ? targetNewConvProjectPath : api.getSelectedProjectPath();
                if (curProj != null && !curProj.isEmpty()) {
                    labels.add("📌 当前项目: " + extractRemoteFileName(curProj));
                    paths.add(curProj);
                }
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject o = arr.optJSONObject(i);
                        labels.add(o.optString("name"));
                        paths.add(o.optString("path"));
                    }
                }
                if (labels.isEmpty()) {
                    Toast.makeText(MainActivity.this, "未找到可用磁盘目录", Toast.LENGTH_SHORT).show();
                    return;
                }
                new AlertDialog.Builder(MainActivity.this)
                        .setTitle(pickForChat ? "选择云电脑文件发给 AI" : "云电脑全盘文件互传")
                        .setItems(labels.toArray(new String[0]), (d, which) -> browseFolder(paths.get(which), pickForChat))
                        .setNegativeButton("关闭", null)
                        .show();
            }

            @Override
            public void onError(String message) {
                Toast.makeText(MainActivity.this, message, Toast.LENGTH_SHORT).show();
            }
        });
    }

    private void browseFolder(String folderPath) {
        browseFolder(folderPath, false);
    }

    private void browseFolder(String folderPath, boolean pickForChat) {
        currentTransferDir = folderPath;
        try {
            String encoded = URLEncoder.encode(folderPath, "UTF-8");
            api.get("/api/files?path=" + encoded, new ApiClient.JsonCallback() {
                @Override
                public void onSuccess(JSONObject json) {
                    String parentPath = json.optString("parent", "");
                    JSONArray arr = json.optJSONArray("entries");

                    List<String> labels = new ArrayList<>();
                    List<String> paths = new ArrayList<>();
                    List<Boolean> isDirs = new ArrayList<>();

                    if (!parentPath.isEmpty()) {
                        labels.add("⬆ 返回上一级");
                        paths.add(parentPath);
                        isDirs.add(true);
                    } else {
                        labels.add("🏠 返回磁盘入口");
                        paths.add("__DRIVES__");
                        isDirs.add(true);
                    }
                    if (!pickForChat) {
                        if (!fileClipPath.isEmpty()) {
                            String clipName = extractRemoteFileName(fileClipPath);
                            labels.add((fileClipIsCut ? "✂ 粘贴移动至此: " : "📋 粘贴复制至此: ") + clipName);
                            paths.add("__PASTE__");
                            isDirs.add(true);
                        }
                        labels.add("📁 + 新建文件夹");
                        paths.add("__MKDIR__");
                        isDirs.add(true);
                    }

                    if (arr != null) {
                        for (int i = 0; i < arr.length(); i++) {
                            JSONObject o = arr.optJSONObject(i);
                            boolean dir = o.optBoolean("isDir");
                            long size = o.optLong("size", 0);
                            isDirs.add(dir);
                            paths.add(o.optString("path"));
                            if (dir) {
                                labels.add("📁 " + o.optString("name"));
                            } else {
                                labels.add("📄 " + o.optString("name") + " (" + formatSize(size) + ")");
                            }
                        }
                    }

                    ListView lv = new ListView(MainActivity.this);
                    lv.setAdapter(new ArrayAdapter<>(
                            MainActivity.this,
                            android.R.layout.simple_list_item_1,
                            labels
                    ));

                    AlertDialog.Builder builder = new AlertDialog.Builder(MainActivity.this)
                            .setView(lv)
                            .setNegativeButton("关闭", null);
                    if (pickForChat) {
                        builder.setTitle(folderPath + "\n（点文件夹进入 · 点文件直接发给 AI · 长按预览）")
                                .setNeutralButton("🏠 磁盘入口", (d, w) -> showProjectFilesDialog(true));
                    } else {
                        builder.setTitle(folderPath + "\n（单击进入/打开 · 长按复制剪切删改）")
                                .setPositiveButton("📤 上传到此目录", (d, w) -> showTransferUploadOptions());
                    }
                    AlertDialog dlg = builder.show();

                    // 单击：文件夹直接进入；选给AI模式直接附加，文件管理模式弹出操作菜单
                    lv.setOnItemClickListener((parent, view, which, id) -> {
                        String target = paths.get(which);
                        dlg.dismiss();
                        if ("__DRIVES__".equals(target)) {
                            showProjectFilesDialog(pickForChat);
                        } else if ("__PASTE__".equals(target)) {
                            pasteClipToDir(folderPath);
                        } else if ("__MKDIR__".equals(target)) {
                            showMkdirDialog(folderPath);
                        } else if (isDirs.get(which)) {
                            browseFolder(target, pickForChat);
                        } else if (pickForChat) {
                            attachCloudFileForChat(target);
                        } else {
                            showFileActionDialog(target);
                        }
                    });

                    // 长按：选给AI模式可先预览确认；文件管理模式弹出完整管理菜单
                    lv.setOnItemLongClickListener((parent, view, which, id) -> {
                        String target = paths.get(which);
                        if ("__DRIVES__".equals(target) || "__PASTE__".equals(target)
                                || "__MKDIR__".equals(target) || target.equals(parentPath)) {
                            return true;
                        }
                        if (pickForChat) {
                            if (isDirs.get(which)) return true;
                            dlg.dismiss();
                            String fname = extractRemoteFileName(target);
                            String[] pickActs = {
                                    "🤖 直接附加给 AI 查看",
                                    "👁 先在手机上打开预览",
                                    "⬅ 返回当前目录"
                            };
                            new AlertDialog.Builder(MainActivity.this)
                                    .setTitle(fname)
                                    .setItems(pickActs, (d, idx) -> {
                                        if (idx == 0) {
                                            attachCloudFileForChat(target);
                                        } else if (idx == 1) {
                                            openRemoteFile(target);
                                        } else {
                                            browseFolder(folderPath, true);
                                        }
                                    })
                                    .setNegativeButton("取消", null)
                                    .show();
                            return true;
                        }
                        dlg.dismiss();
                        if (isDirs.get(which)) {
                            showFolderActionDialog(target, folderPath);
                        } else {
                            showFileActionDialog(target, folderPath);
                        }
                        return true;
                    });
                }

                @Override
                public void onError(String message) {
                    Toast.makeText(MainActivity.this, message, Toast.LENGTH_SHORT).show();
                }
            });
        } catch (Exception ignored) {
        }
    }

    private void attachCloudFileForChat(String remotePath) {
        String fname = extractRemoteFileName(remotePath);
        addAttachment(remotePath, fname, true);
        Toast.makeText(this, "已附加云电脑文件「" + fname + "」，点发送即可让 AI 查看", Toast.LENGTH_SHORT).show();
    }

    private String formatSize(long bytes) {
        if (bytes < 1024) return bytes + "B";
        if (bytes < 1024 * 1024) return (bytes / 1024) + "KB";
        return String.format("%.1fMB", bytes / (1024.0 * 1024.0));
    }

    private void showFolderActionDialog(String dirPath, String parentDir) {
        String name = extractRemoteFileName(dirPath);
        String[] actions = {
                "📂 打开进入文件夹",
                "📋 复制文件夹",
                "✂ 剪切（移动）文件夹",
                "✏ 重命名",
                "🗑 删除文件夹"
        };
        new AlertDialog.Builder(this)
                .setTitle("📁 " + name)
                .setItems(actions, (d, which) -> {
                    if (which == 0) {
                        browseFolder(dirPath);
                    } else if (which == 1) {
                        fileClipPath = dirPath;
                        fileClipIsCut = false;
                        Toast.makeText(this, "已复制文件夹，进入目标目录点粘贴", Toast.LENGTH_SHORT).show();
                        browseFolder(parentDir);
                    } else if (which == 2) {
                        fileClipPath = dirPath;
                        fileClipIsCut = true;
                        Toast.makeText(this, "已剪切文件夹，进入目标目录点粘贴", Toast.LENGTH_SHORT).show();
                        browseFolder(parentDir);
                    } else if (which == 3) {
                        showRenameFileDialog(dirPath, parentDir);
                    } else {
                        confirmDeleteRemote(dirPath, true, parentDir);
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showFileActionDialog(String remotePath) {
        String filename = extractRemoteFileName(remotePath);
        String[] actions = {
                "🤖 附加到对话发给 AI",
                "👁 直接打开（调用手机程序）",
                "⬇ 下载到：" + api.getDownloadDirDisplayName(),
                "📁 自定义文件夹并下载..."
        };
        new AlertDialog.Builder(this)
                .setTitle(filename)
                .setItems(actions, (d, which) -> {
                    if (which == 0) {
                        attachCloudFileForChat(remotePath);
                    } else if (which == 1) {
                        openRemoteFile(remotePath);
                    } else if (which == 2) {
                        downloadRemoteFile(remotePath);
                    } else {
                        launchDownloadDirPicker(remotePath);
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showFileActionDialog(String remotePath, String parentDir) {
        String filename = extractRemoteFileName(remotePath);
        String[] actions = {
                "🤖 附加到对话发给 AI",
                "👁 直接打开（调用手机程序）",
                "⬇ 下载到：" + api.getDownloadDirDisplayName(),
                "📁 自定义文件夹并下载...",
                "📋 复制文件",
                "✂ 剪切（移动）文件",
                "✏ 重命名",
                "🗑 删除文件"
        };
        new AlertDialog.Builder(this)
                .setTitle(filename)
                .setItems(actions, (d, which) -> {
                    if (which == 0) {
                        attachCloudFileForChat(remotePath);
                    } else if (which == 1) {
                        openRemoteFile(remotePath);
                    } else if (which == 2) {
                        downloadRemoteFile(remotePath);
                    } else if (which == 3) {
                        launchDownloadDirPicker(remotePath);
                    } else if (which == 4) {
                        fileClipPath = remotePath;
                        fileClipIsCut = false;
                        Toast.makeText(this, "已复制，进入目标目录点粘贴", Toast.LENGTH_SHORT).show();
                        browseFolder(parentDir);
                    } else if (which == 5) {
                        fileClipPath = remotePath;
                        fileClipIsCut = true;
                        Toast.makeText(this, "已剪切，进入目标目录点粘贴", Toast.LENGTH_SHORT).show();
                        browseFolder(parentDir);
                    } else if (which == 6) {
                        showRenameFileDialog(remotePath, parentDir);
                    } else {
                        confirmDeleteRemote(remotePath, false, parentDir);
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showMkdirDialog(String parentDir) {
        EditText et = new EditText(this);
        et.setHint("输入新文件夹名称");
        LinearLayout box = new LinearLayout(this);
        box.setPadding(48, 24, 48, 8);
        box.addView(et);
        new AlertDialog.Builder(this)
                .setTitle("新建文件夹")
                .setView(box)
                .setPositiveButton("创建", (d, w) -> {
                    String name = et.getText().toString().trim();
                    if (name.isEmpty()) return;
                    String sep = parentDir.endsWith("\\") || parentDir.endsWith("/") ? "" : "\\";
                    JSONObject body = new JSONObject();
                    try {
                        body.put("path", parentDir + sep + name);
                    } catch (Exception ignored) {
                    }
                    api.post("/api/files/mkdir", body, new ApiClient.JsonCallback() {
                        @Override
                        public void onSuccess(JSONObject json) {
                            Toast.makeText(MainActivity.this, "已创建: " + name, Toast.LENGTH_SHORT).show();
                            browseFolder(parentDir);
                        }

                        @Override
                        public void onError(String message) {
                            Toast.makeText(MainActivity.this, message, Toast.LENGTH_SHORT).show();
                        }
                    });
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showRenameFileDialog(String targetPath, String parentDir) {
        String oldName = extractRemoteFileName(targetPath);
        EditText et = new EditText(this);
        et.setText(oldName);
        et.setSelection(oldName.length());
        LinearLayout box = new LinearLayout(this);
        box.setPadding(48, 24, 48, 8);
        box.addView(et);
        new AlertDialog.Builder(this)
                .setTitle("重命名")
                .setView(box)
                .setPositiveButton("确定", (d, w) -> {
                    String newName = et.getText().toString().trim();
                    if (newName.isEmpty() || newName.equals(oldName)) return;
                    JSONObject body = new JSONObject();
                    try {
                        body.put("path", targetPath);
                        body.put("new_name", newName);
                    } catch (Exception ignored) {
                    }
                    api.post("/api/files/rename", body, new ApiClient.JsonCallback() {
                        @Override
                        public void onSuccess(JSONObject json) {
                            Toast.makeText(MainActivity.this, "已重命名为: " + newName, Toast.LENGTH_SHORT).show();
                            browseFolder(parentDir);
                        }

                        @Override
                        public void onError(String message) {
                            Toast.makeText(MainActivity.this, message, Toast.LENGTH_SHORT).show();
                        }
                    });
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void pasteClipToDir(String dstDir) {
        if (fileClipPath.isEmpty()) return;
        String endpoint = fileClipIsCut ? "/api/files/move" : "/api/files/copy";
        JSONObject body = new JSONObject();
        try {
            body.put("src", fileClipPath);
            body.put("dst_dir", dstDir);
        } catch (Exception ignored) {
        }
        api.post(endpoint, body, new ApiClient.JsonCallback() {
            @Override
            public void onSuccess(JSONObject json) {
                if (fileClipIsCut) {
                    fileClipPath = "";
                    fileClipIsCut = false;
                }
                Toast.makeText(MainActivity.this, "粘贴成功: " + json.optString("name", ""), Toast.LENGTH_SHORT).show();
                browseFolder(dstDir);
            }

            @Override
            public void onError(String message) {
                Toast.makeText(MainActivity.this, message, Toast.LENGTH_SHORT).show();
            }
        });
    }

    private void confirmDeleteRemote(String targetPath, boolean isDir, String parentDir) {
        String name = extractRemoteFileName(targetPath);
        new AlertDialog.Builder(this)
                .setTitle("确认删除")
                .setMessage("确定要永久删除云电脑上的" + (isDir ? "文件夹" : "文件") + "「" + name + "」吗？")
                .setPositiveButton("确认删除", (d, w) -> {
                    JSONObject body = new JSONObject();
                    try {
                        body.put("path", targetPath);
                    } catch (Exception ignored) {
                    }
                    api.post("/api/files/delete", body, new ApiClient.JsonCallback() {
                        @Override
                        public void onSuccess(JSONObject json) {
                            if (targetPath.equals(fileClipPath)) {
                                fileClipPath = "";
                            }
                            Toast.makeText(MainActivity.this, "已删除: " + name, Toast.LENGTH_SHORT).show();
                            browseFolder(parentDir);
                        }

                        @Override
                        public void onError(String message) {
                            Toast.makeText(MainActivity.this, message, Toast.LENGTH_SHORT).show();
                        }
                    });
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void openRemoteFile(String remotePath) {
        String filename = extractRemoteFileName(remotePath);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(48, 32, 48, 24);
        TextView tvProg = new TextView(this);
        tvProg.setText("正在连接云电脑...");
        tvProg.setTextSize(13);
        ProgressBar pb = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        pb.setMax(100);
        pb.setIndeterminate(true);
        LinearLayout.LayoutParams pbLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        pbLp.topMargin = 20;
        pb.setLayoutParams(pbLp);
        box.addView(tvProg);
        box.addView(pb);

        final Call[] callRef = new Call[1];
        AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle("正在获取 " + filename)
                .setView(box)
                .setCancelable(false)
                .setNegativeButton("取消", (d, w) -> {
                    if (callRef[0] != null) callRef[0].cancel();
                })
                .show();

        new Thread(() -> {
            try {
                String encoded = URLEncoder.encode(remotePath, "UTF-8");
                Request req = new Request.Builder()
                        .url(api.getBaseUrl() + "/api/files/download?path=" + encoded)
                        .addHeader("x-auth-token", api.getToken())
                        .get()
                        .build();
                Call call = api.getDownloadClient().newCall(req);
                callRef[0] = call;
                try (Response resp = call.execute()) {
                    if (!resp.isSuccessful() || resp.body() == null) {
                        runOnUiThread(() -> {
                            dlg.dismiss();
                            Toast.makeText(this, "获取文件失败 (" + resp.code() + ")", Toast.LENGTH_SHORT).show();
                        });
                        return;
                    }
                    long total = resp.body().contentLength();
                    File cacheDir = new File(getCacheDir(), "remote_open");
                    if (!cacheDir.exists()) cacheDir.mkdirs();
                    File out = new File(cacheDir, filename);
                    try (InputStream is = resp.body().byteStream();
                         FileOutputStream fos = new FileOutputStream(out)) {
                        byte[] buf = new byte[32768];
                        long read = 0;
                        long lastUi = 0;
                        int n;
                        while ((n = is.read(buf)) != -1) {
                            fos.write(buf, 0, n);
                            read += n;
                            long now = System.currentTimeMillis();
                            if (now - lastUi > 200) {
                                lastUi = now;
                                final long rNow = read;
                                runOnUiThread(() -> {
                                    if (total > 0) {
                                        int pct = (int) (rNow * 100 / total);
                                        pb.setIndeterminate(false);
                                        pb.setProgress(pct);
                                        tvProg.setText(formatSize(rNow) + " / " + formatSize(total) + " (" + pct + "%)");
                                    } else {
                                        tvProg.setText("已下载 " + formatSize(rNow));
                                    }
                                });
                            }
                        }
                    }
                    Uri contentUri = FileProvider.getUriForFile(this, "com.agy.remote.fileprovider", out);
                    String mime = guessMimeType(filename);
                    Intent intent = new Intent(Intent.ACTION_VIEW);
                    intent.setDataAndType(contentUri, mime);
                    intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
                    runOnUiThread(() -> {
                        dlg.dismiss();
                        try {
                            startActivity(Intent.createChooser(intent, "选择打开方式"));
                        } catch (Exception e) {
                            Toast.makeText(this, "手机上没有能打开此类文件的程序", Toast.LENGTH_LONG).show();
                        }
                    });
                }
            } catch (Exception e) {
                runOnUiThread(() -> {
                    dlg.dismiss();
                    if (!"Canceled".equals(e.getMessage())) {
                        Toast.makeText(this, "打开失败: " + e.getMessage(), Toast.LENGTH_LONG).show();
                    }
                });
            }
        }).start();
    }

    private String guessMimeType(String filename) {
        String ext = "";
        int idx = filename.lastIndexOf('.');
        if (idx >= 0 && idx < filename.length() - 1) {
            ext = filename.substring(idx + 1).toLowerCase();
        }
        if ("md".equals(ext) || "py".equals(ext) || "java".equals(ext) || "json".equals(ext)
                || "yaml".equals(ext) || "yml".equals(ext) || "log".equals(ext) || "bat".equals(ext)
                || "toml".equals(ext) || "xml".equals(ext) || "js".equals(ext) || "ts".equals(ext)) {
            return "text/plain";
        }
        String mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
        return mime != null ? mime : "*/*";
    }

    private void downloadRemoteFile(String remotePath) {
        String filename = extractRemoteFileName(remotePath);
        DownloadService.startDownload(this, remotePath);
        Toast.makeText(this, "已开启后台下载: " + filename + " → " + api.getDownloadDirShortName() + "（通知栏看进度）", Toast.LENGTH_LONG).show();
    }
}
