package com.fitmatch.controller;

import com.fitmatch.common.enums.ErrorCode;
import com.fitmatch.common.response.ApiResponse;
import com.fitmatch.dto.FileUploadResponse;
import com.fitmatch.exception.BusinessException;
import com.fitmatch.service.StorageService;
import com.fitmatch.service.support.PrivateDocumentAccess;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.userdetails.UserDetails;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.Set;
import java.util.UUID;

@RestController
@RequestMapping("/api/files")
@RequiredArgsConstructor
@Tag(name = "C. Files", description = "Upload & truy xuất file (avatar, tài liệu, chứng chỉ)")
public class FileController {

    private static final Set<String> ALLOWED_FOLDERS = Set.of("avatars", "documents", "certifications");

    /** Whitelist MIME (ảnh + PDF) — chặn upload HTML/script/executable. */
    private static final Set<String> ALLOWED_CONTENT_TYPES = Set.of(
            "image/jpeg", "image/png", "image/gif", "image/webp", "application/pdf");

    /** Kích thước tối đa 10MB (khớp cấu hình multipart của Spring). */
    private static final long MAX_FILE_SIZE_BYTES = 10L * 1024 * 1024;

    private final StorageService storageService;
    private final PrivateDocumentAccess privateDocuments;
    private final com.fitmatch.service.support.ImageFileValidator imageValidator;
    @org.springframework.beans.factory.annotation.Value("${app.base-url:http://localhost:8080}")
    private String baseUrl;

    @Operation(
            summary = "Upload file",
            description = "Actor: **Authenticated user**. Upload file lên storage, trả về URL để dùng cho các API khác. "
                    + "Folder hợp lệ: `avatars`, `documents`, `certifications`.")
    @SecurityRequirement(name = "bearerAuth")
    @PostMapping(value = "/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<ApiResponse<FileUploadResponse>> upload(
            @RequestPart("file") MultipartFile file,
            @RequestParam(defaultValue = "documents") String folder,
            @AuthenticationPrincipal UserDetails uploader) {
        if (file.isEmpty()) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "File must not be empty");
        }
        if (!ALLOWED_FOLDERS.contains(folder)) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR,
                    "Invalid folder. Allowed: " + ALLOWED_FOLDERS);
        }
        if (file.getSize() > MAX_FILE_SIZE_BYTES) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR,
                    "File exceeds the 10MB size limit");
        }
        if (file.getContentType() == null || !ALLOWED_CONTENT_TYPES.contains(file.getContentType())) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR,
                    "Unsupported file type. Allowed: JPEG, PNG, GIF, WEBP, PDF");
        }
        byte[] head;
        try (var input = file.getInputStream()) {
            head = input.readNBytes(16);
        } catch (java.io.IOException e) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "Could not read the file");
        }
        String actualType = head.length >= 5 && head[0] == '%' && head[1] == 'P'
                && head[2] == 'D' && head[3] == 'F' && head[4] == '-'
                ? "application/pdf" : imageValidator.detectMimeType(head);
        if (actualType == null || !actualType.equals(file.getContentType())) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "File content does not match its declared type");
        }
        String url = PrivateDocumentAccess.FOLDER.equals(folder)
                ? privateDocuments.uploadDocument(uploader.getUsername(), file)
                : uploadPublicFile(folder, file);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.success("File uploaded", new FileUploadResponse(url)));
    }

    @Operation(summary = "Download an uploaded file",
            description = "Avatars and public certifications are public. Private documents require file-level access.")
    @SecurityRequirements
    @GetMapping("/{folder}/{filename}")
    public ResponseEntity<byte[]> downloadFile(
            @PathVariable String folder,
            @PathVariable String filename,
            @AuthenticationPrincipal UserDetails viewer) {
        if (!ALLOWED_FOLDERS.contains(folder) || filename.contains("/") || filename.contains("\\")
                || filename.equals(".") || filename.equals("..")) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "File not found");
        }
        boolean privateDocument = PrivateDocumentAccess.FOLDER.equals(folder);
        String contentType = privateDocument ? privateDocuments.requireDocumentAccess(filename, viewer) : null;
        byte[] data = storageService.download(folder + "/" + filename);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(contentType == null ? detectContentType(filename) : contentType))
                .header("X-Content-Type-Options", "nosniff")
                .header("Cache-Control", privateDocument ? "private, no-store" : "public, max-age=86400")
                .body(data);
    }

    private String uploadPublicFile(String folder, MultipartFile file) {
        String extension = "application/pdf".equals(file.getContentType()) ? "pdf" : imageValidator.extensionFor(file.getContentType());
        String filename = UUID.randomUUID() + "." + extension;
        storageService.upload(folder, filename, file);
        return baseUrl + "/api/files/" + folder + "/" + filename;
    }

    private String detectContentType(String filename) {
        String lower = filename.toLowerCase();
        if (lower.endsWith(".png"))  return "image/png";
        if (lower.endsWith(".gif"))  return "image/gif";
        if (lower.endsWith(".webp")) return "image/webp";
        if (lower.endsWith(".pdf"))  return "application/pdf";
        return "image/jpeg";
    }
}
