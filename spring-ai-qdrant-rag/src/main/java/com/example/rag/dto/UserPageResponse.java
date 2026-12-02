package com.example.rag.dto;

import java.util.List;

/** 用户管理分页（契约：{items,total,page,size}）。 */
public record UserPageResponse(List<AdminUserView> items, long total, long page, long size) {
}
