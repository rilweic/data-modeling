package com.datamodeling.standards.model.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

@TableName("std_code_set_item")
public class StdCodeSetItemEntity {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long tenantId;
    private Long codeSetVersionId;
    private String itemCode;
    private String itemLabel;
    private Integer sortOrder;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getTenantId() { return tenantId; }
    public void setTenantId(Long tenantId) { this.tenantId = tenantId; }
    public Long getCodeSetVersionId() { return codeSetVersionId; }
    public void setCodeSetVersionId(Long codeSetVersionId) { this.codeSetVersionId = codeSetVersionId; }
    public String getItemCode() { return itemCode; }
    public void setItemCode(String itemCode) { this.itemCode = itemCode; }
    public String getItemLabel() { return itemLabel; }
    public void setItemLabel(String itemLabel) { this.itemLabel = itemLabel; }
    public Integer getSortOrder() { return sortOrder; }
    public void setSortOrder(Integer sortOrder) { this.sortOrder = sortOrder; }
}
