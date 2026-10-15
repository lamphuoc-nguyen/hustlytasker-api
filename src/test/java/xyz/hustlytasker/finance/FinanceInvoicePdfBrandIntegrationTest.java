package xyz.hustlytasker.finance;

import com.lowagie.text.pdf.PdfReader;
import com.lowagie.text.pdf.parser.PdfTextExtractor;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.support.AbstractIntegrationTest;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * OC F1 (BG6) — D-OC-4: đầu tờ hoá đơn PDF là tên của AGENCY phát hành, không phải chữ "Agency Manager" (tên sản phẩm
 * cũ) in cứng. Đường admin {@code POST /api/v1/finance/invoices/generate-pdf} dựng từ payload, nên tên agency phải được
 * tra từ workspace của request — không tin một trường tên do trình duyệt gửi lên. Đường cổng khách: xem
 * {@code PortalInvoicePdfIntegrationTest}.
 */
class FinanceInvoicePdfBrandIntegrationTest extends AbstractIntegrationTest {
    @org.springframework.beans.factory.annotation.Autowired
    org.springframework.jdbc.core.JdbcTemplate accessFixtureJdbc;

    @Autowired private MockMvc mockMvc;
    @Autowired private UserRepository userRepository;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;

    @Test
    void theAdminPdfIsHeadedByTheIssuingAgencyNotAHardCodedProductName() throws Exception {
        // Tên ngắn: ô đầu tờ tự xuống dòng ở khoảng trắng, một UUID đầy đủ sẽ bẻ tên làm hai và contains() không khớp.
        Profile profile = profileRepository.save(Profile.builder()
                .name("Blue Fox " + UUID.randomUUID().toString().substring(0, 8)).build());
        Workspace ws = workspaceRepository.save(Workspace.builder()
                .name("F1_pdf_" + UUID.randomUUID()).profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        User admin = userRepository.save(User.builder().username("f1_pdf_admin_" + UUID.randomUUID())
                .email("f1pdf_" + UUID.randomUUID() + "@example.com").role(UserRole.USER).sessionVersion(0).build());
        xyz.hustlytasker.support.TestAccess.withMoney(accessFixtureJdbc, workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(admin.getId()).workspaceId(ws.getId()).role(WorkspaceRole.ADMIN).build()));

        String body = "{\"workspaceId\":\"" + ws.getId() + "\",\"invoiceNumber\":\"INV-F1-1\",\"totalDue\":45,"
                + "\"currency\":\"$\",\"items\":[{\"description\":\"Edit\",\"quantity\":1,\"unitPrice\":45,\"amount\":45}]}";
        byte[] pdf = mockMvc.perform(post("/api/v1/finance/invoices/generate-pdf")
                        .with(csrf())
                        .header("Authorization", "Bearer " + jwtUtil.generateAccessToken(
                                admin.getId(), admin.getRole().name(), admin.getSessionVersion()))
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();

        String text = new PdfTextExtractor(new PdfReader(pdf)).getTextFromPage(1);
        assertThat(text).contains(profile.getName()).doesNotContain("Agency Manager").contains("INV-F1-1");
    }
}
