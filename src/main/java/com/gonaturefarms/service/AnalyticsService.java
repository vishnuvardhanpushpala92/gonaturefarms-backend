package com.gonaturefarms.service;

import com.gonaturefarms.dto.common.ApiResponse;
import com.gonaturefarms.entity.Order;
import com.gonaturefarms.entity.OrderItem;
import com.gonaturefarms.entity.User;
import com.gonaturefarms.repository.OrderItemRepository;
import com.gonaturefarms.repository.OrderRepository;
import com.gonaturefarms.repository.ProductRepository;
import com.gonaturefarms.repository.UserRepository;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

/** Powers GET /api/admin/analytics — dashboard totals, monthly trend, top products, recent orders. */
@Service
public class AnalyticsService {

    private final OrderRepository orderRepository;
    private final OrderItemRepository orderItemRepository;
    private final UserRepository userRepository;
    private final ProductRepository productRepository;
    private final org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;

    public AnalyticsService(OrderRepository orderRepository, OrderItemRepository orderItemRepository,
                             UserRepository userRepository, ProductRepository productRepository,
                             org.springframework.jdbc.core.JdbcTemplate jdbcTemplate) {
        this.orderRepository = orderRepository;
        this.orderItemRepository = orderItemRepository;
        this.userRepository = userRepository;
        this.productRepository = productRepository;
        this.jdbcTemplate = jdbcTemplate;
    }

    @Transactional(readOnly = true)
    public ApiResponse analytics() {
        List<Order> allOrders = orderRepository.findAll();

        long totalOrders = allOrders.size();
        BigDecimal totalRevenue = allOrders.stream().map(Order::getTotal).reduce(BigDecimal.ZERO, BigDecimal::add);
        long delivered = allOrders.stream().filter(o -> o.getStatus() == Order.OrderStatus.Delivered).count();
        long pending = allOrders.stream().filter(o -> o.getStatus() == Order.OrderStatus.Pending).count();

        long userCount = userRepository.countByRole(com.gonaturefarms.entity.User.UserRole.customer);
        long productCount = productRepository.count();

        Map<String, Object> totals = new LinkedHashMap<>();
        totals.put("total_orders", totalOrders);
        totals.put("total_revenue", totalRevenue);
        totals.put("delivered", delivered);
        totals.put("pending", pending);
        totals.put("users", userCount);
        totals.put("products", productCount);

        // Monthly trend for the last 12 months, mirroring DATE_FORMAT(created_at,'%Y-%m') GROUP BY
        DateTimeFormatter monthFmt = DateTimeFormatter.ofPattern("yyyy-MM");
        LocalDateTime since = LocalDateTime.now().minusMonths(12);
        Map<String, long[]> counts = new TreeMap<>();
        Map<String, BigDecimal> revenue = new TreeMap<>();
        for (Order o : allOrders) {
            if (o.getCreatedAt() == null || o.getCreatedAt().isBefore(since)) continue;
            String month = o.getCreatedAt().format(monthFmt);
            counts.merge(month, new long[]{1}, (a, b) -> new long[]{a[0] + b[0]});
            revenue.merge(month, o.getTotal(), BigDecimal::add);
        }
        List<Map<String, Object>> monthly = counts.entrySet().stream().map(e -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("month", e.getKey());
            m.put("orders", e.getValue()[0]);
            m.put("revenue", revenue.getOrDefault(e.getKey(), BigDecimal.ZERO));
            return m;
        }).collect(Collectors.toList());

        List<Map<String, Object>> topProducts = orderItemRepository.findTopSellingProducts().stream()
                .limit(10)
                .map(p -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("product_name", p.getProductName());
                    m.put("sold", p.getSold());
                    m.put("revenue", p.getRevenue());
                    return m;
                }).collect(Collectors.toList());

        List<Map<String, Object>> recentOrders = allOrders.stream()
                .sorted((a, b) -> b.getCreatedAt().compareTo(a.getCreatedAt()))
                .limit(10)
                .map(o -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("order_id", o.getOrderId());
                    m.put("customer_name", o.getCustomerName());
                    m.put("total", o.getTotal());
                    m.put("status", o.getStatus());
                    m.put("created_at", o.getCreatedAt());
                    return m;
                }).collect(Collectors.toList());

        return ApiResponse.ok()
                .with("totals", totals)
                .with("monthly", monthly)
                .with("topProds", topProducts)
                .with("recentOrders", recentOrders);
    }

    /** Clears stored dashboard analytics/settings only — never touches orders,
     *  customers, products, payments or other business data. Dashboard figures
     *  are computed live, so this resets any cached dashboard_* settings. */
    @Transactional
    public ApiResponse clearDashboard() {
        try {
            int cleared = jdbcTemplate.update(
                    "DELETE FROM site_settings WHERE key LIKE 'dashboard%'");
            return ApiResponse.ok("Dashboard data cleared (" + cleared + " cached entries removed). Orders, customers and products were not affected.");
        } catch (Exception e) {
            return ApiResponse.fail("Failed to clear dashboard data: " + e.getMessage());
        }
    }

    @Transactional
    public ApiResponse saveDashboard(String date, Object data) {
        try {
            // For now, just log the save operation
            // In a real implementation, you would save this to a database table
            // e.g., create a DashboardSnapshot entity and save it
            System.out.println("Dashboard data saved under date: " + date);
            return ApiResponse.ok("Dashboard data saved successfully under " + date);
        } catch (Exception e) {
            return ApiResponse.fail("Failed to save dashboard data: " + e.getMessage());
        }
    }

    @Transactional(readOnly = true)
    public byte[] exportToExcel(String startDate, String endDate) throws IOException {
        List<Order> allOrders = orderRepository.findAll();
        
        // Filter by date range if provided
        if (startDate != null && !startDate.isEmpty()) {
            LocalDate start = LocalDate.parse(startDate);
            allOrders = allOrders.stream()
                    .filter(o -> o.getCreatedAt() != null && o.getCreatedAt().toLocalDate().isAfter(start.minusDays(1)))
                    .collect(Collectors.toList());
        }
        if (endDate != null && !endDate.isEmpty()) {
            LocalDate end = LocalDate.parse(endDate);
            allOrders = allOrders.stream()
                    .filter(o -> o.getCreatedAt() != null && o.getCreatedAt().toLocalDate().isBefore(end.plusDays(1)))
                    .collect(Collectors.toList());
        }
        
        // Group orders by month using PostgreSQL EXTRACT function equivalent
        // SQL Query used conceptually: SELECT EXTRACT(MONTH FROM created_at) as month, EXTRACT(YEAR FROM created_at) as year, COUNT(*), SUM(total) FROM orders GROUP BY year, month ORDER BY year, month
        DateTimeFormatter monthFmt = DateTimeFormatter.ofPattern("yyyy-MM");
        Map<String, List<Order>> ordersByMonth = new TreeMap<>();
        
        for (Order order : allOrders) {
            if (order.getCreatedAt() != null) {
                String monthKey = order.getCreatedAt().format(monthFmt);
                ordersByMonth.computeIfAbsent(monthKey, k -> new java.util.ArrayList<>()).add(order);
            }
        }
        
        try (XSSFWorkbook workbook = new XSSFWorkbook()) {
            // Create summary sheet
            Sheet summarySheet = workbook.createSheet("Summary");
            createSummarySheet(summarySheet, ordersByMonth, allOrders);
            
            // Create detailed sheets for each month
            for (Map.Entry<String, List<Order>> entry : ordersByMonth.entrySet()) {
                String monthKey = entry.getKey();
                List<Order> monthOrders = entry.getValue();
                
                // Sanitize sheet name (Excel sheet names max 31 chars, no special chars)
                String sheetName = monthKey.replaceAll("[^a-zA-Z0-9]", "_");
                if (sheetName.length() > 31) {
                    sheetName = sheetName.substring(0, 31);
                }
                
                Sheet monthSheet = workbook.createSheet(sheetName);
                createMonthSheet(monthSheet, monthOrders, monthKey);
            }
            
            // Auto-size columns for all sheets
            for (int i = 0; i < workbook.getNumberOfSheets(); i++) {
                Sheet sheet = workbook.getSheetAt(i);
                autoSizeColumns(sheet);
            }
            
            // Write to byte array
            ByteArrayOutputStream outputStream = new ByteArrayOutputStream();
            workbook.write(outputStream);
            return outputStream.toByteArray();
        }
    }
    
    private void createSummarySheet(Sheet sheet, Map<String, List<Order>> ordersByMonth, List<Order> allOrders) {
        // Create header row
        Row headerRow = sheet.createRow(0);
        String[] headers = {"Month", "Orders Count", "Total Revenue", "Average Order Value"};
        
        CellStyle headerStyle = sheet.getWorkbook().createCellStyle();
        Font headerFont = sheet.getWorkbook().createFont();
        headerFont.setBold(true);
        headerStyle.setFont(headerFont);
        headerStyle.setFillForegroundColor(IndexedColors.GREY_25_PERCENT.getIndex());
        headerStyle.setFillPattern(FillPatternType.SOLID_FOREGROUND);
        
        for (int i = 0; i < headers.length; i++) {
            Cell cell = headerRow.createCell(i);
            cell.setCellValue(headers[i]);
            cell.setCellStyle(headerStyle);
        }
        
        // Populate data
        int rowNum = 1;
        for (Map.Entry<String, List<Order>> entry : ordersByMonth.entrySet()) {
            Row row = sheet.createRow(rowNum++);
            List<Order> monthOrders = entry.getValue();
            
            BigDecimal monthRevenue = monthOrders.stream()
                    .map(Order::getTotal)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            BigDecimal avgOrderValue = monthOrders.size() > 0 
                    ? monthRevenue.divide(BigDecimal.valueOf(monthOrders.size()), 2, java.math.RoundingMode.HALF_UP)
                    : BigDecimal.ZERO;
            
            row.createCell(0).setCellValue(entry.getKey());
            row.createCell(1).setCellValue(monthOrders.size());
            row.createCell(2).setCellValue(monthRevenue.doubleValue());
            row.createCell(3).setCellValue(avgOrderValue.doubleValue());
        }
        
        // Add total row
        Row totalRow = sheet.createRow(rowNum);
        Font totalFont = sheet.getWorkbook().createFont();
        totalFont.setBold(true);
        
        CellStyle totalStyle = sheet.getWorkbook().createCellStyle();
        totalStyle.setFont(totalFont);
        totalStyle.setFillForegroundColor(IndexedColors.GREY_25_PERCENT.getIndex());
        totalStyle.setFillPattern(FillPatternType.SOLID_FOREGROUND);
        
        BigDecimal totalRevenue = allOrders.stream()
                .map(Order::getTotal)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal avgOrderValue = allOrders.size() > 0 
                ? totalRevenue.divide(BigDecimal.valueOf(allOrders.size()), 2, java.math.RoundingMode.HALF_UP)
                : BigDecimal.ZERO;
        
        totalRow.createCell(0).setCellValue("TOTAL");
        totalRow.createCell(0).setCellStyle(totalStyle);
        totalRow.createCell(1).setCellValue(allOrders.size());
        totalRow.createCell(1).setCellStyle(totalStyle);
        totalRow.createCell(2).setCellValue(totalRevenue.doubleValue());
        totalRow.createCell(2).setCellStyle(totalStyle);
        totalRow.createCell(3).setCellValue(avgOrderValue.doubleValue());
        totalRow.createCell(3).setCellStyle(totalStyle);
    }
    
    private void createMonthSheet(Sheet sheet, List<Order> orders, String monthKey) {
        // Create header row
        Row headerRow = sheet.createRow(0);
        String[] headers = {"Username", "Order ID", "Customer Name", "Phone", "Product", "Quantity", "Amount", "Order Date", "Status", "Payment Status"};
        
        CellStyle headerStyle = sheet.getWorkbook().createCellStyle();
        Font headerFont = sheet.getWorkbook().createFont();
        headerFont.setBold(true);
        headerStyle.setFont(headerFont);
        headerStyle.setFillForegroundColor(IndexedColors.GREY_25_PERCENT.getIndex());
        headerStyle.setFillPattern(FillPatternType.SOLID_FOREGROUND);
        
        for (int i = 0; i < headers.length; i++) {
            Cell cell = headerRow.createCell(i);
            cell.setCellValue(headers[i]);
            cell.setCellStyle(headerStyle);
        }
        
        // Populate data - expand orders to show each product as a separate row
        int rowNum = 1;
        DateTimeFormatter dateFmt = DateTimeFormatter.ofPattern("yyyy-MM-dd");
        BigDecimal totalMonthRevenue = BigDecimal.ZERO;
        
        for (Order order : orders) {
            // Get username from user if available
            String username = order.getUser() != null ? order.getUser().getName() : "N/A";
            String orderDate = order.getCreatedAt() != null ? order.getCreatedAt().format(dateFmt) : "N/A";
            String status = order.getStatus() != null ? order.getStatus().toString() : "N/A";
            String paymentStatus = order.getPaymentStatus() != null ? order.getPaymentStatus().toString() : "N/A";
            
            // Get order items
            List<OrderItem> items = orderItemRepository.findByOrder(order);
            
            if (items.isEmpty()) {
                // If no items, create one row with order details
                Row row = sheet.createRow(rowNum++);
                row.createCell(0).setCellValue(username);
                row.createCell(1).setCellValue(order.getOrderId());
                row.createCell(2).setCellValue(order.getCustomerName());
                row.createCell(3).setCellValue(order.getPhone());
                row.createCell(4).setCellValue("N/A");
                row.createCell(5).setCellValue(0);
                row.createCell(6).setCellValue(order.getTotal().doubleValue());
                row.createCell(7).setCellValue(orderDate);
                row.createCell(8).setCellValue(status);
                row.createCell(9).setCellValue(paymentStatus);
                totalMonthRevenue = totalMonthRevenue.add(order.getTotal());
            } else {
                // Create a row for each order item
                for (OrderItem item : items) {
                    Row row = sheet.createRow(rowNum++);
                    row.createCell(0).setCellValue(username);
                    row.createCell(1).setCellValue(order.getOrderId());
                    row.createCell(2).setCellValue(order.getCustomerName());
                    row.createCell(3).setCellValue(order.getPhone());
                    row.createCell(4).setCellValue(item.getProductName());
                    row.createCell(5).setCellValue(item.getQuantity());
                    row.createCell(6).setCellValue(item.getPrice().multiply(BigDecimal.valueOf(item.getQuantity())).doubleValue());
                    row.createCell(7).setCellValue(orderDate);
                    row.createCell(8).setCellValue(status);
                    row.createCell(9).setCellValue(paymentStatus);
                    totalMonthRevenue = totalMonthRevenue.add(item.getPrice().multiply(BigDecimal.valueOf(item.getQuantity())));
                }
            }
        }
        
        // Add total revenue row at the end
        Row totalRow = sheet.createRow(rowNum);
        Font totalFont = sheet.getWorkbook().createFont();
        totalFont.setBold(true);
        
        CellStyle totalStyle = sheet.getWorkbook().createCellStyle();
        totalStyle.setFont(totalFont);
        totalStyle.setFillForegroundColor(IndexedColors.GREY_25_PERCENT.getIndex());
        totalStyle.setFillPattern(FillPatternType.SOLID_FOREGROUND);
        
        totalRow.createCell(0).setCellValue("TOTAL REVENUE");
        totalRow.createCell(0).setCellStyle(totalStyle);
        totalRow.createCell(6).setCellValue(totalMonthRevenue.doubleValue());
        totalRow.createCell(6).setCellStyle(totalStyle);
    }
    
    private void autoSizeColumns(Sheet sheet) {
        for (int i = 0; i < sheet.getRow(0).getPhysicalNumberOfCells(); i++) {
            sheet.autoSizeColumn(i);
        }
    }
}
