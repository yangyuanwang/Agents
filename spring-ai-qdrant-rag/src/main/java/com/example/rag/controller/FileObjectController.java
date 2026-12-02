package com.example.rag.controller;

import com.example.rag.dto.FileObjectResponse;
import com.example.rag.service.AccessControlService;
import com.example.rag.service.FileObjectService;
import com.example.rag.security.AuthenticatedUser;
import com.example.rag.security.SecurityUtils;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.HttpStatus;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import java.util.UUID;

/** 文件接口。上传需 KB EDITOR+，读取需 KB VIEWER+（ACL-01）。 */
@RestController @Validated @RequestMapping("/api/files")
public class FileObjectController {
    private final FileObjectService service;
    private final AccessControlService access;
    public FileObjectController(FileObjectService service, AccessControlService access) {
        this.service = service; this.access = access;
    }
    @PostMapping("/upload") @ResponseStatus(HttpStatus.CREATED)
    public FileObjectResponse upload(@RequestParam @NotNull UUID knowledgeBaseId,@RequestPart("file") MultipartFile file){
        AuthenticatedUser p=SecurityUtils.requireAuthenticated();
        access.requireKnowledgeBaseAccess(p.userId(),p.tenantId(),knowledgeBaseId,AccessControlService.KB_EDITOR);
        return service.upload(knowledgeBaseId,file);
    }
    @GetMapping("/{id}")
    public FileObjectResponse get(@PathVariable UUID id,@RequestParam @NotNull UUID knowledgeBaseId){
        AuthenticatedUser p=SecurityUtils.requireAuthenticated();
        access.requireKnowledgeBaseAccess(p.userId(),p.tenantId(),knowledgeBaseId,AccessControlService.KB_VIEWER);
        return service.get(knowledgeBaseId,id);
    }
}
