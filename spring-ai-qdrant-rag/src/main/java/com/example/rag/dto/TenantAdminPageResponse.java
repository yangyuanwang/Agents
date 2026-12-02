package com.example.rag.dto;

import java.util.List;

/** 租户管理分页（契约：{items,total,page,size}）。 */
public record TenantAdminPageResponse(List<TenantAdminView> items, long total, long page, long size) {
}
