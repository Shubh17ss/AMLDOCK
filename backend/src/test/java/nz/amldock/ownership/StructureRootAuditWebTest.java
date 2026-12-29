package nz.amldock.ownership;

import nz.amldock.audit.AuditAction;
import nz.amldock.audit.AuditService;
import nz.amldock.common.exception.ForbiddenException;
import nz.amldock.deal.DealRefResolver;
import nz.amldock.ownership.dto.NodeDto;
import nz.amldock.ownership.dto.TreeDto;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.RequestBuilder;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Audit finding 45: changing which owner a structure hangs from leaves a record, like every other change to it. */
@SpringBootTest(properties = "JWT_SECRET=test-only-secret-test-only-secret-0123456789")
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@WithMockUser(roles = "AGENT")
class StructureRootAuditWebTest {

    @MockitoSpyBean DealRefResolver dealRefs;
    @Autowired MockMvc mvc;
    @MockitoBean OwnershipService ownership;
    @MockitoBean AuditService audit;

    @BeforeEach
    void setUp() {
        doReturn(1L).when(dealRefs).resolve("abcdefghjkmn");
        OwnershipNode n = new OwnershipNode();
        ReflectionTestUtils.setField(n, "id", 42L);
        n.setNodeType(NodeType.TRUST);
        n.setDisplayName("Marsh Family Trust");
        List<NodeDto> nodes = List.of(NodeDto.from(n, null));
        when(ownership.setRoot(1L, null, 42L)).thenReturn(new TreeDto(9L, 1L, 42L, null, nodes, List.of()));
        when(ownership.setRoot(1L, StructureSide.PURCHASER, null))
                .thenReturn(new TreeDto(10L, 1L, null, null, nodes, List.of()));
    }

    @Test
    void settingAndClearingTheRootAreEachRecordedOnce() throws Exception {
        mvc.perform(root("", "{\"nodeId\":42}")).andExpect(status().isOk());
        verify(audit).record(eq(AuditAction.STRUCTURE_ROOT_CHANGED), eq("OwnershipStructure"), eq(9L),
                contains("Set node 42 \"Marsh Family Trust\" as the root"));

        mvc.perform(root("?side=PURCHASER", "{\"nodeId\":null}")).andExpect(status().isOk());
        verify(audit).record(eq(AuditAction.STRUCTURE_ROOT_CHANGED), eq("OwnershipStructure"), eq(10L),
                contains("Cleared the root of the ownership structure of deal 1 (purchaser)"));
        verifyNoMoreInteractions(audit);
    }

    @Test
    void aRefusedChangeRecordsNothing() throws Exception {
        when(ownership.setRoot(any(), any(), any())).thenThrow(new ForbiddenException("Not your deal"));

        mvc.perform(root("", "{\"nodeId\":42}")).andExpect(status().isForbidden());
        verifyNoInteractions(audit);
    }

    private static RequestBuilder root(String query, String body) {
        return post("/api/deals/abcdefghjkmn/ownership/root" + query).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(body);
    }
}
