package io.github.datagenplorix.commonbase.system.policy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.ArgumentMatchers;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;

import io.github.datagenplorix.commonbase.system.audit.AuditEvent;
import io.github.datagenplorix.commonbase.system.audit.AuditResult;
import io.github.datagenplorix.commonbase.system.audit.AuditService;

class DataPermissionPolicyServiceTest {

    private static final String ACTOR = "alice";
    private static final Instant CREATED_AT = Instant.parse("2026-01-01T00:00:00Z");
    private static final String COLUMN_UUID = "a1b2c3d4-e5f6-4789-8abc-def012345678";
    private static final String TABLE_UUID = "b1b2c3d4-e5f6-4789-8abc-def012345678";
    private static final String ORG_NODE_UUID = "c1b2c3d4-e5f6-4789-8abc-def012345678";

    private DataPermissionPolicyRepository repository;
    private AuditService auditService;
    private DataPolicyReferenceValidator referenceValidator;
    private DataPermissionPolicyService service;

    @BeforeEach
    void setUp() {
        repository = mock(DataPermissionPolicyRepository.class);
        auditService = mock(AuditService.class);
        referenceValidator = mock(DataPolicyReferenceValidator.class);
        when(referenceValidator.subjectExists(anyString(), anyString())).thenReturn(true);
        when(referenceValidator.resourceExists(anyString(), anyString())).thenReturn(true);
        service = new DataPermissionPolicyService(repository, auditService, referenceValidator);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(
                        ACTOR,
                        "n/a",
                        List.of(new SimpleGrantedAuthority("system:policy:create"))));
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void createPersistsPolicyAndAuditsWithCurrentLogin() {
        when(repository.save(any(DataPermissionPolicy.class))).thenAnswer(invocation -> {
            DataPermissionPolicy saved = invocation.getArgument(0);
            ReflectionTestUtils.setField(saved, "id", 42L);
            return saved;
        });

        DataPolicyView view = service.create(
                new DataPolicyRequest(
                        "role", " 2 ", " column ", " {" + COLUMN_UUID.toUpperCase(Locale.ROOT) + "} ",
                        "query", "mask", "partial", null),
                "10.0.0.5",
                "req-1");

        assertThat(view.id()).isEqualTo(42L);
        assertThat(view.subjectType()).isEqualTo("ROLE");
        assertThat(view.subjectId()).isEqualTo("2");
        assertThat(view.resourceType()).isEqualTo("COLUMN");
        assertThat(view.resourceId()).isEqualTo(COLUMN_UUID);
        assertThat(view.action()).isEqualTo("QUERY");
        assertThat(view.effect()).isEqualTo("MASK");
        assertThat(view.maskType()).isEqualTo("PARTIAL");
        assertThat(view.enabled()).isTrue();
        assertThat(view.createdBy()).isEqualTo(ACTOR);
        assertThat(view.updatedBy()).isEqualTo(ACTOR);
        assertThat(view.createdAt()).isNotNull();
        assertThat(view.updatedAt()).isNotNull();
        verify(referenceValidator).subjectExists("ROLE", "2");
        verify(referenceValidator).resourceExists("COLUMN", COLUMN_UUID);

        ArgumentCaptor<AuditEvent> auditCaptor = ArgumentCaptor.forClass(AuditEvent.class);
        verify(auditService).record(auditCaptor.capture());
        AuditEvent event = auditCaptor.getValue();
        assertThat(event.actor()).isEqualTo(ACTOR);
        assertThat(event.action()).isEqualTo("DATA_POLICY_CREATE");
        assertThat(event.resourceType()).isEqualTo("data_policy");
        assertThat(event.resourceId()).isEqualTo("42");
        assertThat(event.result()).isEqualTo(AuditResult.SUCCESS);
        assertThat(event.requestId()).isEqualTo("req-1");
        assertThat(event.ip()).isEqualTo("10.0.0.5");
        assertThat(event.detail())
                .contains("subjectType=ROLE", "resourceType=COLUMN", "effect=MASK", "maskType=PARTIAL");
    }

    @Test
    void createNormalizesMaskTypeDefaultsEnabledAndStripsLeadingZeros() {
        when(repository.save(any(DataPermissionPolicy.class))).thenAnswer(invocation -> {
            DataPermissionPolicy saved = invocation.getArgument(0);
            ReflectionTestUtils.setField(saved, "id", 43L);
            return saved;
        });

        DataPolicyView view = service.create(
                new DataPolicyRequest(
                        "USER", " 007 ", "COLUMN", COLUMN_UUID.toUpperCase(Locale.ROOT),
                        "QUERY", "MASK", "null", null),
                null,
                null);

        assertThat(view.subjectId()).isEqualTo("7");
        assertThat(view.resourceId()).isEqualTo(COLUMN_UUID);
        assertThat(view.effect()).isEqualTo("MASK");
        assertThat(view.maskType()).isEqualTo("NULL");
        assertThat(view.enabled()).isTrue();
        verify(referenceValidator).subjectExists("USER", "7");
        verify(referenceValidator).resourceExists("COLUMN", COLUMN_UUID);
    }

    @Test
    void createAcceptsProviderDefinedOrgNodeSubjectWithoutSystemReference() {
        when(repository.save(any(DataPermissionPolicy.class))).thenAnswer(invocation -> {
            DataPermissionPolicy saved = invocation.getArgument(0);
            ReflectionTestUtils.setField(saved, "id", 45L);
            return saved;
        });

        DataPolicyView view = service.create(
                new DataPolicyRequest(
                        "ORG_NODE", " org-tree-a:node-1 ", "COLUMN", COLUMN_UUID,
                        "QUERY", "MASK", "PARTIAL", true),
                null,
                null);

        assertThat(view.subjectType()).isEqualTo("ORG_NODE");
        assertThat(view.subjectId()).isEqualTo("org-tree-a:node-1");
        verify(referenceValidator).subjectExists("ORG_NODE", "org-tree-a:node-1");
    }

    @Test
    void createNormalizesUuidShapedOrgNodeSubject() {
        when(repository.save(any(DataPermissionPolicy.class))).thenAnswer(invocation -> {
            DataPermissionPolicy saved = invocation.getArgument(0);
            ReflectionTestUtils.setField(saved, "id", 46L);
            return saved;
        });

        DataPolicyView view = service.create(
                new DataPolicyRequest(
                        "org_node", " {" + ORG_NODE_UUID.toUpperCase(Locale.ROOT) + "} ",
                        "COLUMN", COLUMN_UUID, "QUERY", "MASK", "PARTIAL", true),
                null,
                null);

        assertThat(view.subjectType()).isEqualTo("ORG_NODE");
        assertThat(view.subjectId()).isEqualTo(ORG_NODE_UUID);
        verify(referenceValidator).subjectExists("ORG_NODE", ORG_NODE_UUID);
    }

    @Test
    void createRejectsUnknownSubjectType() {
        assertInvalid(
                new DataPolicyRequest("GROUP", "2", "COLUMN", COLUMN_UUID,
                        "QUERY", "DENY", null, true),
                "subjectType must be one of USER, ROLE, ORG_NODE");
    }

    @Test
    void createRejectsUnknownResourceType() {
        assertInvalid(
                new DataPolicyRequest("ROLE", "2", "SCHEMA", COLUMN_UUID,
                        "QUERY", "DENY", null, true),
                "resourceType must be one of DATASET, TABLE, COLUMN");
    }

    @Test
    void createRejectsUnknownAction() {
        assertInvalid(
                new DataPolicyRequest("ROLE", "2", "COLUMN", COLUMN_UUID,
                        "PREVIEW", "MASK", "PARTIAL", true),
                "action must be one of QUERY, EXPORT");
    }

    @Test
    void createRejectsNonNumericUserId() {
        assertInvalid(
                new DataPolicyRequest("USER", "alice", "COLUMN", COLUMN_UUID,
                        "QUERY", "MASK", "PARTIAL", true),
                "subjectId must be a positive numeric id for subjectType USER");
    }

    @Test
    void createRejectsZeroRoleId() {
        assertInvalid(
                new DataPolicyRequest("ROLE", "0", "COLUMN", COLUMN_UUID,
                        "QUERY", "MASK", "PARTIAL", true),
                "subjectId must be a positive numeric id for subjectType ROLE");
    }

    @Test
    void createRejectsNonUuidResourceId() {
        assertInvalid(
                new DataPolicyRequest("ROLE", "2", "COLUMN", "col:orders.customer_phone",
                        "QUERY", "MASK", "PARTIAL", true),
                "resourceId must be a UUID for resourceType COLUMN");
    }

    @Test
    void createRejectsMissingSubjectReference() {
        when(referenceValidator.subjectExists("ROLE", "999")).thenReturn(false);

        assertThatThrownBy(() -> service.create(
                new DataPolicyRequest("ROLE", "999", "COLUMN", COLUMN_UUID,
                        "QUERY", "MASK", "PARTIAL", true),
                null,
                null))
                .isInstanceOf(PolicyValidationException.class)
                .hasMessageContaining("subject ROLE 999 does not exist");
        verify(repository, never()).save(any());
        verifyNoInteractions(auditService);
    }

    @Test
    void createRejectsMissingResourceReference() {
        when(referenceValidator.resourceExists("COLUMN", COLUMN_UUID)).thenReturn(false);

        assertThatThrownBy(() -> service.create(
                new DataPolicyRequest("ROLE", "2", "COLUMN", COLUMN_UUID,
                        "QUERY", "MASK", "PARTIAL", true),
                null,
                null))
                .isInstanceOf(PolicyValidationException.class)
                .hasMessageContaining("resource COLUMN " + COLUMN_UUID + " does not exist");
        verify(repository, never()).save(any());
        verifyNoInteractions(auditService);
    }

    @Test
    void createRejectsEffectAllow() {
        assertInvalid(
                new DataPolicyRequest("ROLE", "2", "COLUMN", "col:orders.phone",
                        "QUERY", "ALLOW", "PARTIAL", true),
                "effect must be DENY or MASK");
    }

    @Test
    void createRejectsUnknownEffect() {
        assertInvalid(
                new DataPolicyRequest("ROLE", "2", "COLUMN", "col:orders.phone",
                        "QUERY", "GRANT", "PARTIAL", true),
                "effect must be DENY or MASK");
    }

    @Test
    void createRejectsMaskOnNonColumnResource() {
        assertInvalid(
                new DataPolicyRequest("ROLE", "2", "TABLE", TABLE_UUID,
                        "QUERY", "MASK", "PARTIAL", true),
                "only allowed when resourceType is COLUMN");
    }

    @Test
    void createRejectsMaskWithoutMaskType() {
        assertInvalid(
                new DataPolicyRequest("ROLE", "2", "COLUMN", COLUMN_UUID,
                        "QUERY", "MASK", null, true),
                "maskType is required when effect is MASK");
    }

    @Test
    void createRejectsMaskWithUnknownMaskType() {
        assertInvalid(
                new DataPolicyRequest("ROLE", "2", "COLUMN", COLUMN_UUID,
                        "QUERY", "MASK", "HASH", true),
                "maskType must be NULL or PARTIAL");
    }

    @Test
    void createRejectsDenyWithMaskType() {
        assertInvalid(
                new DataPolicyRequest("ROLE", "2", "TABLE", TABLE_UUID,
                        "QUERY", "DENY", "PARTIAL", true),
                "maskType must be empty when effect is DENY");
    }

    @Test
    void createRejectsBlankSubjectId() {
        assertInvalid(
                new DataPolicyRequest("ROLE", "  ", "TABLE", TABLE_UUID,
                        "QUERY", "DENY", null, true),
                "subjectId is required");
    }

    @Test
    void createRejectsTooLongResourceId() {
        assertInvalid(
                new DataPolicyRequest("ROLE", "2", "TABLE", "x".repeat(257),
                        "QUERY", "DENY", null, true),
                "resourceId must be at most 256 characters");
    }

    @Test
    void createRejectsNullRequest() {
        assertThatThrownBy(() -> service.create(null, null, null))
                .isInstanceOf(PolicyValidationException.class)
                .hasMessageContaining("request body is required");
        verifyNoInteractions(repository, auditService, referenceValidator);
    }

    @Test
    void updateReplacesFieldsKeepsCreatorAndAudits() {
        DataPermissionPolicy existing = existingPolicy(7L);
        when(repository.findById(7L)).thenReturn(Optional.of(existing));
        when(repository.save(any(DataPermissionPolicy.class))).thenAnswer(invocation -> invocation.getArgument(0));

        DataPolicyView view = service.update(
                7L,
                new DataPolicyRequest(
                        "ROLE", "2", "TABLE", TABLE_UUID.toUpperCase(Locale.ROOT),
                        "EXPORT", "DENY", null, false),
                "10.0.0.5",
                "req-2");

        assertThat(view.id()).isEqualTo(7L);
        assertThat(view.subjectType()).isEqualTo("ROLE");
        assertThat(view.subjectId()).isEqualTo("2");
        assertThat(view.resourceType()).isEqualTo("TABLE");
        assertThat(view.resourceId()).isEqualTo(TABLE_UUID);
        assertThat(view.action()).isEqualTo("EXPORT");
        assertThat(view.effect()).isEqualTo("DENY");
        assertThat(view.maskType()).isNull();
        assertThat(view.enabled()).isFalse();
        assertThat(view.createdBy()).isEqualTo("creator");
        assertThat(view.createdAt()).isEqualTo(CREATED_AT);
        assertThat(view.updatedBy()).isEqualTo(ACTOR);
        assertThat(view.updatedAt()).isAfter(CREATED_AT);
        verify(referenceValidator).subjectExists("ROLE", "2");
        verify(referenceValidator).resourceExists("TABLE", TABLE_UUID);

        ArgumentCaptor<AuditEvent> auditCaptor = ArgumentCaptor.forClass(AuditEvent.class);
        verify(auditService).record(auditCaptor.capture());
        AuditEvent event = auditCaptor.getValue();
        assertThat(event.actor()).isEqualTo(ACTOR);
        assertThat(event.action()).isEqualTo("DATA_POLICY_UPDATE");
        assertThat(event.resourceId()).isEqualTo("7");
        assertThat(event.result()).isEqualTo(AuditResult.SUCCESS);
    }

    @Test
    void updateUnknownPolicyThrowsNotFoundWithoutAudit() {
        when(repository.findById(99L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.update(
                99L,
                new DataPolicyRequest("ROLE", "2", "TABLE", TABLE_UUID, "QUERY", "DENY", null, true),
                null,
                null))
                .isInstanceOf(PolicyNotFoundException.class)
                .hasMessageContaining("99");
        verify(repository, never()).save(any());
        verifyNoInteractions(auditService);
    }

    @Test
    void updateRejectsInvalidReferenceEvenWhenTheRowExists() {
        DataPermissionPolicy existing = existingPolicy(7L);
        when(repository.findById(7L)).thenReturn(Optional.of(existing));
        when(referenceValidator.resourceExists("TABLE", TABLE_UUID)).thenReturn(false);

        assertThatThrownBy(() -> service.update(
                7L,
                new DataPolicyRequest("ROLE", "2", "TABLE", TABLE_UUID, "QUERY", "DENY", null, true),
                null,
                null))
                .isInstanceOf(PolicyValidationException.class)
                .hasMessageContaining("resource TABLE " + TABLE_UUID + " does not exist");
        verify(repository, never()).save(any());
        verifyNoInteractions(auditService);
    }

    @Test
    void deleteRemovesPolicyAndAudits() {
        DataPermissionPolicy existing = existingPolicy(7L);
        when(repository.findById(7L)).thenReturn(Optional.of(existing));

        service.delete(7L, "10.0.0.5", "req-3");

        verify(repository).delete(existing);
        ArgumentCaptor<AuditEvent> auditCaptor = ArgumentCaptor.forClass(AuditEvent.class);
        verify(auditService).record(auditCaptor.capture());
        AuditEvent event = auditCaptor.getValue();
        assertThat(event.actor()).isEqualTo(ACTOR);
        assertThat(event.action()).isEqualTo("DATA_POLICY_DELETE");
        assertThat(event.resourceType()).isEqualTo("data_policy");
        assertThat(event.resourceId()).isEqualTo("7");
        assertThat(event.result()).isEqualTo(AuditResult.SUCCESS);
        assertThat(event.detail()).contains("resourceId=col:orders.customer_phone");
        verifyNoInteractions(referenceValidator);
    }

    @Test
    void deleteUnknownPolicyThrowsNotFoundWithoutAudit() {
        when(repository.findById(99L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.delete(99L, null, null))
                .isInstanceOf(PolicyNotFoundException.class)
                .hasMessageContaining("99");
        verify(repository, never()).delete(any(DataPermissionPolicy.class));
        verifyNoInteractions(auditService, referenceValidator);
    }

    @Test
    void listRejectsInvalidPaging() {
        assertThatThrownBy(() -> service.list(0, 20, null, null, null, null))
                .isInstanceOf(PolicyValidationException.class)
                .hasMessageContaining("page");
        assertThatThrownBy(() -> service.list(1, 0, null, null, null, null))
                .isInstanceOf(PolicyValidationException.class)
                .hasMessageContaining("size");
        assertThatThrownBy(() -> service.list(1, 101, null, null, null, null))
                .isInstanceOf(PolicyValidationException.class)
                .hasMessageContaining("size");
        verifyNoInteractions(repository);
    }

    @Test
    void listMapsEntitiesToPageResult() {
        DataPermissionPolicy policy = existingPolicy(5L);
        PageRequest pageable = PageRequest.of(0, 20, Sort.by(Sort.Direction.DESC, "id"));
        when(repository.findAll(
                ArgumentMatchers.<Specification<DataPermissionPolicy>>any(),
                ArgumentMatchers.<Pageable>any()))
                .thenReturn(new PageImpl<>(List.of(policy), pageable, 1));

        PolicyPageResult<DataPolicyView> result = service.list(
                1, 20, " role ", "2", " column ", " col:orders.customer_phone ");

        assertThat(result.total()).isEqualTo(1);
        assertThat(result.page()).isEqualTo(1);
        assertThat(result.size()).isEqualTo(20);
        assertThat(result.items()).hasSize(1);
        assertThat(result.items().get(0).id()).isEqualTo(5L);
        assertThat(result.items().get(0).resourceId()).isEqualTo("col:orders.customer_phone");
        verifyNoInteractions(referenceValidator);

        ArgumentCaptor<Pageable> pageableCaptor = ArgumentCaptor.forClass(Pageable.class);
        verify(repository).findAll(
                ArgumentMatchers.<Specification<DataPermissionPolicy>>any(),
                pageableCaptor.capture());
        assertThat(pageableCaptor.getValue().getPageNumber()).isZero();
        assertThat(pageableCaptor.getValue().getPageSize()).isEqualTo(20);
        assertThat(pageableCaptor.getValue().getSort().getOrderFor("id").getDirection())
                .isEqualTo(Sort.Direction.DESC);
    }

    @Test
    void createWithoutAuthenticationUsesSystemActor() {
        SecurityContextHolder.clearContext();
        when(repository.save(any(DataPermissionPolicy.class))).thenAnswer(invocation -> {
            DataPermissionPolicy saved = invocation.getArgument(0);
            ReflectionTestUtils.setField(saved, "id", 44L);
            return saved;
        });

        service.create(
                new DataPolicyRequest("ROLE", "2", "COLUMN", COLUMN_UUID,
                        "QUERY", "MASK", "PARTIAL", true),
                null,
                null);

        ArgumentCaptor<AuditEvent> auditCaptor = ArgumentCaptor.forClass(AuditEvent.class);
        verify(auditService).record(auditCaptor.capture());
        assertThat(auditCaptor.getValue().actor()).isEqualTo("system");
    }

    private void assertInvalid(DataPolicyRequest request, String messageFragment) {
        assertThatThrownBy(() -> service.create(request, null, null))
                .isInstanceOf(PolicyValidationException.class)
                .hasMessageContaining(messageFragment);
        verifyNoInteractions(repository, auditService, referenceValidator);
    }

    private static DataPermissionPolicy existingPolicy(long id) {
        DataPermissionPolicy policy = new DataPermissionPolicy();
        ReflectionTestUtils.setField(policy, "id", id);
        policy.setSubjectType("USER");
        policy.setSubjectId("7");
        policy.setResourceType("COLUMN");
        policy.setResourceId("col:orders.customer_phone");
        policy.setAction("QUERY");
        policy.setEffect(PolicyEffect.MASK);
        policy.setMaskType(MaskType.PARTIAL);
        policy.setEnabled(true);
        policy.setCreatedBy("creator");
        policy.setCreatedAt(CREATED_AT);
        policy.setUpdatedBy("creator");
        policy.setUpdatedAt(CREATED_AT);
        return policy;
    }
}
