package com.datamodeling.modeling.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.datamodeling.modeling.model.entity.MdlTableVersionEntity;
import org.apache.ibatis.annotations.Param;

import java.util.List;

public interface MdlTableVersionMapper extends BaseMapper<MdlTableVersionEntity> {

    List<MdlTableVersionEntity> listVersionsInWorkspace(@Param("tenantId") long tenantId,
                                                        @Param("workspaceId") long workspaceId,
                                                        @Param("modelTableId") long modelTableId);
}
