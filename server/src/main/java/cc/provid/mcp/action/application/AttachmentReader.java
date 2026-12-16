package cc.provid.mcp.action.application;

import cc.provid.mcp.platform.Problem;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.net.ssl.HttpsURLConnection;
import java.io.IOException;
import java.net.URI;
import java.util.*;
import java.util.stream.Collectors;

/** Only fetch short-lived host attachments from operator-approved HTTPS origins. */
@Component
public class AttachmentReader {
    static final int LIMIT = 10 * 1024 * 1024;
    private final Set<String> hosts;

    public AttachmentReader(@Value("${provid-mcp.file-hosts:files.oaiusercontent.com}") String hosts) {
        this.hosts = Arrays.stream(hosts.toLowerCase(Locale.ROOT).split(","))
                .map(String::trim).filter(s -> !s.isEmpty()).collect(Collectors.toSet());
    }

    public record Attachment(String name, byte[] bytes) {}

    public Attachment read(Map<String,Object> file) {
        if (!(file.get("file_id") instanceof String id) || id.isBlank()
                || !(file.get("download_url") instanceof String url) || url.length()>16384
                || !(file.getOrDefault("file_name","") instanceof String name)
                || !(file.getOrDefault("mime_type","") instanceof String type))
            throw new Problem(400,"INVALID_ATTACHMENT");
        URI uri;
        try { uri = URI.create(url); }
        catch (IllegalArgumentException e) { throw new Problem(400,"INVALID_ATTACHMENT"); }
        if (!"https".equals(uri.getScheme()) || uri.getHost()==null || uri.getUserInfo()!=null
                || uri.getFragment()!=null || (uri.getPort()!=-1 && uri.getPort()!=443)
                || !hosts.contains(uri.getHost().toLowerCase(Locale.ROOT)))
            throw new Problem(403,"FILE_HOST_DENIED","附件地址不在允许的下载域名内");
        if (name.length()>255 || name.matches("(?s).*[\\\\/\\p{Cntrl}].*"))
            throw new Problem(400,"INVALID_FILENAME");
        byte[] bytes = download(uri);
        if (name.isBlank()) {
            String ext = switch (type.split(";",2)[0]) {
                case "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" -> ".xlsx";
                case "application/vnd.ms-excel" -> ".xls";
                default -> bytes.length>=2 && bytes[0]=='P' && bytes[1]=='K' ? ".xlsx"
                        : bytes.length>=2 && bytes[0]==(byte)0xd0 && bytes[1]==(byte)0xcf ? ".xls" : ".csv";
            };
            name = "附件"+ext;
        }
        return new Attachment(name,bytes);
    }

    protected byte[] download(URI uri) {
        HttpsURLConnection connection = null;
        try {
            connection = (HttpsURLConnection)uri.toURL().openConnection();
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            connection.setConnectTimeout(5000);
            connection.setReadTimeout(10000);
            if (connection.getResponseCode()!=200) throw new IOException();
            if (connection.getContentLengthLong()>LIMIT) throw new Problem(413,"FILE_TOO_LARGE");
            try (var in=connection.getInputStream()) {
                byte[] bytes = in.readNBytes(LIMIT+1);
                if (bytes.length>LIMIT) throw new Problem(413,"FILE_TOO_LARGE");
                return bytes;
            }
        } catch (IOException e) {
            // Never echo a signed URL in a receipt or log.
            throw new Problem(400,"ATTACHMENT_UNAVAILABLE","附件不可用或已过期，请重新附加文件");
        } finally {
            if (connection!=null) connection.disconnect();
        }
    }
}
