package xyz.hustlytasker.crm;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.client.entity.Client;
import xyz.hustlytasker.client.entity.ClientTier;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.finance.entity.Invoice;
import xyz.hustlytasker.finance.repository.InvoiceRepository;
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

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * F15 Giai đoạn H — D3 backlog (checklist Giai đoạn F-H): real-Postgres coverage for
 * {@code deleteClient}/{@code restoreClient}/{@code permanentlyDeleteClient} that Mockito can't prove —
 * D8's recursive multi-level cascade against real FK rows, D9's single-row (not cascading) restore, D6's
 * active-children block, and D10's actual {@code Invoice_clientId_fkey RESTRICT} translating to
 * {@code CRM_CLIENT_HAS_INVOICE} through a real {@code DataIntegrityViolationException}, not a mocked one.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class CrmClientLifecycleIntegrationTest {

    @Container
    public static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    @Container
    public static GenericContainer<?> redis = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.data.redis.host", redis::getHost);
        registry.add("spring.data.redis.port", () -> redis.getMappedPort(6379));
    }

    @MockitoBean
    private JavaMailSender javaMailSender;

    @Autowired private MockMvc mockMvc;
    @Autowired private UserRepository userRepository;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private ClientRepository clientRepository;
    @Autowired private InvoiceRepository invoiceRepository;
    @Autowired private xyz.hustlytasker.tenant.repository.ProfileAccessRepository profileAccessRepository;

    private String bearerFor(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }

    private record Fixture(Workspace workspace, Profile profile, User admin) {}

    private Fixture newFixture(String tag) {
        Profile profile = profileRepository.save(
                Profile.builder().name("F15Lifecycle_" + tag + "_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder()
                .name("F15Lifecycle_" + tag + "_" + UUID.randomUUID()).profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE).build());
        User admin = userRepository.save(User.builder()
                .username("f15_lifecycle_" + tag + "_" + UUID.randomUUID())
                .email(tag.toLowerCase() + UUID.randomUUID() + "@example.com")
                .role(UserRole.USER).sessionVersion(0).build());
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(admin.getId()).workspaceId(ws.getId()).role(WorkspaceRole.ADMIN).build());
        // AF B5 (OPEN_ITEMS N46 (a)): ghi CRM nay đòi Profile ADMIN. Fixture cũ chỉ cấp Workspace ADMIN — đúng hình dạng luật cũ cho
        // qua (403 sau bản vá). Cấp ProfileRole.ADMIN như accept lời mời role ADMIN vẫn cấp; luật mới ghim ở ProfileLevelWriteRoleIntegrationTest.
        profileAccessRepository.save(xyz.hustlytasker.tenant.entity.ProfileAccess.builder()
                .userId(admin.getId()).profileId(profile.getId()).role(xyz.hustlytasker.tenant.entity.ProfileRole.ADMIN).build());
        return new Fixture(ws, profile, admin);
    }

    private Client insertClient(String profileId, String name, Integer parentId) {
        return clientRepository.save(Client.builder()
                .name(name).profileId(profileId).parentId(parentId).status("ACTIVE")
                .tier(ClientTier.standard).inputQuality(3).paymentRating(3)
                .depositBalance(BigDecimal.ZERO).updatedAt(LocalDateTime.now()).build());
    }

    // D8 (cascade xuống) + P6 Giai đoạn B (cascade LÊN — Q-P6-2) + D11 (getTrashedClients) end to end.
    //
    // ⚠️ Test này từng mang tên `..._thenRestoreIsSingleRowOnly` và assert điều NGƯỢC LẠI, ghim F15 D9
    // ("khôi phục một hàng, không cascade con"). Đổi 2026-09-04 vì diagram P6 msg#5/#8 vẽ
    // `collectClientSubtreeIds(id, SOFT_DELETED)` + `updateMany` — hai diagram mâu thuẫn (finding P6-4),
    // chủ dự án chốt theo P6 (Q-P6-2). Bản cũ đã được chạy lại và **thấy đỏ đúng ở dòng assert cuối**
    // (`expected: <SOFT_DELETED> but was: <ACTIVE>`) trước khi sửa, chứ không phải sửa mù.
    @Test
    void deleteClient_cascadesFullSubtree_thenRestoreBringsTheWholeSubtreeBack() throws Exception {
        Fixture f = newFixture("cascade");
        Client root = insertClient(f.profile().getId(), "Root", null);
        Client child = insertClient(f.profile().getId(), "Child", root.getId());
        Client grandchild = insertClient(f.profile().getId(), "Grandchild", child.getId());

        mockMvc.perform(delete("/api/v1/workspaces/" + f.workspace().getId() + "/crm/clients/" + root.getId())
                        .with(csrf()).header("Authorization", bearerFor(f.admin())))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());

        // Every row in the subtree — not just the direct child — is SOFT_DELETED.
        assertEquals("SOFT_DELETED", clientRepository.findById(root.getId()).orElseThrow().getStatus());
        assertEquals("SOFT_DELETED", clientRepository.findById(child.getId()).orElseThrow().getStatus());
        assertEquals("SOFT_DELETED", clientRepository.findById(grandchild.getId()).orElseThrow().getStatus());

        // D11 — flat trash listing surfaces all three.
        String trashJson = mockMvc.perform(get("/api/v1/workspaces/" + f.workspace().getId() + "/crm/clients/trash")
                        .header("Authorization", bearerFor(f.admin())))
                .andReturn().getResponse().getContentAsString();
        assertTrue(trashJson.contains("Root") && trashJson.contains("Child") && trashJson.contains("Grandchild"));

        // P6 B — khôi phục node gốc kéo NGƯỢC lên cả cây: mọi hàng về ACTIVE, deletedAt/hardDeleteAfter
        // sạch. Đây là nghịch đảo đúng nghĩa của lượt xoá ngay trên.
        mockMvc.perform(post("/api/v1/workspaces/" + f.workspace().getId() + "/crm/clients/" + root.getId() + "/restore")
                        .with(csrf()).header("Authorization", bearerFor(f.admin())))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());

        for (Client c : List.of(root, child, grandchild)) {
            Client restored = clientRepository.findById(c.getId()).orElseThrow();
            assertEquals("ACTIVE", restored.getStatus(),
                    "restoreClient phải kéo cả subtree lên, kể cả cấp cháu (P6 Q-P6-2)");
            assertNull(restored.getDeletedAt(), "deletedAt phải được xoá cho MỌI hàng, không chỉ hàng gốc");
            assertNull(restored.getHardDeleteAfter(), "hardDeleteAfter phải được xoá cho MỌI hàng");
        }

        // Và thùng rác phải rỗng thật sau đó — không còn hàng nào kẹt lại như bản một-hàng để lại.
        String trashAfter = mockMvc.perform(get("/api/v1/workspaces/" + f.workspace().getId() + "/crm/clients/trash")
                        .header("Authorization", bearerFor(f.admin())))
                .andReturn().getResponse().getContentAsString();
        assertTrue(!trashAfter.contains("Grandchild"), "thùng rác không được còn sót hàng nào của cây vừa khôi phục");
    }

    /**
     * P6 B2 phép kiểm (2) — hai hàng SOFT_DELETED cùng tên, cùng parent, dựng bằng ĐÚNG các endpoint thật
     * chứ không phải insert tay: tạo "Acme" → xoá → tạo "Acme" lần nữa → xoá. Guard trùng tên của
     * `createClient` chỉ soi sibling ACTIVE nên bước 3 hợp lệ, và đó là lý do trạng thái này tồn tại được.
     *
     * <p>Khôi phục cây cha khi đó sẽ đưa cả hai lên ACTIVE cùng lúc. Ca này KHÔNG có lưới đỡ nào ở tầng DB:
     * bảng `Client` không có unique index nào trên tên (kiểm V1__baseline.sql), nên nếu phép kiểm trong
     * service thiếu thì dữ liệu hỏng đi thẳng vào bảng, im lặng.
     *
     * <p><b>B2c (P6-11, chốt 2026-09-04):</b> gốc vẫn về ACTIVE, <b>cả hai</b> "Acme" bị bỏ lại và được
     * liệt kê trong response — không chặn cả lượt, và không chọn hộ ai thắng. Bản đầu của Giai đoạn B trả
     * 400 cho ca này; đổi vì nó khoá vĩnh viễn cây đó mà người dùng không có đường tự gỡ.
     */
    @Test
    void restoreClient_skipsBothTwinsButStillRestoresTheParent() throws Exception {
        Fixture f = newFixture("dupintrash");
        String ws = f.workspace().getId();
        String auth = bearerFor(f.admin());
        Client root = insertClient(f.profile().getId(), "Root", null);

        // "Acme" #1 qua endpoint thật, rồi xoá.
        String firstJson = mockMvc.perform(post("/api/v1/workspaces/" + ws + "/crm/clients")
                        .with(csrf()).header("Authorization", auth)
                        .contentType("application/json")
                        .content("{\"name\":\"Acme\",\"parentId\":" + root.getId() + "}"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andReturn().getResponse().getContentAsString();
        Integer firstId = com.jayway.jsonpath.JsonPath.read(firstJson, "$.data.id");
        mockMvc.perform(delete("/api/v1/workspaces/" + ws + "/crm/clients/" + firstId)
                .with(csrf()).header("Authorization", auth));

        // "Acme" #2 — hợp lệ, vì guard chỉ nhìn sibling ACTIVE và #1 đã rời khỏi ACTIVE.
        mockMvc.perform(post("/api/v1/workspaces/" + ws + "/crm/clients")
                        .with(csrf()).header("Authorization", auth)
                        .contentType("application/json")
                        .content("{\"name\":\"Acme\",\"parentId\":" + root.getId() + "}"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
        mockMvc.perform(delete("/api/v1/workspaces/" + ws + "/crm/clients/" + root.getId())
                .with(csrf()).header("Authorization", auth));

        // Khôi phục cây cha ⇒ gốc về ACTIVE, hai "Acme" bị bỏ lại và được BÁO LẠI.
        String restoreJson = mockMvc.perform(post("/api/v1/workspaces/" + ws + "/crm/clients/" + root.getId() + "/restore")
                        .with(csrf()).header("Authorization", auth))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertEquals("ACTIVE", clientRepository.findById(root.getId()).orElseThrow().getStatus(),
                "gốc phải về được ACTIVE — va chạm của hậu duệ không được khoá cả lượt (P6-11)");
        assertEquals("SOFT_DELETED", clientRepository.findById(firstId).orElseThrow().getStatus(),
                "CẢ HAI node trùng tên phải ở lại thùng rác — không chọn hộ ai thắng");

        // Response phải NÓI RA phần bị bỏ; im lặng bỏ hàng mới là thứ nguy hiểm, không phải việc bỏ hàng.
        List<Integer> skippedIds = com.jayway.jsonpath.JsonPath.read(restoreJson, "$.data.skipped[*].id");
        assertEquals(2, skippedIds.size(), "cả hai bản Acme phải xuất hiện trong danh sách bị bỏ");
        assertTrue(skippedIds.contains(firstId));
        assertTrue(restoreJson.contains("DUPLICATE_NAME_WITHIN_TRASH"),
                "lý do phải là mã máy đọc được, không phải một câu tiếng Việt dựng ở backend");
        assertEquals(List.of(root.getId()),
                com.jayway.jsonpath.JsonPath.read(restoreJson, "$.data.restoredIds"));
    }

    /**
     * V57 — a brand folder is made, named uniquely, filed into, shown on the brand, refused on a campaign (it
     * always shows under its brand), emptied with null, and deleted WITHOUT taking its brands with it.
     */
    @Test
    void aBrandFolderIsMadeFiledIntoAndDeletedWithoutTakingItsBrandsWithIt() throws Exception {
        Fixture f = newFixture("folder");
        String clients = "/api/v1/workspaces/" + f.workspace().getId() + "/crm/clients/";
        String folders = "/api/v1/workspaces/" + f.workspace().getId() + "/crm/brand-folders";
        String auth = bearerFor(f.admin());
        Client root = insertClient(f.profile().getId(), "Root", null);
        Client child = insertClient(f.profile().getId(), "Child", root.getId());

        String created = mockMvc.perform(post(folders).with(csrf()).header("Authorization", auth)
                        .contentType("application/json").content("{\"name\":\"Retainer clients\"}"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .jsonPath("$.data.name").value("Retainer clients"))
                .andReturn().getResponse().getContentAsString();
        String folderId = com.jayway.jsonpath.JsonPath.read(created, "$.data.id");

        // The same name again, in any case, is refused — two headings that read alike lose brands between them.
        mockMvc.perform(post(folders).with(csrf()).header("Authorization", auth)
                        .contentType("application/json").content("{\"name\":\"retainer CLIENTS\"}"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isConflict())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .jsonPath("$.code").value(1413));

        mockMvc.perform(patch(clients + root.getId() + "/brand-folder").with(csrf()).header("Authorization", auth)
                        .contentType("application/json").content("{\"brandFolderId\":\"" + folderId + "\"}"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .jsonPath("$.data.brandFolderId").value(folderId));
        assertEquals(folderId, clientRepository.findById(root.getId()).orElseThrow().getBrandFolderId());

        String listJson = mockMvc.perform(get(clients.substring(0, clients.length() - 1))
                        .header("Authorization", auth))
                .andReturn().getResponse().getContentAsString();
        assertEquals(List.of(folderId),
                com.jayway.jsonpath.JsonPath.read(listJson, "$.data[?(@.id == " + root.getId() + ")].brandFolderId"));

        // A campaign has no heading of its own.
        mockMvc.perform(patch(clients + child.getId() + "/brand-folder").with(csrf()).header("Authorization", auth)
                        .contentType("application/json").content("{\"brandFolderId\":\"" + folderId + "\"}"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isBadRequest());
        assertNull(clientRepository.findById(child.getId()).orElseThrow().getBrandFolderId());

        // An id from nowhere is "not found", not a silently accepted write.
        mockMvc.perform(patch(clients + root.getId() + "/brand-folder").with(csrf()).header("Authorization", auth)
                        .contentType("application/json").content("{\"brandFolderId\":\"nope\"}"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isNotFound())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .jsonPath("$.code").value(1412));

        mockMvc.perform(patch(folders + "/" + folderId).with(csrf()).header("Authorization", auth)
                        .contentType("application/json").content("{\"name\":\"Retainers\"}"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .jsonPath("$.data.name").value("Retainers"));

        // Deleting the heading leaves the brand standing, at the top level.
        mockMvc.perform(delete(folders + "/" + folderId).with(csrf()).header("Authorization", auth))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
        Client stillThere = clientRepository.findById(root.getId()).orElseThrow();
        assertEquals("ACTIVE", stillThere.getStatus());
        assertNull(stillThere.getBrandFolderId());
        mockMvc.perform(get(folders).header("Authorization", auth))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .jsonPath("$.data.length()").value(0));
    }

    // V29/V57 — a folder never outlives its client being a brand: moving it under a parent clears it, and swapping
    // a filed brand with its only campaign hands the folder to the campaign that takes its place.
    @Test
    void brandFolder_clearedOnMove_andCarriedToPromotedChildOnSwap() throws Exception {
        Fixture f = newFixture("foldermove");
        String base = "/api/v1/workspaces/" + f.workspace().getId() + "/crm/clients/";
        String auth = bearerFor(f.admin());
        String folderId = com.jayway.jsonpath.JsonPath.read(
                mockMvc.perform(post("/api/v1/workspaces/" + f.workspace().getId() + "/crm/brand-folders")
                                .with(csrf()).header("Authorization", auth)
                                .contentType("application/json").content("{\"name\":\"Retainer clients\"}"))
                        .andReturn().getResponse().getContentAsString(),
                "$.data.id");

        Client filed = insertClient(f.profile().getId(), "Filed", null);
        Client host = insertClient(f.profile().getId(), "Host", null);
        filed.setBrandFolderId(folderId);
        clientRepository.save(filed);

        mockMvc.perform(patch(base + filed.getId() + "/move").with(csrf()).header("Authorization", auth)
                        .contentType("application/json").content("{\"parentId\":" + host.getId() + "}"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
        assertNull(clientRepository.findById(filed.getId()).orElseThrow().getBrandFolderId());

        Client root = insertClient(f.profile().getId(), "Root", null);
        Client onlyChild = insertClient(f.profile().getId(), "Only child", root.getId());
        root.setBrandFolderId(folderId);
        clientRepository.save(root);

        mockMvc.perform(patch(base + onlyChild.getId() + "/swap-with-parent").with(csrf()).header("Authorization", auth))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
        assertEquals(folderId, clientRepository.findById(onlyChild.getId()).orElseThrow().getBrandFolderId());
        assertNull(clientRepository.findById(root.getId()).orElseThrow().getBrandFolderId());
    }

    // D6 — permanentlyDeleteClient blocks while a non-MERGED child still exists, then succeeds once it's gone.
    @Test
    void permanentlyDeleteClient_blocksOnActiveChildren_thenSucceedsOnceChildRemoved() throws Exception {
        Fixture f = newFixture("children");
        Client root = insertClient(f.profile().getId(), "Root", null);
        Client child = insertClient(f.profile().getId(), "Child", root.getId());
        root.setStatus("SOFT_DELETED");
        root.setDeletedAt(LocalDateTime.now());
        clientRepository.save(root);

        mockMvc.perform(delete("/api/v1/workspaces/" + f.workspace().getId() + "/crm/clients/" + root.getId() + "/permanent")
                        .with(csrf()).header("Authorization", bearerFor(f.admin())))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isBadRequest());
        assertTrue(clientRepository.findById(root.getId()).isPresent(), "blocked delete must not remove the row");

        // Remove the blocking child (hard-delete it directly — it has no children/invoices of its own).
        clientRepository.deleteById(child.getId());

        mockMvc.perform(delete("/api/v1/workspaces/" + f.workspace().getId() + "/crm/clients/" + root.getId() + "/permanent")
                        .with(csrf()).header("Authorization", bearerFor(f.admin())))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
        assertTrue(clientRepository.findById(root.getId()).isEmpty(), "root must be gone once the guard clears");
    }

    // D10 — the real Invoice_clientId_fkey RESTRICT fires and is translated to CRM_CLIENT_HAS_INVOICE, not a
    // raw 500 constraint-violation leak.
    @Test
    void permanentlyDeleteClient_blocksOnRealInvoiceForeignKey() throws Exception {
        Fixture f = newFixture("invoice");
        Client target = insertClient(f.profile().getId(), "Billed Client", null);
        target.setStatus("SOFT_DELETED");
        target.setDeletedAt(LocalDateTime.now());
        clientRepository.save(target);

        invoiceRepository.save(Invoice.builder()
                .invoiceNumber("INV-" + UUID.randomUUID())
                .clientId(target.getId())
                .createdBy(f.admin().getId())
                .issueDate(LocalDateTime.now())
                .subtotalAmount(BigDecimal.TEN)
                .depositDeducted(BigDecimal.ZERO)
                .taxPercent(BigDecimal.ZERO)
                .taxAmount(BigDecimal.ZERO)
                .totalDue(BigDecimal.TEN)
                .billingSnapshot("{}")
                .build());

        String body = mockMvc.perform(delete("/api/v1/workspaces/" + f.workspace().getId()
                        + "/crm/clients/" + target.getId() + "/permanent")
                        .with(csrf()).header("Authorization", bearerFor(f.admin())))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isBadRequest())
                .andReturn().getResponse().getContentAsString();

        assertTrue(body.contains("hoá đơn"), "must surface the friendly CRM_CLIENT_HAS_INVOICE message");
        assertTrue(clientRepository.findById(target.getId()).isPresent(), "the RESTRICT fk must have blocked the delete");
    }
}
