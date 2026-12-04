package vn.edu.epu.quanlyhoso.security;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;

import vn.edu.epu.quanlyhoso.auth.security.JwtAuthenticationFilter;
import vn.edu.epu.quanlyhoso.auth.service.JwtService;
import vn.edu.epu.quanlyhoso.common.security.SecurityConfig;
import vn.edu.epu.quanlyhoso.project.controller.AdminProjectController;
import vn.edu.epu.quanlyhoso.project.service.ProjectService;
import vn.edu.epu.quanlyhoso.search.ProjectSearchIndexService;
import vn.edu.epu.quanlyhoso.search.dto.ProjectSearchIndexRebuildResponse;

/**
 * Kiểm thử tích hợp tầng Web & Spring Security RBAC bằng MockMvc:
 * xác minh cơ chế kiểm soát truy cập trên API quản trị (/api/admin/projects).
 */
@WebMvcTest(controllers = AdminProjectController.class)
@Import({ SecurityConfig.class, JwtAuthenticationFilter.class })
public class SecurityRbacIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private ProjectService projectService;

    @MockBean
    private ProjectSearchIndexService projectSearchIndexService;

    @MockBean
    private JwtService jwtService;

    @MockBean
    private UserDetailsService userDetailsService;

    @MockBean
    private AuthenticationProvider authenticationProvider;

    @Test
    public void shouldRejectUnauthenticatedAccessToAdminApi() throws Exception {
        mockMvc.perform(get("/api/admin/projects"))
                .andExpect(status().isForbidden());
    }

    @Test
    @WithMockUser(username = "giangvien01", authorities = { "LECTURER" })
    public void shouldReturn403WhenLecturerCallsAdminProjectsApi() throws Exception {
        mockMvc.perform(get("/api/admin/projects"))
                .andExpect(status().isForbidden());
    }

    @Test
    @WithMockUser(username = "admin_system", authorities = { "ADMIN" })
    public void shouldReturn200WhenAdminCallsAdminProjectsApi() throws Exception {
        when(projectService.searchProjects(any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(List.of());

        mockMvc.perform(get("/api/admin/projects").param("keyword", "nghien cuu"))
                .andExpect(status().isOk());
    }

    @Test
    @WithMockUser(username = "admin_system", authorities = { "ADMIN" })
    public void shouldAllowAdminToRebuildSearchIndex() throws Exception {
        ProjectSearchIndexRebuildResponse resp = new ProjectSearchIndexRebuildResponse();
        resp.setSuccess(true);
        resp.setIndexedCount(10);
        when(projectSearchIndexService.rebuildIndex()).thenReturn(resp);

        mockMvc.perform(post("/api/admin/projects/search-index/rebuild"))
                .andExpect(status().isOk());
    }
}
