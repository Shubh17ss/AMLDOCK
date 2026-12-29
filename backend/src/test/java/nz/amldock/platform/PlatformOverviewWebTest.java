package nz.amldock.platform;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.Map;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The platform console's overview spans every reporting entity, so it is the platform
 * administrator's alone. The service is mocked: this checks the route, the gate and the JSON the
 * console reads.
 */
@SpringBootTest(properties = "JWT_SECRET=test-only-secret-test-only-secret-0123456789")
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class PlatformOverviewWebTest {

    @Autowired MockMvc mvc;
    @MockitoBean PlatformOverviewService overview;

    @Test
    @WithMockUser(roles = "ROOT")
    void rootReadsTheOverview() throws Exception {
        when(overview.overview()).thenReturn(new PlatformOverviewDto(
                new PlatformOverviewDto.Entities(3, 2, 7, 6),
                new PlatformOverviewDto.Users(40, 35, Map.of("AGENT", 20L)),
                12, Map.of("NEW", 5L, "VERIFIED", 7L), 1,
                new PlatformOverviewDto.Training(2, 1, 70, 30, 35, 10),
                List.of(new PlatformOverviewDto.EntityRow(1L, "abc", "Harbour Realty", "NZ", true, 3, 18, 9, 4))));

        mvc.perform(get("/api/platform/overview"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.entities.active").value(2))
                .andExpect(jsonPath("$.users.activeSeatsByRole.AGENT").value(20))
                .andExpect(jsonPath("$.dealsByStatus.VERIFIED").value(7))
                .andExpect(jsonPath("$.training.coursesPassed").value(30))
                .andExpect(jsonPath("$.entityRows[0].openDeals").value(4));
    }

    @Test
    @WithMockUser(roles = "AML_COMPLIANCE_OFFICER")
    void nobodyElseDoes() throws Exception {
        mvc.perform(get("/api/platform/overview")).andExpect(status().isForbidden());
    }

    @Test
    @WithMockUser(roles = "SENIOR_MANAGER")
    void notEvenASeniorManager() throws Exception {
        mvc.perform(get("/api/platform/overview")).andExpect(status().isForbidden());
    }
}
