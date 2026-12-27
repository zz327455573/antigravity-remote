package com.agy.remote;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.text.Layout;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.style.URLSpan;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import java.net.URLDecoder;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import okhttp3.Request;
import okhttp3.Response;

public class Adapters {

    private static final Pattern ISO_TS_PATTERN = Pattern.compile(
            "^(\\d{4})-(\\d{2})-(\\d{2})[T ](\\d{2}):(\\d{2}):(\\d{2})(?:\\.(\\d+))?(Z|[+-]\\d{2}:?\\d{2})?$"
    );
    private static final TimeZone UTC_TZ = TimeZone.getTimeZone("UTC");
    private static final TimeZone BEIJING_TZ = TimeZone.getTimeZone("GMT+08:00");

    public static long parseIsoTimestampMs(String raw) {
        if (raw == null) return -1L;
        String s = raw.trim();
        if (s.isEmpty()) return -1L;
        Matcher m = ISO_TS_PATTERN.matcher(s);
        if (!m.matches()) return -1L;
        try {
            int year = Integer.parseInt(m.group(1));
            int month = Integer.parseInt(m.group(2));
            int day = Integer.parseInt(m.group(3));
            int hour = Integer.parseInt(m.group(4));
            int minute = Integer.parseInt(m.group(5));
            int second = Integer.parseInt(m.group(6));
            int millis = 0;
            String frac = m.group(7);
            if (frac != null && !frac.isEmpty()) {
                StringBuilder fb = new StringBuilder(3);
                for (int i = 0; i < 3; i++) {
                    fb.append(i < frac.length() ? frac.charAt(i) : '0');
                }
                millis = Integer.parseInt(fb.toString());
            }
            long offsetMs = 0L;
            String tz = m.group(8);
            if (tz != null && !tz.isEmpty() && !"Z".equalsIgnoreCase(tz)) {
                int sign = tz.charAt(0) == '-' ? -1 : 1;
                String rest = tz.substring(1).replace(":", "");
                int offH = Integer.parseInt(rest.substring(0, 2));
                int offM = Integer.parseInt(rest.substring(2, 4));
                offsetMs = sign * (offH * 3600_000L + offM * 60_000L);
            }
            Calendar cal = Calendar.getInstance(UTC_TZ);
            cal.clear();
            cal.set(year, month - 1, day, hour, minute, second);
            cal.set(Calendar.MILLISECOND, millis);
            long epochMs = cal.getTimeInMillis() - offsetMs;
            return epochMs > 0L ? epochMs : -1L;
        } catch (Exception ignored) {
            return -1L;
        }
    }

    private static String formatBeijingTimeMs(long epochMs, boolean includeSeconds) {
        if (epochMs <= 0L) return "";
        Calendar bj = Calendar.getInstance(BEIJING_TZ);
        bj.setTimeInMillis(epochMs);
        Calendar nowBj = Calendar.getInstance(BEIJING_TZ);
        int year = bj.get(Calendar.YEAR);
        int month = bj.get(Calendar.MONTH) + 1;
        int day = bj.get(Calendar.DAY_OF_MONTH);
        int hour = bj.get(Calendar.HOUR_OF_DAY);
        int minute = bj.get(Calendar.MINUTE);
        int second = bj.get(Calendar.SECOND);
        boolean sameYear = (year == nowBj.get(Calendar.YEAR));
        if (includeSeconds) {
            if (sameYear) {
                return String.format(Locale.ROOT, "%02d-%02d %02d:%02d:%02d",
                        month, day, hour, minute, second);
            }
            return String.format(Locale.ROOT, "%04d-%02d-%02d %02d:%02d:%02d",
                    year, month, day, hour, minute, second);
        } else {
            if (sameYear) {
                return String.format(Locale.ROOT, "%02d-%02d %02d:%02d",
                        month, day, hour, minute);
            }
            return String.format(Locale.ROOT, "%04d-%02d-%02d %02d:%02d",
                    year, month, day, hour, minute);
        }
    }

    public static String formatBeijingTime(String iso, boolean includeSeconds) {
        return formatBeijingTimeMs(parseIsoTimestampMs(iso), includeSeconds);
    }

    public static String formatBeijingConversationTime(String iso, double sortTs) {
        long ms = parseIsoTimestampMs(iso);
        if (ms <= 0L && sortTs > 0.0) {
            ms = sortTs > 1_000_000_000_000.0 ? (long) sortTs : (long) (sortTs * 1000.0);
        }
        return formatBeijingTimeMs(ms, false);
    }

    public static class ProjectItem {
        public String id;
        public String name;
        public String path;
    }

    public static class ModelItem {
        public String id;
        public String name;
        public String shortName;
        public String quotaGroupId = "";
        public int fiveHourQuota = 100;
        public int weeklyQuota = -1;
    }

    public static class QuotaBucket {
        public String bucketId = "";
        public int percent = 100;
        public String resetTime = "";
        public String resetText = "";
    }

    public static class QuotaGroup {
        public String groupId = "";
        public String displayName = "";
        public QuotaBucket weekly;
        public QuotaBucket fiveHour;
    }

    public static class ModelVariant {
        public String id = "";
        public String modelId = "";
        public String label = "";
        public String tierKey = "";
        public String tierName = "";
        public String tierEn = "";
        public String tierDesc = "";
        public boolean isDefault = false;
    }

    public static class ModelFamily {
        public String familyId = "";
        public String displayName = "";
        public String quotaGroupId = "";
        public String tag = "";
        public String description = "";
        public boolean hasThinkingLevels = false;
        public final List<ModelVariant> variants = new ArrayList<>();
    }

    public static class ConversationItem {
        public String id;
        public String title;
        public String status;
        public int stepCount;
        public String projectId;
        public String workspacePath;
        public String workspaceName;
        public String lastModifiedTime;
        public double sortTs;
    }

    public static class MessageItem {
        public String role;
        public String content;
        public String thinking;
        public String toolsSummary;
        public String status;
        public String createdAt;
    }

    public static class SidebarNode {
        public static final int TYPE_HEADER = 0;
        public static final int TYPE_PROJECT = 1;
        public static final int TYPE_CONVERSATION = 2;

        public int type;
        public String headerTitle;
        public ProjectItem project;
        public int projectConvCount;
        public boolean expanded;
        public ConversationItem conversation;
        public boolean indented;
    }

    public interface SidebarListener {
        void onToggleProject(ProjectItem project);
        void onNewConvInProject(ProjectItem project);
        void onSelectConversation(ConversationItem conv);
    }

    public interface AttachmentClickListener {
        void onAttachmentClick(String remotePath);
    }

    public static class SidebarAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {
        private final List<SidebarNode> nodes = new ArrayList<>();
        private final SidebarListener listener;
        private String activeConvId = "";

        public SidebarAdapter(SidebarListener listener) {
            this.listener = listener;
        }

        public void setNodes(List<SidebarNode> list, String activeConvId) {
            this.nodes.clear();
            this.nodes.addAll(list);
            this.activeConvId = activeConvId == null ? "" : activeConvId;
            notifyDataSetChanged();
        }

        @Override
        public int getItemViewType(int position) {
            return nodes.get(position).type;
        }

        @NonNull
        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            LayoutInflater inf = LayoutInflater.from(parent.getContext());
            if (viewType == SidebarNode.TYPE_HEADER) {
                TextView tv = new TextView(parent.getContext());
                tv.setPadding(36, 26, 24, 12);
                tv.setTextSize(12);
                tv.setTextColor(0xFF6B7280);
                return new HeaderVH(tv);
            }
            if (viewType == SidebarNode.TYPE_PROJECT) {
                return new ProjectVH(inf.inflate(R.layout.item_project, parent, false));
            }
            return new ConvVH(inf.inflate(R.layout.item_conversation, parent, false));
        }

        @Override
        public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int pos) {
            SidebarNode node = nodes.get(pos);
            if (holder instanceof HeaderVH) {
                ((HeaderVH) holder).tv.setText(node.headerTitle);
                return;
            }
            if (holder instanceof ProjectVH) {
                ProjectVH h = (ProjectVH) holder;
                String arrow = node.expanded ? "▾ " : "▸ ";
                h.tvName.setText(arrow + "📁 " + node.project.name + " (" + node.projectConvCount + ")");
                h.itemView.setBackgroundColor(node.expanded ? 0xFFF3F4F6 : 0x00000000);
                h.itemView.setOnClickListener(v -> listener.onToggleProject(node.project));
                h.btnNew.setOnClickListener(v -> listener.onNewConvInProject(node.project));
                return;
            }
            ConvVH h = (ConvVH) holder;
            ConversationItem item = node.conversation;
            boolean isActive = item.id.equals(activeConvId);
            float density = h.itemView.getResources().getDisplayMetrics().density;
            int leftPad = (int) ((node.indented ? 30 : 12) * density);
            int vPad = (int) (9 * density);
            int rPad = (int) (12 * density);
            h.itemView.setPadding(leftPad, vPad, rPad, vPad);

            h.tvTitle.setText((isActive ? "▶ " : "") + item.title);
            boolean running = item.status != null && item.status.contains("RUNNING");
            String stateText = running ? "🟡 干活中" : "🟢 就绪";
            String timeText = formatBeijingConversationTime(item.lastModifiedTime, item.sortTs);
            String meta = stateText + " · " + item.stepCount + "步";
            if (!timeText.isEmpty()) {
                meta = meta + " · " + timeText;
            }
            h.tvMeta.setText(meta);
            h.itemView.setBackgroundColor(isActive ? 0xFFEFF6FF : 0x00000000);
            h.itemView.setOnClickListener(v -> listener.onSelectConversation(item));
        }

        @Override
        public int getItemCount() {
            return nodes.size();
        }

        static class HeaderVH extends RecyclerView.ViewHolder {
            TextView tv;
            HeaderVH(TextView v) {
                super(v);
                tv = v;
            }
        }

        static class ProjectVH extends RecyclerView.ViewHolder {
            TextView tvName, btnNew;
            ProjectVH(View v) {
                super(v);
                tvName = v.findViewById(R.id.tvProjectName);
                btnNew = v.findViewById(R.id.btnProjectNewConv);
            }
        }

        static class ConvVH extends RecyclerView.ViewHolder {
            TextView tvTitle, tvMeta;
            ConvVH(View v) {
                super(v);
                tvTitle = v.findViewById(R.id.tvConvTitle);
                tvMeta = v.findViewById(R.id.tvConvMeta);
            }
        }
    }

    public static class MessageAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {
        private static final int TYPE_USER = 1;
        private static final int TYPE_AI = 2;

        private static final Pattern FILE_URI_PATTERN = Pattern.compile("file:///([^\\s)\\]\"'<>#]+)");
        private static final Pattern ATTACH_PATH_PATTERN = Pattern.compile("(?:附件文件位于云电脑|云电脑附件文件|我上传的文件|云电脑上的文件)：([^\\n\\r]+)");
        private static final Pattern BULLET_WIN_PATH_PATTERN = Pattern.compile("(?m)^-\\s+([A-Za-z]:\\\\[^\\n\\r]+)$");
        private static final Pattern MD_WEB_LINK_PATTERN = Pattern.compile("\\[([^\\]\\n]+)]\\((https?://[^\\s)\\]\"'<>]+)\\)");
        private static final Pattern PLAIN_WEB_URL_PATTERN = Pattern.compile(
                "(?i)(?:https?://[^\\s<>\"'`\\[\\]（）【】《》，。；：！？、]+"
                        + "|(?<![\\w./\\\\@:-])www\\.[a-z0-9-]+(?:\\.[a-z0-9-]+)+(?::\\d{1,5})?(?:/[^\\s<>\"'`\\[\\]（）【】《》，。；：！？、]*)?"
                        + "|(?<![\\w./\\\\@:-])(?:[a-z0-9](?:[a-z0-9-]*[a-z0-9])?\\.)+(?:com\\.cn|net\\.cn|org\\.cn|gov\\.cn|edu\\.cn|com|cn|net|org|top|vip|xyz|site|app|dev)(?::\\d{1,5})?(?:/[^\\s<>\"'`\\[\\]（）【】《》，。；：！？、]*)?(?![\\w.-]))"
        );

        private static class StyledUrlSpan extends URLSpan {
            private final int color;

            StyledUrlSpan(String url, int color) {
                super(url);
                this.color = color;
            }

            @Override
            public void updateDrawState(@NonNull TextPaint ds) {
                super.updateDrawState(ds);
                ds.setColor(color);
                ds.setUnderlineText(true);
            }

            @Override
            public void onClick(View widget) {
                openUrlInBrowser(widget.getContext(), getURL());
            }
        }

        private final List<MessageItem> items = new ArrayList<>();
        private final Set<Integer> expandedPositions = new HashSet<>();
        private final Map<String, Bitmap> thumbCache = new HashMap<>();
        private final Handler mainHandler = new Handler(Looper.getMainLooper());
        private final ApiClient api;
        private final AttachmentClickListener attachListener;
        private String lastSnapshotSignature = "";

        public MessageAdapter(ApiClient api, AttachmentClickListener attachListener) {
            this.api = api;
            this.attachListener = attachListener;
        }

        public void setItems(List<MessageItem> list) {
            StringBuilder sig = new StringBuilder();
            sig.append(list.size()).append("|");
            for (MessageItem m : list) {
                sig.append(m.role).append(":")
                        .append(m.status).append(":")
                        .append(m.content != null ? m.content.length() : 0).append(":")
                        .append(m.thinking != null ? m.thinking.length() : 0).append(":")
                        .append(m.toolsSummary != null ? m.toolsSummary.length() : 0).append(":")
                        .append(m.createdAt != null ? m.createdAt : "").append(";");
            }
            String newSig = sig.toString();
            if (newSig.equals(lastSnapshotSignature)) {
                return;
            }
            lastSnapshotSignature = newSig;
            this.items.clear();
            this.items.addAll(list);
            notifyDataSetChanged();
        }

        @Override
        public int getItemViewType(int position) {
            return "user".equals(items.get(position).role) ? TYPE_USER : TYPE_AI;
        }

        @NonNull
        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            LayoutInflater inf = LayoutInflater.from(parent.getContext());
            if (viewType == TYPE_USER) {
                return new UserVH(inf.inflate(R.layout.item_message_user, parent, false));
            }
            return new AiVH(inf.inflate(R.layout.item_message_ai, parent, false));
        }

        @Override
        public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
            MessageItem item = items.get(position);
            List<String> paths = extractPaths(item.content);

            if (holder instanceof UserVH) {
                UserVH uh = (UserVH) holder;
                String safeContent = item.content != null ? item.content : "";
                if (!safeContent.equals(uh.tvContent.getTag())) {
                    setTextWithClickableLinks(uh.tvContent, safeContent, 0xFFE0F2FE);
                    uh.tvContent.setTag(safeContent);
                }
                uh.btnCopy.setOnClickListener(v -> copyText(v.getContext(), safeContent));
                uh.btnCopy.setOnLongClickListener(v -> {
                    showTextSelectDialog(v.getContext(), safeContent);
                    return true;
                });
                String userTime = formatBeijingTime(item.createdAt, true);
                if (!userTime.isEmpty()) {
                    uh.tvTime.setText(userTime);
                    uh.tvTime.setVisibility(View.VISIBLE);
                } else {
                    uh.tvTime.setText("");
                    uh.tvTime.setVisibility(View.GONE);
                }
                renderAttachments(uh.layoutAttachments, paths);
                return;
            }
            AiVH h = (AiVH) holder;
            StringBuilder detail = new StringBuilder();
            if (item.toolsSummary != null && !item.toolsSummary.isEmpty()) {
                detail.append("【调用工具】").append(item.toolsSummary).append("\n");
            }
            if (item.thinking != null && !item.thinking.isEmpty()) {
                detail.append("【思考】\n").append(item.thinking);
            }

            String detailText = detail.toString().trim();
            if (detailText.isEmpty()) {
                h.tvProcessToggle.setVisibility(View.GONE);
                h.tvProcessDetail.setVisibility(View.GONE);
            } else {
                boolean expanded = expandedPositions.contains(position);
                h.tvProcessToggle.setVisibility(View.VISIBLE);
                h.tvProcessToggle.setText(expanded ? "⚙ 干活过程（点击收起） ▾" : "⚙ 干活过程（点击展开） ▸");
                h.tvProcessDetail.setVisibility(expanded ? View.VISIBLE : View.GONE);
                if (!detailText.equals(h.tvProcessDetail.getTag())) {
                    h.tvProcessDetail.setText(detailText);
                    h.tvProcessDetail.setTag(detailText);
                    resetSelectable(h.tvProcessDetail);
                }
                h.tvProcessToggle.setOnClickListener(v -> {
                    if (expandedPositions.contains(position)) {
                        expandedPositions.remove(position);
                    } else {
                        expandedPositions.add(position);
                    }
                    notifyItemChanged(position);
                });
            }

            boolean hasContent = item.content != null && !item.content.isEmpty();
            if (hasContent) {
                h.tvContent.setVisibility(View.GONE);
                h.layoutMarkdown.setVisibility(View.VISIBLE);
                if (!item.content.equals(h.layoutMarkdown.getTag())) {
                    MarkdownMessageRenderer.render(h.layoutMarkdown, item.content, 0xFF1A73E8, 0xFFEBF2FC);
                    h.layoutMarkdown.setTag(item.content);
                }
                h.btnCopy.setVisibility(View.VISIBLE);
                h.btnSelect.setVisibility(View.VISIBLE);
                h.btnCopy.setOnClickListener(v -> copyText(v.getContext(), item.content));
                h.btnSelect.setOnClickListener(v -> showTextSelectDialog(v.getContext(), item.content));
            } else {
                h.layoutMarkdown.removeAllViews();
                h.layoutMarkdown.setTag(null);
                h.layoutMarkdown.setVisibility(View.GONE);
                h.tvContent.setVisibility(View.VISIBLE);
                h.tvContent.setText("⏳ 正在执行操作...");
                h.tvContent.setTag(null);
                h.btnCopy.setVisibility(View.GONE);
                h.btnSelect.setVisibility(View.GONE);
            }
            String aiTime = formatBeijingTime(item.createdAt, true);
            if (!aiTime.isEmpty()) {
                h.tvTime.setText(aiTime);
                h.tvTime.setVisibility(View.VISIBLE);
            } else {
                h.tvTime.setText("");
                h.tvTime.setVisibility(View.GONE);
            }
            h.layoutFooter.setVisibility((hasContent || !aiTime.isEmpty()) ? View.VISIBLE : View.GONE);
            renderAttachments(h.layoutAttachments, paths);
        }

        @Override
        public void onViewAttachedToWindow(@NonNull RecyclerView.ViewHolder holder) {
            super.onViewAttachedToWindow(holder);
            if (holder instanceof UserVH) {
                resetSelectable(((UserVH) holder).tvContent);
            } else if (holder instanceof AiVH) {
                AiVH ah = (AiVH) holder;
                if (ah.tvContent.getVisibility() == View.VISIBLE) {
                    resetSelectable(ah.tvContent);
                }
                if (ah.layoutMarkdown.getVisibility() == View.VISIBLE) {
                    MarkdownMessageRenderer.resetSelectableInTree(ah.layoutMarkdown);
                }
                if (ah.tvProcessDetail.getVisibility() == View.VISIBLE) {
                    resetSelectable(ah.tvProcessDetail);
                }
            }
        }

        private void resetSelectable(TextView tv) {
            if (tv == null || tv.hasSelection()) return;
            CharSequence cur = tv.getText();
            tv.setTextIsSelectable(false);
            tv.setTextIsSelectable(true);
            if (cur instanceof Spanned) {
                tv.setText(cur, TextView.BufferType.SPANNABLE);
            }
        }

        private List<String> extractPaths(String text) {
            Set<String> set = new LinkedHashSet<>();
            if (text == null || text.isEmpty()) return new ArrayList<>();

            Matcher m1 = FILE_URI_PATTERN.matcher(text);
            while (m1.find()) {
                try {
                    String raw = URLDecoder.decode(m1.group(1), "UTF-8");
                    raw = raw.replace("/", "\\");
                    if (raw.length() > 2 && raw.charAt(1) == ':') {
                        set.add(raw);
                    }
                } catch (Exception ignored) {
                }
            }
            Matcher m2 = ATTACH_PATH_PATTERN.matcher(text);
            while (m2.find()) {
                String p = m2.group(1).trim();
                if (!p.isEmpty() && p.length() > 2 && p.charAt(1) == ':') {
                    set.add(p);
                }
            }
            Matcher m3 = BULLET_WIN_PATH_PATTERN.matcher(text);
            while (m3.find()) {
                String p = m3.group(1).trim();
                if (!p.isEmpty()) {
                    set.add(p);
                }
            }
            return new ArrayList<>(set);
        }

        private String extractFileName(String path) {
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

        private void renderAttachments(LinearLayout container, List<String> paths) {
            container.removeAllViews();
            if (paths.isEmpty()) {
                container.setVisibility(View.GONE);
                return;
            }
            container.setVisibility(View.VISIBLE);
            Context ctx = container.getContext();
            float d = ctx.getResources().getDisplayMetrics().density;

            for (String p : paths) {
                String name = extractFileName(p);
                boolean isImg = isImageFile(name);

                LinearLayout card = new LinearLayout(ctx);
                card.setOrientation(LinearLayout.VERTICAL);
                card.setBackgroundColor(0xFFEEF3FA);
                int pad = (int) (10 * d);
                card.setPadding(pad, pad, pad, pad);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                lp.topMargin = (int) (6 * d);
                card.setLayoutParams(lp);

                TextView tv = new TextView(ctx);
                tv.setText((isImg ? "🖼 " : "📄 ") + name + "  [点击打开/下载]");
                tv.setTextColor(0xFF1A73E8);
                tv.setTextSize(13);
                card.addView(tv);

                if (isImg) {
                    ImageView iv = new ImageView(ctx);
                    LinearLayout.LayoutParams ivLp = new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT, (int) (160 * d));
                    ivLp.topMargin = (int) (6 * d);
                    iv.setLayoutParams(ivLp);
                    iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                    card.addView(iv);
                    loadThumbnail(p, iv);
                }

                card.setOnClickListener(v -> {
                    if (attachListener != null) {
                        attachListener.onAttachmentClick(p);
                    }
                });
                container.addView(card);
            }
        }

        private boolean isImageFile(String name) {
            String low = name.toLowerCase();
            return low.endsWith(".png") || low.endsWith(".jpg") || low.endsWith(".jpeg")
                    || low.endsWith(".webp") || low.endsWith(".gif");
        }

        private void loadThumbnail(String remotePath, ImageView iv) {
            Bitmap cached = thumbCache.get(remotePath);
            if (cached != null) {
                iv.setImageBitmap(cached);
                return;
            }
            new Thread(() -> {
                try {
                    String encoded = URLEncoder.encode(remotePath, "UTF-8");
                    Request req = new Request.Builder()
                            .url(api.getBaseUrl() + "/api/files/download?path=" + encoded)
                            .addHeader("x-auth-token", api.getToken())
                            .get()
                            .build();
                    try (Response resp = api.getOkHttpClient().newCall(req).execute()) {
                        if (!resp.isSuccessful() || resp.body() == null) return;
                        byte[] bytes = resp.body().bytes();
                        if (bytes.length > 8 * 1024 * 1024) return;
                        BitmapFactory.Options opts = new BitmapFactory.Options();
                        opts.inSampleSize = bytes.length > 1024 * 1024 ? 4 : 2;
                        Bitmap bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opts);
                        if (bmp != null) {
                            thumbCache.put(remotePath, bmp);
                            mainHandler.post(() -> iv.setImageBitmap(bmp));
                        }
                    }
                } catch (Exception ignored) {
                }
            }).start();
        }

        private static String normalizeWebUrl(String raw) {
            if (raw == null) return "";
            String s = trimTrailingUrlPunctuation(raw.trim());
            if (s.isEmpty()) return "";
            if (!s.regionMatches(true, 0, "http://", 0, 7)
                    && !s.regionMatches(true, 0, "https://", 0, 8)) {
                s = "https://" + s;
            }
            return s;
        }

        private static String trimTrailingUrlPunctuation(String raw) {
            String s = raw;
            while (!s.isEmpty()) {
                char last = s.charAt(s.length() - 1);
                if (last == '.' || last == ',' || last == ';' || last == ':' || last == '!' || last == '?'
                        || last == '\'' || last == '"' || last == '`' || last == '>' || last == ']') {
                    s = s.substring(0, s.length() - 1);
                } else if (last == ')') {
                    int openCount = 0;
                    int closeCount = 0;
                    for (int i = 0; i < s.length(); i++) {
                        char c = s.charAt(i);
                        if (c == '(') openCount++;
                        else if (c == ')') closeCount++;
                    }
                    if (closeCount > openCount) {
                        s = s.substring(0, s.length() - 1);
                    } else {
                        break;
                    }
                } else {
                    break;
                }
            }
            return s;
        }

        private void appendPlainWithLinks(SpannableStringBuilder sb, String segment, int linkColor) {
            if (segment == null || segment.isEmpty()) return;
            Matcher m = PLAIN_WEB_URL_PATTERN.matcher(segment);
            int last = 0;
            while (m.find()) {
                int start = m.start();
                String matched = m.group();
                String cleaned = trimTrailingUrlPunctuation(matched);
                if (cleaned.isEmpty()) continue;
                int cleanEnd = start + cleaned.length();

                if (start > last) {
                    sb.append(segment, last, start);
                }
                int spanStart = sb.length();
                sb.append(cleaned);
                int spanEnd = sb.length();
                sb.setSpan(new StyledUrlSpan(normalizeWebUrl(cleaned), linkColor),
                        spanStart, spanEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                last = cleanEnd;
            }
            if (last < segment.length()) {
                sb.append(segment, last, segment.length());
            }
        }

        private void setTextWithClickableLinks(TextView tv, String text, int linkColor) {
            SpannableStringBuilder sb = new SpannableStringBuilder();
            if (text != null && !text.isEmpty()) {
                Matcher md = MD_WEB_LINK_PATTERN.matcher(text);
                int last = 0;
                while (md.find()) {
                    if (md.start() > last) {
                        appendPlainWithLinks(sb, text.substring(last, md.start()), linkColor);
                    }
                    String label = md.group(1) != null ? md.group(1).trim() : "";
                    String url = normalizeWebUrl(md.group(2));
                    if (!url.isEmpty()) {
                        String display = label.isEmpty() ? url : label;
                        int spanStart = sb.length();
                        sb.append(display);
                        int spanEnd = sb.length();
                        sb.setSpan(new StyledUrlSpan(url, linkColor),
                                spanStart, spanEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    } else {
                        sb.append(md.group());
                    }
                    last = md.end();
                }
                if (last < text.length()) {
                    appendPlainWithLinks(sb, text.substring(last), linkColor);
                }
            }

            tv.setLinkTextColor(linkColor);
            tv.setTextIsSelectable(false);
            tv.setTextIsSelectable(true);
            tv.setText(sb, TextView.BufferType.SPANNABLE);
            attachUrlTapHandler(tv);
        }

        private static void openUrlInBrowser(Context ctx, String rawUrl) {
            String url = normalizeWebUrl(rawUrl);
            if (url.isEmpty()) return;
            try {
                Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
                intent.addCategory(Intent.CATEGORY_BROWSABLE);
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(intent);
            } catch (Exception e1) {
                try {
                    Intent fallback = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
                    fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    Intent chooser = Intent.createChooser(fallback, "选择浏览器打开");
                    chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    ctx.startActivity(chooser);
                } catch (Exception e2) {
                    Toast.makeText(ctx, "无法打开链接: " + url, Toast.LENGTH_SHORT).show();
                }
            }
        }

        private URLSpan findUrlSpanAtTouch(TextView tv, float touchX, float touchY) {
            CharSequence cs = tv.getText();
            if (!(cs instanceof Spanned)) return null;
            Layout layout = tv.getLayout();
            if (layout == null) return null;

            float density = tv.getResources().getDisplayMetrics().density;
            float x = touchX - tv.getTotalPaddingLeft() + tv.getScrollX();
            int y = (int) (touchY - tv.getTotalPaddingTop() + tv.getScrollY());
            if (y < 0 || y > layout.getHeight()) return null;

            int line = layout.getLineForVertical(y);
            float slopX = 14f * density;
            if (x < layout.getLineLeft(line) - slopX || x > layout.getLineRight(line) + slopX) {
                return null;
            }

            int off = layout.getOffsetForHorizontal(line, x);
            Spanned spanned = (Spanned) cs;
            int len = spanned.length();
            if (off < 0) off = 0;
            if (off > len) off = len;

            URLSpan[] spans = spanned.getSpans(off, off, URLSpan.class);
            if (spans != null && spans.length > 0) {
                return spans[0];
            }

            // 左右 1 字符容错：只要触点像素落在链接区域 ±12dp 内即可命中
            int startCheck = Math.max(0, off - 1);
            int endCheck = Math.min(len, off + 1);
            URLSpan[] nearSpans = spanned.getSpans(startCheck, endCheck, URLSpan.class);
            if (nearSpans != null) {
                for (URLSpan span : nearSpans) {
                    int sStart = spanned.getSpanStart(span);
                    int sEnd = spanned.getSpanEnd(span);
                    if (sStart < 0 || sEnd <= sStart) continue;
                    int lineStart = layout.getLineStart(line);
                    int lineEnd = layout.getLineEnd(line);
                    int segStart = Math.max(sStart, lineStart);
                    int segEnd = Math.min(sEnd, lineEnd);
                    if (segStart >= segEnd) continue;
                    float left = layout.getPrimaryHorizontal(segStart);
                    float right = (segEnd == lineEnd)
                            ? layout.getLineRight(line)
                            : layout.getPrimaryHorizontal(segEnd);
                    if (right < left) {
                        float tmp = left;
                        left = right;
                        right = tmp;
                    }
                    if (x >= left - slopX && x <= right + slopX) {
                        return span;
                    }
                }
            }
            return null;
        }

        private void attachUrlTapHandler(TextView tv) {
            final float[] downXY = new float[2];
            final long[] downTime = new long[1];
            final boolean[] hadSelectionAtDown = new boolean[1];
            final float density = tv.getResources().getDisplayMetrics().density;
            final float maxMove = Math.max(
                    ViewConfiguration.get(tv.getContext()).getScaledTouchSlop(),
                    16f * density
            );

            tv.setOnTouchListener((v, event) -> {
                int action = event.getActionMasked();
                if (action == MotionEvent.ACTION_DOWN) {
                    downXY[0] = event.getX();
                    downXY[1] = event.getY();
                    downTime[0] = System.currentTimeMillis();
                    hadSelectionAtDown[0] = tv.hasSelection();
                } else if (action == MotionEvent.ACTION_MOVE) {
                    if (tv.hasSelection() && v.getParent() != null) {
                        v.getParent().requestDisallowInterceptTouchEvent(true);
                    }
                } else if (action == MotionEvent.ACTION_UP) {
                    long dt = System.currentTimeMillis() - downTime[0];
                    float dx = Math.abs(event.getX() - downXY[0]);
                    float dy = Math.abs(event.getY() - downXY[1]);
                    if (!hadSelectionAtDown[0] && !tv.hasSelection()
                            && dt < 450 && dx <= maxMove && dy <= maxMove) {
                        URLSpan hit = findUrlSpanAtTouch(tv, event.getX(), event.getY());
                        if (hit != null) {
                            v.cancelLongPress();
                            MotionEvent cancel = MotionEvent.obtain(event);
                            cancel.setAction(MotionEvent.ACTION_CANCEL);
                            tv.onTouchEvent(cancel);
                            cancel.recycle();
                            openUrlInBrowser(v.getContext(), hit.getURL());
                            return true;
                        }
                    }
                }
                return false;
            });
        }

        private void copyText(Context ctx, String text) {
            if (text == null || text.isEmpty()) return;
            ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("agy_msg", text));
                Toast.makeText(ctx, "已复制到剪贴板", Toast.LENGTH_SHORT).show();
            }
        }

        private void showTextSelectDialog(Context ctx, String text) {
            if (text == null || text.isEmpty()) return;
            EditText et = new EditText(ctx);
            et.setText(text);
            et.setKeyListener(null);
            et.setTextIsSelectable(true);
            et.setTextSize(14f);
            et.setBackground(null);
            et.setPadding(40, 28, 40, 28);
            new android.app.AlertDialog.Builder(ctx)
                    .setTitle("长按自由选字复制")
                    .setView(et)
                    .setPositiveButton("复制全文", (d, w) -> copyText(ctx, text))
                    .setNegativeButton("关闭", null)
                    .show();
        }

        @Override
        public int getItemCount() {
            return items.size();
        }

        static class UserVH extends RecyclerView.ViewHolder {
            TextView tvContent, tvTime, btnCopy;
            LinearLayout layoutAttachments;
            UserVH(View v) {
                super(v);
                tvContent = v.findViewById(R.id.tvUserContent);
                tvTime = v.findViewById(R.id.tvUserTime);
                btnCopy = v.findViewById(R.id.btnCopyUser);
                layoutAttachments = v.findViewById(R.id.layoutUserAttachments);
            }
        }

        static class AiVH extends RecyclerView.ViewHolder {
            TextView tvProcessToggle, tvProcessDetail, tvContent, tvTime, btnCopy, btnSelect;
            LinearLayout layoutMarkdown, layoutAttachments, layoutFooter;
            AiVH(View v) {
                super(v);
                tvProcessToggle = v.findViewById(R.id.tvProcessToggle);
                tvProcessDetail = v.findViewById(R.id.tvProcessDetail);
                tvContent = v.findViewById(R.id.tvAiContent);
                layoutMarkdown = v.findViewById(R.id.layoutAiMarkdown);
                tvTime = v.findViewById(R.id.tvAiTime);
                btnCopy = v.findViewById(R.id.btnCopyAi);
                btnSelect = v.findViewById(R.id.btnSelectAi);
                layoutAttachments = v.findViewById(R.id.layoutAiAttachments);
                layoutFooter = v.findViewById(R.id.layoutAiFooter);
            }
        }
    }
}
