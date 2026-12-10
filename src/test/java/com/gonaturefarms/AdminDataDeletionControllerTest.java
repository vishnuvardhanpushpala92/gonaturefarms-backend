package com.gonaturefarms;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gonaturefarms.entity.AdminAuditLog;
import com.gonaturefarms.entity.Order;
import com.gonaturefarms.entity.Product;
import com.gonaturefarms.entity.ProductVariant;
import com.gonaturefarms.entity.Review;
import com.gonaturefarms.entity.SiteSetting;
import com.gonaturefarms.entity.SupportTicket;
import com.gonaturefarms.entity.TicketReply;
import com.gonaturefarms.entity.User;
import com.gonaturefarms.entity.Wishlist;
import com.gonaturefarms.repository.AdminAuditLogRepository;
import com.gonaturefarms.repository.AddressRepository;
import com.gonaturefarms.repository.OrderItemRepository;
import com.gonaturefarms.repository.OrderRepository;
import com.gonaturefarms.repository.ProductRepository;
import com.gonaturefarms.repository.ProductVariantRepository;
import com.gonaturefarms.repository.ReviewRepository;
import com.gonaturefarms.repository.SiteSettingRepository;
import com.gonaturefarms.repository.SupportTicketRepository;
import com.gonaturefarms.repository.TicketReplyRepository;
import com.gonaturefarms.repository.UserRepository;
import com.gonaturefarms.repository.WishlistRepository;
import com.gonaturefarms.security.JwtService;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Tests for POST /api/admin/data/delete.
 * Runs against in-memory H2 — never the production database.
 * Covers the historical HTTP 500 causes: FK violations on
 * ticket_replies/support_tickets and orders.user_id/users that only
 * surfaced at transaction commit time.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AdminDataDeletionControllerTest {

    private static final String ADMIN_PASSWORD = "correct-horse-battery";

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private JwtService jwtService;
    @Autowired private PasswordEncoder passwordEncoder;

    @Autowired private UserRepository userRepository;
    @Autowired private OrderRepository orderRepository;
    @Autowired private OrderItemRepository orderItemRepository;
    @Autowired private SupportTicketRepository supportTicketRepository;
    @Autowired private TicketReplyRepository ticketReplyRepository;
    @Autowired private ProductRepository productRepository;
    @Autowired private ProductVariantRepository productVariantRepository;
    @Autowired private ReviewRepository reviewRepository;
    @Autowired private WishlistRepository wishlistRepository;
    @Autowired private AddressRepository addressRepository;
    @Autowired private SiteSettingRepository siteSettingRepository;
    @Autowired private AdminAuditLogRepository auditLogRepository;

    private User admin;
    private String adminToken;

    @BeforeEach
    void setUp() {
        // Clean in dependency-safe order.
        ticketReplyRepository.deleteAll();
        supportTicketRepository.deleteAll();
        orderItemRepository.deleteAll();
        orderRepository.deleteAll();
        reviewRepository.deleteAll();
        wishlistRepository.deleteAll();
        productVariantRepository.deleteAll();
        productRepository.deleteAll();
        addressRepository.deleteAll();
        siteSettingRepository.deleteAll();
        auditLogRepository.deleteAll();
        userRepository.deleteAll();

        admin = userRepository.save(User.builder()
                .name("Root Admin")
                .phone("9999999999")
                .passwordHash(passwordEncoder.encode(ADMIN_PASSWORD))
                .role(User.UserRole.admin)
                .build());
        adminToken = jwtService.generateToken(admin);
    }

    private org.springframework.test.web.servlet.request.RequestPostProcessor asAdmin() {
        // Real JWT through JwtAuthenticationFilter — same path as production.
        return request -> {
            request.addHeader("Authorization", "Bearer " + adminToken);
            return request;
        };
    }

    private String deleteBody(List<String> categories, String password, String confirmation) throws Exception {
        return objectMapper.writeValueAsString(Map.of(
                "categories", categories,
                "password", password,
                "confirmation", confirmation));
    }

    private void postDelete(List<String> categories, String password, String confirmation,
                            org.springframework.test.web.servlet.ResultMatcher... matchers) throws Exception {
        var result = mockMvc.perform(post("/api/admin/data/delete")
                .with(asAdmin())
                .contentType(MediaType.APPLICATION_JSON)
                .content(deleteBody(categories, password, confirmation)));
        for (var m : matchers) {
            result.andExpect(m);
        }
    }

    @Test
    void rejectsWrongAdminPassword() throws Exception {
        postDelete(List.of("faqs"), "wrong-password", "DELETE PERMANENTLY",
                status().isUnauthorized(),
                jsonPath("$.success").value(false));
    }

    @Test
    void rejectsMissingPermanentConfirmation() throws Exception {
        postDelete(List.of("faqs"), ADMIN_PASSWORD, "yes",
                status().isBadRequest(),
                jsonPath("$.success").value(false));
    }

    @Test
    void rejectsInvalidCategory() throws Exception {
        postDelete(List.of("admin_users"), ADMIN_PASSWORD, "DELETE PERMANENTLY",
                status().isBadRequest(),
                jsonPath("$.success").value(false));
    }

    @Test
    void requiresAuthentication() throws Exception {
        mockMvc.perform(post("/api/admin/data/delete")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(deleteBody(List.of("faqs"), ADMIN_PASSWORD, "DELETE PERMANENTLY")))
                .andExpect(status().is4xxClientError());
    }

    @Test
    void deletesComplaintsTogetherWithTicketReplies() throws Exception {
        // Regression: ticket_replies.ticket_id -> support_tickets.id is a real
        // FK. Previously the ticket delete failed at commit -> HTTP 500.
        SupportTicket ticket = supportTicketRepository.save(SupportTicket.builder()
                .ticketNumber("TCK-1")
                .data("{\"message\":\"help\"}")
                .customerName("Customer")
                .build());
        ticketReplyRepository.save(TicketReply.builder()
                .ticket(ticket)
                .isAdmin(true)
                .message("Looking into it")
                .build());

        postDelete(List.of("complaints"), ADMIN_PASSWORD, "DELETE PERMANENTLY",
                status().isOk(),
                jsonPath("$.success").value(true));

        assertEquals(0, supportTicketRepository.count());
        assertEquals(0, ticketReplyRepository.count());
    }

    @Test
    void deletesCustomersAndKeepsOrdersWithNullUserReference() throws Exception {
        // Regression: orders.user_id -> users.id is a real FK. Deleting a
        // customer who has orders used to violate it at commit -> HTTP 500.
        User customer = userRepository.save(User.builder()
                .name("Buyer")
                .phone("8888888888")
                .passwordHash(passwordEncoder.encode("customer-pass"))
                .role(User.UserRole.customer)
                .build());
        Order order = orderRepository.save(Order.builder()
                .orderId("ORD-TEST-1")
                .userId(customer.getId())
                .customerName("Buyer")
                .phone("8888888888")
                .address("12 Farm Lane")
                .city("Delhi")
                .pincode("110001")
                .total(new BigDecimal("100.00"))
                .build());

        postDelete(List.of("customers"), ADMIN_PASSWORD, "DELETE PERMANENTLY",
                status().isOk(),
                jsonPath("$.success").value(true));

        assertTrue(userRepository.findAll().stream().allMatch(u -> u.getRole() == User.UserRole.admin));
        Order kept = orderRepository.findById(order.getId()).orElseThrow();
        assertNull(kept.getUserId());
    }

    @Test
    void deletesProductsAndTheirDependents() throws Exception {
        User customer = userRepository.save(User.builder()
                .name("Reviewer")
                .phone("7777777777")
                .passwordHash(passwordEncoder.encode("customer-pass"))
                .role(User.UserRole.customer)
                .build());
        Product product = productRepository.save(Product.builder()
                .name("Test Product")
                .price(new BigDecimal("50.00"))
                .build());
        productVariantRepository.save(ProductVariant.builder()
                .product(product)
                .productName("Test Product")
                .variantName("500g")
                .build());
        reviewRepository.save(Review.builder()
                .userId(customer.getId())
                .productId(product.getId())
                .rating((short) 5)
                .build());
        wishlistRepository.save(Wishlist.builder()
                .userId(customer.getId())
                .productId(product.getId())
                .build());

        postDelete(List.of("products"), ADMIN_PASSWORD, "DELETE PERMANENTLY",
                status().isOk(),
                jsonPath("$.success").value(true));

        assertEquals(0, productRepository.count());
        assertEquals(0, productVariantRepository.count());
        assertEquals(0, reviewRepository.count());
        assertEquals(0, wishlistRepository.count());
    }

    @Test
    void fullResetPreservesProtectedDataAndWritesAuditLog() throws Exception {
        siteSettingRepository.save(SiteSetting.builder().key("site_name").value("Go Nature Farms").build());
        siteSettingRepository.save(SiteSetting.builder().key("dashboard_revenue_total").value("123").build());

        List<String> all = List.of("orders", "customers", "addresses", "complaints", "reviews",
                "products", "testimonials", "videos", "faqs", "footer_links", "slides",
                "scroll_blocks", "coupons", "social_links", "wishlists", "whatsapp_reminders",
                "dashboard_analytics");
        postDelete(all, ADMIN_PASSWORD, "DELETE PERMANENTLY",
                status().isOk(),
                jsonPath("$.success").value(true));

        // Admin account, non-dashboard site settings and audit log survive.
        assertEquals(1, userRepository.count());
        assertEquals(User.UserRole.admin, userRepository.findAll().get(0).getRole());
        assertTrue(siteSettingRepository.findAll().stream().anyMatch(s -> "site_name".equals(s.getKey())));
        assertFalse(siteSettingRepository.findAll().stream().anyMatch(s -> s.getKey() != null && s.getKey().startsWith("dashboard")));
        assertTrue(auditLogRepository.findAll().stream().anyMatch(a -> "DATA_DELETION".equals(a.getAction())));
    }
}
