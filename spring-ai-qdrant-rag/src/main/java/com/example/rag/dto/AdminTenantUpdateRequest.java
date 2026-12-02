package com.example.rag.dto;

import jakarta.validation.constraints.Size;

/** SYSTEM_ADMIN 修改租户：名称与启停（删除走 DELETE）。 */
public record AdminTenantUpdateRequest(
        @Size(max = 160) String name,
        String status) {
}
