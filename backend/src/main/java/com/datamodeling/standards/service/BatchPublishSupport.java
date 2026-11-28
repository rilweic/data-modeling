package com.datamodeling.standards.service;

import com.datamodeling.common.GlobalExceptionHandler.DomainException;
import com.datamodeling.standards.domain.StandardModels.BatchStandardActionItem;
import com.datamodeling.standards.domain.StandardModels.BatchStandardPublishResult;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Function;

/**
 * Shared validation, per-item publishing and error-sanitization helper for batch standard endpoints.
 */
final class BatchPublishSupport {

    static final int MAX_BATCH_SIZE = 200;

    private BatchPublishSupport() {}

    record BatchTarget(long id, String code, String name) {}

    static TransactionTemplate nestedTransactionTemplate(PlatformTransactionManager transactionManager) {
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        template.setPropagationBehavior(TransactionDefinition.PROPAGATION_NESTED);
        return template;
    }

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

    /**
     * Runs one nested transaction per id and aggregates per-item outcomes.
     * Domain failures surface their message; unexpected failures are logged by the caller and
     * replaced with a generic message so internal details never reach the client.
     */
    static BatchStandardPublishResult publishEach(
            List<Long> uniqueIds,
            String entityLabel,
            Function<Long, BatchTarget> describe,
            Function<Long, BatchStandardActionItem> publish,
            BiConsumer<BatchTarget, Exception> onUnexpectedFailure) {
        List<BatchStandardActionItem> items = new ArrayList<>(uniqueIds.size());
        int succeeded = 0, skipped = 0, failed = 0;
        for (Long id : uniqueIds) {
            try {
                BatchStandardActionItem item = publish.apply(id);
                if (item == null) {
                    continue;
                }
                if (item.code() == null || item.code().isBlank()) {
                    BatchTarget target = safeDescribe(describe, id);
                    item = new BatchStandardActionItem(item.id(), target.code(), target.name(), item.outcome(), item.message());
                }
                items.add(item);
                if ("SUCCEEDED".equals(item.outcome())) {
                    succeeded++;
                } else if ("SKIPPED".equals(item.outcome())) {
                    skipped++;
                } else {
                    failed++;
                }
            } catch (DomainException dex) {
                failed++;
                BatchTarget target = safeDescribe(describe, id);
                items.add(new BatchStandardActionItem(target.id(), target.code(), target.name(), "FAILED", dex.getMessage()));
            } catch (Exception ex) {
                BatchTarget target = safeDescribe(describe, id);
                onUnexpectedFailure.accept(target, ex);
                failed++;
                items.add(new BatchStandardActionItem(target.id(), target.code(), target.name(), "FAILED",
                        genericFailureMessage(entityLabel, target.id())));
            }
        }
        return new BatchStandardPublishResult(uniqueIds.size(), succeeded, skipped, failed, items);
    }

    private static BatchTarget safeDescribe(Function<Long, BatchTarget> describe, long id) {
        try {
            BatchTarget target = describe.apply(id);
            return target != null ? target : new BatchTarget(id, "#" + id, "-");
        } catch (Exception ignored) {
            return new BatchTarget(id, "#" + id, "-");
        }
    }

    static String genericFailureMessage(String entityLabel, long id) {
        return entityLabel + " #" + id + " 发布失败，请稍后重试或联系管理员";
    }
}
