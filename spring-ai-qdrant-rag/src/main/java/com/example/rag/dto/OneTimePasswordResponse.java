package com.example.rag.dto;

/** 一次性初始凭据（DR-02/04）：仅在创建/重置的响应里出现一次，服务端只存 Argon2id 哈希。 */
public record OneTimePasswordResponse(String oneTimePassword) {
}
