package com.example.rag.controller;

import com.example.rag.dto.ChunkDeleteResponse;
import com.example.rag.dto.ChunkPageResponse;
import com.example.rag.service.AccessControlService;
import com.example.rag.service.ChunkService;
import com.example.rag.security.AuthenticatedUser;
import com.example.rag.security.SecurityUtils;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.http.HttpStatus;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.UUID;

/**
 * 切片接口。路径与前端 {@code registry.ts} 中预留的 chunk.list / chunk.delete 完全一致。
 *
 * <p>注意：删除成功返回 200 + 结果体而不是 204，因为「文本行是否被物理删除」取决于是否被历史引用，
 * 前端需要区分「已彻底删除」和「仅停用索引、文本保留」两种结果。</p>
 *
 * <p>授权（ACL-01）：列表需 KB VIEWER+，删除/重索引需 KB EDITOR+。</p>
 */
@RestController @Validated @RequestMapping("/api")
public class ChunkController {
 private final ChunkService service;private final AccessControlService access;
 public ChunkController(ChunkService service,AccessControlService access){this.service=service;this.access=access;}
 @GetMapping("/documents/{id}/chunks") public ChunkPageResponse list(@PathVariable UUID id,@RequestParam UUID knowledgeBaseId,@RequestParam(required=false) UUID versionId,@RequestParam(defaultValue="1") @Min(1) long page,@RequestParam(defaultValue="20") @Min(1) @Max(100) long size){
   AuthenticatedUser p=SecurityUtils.requireAuthenticated();
   access.requireKnowledgeBaseAccess(p.userId(),p.tenantId(),knowledgeBaseId,AccessControlService.KB_VIEWER);
   return service.list(knowledgeBaseId,id,versionId,page,size);}
 @GetMapping("/knowledge-bases/{knowledgeBaseId}/documents/{documentId}/versions/{versionId}/chunks/{chunkId}/source")
 public Map<String,Object> citationSource(@PathVariable UUID knowledgeBaseId,@PathVariable UUID documentId,@PathVariable UUID versionId,@PathVariable UUID chunkId){
   AuthenticatedUser p=SecurityUtils.requireAuthenticated();
   access.requireKnowledgeBaseAccess(p.userId(),p.tenantId(),knowledgeBaseId,AccessControlService.KB_VIEWER);
   return Map.of("documentId",documentId,"versionId",versionId,"chunkId",chunkId,"content",service.authorizedSource(knowledgeBaseId,documentId,versionId,chunkId));
 }
 @DeleteMapping("/chunks/{id}") public ChunkDeleteResponse delete(@PathVariable UUID id,@RequestParam UUID knowledgeBaseId){
   AuthenticatedUser p=SecurityUtils.requireAuthenticated();
   access.requireKnowledgeBaseAccess(p.userId(),p.tenantId(),knowledgeBaseId,AccessControlService.KB_EDITOR);
   return service.delete(knowledgeBaseId,id);}
 @PostMapping("/chunks/{id}/reindex") @ResponseStatus(HttpStatus.ACCEPTED) public Map<String,String> reindex(@PathVariable UUID id,@RequestParam UUID knowledgeBaseId){
   AuthenticatedUser p=SecurityUtils.requireAuthenticated();
   access.requireKnowledgeBaseAccess(p.userId(),p.tenantId(),knowledgeBaseId,AccessControlService.KB_EDITOR);
   service.enqueueReindex(knowledgeBaseId,id);return Map.of("id",id.toString(),"status","queued");}
}
