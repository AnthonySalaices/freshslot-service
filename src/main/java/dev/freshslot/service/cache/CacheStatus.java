package dev.freshslot.service.cache;

/**
 * How a cached-read surface answered (PRD 16 R-16f): served from the L2 cache
 * (HIT), computed and cached (MISS), or computed without touching the cache at
 * all (BYPASS — any request carrying a test-clock/test-weather override).
 * The cache itself lands in a later work package; availability reads report a
 * hardcoded MISS until then.
 */
public enum CacheStatus {
    HIT,
    MISS,
    BYPASS
}
