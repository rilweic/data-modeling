package com.datamodeling.engine.spi;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;

/**
 * Deterministic canonical projection of a physical table schema.
 * Shared across planDiff, schema_hash, and manual/auto verification.
 */
public record CanonicalTableSchema(
        String normalizedTableName,
        String engine,
        String tableCharset,
        String tableCollation,
        String dbComment,
        List<CanonicalColumn> columns,
        List<String> primaryKeyColumns,
        List<CanonicalIndex> secondaryIndexes,
        Long estimatedRows,
        Long estimatedDataBytes
) {
    private static final ObjectMapper CANONICAL_MAPPER = new ObjectMapper()
            .configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true)
            .setSerializationInclusion(JsonInclude.Include.NON_NULL);

    public enum DefaultKind {
        NONE, LITERAL, EXPRESSION
    }

    public record CanonicalColumn(
            String normalizedName,
            String canonicalType,
            boolean unsigned,
            boolean nullable,
            DefaultKind defaultKind,
            String defaultValue,
            boolean autoIncrement,
            boolean onUpdateCurrentTimestamp,
            String charsetOverride,
            String collationOverride,
            String dbComment,
            int ordinalPosition
    ) {}

    public record CanonicalIndex(
            String normalizedName,
            boolean unique,
            List<IndexColumn> columns
    ) {}

    public record IndexColumn(
            String normalizedColumnName,
            Integer prefixLength
    ) {}

    /**
     * Computes deterministic SHA-256 over ONLY the attributes that participate in schema_hash
     * (excludes dbComment, ordinalPosition, estimatedRows, estimatedDataBytes).
     */
    public String computeSchemaHash() {
        List<HashColumn> hashColumns = columns.stream()
                .sorted(Comparator.comparing(CanonicalColumn::normalizedName))
                .map(c -> new HashColumn(
                        c.normalizedName(),
                        c.canonicalType(),
                        c.unsigned(),
                        c.nullable(),
                        c.defaultKind(),
                        c.defaultValue(),
                        c.autoIncrement(),
                        c.onUpdateCurrentTimestamp(),
                        c.charsetOverride(),
                        c.collationOverride()
                ))
                .toList();

        List<CanonicalIndex> hashIndexes = secondaryIndexes == null ? List.of() : secondaryIndexes.stream()
                .sorted(Comparator.comparing(CanonicalIndex::normalizedName))
                .toList();

        HashProjection projection = new HashProjection(
                normalizedTableName,
                engine,
                tableCharset,
                tableCollation,
                hashColumns,
                primaryKeyColumns == null ? List.of() : primaryKeyColumns,
                hashIndexes
        );

        try {
            String json = CANONICAL_MAPPER.writeValueAsString(projection);
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(json.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to compute canonical schema hash", e);
        }
    }

    private record HashProjection(
            String normalizedTableName,
            String engine,
            String tableCharset,
            String tableCollation,
            List<HashColumn> columns,
            List<String> primaryKeyColumns,
            List<CanonicalIndex> secondaryIndexes
    ) {}

    private record HashColumn(
            String normalizedName,
            String canonicalType,
            boolean unsigned,
            boolean nullable,
            DefaultKind defaultKind,
            String defaultValue,
            boolean autoIncrement,
            boolean onUpdateCurrentTimestamp,
            String charsetOverride,
            String collationOverride
    ) {}
}
