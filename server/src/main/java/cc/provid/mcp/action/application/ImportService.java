package cc.provid.mcp.action.application;

import cc.provid.mcp.platform.Crypto;
import cc.provid.mcp.platform.Problem;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVRecord;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import cc.provid.mcp.platform.Caller;
import java.io.ByteArrayInputStream;

import java.io.InputStreamReader;
import java.io.Reader;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Excel / CSV template validation, preview and commit into the platform state store. */
@Service
public class ImportService {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final Duration cacheTtl;
    private final org.springframework.transaction.support.TransactionTemplate tx;
    private final Map<String, CachedPreview> cache = new ConcurrentHashMap<>();

    public ImportService(JdbcTemplate jdbc, ObjectMapper json, org.springframework.transaction.support.TransactionTemplate tx,
                         @Value("${provid-mcp.import-cache-minutes:30}") long cacheMinutes) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.json = json;
        this.cacheTtl = Duration.ofMinutes(cacheMinutes <= 0 ? 30 : cacheMinutes);
    }

    private record CachedPreview(String owner, String templateId, String templateName, String fileName,
                                 int totalRows, List<Map<String, Object>> validRows, List<Integer> lineNumbers,
                                 List<Map<String, Object>> errors, Instant createdAt) {}

    private static String now() {
        return Instant.now().truncatedTo(ChronoUnit.SECONDS).toString();
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o);
    }

    public List<Map<String, Object>> listTemplates() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : jdbc.queryForList("SELECT * FROM import_templates ORDER BY created_at DESC")) {
            out.add(templateView(r));
        }
        return out;
    }

    private Map<String, Object> templateView(Map<String, Object> r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", r.get("id"));
        m.put("name", r.get("name"));
        m.put("description", r.get("description"));
        m.put("columns", parseList(str(r.get("columns_json"))));
        m.put("createdAt", r.get("created_at"));
        return m;
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> createTemplate(Map<String, Object> body) {
        String name = str(body.get("name")).trim();
        if (name.length() < 2 || name.length() > 60) throw new Problem(400, "BAD_NAME", "模板名称需为 2–60 个字符");
        Object rawColumns = body.get("columns");
        if (!(rawColumns instanceof List<?> list) || list.isEmpty()) {
            throw new Problem(400, "BAD_COLUMNS", "至少定义一列");
        }
        List<Map<String, Object>> columns = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> col)) continue;
            String colName = str(col.get("name")).trim();
            if (colName.isBlank()) throw new Problem(400, "BAD_COLUMNS", "列名不能为空");
            if (!seen.add(colName.toLowerCase(Locale.ROOT))) throw new Problem(400, "BAD_COLUMNS", "列名重复: " + colName);
            String type = str(col.get("type")).trim();
            if (!List.of("string", "number", "date").contains(type)) type = "string";
            Map<String, Object> c = new LinkedHashMap<>();
            c.put("name", colName);
            c.put("label", str(col.get("label")).trim().isBlank() ? colName : str(col.get("label")).trim());
            c.put("required", Boolean.parseBoolean(String.valueOf(col.get("required"))));
            c.put("type", type);
            columns.add(c);
        }
        if (columns.isEmpty()) throw new Problem(400, "BAD_COLUMNS", "至少定义一列");
        String id = "tpl_" + Crypto.randomToken(5).replace("-", "").replace("_", "").toLowerCase();
        String created = now();
        jdbc.update("INSERT INTO import_templates (id, name, description, columns_json, created_at) VALUES (?,?,?,?,?)",
                id, name, str(body.get("description")).trim(), writeJson(columns), created);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", id);
        out.put("name", name);
        out.put("description", str(body.get("description")).trim());
        out.put("columns", columns);
        out.put("createdAt", created);
        return out;
    }

    public Map<String, Object> seedTemplates(JsonNode arr) {
        if (arr == null || !arr.isArray()) return Map.of("seeded", 0);
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM import_templates", Integer.class);
        if (count != null && count > 0) return Map.of("seeded", 0);
        int n = 0;
        for (JsonNode t : arr) {
            String id = t.path("id").asText("tpl_" + Crypto.randomToken(4));
            jdbc.update("INSERT INTO import_templates (id, name, description, columns_json, created_at) VALUES (?,?,?,?,?)",
                    id, t.path("name").asText(), t.path("description").asText(""),
                    writeJson(t.has("columns") ? t.get("columns") : List.of()), t.path("createdAt").asText(now()));
            n++;
        }
        return Map.of("seeded", n);
    }

    private Map<String, Object> requireTemplate(String id) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT * FROM import_templates WHERE id = ?", id);
        if (rows.isEmpty()) throw new Problem(404, "TEMPLATE_NOT_FOUND", "导入模板不存在: " + id);
        return templateView(rows.get(0));
    }

    private static String owner(Caller caller) {
        return caller.subject()+"|"+caller.keyId();
    }

    public Map<String,Object> templates(Caller caller) {
        if (!caller.canAnyImport("preview")) throw new Problem(403,"IMPORT_DENIED","未授权此导入操作");
        return Map.of("templates", listTemplates().stream()
                .filter(t -> caller.canImport(String.valueOf(t.get("id")), "preview")).toList());
    }

    public Map<String,Object> preview(Caller caller, String templateId, Map<String,Object> descriptor, AttachmentReader attachments) {
        caller.requireImport(templateId, "preview");
        Map<String,Object> template = requireTemplate(templateId);
        var file = attachments.read(descriptor);
        if (file.bytes().length==0) throw new Problem(400,"EMPTY_FILE");
        String fileName = file.name();
        String lower = fileName.toLowerCase(Locale.ROOT);
        List<String> headers;
        List<Map<String, String>> rawRows;
        var lines = new ArrayList<Integer>();
        var validLines = new ArrayList<Integer>();
        cache.entrySet().removeIf(e -> e.getValue().createdAt().plus(cacheTtl).isBefore(Instant.now()));
        if (cache.size()>=32) throw new Problem(429,"PREVIEW_CACHE_FULL");
        try {
            if (lower.endsWith(".csv")) {
                byte[] bytes = file.bytes();
                int offset = bytes.length >= 3 && bytes[0]==(byte)0xef && bytes[1]==(byte)0xbb && bytes[2]==(byte)0xbf ? 3 : 0;
                try (Reader reader = new InputStreamReader(new ByteArrayInputStream(bytes,offset,bytes.length-offset), StandardCharsets.UTF_8);
                     CSVParser parser = CSVFormat.DEFAULT.builder()
                             .setHeader().setSkipHeaderRecord(true).setTrim(true).build()
                             .parse(reader)) {
                    headers = new ArrayList<>(parser.getHeaderNames());
                    rawRows = new ArrayList<>();
                    for (CSVRecord rec : parser) {
                        if (lines.size() >= 50000) throw new Problem(413,"TOO_MANY_ROWS");
                        if (rec.size()!=headers.size()) throw new Problem(400,"COLUMN_COUNT_MISMATCH");
                        Map<String, String> row = new LinkedHashMap<>();
                        boolean any = false;
                        for (String h : headers) {
                            String v = rec.isSet(h) ? rec.get(h).trim() : "";
                            if (!v.isEmpty()) any = true;
                            row.put(h, v);
                        }
                        if (any) {
                            lines.add(Math.toIntExact(parser.getCurrentLineNumber()));
                            rawRows.add(row);
                        }
                    }
                }
            } else if (lower.endsWith(".xlsx") || lower.endsWith(".xls")) {
                try (Workbook wb = WorkbookFactory.create(new ByteArrayInputStream(file.bytes()))) {
                    Sheet sheet = wb.getSheetAt(0);
                    DataFormatter formatter = new DataFormatter();
                    Row headerRow = sheet.getRow(sheet.getFirstRowNum());
                    if (headerRow == null) throw new Problem(400, "EMPTY_FILE", "工作表为空");
                    headers = new ArrayList<>();
                    int lastCell = headerRow.getLastCellNum();
                    for (int i = 0; i < lastCell; i++) {
                        Cell cell = headerRow.getCell(i);
                        String h = cell == null ? "" : formatter.formatCellValue(cell).trim();
                        headers.add(h);
                    }
                    rawRows = new ArrayList<>();
                    for (int r = sheet.getFirstRowNum() + 1; r <= sheet.getLastRowNum(); r++) {
                        Row rowObj = sheet.getRow(r);
                        if (rowObj == null) continue;
                        Map<String, String> row = new LinkedHashMap<>();
                        boolean any = false;
                        for (int i = 0; i < headers.size(); i++) {
                            Cell cell = rowObj.getCell(i);
                            String v = cell == null ? "" : formatter.formatCellValue(cell).trim();
                            if (!v.isEmpty()) any = true;
                            row.put(headers.get(i), v);
                        }
                        if (any) {
                            if (lines.size()>=50000) throw new Problem(413,"TOO_MANY_ROWS");
                            lines.add(r+1);
                            rawRows.add(row);
                        }
                    }
                }
            } else {
                throw new Problem(400, "UNSUPPORTED_FILE", "仅支持 .csv、.xlsx、.xls 文件");
            }
        } catch (Problem p) {
            throw p;
        } catch (Exception e) {
            throw new Problem(400, "FILE_PARSE_ERROR", "无法解析附件，请检查文件格式");
        }

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> columns = (List<Map<String, Object>>) template.get("columns");
        Map<String, String> headerLookup = new LinkedHashMap<>();
        for (String h : headers) {
            if (h.isBlank() || headerLookup.put(h.toLowerCase(Locale.ROOT), h)!=null)
                throw new Problem(400,"INVALID_HEADER","表头包含空列名或重复列名");
        }
        List<String> missing = new ArrayList<>();
        for (Map<String, Object> col : columns) {
            String colName = String.valueOf(col.get("name"));
            if (!headerLookup.containsKey(colName.toLowerCase(Locale.ROOT))) {
                missing.add(colName);
            }
        }
        if (!missing.isEmpty()) {
            throw new Problem(400, "MISSING_COLUMNS", "文件缺少模板列: " + String.join("、", missing) + "（实际表头: " + String.join("、", headers) + "）");
        }

        List<Map<String, Object>> validRows = new ArrayList<>();
        List<Map<String, Object>> errors = new ArrayList<>();
        int total = 0;
        int rowNo = 1; // header is row 1 in spreadsheets
        for (Map<String, String> raw : rawRows) {
            rowNo=lines.get(total++);
            Map<String, Object> mapped = new LinkedHashMap<>();
            boolean rowOk = true;
            for (Map<String, Object> col : columns) {
                String colName = String.valueOf(col.get("name"));
                String actualHeader = headerLookup.get(colName.toLowerCase(Locale.ROOT));
                String value = raw.getOrDefault(actualHeader, "");
                boolean required = Boolean.parseBoolean(String.valueOf(col.get("required")));
                String type = String.valueOf(col.get("type"));
                if (required && value.isBlank()) {
                    errors.add(error(rowNo, colName, "必填列为空", value));
                    rowOk = false;
                    continue;
                }
                if (value.isBlank()) {
                    mapped.put(colName, null);
                    continue;
                }
                if ("number".equals(type)) {
                    try {
                        mapped.put(colName, new BigDecimal(value));
                    } catch (Exception e) {
                        errors.add(error(rowNo, colName, "需要数字格式", value));
                        rowOk = false;
                    }
                } else if ("date".equals(type)) {
                    try {
                        LocalDate.parse(value, DateTimeFormatter.ISO_LOCAL_DATE);
                        mapped.put(colName, value);
                    } catch (Exception e) {
                        errors.add(error(rowNo, colName, "日期格式应为 yyyy-MM-dd", value));
                        rowOk = false;
                    }
                } else {
                    mapped.put(colName, value);
                }
            }
            if (rowOk) { validRows.add(mapped); validLines.add(rowNo); }
        }

        String previewId = "prev_" + UUID.randomUUID().toString().replace("-", "");
        cache.put(previewId, new CachedPreview(owner(caller), templateId, str(template.get("name")), fileName,
                total, validRows, validLines, errors, Instant.now()));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("previewId", previewId);
        out.put("expiresIn",cacheTtl.toSeconds());
        out.put("hint","仅导入有效行。请先告知用户有效行和错误行数，获得明确确认后再提交。");
        out.put("fileName", fileName);
        out.put("templateId", templateId);
        out.put("templateName", template.get("name"));
        out.put("columns", columns);
        out.put("headers", headers);
        out.put("totalRows", total);
        out.put("validRows", validRows.size());
        out.put("errorRows", total - validRows.size());
        out.put("errors", errors.subList(0, Math.min(200, errors.size())));
        out.put("previewRows", validRows.subList(0, Math.min(50, validRows.size())));
        return out;
    }

    private Map<String, Object> error(int row, String column, String message, String value) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("row", row);
        m.put("column", column);
        m.put("message", message);
        m.put("value", value);
        return m;
    }

    public synchronized Map<String, Object> commit(Caller caller, String previewId) {
        var jobs = jdbc.queryForList("SELECT j.* FROM import_jobs j JOIN import_claims c ON c.job_id=j.id JOIN import_owners o ON o.job_id=j.id WHERE c.preview_id=? AND o.owner=?",previewId,owner(caller));
        if (!jobs.isEmpty()) {
            if (!caller.canImport(str(jobs.getFirst().get("template_id")), "commit"))
                throw new Problem(403,"IMPORT_DENIED","未授权此导入操作");
            return receipt(jobs.getFirst());
        }
        cache.entrySet().removeIf(e -> e.getValue().createdAt().plus(cacheTtl).isBefore(Instant.now()));
        CachedPreview entry = previewId == null ? null : cache.get(previewId);
        if (entry == null || !entry.owner().equals(owner(caller))) throw new Problem(410, "PREVIEW_EXPIRED", "预览已过期或不存在，请重新上传文件");
        if (!caller.canImport(entry.templateId(), "commit")) throw new Problem(403,"IMPORT_DENIED","未授权此导入操作");
        if (entry.validRows().isEmpty()) throw new Problem(400, "NO_VALID_ROWS", "没有可导入的有效数据");
        String jobId = "job_" + Crypto.randomToken(5).replace("-", "").replace("_", "").toLowerCase();
        var result = tx.execute(t -> persist(previewId,entry,jobId));
        cache.remove(previewId);
        return result;
    }

    private Map<String,Object> persist(String previewId,CachedPreview entry,String jobId) {
        jdbc.update("INSERT INTO import_owners(job_id,owner) VALUES(?,?)", jobId,entry.owner());
        jdbc.update("INSERT INTO import_claims(preview_id,job_id) VALUES(?,?)",previewId,jobId);
        String created = now();
        jdbc.update(
                "INSERT INTO import_jobs (id, template_id, template_name, file_name, status, total_rows, valid_rows, error_rows, errors_json, created_at) VALUES (?,?,?,?,?,?,?,?,?,?)",
                jobId, entry.templateId(), entry.templateName(), entry.fileName(), "COMPLETED",
                entry.totalRows(), entry.validRows().size(), entry.totalRows() - entry.validRows().size(),
                writeJson(entry.errors()), created);
        List<Object[]> batch = new ArrayList<>();
        for (Map<String, Object> row : entry.validRows()) {
            int rowNo = entry.lineNumbers().get(batch.size());
            batch.add(new Object[]{"row_" + UUID.randomUUID().toString().replace("-", ""), jobId, rowNo, writeJson(row)});
        }
        jdbc.batchUpdate("INSERT INTO import_rows (id, job_id, row_no, row_json) VALUES (?,?,?,?)", batch);
        return receipt(jdbc.queryForMap("SELECT * FROM import_jobs WHERE id = ?", jobId));
    }

    private Map<String,Object> receipt(Map<String,Object> row) {
        var job = jobView(row);
        job.put("jobId",job.get("id"));
        return job;
    }

    public Map<String,Object> status(Caller caller, String jobId) {
        var jobs = jdbc.queryForList("SELECT j.* FROM import_jobs j JOIN import_owners o ON j.id=o.job_id WHERE j.id=? AND o.owner=?",
                jobId,owner(caller));
        if (jobs.size()!=1) throw new Problem(404,"JOB_NOT_FOUND");
        String templateId = str(jobs.getFirst().get("template_id"));
        if (!caller.canImport(templateId, "preview") && !caller.canImport(templateId, "commit"))
            throw new Problem(403,"IMPORT_DENIED","未授权此导入操作");
        return receipt(jobs.getFirst());
    }

    public List<Map<String, Object>> listJobs() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : jdbc.queryForList("""
                SELECT j.id, j.template_id, j.template_name, j.file_name, j.status, j.total_rows,
                    j.valid_rows, j.error_rows, j.created_at, o.owner
                FROM import_jobs j LEFT JOIN import_owners o ON o.job_id=j.id ORDER BY j.created_at DESC
                """)) {
            var job = jobView(r);
            if (r.get("owner") instanceof String owner) job.put("subject",owner.substring(0,owner.indexOf('|')));
            out.add(job);
        }
        return out;
    }

    private Map<String, Object> jobView(Map<String, Object> r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", r.get("id"));
        m.put("templateId", r.get("template_id"));
        m.put("templateName", r.get("template_name"));
        m.put("fileName", r.get("file_name"));
        m.put("status", r.get("status"));
        m.put("totalRows", r.get("total_rows"));
        m.put("validRows", r.get("valid_rows"));
        m.put("errorRows", r.get("error_rows"));

        m.put("createdAt", r.get("created_at"));
        return m;
    }

    private List<?> parseList(String s) {
        if (s == null || s.isBlank()) return List.of();
        try {
            return json.readValue(s, new TypeReference<List<Object>>() {});
        } catch (Exception e) {
            return List.of();
        }
    }

    private String writeJson(Object o) {
        try {
            return json.writeValueAsString(o);
        } catch (Exception e) {
            throw new Problem(500, "JSON_ERROR", e.getMessage());
        }
    }
}
