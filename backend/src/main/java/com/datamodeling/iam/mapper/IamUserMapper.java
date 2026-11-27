package com.datamodeling.iam.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.datamodeling.iam.model.entity.IamUserEntity;
import org.apache.ibatis.annotations.Param;

public interface IamUserMapper extends BaseMapper<IamUserEntity> {

    int insertIgnoreBootstrapAdmin(@Param("passwordHash") String passwordHash);
}
