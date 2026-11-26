package com.datamodeling.engine.spi;

import com.datamodeling.common.GlobalExceptionHandler.DomainException;
import com.datamodeling.engine.spi.EngineDialect.EngineType;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@Component
public class EngineDialectRegistry {

    private final Map<EngineType, EngineDialect> dialects = new EnumMap<>(EngineType.class);

    public EngineDialectRegistry(List<EngineDialect> dialectList) {
        for (EngineDialect d : dialectList) {
            dialects.put(d.engineType(), d);
        }
    }

    public EngineDialect get(String engineTypeName) {
        EngineType type;
        try {
            type = EngineType.valueOf(engineTypeName.trim().toUpperCase(Locale.ROOT));
        } catch (Exception e) {
            throw new DomainException(HttpStatus.BAD_REQUEST, "Unsupported engine type: " + engineTypeName);
        }
        EngineDialect dialect = dialects.get(type);
        if (dialect == null) {
            throw new DomainException(HttpStatus.BAD_REQUEST, "No dialect registered for engine: " + type);
        }
        return dialect;
    }
}
