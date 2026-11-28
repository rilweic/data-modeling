package com.datamodeling.standards.service;

import com.datamodeling.common.GlobalExceptionHandler.DomainException;
import org.springframework.http.HttpStatus;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Shared validation and error-sanitization helper for batch standard publishing endpoints.
 */
final class BatchPublishSupport {

    static final int MAX_BATCH_SIZE = 200;

    private BatchPublishSupport() {}

    static List<Long> validateAndDeduplicateIds(List<Long> ids, String entityLabel) {
        if (ids == null || ids.isEmpty()) {
            throw new DomainException(HttpStatus.BAD_REQUEST, "请至少选择一个" + entityLabel);
        }
        Set<Long> unique = new LinkedHashSet<>(ids.size());
        for (int i = 0; i < ids.size(); i++) {
            Long id = ids.get(i);
            if (id == null || id <= 0L) {
                throw new DomainException(HttpStatus.BAD_REQUEST,
                        "批量发布参数非法：第 " + (i + 1) + " 项" + entityLabel + " ID 无效");
            }
            unique.add(id);
            if (unique.size() > MAX_BATCH_SIZE) {
                throw new DomainException(HttpStatus.BAD_REQUEST,
                        "单次批量发布最多支持 " + MAX_BATCH_SIZE + " 个" + entityLabel);
            }
        }
        return new ArrayList<>(unique);
    }

    static String genericFailureMessage(String entityLabel, long id) {
        return entityLabel + " #" + id + " 发布失败，请稍后重试或联系管理员";
    }
}
