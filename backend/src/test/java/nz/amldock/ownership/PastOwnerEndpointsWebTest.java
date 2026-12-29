package nz.amldock.ownership;

import nz.amldock.common.web.PageRequests;
import nz.amldock.common.web.PageResponse;
import nz.amldock.deal.DealRefResolver;
import nz.amldock.individual.IndividualService;
import nz.amldock.ownership.dto.NodeDto;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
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

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The routes the owner picker uses for owners found in an older verified version, as the browser
 * reaches them. The services are mocked; what they do is covered by {@code OwnerCopyDbTest}.
 */
@SpringBootTest(properties = "JWT_SECRET=test-only-secret-test-only-secret-0123456789")
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@WithMockUser(roles = "AML_COMPLIANCE_OFFICER")
class PastOwnerEndpointsWebTest {

    private static final String COPY = "/api/deals/abcdefghjkmn/ownership/nodes/copy";

    @MockitoSpyBean DealRefResolver dealRefs;
    @Autowired MockMvc mvc;
    @MockitoBean OwnershipService ownership;
    @MockitoBean IndividualService individuals;

    @BeforeEach
    void setUp() {
        org.mockito.Mockito.doReturn(1L).when(dealRefs).resolve("abcdefghjkmn");
        OwnershipNode n = new OwnershipNode();
        ReflectionTestUtils.setField(n, "id", 42L);
        n.setNodeType(NodeType.TRUST);
        n.setDisplayName("Marsh Family Trust");
        var copied = new OwnershipService.CopiedOwner(NodeDto.from(n, null), 0, 2L, 1);
        when(ownership.copyOwner(1L, null, 7L)).thenReturn(copied);
        when(ownership.copyPastOwner(1L, null, 9L)).thenReturn(copied);
        when(individuals.list(any(), any())).thenReturn(PageResponse.of(List.of(), PageRequests.of(0, 8), 0));
        when(individuals.search(any(), any())).thenReturn(PageResponse.of(List.of(), PageRequests.of(0, 8), 0));
    }

    @Test
    void aCopyNamesALiveOwnerOrAPastOne() throws Exception {
        mvc.perform(copy("{\"sourceNodeId\":7}")).andExpect(status().isOk());
        verify(ownership).copyOwner(1L, null, 7L);
        mvc.perform(copy("{\"sourceVersionNodeId\":9}")).andExpect(status().isOk());
        verify(ownership).copyPastOwner(1L, null, 9L);
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"sourceNodeId\":7,\"sourceVersionNodeId\":9}"})
    void aCopyNamingNeitherOrBothIsRefused(String body) throws Exception {
        mvc.perform(copy(body)).andExpect(status().isBadRequest());
        verifyNoInteractions(ownership);
    }

    @Test
    void olderVersionsAreSearchedOnlyWhenAskedFor() throws Exception {
        mvc.perform(get("/api/individuals").param("q", "Marsh")).andExpect(status().isOk());
        verify(individuals, never()).search(any(), any());
        mvc.perform(get("/api/individuals").param("q", "Marsh").param("includeVersions", "true"))
                .andExpect(status().isOk());
        verify(individuals).search(any(), any());
    }

    @Test
    void theDealToLeaveOutIsNamedByItsPublicId() throws Exception {
        mvc.perform(get("/api/individuals").param("q", "Marsh").param("includeVersions", "true")
                .param("excludeDealId", "abcdefghjkmn")).andExpect(status().isOk());
        verify(individuals).search(argThat(f -> Long.valueOf(1L).equals(f.excludeDealId())), any());
        // A numeric id names nothing on the wire.
        mvc.perform(get("/api/individuals").param("excludeDealId", "1")).andExpect(status().isNotFound());
    }

    @Test
    void aPastOwnerHasARouteOfTheirOwn() throws Exception {
        mvc.perform(get("/api/individuals/versions/9")).andExpect(status().isOk());
        verify(individuals).pastDetail(9L);
        verify(individuals, never()).detail(anyLong());
    }

    private static org.springframework.test.web.servlet.RequestBuilder copy(String body) {
        return post(COPY).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body);
    }
}
