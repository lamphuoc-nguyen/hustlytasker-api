package xyz.hustlytasker.crm.controller;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import xyz.hustlytasker.common.dto.response.ApiResponse;
import xyz.hustlytasker.crm.dto.request.*;
import xyz.hustlytasker.crm.dto.response.*;
import xyz.hustlytasker.crm.service.BriefRevisionConflictException;
import xyz.hustlytasker.crm.service.impl.ProjectFolderResourceService;
import xyz.hustlytasker.crm.service.impl.ClientContactServiceImpl;
import xyz.hustlytasker.review.foldercopy.FolderStorageService;
import java.util.List;
import java.util.Map;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/workspaces/{ws}/project-folders/{folderId}")
public class ProjectFolderResourceController {
    private final ProjectFolderResourceService resources;
    private final ClientContactServiceImpl contacts;
    private final FolderStorageService storage;
    private final xyz.hustlytasker.crm.service.impl.FolderCopyService copies;

    @GetMapping("/copy/source")
    public ApiResponse<xyz.hustlytasker.crm.service.impl.FolderCopyService.Catalog> copySource(
            @AuthenticationPrincipal(expression="id") String user,@PathVariable String ws,@PathVariable String folderId) {
        return ApiResponse.success(copies.catalog(user,ws,folderId));
    }
    @PostMapping("/copy/preview")
    public ApiResponse<xyz.hustlytasker.crm.service.impl.FolderCopyService.Preview> copyPreview(
            @AuthenticationPrincipal(expression="id") String user,@PathVariable String ws,@PathVariable String folderId,
            @RequestBody xyz.hustlytasker.crm.service.impl.FolderCopyService.Selection selection) {
        return ApiResponse.success(copies.preview(user,ws,folderId,selection));
    }
    @PostMapping("/copy/apply")
    public ApiResponse<xyz.hustlytasker.crm.service.impl.FolderCopyService.Result> copyApply(
            @AuthenticationPrincipal(expression="id") String user,@PathVariable String ws,@PathVariable String folderId,
            @RequestHeader("Idempotency-Key") String key,@RequestBody xyz.hustlytasker.crm.service.impl.FolderCopyService.ApplyRequest request) {
        return ApiResponse.success(copies.apply(user,ws,folderId,key,request));
    }
    @PostMapping("/copy/{operationId}/revert")
    public ApiResponse<xyz.hustlytasker.crm.service.impl.FolderCopyService.Result> copyRevert(
            @AuthenticationPrincipal(expression="id") String user,@PathVariable String ws,@PathVariable String folderId,@PathVariable String operationId) {
        return ApiResponse.success(copies.revert(user,ws,folderId,operationId));
    }
    @PostMapping("/activate")
    public ApiResponse<Void> activate(@AuthenticationPrincipal(expression="id") String user,@PathVariable String ws,@PathVariable String folderId) {
        copies.activate(user,ws,folderId); return ApiResponse.success(null);
    }
    @PostMapping("/deactivate")
    public ApiResponse<Void> deactivate(@AuthenticationPrincipal(expression="id") String user,@PathVariable String ws,@PathVariable String folderId) {
        copies.deactivate(user,ws,folderId); return ApiResponse.success(null);
    }
    @GetMapping("/inventory")
    public ApiResponse<List<Map<String,Object>>> inventory(@AuthenticationPrincipal(expression="id") String user,@PathVariable String ws,@PathVariable String folderId) {
        return ApiResponse.success(copies.inventory(user,ws,folderId));
    }

    @GetMapping("/resources")
    public ApiResponse<ProjectFolderResourceService.Resources> resources(@AuthenticationPrincipal(expression="id") String user,
            @PathVariable String ws,@PathVariable String folderId) {
        return ApiResponse.success(resources.resources(user,ws,folderId));
    }
    @GetMapping("/brief")
    public ApiResponse<ClientBriefResponse> brief(@AuthenticationPrincipal(expression="id") String user,
            @PathVariable String ws,@PathVariable String folderId) {
        return ApiResponse.success(resources.getBrief(user,ws,folderId));
    }
    @PutMapping("/brief")
    public ApiResponse<ClientBriefResponse> brief(@AuthenticationPrincipal(expression="id") String user,
            @PathVariable String ws,@PathVariable String folderId,@Valid @RequestBody SetClientBriefRequest request) {
        return ApiResponse.success(resources.saveBrief(user,ws,folderId,request));
    }
    @GetMapping("/links")
    public ApiResponse<List<ClientLinkResponse>> links(@AuthenticationPrincipal(expression="id") String user,
            @PathVariable String ws,@PathVariable String folderId) {
        return ApiResponse.success(resources.getLinks(user,ws,folderId));
    }
    @PostMapping("/links")
    public ApiResponse<ClientLinkResponse> createLink(@AuthenticationPrincipal(expression="id") String user,
            @PathVariable String ws,@PathVariable String folderId,@Valid @RequestBody ClientLinkRequest request) {
        return ApiResponse.success(resources.saveLink(user,ws,folderId,null,request));
    }
    @PutMapping("/links/{linkId}")
    public ApiResponse<ClientLinkResponse> updateLink(@AuthenticationPrincipal(expression="id") String user,
            @PathVariable String ws,@PathVariable String folderId,@PathVariable String linkId,@Valid @RequestBody ClientLinkRequest request) {
        return ApiResponse.success(resources.saveLink(user,ws,folderId,linkId,request));
    }
    @DeleteMapping("/links/{linkId}")
    public ApiResponse<Void> deleteLink(@AuthenticationPrincipal(expression="id") String user,
            @PathVariable String ws,@PathVariable String folderId,@PathVariable String linkId) {
        resources.deleteLink(user,ws,folderId,linkId); return ApiResponse.success(null);
    }
    @GetMapping("/pages")
    public ApiResponse<List<ClientPageResponse>> pages(@AuthenticationPrincipal(expression="id") String user,
            @PathVariable String ws,@PathVariable String folderId) {
        return ApiResponse.success(resources.getPages(user,ws,folderId));
    }
    @PostMapping("/pages")
    public ApiResponse<ClientPageResponse> createPage(@AuthenticationPrincipal(expression="id") String user,
            @PathVariable String ws,@PathVariable String folderId,@Valid @RequestBody ClientPageRequest request) {
        return ApiResponse.success(resources.savePage(user,ws,folderId,null,request));
    }
    @PutMapping("/pages/{pageId}")
    public ApiResponse<ClientPageResponse> updatePage(@AuthenticationPrincipal(expression="id") String user,
            @PathVariable String ws,@PathVariable String folderId,@PathVariable String pageId,@Valid @RequestBody ClientPageRequest request) {
        return ApiResponse.success(resources.savePage(user,ws,folderId,pageId,request));
    }
    @DeleteMapping("/pages/{pageId}")
    public ApiResponse<Void> deletePage(@AuthenticationPrincipal(expression="id") String user,
            @PathVariable String ws,@PathVariable String folderId,@PathVariable String pageId) {
        resources.deletePage(user,ws,folderId,pageId); return ApiResponse.success(null);
    }
    @GetMapping("/contacts")
    public ApiResponse<List<ClientContactResponse>> contacts(@AuthenticationPrincipal(expression="id") String user,
            @PathVariable String ws,@PathVariable String folderId,@RequestParam(defaultValue="false") boolean includeArchived) {
        return ApiResponse.success(contacts.listFolderContacts(user,ws,folderId,includeArchived));
    }
    @PostMapping("/contacts")
    public ApiResponse<ClientContactResponse> createContact(@AuthenticationPrincipal(expression="id") String user,
            @PathVariable String ws,@PathVariable String folderId,@Valid @RequestBody ClientContactRequest request) {
        return ApiResponse.success(contacts.saveFolderContact(user,ws,folderId,null,request));
    }
    @PutMapping("/contacts/{contactId}")
    public ApiResponse<ClientContactResponse> updateContact(@AuthenticationPrincipal(expression="id") String user,
            @PathVariable String ws,@PathVariable String folderId,@PathVariable String contactId,@Valid @RequestBody ClientContactRequest request) {
        return ApiResponse.success(contacts.saveFolderContact(user,ws,folderId,contactId,request));
    }
    @DeleteMapping("/contacts/{contactId}")
    public ApiResponse<Void> archiveContact(@AuthenticationPrincipal(expression="id") String user,
            @PathVariable String ws,@PathVariable String folderId,@PathVariable String contactId) {
        contacts.archiveFolderContact(user,ws,folderId,contactId); return ApiResponse.success(null);
    }
    @PostMapping("/storage-root")
    public ApiResponse<Map<String,String>> storageRoot(@AuthenticationPrincipal(expression="id") String user,
            @PathVariable String ws,@PathVariable String folderId) {
        return ApiResponse.success(Map.of("id",storage.ensureRoot(user,ws,folderId,false)));
    }
    @ExceptionHandler(BriefRevisionConflictException.class)
    public ResponseEntity<ApiResponse<ClientBriefResponse>> conflict(BriefRevisionConflictException ex) {
        return ResponseEntity.status(409).body(ApiResponse.<ClientBriefResponse>builder()
                .code(ex.getErrorCode().getCode()).message(ex.getMessage()).data(ex.getCurrent()).build());
    }
}
