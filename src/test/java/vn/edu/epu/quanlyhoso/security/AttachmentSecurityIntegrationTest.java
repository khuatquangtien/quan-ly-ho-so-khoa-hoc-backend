package vn.edu.epu.quanlyhoso.security;

import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;

import vn.edu.epu.quanlyhoso.attachment.controller.AttachmentController;
import vn.edu.epu.quanlyhoso.attachment.service.AttachmentService;
import vn.edu.epu.quanlyhoso.auth.security.JwtAuthenticationFilter;
import vn.edu.epu.quanlyhoso.auth.service.JwtService;
import vn.edu.epu.quanlyhoso.common.security.SecurityConfig;

/**
 * Kiểm thử tích hợp tầng Web + Spring Security cho API tệp đính kèm.
 */
@WebMvcTest(controllers = AttachmentController.class)
@Import({ SecurityConfig.class, JwtAuthenticationFilter.class })
public class AttachmentSecurityIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private AttachmentService attachmentService;

    @MockBean
    private JwtService jwtService;

    @MockBean
    private UserDetailsService userDetailsService;

    @MockBean
    private AuthenticationProvider authenticationProvider;

    @Test
    public void shouldRejectAnonymousAccessToAllAttachmentEndpoints() throws Exception {
        mockMvc.perform(get("/api/attachments/1")).andExpect(status().isForbidden());
        mockMvc.perform(get("/api/attachments/1/download")).andExpect(status().isForbidden());
        mockMvc.perform(get("/api/attachments/projects/1")).andExpect(status().isForbidden());
        mockMvc.perform(get("/api/attachments/papers/1")).andExpect(status().isForbidden());
        mockMvc.perform(delete("/api/attachments/1")).andExpect(status().isForbidden());
        verify(attachmentService, never()).delete(anyLong());
    }

    @Test
    @WithMockUser(username = "khach", authorities = "GUEST")
    public void shouldRejectUserWithoutAllowedRole() throws Exception {
        mockMvc.perform(get("/api/attachments/projects/1")).andExpect(status().isForbidden());
        mockMvc.perform(delete("/api/attachments/1")).andExpect(status().isForbidden());
        verify(attachmentService, never()).delete(anyLong());
    }

    @Test
    @WithMockUser(username = "giangvien_khac", authorities = "LECTURER")
    public void shouldReturnForbiddenWhenLecturerDoesNotOwnResource() throws Exception {
        when(attachmentService.getAttachmentForView(1L)).thenThrow(new AccessDeniedException("denied"));
        when(attachmentService.findByProjectId(1L)).thenThrow(new AccessDeniedException("denied"));
        doThrow(new AccessDeniedException("denied")).when(attachmentService).delete(1L);

        mockMvc.perform(get("/api/attachments/1")).andExpect(status().isForbidden());
        mockMvc.perform(get("/api/attachments/1/download")).andExpect(status().isForbidden());
        mockMvc.perform(get("/api/attachments/projects/1")).andExpect(status().isForbidden());
        mockMvc.perform(delete("/api/attachments/1")).andExpect(status().isForbidden());
    }

    @Test
    @WithMockUser(username = "chu_nhiem", authorities = "LECTURER")
    public void shouldAllowOwnerToListAndDelete() throws Exception {
        when(attachmentService.findByProjectId(1L)).thenReturn(List.of());

        mockMvc.perform(get("/api/attachments/projects/1")).andExpect(status().isOk());
        mockMvc.perform(delete("/api/attachments/1")).andExpect(status().isNoContent());
        verify(attachmentService).delete(1L);
    }
}
