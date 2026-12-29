package org.contractcompare.common;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import java.util.List;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class ApiDocumentation {
    public record ErrorResponse(String code, String message, String requestId, boolean retryable) {}

    public record ReportView(
            String id,
            String taskId,
            String format,
            String status,
            String createdAt,
            String expiresAt) {}

    @Bean
    OpenAPI apiDescription() {
        return new OpenAPI()
                .info(
                        new Info()
                                .title("合同文字比对 API")
                                .version("v1")
                                .description(
                                        "异步上传、比对与报告接口。应用使用 Bearer 凭据并按 scope 和应用归属隔离；浏览器使用 SESSION Cookie，写操作同时需要 /auth/csrf 返回的 CSRF 请求头。任务创建必须提供 Idempotency-Key；同键同请求返回原任务，同键不同请求返回 409。"))
                .components(
                        new Components()
                                .addSecuritySchemes(
                                        "applicationKey",
                                        new SecurityScheme()
                                                .type(SecurityScheme.Type.HTTP)
                                                .scheme("bearer")
                                                .bearerFormat("API key")
                                                .description("管理员创建的应用凭据，仅允许授权 scope 下的业务接口。"))
                                .addSecuritySchemes(
                                        "browserSession",
                                        new SecurityScheme()
                                                .type(SecurityScheme.Type.APIKEY)
                                                .in(SecurityScheme.In.COOKIE)
                                                .name("SESSION")
                                                .description("已登录的浏览器会话；写请求还须携带 CSRF 头。")));
    }

    @Bean
    OpenApiCustomizer describeAuthenticationAndErrors() {
        return api -> {
            if (api.getPaths() == null) return;
            var schemas =
                    io.swagger.v3.core.converter.ModelConverters.getInstance()
                            .read(ErrorResponse.class);
            schemas.forEach((name, schema) -> api.getComponents().addSchemas(name, schema));
            api.getPaths()
                    .forEach(
                            (path, item) ->
                                    item.readOperations()
                                            .forEach(
                                                    operation -> {
                                                        if (!path.endsWith("/content")) {
                                                            operation
                                                                    .getResponses()
                                                                    .values()
                                                                    .forEach(
                                                                            response -> {
                                                                                Content content =
                                                                                        response
                                                                                                .getContent();
                                                                                if (content != null
                                                                                        && content
                                                                                                .containsKey(
                                                                                                        "*/*")) {
                                                                                    MediaType
                                                                                            schema =
                                                                                                    content
                                                                                                            .remove(
                                                                                                                    "*/*");
                                                                                    content
                                                                                            .addMediaType(
                                                                                                    "application/json",
                                                                                                    schema);
                                                                                }
                                                                            });
                                                        }
                                                        boolean publicPath =
                                                                List.of(
                                                                                "/api/v1/auth/csrf",
                                                                                "/api/v1/auth/oidc",
                                                                                "/api/v1/auth/login")
                                                                        .contains(path);
                                                        if (!publicPath) {
                                                            operation.addSecurityItem(
                                                                    new SecurityRequirement()
                                                                            .addList(
                                                                                    "browserSession"));
                                                            if (path.startsWith("/api/v1/files")
                                                                    || path.startsWith(
                                                                            "/api/v1/comparisons")
                                                                    || path.startsWith(
                                                                            "/api/v1/reports"))
                                                                operation.addSecurityItem(
                                                                        new SecurityRequirement()
                                                                                .addList(
                                                                                        "applicationKey"));
                                                        }
                                                        for (String status :
                                                                List.of(
                                                                        "400", "401", "403", "404",
                                                                        "409", "413", "415", "422",
                                                                        "429", "500", "503")) {
                                                            operation
                                                                    .getResponses()
                                                                    .addApiResponse(
                                                                            status,
                                                                            new ApiResponse()
                                                                                    .description(
                                                                                            switch (status) {
                                                                                                case "401" ->
                                                                                                        "未登录或凭据失效";
                                                                                                case "403" ->
                                                                                                        "权限、scope 或 CSRF 校验失败";
                                                                                                case "404" ->
                                                                                                        "资源不存在、已删除或不属于当前主体";
                                                                                                case "409" ->
                                                                                                        "状态冲突、结果未就绪或幂等键冲突";
                                                                                                case "429" ->
                                                                                                        "请求频率或活动任务数量超限；读取 Retry-After";
                                                                                                case "503" ->
                                                                                                        "依赖暂不可用";
                                                                                                default ->
                                                                                                        "请求失败；通过 code 分类，requestId 用于排查。";
                                                                                            })
                                                                                    .content(
                                                                                            new Content()
                                                                                                    .addMediaType(
                                                                                                            "application/json",
                                                                                                            new MediaType()
                                                                                                                    .schema(
                                                                                                                            new Schema<>()
                                                                                                                                    .$ref(
                                                                                                                                            "#/components/schemas/ErrorResponse")))));
                                                        }
                                                    }));
        };
    }
}
