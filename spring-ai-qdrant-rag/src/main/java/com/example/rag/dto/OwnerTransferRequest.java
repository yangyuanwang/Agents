package com.example.rag.dto;

import jakarta.validation.constraints.NotNull;

import java.util.UUID;

/** NEW-TEN-3 OWNER 转让：仅当前 OWNER 发起，单事务完成旧降新升。 */
public record OwnerTransferRequest(@NotNull UUID newOwnerUserId) {
}
