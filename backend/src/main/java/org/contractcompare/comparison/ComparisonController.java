package org.contractcompare.comparison;

import java.security.Principal;
import org.contractcompare.document.FilesService;
import org.contractcompare.identity.Users;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1")
@ConditionalOnProperty(name = "app.role", havingValue = "api", matchIfMissing = true)
public class ComparisonController {
    private final Users users;
    private final FilesService files;
    private final Tasks tasks;
    private final Reports reports;
    private final Lifecycle lifecycle;
    private final org.contractcompare.document.PreviewService previews;

    public ComparisonController(
            Users users,
            FilesService files,
            Tasks tasks,
            Reports reports,
            Lifecycle lifecycle,
            org.contractcompare.document.PreviewService previews) {
        this.users = users;
        this.files = files;
        this.tasks = tasks;
        this.reports = reports;
        this.lifecycle = lifecycle;
        this.previews = previews;
    }

    private String owner(Principal p) {
        return users.byName(p.getName()).id();
    }

    @PostMapping(value = "/files", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    ResponseEntity<FilesService.FileInfo> upload(
            Principal p, @RequestPart("file") MultipartFile file) throws Exception {
        return ResponseEntity.status(201).body(files.upload(owner(p), file));
    }

    @GetMapping("/files/{id}")
    FilesService.FileInfo file(Principal p, @PathVariable String id) {
        return files.info(owner(p), id);
    }

    @GetMapping("/files/{id}/content")
    ResponseEntity<org.springframework.core.io.Resource> content(
            Principal p, @PathVariable String id) {
        String owner = owner(p);
        var info = files.info(owner, id);
        String type =
                switch (info.format()) {
                    case "pdf" -> "application/pdf";
                    case "png" -> "image/png";
                    case "jpg", "jpeg" -> "image/jpeg";
                    case "txt" -> "application/octet-stream";
                    default -> "application/octet-stream";
                };
        var disposition =
                (type.equals("application/octet-stream")
                                ? ContentDisposition.attachment()
                                : ContentDisposition.inline())
                        .filename(info.filename(), java.nio.charset.StandardCharsets.UTF_8)
                        .build();
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .header("Content-Disposition", disposition.toString())
                .header("X-Content-Type-Options", "nosniff")
                .contentType(MediaType.parseMediaType(type))
                .body(new org.springframework.core.io.ByteArrayResource(files.content(owner, id)));
    }

    @PostMapping("/comparisons")
    @ResponseStatus(HttpStatus.ACCEPTED)
    ResponseEntity<Tasks.View> create(
            Principal p,
            @RequestHeader("Idempotency-Key") String key,
            @RequestBody Tasks.Create body)
            throws Exception {
        var t = tasks.create(owner(p), key, body);
        return ResponseEntity.accepted()
                .header("Location", "/api/v1/comparisons/" + t.id())
                .body(t);
    }

    @GetMapping(value = "/files/{id}/preview", produces = "application/pdf")
    ResponseEntity<byte[]> preview(Principal p, @PathVariable String id) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .header("X-Content-Type-Options", "nosniff")
                .header("Content-Disposition", "inline; filename=\"preview.pdf\"")
                .contentType(MediaType.APPLICATION_PDF)
                .body(previews.pdf(owner(p), id));
    }

    @GetMapping("/comparisons")
    java.util.List<Tasks.View> list(Principal p) {
        return tasks.list(owner(p));
    }

    @GetMapping("/comparisons/history")
    Tasks.History history(
            Principal p,
            @RequestParam(required = false) String query,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String until,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "30") int size) {
        return tasks.history(owner(p), query, status, from, until, page, size);
    }

    public record Rename(String name) {}

    @PatchMapping("/comparisons/{id}")
    Tasks.View rename(Principal p, @PathVariable String id, @RequestBody Rename body) {
        return tasks.rename(owner(p), id, body.name());
    }

    @GetMapping("/comparisons/{id}")
    Tasks.View get(Principal p, @PathVariable String id) {
        return tasks.get(owner(p), id);
    }

    @GetMapping(value = "/comparisons/{id}/result", produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<Tasks.ResultPage> result(
            Principal p,
            @PathVariable String id,
            @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "200") int limit) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(tasks.page(owner(p), id, cursor, limit, null, false));
    }

    @GetMapping("/comparisons/{id}/differences")
    Tasks.ResultPage differences(
            Principal p,
            @PathVariable String id,
            @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "200") int limit,
            @RequestParam(required = false) String type) {
        return tasks.page(owner(p), id, cursor, limit, type, true);
    }

    @PostMapping("/comparisons/{id}/cancel")
    Tasks.View cancel(Principal p, @PathVariable String id) {
        return tasks.cancel(owner(p), id);
    }

    @DeleteMapping("/comparisons/{id}")
    @ResponseStatus(HttpStatus.ACCEPTED)
    ResponseEntity<java.util.Map<String, String>> deleteTask(Principal p, @PathVariable String id) {
        lifecycle.deleteTask(owner(p), id);
        return ResponseEntity.accepted().body(java.util.Map.of("status", "DELETED"));
    }

    @DeleteMapping("/files/{id}")
    @ResponseStatus(HttpStatus.ACCEPTED)
    ResponseEntity<java.util.Map<String, String>> deleteFile(Principal p, @PathVariable String id) {
        lifecycle.deleteFile(owner(p), id);
        return ResponseEntity.accepted().body(java.util.Map.of("status", "DELETED"));
    }

    public record ReportRequest(String format) {}

    @PostMapping("/comparisons/{id}/reports")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
            responseCode = "202",
            description = "报告已排队；轮询报告状态至 READY 后下载",
            content =
                    @io.swagger.v3.oas.annotations.media.Content(
                            schema =
                                    @io.swagger.v3.oas.annotations.media.Schema(
                                            implementation =
                                                    org.contractcompare.common.ApiDocumentation
                                                            .ReportView.class)))
    ResponseEntity<?> report(
            Principal p, @PathVariable String id, @RequestBody ReportRequest body) {
        return ResponseEntity.accepted().body(reports.create(owner(p), id, body.format()));
    }

    @GetMapping("/reports/{id}")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
            responseCode = "200",
            description = "报告状态",
            content =
                    @io.swagger.v3.oas.annotations.media.Content(
                            schema =
                                    @io.swagger.v3.oas.annotations.media.Schema(
                                            implementation =
                                                    org.contractcompare.common.ApiDocumentation
                                                            .ReportView.class)))
    Object report(Principal p, @PathVariable String id) {
        return reports.get(owner(p), id);
    }

    @GetMapping("/reports/{id}/content")
    ResponseEntity<byte[]> reportContent(Principal p, @PathVariable String id) {
        String owner = owner(p);
        var report = reports.get(owner, id);
        String format = ((String) report.get("format")).toLowerCase(java.util.Locale.ROOT);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .header(
                        "Content-Disposition",
                        ContentDisposition.attachment()
                                .filename("comparison-" + id + "." + format)
                                .build()
                                .toString())
                .contentType(
                        MediaType.parseMediaType(
                                format.equals("html")
                                        ? "text/html;charset=UTF-8"
                                        : "application/json"))
                .body(reports.content(owner, id));
    }
}
