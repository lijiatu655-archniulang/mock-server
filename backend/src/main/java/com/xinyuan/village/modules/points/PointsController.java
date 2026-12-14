package com.xinyuan.village.modules.points;

import com.xinyuan.village.common.api.Result;
import com.xinyuan.village.common.web.LoginRequired;
import com.xinyuan.village.common.web.UserContext;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/v1/points")
@RequiredArgsConstructor
public class PointsController {

    private final PointsService pointsService;

    public record RedeemReq(String giftId) {
    }

    @LoginRequired
    @GetMapping
    public Result<Map<String, Object>> overview() {
        return Result.ok(pointsService.overview(UserContext.requireUserId()));
    }

    @LoginRequired
    @PostMapping("/checkin")
    public Result<Map<String, Object>> checkin() {
        return Result.ok(pointsService.checkin(UserContext.requireUserId()));
    }

    @LoginRequired
    @PostMapping("/redeem")
    public Result<Map<String, Object>> redeem(@RequestBody(required = false) RedeemReq req) {
        return Result.ok(pointsService.redeem(UserContext.requireUserId(), req == null ? null : req.giftId()));
    }
}
