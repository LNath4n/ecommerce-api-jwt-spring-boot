package com.ecommerce.FerreViky.configuration;

import com.ecommerce.FerreViky.service.ProductCacheService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
@Profile("dev")
public class DevCacheCleaner implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(DevCacheCleaner.class);
    private static final List<String> CACHE_NAMES = List.of(
            ProductCacheService.PRODUCTOS,
            ProductCacheService.SLUGS,
            "topVistas",
            "topCalificados",
            "topResenados"
    );

    private final CacheManager cacheManager;

    public DevCacheCleaner(CacheManager cacheManager) {
        this.cacheManager = cacheManager;
    }

    @Override
    public void run(ApplicationArguments args) {
        for (String cacheName : CACHE_NAMES) {
            Cache cache = cacheManager.getCache(cacheName);
            if (cache != null) {
                cache.clear();
                log.info("Cleared Redis cache '{}' on dev startup", cacheName);
            } else {
                log.warn("Cache '{}' not found during dev startup cleanup", cacheName);
            }
        }
    }
}
