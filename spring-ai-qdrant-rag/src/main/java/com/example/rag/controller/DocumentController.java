package com.example.rag.controller;

import com.example.rag.dto.*;
import com.example.rag.service.AccessControlService;
import com.example.rag.service.DocumentService;
import com.example.rag.security.AuthenticatedUser;
import com.example.rag.security.SecurityUtils;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.HttpStatus;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.bind.annotation.*;
import java.util.List;
import java.util.UUID;

/**
 * 文档接口。每个端点先经 AccessControlService 校验 KB/文档授权（ACL-01）：
 * 写操作（创建/新版本/激活/删除）需 KB EDITOR+，读操作需 KB VIEWER+。
 */
@RestController @Validated @RequestMapping("/api/documents")
public class DocumentController {
 private final DocumentService service;private final AccessControlService access;
 public DocumentController(DocumentService service,AccessControlService access){this.service=service;this.access=access;}
 @PostMapping @ResponseStatus(HttpStatus.CREATED) public DocumentResponse create(@Valid @RequestBody DocumentCreateRequest req){
   AuthenticatedUser p=SecurityUtils.requireAuthenticated();
   access.requireKnowledgeBaseAccess(p.userId(),p.tenantId(),req.knowledgeBaseId(),AccessControlService.KB_EDITOR);
   return service.create(p.userId(),req);}
 @GetMapping public DocumentPageResponse list(@RequestParam UUID knowledgeBaseId,@RequestParam(defaultValue="1") @Min(1) long page,@RequestParam(defaultValue="20") @Min(1) @Max(100) long size,@RequestParam(required=false) String keyword){
   AuthenticatedUser p=SecurityUtils.requireAuthenticated();
   access.requireKnowledgeBaseAccess(p.userId(),p.tenantId(),knowledgeBaseId,AccessControlService.KB_VIEWER);
   return service.list(knowledgeBaseId,keyword,page,size);}
 @GetMapping("/{id}") public DocumentResponse get(@PathVariable UUID id,@RequestParam UUID knowledgeBaseId){
   AuthenticatedUser p=SecurityUtils.requireAuthenticated();
   access.requireKnowledgeBaseAccess(p.userId(),p.tenantId(),knowledgeBaseId,AccessControlService.KB_VIEWER);
   return service.get(knowledgeBaseId,id);}
 @PutMapping("/{id}") public DocumentResponse update(@PathVariable UUID id,@RequestParam UUID knowledgeBaseId,@Valid @RequestBody DocumentUpdateRequest req){
   AuthenticatedUser p=SecurityUtils.requireAuthenticated();
   access.requireKnowledgeBaseAccess(p.userId(),p.tenantId(),knowledgeBaseId,AccessControlService.KB_EDITOR);
   return service.update(knowledgeBaseId,id,req);}
 @DeleteMapping("/{id}") @ResponseStatus(HttpStatus.NO_CONTENT) public void delete(@PathVariable UUID id,@RequestParam UUID knowledgeBaseId){
   AuthenticatedUser p=SecurityUtils.requireAuthenticated();
   access.requireKnowledgeBaseAccess(p.userId(),p.tenantId(),knowledgeBaseId,AccessControlService.KB_EDITOR);
   service.delete(knowledgeBaseId,id);}
 @PostMapping("/{id}/versions") @ResponseStatus(HttpStatus.CREATED) public DocumentVersionResponse createVersion(@PathVariable UUID id,@Valid @RequestBody DocumentVersionCreateRequest req){
   AuthenticatedUser p=SecurityUtils.requireAuthenticated();
   access.requireDocumentAccess(p.userId(),p.tenantId(),id,AccessControlService.KB_EDITOR);
   return service.createVersion(p.userId(),id,req);}
 @GetMapping("/{id}/versions") public List<DocumentVersionResponse> versions(@PathVariable UUID id){
   AuthenticatedUser p=SecurityUtils.requireAuthenticated();
   access.requireDocumentAccess(p.userId(),p.tenantId(),id,AccessControlService.KB_VIEWER);
   return service.listVersions(id);}
 @GetMapping("/{id}/versions/{versionId}") public DocumentVersionResponse version(@PathVariable UUID id,@PathVariable UUID versionId){
   AuthenticatedUser p=SecurityUtils.requireAuthenticated();
   access.requireDocumentAccess(p.userId(),p.tenantId(),id,AccessControlService.KB_VIEWER);
   return service.getVersion(id,versionId);}
 @PutMapping("/{id}/active-version") public DocumentResponse activate(@PathVariable UUID id,@Valid @RequestBody SetActiveVersionRequest req){
   AuthenticatedUser p=SecurityUtils.requireAuthenticated();
   access.requireDocumentAccess(p.userId(),p.tenantId(),id,AccessControlService.KB_EDITOR);
   return service.activate(id,req.versionId());}
 @PostMapping("/{id}/versions/{versionId}/cancel") public java.util.Map<String,Object> cancelVersion(@PathVariable UUID id,@PathVariable UUID versionId,@RequestBody(required=false) java.util.Map<String,String> body){
   AuthenticatedUser p=SecurityUtils.requireAuthenticated();
   access.requireDocumentAccess(p.userId(),p.tenantId(),id,AccessControlService.KB_EDITOR);
   String reason=body==null?null:body.get("reason");
   int affected=service.cancelVersion(p.userId(),id,versionId,reason);
   if(affected==0)throw new ResponseStatusException(HttpStatus.CONFLICT,"Version task is no longer cancellable");
   return java.util.Map.of("versionId",versionId,"cancellationRequested",true);
 }
 @PostMapping("/{id}/versions/{versionId}/retry") public DocumentVersionResponse retryVersion(@PathVariable UUID id,@PathVariable UUID versionId){
   AuthenticatedUser p=SecurityUtils.requireAuthenticated();
   access.requireDocumentAccess(p.userId(),p.tenantId(),id,AccessControlService.KB_EDITOR);
   return service.retryVersion(p.userId(),id,versionId);
 }
 @PostMapping("/knowledge-bases/{knowledgeBaseId}/documents/{id}/versions/{versionId}/cleanup-retry") @ResponseStatus(HttpStatus.ACCEPTED)
 public java.util.Map<String,Object> retryVersionCleanup(@PathVariable UUID knowledgeBaseId,@PathVariable UUID id,@PathVariable UUID versionId){
   AuthenticatedUser p=SecurityUtils.requireAuthenticated();
   access.requireKnowledgeBaseAccess(p.userId(),p.tenantId(),knowledgeBaseId,AccessControlService.KB_EDITOR);
   service.retryVersionCleanup(p.userId(),p.tenantId(),knowledgeBaseId,id,versionId);
   return java.util.Map.of("versionId",versionId,"cleanupQueued",true);
 }
}
