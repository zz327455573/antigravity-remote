package com.agy.remote;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Locale;

/**
 * 原生会话上下文额度圆环刻度控件 + 详情弹窗辅助类
 * - < 60%: 充裕（主题色/绿色）
 * - 60% ~ 80%: 偏高（琥珀橙）
 * - >= 80%: 警戒（红色）
 */
public class ContextRingView extends View {

    private static final int COLOR_TRACK = 0xFFE2E8F0;
    private static final int COLOR_SAFE = 0xFF10B981;
    private static final int COLOR_WARN = 0xFFF59E0B;
    private static final int COLOR_DANGER = 0xFFEF4444;

    private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint progressPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF arcRect = new RectF();

    private float percent = 0f;
    private int progressColor = COLOR_SAFE;
    private float strokeWidthPx;

    public ContextRingView(Context context) {
        super(context);
        init(context);
    }

    public ContextRingView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init(context);
    }

    public ContextRingView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init(context);
    }

    private void init(Context ctx) {
        float d = ctx.getResources().getDisplayMetrics().density;
        strokeWidthPx = 2.4f * d;

        trackPaint.setStyle(Paint.Style.STROKE);
        trackPaint.setStrokeWidth(strokeWidthPx);
        trackPaint.setColor(COLOR_TRACK);

        progressPaint.setStyle(Paint.Style.STROKE);
        progressPaint.setStrokeWidth(strokeWidthPx);
        progressPaint.setStrokeCap(Paint.Cap.ROUND);
        progressPaint.setColor(progressColor);
    }

    public void setUsage(double pct, int safeColor) {
        float clamped = (float) Math.max(0.0, Math.min(100.0, pct));
        int targetColor = resolveStatusColor(clamped, safeColor);
        if (Math.abs(this.percent - clamped) > 0.05f || this.progressColor != targetColor) {
            this.percent = clamped;
            this.progressColor = targetColor;
            progressPaint.setColor(targetColor);
            invalidate();
        }
    }

    public static int resolveStatusColor(double pct, int safeColor) {
        if (pct >= 80.0) return COLOR_DANGER;
        if (pct >= 60.0) return COLOR_WARN;
        return safeColor != 0 ? safeColor : COLOR_SAFE;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth();
        float h = getHeight();
        float pad = strokeWidthPx / 2f + 1f;
        float size = Math.min(w, h) - pad * 2f;
        if (size <= 0f) return;
        float left = (w - size) / 2f;
        float top = (h - size) / 2f;
        arcRect.set(left, top, left + size, top + size);

        canvas.drawOval(arcRect, trackPaint);
        float sweep = (percent / 100f) * 360f;
        if (sweep > 0.5f) {
            canvas.drawArc(arcRect, -90f, sweep, false, progressPaint);
        }
    }

    public static void bindBadge(
            LinearLayout badge,
            ContextRingView ring,
            TextView tvPercent,
            JSONObject ctxUsage,
            int safeAccentColor
    ) {
        if (badge == null || ring == null || tvPercent == null) return;
        if (ctxUsage == null || ctxUsage.optLong("maxTokens", 0) <= 0) {
            badge.setVisibility(View.GONE);
            return;
        }
        double pct = ctxUsage.optDouble("percent", -1.0);
        if (pct < 0) {
            long used = ctxUsage.optLong("usedTokens", 0);
            long max = ctxUsage.optLong("maxTokens", 1);
            pct = Math.min(100.0, (used * 100.0) / Math.max(1L, max));
        }

        int color = resolveStatusColor(pct, safeAccentColor);
        ring.setUsage(pct, safeAccentColor);
        int rounded = (int) Math.round(pct);
        tvPercent.setText(rounded + "%");
        tvPercent.setTextColor(pct >= 60.0 ? color : 0xFF374151);

        float d = badge.getResources().getDisplayMetrics().density;
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(14f * d);
        if (pct >= 80.0) {
            bg.setColor(0xFFFEF2F2);
            bg.setStroke(Math.max(1, Math.round(d)), 0xFFFCA5A5);
        } else if (pct >= 60.0) {
            bg.setColor(0xFFFFFBEB);
            bg.setStroke(Math.max(1, Math.round(d)), 0xFFFCD34D);
        } else {
            bg.setColor(0xFFF3F4F6);
            bg.setStroke(Math.max(1, Math.round(d)), 0xFFE5E7EB);
        }
        badge.setBackground(bg);
        badge.setVisibility(View.VISIBLE);
    }

    public static void showDetailDialog(Context ctx, JSONObject ctxUsage, int safeAccentColor) {
        if (ctx == null || ctxUsage == null) return;
        long used = ctxUsage.optLong("usedTokens", 0);
        long max = ctxUsage.optLong("maxTokens", 0);
        if (max <= 0) return;

        double pct = ctxUsage.optDouble("percent", Math.min(100.0, (used * 100.0) / max));
        int statusColor = resolveStatusColor(pct, safeAccentColor);
        float d = ctx.getResources().getDisplayMetrics().density;

        ScrollView scroll = new ScrollView(ctx);
        LinearLayout root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(d, 20), dp(d, 14), dp(d, 20), dp(d, 8));
        scroll.addView(root);

        // 顶部大数字行
        LinearLayout topRow = new LinearLayout(ctx);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);

        ContextRingView bigRing = new ContextRingView(ctx);
        bigRing.setLayoutParams(new LinearLayout.LayoutParams(dp(d, 44), dp(d, 44)));
        bigRing.setUsage(pct, safeAccentColor);
        topRow.addView(bigRing);

        LinearLayout metricCol = new LinearLayout(ctx);
        metricCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        mLp.setMarginStart(dp(d, 12));
        metricCol.setLayoutParams(mLp);

        TextView tvPctBig = new TextView(ctx);
        tvPctBig.setText(String.format(Locale.US, "%.1f%%", pct));
        tvPctBig.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f);
        tvPctBig.setTypeface(Typeface.DEFAULT_BOLD);
        tvPctBig.setTextColor(statusColor);
        metricCol.addView(tvPctBig);

        TextView tvRatio = new TextView(ctx);
        tvRatio.setText("已用 " + formatTokens(used) + " / 上限 " + formatTokens(max) + " tokens");
        tvRatio.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        tvRatio.setTextColor(0xFF4B5563);
        metricCol.addView(tvRatio);

        topRow.addView(metricCol);
        root.addView(topRow);

        // 横向进度条
        ProgressBar bar = new ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal);
        LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(d, 8));
        barLp.topMargin = dp(d, 12);
        barLp.bottomMargin = dp(d, 10);
        bar.setLayoutParams(barLp);
        bar.setMax(1000);
        bar.setProgress((int) Math.round(pct * 10.0));
        bar.getProgressDrawable().setTint(statusColor);
        root.addView(bar);

        // 状态建议提示条
        TextView tvAdvice = new TextView(ctx);
        String advice;
        int adviceBg;
        if (pct >= 80.0) {
            advice = "🚨 上下文即将爆满，建议开新会话或先让 AI 总结交接";
            adviceBg = 0xFFFEF2F2;
        } else if (pct >= 60.0) {
            advice = "⚠ 上下文已过半偏高，长任务注意及时收敛或新开会话";
            adviceBg = 0xFFFFFBEB;
        } else {
            advice = "✅ 上下文额度充裕，可放心继续当前会话";
            adviceBg = 0xFFF0FDF4;
        }
        tvAdvice.setText(advice);
        tvAdvice.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        tvAdvice.setTextColor(pct >= 80.0 ? 0xFFB91C1C : (pct >= 60.0 ? 0xFFB45309 : 0xFF15803D));
        tvAdvice.setPadding(dp(d, 10), dp(d, 8), dp(d, 10), dp(d, 8));
        GradientDrawable advDrawable = new GradientDrawable();
        advDrawable.setColor(adviceBg);
        advDrawable.setCornerRadius(dp(d, 6));
        tvAdvice.setBackground(advDrawable);
        root.addView(tvAdvice);

        // 模型与轮次信息
        String modelName = ctxUsage.optString("modelName", "").trim();
        int turns = ctxUsage.optInt("turns", 0);
        int steps = ctxUsage.optInt("steps", 0);
        StringBuilder meta = new StringBuilder();
        if (!modelName.isEmpty()) meta.append("模型：").append(modelName);
        if (turns > 0 || steps > 0) {
            if (meta.length() > 0) meta.append("\n");
            meta.append("会话统计：").append(turns).append(" 轮对话 · ").append(steps).append(" 步执行");
        }
        if (meta.length() > 0) {
            TextView tvMeta = new TextView(ctx);
            tvMeta.setText(meta.toString());
            tvMeta.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            tvMeta.setTextColor(0xFF6B7280);
            tvMeta.setPadding(0, dp(d, 10), 0, dp(d, 2));
            root.addView(tvMeta);
        }

        // 占用明细构成
        JSONArray breakdown = ctxUsage.optJSONArray("breakdown");
        if (breakdown != null && breakdown.length() > 0) {
            TextView tvSection = new TextView(ctx);
            tvSection.setText("上下文占用构成");
            tvSection.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
            tvSection.setTypeface(Typeface.DEFAULT_BOLD);
            tvSection.setTextColor(0xFF1F2937);
            tvSection.setPadding(0, dp(d, 12), 0, dp(d, 6));
            root.addView(tvSection);

            for (int i = 0; i < breakdown.length(); i++) {
                JSONObject item = breakdown.optJSONObject(i);
                if (item == null) continue;
                String name = localizeBreakdownName(item.optString("name", ""));
                long tok = item.optLong("tokens", 0);
                if (name.isEmpty() || tok <= 0) continue;

                LinearLayout row = new LinearLayout(ctx);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setPadding(0, dp(d, 3), 0, dp(d, 3));

                TextView tvName = new TextView(ctx);
                tvName.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                tvName.setText("• " + name);
                tvName.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
                tvName.setTextColor(0xFF374151);
                row.addView(tvName);

                double share = used > 0 ? (tok * 100.0 / used) : 0.0;
                TextView tvVal = new TextView(ctx);
                tvVal.setText(formatTokens(tok) + String.format(Locale.US, " (%.0f%%)", share));
                tvVal.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
                tvVal.setTextColor(0xFF6B7280);
                row.addView(tvVal);

                root.addView(row);
            }
        }

        new AlertDialog.Builder(ctx)
                .setTitle("本轮会话上下文额度")
                .setView(scroll)
                .setPositiveButton("知道了", null)
                .show();
    }

    public static String formatTokens(long tokens) {
        if (tokens >= 1_000_000L) {
            return String.format(Locale.US, "%.2fM", tokens / 1_000_000.0);
        }
        if (tokens >= 1000L) {
            return String.format(Locale.US, "%.1fK", tokens / 1000.0);
        }
        return String.valueOf(tokens);
    }

    private static String localizeBreakdownName(String raw) {
        if (raw == null) return "";
        String low = raw.trim().toLowerCase(Locale.US);
        if ("system prompt".equals(low)) return "系统提示词";
        if ("subagents".equals(low)) return "子智能体定义";
        if ("skills".equals(low)) return "技能文档";
        if ("rules".equals(low)) return "用户规则";
        if ("tools".equals(low) || "tool definitions".equals(low)) return "工具定义";
        if ("messages".equals(low) || "chat messages".equals(low) || "conversation".equals(low)
                || "history".equals(low) || "chat history".equals(low)) {
            return "对话与工具记录";
        }
        if ("plugins".equals(low)) return "插件定义";
        if ("mcp".equals(low) || "mcp tools".equals(low)) return "MCP 工具定义";
        if ("memories".equals(low) || "memory".equals(low)) return "长期记忆";
        return raw.trim();
    }

    private static int dp(float d, float val) {
        return Math.round(val * d);
    }
}
