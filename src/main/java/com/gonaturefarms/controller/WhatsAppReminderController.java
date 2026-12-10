package com.gonaturefarms.controller;

import com.gonaturefarms.dto.common.ApiResponse;
import com.gonaturefarms.dto.whatsapp.WhatsAppReminderRequest;
import com.gonaturefarms.security.CurrentUser;
import com.gonaturefarms.security.SecurityUtils;
import com.gonaturefarms.service.WhatsAppReminderService;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/admin/whatsapp")
@PreAuthorize("hasRole('ADMIN')")
public class WhatsAppReminderController {

    private final WhatsAppReminderService reminderService;

    public WhatsAppReminderController(WhatsAppReminderService reminderService) {
        this.reminderService = reminderService;
    }

    @GetMapping("/reminders")
    public ApiResponse getAllReminders() {
        Long adminId = SecurityUtils.requireCurrentUser().id();
        return reminderService.getAllReminders(adminId);
    }

    @PostMapping("/create")
    public ApiResponse createReminder(@Valid @RequestBody WhatsAppReminderRequest request) {
        Long adminId = SecurityUtils.requireCurrentUser().id();
        return reminderService.createReminder(adminId, request);
    }

    @PostMapping("/send/{reminderId}")
    public ApiResponse sendReminder(@PathVariable Long reminderId) {
        return reminderService.sendReminder(reminderId);
    }

    // ✅ FIX: Added missing endpoint for frontend. Alias for /send-customers
    @PostMapping("/send")
    public ApiResponse sendToCustomers(@Valid @RequestBody WhatsAppReminderRequest request) {
        Long adminId = SecurityUtils.requireCurrentUser().id();
        // Log incoming request to verify emoji preservation
        System.out.println("[WhatsApp Controller] Incoming message: " + request.getMessage());
        System.out.println("[WhatsApp Controller] Message length: " + request.getMessage().length());
        System.out.println("[WhatsApp Controller] Contains emojis: " + request.getMessage().matches(".*[🥜✨💰🏷️🌿🌱🛒].*"));
        return reminderService.sendToCustomers(adminId, request);
    }

    @PostMapping("/send-customers")
    public ApiResponse sendToCustomersViaAlias(@Valid @RequestBody WhatsAppReminderRequest request) {
        Long adminId = SecurityUtils.requireCurrentUser().id();
        return reminderService.sendToCustomers(adminId, request);
    }

    @PostMapping("/generate-product-reminder/{productId}")
    public ApiResponse generateProductReminder(@PathVariable Long productId, @RequestParam String productName) {
        Long adminId = SecurityUtils.requireCurrentUser().id();
        return reminderService.generateProductReminder(adminId, productId, productName);
    }

    @GetMapping("/customers-by-product/{productId}")
    public ApiResponse getCustomersByProduct(@PathVariable Long productId) {
        return reminderService.getCustomersByProduct(productId);
    }

    @GetMapping("/customers-by-category/{category}")
    public ApiResponse getCustomersByCategory(@PathVariable String category) {
        return reminderService.getCustomersByCategory(category);
    }

    @PostMapping("/check-duplicates")
    public ApiResponse checkDuplicateReminders(@RequestBody WhatsAppReminderRequest request) {
        Long adminId = SecurityUtils.requireCurrentUser().id();
        return reminderService.checkDuplicateReminders(adminId, request);
    }

    @DeleteMapping("/reminders/{reminderId}")
    public ApiResponse deleteReminder(@PathVariable Long reminderId) {
        CurrentUser admin = SecurityUtils.requireCurrentUser();
        return reminderService.deleteReminder(reminderId, admin.id(), admin.name());
    }
}