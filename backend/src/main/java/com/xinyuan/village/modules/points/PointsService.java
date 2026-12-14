package com.xinyuan.village.modules.points;

import cn.hutool.core.util.IdUtil;
import com.xinyuan.village.common.enums.ErrorCode;
import com.xinyuan.village.common.exception.BizException;
import com.xinyuan.village.common.i18n.LangContext;
import com.xinyuan.village.common.util.Times;
import com.xinyuan.village.modules.points.entity.PointGift;
import com.xinyuan.village.modules.points.entity.PointLedger;
import com.xinyuan.village.modules.points.entity.PointRedeem;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

/**
 * 村务治理积分超市服务：
 * - 每日签到 (+5)、提村务诉求 (+10)、办件/诉求评价 (+5)、报名线上奶茶会 (+15)、分享政策告知 (+3，每日上限 3 次)
 * - 积分兑换村部日用品，生成 8 位线下核销码 XY-XXXXXX
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PointsService {

    private final PointsMapper pointsMapper;

    public int balanceSafe(String userId) {
        if (userId == null || userId.isBlank()) return 0;
        try {
            return pointsMapper.balance(userId);
        } catch (Exception e) {
            return 0;
        }
    }

    public Map<String, Object> overview(String userId) {
        boolean ko = LangContext.isKo();
        int balance = pointsMapper.balance(userId);
        int earned = pointsMapper.totalEarned(userId);
        int redeemed = pointsMapper.totalRedeemed(userId);
        boolean checkedInToday = pointsMapper.countTodayByType(userId, "DAILY_CHECKIN") > 0;

        List<Map<String, Object>> gifts = new ArrayList<>();
        for (PointGift g : pointsMapper.gifts()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", g.getId());
            row.put("name", ko && notBlank(g.getNameKo()) ? g.getNameKo() : g.getName());
            row.put("desc", ko && notBlank(g.getDescKo()) ? g.getDescKo() : g.getDescText());
            row.put("category", categoryLabel(g.getCategory(), ko));
            row.put("pointsCost", g.getPointsCost());
            row.put("stock", g.getStock());
            row.put("redeemedCount", g.getRedeemedCount() == null ? 0 : g.getRedeemedCount());
            row.put("icon", g.getIcon() == null ? "🎁" : g.getIcon());
            row.put("tint", g.getTint() == null ? "#FFF3EE" : g.getTint());
            row.put("canRedeem", g.getStock() != null && g.getStock() > 0 && balance >= g.getPointsCost());
            gifts.add(row);
        }

        List<Map<String, Object>> ledger = new ArrayList<>();
        for (PointLedger l : pointsMapper.recentLedger(userId)) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", l.getId());
            row.put("delta", l.getDelta());
            row.put("bizType", l.getBizType());
            row.put("title", ko && notBlank(l.getTitleKo()) ? l.getTitleKo() : l.getTitle());
            row.put("createdAt", Times.minute(l.getCreatedAt()));
            ledger.add(row);
        }

        List<Map<String, Object>> redemptions = new ArrayList<>();
        for (PointRedeem r : pointsMapper.redemptions(userId)) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", r.getId());
            row.put("redeemCode", r.getRedeemCode());
            row.put("giftId", r.getGiftId());
            row.put("giftName", ko && notBlank(r.getGiftNameKo()) ? r.getGiftNameKo() : r.getGiftName());
            row.put("pointsCost", r.getPointsCost());
            row.put("status", r.getStatus());
            row.put("statusLabel", "CLAIMED".equals(r.getStatus())
                    ? (ko ? "수령 완료" : "已领取")
                    : (ko ? "촌위원회 수령 대기" : "待村部核销领取"));
            row.put("createdAt", Times.minute(r.getCreatedAt()));
            redemptions.add(row);
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("balance", balance);
        out.put("totalEarned", earned);
        out.put("totalRedeemed", redeemed);
        out.put("checkedInToday", checkedInToday);
        out.put("level", levelLabel(earned, ko));
        out.put("pickupLocation", ko ? "신원촌 당군민봉사센터 1층 포인트 마트" : "新源村党群服务中心一楼积分超市");
        out.put("rules", earnRules(ko));
        out.put("gifts", gifts);
        out.put("ledger", ledger);
        out.put("redemptions", redemptions);
        return out;
    }

    @Transactional
    public Map<String, Object> checkin(String userId) {
        boolean ko = LangContext.isKo();
        if (pointsMapper.countTodayByType(userId, "DAILY_CHECKIN") > 0) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    ko ? "오늘은 이미 출석 체크를 완료했습니다" : "今天已经签到过了，明天再来领积分吧");
        }
        insertLedgerRow(userId, 5, "DAILY_CHECKIN", "day_" + java.time.LocalDate.now(),
                "每日村务签到", "매일 마을 출석 체크");
        int balance = pointsMapper.balance(userId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("awarded", 5);
        out.put("balance", balance);
        out.put("checkedInToday", true);
        out.put("message", ko ? "출석 완료! +5 포인트가 적립되었습니다" : "签到成功！获赠 +5 村务积分");
        return out;
    }

    @Transactional
    public Map<String, Object> redeem(String userId, String giftId) {
        boolean ko = LangContext.isKo();
        if (giftId == null || giftId.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    ko ? "교환할 상품을 선택해 주세요" : "请选择要兑换的礼品");
        }
        PointGift gift = pointsMapper.giftById(giftId.trim());
        if (gift == null) {
            throw new BizException(ErrorCode.ITEM_NOT_FOUND,
                    ko ? "해당 상품을 찾을 수 없습니다" : "该礼品已下架或不存在");
        }
        int balance = pointsMapper.balance(userId);
        if (balance < gift.getPointsCost()) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    ko ? ("포인트가 부족합니다 (보유 " + balance + " / 필요 " + gift.getPointsCost() + ")")
                            : ("积分不足（当前 " + balance + " 分，需要 " + gift.getPointsCost() + " 分）"));
        }
        int updated = pointsMapper.decrementGiftStock(gift.getId());
        if (updated <= 0) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    ko ? "재고가 모두 소진되었습니다" : "该礼品库存已兑完，请换选其他物品");
        }

        String redeemId = "pr" + IdUtil.getSnowflakeNextIdStr();
        String code = "XY-" + IdUtil.fastSimpleUUID().substring(0, 6).toUpperCase(Locale.ROOT);
        PointRedeem redeem = new PointRedeem();
        redeem.setId(redeemId);
        redeem.setRedeemCode(code);
        redeem.setUserId(userId);
        redeem.setGiftId(gift.getId());
        redeem.setGiftName(gift.getName());
        redeem.setGiftNameKo(gift.getNameKo());
        redeem.setPointsCost(gift.getPointsCost());
        redeem.setStatus("PENDING");
        pointsMapper.insertRedeem(redeem);

        insertLedgerRow(userId, -gift.getPointsCost(), "GIFT_REDEEM", redeemId,
                "兑换礼品：" + gift.getName(),
                "상품 교환: " + (notBlank(gift.getNameKo()) ? gift.getNameKo() : gift.getName()));

        int nextBalance = pointsMapper.balance(userId);
        Map<String, Object> redeemView = new LinkedHashMap<>();
        redeemView.put("id", redeemId);
        redeemView.put("redeemCode", code);
        redeemView.put("giftId", gift.getId());
        redeemView.put("giftName", ko && notBlank(gift.getNameKo()) ? gift.getNameKo() : gift.getName());
        redeemView.put("pointsCost", gift.getPointsCost());
        redeemView.put("status", "PENDING");
        redeemView.put("statusLabel", ko ? "촌위원회 수령 대기" : "待村部核销领取");

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("redeem", redeemView);
        out.put("balance", nextBalance);
        out.put("message", ko
                ? ("교환 완료! 수령 코드 " + code + " 를 촌위원회 1층에서 보여 주세요")
                : ("兑换成功！请凭核销码 " + code + " 到村部一楼积分超市领取"));
        return out;
    }

    /**
     * 业务行为自动加分（幂等防刷 + 异常不阻断主流程）。
     * @return 实际加分数值（未加分返回 0）
     */
    public int awardQuietly(String userId, int points, String bizType, String bizId,
                            String title, String titleKo, int dailyLimit) {
        if (userId == null || userId.isBlank() || points <= 0) return 0;
        try {
            if (bizId != null && !bizId.isBlank()
                    && pointsMapper.countByBiz(userId, bizType, bizId) > 0) {
                return 0;
            }
            if (dailyLimit > 0 && pointsMapper.countTodayByType(userId, bizType) >= dailyLimit) {
                return 0;
            }
            insertLedgerRow(userId, points, bizType, bizId, title, titleKo);
            return points;
        } catch (Exception e) {
            log.warn("awardQuietly skipped userId={} type={} err={}", userId, bizType, e.getMessage());
            return 0;
        }
    }

    private void insertLedgerRow(String userId, int delta, String bizType, String bizId,
                                 String title, String titleKo) {
        PointLedger row = new PointLedger();
        row.setId("pl" + IdUtil.getSnowflakeNextIdStr());
        row.setUserId(userId);
        row.setDelta(delta);
        row.setBizType(bizType);
        row.setBizId(bizId);
        row.setTitle(title);
        row.setTitleKo(titleKo);
        pointsMapper.insertLedger(row);
    }

    private String levelLabel(int totalEarned, boolean ko) {
        if (totalEarned >= 100) return ko ? "문명 모범 가정" : "文明示范户";
        if (totalEarned >= 50) return ko ? "마을 적극 참여자" : "村务积极分子";
        return ko ? "열심 주민" : "热心村民";
    }

    private String categoryLabel(String cat, boolean ko) {
        if (!ko) return cat == null ? "日用品" : cat;
        return switch (cat == null ? "" : cat) {
            case "环保用品" -> "친환경 용품";
            case "家纺" -> "생활 섬유";
            case "实用工具" -> "생활 도구";
            case "粮油" -> "식료품";
            default -> "생필품";
        };
    }

    private List<Map<String, Object>> earnRules(boolean ko) {
        return List.of(
                Map.of("code", "checkin", "title", ko ? "매일 출석 체크" : "每日村务签到", "points", "+5", "route", ""),
                Map.of("code", "tea", "title", ko ? "온라인 간담회 신청" : "报名线上奶茶会", "points", "+15", "route", "/pages/service/index?tab=tea"),
                Map.of("code", "request", "title", ko ? "마을 민원·건의 제출" : "提交村务诉求建言", "points", "+10", "route", "/pages/request/appeal/index"),
                Map.of("code", "rate", "title", ko ? "민원 처리 평가" : "完成办件/诉求评价", "points", "+5", "route", "/pages/request/list"),
                Map.of("code", "share", "title", ko ? "정책 안내 공유 (일 3회)" : "转发政策告知卡（每日限3次）", "points", "+3", "route", "/pages/article/list")
        );
    }

    private boolean notBlank(String s) {
        return s != null && !s.isBlank();
    }
}
