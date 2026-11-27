package com.datamodeling.publish.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.datamodeling.publish.model.entity.PubEnvDeploymentEntity;
import org.apache.ibatis.annotations.Param;

public interface PubEnvDeploymentMapper extends BaseMapper<PubEnvDeploymentEntity> {

    int tryUpdatePointer(@Param("tenantId") long tenantId,
                         @Param("modelTableId") long modelTableId,
                         @Param("environmentId") long environmentId,
                         @Param("expectedBaseRevision") int expectedBaseRevision,
                         @Param("expectedMappingVersion") int expectedMappingVersion,
                         @Param("newModelVersionNo") int newModelVersionNo,
                         @Param("newSchemaHash") String newSchemaHash,
                         @Param("publishPlanId") long publishPlanId);
}
