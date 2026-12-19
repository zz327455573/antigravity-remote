package com.agy.remote;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.core.widget.NestedScrollView;

import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.bottomsheet.BottomSheetDialog;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 官方同款「双额度总览 + 模型/思考强度二级选择」底部面板
 */
public class ModelPickerSheet {

    public interface OnModelSelectedListener {
        void onSelected(String modelId, String label);
    }

    public interface OnRefreshRequestedListener {
        void onRefreshRequested(Runnable onDone);
    }

    private final Context context;
    private final BottomSheetDialog dialog;
    private final TextView btnBack;
    private final TextView tvTitle;
    private final TextView tvSubtitle;
    private final TextView btnRefresh;
    private final NestedScrollView scrollContent;
    private final LinearLayout container;

    private List<Adapters.QuotaGroup> quotaGroups = new ArrayList<>();
    private List<Adapters.ModelFamily> modelFamilies = new ArrayList<>();
    private List<Adapters.ModelItem> fallbackModels = new ArrayList<>();
    private String selectedModelId = "";
    private Adapters.ModelFamily activeFamily = null; // null = 一级模型列表，非 null = 二级强度选择
    private boolean isRefreshing = false;

    private final OnModelSelectedListener onSelected;
    private final OnRefreshRequestedListener onRefreshRequested;

    public ModelPickerSheet(
            Context context,
            List<Adapters.QuotaGroup> quotaGroups,
            List<Adapters.ModelFamily> modelFamilies,
            List<Adapters.ModelItem> fallbackModels,
            String selectedModelId,
            OnModelSelectedListener onSelected,
            OnRefreshRequestedListener onRefreshRequested
    ) {
        this.context = context;
        this.onSelected = onSelected;
        this.onRefreshRequested = onRefreshRequested;
        this.selectedModelId = selectedModelId == null ? "" : selectedModelId;
        setDataInternal(quotaGroups, modelFamilies, fallbackModels);

        dialog = new BottomSheetDialog(context);
        View root = LayoutInflater.from(context).inflate(R.layout.dialog_model_picker, null);
        dialog.setContentView(root);

        btnBack = root.findViewById(R.id.btnSheetBack);
        tvTitle = root.findViewById(R.id.tvSheetTitle);
        tvSubtitle = root.findViewById(R.id.tvSheetSubtitle);
        btnRefresh = root.findViewById(R.id.btnSheetRefresh);
        scrollContent = root.findViewById(R.id.scrollModelContent);
        container = root.findViewById(R.id.containerModelContent);

        // 限制滚动区域最大高度为屏幕高度的 72%，避免内容撑满屏幕
        DisplayMetrics dm = context.getResources().getDisplayMetrics();
        int maxH = (int) (dm.heightPixels * 0.72f);
        ViewGroup.LayoutParams lp = scrollContent.getLayoutParams();
        lp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
        scrollContent.setLayoutParams(lp);
        scrollContent.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (v.getHeight() > maxH) {
                ViewGroup.LayoutParams cur = v.getLayoutParams();
                if (cur.height != maxH) {
                    cur.height = maxH;
                    v.setLayoutParams(cur);
                }
            }
        });

        btnBack.setOnClickListener(v -> {
            activeFamily = null;
            render();
            scrollContent.scrollTo(0, 0);
        });

        btnRefresh.setOnClickListener(v -> triggerRefresh());

        // 二级页面按系统返回键时先退回一级列表
        dialog.setOnKeyListener((d, keyCode, event) -> {
            if (keyCode == android.view.KeyEvent.KEYCODE_BACK
                    && event.getAction() == android.view.KeyEvent.ACTION_UP
                    && activeFamily != null) {
                activeFamily = null;
                render();
                scrollContent.scrollTo(0, 0);
                return true;
            }
            return false;
        });

        dialog.setOnShowListener(di -> {
            View bottomSheet = dialog.findViewById(com.google.android.material.R.id.design_bottom_sheet);
            if (bottomSheet != null) {
                bottomSheet.setBackgroundColor(Color.TRANSPARENT);
                BottomSheetBehavior<View> behavior = BottomSheetBehavior.from(bottomSheet);
                behavior.setSkipCollapsed(true);
                behavior.setState(BottomSheetBehavior.STATE_EXPANDED);
            }
        });
    }

    public void show() {
        render();
        dialog.show();
        // 每次打开自动静默向云电脑拉一次最新双额度
        triggerRefresh();
    }

    public boolean isShowing() {
        return dialog.isShowing();
    }

    public void updateData(
            List<Adapters.QuotaGroup> quotaGroups,
            List<Adapters.ModelFamily> modelFamilies,
            List<Adapters.ModelItem> fallbackModels,
            String selectedModelId
    ) {
        this.selectedModelId = selectedModelId == null ? "" : selectedModelId;
        setDataInternal(quotaGroups, modelFamilies, fallbackModels);
        // 若正在二级页面，尽量同步刷新 activeFamily 引用
        if (activeFamily != null) {
            Adapters.ModelFamily matched = null;
            for (Adapters.ModelFamily f : this.modelFamilies) {
                if (f.familyId.equals(activeFamily.familyId)) {
                    matched = f;
                    break;
                }
            }
            activeFamily = matched;
        }
        if (dialog.isShowing()) {
            render();
        }
    }

    private void setDataInternal(
            List<Adapters.QuotaGroup> qg,
            List<Adapters.ModelFamily> mf,
            List<Adapters.ModelItem> fb
    ) {
        this.quotaGroups = qg != null ? new ArrayList<>(qg) : new ArrayList<>();
        this.modelFamilies = mf != null ? new ArrayList<>(mf) : new ArrayList<>();
        this.fallbackModels = fb != null ? new ArrayList<>(fb) : new ArrayList<>();
    }

    private void triggerRefresh() {
        if (isRefreshing || onRefreshRequested == null) return;
        isRefreshing = true;
        btnRefresh.setText("同步中…");
        btnRefresh.setAlpha(0.6f);
        onRefreshRequested.onRefreshRequested(() -> {
            isRefreshing = false;
            btnRefresh.setText("↻ 刷新");
            btnRefresh.setAlpha(1.0f);
        });
    }

    private void render() {
        container.removeAllViews();
        if (activeFamily != null) {
            renderThinkingLevelPage(activeFamily);
        } else {
            renderRootModelPage();
        }
    }

    // ==================== 一级页面：分组双额度 + 模型家族列表 ====================

    private void renderRootModelPage() {
        btnBack.setVisibility(View.GONE);
        tvTitle.setText("选择模型与额度");
        tvSubtitle.setText("7天总额度为主指标 · 点击多档模型可设思考强度");

        if (modelFamilies.isEmpty() && fallbackModels.isEmpty()) {
            TextView tv = new TextView(context);
            tv.setText("正在从云电脑同步模型与额度…");
            tv.setTextColor(Color.parseColor("#6B7280"));
            tv.setTextSize(14f);
            tv.setGravity(Gravity.CENTER);
            tv.setPadding(0, dp(32), 0, dp(32));
            container.addView(tv);
            return;
        }

        // 若网关已返回结构化 modelFamilies，按配额组分组展示
        if (!modelFamilies.isEmpty()) {
            Map<String, Adapters.QuotaGroup> qgMap = new HashMap<>();
            List<String> groupOrder = new ArrayList<>();
            for (Adapters.QuotaGroup g : quotaGroups) {
                qgMap.put(g.groupId, g);
                groupOrder.add(g.groupId);
            }
            for (Adapters.ModelFamily f : modelFamilies) {
                String gid = (f.quotaGroupId == null || f.quotaGroupId.isEmpty()) ? "default" : f.quotaGroupId;
                if (!groupOrder.contains(gid)) {
                    groupOrder.add(gid);
                }
            }

            boolean firstGroup = true;
            for (String gid : groupOrder) {
                List<Adapters.ModelFamily> groupFams = new ArrayList<>();
                for (Adapters.ModelFamily f : modelFamilies) {
                    String fgid = (f.quotaGroupId == null || f.quotaGroupId.isEmpty()) ? "default" : f.quotaGroupId;
                    if (fgid.equals(gid)) {
                        groupFams.add(f);
                    }
                }
                Adapters.QuotaGroup qg = qgMap.get(gid);
                if (qg == null && groupFams.isEmpty()) continue;

                if (!firstGroup) {
                    View spacer = new View(context);
                    spacer.setLayoutParams(new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, dp(14)));
                    container.addView(spacer);
                }
                firstGroup = false;

                if (qg != null) {
                    container.addView(buildQuotaCard(qg));
                } else {
                    TextView header = new TextView(context);
                    header.setText("可用模型");
                    header.setTextColor(Color.parseColor("#374151"));
                    header.setTextSize(13f);
                    header.setTypeface(null, Typeface.BOLD);
                    header.setPadding(dp(2), dp(2), dp(2), dp(8));
                    container.addView(header);
                }

                for (Adapters.ModelFamily fam : groupFams) {
                    container.addView(buildFamilyRow(fam));
                }
            }
            return;
        }

        // 兜底：兼容旧版网关仅返回扁平 models 数组
        for (Adapters.QuotaGroup g : quotaGroups) {
            container.addView(buildQuotaCard(g));
        }
        Set<String> seen = new HashSet<>();
        for (Adapters.ModelItem item : fallbackModels) {
            if (item == null || item.id == null || !seen.add(item.id)) continue;
            container.addView(buildFallbackRow(item));
        }
    }

    // ==================== 二级页面：思考强度选择 ====================

    private void renderThinkingLevelPage(Adapters.ModelFamily family) {
        btnBack.setVisibility(View.VISIBLE);
        tvTitle.setText(family.displayName);

        Adapters.QuotaGroup qg = findQuotaGroup(family.quotaGroupId);
        if (qg != null && qg.weekly != null && qg.fiveHour != null) {
            tvSubtitle.setText(qg.displayName + " · 7天总余 " + qg.weekly.percent
                    + "% ｜ 5小时余 " + qg.fiveHour.percent + "%");
        } else {
            tvSubtitle.setText("选择思考强度档位");
        }

        // 顶部精简提示卡片
        if (family.description != null && !family.description.isEmpty()) {
            TextView tvDesc = new TextView(context);
            tvDesc.setText(family.description);
            tvDesc.setTextColor(Color.parseColor("#4B5563"));
            tvDesc.setTextSize(12.5f);
            tvDesc.setBackground(makeRoundedBg(Color.parseColor("#F3F6FB"), Color.TRANSPARENT, 0, 10));
            tvDesc.setPadding(dp(12), dp(9), dp(12), dp(9));
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            dlp.bottomMargin = dp(10);
            tvDesc.setLayoutParams(dlp);
            container.addView(tvDesc);
        }

        TextView sectionTitle = new TextView(context);
        sectionTitle.setText("请选择思考强度");
        sectionTitle.setTextColor(Color.parseColor("#6B7280"));
        sectionTitle.setTextSize(12f);
        sectionTitle.setTypeface(null, Typeface.BOLD);
        sectionTitle.setPadding(dp(2), dp(2), dp(2), dp(8));
        container.addView(sectionTitle);

        for (Adapters.ModelVariant variant : family.variants) {
            container.addView(buildVariantRow(family, variant));
        }
    }

    // ==================== UI 卡片构建 ====================

    private View buildQuotaCard(Adapters.QuotaGroup qg) {
        LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackgroundResource(R.drawable.bg_quota_card);
        card.setPadding(dp(14), dp(12), dp(14), dp(12));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.bottomMargin = dp(8);
        card.setLayoutParams(clp);

        // 标题行：组名 + 周额度状态角标
        LinearLayout topRow = new LinearLayout(context);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);
        topRow.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView tvGroupName = new TextView(context);
        tvGroupName.setText(qg.displayName);
        tvGroupName.setTextColor(Color.parseColor("#111827"));
        tvGroupName.setTextSize(14f);
        tvGroupName.setTypeface(null, Typeface.BOLD);
        LinearLayout.LayoutParams gnlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tvGroupName.setLayoutParams(gnlp);
        topRow.addView(tvGroupName);

        if (qg.weekly != null) {
            int wp = qg.weekly.percent;
            String badgeText;
            int badgeBg;
            int badgeFg;
            if (wp <= 20) {
                badgeText = "周额度告急";
                badgeBg = Color.parseColor("#FEE2E2");
                badgeFg = Color.parseColor("#DC2626");
            } else if (wp < 50) {
                badgeText = "周额度偏低";
                badgeBg = Color.parseColor("#FEF3C7");
                badgeFg = Color.parseColor("#D97706");
            } else {
                badgeText = "额度充足";
                badgeBg = Color.parseColor("#DCFCE7");
                badgeFg = Color.parseColor("#15803D");
            }
            topRow.addView(makePill(badgeText, badgeBg, badgeFg, 10.5f));
        }
        card.addView(topRow);

        // 主指标：7天总额度
        if (qg.weekly != null) {
            card.addView(buildQuotaBarBlock(
                    "7天总额度",
                    qg.weekly.percent,
                    qg.weekly.resetText,
                    true,
                    pickWeeklyColor(qg.weekly.percent)
            ));
        }

        // 副指标：5小时额度
        if (qg.fiveHour != null) {
            card.addView(buildQuotaBarBlock(
                    "5小时额度",
                    qg.fiveHour.percent,
                    qg.fiveHour.resetText,
                    false,
                    Color.parseColor("#60A5FA")
            ));
        }

        return card;
    }

    private View buildQuotaBarBlock(String title, int percent, String resetText, boolean primary, int barColor) {
        LinearLayout box = new LinearLayout(context);
        box.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.topMargin = primary ? dp(10) : dp(8);
        box.setLayoutParams(blp);

        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        TextView tvLeft = new TextView(context);
        tvLeft.setText(title);
        tvLeft.setTextColor(primary ? Color.parseColor("#1F2937") : Color.parseColor("#6B7280"));
        tvLeft.setTextSize(primary ? 13f : 11.5f);
        tvLeft.setTypeface(null, primary ? Typeface.BOLD : Typeface.NORMAL);
        row.addView(tvLeft);

        View spacer = new View(context);
        spacer.setLayoutParams(new LinearLayout.LayoutParams(0, 1, 1f));
        row.addView(spacer);

        TextView tvPct = new TextView(context);
        tvPct.setText("剩 " + percent + "%");
        tvPct.setTextColor(primary ? barColor : Color.parseColor("#374151"));
        tvPct.setTextSize(primary ? 14f : 12f);
        tvPct.setTypeface(null, Typeface.BOLD);
        row.addView(tvPct);

        if (resetText != null && !resetText.isEmpty()) {
            TextView tvReset = new TextView(context);
            tvReset.setText(" · " + resetText);
            tvReset.setTextColor(Color.parseColor("#6B7280"));
            tvReset.setTextSize(11f);
            row.addView(tvReset);
        }
        box.addView(row);

        // 自定义平滑进度条
        int barHeight = dp(primary ? 7 : 4);
        FrameLayout track = new FrameLayout(context);
        track.setBackground(makeRoundedBg(Color.parseColor("#E2E8F0"), Color.TRANSPARENT, 0, primary ? 4 : 3));
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, barHeight);
        tlp.topMargin = dp(primary ? 5 : 4);
        track.setLayoutParams(tlp);

        int clamped = Math.max(0, Math.min(100, percent));
        View fill = new View(context);
        fill.setBackground(makeRoundedBg(barColor, Color.TRANSPARENT, 0, primary ? 4 : 3));
        LinearLayout barRatioHost = new LinearLayout(context);
        barRatioHost.setOrientation(LinearLayout.HORIZONTAL);
        barRatioHost.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        if (clamped > 0) {
            fill.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, clamped));
            barRatioHost.addView(fill);
        }
        if (clamped < 100) {
            View rest = new View(context);
            rest.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 100 - clamped));
            barRatioHost.addView(rest);
        }
        track.addView(barRatioHost);
        box.addView(track);

        return box;
    }

    private View buildFamilyRow(Adapters.ModelFamily fam) {
        Adapters.ModelVariant selectedVariant = findSelectedVariantInFamily(fam);
        boolean isSelected = selectedVariant != null;

        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackgroundResource(isSelected ? R.drawable.bg_model_item_selected : R.drawable.bg_model_item);
        row.setPadding(dp(13), dp(11), dp(12), dp(11));
        row.setClickable(true);
        row.setFocusable(true);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.bottomMargin = dp(7);
        row.setLayoutParams(rlp);

        // 左侧：名称 + 标签 + 描述
        LinearLayout left = new LinearLayout(context);
        left.setOrientation(LinearLayout.VERTICAL);
        left.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        LinearLayout titleLine = new LinearLayout(context);
        titleLine.setOrientation(LinearLayout.HORIZONTAL);
        titleLine.setGravity(Gravity.CENTER_VERTICAL);

        TextView tvName = new TextView(context);
        tvName.setText(fam.displayName);
        tvName.setTextColor(isSelected ? Color.parseColor("#1A73E8") : Color.parseColor("#1F2937"));
        tvName.setTextSize(14.5f);
        tvName.setTypeface(null, Typeface.BOLD);
        titleLine.addView(tvName);

        if (fam.tag != null && !fam.tag.isEmpty()) {
            TextView tagPill = makePill(fam.tag.toUpperCase(), Color.parseColor("#DBEAFE"), Color.parseColor("#1D4ED8"), 9.5f);
            LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            plp.leftMargin = dp(6);
            tagPill.setLayoutParams(plp);
            titleLine.addView(tagPill);
        }

        if (isSelected) {
            String curText = (selectedVariant.tierName != null && !selectedVariant.tierName.isEmpty())
                    ? ("当前·" + selectedVariant.tierName)
                    : "当前使用";
            TextView curPill = makePill(curText, Color.parseColor("#1A73E8"), Color.WHITE, 10f);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            clp.leftMargin = dp(6);
            curPill.setLayoutParams(clp);
            titleLine.addView(curPill);
        }

        left.addView(titleLine);

        if (fam.description != null && !fam.description.isEmpty()) {
            TextView tvDesc = new TextView(context);
            tvDesc.setText(fam.description);
            tvDesc.setTextColor(Color.parseColor("#6B7280"));
            tvDesc.setTextSize(11.5f);
            tvDesc.setMaxLines(2);
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            dlp.topMargin = dp(3);
            tvDesc.setLayoutParams(dlp);
            left.addView(tvDesc);
        }
        row.addView(left);

        // 右侧：二级入口提示或直接勾选态
        if (fam.hasThinkingLevels && fam.variants.size() > 1) {
            TextView tvRight = new TextView(context);
            tvRight.setText(fam.variants.size() + "档强度 ›");
            tvRight.setTextColor(Color.parseColor("#1A73E8"));
            tvRight.setTextSize(12f);
            tvRight.setTypeface(null, Typeface.BOLD);
            tvRight.setPadding(dp(8), 0, 0, 0);
            row.addView(tvRight);

            row.setOnClickListener(v -> {
                activeFamily = fam;
                render();
                scrollContent.scrollTo(0, 0);
            });
        } else {
            TextView tvRight = new TextView(context);
            tvRight.setText(isSelected ? "✓" : "选择");
            tvRight.setTextColor(isSelected ? Color.parseColor("#1A73E8") : Color.parseColor("#9CA3AF"));
            tvRight.setTextSize(isSelected ? 16f : 12f);
            tvRight.setTypeface(null, Typeface.BOLD);
            tvRight.setPadding(dp(8), 0, 0, 0);
            row.addView(tvRight);

            row.setOnClickListener(v -> {
                if (!fam.variants.isEmpty()) {
                    Adapters.ModelVariant chosen = fam.variants.get(0);
                    commitSelection(chosen.id, chosen.label);
                }
            });
        }

        return row;
    }

    private View buildVariantRow(Adapters.ModelFamily family, Adapters.ModelVariant variant) {
        boolean isSelected = variant.id.equals(selectedModelId);

        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackgroundResource(isSelected ? R.drawable.bg_model_item_selected : R.drawable.bg_model_item);
        row.setPadding(dp(14), dp(13), dp(14), dp(13));
        row.setClickable(true);
        row.setFocusable(true);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.bottomMargin = dp(8);
        row.setLayoutParams(rlp);

        LinearLayout left = new LinearLayout(context);
        left.setOrientation(LinearLayout.VERTICAL);
        left.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        LinearLayout titleLine = new LinearLayout(context);
        titleLine.setOrientation(LinearLayout.HORIZONTAL);
        titleLine.setGravity(Gravity.CENTER_VERTICAL);

        TextView tvTier = new TextView(context);
        String tierTitle = (variant.tierName != null && !variant.tierName.isEmpty())
                ? variant.tierName
                : variant.label;
        tvTier.setText(tierTitle);
        tvTier.setTextColor(isSelected ? Color.parseColor("#1A73E8") : Color.parseColor("#111827"));
        tvTier.setTextSize(15f);
        tvTier.setTypeface(null, Typeface.BOLD);
        titleLine.addView(tvTier);

        if (variant.tierEn != null && !variant.tierEn.isEmpty()) {
            TextView enPill = makePill(variant.tierEn, Color.parseColor("#F3F4F6"), Color.parseColor("#4B5563"), 10.5f);
            LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            elp.leftMargin = dp(7);
            enPill.setLayoutParams(elp);
            titleLine.addView(enPill);
        }

        if (variant.isDefault) {
            TextView recPill = makePill("官方默认", Color.parseColor("#DCFCE7"), Color.parseColor("#15803D"), 10f);
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            dlp.leftMargin = dp(6);
            recPill.setLayoutParams(dlp);
            titleLine.addView(recPill);
        }
        left.addView(titleLine);

        if (variant.tierDesc != null && !variant.tierDesc.isEmpty()) {
            TextView tvDesc = new TextView(context);
            tvDesc.setText(variant.tierDesc);
            tvDesc.setTextColor(Color.parseColor("#6B7280"));
            tvDesc.setTextSize(12f);
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            slp.topMargin = dp(3);
            tvDesc.setLayoutParams(slp);
            left.addView(tvDesc);
        }
        row.addView(left);

        TextView tvCheck = new TextView(context);
        tvCheck.setText(isSelected ? "✓" : "");
        tvCheck.setTextColor(Color.parseColor("#1A73E8"));
        tvCheck.setTextSize(18f);
        tvCheck.setTypeface(null, Typeface.BOLD);
        tvCheck.setPadding(dp(10), 0, 0, 0);
        row.addView(tvCheck);

        row.setOnClickListener(v -> commitSelection(variant.id, variant.label));
        return row;
    }

    private View buildFallbackRow(Adapters.ModelItem item) {
        boolean isSelected = item.id.equals(selectedModelId);
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackgroundResource(isSelected ? R.drawable.bg_model_item_selected : R.drawable.bg_model_item);
        row.setPadding(dp(13), dp(11), dp(13), dp(11));
        row.setClickable(true);
        row.setFocusable(true);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.bottomMargin = dp(7);
        row.setLayoutParams(rlp);

        TextView tv = new TextView(context);
        tv.setText(item.name);
        tv.setTextColor(isSelected ? Color.parseColor("#1A73E8") : Color.parseColor("#1F2937"));
        tv.setTextSize(14f);
        tv.setTypeface(null, isSelected ? Typeface.BOLD : Typeface.NORMAL);
        tv.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(tv);

        if (isSelected) {
            TextView ck = new TextView(context);
            ck.setText("✓");
            ck.setTextColor(Color.parseColor("#1A73E8"));
            ck.setTextSize(16f);
            ck.setTypeface(null, Typeface.BOLD);
            row.addView(ck);
        }

        row.setOnClickListener(v -> commitSelection(item.id, item.shortName));
        return row;
    }

    private void commitSelection(String id, String label) {
        selectedModelId = id;
        dialog.dismiss();
        if (onSelected != null) {
            onSelected.onSelected(id, label);
        }
    }

    // ==================== 工具方法 ====================

    private Adapters.ModelVariant findSelectedVariantInFamily(Adapters.ModelFamily fam) {
        if (selectedModelId == null || selectedModelId.isEmpty()) return null;
        for (Adapters.ModelVariant v : fam.variants) {
            if (selectedModelId.equals(v.id)) {
                return v;
            }
        }
        return null;
    }

    private Adapters.QuotaGroup findQuotaGroup(String groupId) {
        if (groupId == null) return null;
        for (Adapters.QuotaGroup g : quotaGroups) {
            if (groupId.equals(g.groupId)) {
                return g;
            }
        }
        return null;
    }

    private int pickWeeklyColor(int percent) {
        if (percent <= 20) return Color.parseColor("#DC2626"); // 红色告急
        if (percent < 50) return Color.parseColor("#D97706");  // 橙色提醒
        return Color.parseColor("#1A73E8");                    // 主题蓝
    }

    private TextView makePill(String text, int bgColor, int fgColor, float textSizeSp) {
        TextView tv = new TextView(context);
        tv.setText(text);
        tv.setTextColor(fgColor);
        tv.setTextSize(textSizeSp);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setBackground(makeRoundedBg(bgColor, Color.TRANSPARENT, 0, 10));
        tv.setPadding(dp(7), dp(2), dp(7), dp(2));
        return tv;
    }

    private GradientDrawable makeRoundedBg(int fillColor, int strokeColor, int strokePx, int radiusDp) {
        GradientDrawable gd = new GradientDrawable();
        gd.setShape(GradientDrawable.RECTANGLE);
        gd.setCornerRadius(dp(radiusDp));
        gd.setColor(fillColor);
        if (strokePx > 0) {
            gd.setStroke(strokePx, strokeColor);
        }
        return gd;
    }

    private int dp(int v) {
        return Math.round(v * context.getResources().getDisplayMetrics().density);
    }
}
