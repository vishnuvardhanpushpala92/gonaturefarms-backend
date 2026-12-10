package com.gonaturefarms;

import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import com.gonaturefarms.entity.AdminAuditLog;
import com.gonaturefarms.entity.User;
import com.gonaturefarms.entity.WhatsAppReminder;
import com.gonaturefarms.repository.AdminAuditLogRepository;
import com.gonaturefarms.repository.OrderItemRepository;
import com.gonaturefarms.repository.OrderRepository;
import com.gonaturefarms.repository.ProductRepository;
import com.gonaturefarms.repository.ProductVariantRepository;
import com.gonaturefarms.repository.SupportTicketRepository;
import com.gonaturefarms.repository.TicketReplyRepository;
import com.gonaturefarms.repository.UserRepository;
import com.gonaturefarms.repository.WhatsAppReminderRepository;
import com.gonaturefarms.repository.WishlistRepository;
import com.gonaturefarms.repository.ReviewRepository;
import com.gonaturefarms.repository.AddressRepository;
import com.gonaturefarms.security.JwtService;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Tests for WhatsApp reminder history visibility and audited deletion.
 * Runs against in-memory H2 — never the production database.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class WhatsAppReminderHistoryTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtService jwtService;
    @Autowired private PasswordEncoder passwordEncoder;

    @Autowired private UserRepository userRepository;
    @Autowired private WhatsAppReminderRepository reminderRepository;
    @Autowired private AdminAuditLogRepository auditLogRepository;
    @Autowired private OrderItemRepository orderItemRepository;
    @Autowired private OrderRepository orderRepository;
    @Autowired private SupportTicketRepository supportTicketRepository;
    @Autowired private TicketReplyRepository ticketReplyRepository;
    @Autowired private ProductRepository productRepository;
    @Autowired private ProductVariantRepository productVariantRepository;
    @Autowired private ReviewRepository reviewRepository;
    @Autowired private WishlistRepository wishlistRepository;
    @Autowired private AddressRepository addressRepository;

    private User adminA;
    private User adminB;
    private String tokenA;
    private String tokenB;

    @BeforeEach
    void setUp() {
        ticketReplyRepository.deleteAll();
        supportTicketRepository.deleteAll();
        orderItemRepository.deleteAll();
        orderRepository.deleteAll();
        reviewRepository.deleteAll();
        wishlistRepository.deleteAll();
        productVariantRepository.deleteAll();
        productRepository.deleteAll();
        addressRepository.deleteAll();
        reminderRepository.deleteAll();
        auditLogRepository.deleteAll();
        userRepository.deleteAll();

        adminA = userRepository.save(User.builder()
                .name("Admin One").phone("9000000001")
                .passwordHash(passwordEncoder.encode("admin-pass-1"))
                .role(User.UserRole.admin).build());
        adminB = userRepository.save(User.builder()
                .name("Admin Two").phone("9000000002")
                .passwordHash(passwordEncoder.encode("admin-pass-2"))
                .role(User.UserRole.admin).build());
        tokenA = jwtService.generateToken(adminA);
        tokenB = jwtService.generateToken(adminB);
    }

    private RequestPostProcessor bearer(String token) {
        return request -> {
            request.addHeader("Authorization", "Bearer " + token);
            return request;
        };
    }

    private WhatsAppReminder seedReminder(Long adminId) {
        return reminderRepository.save(WhatsAppReminder.builder()
                .adminId(adminId)
                .reminderType(WhatsAppReminder.ReminderType.Custom)
                .message("Test reminder")
                .status(WhatsAppReminder.ReminderStatus.Sent)
                .build());
    }

    @Test
    void historyIsVisibleAcrossAdminAccounts() throws Exception {
        // Regression guard: history used to be filtered by admin_id, so a
        // reminder created under one admin ID disappeared for another.
        seedReminder(adminA.getId());

        mockMvc.perform(get("/api/admin/whatsapp/reminders").with(bearer(tokenB)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.reminders.length()").value(1));
    }

    @Test
    void deletingReminderWritesAuditLog() throws Exception {
        WhatsAppReminder reminder = seedReminder(adminA.getId());

        mockMvc.perform(delete("/api/admin/whatsapp/reminders/" + reminder.getId())
                        .with(bearer(tokenB))
                        .contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true));

        assertEquals(0, reminderRepository.count());
        List<AdminAuditLog> audits = auditLogRepository.findAll();
        assertEquals(1, audits.size());
        assertEquals("WHATSAPP_REMINDER_DELETE", audits.get(0).getAction());
        assertEquals(adminB.getId(), audits.get(0).getAdminId());
    }

    @Test
    void deleteRequiresAdminRole() throws Exception {
        WhatsAppReminder reminder = seedReminder(adminA.getId());
        User customer = userRepository.save(User.builder()
                .name("Customer").phone("9000000003")
                .passwordHash(passwordEncoder.encode("customer-pass"))
                .role(User.UserRole.customer).build());

        mockMvc.perform(delete("/api/admin/whatsapp/reminders/" + reminder.getId())
                        .with(bearer(jwtService.generateToken(customer)))
                        .contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().is4xxClientError());

        assertEquals(1, reminderRepository.count());
    }
}
