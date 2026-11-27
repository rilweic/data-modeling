package com.datamodeling.common;

/**
 * Utility for safely clamping optional page/size query parameters to prevent unbounded full-table scans.
 */
public final class QueryBounds {

    public static final int DEFAULT_PAGE_SIZE = 50;
    public static final int DEFAULT_LOG_PAGE_SIZE = 100;
    public static final int MAX_PAGE_SIZE = 200;

    private QueryBounds() {}

    public static int clampPage(Integer page) {
        if (page == null || page < 1) {
            return 1;
        }
        return page;
    }

    public static int clampSize(Integer size, int defaultSize, int maxSize) {
        if (size == null || size < 1) {
            return defaultSize;
        }
        return Math.min(size, maxSize);
    }
}
