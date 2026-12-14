package com.xinyuan.village.modules.system;

import com.xinyuan.village.common.api.Result;
import com.xinyuan.village.common.security.ContentSafetyService;
import com.xinyuan.village.common.web.LoginRequired;
import com.xinyuan.village.common.web.UserContext;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.Map;

@RestController
@RequestMapping("/api/v1")
@RequiredArgsConstructor
public class SystemController {

    private final SystemService systemService;
    private final ContentSafetyService contentSafetyService;

    @GetMapping("/app/config")
    public Result<Map<String, Object>> config() {
        return Result.ok(systemService.appConfig());
    }

    @GetMapping("/modules")
    public Result<Map<String, Object>> modules() {
        return Result.ok(Map.of("list", systemService.modules()));
    }

    @GetMapping("/regions/tree")
    public Result<Map<String, Object>> regions() {
        return Result.ok(systemService.regionTree());
    }

    @GetMapping("/dicts/{type}")
    public Result<Map<String, Object>> dict(@PathVariable String type) {
        return Result.ok(systemService.dict(type));
    }

    public record EventReq(String eventCode, Object payload, String page, Long ts) {
    }

    public record ShareTrackReq(String scene, String targetType, String targetId,
                                String channel, String sharerId, String title, String page) {
    }

    public record SubscribeReq(String bizType, String bizId, String templateId, String status) {
    }

    public record SafetyCheckReq(String text, String scene) {
    }

    @PostMapping("/events")
    public Result<Boolean> event(@RequestBody(required = false) EventReq req, HttpServletRequest http) {
        if (req != null && req.eventCode() != null) {
            systemService.event(UserContext.userIdOrNull(), req.eventCode(), req.page(), req.payload(), req.ts(),
                    http.getRemoteAddr());
        }
        return Result.ok(true);
    }

    @PostMapping("/share/track")
    public Result<Map<String, Object>> trackShare(@RequestBody(required = false) ShareTrackReq req, HttpServletRequest http) {
        return Result.ok(systemService.trackShare(
                UserContext.userIdOrNull(),
                req == null ? null : req.scene(),
                req == null ? null : req.targetType(),
                req == null ? null : req.targetId(),
                req == null ? null : req.channel(),
                req == null ? null : req.sharerId(),
                req == null ? null : req.title(),
                req == null ? null : req.page(),
                http.getRemoteAddr()));
    }

    @LoginRequired
    @PostMapping("/notify/subscribe")
    public Result<Map<String, Object>> subscribe(@RequestBody(required = false) SubscribeReq req, HttpServletRequest http) {
        return Result.ok(systemService.recordSubscribe(
                UserContext.requireUserId(),
                req == null ? null : req.bizType(),
                req == null ? null : req.bizId(),
                req == null ? null : req.templateId(),
                req == null ? null : req.status(),
                http.getRemoteAddr()));
    }

    @LoginRequired
    @PostMapping("/system/safety/check")
    public Result<Map<String, Object>> safetyCheck(@RequestBody(required = false) SafetyCheckReq req) {
        return Result.ok(contentSafetyService.check(
                req == null ? "" : req.text(),
                req == null ? "general" : req.scene(),
                UserContext.requireUserId()).toMap());
    }

    @LoginRequired
    @PostMapping("/files")
    public Result<Map<String, Object>> upload(@RequestParam("file") MultipartFile file,
                                               @RequestParam(required = false, defaultValue = "avatar") String bizType,
                                               @RequestParam(required = false) String bizId) {
        return Result.ok(systemService.upload(file, bizType, bizId, UserContext.userIdOrNull()));
    }
}
