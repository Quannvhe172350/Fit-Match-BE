package com.fitmatch.service.support;

import com.fitmatch.common.enums.ErrorCode;
import com.fitmatch.exception.BusinessException;
import com.fitmatch.service.StorageService;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class PrivateDocumentAccess {

    public static final String FOLDER = "documents";
    private static final String DOCUMENT_PATH = "/api/files/documents/";
    private final JdbcTemplate jdbc;
    private final StorageService storage;
    private final ImageFileValidator images;

    @Value("${app.base-url}")
    private String apiBaseUrl;

    @Value("${app.gcs.enabled:false}")
    private boolean gcsEnabled;

    @Value("${app.media.public-read:true}")
    private boolean publicBucket;

    public record Document(String owner, String contentType) {}

    public String uploadDocument(String username, MultipartFile file) {
        if (gcsEnabled && publicBucket) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "Private document storage is not configured");
        }
        byte[] content;
        try {
            content = file.getBytes();
        } catch (IOException e) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "Could not read the uploaded file");
        }

        boolean pdf = "application/pdf".equals(file.getContentType());
        if (pdf && !new String(content, 0, Math.min(5, content.length), StandardCharsets.US_ASCII).equals("%PDF-")) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "Invalid PDF");
        }
        String contentType = pdf ? "application/pdf" : images.validate(file);
        String filename = UUID.randomUUID() + "." + (pdf ? "pdf" : images.extensionFor(contentType));
        String key = FOLDER + "/" + filename;
        storage.put(key, content, contentType);
        try {
            int written = jdbc.update("""
                    insert into private_file_uploads(filename, owner_id, content_type)
                    select ?, id, ? from users where username = ?
                    """, filename, contentType, username);
            if (written != 1) {
                throw new BusinessException(ErrorCode.UNAUTHORIZED);
            }
        } catch (RuntimeException e) {
            storage.delete(key);
            throw e;
        }
        return DOCUMENT_PATH + filename;
    }

    public String requireDocumentAccess(String filename, UserDetails viewer) {
        if (viewer == null) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED);
        }
        Document stored = findDocument(filename);
        String username = viewer.getUsername();
        if (stored != null && username.equals(stored.owner())) {
            return stored.contentType();
        }

        String key = DOCUMENT_PATH + filename;
        String absolute = apiBaseUrl.replaceAll("/+$", "") + key;
        String bucketUrl = "https://storage.googleapis.com/" + storage.getBucketName() + "/" + FOLDER + "/" + filename;
        boolean admin = hasRole(viewer, "ROLE_ADMIN");
        boolean moderator = hasRole(viewer, "ROLE_MODERATOR");
        String uploader = stored == null ? null : stored.owner();
        boolean mayRead = matches("""
                select 1 from gym_documents d
                join gym_profiles g on g.id = d.gym_profile_id join users u on u.id = g.user_id
                where d.file_url in (?, ?, ?) and (? is null or ? = u.username)
                  and (u.username = ? or ?)
                """, key, absolute, bucketUrl, uploader, uploader, username, admin)
                || matches("""
                select 1 from pt_documents d
                join pt_profiles p on p.id = d.pt_profile_id
                join users pt on pt.id = p.user_id
                left join gym_profiles g on g.id = p.gym_profile_id left join users gym on gym.id = g.user_id
                where d.file_url in (?, ?, ?) and (? is null or ? in (pt.username, gym.username))
                  and (? in (pt.username, gym.username) or ?)
                """, key, absolute, bucketUrl, uploader, uploader, username, admin)
                || matches("""
                select 1 from pt_certifications c
                join pt_profiles p on p.id = c.pt_profile_id join users pt on pt.id = p.user_id
                join gym_profiles g on g.id = p.gym_profile_id join users gym on gym.id = g.user_id
                where c.credential_url = ? and ? in (pt.username, gym.username)
                  and ? in (pt.username, gym.username)
                """, key, uploader, username)
                || matches("""
                select 1 from dispute_evidence e
                join disputes d on d.id = e.dispute_id join tickets t on t.id = d.ticket_id
                join users c on c.id = t.customer_id join gym_profiles g on g.id = t.gym_profile_id
                join users gym on gym.id = g.user_id
                left join training_sessions s on s.id = d.session_id
                left join pt_profiles p on p.id = s.pt_profile_id left join users pt on pt.id = p.user_id
                where e.file_url in (?, ?, ?) and (? is null or e.created_by = ?)
                  and (? in (c.username, gym.username, pt.username) or ?)
                """, key, absolute, bucketUrl, uploader, uploader, username, admin || moderator)
                || matches("""
                select 1 from training_sessions s
                join tickets t on t.id = s.ticket_id join users c on c.id = t.customer_id
                join gym_profiles g on g.id = t.gym_profile_id join users gym on gym.id = g.user_id
                join pt_profiles p on p.id = s.pt_profile_id join users pt on pt.id = p.user_id
                where s.evidence_url in (?, ?, ?) and (? is null or ? = gym.username)
                  and ? in (c.username, gym.username, pt.username)
                """, key, absolute, bucketUrl, uploader, uploader, username)
                || matches("""
                select 1 from pt_leave_requests r
                join pt_profiles p on p.id = r.pt_profile_id join users pt on pt.id = p.user_id
                join gym_profiles g on g.id = r.gym_profile_id join users gym on gym.id = g.user_id
                where r.attachment_url in (?, ?, ?) and (? is null or pt.username = ?)
                  and ? in (pt.username, gym.username)
                """, key, absolute, bucketUrl, uploader, uploader, username);
        if (!mayRead) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "Document not found");
        }
        return stored == null ? null : stored.contentType();
    }

    public void requireOwnedAttachment(String username, String url) {
        if (url == null || url.isBlank()) return;
        String filename = documentFilename(url);
        Document stored = filename == null ? null : findDocument(filename);
        if (stored == null || !username.equals(stored.owner())) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "Choose a document uploaded by your account");
        }
    }

    public void requireOwnedAttendanceImage(String username, String url) {
        String filename = documentFilename(url);
        Document stored = filename == null ? null : findDocument(filename);
        if (stored == null || !username.equals(stored.owner()) || !stored.contentType().startsWith("image/")
                || !storage.exists(FOLDER + "/" + filename)) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "Upload an attendance photo with your account");
        }
    }

    public String requireOwnedCertificationFile(String username, String url) {
        String filename = url != null && url.startsWith(DOCUMENT_PATH) ? documentFilename(url) : null;
        Document stored = filename == null ? null : findDocument(filename);
        if (stored == null || !username.equals(stored.owner()) || !storage.exists(FOLDER + "/" + filename)) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "Tải lên tệp chứng chỉ từ tài khoản của bạn");
        }
        return DOCUMENT_PATH + filename;
    }

    private String documentFilename(String url) {
        if (url == null || url.isBlank()) return null;
        URI uri;
        try {
            uri = URI.create(url);
        } catch (IllegalArgumentException e) {
            return null;
        }
        String path = uri.getRawPath();
        if (path == null || uri.getRawQuery() != null || uri.getRawFragment() != null
                || uri.getRawUserInfo() != null) {
            return null;
        }
        String prefix = DOCUMENT_PATH;
        if (uri.getRawAuthority() != null || uri.isAbsolute()) {
            if ("https".equalsIgnoreCase(uri.getScheme()) && "storage.googleapis.com".equalsIgnoreCase(uri.getHost())
                    && uri.getPort() == -1) {
                prefix = "/" + storage.getBucketName() + "/" + FOLDER + "/";
            } else {
                URI base = URI.create(apiBaseUrl);
                if (uri.getScheme() == null || !uri.getScheme().equalsIgnoreCase(base.getScheme())
                        || uri.getHost() == null || !uri.getHost().equalsIgnoreCase(base.getHost())
                        || uri.getPort() != base.getPort()) return null;
            }
        }
        if (!path.startsWith(prefix)) return null;
        String filename = path.substring(prefix.length());
        return filename.matches("[A-Za-z0-9_-]+\\.[A-Za-z0-9]+") ? filename : null;
    }

    private Document findDocument(String filename) {
        List<Document> result = jdbc.query("""
                select u.username, f.content_type from private_file_uploads f
                join users u on u.id = f.owner_id where f.filename = ?
                """, (rs, row) -> new Document(rs.getString(1), rs.getString(2)), filename);
        return result.isEmpty() ? null : result.getFirst();
    }

    private boolean matches(String sql, Object... args) {
        return Boolean.TRUE.equals(jdbc.queryForObject("select exists(" + sql + ")", Boolean.class, args));
    }

    private boolean hasRole(UserDetails viewer, String role) {
        return viewer.getAuthorities().stream().anyMatch(authority -> role.equals(authority.getAuthority()));
    }
}
