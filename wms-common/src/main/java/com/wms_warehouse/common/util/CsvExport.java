package com.wms_warehouse.common.util;

import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/**
 * V3.2 F-11：报表统一 CSV 导出（UTF-8 BOM + CRLF + 单文件 ≤ 10000 行）。
 *
 * <p>调用方必须先用与页面相同的查询方法取 rows，再交给本工具序列化——
 * 禁止为导出另写一套 SQL 口径。超限只截断并回传 X-Export-* 响应头，由前端提示。
 */
public final class CsvExport {

    public static final int MAX_ROWS = 10000;

    private CsvExport() {
    }

    public static String escape(Object value) {
        if (value == null) {
            return "";
        }
        String s = String.valueOf(value);
        boolean needQuote = s.indexOf(',') >= 0 || s.indexOf('"') >= 0
                || s.indexOf('\n') >= 0 || s.indexOf('\r') >= 0;
        if (!needQuote) {
            return s;
        }
        return '"' + s.replace("\"", "\"\"") + '"';
    }

    /** 生成带 UTF-8 BOM 的 CSV 字节；rows 超过 {@link #MAX_ROWS} 时只输出前 10000 行。 */
    public static byte[] toCsv(List<String> headers, List<String> keys, List<Map<String, Object>> rows) {
        int limit = Math.min(rows.size(), MAX_ROWS);
        StringBuilder sb = new StringBuilder();
        sb.append('\uFEFF');
        for (int i = 0; i < headers.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(escape(headers.get(i)));
        }
        sb.append("\r\n");
        for (int r = 0; r < limit; r++) {
            Map<String, Object> row = rows.get(r);
            for (int i = 0; i < keys.size(); i++) {
                if (i > 0) sb.append(',');
                sb.append(escape(row == null ? null : row.get(keys.get(i))));
            }
            sb.append("\r\n");
        }
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    public static ResponseEntity<byte[]> response(String fileName, List<String> headers,
                                                   List<String> keys, List<Map<String, Object>> rows) {
        boolean truncated = rows.size() > MAX_ROWS;
        byte[] body = toCsv(headers, keys, rows);
        String encoded = URLEncoder.encode(fileName, StandardCharsets.UTF_8).replace("+", "%20");
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("text/csv; charset=utf-8"))
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename*=UTF-8''" + encoded)
                .header("X-Export-Total", String.valueOf(rows.size()))
                .header("X-Export-Limit", String.valueOf(MAX_ROWS))
                .header("X-Export-Truncated", String.valueOf(truncated))
                .header(HttpHeaders.ACCESS_CONTROL_EXPOSE_HEADERS,
                        "X-Export-Total, X-Export-Limit, X-Export-Truncated, Content-Disposition")
                .body(body);
    }
}
