package com.agy.remote;

import android.Manifest;
import android.app.AlertDialog;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.provider.Settings;
import android.util.LruCache;
import android.util.Size;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.button.MaterialButton;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 微信同款按相册文件夹分类的手机相册选择器。
 * 支持切换手机相册中的任意自建文件夹/相簿，单击即选，长按预览。
 */
public class AlbumPickerActivity extends AppCompatActivity {

    public static final String EXTRA_SELECTED_URI = "selected_uri";

    private TextView tvCurrentAlbum, tvAlbumEmptyMsg;
    private View bannerLimitedAccess, layoutAlbumEmpty;
    private ProgressBar pbAlbumLoading;
    private MaterialButton btnAlbumAction;
    private RecyclerView rvMediaGrid;

    private final List<AlbumFolder> folders = new ArrayList<>();
    private int currentFolderIndex = 0;
    private MediaGridAdapter gridAdapter;

    private LruCache<Long, Bitmap> thumbCache;
    private ExecutorService thumbExecutor;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private boolean waitingForSettingsReturn = false;

    private final ActivityResultLauncher<String[]> permissionLauncher =
            registerForActivityResult(new ActivityResultContracts.RequestMultiplePermissions(), result -> {
                checkPermissionAndLoad(false);
            });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_album_picker);

        int maxKb = (int) (Runtime.getRuntime().maxMemory() / 1024);
        int cacheSize = Math.min(maxKb / 8, 32 * 1024);
        thumbCache = new LruCache<Long, Bitmap>(Math.max(cacheSize, 4 * 1024)) {
            @Override
            protected int sizeOf(Long key, Bitmap value) {
                return value.getByteCount() / 1024;
            }
        };
        thumbExecutor = Executors.newFixedThreadPool(4);

        tvCurrentAlbum = findViewById(R.id.tvCurrentAlbum);
        bannerLimitedAccess = findViewById(R.id.bannerLimitedAccess);
        layoutAlbumEmpty = findViewById(R.id.layoutAlbumEmpty);
        pbAlbumLoading = findViewById(R.id.pbAlbumLoading);
        tvAlbumEmptyMsg = findViewById(R.id.tvAlbumEmptyMsg);
        btnAlbumAction = findViewById(R.id.btnAlbumAction);
        rvMediaGrid = findViewById(R.id.rvMediaGrid);

        rvMediaGrid.setLayoutManager(new GridLayoutManager(this, 3));
        rvMediaGrid.setHasFixedSize(true);
        gridAdapter = new MediaGridAdapter();
        rvMediaGrid.setAdapter(gridAdapter);

        findViewById(R.id.btnAlbumBack).setOnClickListener(v -> finish());
        findViewById(R.id.btnAlbumSelector).setOnClickListener(v -> showFolderSheet());
        findViewById(R.id.btnAlbumRefresh).setOnClickListener(v -> checkPermissionAndLoad(false));
        bannerLimitedAccess.setOnClickListener(v -> openAppSettingsForFullPermission());
        findViewById(R.id.btnGrantAllPhotos).setOnClickListener(v -> openAppSettingsForFullPermission());

        checkPermissionAndLoad(true);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (waitingForSettingsReturn) {
            waitingForSettingsReturn = false;
            checkPermissionAndLoad(false);
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (thumbExecutor != null) {
            thumbExecutor.shutdownNow();
        }
        if (thumbCache != null) {
            thumbCache.evictAll();
        }
    }

    private boolean hasFullPhotoPermission() {
        if (Build.VERSION.SDK_INT >= 33) {
            return ContextCompat.checkSelfPermission(this, Manifest.permission.READ_MEDIA_IMAGES)
                    == PackageManager.PERMISSION_GRANTED;
        }
        return ContextCompat.checkSelfPermission(this, Manifest.permission.READ_EXTERNAL_STORAGE)
                == PackageManager.PERMISSION_GRANTED;
    }

    private boolean hasLimitedPhotoPermission() {
        if (Build.VERSION.SDK_INT >= 34) {
            return !hasFullPhotoPermission()
                    && ContextCompat.checkSelfPermission(this, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
                    == PackageManager.PERMISSION_GRANTED;
        }
        return false;
    }

    private String[] requiredPermissions() {
        if (Build.VERSION.SDK_INT >= 33) {
            return new String[]{
                    Manifest.permission.READ_MEDIA_IMAGES,
                    Manifest.permission.READ_MEDIA_VIDEO
            };
        }
        return new String[]{Manifest.permission.READ_EXTERNAL_STORAGE};
    }

    private void checkPermissionAndLoad(boolean requestIfMissing) {
        boolean full = hasFullPhotoPermission();
        boolean limited = hasLimitedPhotoPermission();

        bannerLimitedAccess.setVisibility(limited ? View.VISIBLE : View.GONE);

        if (full || limited) {
            loadMediaFoldersAsync();
            return;
        }

        if (requestIfMissing) {
            showState(true, "正在请求相册访问权限...", null, null);
            permissionLauncher.launch(requiredPermissions());
        } else {
            showState(
                    false,
                    "需要照片与视频权限才能按相册文件夹浏览\n（请在系统弹窗或应用设置中选择「全部允许」）",
                    "去系统设置开启权限",
                    v -> openAppSettingsForFullPermission()
            );
        }
    }

    private void openAppSettingsForFullPermission() {
        waitingForSettingsReturn = true;
        try {
            Intent intent = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
            intent.setData(Uri.fromParts("package", getPackageName(), null));
            startActivity(intent);
            Toast.makeText(this, "请进入「权限管理」→「照片和视频」选择「始终允许」", Toast.LENGTH_LONG).show();
        } catch (Exception e) {
            permissionLauncher.launch(requiredPermissions());
        }
    }

    private void showState(boolean loading, String msg, String btnText, View.OnClickListener action) {
        rvMediaGrid.setVisibility(View.GONE);
        layoutAlbumEmpty.setVisibility(View.VISIBLE);
        pbAlbumLoading.setVisibility(loading ? View.VISIBLE : View.GONE);
        tvAlbumEmptyMsg.setText(msg);
        if (btnText != null && action != null) {
            btnAlbumAction.setVisibility(View.VISIBLE);
            btnAlbumAction.setText(btnText);
            btnAlbumAction.setOnClickListener(action);
        } else {
            btnAlbumAction.setVisibility(View.GONE);
        }
    }

    private void loadMediaFoldersAsync() {
        showState(true, "正在扫描手机相册文件夹...", null, null);

        new Thread(() -> {
            List<AlbumFolder> scanned = scanMediaFolders();
            mainHandler.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                folders.clear();
                folders.addAll(scanned);

                if (folders.isEmpty() || folders.get(0).items.isEmpty()) {
                    tvCurrentAlbum.setText("全部照片与视频");
                    showState(false, "未扫描到照片或视频\n请检查权限设置或相册内容", "刷新重试",
                            v -> checkPermissionAndLoad(false));
                    return;
                }

                if (currentFolderIndex < 0 || currentFolderIndex >= folders.size()) {
                    currentFolderIndex = 0;
                }
                layoutAlbumEmpty.setVisibility(View.GONE);
                rvMediaGrid.setVisibility(View.VISIBLE);
                applySelectedFolder(currentFolderIndex);
            });
        }).start();
    }

    private List<AlbumFolder> scanMediaFolders() {
        List<MediaItem> allItems = new ArrayList<>();
        Map<String, AlbumFolder> bucketMap = new LinkedHashMap<>();

        Uri collection = MediaStore.Files.getContentUri("external");
        List<String> projList = new ArrayList<>();
        projList.add(MediaStore.Files.FileColumns._ID);
        projList.add(MediaStore.Files.FileColumns.MEDIA_TYPE);
        projList.add(MediaStore.Files.FileColumns.DISPLAY_NAME);
        projList.add(MediaStore.Files.FileColumns.SIZE);
        projList.add(MediaStore.Files.FileColumns.DATE_MODIFIED);
        projList.add("bucket_id");
        projList.add("bucket_display_name");
        projList.add("duration");
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            projList.add(MediaStore.MediaColumns.RELATIVE_PATH);
        }

        String selection = "(" + MediaStore.Files.FileColumns.MEDIA_TYPE + "="
                + MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE
                + " OR " + MediaStore.Files.FileColumns.MEDIA_TYPE + "="
                + MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO + ")";
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            selection += " AND " + MediaStore.MediaColumns.IS_PENDING + "=0";
        }

        String sortOrder = MediaStore.Files.FileColumns.DATE_MODIFIED + " DESC, "
                + MediaStore.Files.FileColumns._ID + " DESC";

        ContentResolver cr = getContentResolver();
        try (Cursor cursor = cr.query(
                collection,
                projList.toArray(new String[0]),
                selection,
                null,
                sortOrder
        )) {
            if (cursor != null) {
                int idxId = cursor.getColumnIndex(MediaStore.Files.FileColumns._ID);
                int idxType = cursor.getColumnIndex(MediaStore.Files.FileColumns.MEDIA_TYPE);
                int idxName = cursor.getColumnIndex(MediaStore.Files.FileColumns.DISPLAY_NAME);
                int idxSize = cursor.getColumnIndex(MediaStore.Files.FileColumns.SIZE);
                int idxBucketId = cursor.getColumnIndex("bucket_id");
                int idxBucketName = cursor.getColumnIndex("bucket_display_name");
                int idxDuration = cursor.getColumnIndex("duration");
                int idxRelPath = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                        ? cursor.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH) : -1;

                while (cursor.moveToNext()) {
                    long id = idxId >= 0 ? cursor.getLong(idxId) : -1;
                    if (id < 0) continue;

                    int mediaType = idxType >= 0 ? cursor.getInt(idxType) : MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE;
                    boolean isVideo = (mediaType == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO);
                    Uri itemUri = ContentUris.withAppendedId(
                            isVideo ? MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                                    : MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                            id
                    );

                    String displayName = idxName >= 0 ? cursor.getString(idxName) : null;
                    if (displayName == null || displayName.isEmpty()) {
                        displayName = (isVideo ? "video_" : "image_") + id;
                    }
                    long size = idxSize >= 0 ? cursor.getLong(idxSize) : 0;
                    long duration = (isVideo && idxDuration >= 0) ? cursor.getLong(idxDuration) : 0;

                    String relPath = (idxRelPath >= 0) ? cursor.getString(idxRelPath) : null;
                    if (relPath != null) {
                        relPath = relPath.trim();
                        while (relPath.endsWith("/")) {
                            relPath = relPath.substring(0, relPath.length() - 1);
                        }
                    } else {
                        relPath = "";
                    }

                    String bucketId = idxBucketId >= 0 ? cursor.getString(idxBucketId) : null;
                    String rawBucketName = idxBucketName >= 0 ? cursor.getString(idxBucketName) : null;
                    if (rawBucketName == null || rawBucketName.trim().isEmpty()) {
                        if (!relPath.isEmpty()) {
                            int slash = relPath.lastIndexOf('/');
                            rawBucketName = slash >= 0 ? relPath.substring(slash + 1) : relPath;
                        } else {
                            rawBucketName = "其他相册";
                        }
                    }
                    if (bucketId == null || bucketId.isEmpty()) {
                        bucketId = relPath.isEmpty() ? rawBucketName : relPath;
                    }

                    MediaItem item = new MediaItem(id, itemUri, displayName, size, isVideo, duration, relPath);
                    allItems.add(item);

                    AlbumFolder folder = bucketMap.get(bucketId);
                    if (folder == null) {
                        folder = new AlbumFolder(
                                bucketId,
                                formatFriendlyFolderName(rawBucketName),
                                relPath.isEmpty() ? rawBucketName : relPath,
                                item
                        );
                        bucketMap.put(bucketId, folder);
                    }
                    folder.items.add(item);
                }
            }
        } catch (Exception ignored) {
        }

        List<AlbumFolder> result = new ArrayList<>();
        if (!allItems.isEmpty()) {
            AlbumFolder allFolder = new AlbumFolder(
                    "__ALL__",
                    "全部照片与视频",
                    "包含手机全部相册文件夹",
                    allItems.get(0)
            );
            allFolder.items.addAll(allItems);
            result.add(allFolder);
            result.addAll(bucketMap.values());
        }
        return result;
    }

    private String formatFriendlyFolderName(String raw) {
        if (raw == null) return "其他相册";
        String lower = raw.toLowerCase(Locale.ROOT);
        switch (lower) {
            case "camera":
                return "相机 (Camera)";
            case "screenshots":
                return "截屏 (Screenshots)";
            case "weixin":
            case "wechat":
                return "微信 (WeiXin)";
            case "download":
            case "downloads":
                return "下载 (Download)";
            case "screenrecorder":
                return "录屏 (ScreenRecorder)";
            case "qq_images":
                return "QQ图片 (QQ_Images)";
            case "pictures":
                return "图片 (Pictures)";
            case "dcim":
                return "相册目录 (DCIM)";
            default:
                return raw;
        }
    }

    private void applySelectedFolder(int index) {
        if (index < 0 || index >= folders.size()) return;
        currentFolderIndex = index;
        AlbumFolder folder = folders.get(index);
        tvCurrentAlbum.setText(folder.displayName + " (" + folder.items.size() + ")");
        gridAdapter.setItems(folder.items);
        rvMediaGrid.scrollToPosition(0);
    }

    private void showFolderSheet() {
        if (folders.isEmpty()) {
            Toast.makeText(this, "暂无可选相册文件夹", Toast.LENGTH_SHORT).show();
            return;
        }

        BottomSheetDialog sheet = new BottomSheetDialog(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(getColor(R.color.bg_surface));

        // 顶部手柄 + 标题
        View handle = new View(this);
        int dp4 = dp(4);
        LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(dp(38), dp4);
        hLp.gravity = android.view.Gravity.CENTER_HORIZONTAL;
        hLp.topMargin = dp(10);
        hLp.bottomMargin = dp(8);
        handle.setLayoutParams(hLp);
        handle.setBackgroundResource(R.drawable.bg_sheet_handle);
        root.addView(handle);

        TextView title = new TextView(this);
        title.setText("选择相册文件夹（共 " + Math.max(0, folders.size() - 1) + " 个文件夹）");
        title.setTextColor(getColor(R.color.text_primary));
        title.setTextSize(15);
        title.setTypeface(null, android.graphics.Typeface.BOLD);
        title.setPadding(dp(16), dp(4), dp(16), dp(12));
        root.addView(title);

        View divider = new View(this);
        divider.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));
        divider.setBackgroundColor(getColor(R.color.divider));
        root.addView(divider);

        RecyclerView rvFolders = new RecyclerView(this);
        rvFolders.setLayoutManager(new LinearLayoutManager(this));
        int maxListHeight = (int) (getResources().getDisplayMetrics().heightPixels * 0.68f);
        rvFolders.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, maxListHeight));

        FolderListAdapter folderAdapter = new FolderListAdapter(index -> {
            sheet.dismiss();
            applySelectedFolder(index);
        });
        rvFolders.setAdapter(folderAdapter);
        root.addView(rvFolders);

        sheet.setContentView(root);
        sheet.show();
    }

    private void selectMediaAndReturn(MediaItem item) {
        Intent data = new Intent();
        data.putExtra(EXTRA_SELECTED_URI, item.uri.toString());
        setResult(RESULT_OK, data);
        finish();
    }

    private void showPreviewDialog(MediaItem item) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(16), dp(16), dp(8));

        ImageView iv = new ImageView(this);
        int previewH = (int) (getResources().getDisplayMetrics().heightPixels * 0.42f);
        iv.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, previewH));
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        iv.setBackgroundColor(0xFFF3F4F6);
        box.addView(iv);

        TextView tvInfo = new TextView(this);
        String info = item.displayName + "\n"
                + (item.relativePath.isEmpty() ? "" : "目录：" + item.relativePath + "\n")
                + "大小：" + formatSize(item.size)
                + (item.isVideo ? "  ·  时长：" + formatDuration(item.duration) : "");
        tvInfo.setText(info);
        tvInfo.setTextSize(12);
        tvInfo.setTextColor(getColor(R.color.text_secondary));
        tvInfo.setPadding(0, dp(10), 0, 0);
        box.addView(tvInfo);

        AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle(item.isVideo ? "视频预览" : "大图预览")
                .setView(box)
                .setPositiveButton("选用并发送", (d, w) -> selectMediaAndReturn(item))
                .setNegativeButton("关闭", null)
                .show();

        // 异步加载清晰大图
        thumbExecutor.execute(() -> {
            Bitmap bmp = loadPreviewBitmap(item);
            mainHandler.post(() -> {
                if (dlg.isShowing() && bmp != null) {
                    iv.setImageBitmap(bmp);
                }
            });
        });
    }

    private Bitmap loadPreviewBitmap(MediaItem item) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            Bitmap smartThumb = loadThumbnailSync(item, 1080);
            if (smartThumb != null) return smartThumb;
        }
        try {
            if (item.isVideo) {
                return loadThumbnailSync(item, 960);
            }
            ContentResolver cr = getContentResolver();
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            try (InputStream is = cr.openInputStream(item.uri)) {
                if (is != null) BitmapFactory.decodeStream(is, null, bounds);
            }
            int sample = 1;
            int maxDim = Math.max(bounds.outWidth, bounds.outHeight);
            while (maxDim / sample > 1200) {
                sample *= 2;
            }
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            try (InputStream is = cr.openInputStream(item.uri)) {
                if (is != null) {
                    Bitmap b = BitmapFactory.decodeStream(is, null, opts);
                    if (b != null) return b;
                }
            }
        } catch (Throwable ignored) {
        }
        return loadThumbnailSync(item, 600);
    }

    private void loadThumbInto(ImageView iv, MediaItem item) {
        iv.setTag(item.id);
        Bitmap cached = thumbCache.get(item.id);
        if (cached != null && !cached.isRecycled()) {
            iv.setImageBitmap(cached);
            return;
        }
        iv.setImageDrawable(null);
        thumbExecutor.execute(() -> {
            Object tagBefore = iv.getTag();
            if (!(tagBefore instanceof Long) || ((Long) tagBefore) != item.id) {
                return;
            }
            Bitmap bmp = loadThumbnailSync(item, 280);
            if (bmp != null) {
                thumbCache.put(item.id, bmp);
                mainHandler.post(() -> {
                    Object tagAfter = iv.getTag();
                    if (tagAfter instanceof Long && ((Long) tagAfter) == item.id) {
                        iv.setImageBitmap(bmp);
                    }
                });
            }
        });
    }

    @SuppressWarnings("deprecation")
    private Bitmap loadThumbnailSync(MediaItem item, int sizePx) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                return getContentResolver().loadThumbnail(item.uri, new Size(sizePx, sizePx), null);
            } else {
                if (item.isVideo) {
                    return MediaStore.Video.Thumbnails.getThumbnail(
                            getContentResolver(), item.id, MediaStore.Video.Thumbnails.MINI_KIND, null);
                } else {
                    return MediaStore.Images.Thumbnails.getThumbnail(
                            getContentResolver(), item.id, MediaStore.Images.Thumbnails.MINI_KIND, null);
                }
            }
        } catch (Throwable ignored) {
            return null;
        }
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    private String formatDuration(long ms) {
        if (ms <= 0) return "视频";
        long totalSec = ms / 1000;
        long min = totalSec / 60;
        long sec = totalSec % 60;
        return String.format(Locale.ROOT, "%d:%02d", min, sec);
    }

    private String formatSize(long bytes) {
        if (bytes < 1024) return bytes + "B";
        if (bytes < 1024 * 1024) return (bytes / 1024) + "KB";
        return String.format(Locale.ROOT, "%.1fMB", bytes / (1024.0 * 1024.0));
    }

    // ==================== 数据模型 ====================

    private static class MediaItem {
        final long id;
        final Uri uri;
        final String displayName;
        final long size;
        final boolean isVideo;
        final long duration;
        final String relativePath;

        MediaItem(long id, Uri uri, String displayName, long size, boolean isVideo, long duration, String relativePath) {
            this.id = id;
            this.uri = uri;
            this.displayName = displayName;
            this.size = size;
            this.isVideo = isVideo;
            this.duration = duration;
            this.relativePath = relativePath;
        }
    }

    private static class AlbumFolder {
        final String bucketId;
        final String displayName;
        final String relativePath;
        final MediaItem coverItem;
        final List<MediaItem> items = new ArrayList<>();

        AlbumFolder(String bucketId, String displayName, String relativePath, MediaItem coverItem) {
            this.bucketId = bucketId;
            this.displayName = displayName;
            this.relativePath = relativePath;
            this.coverItem = coverItem;
        }
    }

    // ==================== 照片网格 Adapter ====================

    private class MediaGridAdapter extends RecyclerView.Adapter<MediaGridAdapter.MediaVH> {

        private final List<MediaItem> data = new ArrayList<>();

        void setItems(List<MediaItem> list) {
            data.clear();
            data.addAll(list);
            notifyDataSetChanged();
        }

        @NonNull
        @Override
        public MediaVH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View v = LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.item_album_media, parent, false);
            return new MediaVH(v);
        }

        @Override
        public void onBindViewHolder(@NonNull MediaVH holder, int position) {
            MediaItem item = data.get(position);
            loadThumbInto(holder.ivThumb, item);

            if (item.isVideo) {
                holder.tvVideoBadge.setVisibility(View.VISIBLE);
                holder.tvVideoBadge.setText("▶ " + formatDuration(item.duration));
            } else {
                holder.tvVideoBadge.setVisibility(View.GONE);
            }

            holder.itemView.setOnClickListener(v -> selectMediaAndReturn(item));
            holder.itemView.setOnLongClickListener(v -> {
                showPreviewDialog(item);
                return true;
            });
        }

        @Override
        public int getItemCount() {
            return data.size();
        }

        class MediaVH extends RecyclerView.ViewHolder {
            final ImageView ivThumb;
            final TextView tvVideoBadge;

            MediaVH(@NonNull View itemView) {
                super(itemView);
                ivThumb = itemView.findViewById(R.id.ivThumb);
                tvVideoBadge = itemView.findViewById(R.id.tvVideoBadge);
            }
        }
    }

    // ==================== 相册文件夹下拉列表 Adapter ====================

    private interface OnFolderClickListener {
        void onClick(int index);
    }

    private class FolderListAdapter extends RecyclerView.Adapter<FolderListAdapter.FolderVH> {

        private final OnFolderClickListener listener;

        FolderListAdapter(OnFolderClickListener listener) {
            this.listener = listener;
        }

        @NonNull
        @Override
        public FolderVH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View v = LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.item_album_folder, parent, false);
            return new FolderVH(v);
        }

        @Override
        public void onBindViewHolder(@NonNull FolderVH holder, int position) {
            AlbumFolder folder = folders.get(position);
            holder.tvFolderName.setText(folder.displayName);
            holder.tvFolderPath.setText(folder.relativePath);
            holder.tvFolderCount.setText(String.valueOf(folder.items.size()));
            holder.tvFolderCheck.setVisibility(position == currentFolderIndex ? View.VISIBLE : View.INVISIBLE);

            if (folder.coverItem != null) {
                loadThumbInto(holder.ivFolderCover, folder.coverItem);
            } else {
                holder.ivFolderCover.setImageDrawable(null);
            }

            holder.itemView.setOnClickListener(v -> listener.onClick(position));
        }

        @Override
        public int getItemCount() {
            return folders.size();
        }

        class FolderVH extends RecyclerView.ViewHolder {
            final ImageView ivFolderCover;
            final TextView tvFolderName, tvFolderPath, tvFolderCount, tvFolderCheck;

            FolderVH(@NonNull View itemView) {
                super(itemView);
                ivFolderCover = itemView.findViewById(R.id.ivFolderCover);
                tvFolderName = itemView.findViewById(R.id.tvFolderName);
                tvFolderPath = itemView.findViewById(R.id.tvFolderPath);
                tvFolderCount = itemView.findViewById(R.id.tvFolderCount);
                tvFolderCheck = itemView.findViewById(R.id.tvFolderCheck);
            }
        }
    }
}
