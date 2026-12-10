package com.gonaturefarms.service;

import java.util.List;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.gonaturefarms.dto.admin.FooterLinkRequest;
import com.gonaturefarms.dto.common.ApiResponse;
import com.gonaturefarms.entity.FooterLink;
import com.gonaturefarms.entity.FooterLink.LinkCategory;
import com.gonaturefarms.entity.SiteContent;
import com.gonaturefarms.exception.ApiException;
import com.gonaturefarms.repository.FooterLinkRepository;
import com.gonaturefarms.repository.SiteContentRepository;

@Service
public class FooterLinkService {

    private final FooterLinkRepository footerLinkRepository;
    private final SiteContentRepository siteContentRepository;

    public FooterLinkService(FooterLinkRepository footerLinkRepository,
                             SiteContentRepository siteContentRepository) {
        this.footerLinkRepository = footerLinkRepository;
        this.siteContentRepository = siteContentRepository;
    }

    @Transactional(readOnly = true)
    public ApiResponse list() {
        List<FooterLink> links = footerLinkRepository.findEnabledByOrderBySortOrderAsc();
        return ApiResponse.ok().with("links", links);
    }

    @Transactional(readOnly = true)
    public ApiResponse listAll() {
        List<FooterLink> links = footerLinkRepository.findAllByOrderBySortOrderAscIdAsc();
        // Include pending links for admin view
        return ApiResponse.ok().with("links", links);
    }

    @Transactional
    public ApiResponse create(FooterLinkRequest req) {
        if (req.getName() == null || req.getName().isBlank()) {
            throw new ApiException("Link name is required");
        }
        if (req.getUrl() == null || req.getUrl().isBlank()) {
            throw new ApiException("Link URL is required");
        }
        if (!isValidUrl(req.getUrl())) {
            throw new ApiException("Invalid URL format");
        }
        
        // Parse category
        LinkCategory category = parseCategory(req.getCategory());
        
        FooterLink link = FooterLink.builder()
                .name(req.getName())
                .url(req.getUrl())
                .category(category)
                .sortOrder(req.getSortOrder() != null ? req.getSortOrder() : 0)
                .enabled(req.getEnabled() != null ? req.getEnabled() : true)
                .openInNewTab(req.getOpenInNewTab() != null ? req.getOpenInNewTab() : false)
                .columnHeading(req.getColumnHeading())
                .pending(true)
                .build();
        link = footerLinkRepository.save(link);
        ensureDraftPageForInternalLink(link.getUrl(), link.getName());
        return ApiResponse.ok("Footer link added successfully").with("id", link.getId());
    }

    @Transactional
    public ApiResponse update(Long id, FooterLinkRequest req) {
        FooterLink link = footerLinkRepository.findById(id)
                .orElseThrow(() -> new ApiException("Footer link not found"));
        
        if (req.getName() != null && !req.getName().isBlank()) {
            link.setName(req.getName());
        }
        if (req.getUrl() != null && !req.getUrl().isBlank()) {
            if (!isValidUrl(req.getUrl())) {
                throw new ApiException("Invalid URL format");
            }
            link.setUrl(req.getUrl());
        }
        if (req.getCategory() != null) {
            link.setCategory(parseCategory(req.getCategory()));
        }
        if (req.getSortOrder() != null) {
            link.setSortOrder(req.getSortOrder());
        }
        if (req.getEnabled() != null) {
            link.setEnabled(req.getEnabled());
        }
        if (req.getOpenInNewTab() != null) {
            link.setOpenInNewTab(req.getOpenInNewTab());
        }
        if (req.getColumnHeading() != null) {
            link.setColumnHeading(req.getColumnHeading());
        }
        
        link.setPending(true);
        link.setUpdatedAt(java.time.LocalDateTime.now());
        link = footerLinkRepository.save(link);
        ensureDraftPageForInternalLink(link.getUrl(), link.getName());
        return ApiResponse.ok("Footer link updated successfully");
    }

    @Transactional
    public ApiResponse delete(Long id) {
        if (!footerLinkRepository.existsById(id)) {
            throw new ApiException("Footer link not found");
        }
        footerLinkRepository.deleteById(id);
        return ApiResponse.ok("Footer link deleted successfully");
    }

    @Transactional
    public ApiResponse reorder(Long id, Integer newSortOrder) {
        FooterLink link = footerLinkRepository.findById(id)
                .orElseThrow(() -> new ApiException("Footer link not found"));
        link.setSortOrder(newSortOrder);
        link.setUpdatedAt(java.time.LocalDateTime.now());
        footerLinkRepository.save(link);
        return ApiResponse.ok("Footer link reordered successfully");
    }

    /** App routes that must never get an auto-drafted page. */
    private static final java.util.Set<String> RESERVED_SLUGS = java.util.Set.of(
            "admin", "login", "register", "forgot-password", "tracking",
            "dashboard", "transaction", "page", "api", "assets", "icons",
            "manifest.webmanifest", "sw.js", "favicon.ico");

    /**
     * When a footer link points to an internal page slug that has no
     * site_content row yet, create a draft (pending) page so admins can fill
     * in title/content and publish it — instead of leaving a dead link.
     * Supports both /page/{slug} and bare /{slug} internal URLs.
     */
    private void ensureDraftPageForInternalLink(String url, String linkName) {
        if (url == null || !url.startsWith("/") || url.startsWith("//")) return;

        String path = url.split("[?#]")[0].substring(1); // strip leading '/'
        String slug;
        if (path.startsWith("page/")) {
            slug = path.substring(5);
        } else if (!path.contains("/") && !RESERVED_SLUGS.contains(path.toLowerCase())) {
            slug = path;
        } else {
            return; // multi-segment app route or reserved path — not a page slug
        }

        slug = slug.trim().toLowerCase()
                .replaceAll("[^a-z0-9\\s-]", "")
                .replaceAll("[\\s_]+", "-")
                .replaceAll("-+", "-")
                .replaceAll("^-|-$", "");
        if (slug.isEmpty() || siteContentRepository.existsBySlug(slug)) return;

        String title = (linkName != null && !linkName.isBlank())
                ? linkName
                : slug.replace('-', ' ');
        title = title.substring(0, Math.min(title.length(), 1)).toUpperCase()
                + title.substring(1);

        SiteContent draft = SiteContent.builder()
                .slug(slug)
                .title(title)
                .description("")
                .pending(true)
                .build();
        siteContentRepository.save(draft);
    }

    private LinkCategory parseCategory(String category) {
        if (category == null || category.isBlank()) return LinkCategory.QUICK_LINKS;
        try {
            return LinkCategory.valueOf(category.toUpperCase());
        } catch (IllegalArgumentException e) {
            return LinkCategory.QUICK_LINKS;
        }
    }

    private boolean isValidUrl(String url) {
        if (url == null || url.isBlank()) return false;
        // Allow internal routes starting with / or #
        if (url.startsWith("/") || url.startsWith("#")) return true;
        // Validate external URLs
        try {
            new java.net.URL(url);
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}
