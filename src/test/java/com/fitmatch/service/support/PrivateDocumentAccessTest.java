package com.fitmatch.service.support;

import com.fitmatch.common.enums.ErrorCode;
import com.fitmatch.exception.BusinessException;
import com.fitmatch.service.StorageService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.ArgumentMatchers;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.stubbing.Answer;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PrivateDocumentAccessTest {

    @Mock private JdbcTemplate jdbc;
    @Mock private StorageService storage;
    @Mock private ImageFileValidator images;
    @InjectMocks private PrivateDocumentAccess service;

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(service, "apiBaseUrl", "https://api.fitmatch.vn");
        ReflectionTestUtils.setField(service, "gcsEnabled", false);
        ReflectionTestUtils.setField(service, "publicBucket", false);
    }

    private void stubStoredDocument(String filename, String owner, String contentType) {
        List<PrivateDocumentAccess.Document> docs = owner == null
                ? List.of()
                : List.of(new PrivateDocumentAccess.Document(owner, contentType));
        when(jdbc.query(
                anyString(),
                ArgumentMatchers.<RowMapper<PrivateDocumentAccess.Document>>any(),
                eq(filename)))
                .thenReturn(docs);
    }

    @FunctionalInterface
    private interface MatchPredicate {
        boolean test(String sql, Object[] varargs);
    }

    private void stubMatches(MatchPredicate predicate) {
        Answer<Boolean> answer = inv -> {
            String sql = inv.getArgument(0, String.class);
            Object[] all = inv.getArguments();
            Object[] varargs = Arrays.copyOfRange(all, 2, all.length);
            return predicate.test(sql, varargs);
        };
        lenient().when(jdbc.queryForObject(anyString(), eq(Boolean.class), any(), any(), any()))
                .thenAnswer(answer);
        lenient().when(jdbc.queryForObject(anyString(), eq(Boolean.class), any(), any(), any(), any(), any(), any()))
                .thenAnswer(answer);
        lenient().when(jdbc.queryForObject(anyString(), eq(Boolean.class), any(), any(), any(), any(), any(), any(), any()))
                .thenAnswer(answer);
    }

    // --- uploadDocument ---

    @Test
    void uploadDocument_gcsEnabledAndPublicBucket_blocked() {
        ReflectionTestUtils.setField(service, "gcsEnabled", true);
        ReflectionTestUtils.setField(service, "publicBucket", true);
        MockMultipartFile file = new MockMultipartFile(
                "file", "doc.pdf", "application/pdf", "%PDF-1.4\n...".getBytes(StandardCharsets.US_ASCII));

        assertThatThrownBy(() -> service.uploadDocument("alice", file))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.INTERNAL_ERROR);
        verifyNoInteractions(storage, jdbc);
    }

    @Test
    void uploadDocument_pdfMagicByteCheck_rejectsNonPdfPayload() {
        MockMultipartFile fakePdf = new MockMultipartFile(
                "file", "evil.pdf", "application/pdf", "<html>script</html>".getBytes(StandardCharsets.UTF_8));

        assertThatThrownBy(() -> service.uploadDocument("alice", fakePdf))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("Invalid PDF")
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.VALIDATION_ERROR);
        verifyNoInteractions(storage, jdbc);
    }

    @Test
    void uploadDocument_validPdf_storesAndInsertsMetadata() {
        byte[] content = "%PDF-1.7\nbody".getBytes(StandardCharsets.US_ASCII);
        MockMultipartFile pdf = new MockMultipartFile("file", "cert.pdf", "application/pdf", content);
        when(jdbc.update(anyString(), any(), any(), any())).thenReturn(1);

        String path = service.uploadDocument("alice", pdf);

        assertThat(path).startsWith("/api/files/documents/").endsWith(".pdf");
        String filename = path.substring("/api/files/documents/".length());
        verify(storage).put("documents/" + filename, content, "application/pdf");
        verify(storage, never()).delete(anyString());
    }

    @Test
    void uploadDocument_dbInsertFailure_rollsBackStoredObject() {
        byte[] content = "%PDF-1.7\nbody".getBytes(StandardCharsets.US_ASCII);
        MockMultipartFile pdf = new MockMultipartFile("file", "cert.pdf", "application/pdf", content);
        when(jdbc.update(anyString(), any(), any(), any()))
                .thenThrow(new RuntimeException("DB constraint error"));

        assertThatThrownBy(() -> service.uploadDocument("alice", pdf))
                .isInstanceOf(RuntimeException.class);

        ArgumentCaptor<String> keyCaptor = ArgumentCaptor.forClass(String.class);
        verify(storage).put(keyCaptor.capture(), eq(content), eq("application/pdf"));
        verify(storage).delete(keyCaptor.getValue());
    }

    @Test
    void uploadDocument_userNotFoundInDb_rollsBackAndThrowsUnauthorized() {
        byte[] content = "%PDF-1.7\nbody".getBytes(StandardCharsets.US_ASCII);
        MockMultipartFile pdf = new MockMultipartFile("file", "cert.pdf", "application/pdf", content);
        when(jdbc.update(anyString(), any(), any(), any())).thenReturn(0);

        assertThatThrownBy(() -> service.uploadDocument("ghost", pdf))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.UNAUTHORIZED);

        ArgumentCaptor<String> keyCaptor = ArgumentCaptor.forClass(String.class);
        verify(storage).put(keyCaptor.capture(), eq(content), eq("application/pdf"));
        verify(storage).delete(keyCaptor.getValue());
    }

    // --- documentFilename & ownership validation ---

    @Test
    void requireOwnedAttachment_rejectsTraversalQueryFragmentAndExternalHost() {
        List<String> invalidUrls = List.of(
                "/api/files/documents/../secret.pdf",
                "/api/files/documents/./secret.pdf",
                "/api/files/documents/abc.pdf?download=1",
                "/api/files/documents/abc.pdf#fragment",
                "https://evil.example.com/api/files/documents/abc.pdf"
        );

        for (String url : invalidUrls) {
            assertThatThrownBy(() -> service.requireOwnedAttachment("alice", url))
                    .isInstanceOf(BusinessException.class)
                    .extracting(e -> ((BusinessException) e).getErrorCode())
                    .isEqualTo(ErrorCode.FORBIDDEN);
        }
        verifyNoInteractions(jdbc);
    }

    @Test
    void requireOwnedAttachment_rejectsNonOwner_andAllowsOwner() {
        stubStoredDocument("doc-1.pdf", "bob", "application/pdf");

        assertThatThrownBy(() -> service.requireOwnedAttachment("alice", "/api/files/documents/doc-1.pdf"))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.FORBIDDEN);

        service.requireOwnedAttachment("bob", "https://api.fitmatch.vn/api/files/documents/doc-1.pdf");
    }

    @Test
    void requireOwnedAttendanceImage_rejectsNonImageMissingBlobAndNonOwner() {
        // Non-image content type
        stubStoredDocument("doc-1.pdf", "alice", "application/pdf");
        assertThatThrownBy(() -> service.requireOwnedAttendanceImage("alice", "/api/files/documents/doc-1.pdf"))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.VALIDATION_ERROR);

        // Missing storage blob
        stubStoredDocument("img-1.png", "alice", "image/png");
        when(storage.exists("documents/img-1.png")).thenReturn(false);
        assertThatThrownBy(() -> service.requireOwnedAttendanceImage("alice", "/api/files/documents/img-1.png"))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.VALIDATION_ERROR);

        // Non-owner
        assertThatThrownBy(() -> service.requireOwnedAttendanceImage("bob", "/api/files/documents/img-1.png"))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.VALIDATION_ERROR);

        // Valid GCS bucket URL with existing image owned by alice
        when(storage.getBucketName()).thenReturn("fitmatch-private");
        when(storage.exists("documents/img-1.png")).thenReturn(true);
        service.requireOwnedAttendanceImage("alice", "https://storage.googleapis.com/fitmatch-private/documents/img-1.png");
    }

    @Test
    void requireOwnedCertificationFile_requiresRelativePathOwnerAndExistingBlob() {
        // Rejects external/absolute URL even if host matches apiBaseUrl
        assertThatThrownBy(() -> service.requireOwnedCertificationFile(
                "alice", "https://api.fitmatch.vn/api/files/documents/cert-1.pdf"))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.VALIDATION_ERROR);

        // Rejects missing blob
        stubStoredDocument("cert-1.pdf", "alice", "application/pdf");
        when(storage.exists("documents/cert-1.pdf")).thenReturn(false);
        assertThatThrownBy(() -> service.requireOwnedCertificationFile("alice", "/api/files/documents/cert-1.pdf"))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.VALIDATION_ERROR);

        // Valid
        when(storage.exists("documents/cert-1.pdf")).thenReturn(true);
        String normalized = service.requireOwnedCertificationFile("alice", "/api/files/documents/cert-1.pdf");
        assertThat(normalized).isEqualTo("/api/files/documents/cert-1.pdf");
    }

    // --- requireDocumentAccess ---

    @Test
    void requireDocumentAccess_nullViewer_throwsUnauthorized401() {
        assertThatThrownBy(() -> service.requireDocumentAccess("doc-1.pdf", null))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.UNAUTHORIZED);
    }

    @Test
    void requireDocumentAccess_ownerRead_returnsContentTypeDirectly() {
        stubStoredDocument("doc-1.pdf", "alice", "application/pdf");
        UserDetails owner = User.withUsername("alice").password("x").authorities("ROLE_CUSTOMER").build();

        String contentType = service.requireDocumentAccess("doc-1.pdf", owner);

        assertThat(contentType).isEqualTo("application/pdf");
        verify(jdbc, never()).queryForObject(anyString(), eq(Boolean.class), any(), any(), any());
        verify(jdbc, never()).queryForObject(anyString(), eq(Boolean.class), any(), any(), any(), any(), any(), any());
        verify(jdbc, never()).queryForObject(anyString(), eq(Boolean.class), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void requireDocumentAccess_unauthorizedUser_throwsNotFound404AntiEnumeration() {
        stubStoredDocument("doc-1.pdf", "alice", "application/pdf");
        when(storage.getBucketName()).thenReturn("fitmatch-private");
        stubMatches((sql, args) -> false);
        UserDetails stranger = User.withUsername("stranger").password("x").authorities("ROLE_CUSTOMER").build();

        assertThatThrownBy(() -> service.requireDocumentAccess("doc-1.pdf", stranger))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.RESOURCE_NOT_FOUND);
    }

    @Test
    void requireDocumentAccess_adminAndModeratorAndParticipantPaths_authorizedByMatchingTable() {
        stubStoredDocument("ev-1.png", "cust1", "image/png");
        when(storage.getBucketName()).thenReturn("fitmatch-private");

        // Admin reads gym_documents
        UserDetails admin = User.withUsername("admin1").password("x").authorities("ROLE_ADMIN").build();
        stubMatches((sql, args) -> sql.contains("gym_documents"));
        assertThat(service.requireDocumentAccess("ev-1.png", admin)).isEqualTo("image/png");

        // Moderator allowed only on dispute_evidence
        UserDetails moderator = User.withUsername("mod1").password("x").authorities("ROLE_MODERATOR").build();
        stubMatches((sql, args) -> sql.contains("dispute_evidence") && Boolean.TRUE.equals(args[args.length - 1]));
        assertThat(service.requireDocumentAccess("ev-1.png", moderator)).isEqualTo("image/png");

        // Gym / PT / Customer access paths (e.g. pt_certifications, training_sessions, pt_leave_requests)
        UserDetails pt = User.withUsername("pt1").password("x").authorities("ROLE_PT").build();
        stubMatches((sql, args) -> sql.contains("pt_certifications"));
        assertThat(service.requireDocumentAccess("ev-1.png", pt)).isEqualTo("image/png");

        UserDetails gym = User.withUsername("gym1").password("x").authorities("ROLE_GYM_OPERATOR").build();
        stubMatches((sql, args) -> sql.contains("pt_leave_requests"));
        assertThat(service.requireDocumentAccess("ev-1.png", gym)).isEqualTo("image/png");

        UserDetails customer = User.withUsername("cust2").password("x").authorities("ROLE_CUSTOMER").build();
        stubMatches((sql, args) -> sql.contains("training_sessions"));
        assertThat(service.requireDocumentAccess("ev-1.png", customer)).isEqualTo("image/png");
    }
}
