package com.agy.remote;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.text.Layout;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.style.BackgroundColorSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.LeadingMarginSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.StrikethroughSpan;
import android.text.style.StyleSpan;
import android.text.style.TypefaceSpan;
import android.text.style.URLSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TableLayout;
import android.widget.TableRow;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 原生块级 Markdown 渲染器（专为手机端 AI 对话打造）：
 * - 表格：原生 TableLayout + 可横向滑动 HorizontalScrollView，支持表头底色、斑马纹、对齐方式、单元格内格式与一键复制
 * - 代码块：语言头部 + 一键复制 + 横向滑动等宽字体
 * - 引用块：含普通引用与 [!NOTE]/[!TIP]/[!WARNING] 等提示框
 * - 正文块：标题 H1~H6、有序/无序/任务列表、粗体、斜体、删除线、行内代码、链接与裸网址点击
 */
public final class MarkdownMessageRenderer {

    private static final int COLOR_TEXT_PRIMARY = 0xFF1F2937;
    private static final int COLOR_TEXT_HEADING = 0xFF111827;
    private static final int COLOR_TEXT_SECONDARY = 0xFF6B7280;
    private static final int COLOR_INLINE_CODE_BG = 0xFFF1F5F9;
    private static final int COLOR_INLINE_CODE_FG = 0xFFBE185D;
    private static final int COLOR_TABLE_BORDER = 0xFFCBD5E1;
    private static final int COLOR_TABLE_TOOLBAR_BG = 0xFFF1F5F9;
    private static final int COLOR_TABLE_ROW_EVEN = 0xFFFFFFFF;
    private static final int COLOR_TABLE_ROW_ODD = 0xFFF8FAFC;
    private static final int COLOR_CODE_BG = 0xFFF8FAFC;
    private static final int COLOR_CODE_HEADER_BG = 0xFFEFF4F9;
    private static final int COLOR_CODE_BORDER = 0xFFE2E8F0;
    private static final int COLOR_CODE_TEXT = 0xFF1E293B;
    private static final int COLOR_DIVIDER = 0xFFE5E7EB;

    private static final Pattern FENCE_OPEN_PATTERN = Pattern.compile("^\\s*(```+|~~~+)\\s*([\\w.+#-]*).*$");
    private static final Pattern HR_PATTERN = Pattern.compile("^\\s*(?:(?:\\*\\s*){3,}|(?:-\\s*){3,}|(?:_\\s*){3,})$");
    private static final Pattern HEADING_PATTERN = Pattern.compile("^(#{1,6})\\s+(.+?)\\s*#*$");
    private static final Pattern TASK_LIST_PATTERN = Pattern.compile("^(\\s*)[-*+]\\s+\\[([ xX])]\\s+(.*)$");
    private static final Pattern UNORDERED_LIST_PATTERN = Pattern.compile("^(\\s*)[-*+]\\s+(.*)$");
    private static final Pattern ORDERED_LIST_PATTERN = Pattern.compile("^(\\s*)(\\d+)\\.\\s+(.*)$");
    private static final Pattern BLOCKQUOTE_PATTERN = Pattern.compile("^\\s*>\\s?(.*)$");
    private static final Pattern TABLE_ALIGN_CELL_PATTERN = Pattern.compile("^:?-{2,}:?$");

    private static final Pattern INLINE_TOKEN_PATTERN = Pattern.compile(
            "`([^`\\n]+)`"
                    + "|\\[([^\\]\\n]+)]\\((https?://[^\\s)\\]\"'<>]+)\\)"
                    + "|\\[([^\\]\\n]+)]\\((file:///[^\\s)\\]\"'<>]+)\\)"
                    + "|\\*\\*\\*(.+?)\\*\\*\\*"
                    + "|\\*\\*(.+?)\\*\\*"
                    + "|(?<![\\p{L}\\p{N}_])__(.+?)__(?![\\p{L}\\p{N}_])"
                    + "|~~(.+?)~~"
                    + "|(?<!\\*)\\*([^\\s*](?:[^*\\n]*?[^\\s*])?)\\*(?!\\*)"
    );

    private static final Pattern PLAIN_WEB_URL_PATTERN = Pattern.compile(
            "(?i)(?:https?://[^\\s<>\"'`\\[\\]（）【】《》，。；：！？、]+"
                    + "|(?<![\\w./\\\\@:-])www\\.[a-z0-9-]+(?:\\.[a-z0-9-]+)+(?::\\d{1,5})?(?:/[^\\s<>\"'`\\[\\]（）【】《》，。；：！？、]*)?"
                    + "|(?<![\\w./\\\\@:-])(?:[a-z0-9](?:[a-z0-9-]*[a-z0-9])?\\.)+(?:com\\.cn|net\\.cn|org\\.cn|gov\\.cn|edu\\.cn|com|cn|net|org|top|vip|xyz|site|app|dev)(?::\\d{1,5})?(?:/[^\\s<>\"'`\\[\\]（）【】《》，。；：！？、]*)?(?![\\w.-]))"
    );

    private MarkdownMessageRenderer() {
    }

    public static void render(LinearLayout container, String rawMarkdown, int accentColor, int tableHeaderBg) {
        if (container == null) return;
        container.removeAllViews();
        if (rawMarkdown == null || rawMarkdown.isEmpty()) return;

        Context ctx = container.getContext();
        float d = ctx.getResources().getDisplayMetrics().density;
        String normalized = rawMarkdown.replace("\r\n", "\n").replace('\r', '\n');
        String[] lines = normalized.split("\n", -1);

        List<String> textBuffer = new ArrayList<>();
        int i = 0;
        while (i < lines.length) {
            String line = lines[i];

            // 1. 围栏代码块 ```lang ... ```
            Matcher fenceMatcher = FENCE_OPEN_PATTERN.matcher(line);
            if (fenceMatcher.matches()) {
                flushTextBuffer(container, textBuffer, accentColor, d);
                String fenceToken = fenceMatcher.group(1);
                String lang = fenceMatcher.group(2) != null ? fenceMatcher.group(2).trim() : "";
                char fenceChar = fenceToken.charAt(0);
                int fenceLen = fenceToken.length();
                StringBuilder code = new StringBuilder();
                i++;
                while (i < lines.length) {
                    if (isClosingFence(lines[i], fenceChar, fenceLen)) {
                        i++;
                        break;
                    }
                    if (code.length() > 0) code.append('\n');
                    code.append(lines[i]);
                    i++;
                }
                addCodeBlockView(container, lang, code.toString(), accentColor, d);
                continue;
            }

            // 2. Markdown 表格（表头行 + 对齐分隔行 + 0..N 数据行）
            if (i + 1 < lines.length && isTableHeaderAndSeparator(lines[i], lines[i + 1])) {
                flushTextBuffer(container, textBuffer, accentColor, d);
                List<String> headers = splitTableRow(lines[i]);
                List<Integer> alignments = parseTableAlignments(lines[i + 1]);
                List<List<String>> rows = new ArrayList<>();
                i += 2;
                while (i < lines.length) {
                    String rowLine = lines[i];
                    if (rowLine.trim().isEmpty()) break;
                    if (FENCE_OPEN_PATTERN.matcher(rowLine).matches()) break;
                    if (HEADING_PATTERN.matcher(rowLine).matches()) break;
                    if (HR_PATTERN.matcher(rowLine).matches()) break;
                    if (!rowLine.contains("|")) break;
                    rows.add(splitTableRow(rowLine));
                    i++;
                }
                addTableView(container, headers, alignments, rows, accentColor, tableHeaderBg, d);
                continue;
            }

            // 3. 引用块（> ...）
            if (BLOCKQUOTE_PATTERN.matcher(line).matches()) {
                flushTextBuffer(container, textBuffer, accentColor, d);
                List<String> quoteLines = new ArrayList<>();
                while (i < lines.length) {
                    Matcher qm = BLOCKQUOTE_PATTERN.matcher(lines[i]);
                    if (!qm.matches()) break;
                    quoteLines.add(qm.group(1));
                    i++;
                }
                addBlockquoteView(container, quoteLines, accentColor, d);
                continue;
            }

            // 4. 水平分割线（--- / *** / ___）
            if (HR_PATTERN.matcher(line).matches()) {
                flushTextBuffer(container, textBuffer, accentColor, d);
                addDividerView(container, d);
                i++;
                continue;
            }

            // 5. 普通文本/标题/列表累积到文本块
            textBuffer.add(line);
            i++;
        }

        flushTextBuffer(container, textBuffer, accentColor, d);
    }

    /**
     * 解决 RecyclerView 复用后 TextView 长按选字失效的问题
     */
    public static void resetSelectableInTree(View view) {
        if (view == null) return;
        if (view instanceof TextView) {
            TextView tv = (TextView) view;
            if (!tv.isTextSelectable() || tv.hasSelection()) return;
            CharSequence cur = tv.getText();
            tv.setTextIsSelectable(false);
            tv.setTextIsSelectable(true);
            if (cur instanceof Spanned) {
                tv.setText(cur, TextView.BufferType.SPANNABLE);
            }
            return;
        }
        if (view instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) view;
            for (int i = 0; i < vg.getChildCount(); i++) {
                resetSelectableInTree(vg.getChildAt(i));
            }
        }
    }

    private static boolean isClosingFence(String line, char fenceChar, int minLen) {
        String trimmed = line.trim();
        if (trimmed.length() < minLen) return false;
        for (int i = 0; i < trimmed.length(); i++) {
            if (trimmed.charAt(i) != fenceChar) return false;
        }
        return true;
    }

    private static boolean isTableHeaderAndSeparator(String headerLine, String sepLine) {
        if (headerLine == null || sepLine == null) return false;
        String h = headerLine.trim();
        String s = sepLine.trim();
        if (h.isEmpty() || s.isEmpty()) return false;
        if (!h.contains("|")) return false;
        if (!s.contains("-")) return false;

        List<String> sepCells = splitTableRow(s);
        if (sepCells.isEmpty()) return false;
        if (sepCells.size() == 1 && !s.contains("|")) return false;

        for (String cell : sepCells) {
            String clean = cell.replace(" ", "").trim();
            if (!TABLE_ALIGN_CELL_PATTERN.matcher(clean).matches()) {
                return false;
            }
        }

        List<String> headerCells = splitTableRow(h);
        return !headerCells.isEmpty();
    }

    private static List<String> splitTableRow(String line) {
        List<String> cells = new ArrayList<>();
        if (line == null) return cells;
        String s = line.trim();
        if (s.startsWith("|")) {
            s = s.substring(1);
        }
        if (s.endsWith("|") && !isEscaped(s, s.length() - 1)) {
            s = s.substring(0, s.length() - 1);
        }

        StringBuilder cur = new StringBuilder();
        boolean inCode = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length() && s.charAt(i + 1) == '|') {
                cur.append('|');
                i++;
                continue;
            }
            if (c == '`') {
                inCode = !inCode;
                cur.append(c);
                continue;
            }
            if (c == '|' && !inCode) {
                cells.add(cur.toString().trim());
                cur.setLength(0);
            } else {
                cur.append(c);
            }
        }
        cells.add(cur.toString().trim());
        return cells;
    }

    private static boolean isEscaped(String s, int index) {
        int backslashes = 0;
        for (int i = index - 1; i >= 0 && s.charAt(i) == '\\'; i--) {
            backslashes++;
        }
        return (backslashes % 2) == 1;
    }

    private static List<Integer> parseTableAlignments(String sepLine) {
        List<Integer> aligns = new ArrayList<>();
        for (String cell : splitTableRow(sepLine)) {
            String clean = cell.replace(" ", "").trim();
            boolean left = clean.startsWith(":");
            boolean right = clean.endsWith(":");
            if (left && right) {
                aligns.add(Gravity.CENTER_HORIZONTAL);
            } else if (right) {
                aligns.add(Gravity.END);
            } else {
                aligns.add(Gravity.START);
            }
        }
        return aligns;
    }

    private static void flushTextBuffer(LinearLayout container, List<String> lines, int accentColor, float d) {
        if (lines.isEmpty()) return;

        int start = 0;
        int end = lines.size() - 1;
        while (start <= end && lines.get(start).trim().isEmpty()) start++;
        while (end >= start && lines.get(end).trim().isEmpty()) end--;
        if (start > end) {
            lines.clear();
            return;
        }

        SpannableStringBuilder sb = new SpannableStringBuilder();
        boolean prevWasBlank = false;
        boolean firstLine = true;

        for (int i = start; i <= end; i++) {
            String raw = lines.get(i);
            String trimmed = raw.trim();
            if (trimmed.isEmpty()) {
                if (!prevWasBlank && !firstLine) {
                    sb.append('\n');
                    prevWasBlank = true;
                }
                continue;
            }
            if (!firstLine) {
                sb.append('\n');
            }
            firstLine = false;
            prevWasBlank = false;
            appendMarkdownLine(sb, raw, accentColor, d);
        }

        lines.clear();
        if (sb.length() == 0) return;

        Context ctx = container.getContext();
        TextView tv = new TextView(ctx);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
        );
        if (container.getChildCount() > 0) {
            lp.topMargin = dp(d, 6);
        }
        tv.setLayoutParams(lp);
        tv.setTextColor(COLOR_TEXT_PRIMARY);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        tv.setLineSpacing(0f, 1.24f);
        tv.setLinkTextColor(accentColor);
        tv.setTextIsSelectable(true);
        tv.setText(sb, TextView.BufferType.SPANNABLE);
        attachUrlTapHandler(tv);
        container.addView(tv);
    }

    private static void appendMarkdownLine(SpannableStringBuilder sb, String line, int accentColor, float d) {
        // 标题 # ~ ######
        Matcher hm = HEADING_PATTERN.matcher(line.trim());
        if (hm.matches()) {
            int level = hm.group(1).length();
            String content = hm.group(2);
            int spanStart = sb.length();
            appendInlineMarkdown(sb, content, accentColor);
            int spanEnd = sb.length();
            float scale;
            switch (level) {
                case 1:
                    scale = 1.28f;
                    break;
                case 2:
                    scale = 1.18f;
                    break;
                case 3:
                    scale = 1.10f;
                    break;
                case 4:
                    scale = 1.04f;
                    break;
                default:
                    scale = 1.0f;
                    break;
            }
            sb.setSpan(new RelativeSizeSpan(scale), spanStart, spanEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            sb.setSpan(new StyleSpan(Typeface.BOLD), spanStart, spanEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            sb.setSpan(new ForegroundColorSpan(COLOR_TEXT_HEADING), spanStart, spanEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            return;
        }

        // 任务列表 - [x] / - [ ]
        Matcher tm = TASK_LIST_PATTERN.matcher(line);
        if (tm.matches()) {
            int indentLevel = Math.min(3, tm.group(1).length() / 2);
            boolean checked = !" ".equals(tm.group(2));
            String content = tm.group(3);
            int lineStart = sb.length();
            String mark = checked ? "☑ " : "☐ ";
            sb.append(mark);
            sb.setSpan(new ForegroundColorSpan(checked ? accentColor : COLOR_TEXT_SECONDARY),
                    lineStart, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            appendInlineMarkdown(sb, content, accentColor);
            int baseIndent = dp(d, 4 + indentLevel * 14);
            int hangIndent = dp(d, 20 + indentLevel * 14);
            sb.setSpan(new LeadingMarginSpan.Standard(baseIndent, hangIndent),
                    lineStart, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            return;
        }

        // 无序列表 - / * / +
        Matcher um = UNORDERED_LIST_PATTERN.matcher(line);
        if (um.matches()) {
            int indentLevel = Math.min(3, um.group(1).length() / 2);
            String content = um.group(2);
            int lineStart = sb.length();
            String bullet = indentLevel == 0 ? "• " : (indentLevel == 1 ? "◦ " : "▪ ");
            sb.append(bullet);
            sb.setSpan(new ForegroundColorSpan(accentColor),
                    lineStart, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            sb.setSpan(new StyleSpan(Typeface.BOLD),
                    lineStart, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            appendInlineMarkdown(sb, content, accentColor);
            int baseIndent = dp(d, 4 + indentLevel * 14);
            int hangIndent = dp(d, 16 + indentLevel * 14);
            sb.setSpan(new LeadingMarginSpan.Standard(baseIndent, hangIndent),
                    lineStart, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            return;
        }

        // 有序列表 1. / 2.
        Matcher om = ORDERED_LIST_PATTERN.matcher(line);
        if (om.matches()) {
            int indentLevel = Math.min(3, om.group(1).length() / 2);
            String num = om.group(2) + ". ";
            String content = om.group(3);
            int lineStart = sb.length();
            sb.append(num);
            sb.setSpan(new ForegroundColorSpan(accentColor),
                    lineStart, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            sb.setSpan(new StyleSpan(Typeface.BOLD),
                    lineStart, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            appendInlineMarkdown(sb, content, accentColor);
            int baseIndent = dp(d, 4 + indentLevel * 14);
            int hangIndent = dp(d, 22 + indentLevel * 14);
            sb.setSpan(new LeadingMarginSpan.Standard(baseIndent, hangIndent),
                    lineStart, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            return;
        }

        // 普通段落行
        appendInlineMarkdown(sb, line, accentColor);
    }

    private static void addTableView(
            LinearLayout container,
            List<String> headers,
            List<Integer> alignments,
            List<List<String>> rows,
            int accentColor,
            int tableHeaderBg,
            float d
    ) {
        int colCount = Math.max(headers.size(), alignments.size());
        for (List<String> r : rows) {
            if (r.size() > colCount) colCount = r.size();
        }
        if (colCount <= 0) return;

        Context ctx = container.getContext();

        // 外层圆角表格卡片
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
        );
        cardLp.topMargin = dp(d, container.getChildCount() > 0 ? 8 : 2);
        cardLp.bottomMargin = dp(d, 4);
        card.setLayoutParams(cardLp);

        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setColor(Color.WHITE);
        cardBg.setCornerRadius(dp(d, 8));
        cardBg.setStroke(dp(d, 1), COLOR_TABLE_BORDER);
        card.setBackground(cardBg);
        card.setClipToOutline(true);

        // 顶部紧凑工具条（行列数提示 + 一键复制表格）
        LinearLayout toolbar = new LinearLayout(ctx);
        toolbar.setOrientation(LinearLayout.HORIZONTAL);
        toolbar.setGravity(Gravity.CENTER_VERTICAL);
        toolbar.setBackgroundColor(COLOR_TABLE_TOOLBAR_BG);
        toolbar.setPadding(dp(d, 10), dp(d, 5), dp(d, 8), dp(d, 5));

        TextView tvMeta = new TextView(ctx);
        LinearLayout.LayoutParams metaLp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
        );
        tvMeta.setLayoutParams(metaLp);
        tvMeta.setText("表格 " + rows.size() + "×" + colCount + " · 可左右滑动");
        tvMeta.setTextColor(COLOR_TEXT_SECONDARY);
        tvMeta.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        toolbar.addView(tvMeta);

        TextView btnCopyTable = new TextView(ctx);
        btnCopyTable.setText("📋 复制表格");
        btnCopyTable.setTextColor(accentColor);
        btnCopyTable.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        btnCopyTable.setPadding(dp(d, 6), dp(d, 2), dp(d, 6), dp(d, 2));
        final int finalColCount = colCount;
        btnCopyTable.setOnClickListener(v -> {
            String tsv = buildTsvTable(headers, rows, finalColCount);
            copyToClipboard(ctx, "table_data", tsv, "表格已复制（可直接粘贴到微信/Excel）");
        });
        toolbar.addView(btnCopyTable);
        card.addView(toolbar);

        // 工具条下方细分割线
        View topLine = new View(ctx);
        topLine.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(d, 1)));
        topLine.setBackgroundColor(COLOR_TABLE_BORDER);
        card.addView(topLine);

        // 横向滚动容器
        SmartHorizontalScrollView hsv = new SmartHorizontalScrollView(ctx);
        hsv.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
        ));
        hsv.setHorizontalScrollBarEnabled(true);
        hsv.setFillViewport(true);
        hsv.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);

        // 原生网格 TableLayout（背景设为边框色，单元格间用 1px/1dp 缝隙形成锐利无重线的细网格）
        TableLayout table = new TableLayout(ctx);
        table.setLayoutParams(new HorizontalScrollView.LayoutParams(
                HorizontalScrollView.LayoutParams.WRAP_CONTENT,
                HorizontalScrollView.LayoutParams.WRAP_CONTENT
        ));
        table.setBackgroundColor(COLOR_TABLE_BORDER);
        table.setStretchAllColumns(colCount <= 3);

        int gridGap = Math.max(1, Math.round(d));
        int cellPadH = dp(d, 10);
        int cellPadV = dp(d, 8);
        int headerMaxW = dp(d, 190);
        int cellMaxW = dp(d, 230);
        int cellMinW = dp(d, 64);

        // 表头行
        TableRow headerRow = new TableRow(ctx);
        headerRow.setBackgroundColor(COLOR_TABLE_BORDER);
        for (int c = 0; c < colCount; c++) {
            String cellText = c < headers.size() ? headers.get(c) : "";
            int align = c < alignments.size() ? alignments.get(c) : Gravity.START;
            TextView cell = createTableCell(
                    ctx, cellText, true, align, tableHeaderBg, accentColor,
                    cellPadH, cellPadV, cellMinW, headerMaxW, gridGap, c < colCount - 1, !rows.isEmpty()
            );
            headerRow.addView(cell);
        }
        table.addView(headerRow);

        // 数据行
        for (int rIdx = 0; rIdx < rows.size(); rIdx++) {
            List<String> rowData = rows.get(rIdx);
            TableRow tr = new TableRow(ctx);
            tr.setBackgroundColor(COLOR_TABLE_BORDER);
            int rowBg = (rIdx % 2 == 0) ? COLOR_TABLE_ROW_EVEN : COLOR_TABLE_ROW_ODD;
            boolean hasBottomLine = rIdx < rows.size() - 1;
            for (int c = 0; c < colCount; c++) {
                String cellText = c < rowData.size() ? rowData.get(c) : "";
                int align = c < alignments.size() ? alignments.get(c) : Gravity.START;
                TextView cell = createTableCell(
                        ctx, cellText, false, align, rowBg, accentColor,
                        cellPadH, cellPadV, cellMinW, cellMaxW, gridGap, c < colCount - 1, hasBottomLine
                );
                tr.addView(cell);
            }
            table.addView(tr);
        }

        hsv.addView(table);
        card.addView(hsv);
        container.addView(card);
    }

    private static TextView createTableCell(
            Context ctx,
            String rawCell,
            boolean isHeader,
            int horizontalGravity,
            int bgColor,
            int accentColor,
            int padH,
            int padV,
            int minW,
            int maxW,
            int gridGap,
            boolean hasRightBorder,
            boolean hasBottomBorder
    ) {
        TextView tv = new TextView(ctx);
        TableRow.LayoutParams lp = new TableRow.LayoutParams(
                TableRow.LayoutParams.WRAP_CONTENT,
                TableRow.LayoutParams.MATCH_PARENT
        );
        lp.rightMargin = hasRightBorder ? gridGap : 0;
        lp.bottomMargin = hasBottomBorder ? gridGap : 0;
        tv.setLayoutParams(lp);
        tv.setBackgroundColor(bgColor);
        tv.setPadding(padH, padV, padH, padV);
        tv.setMinWidth(minW);
        tv.setMaxWidth(maxW);
        tv.setGravity(horizontalGravity | Gravity.CENTER_VERTICAL);
        tv.setTextColor(isHeader ? COLOR_TEXT_HEADING : COLOR_TEXT_PRIMARY);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, isHeader ? 13.5f : 13.5f);
        tv.setLineSpacing(0f, 1.18f);
        if (isHeader) {
            tv.setTypeface(Typeface.DEFAULT_BOLD);
        }
        tv.setLinkTextColor(accentColor);
        tv.setTextIsSelectable(true);

        // 支持单元格内 <br> / <br/> 换行
        String cleaned = rawCell == null ? "" : rawCell.replaceAll("(?i)<br\\s*/?>", "\n");
        SpannableStringBuilder sb = new SpannableStringBuilder();
        String[] cellLines = cleaned.split("\n", -1);
        for (int i = 0; i < cellLines.length; i++) {
            if (i > 0) sb.append('\n');
            appendInlineMarkdown(sb, cellLines[i], accentColor);
        }
        tv.setText(sb, TextView.BufferType.SPANNABLE);
        attachUrlTapHandler(tv);
        return tv;
    }

    private static String buildTsvTable(List<String> headers, List<List<String>> rows, int colCount) {
        StringBuilder sb = new StringBuilder();
        for (int c = 0; c < colCount; c++) {
            if (c > 0) sb.append('\t');
            sb.append(stripInlineSyntax(c < headers.size() ? headers.get(c) : ""));
        }
        for (List<String> row : rows) {
            sb.append('\n');
            for (int c = 0; c < colCount; c++) {
                if (c > 0) sb.append('\t');
                sb.append(stripInlineSyntax(c < row.size() ? row.get(c) : ""));
            }
        }
        return sb.toString();
    }

    private static String stripInlineSyntax(String text) {
        if (text == null || text.isEmpty()) return "";
        SpannableStringBuilder sb = new SpannableStringBuilder();
        appendInlineMarkdown(sb, text.replaceAll("(?i)<br\\s*/?>", " "), COLOR_TEXT_PRIMARY);
        return sb.toString();
    }

    private static void addCodeBlockView(
            LinearLayout container,
            String lang,
            String codeText,
            int accentColor,
            float d
    ) {
        Context ctx = container.getContext();

        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
        );
        cardLp.topMargin = dp(d, container.getChildCount() > 0 ? 8 : 2);
        cardLp.bottomMargin = dp(d, 4);
        card.setLayoutParams(cardLp);

        GradientDrawable bg = new GradientDrawable();
        bg.setColor(COLOR_CODE_BG);
        bg.setCornerRadius(dp(d, 8));
        bg.setStroke(dp(d, 1), COLOR_CODE_BORDER);
        card.setBackground(bg);
        card.setClipToOutline(true);

        // 代码头部（语言 + 复制）
        LinearLayout header = new LinearLayout(ctx);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setBackgroundColor(COLOR_CODE_HEADER_BG);
        header.setPadding(dp(d, 10), dp(d, 5), dp(d, 8), dp(d, 5));

        TextView tvLang = new TextView(ctx);
        tvLang.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        tvLang.setText(lang == null || lang.isEmpty() ? "代码" : lang);
        tvLang.setTextColor(COLOR_TEXT_SECONDARY);
        tvLang.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        tvLang.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        header.addView(tvLang);

        TextView btnCopy = new TextView(ctx);
        btnCopy.setText("📋 复制代码");
        btnCopy.setTextColor(accentColor);
        btnCopy.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        btnCopy.setPadding(dp(d, 6), dp(d, 2), dp(d, 6), dp(d, 2));
        btnCopy.setOnClickListener(v -> copyToClipboard(ctx, "code_block", codeText, "代码已复制"));
        header.addView(btnCopy);
        card.addView(header);

        // 横向滚动代码正文
        SmartHorizontalScrollView hsv = new SmartHorizontalScrollView(ctx);
        hsv.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
        ));
        hsv.setHorizontalScrollBarEnabled(true);
        hsv.setFillViewport(true);

        TextView tvCode = new TextView(ctx);
        tvCode.setLayoutParams(new HorizontalScrollView.LayoutParams(
                HorizontalScrollView.LayoutParams.WRAP_CONTENT,
                HorizontalScrollView.LayoutParams.WRAP_CONTENT
        ));
        tvCode.setPadding(dp(d, 10), dp(d, 8), dp(d, 10), dp(d, 8));
        tvCode.setTypeface(Typeface.MONOSPACE);
        tvCode.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        tvCode.setTextColor(COLOR_CODE_TEXT);
        tvCode.setLineSpacing(0f, 1.25f);
        tvCode.setTextIsSelectable(true);
        tvCode.setText(codeText);

        hsv.addView(tvCode);
        card.addView(hsv);
        container.addView(card);
    }

    private static void addBlockquoteView(
            LinearLayout container,
            List<String> quoteLines,
            int accentColor,
            float d
    ) {
        if (quoteLines.isEmpty()) return;
        Context ctx = container.getContext();

        int barColor = accentColor;
        int bgColor = 0xFFF8FAFC;
        String alertTitle = null;

        String first = quoteLines.get(0).trim();
        if (first.equalsIgnoreCase("[!NOTE]")) {
            barColor = 0xFF2563EB;
            bgColor = 0xFFEFF6FF;
            alertTitle = "ℹ 提示";
            quoteLines = quoteLines.subList(1, quoteLines.size());
        } else if (first.equalsIgnoreCase("[!TIP]")) {
            barColor = 0xFF16A34A;
            bgColor = 0xFFF0FDF4;
            alertTitle = "💡 建议";
            quoteLines = quoteLines.subList(1, quoteLines.size());
        } else if (first.equalsIgnoreCase("[!IMPORTANT]")) {
            barColor = 0xFF7C3AED;
            bgColor = 0xFFF5F3FF;
            alertTitle = "📌 重要";
            quoteLines = quoteLines.subList(1, quoteLines.size());
        } else if (first.equalsIgnoreCase("[!WARNING]")) {
            barColor = 0xFFD97706;
            bgColor = 0xFFFFFBEB;
            alertTitle = "⚠ 注意";
            quoteLines = quoteLines.subList(1, quoteLines.size());
        } else if (first.equalsIgnoreCase("[!CAUTION]")) {
            barColor = 0xFFDC2626;
            bgColor = 0xFFFEF2F2;
            alertTitle = "⛔ 警告";
            quoteLines = quoteLines.subList(1, quoteLines.size());
        }

        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams boxLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
        );
        boxLp.topMargin = dp(d, container.getChildCount() > 0 ? 8 : 2);
        boxLp.bottomMargin = dp(d, 4);
        box.setLayoutParams(boxLp);

        GradientDrawable boxBg = new GradientDrawable();
        boxBg.setColor(bgColor);
        boxBg.setCornerRadius(dp(d, 6));
        box.setBackground(boxBg);
        box.setClipToOutline(true);

        View bar = new View(ctx);
        bar.setLayoutParams(new LinearLayout.LayoutParams(dp(d, 3), LinearLayout.LayoutParams.MATCH_PARENT));
        bar.setBackgroundColor(barColor);
        box.addView(bar);

        SpannableStringBuilder sb = new SpannableStringBuilder();
        if (alertTitle != null) {
            sb.append(alertTitle);
            sb.setSpan(new StyleSpan(Typeface.BOLD), 0, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            sb.setSpan(new ForegroundColorSpan(barColor), 0, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            if (!quoteLines.isEmpty()) sb.append('\n');
        }
        boolean firstBody = true;
        for (String ql : quoteLines) {
            if (!firstBody) sb.append('\n');
            firstBody = false;
            appendMarkdownLine(sb, ql, accentColor, d);
        }

        TextView tv = new TextView(ctx);
        LinearLayout.LayoutParams tvLp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
        );
        tv.setLayoutParams(tvLp);
        tv.setPadding(dp(d, 10), dp(d, 8), dp(d, 10), dp(d, 8));
        tv.setTextColor(0xFF374151);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        tv.setLineSpacing(0f, 1.22f);
        tv.setLinkTextColor(accentColor);
        tv.setTextIsSelectable(true);
        tv.setText(sb, TextView.BufferType.SPANNABLE);
        attachUrlTapHandler(tv);

        box.addView(tv);
        container.addView(box);
    }

    private static void addDividerView(LinearLayout container, float d) {
        View line = new View(container.getContext());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(d, 1)
        );
        lp.topMargin = dp(d, 8);
        lp.bottomMargin = dp(d, 8);
        line.setLayoutParams(lp);
        line.setBackgroundColor(COLOR_DIVIDER);
        container.addView(line);
    }

    private static void appendInlineMarkdown(SpannableStringBuilder sb, String text, int linkColor) {
        if (text == null || text.isEmpty()) return;

        Matcher m = INLINE_TOKEN_PATTERN.matcher(text);
        int last = 0;
        while (m.find()) {
            if (m.start() > last) {
                appendPlainWithLinks(sb, text.substring(last, m.start()), linkColor);
            }

            String inlineCode = m.group(1);
            String mdLinkLabel = m.group(2);
            String mdLinkUrl = m.group(3);
            String fileLinkLabel = m.group(4);
            String fileLinkUrl = m.group(5);
            String boldItalic = m.group(6);
            String boldStar = m.group(7);
            String boldUnder = m.group(8);
            String strike = m.group(9);
            String italic = m.group(10);

            if (inlineCode != null) {
                int s = sb.length();
                sb.append(' ').append(inlineCode).append(' ');
                int e = sb.length();
                sb.setSpan(new TypefaceSpan("monospace"), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                sb.setSpan(new BackgroundColorSpan(COLOR_INLINE_CODE_BG), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                sb.setSpan(new ForegroundColorSpan(COLOR_INLINE_CODE_FG), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                sb.setSpan(new RelativeSizeSpan(0.92f), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            } else if (mdLinkUrl != null) {
                String label = mdLinkLabel != null ? mdLinkLabel.trim() : "";
                String url = normalizeWebUrl(mdLinkUrl);
                if (!url.isEmpty()) {
                    String display = label.isEmpty() ? url : label;
                    int s = sb.length();
                    sb.append(display);
                    sb.setSpan(new StyledUrlSpan(url, linkColor), s, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                } else {
                    sb.append(m.group());
                }
            } else if (fileLinkUrl != null) {
                String label = fileLinkLabel != null ? fileLinkLabel.trim() : "";
                if (label.isEmpty()) label = fileLinkUrl;
                int s = sb.length();
                sb.append("📎 ").append(label);
                int e = sb.length();
                sb.setSpan(new ForegroundColorSpan(linkColor), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                sb.setSpan(new StyleSpan(Typeface.BOLD), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            } else if (boldItalic != null) {
                int s = sb.length();
                appendInlineMarkdown(sb, boldItalic, linkColor);
                sb.setSpan(new StyleSpan(Typeface.BOLD_ITALIC), s, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            } else if (boldStar != null || boldUnder != null) {
                String content = boldStar != null ? boldStar : boldUnder;
                int s = sb.length();
                appendInlineMarkdown(sb, content, linkColor);
                sb.setSpan(new StyleSpan(Typeface.BOLD), s, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            } else if (strike != null) {
                int s = sb.length();
                appendInlineMarkdown(sb, strike, linkColor);
                int e = sb.length();
                sb.setSpan(new StrikethroughSpan(), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                sb.setSpan(new ForegroundColorSpan(COLOR_TEXT_SECONDARY), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            } else if (italic != null) {
                int s = sb.length();
                appendInlineMarkdown(sb, italic, linkColor);
                sb.setSpan(new StyleSpan(Typeface.ITALIC), s, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }

            last = m.end();
        }

        if (last < text.length()) {
            appendPlainWithLinks(sb, text.substring(last), linkColor);
        }
    }

    private static void appendPlainWithLinks(SpannableStringBuilder sb, String segment, int linkColor) {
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
            sb.setSpan(new StyledUrlSpan(normalizeWebUrl(cleaned), linkColor),
                    spanStart, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            last = cleanEnd;
        }
        if (last < segment.length()) {
            sb.append(segment, last, segment.length());
        }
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

    private static void copyToClipboard(Context ctx, String label, String text, String toastMsg) {
        if (text == null || text.isEmpty()) return;
        ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText(label, text));
            Toast.makeText(ctx, toastMsg, Toast.LENGTH_SHORT).show();
        }
    }

    private static URLSpan findUrlSpanAtTouch(TextView tv, float touchX, float touchY) {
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

    private static void attachUrlTapHandler(TextView tv) {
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

    private static int dp(float density, float dp) {
        return Math.round(dp * density);
    }

    private static final class StyledUrlSpan extends URLSpan {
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

    /**
     * 智能横向滚动视图：
     * 检测到横向拖动且内容确实可左右滑动时，阻止外层 RecyclerView / DrawerLayout 拦截手势；
     * 纵向滑动时立即放行给外层列表，保证上下滚动丝滑不卡顿。
     */
    private static final class SmartHorizontalScrollView extends HorizontalScrollView {
        private float downX;
        private float downY;
        private final int touchSlop;

        SmartHorizontalScrollView(Context context) {
            super(context);
            touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        }

        @Override
        public boolean onInterceptTouchEvent(MotionEvent ev) {
            handleGestureDirection(ev);
            return super.onInterceptTouchEvent(ev);
        }

        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            handleGestureDirection(ev);
            return super.onTouchEvent(ev);
        }

        private void handleGestureDirection(MotionEvent ev) {
            int action = ev.getActionMasked();
            ViewParent parent = getParent();
            if (parent == null) return;

            if (action == MotionEvent.ACTION_DOWN) {
                downX = ev.getX();
                downY = ev.getY();
            } else if (action == MotionEvent.ACTION_MOVE) {
                float dx = Math.abs(ev.getX() - downX);
                float dy = Math.abs(ev.getY() - downY);
                if (dx > touchSlop && dx > dy) {
                    boolean canScroll = canScrollHorizontally(-1) || canScrollHorizontally(1);
                    if (canScroll) {
                        parent.requestDisallowInterceptTouchEvent(true);
                    }
                } else if (dy > touchSlop && dy > dx) {
                    parent.requestDisallowInterceptTouchEvent(false);
                }
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                parent.requestDisallowInterceptTouchEvent(false);
            }
        }
    }
}
