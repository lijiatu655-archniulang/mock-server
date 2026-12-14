package com.xinyuan.village.modules.service;

import cn.hutool.core.util.IdUtil;
import com.xinyuan.village.common.api.Result;
import com.xinyuan.village.common.enums.ErrorCode;
import com.xinyuan.village.common.exception.BizException;
import com.xinyuan.village.common.i18n.I18nService;
import com.xinyuan.village.common.i18n.LangContext;
import com.xinyuan.village.common.util.Json;
import com.xinyuan.village.common.web.LoginRequired;
import com.xinyuan.village.common.web.UserContext;
import com.xinyuan.village.modules.points.PointsService;
import com.xinyuan.village.modules.service.entity.DirectoryItem;
import com.xinyuan.village.modules.service.entity.JobItem;
import com.xinyuan.village.modules.service.entity.TeaMeeting;
import com.xinyuan.village.modules.user.UserMapper;
import com.xinyuan.village.modules.user.entity.User;
import lombok.RequiredArgsConstructor;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.util.*;

@RestController
@RequestMapping("/api/v1")
@RequiredArgsConstructor
public class ServiceController {

    private final ServiceMapper serviceMapper;
    private final I18nService i18n;
    private final UserMapper userMapper;
    private final PointsService pointsService;

    @GetMapping("/directory")
    public Result<Map<String, Object>> directory() {
        List<Map<String, Object>> list = new ArrayList<>();
        List<String> categories = new ArrayList<>();
        for (DirectoryItem d : serviceMapper.directory()) {
            if (!categories.contains(d.getCategory())) categories.add(d.getCategory());
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", d.getId());
            m.put("category", d.getCategory());
            m.put("name", d.getName());
            m.put("desc", d.getDescText());
            m.put("phone", d.getPhone());
            m.put("phoneDisplay", d.getPhoneDisplay());
            m.put("hours", d.getHours());
            m.put("icon", d.getIcon());
            m.put("color", d.getColor());
            m.put("tint", d.getTint());
            i18n.attach(m, "directory", d.getId(), "name", "desc", "hours");
            list.add(m);
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("list", list);
        m.put("categories", categories);
        return Result.ok(m);
    }

    @GetMapping("/jobs")
    public Result<Map<String, Object>> jobs() {
        List<Map<String, Object>> list = new ArrayList<>();
        for (JobItem j : serviceMapper.jobs()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", j.getId());
            m.put("title", j.getTitle());
            m.put("company", j.getCompany());
            m.put("salary", j.getSalary());
            m.put("count", j.getCountNum());
            m.put("location", j.getLocation());
            m.put("tags", Json.parse(j.getTags()));
            m.put("desc", j.getDescText());
            m.put("contact", j.getContact());
            m.put("contactDisplay", j.getContactDisplay());
            m.put("publishedAt", j.getPublishedAt());
            m.put("deadline", j.getDeadline());
            i18n.attach(m, "job", j.getId(), "title", "company", "location", "desc");
            list.add(m);
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("list", list);
        m.put("total", list.size());
        return Result.ok(m);
    }

    @GetMapping("/tea-meetings")
    public Result<Map<String, Object>> teaMeetings() {
        String userId = UserContext.get() == null ? null : UserContext.get().getUserId();
        Set<String> signedIds = new HashSet<>();
        if (userId != null) {
            try {
                signedIds.addAll(serviceMapper.signedMeetingIds(userId));
            } catch (Exception ignored) {
            }
        }
        List<Map<String, Object>> list = new ArrayList<>();
        for (TeaMeeting t : serviceMapper.teaMeetings()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", t.getId());
            m.put("title", t.getTitle());
            m.put("date", t.getMeetDate());
            m.put("location", t.getLocation());
            m.put("status", t.getStatus());
            m.put("joined", t.getJoined());
            m.put("total", t.getTotal());
            m.put("signed", signedIds.contains(t.getId()));
            m.put("host", t.getHost());
            m.put("summary", t.getSummary());
            m.put("agenda", Json.parse(t.getAgenda()));
            i18n.attach(m, "tea", t.getId(), "title", "location", "host", "summary");
            list.add(m);
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("list", list);
        m.put("total", list.size());
        return Result.ok(m);
    }

    @LoginRequired
    @Transactional
    @PostMapping("/tea-meetings/{id}/signup")
    public Result<Map<String, Object>> signupTeaMeeting(@PathVariable String id) {
        boolean ko = LangContext.isKo();
        String userId = UserContext.requireUserId();
        TeaMeeting t = serviceMapper.teaMeetingById(id);
        if (t == null) {
            throw new BizException(ErrorCode.ITEM_NOT_FOUND, ko ? "해당 간담회를 찾을 수 없습니다" : "该场线上奶茶会不存在");
        }
        if (!"报名中".equals(t.getStatus())) {
            throw new BizException(ErrorCode.PARAM_INVALID, ko ? "모집이 마감된 간담회입니다" : "该场奶茶会报名已结束");
        }
        if (serviceMapper.countTeaSignup(id, userId) > 0) {
            throw new BizException(ErrorCode.PARAM_INVALID, ko ? "이미 신청하셨습니다" : "您已报名该场奶茶会");
        }
        int updated = serviceMapper.incrementTeaJoined(id);
        if (updated <= 0) {
            throw new BizException(ErrorCode.PARAM_INVALID, ko ? "정원이 모두 찼습니다" : "报名人数已满");
        }
        User user = userMapper.findById(userId);
        serviceMapper.insertTeaSignup(
                "ts" + IdUtil.getSnowflakeNextIdStr(),
                id,
                userId,
                user == null ? "村民" : user.getName(),
                user == null ? "" : (user.getPhone() == null ? "" : user.getPhone()));

        int pts = pointsService.awardQuietly(
                userId, 15, "TEA_SIGNUP", id,
                "报名线上奶茶会：" + t.getTitle(),
                "온라인 간담회 신청 참여",
                0);
        TeaMeeting fresh = serviceMapper.teaMeetingById(id);
        int joined = fresh == null ? (t.getJoined() + 1) : fresh.getJoined();
        int total = fresh == null ? t.getTotal() : fresh.getTotal();

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", id);
        out.put("joined", joined);
        out.put("total", total);
        out.put("signed", true);
        out.put("pointsAwarded", pts);
        out.put("message", pts > 0
                ? (ko ? ("신청 완료! +" + pts + " 마을 포인트 적립") : ("报名成功，获赠 +" + pts + " 村务积分"))
                : (ko ? "신청이 완료되었습니다" : "报名成功，记得按时参加"));
        return Result.ok(out);
    }

    @LoginRequired
    @Transactional
    @DeleteMapping("/tea-meetings/{id}/signup")
    public Result<Map<String, Object>> cancelTeaSignup(@PathVariable String id) {
        boolean ko = LangContext.isKo();
        String userId = UserContext.requireUserId();
        int deleted = serviceMapper.deleteTeaSignup(id, userId);
        if (deleted > 0) {
            serviceMapper.decrementTeaJoined(id);
        }
        TeaMeeting fresh = serviceMapper.teaMeetingById(id);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", id);
        out.put("signed", false);
        out.put("joined", fresh == null ? 0 : fresh.getJoined());
        out.put("total", fresh == null ? 0 : fresh.getTotal());
        out.put("message", ko ? "신청이 취소되었습니다" : "已取消报名");
        return Result.ok(out);
    }
}