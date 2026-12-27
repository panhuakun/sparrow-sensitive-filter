package com.sparrow.sensitivefilter.start;

import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * CSV 导出编码。
 *
 * <p><b>脱敏与输出编码是两件事</b>：本组件负责"哪些片段敏感"，而 CSV 自身的两个坑
 * （公式注入、Excel 中文乱码）必须由导出层处理，否则脱敏做对了，文件打开仍然是事故。
 *
 * <ul>
 *   <li><b>公式注入</b>：单元格以 {@code = + - @} 开头时，Excel 会当成公式执行。
 *       统一前置单引号，让它变成纯文本。</li>
 *   <li><b>UTF-8 BOM</b>：没有 BOM，Excel 打开中文会乱码。</li>
 * </ul>
 *
 * <p>第三列"复核标记"是给人工复核用的：识别不确定（提示词在、值定位不到）的记录会被原样导出，
 * 没有这一列时它们混在导出文件里没人挑得出来 —— {@code FallbackPolicy} 承诺的
 * "让导出链路能把疑似记录挑出来人工复核"在这里才真正落地。
 *
 * <p>本类在 start 模块（不参与 install / deploy）：宿主要复用导出编码需自行实现或复制。
 */
public final class CsvLogExporter {

    /** UTF-8 BOM：Excel 靠它识别 UTF-8。 */
    private static final char BOM = '\uFEFF';

    /** 会被 Excel 当成公式的起始字符。 */
    private static final String FORMULA_PREFIXES = "=+-@\t\r";

    private CsvLogExporter() {
    }

    /**
     * 一行导出记录。
     *
     * @param content 已脱敏的内容
     * @param note    复核标记；无需复核时为空串
     */
    public record Row(String content, String note) {
    }

    /**
     * 导出为 CSV 字节流（已含 BOM），不带复核标记。
     *
     * @param records 已脱敏的日志记录
     * @return CSV 字节流
     */
    public static byte[] export(List<String> records) {
        return exportRows(records.stream().map(content -> new Row(content, "")).toList());
    }

    /**
     * 导出为 CSV 字节流（已含 BOM），带复核标记列。
     *
     * @param rows 已脱敏的记录与复核标记
     * @return CSV 字节流
     */
    public static byte[] exportRows(List<Row> rows) {
        StringBuilder sb = new StringBuilder();
        sb.append(BOM);
        sb.append("序号,日志内容,复核标记\r\n");
        for (int i = 0; i < rows.size(); i++) {
            Row row = rows.get(i);
            sb.append(i + 1).append(',')
                    .append(escape(row.content())).append(',')
                    .append(escape(row.note()))
                    .append("\r\n");
        }
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    /**
     * 转义单元格内容。
     *
     * @param value 单元格内容
     * @return 转义后的内容
     */
    static String escape(String value) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        String escaped = value;
        if (FORMULA_PREFIXES.indexOf(escaped.charAt(0)) >= 0) {
            escaped = "'" + escaped;
        }
        if (escaped.indexOf('"') >= 0 || escaped.indexOf(',') >= 0
                || escaped.indexOf('\n') >= 0 || escaped.indexOf('\r') >= 0) {
            escaped = '"' + escaped.replace("\"", "\"\"") + '"';
        }
        return escaped;
    }
}
