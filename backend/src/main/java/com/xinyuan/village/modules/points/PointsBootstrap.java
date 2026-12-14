package com.xinyuan.village.modules.points;

import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 模块五表结构平滑兼容初始化：若目标库尚未手工执行迁移 SQL，启动时自动补建表与默认礼品（幂等）。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PointsBootstrap {

    private final JdbcTemplate jdbcTemplate;

    @PostConstruct
    public void ensureTables() {
        try {
            jdbcTemplate.execute("""
                    CREATE TABLE IF NOT EXISTS biz_tea_signup (
                      id         VARCHAR(32) NOT NULL,
                      meeting_id VARCHAR(16) NOT NULL,
                      user_id    VARCHAR(32) NOT NULL,
                      user_name  VARCHAR(64) DEFAULT NULL,
                      phone      VARCHAR(20) DEFAULT NULL,
                      created_at DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
                      PRIMARY KEY (id),
                      UNIQUE KEY uk_meeting_user (meeting_id, user_id),
                      KEY idx_user (user_id, created_at)
                    ) ENGINE=InnoDB COMMENT='线上奶茶会报名记录'
                    """);

            jdbcTemplate.execute("""
                    CREATE TABLE IF NOT EXISTS biz_point_ledger (
                      id         VARCHAR(32)  NOT NULL,
                      user_id    VARCHAR(32)  NOT NULL,
                      delta      INT          NOT NULL,
                      biz_type   VARCHAR(32)  NOT NULL,
                      biz_id     VARCHAR(64)  DEFAULT NULL,
                      title      VARCHAR(128) NOT NULL,
                      title_ko   VARCHAR(128) DEFAULT NULL,
                      created_at DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
                      PRIMARY KEY (id),
                      KEY idx_user_time (user_id, created_at),
                      KEY idx_user_biz (user_id, biz_type, created_at)
                    ) ENGINE=InnoDB COMMENT='村务治理积分流水'
                    """);

            jdbcTemplate.execute("""
                    CREATE TABLE IF NOT EXISTS biz_point_gift (
                      id             VARCHAR(16)  NOT NULL,
                      name           VARCHAR(64)  NOT NULL,
                      name_ko        VARCHAR(64)  DEFAULT NULL,
                      desc_text      VARCHAR(160) DEFAULT NULL,
                      desc_ko        VARCHAR(160) DEFAULT NULL,
                      category       VARCHAR(32)  DEFAULT '日用品',
                      points_cost    INT          NOT NULL,
                      stock          INT          NOT NULL DEFAULT 20,
                      redeemed_count INT          NOT NULL DEFAULT 0,
                      icon           VARCHAR(8)   DEFAULT '🎁',
                      tint           VARCHAR(16)  DEFAULT '#FFF3EE',
                      sort           INT          NOT NULL DEFAULT 0,
                      status         TINYINT      NOT NULL DEFAULT 1,
                      PRIMARY KEY (id)
                    ) ENGINE=InnoDB COMMENT='村务积分超市礼品'
                    """);

            jdbcTemplate.execute("""
                    CREATE TABLE IF NOT EXISTS biz_point_redeem (
                      id           VARCHAR(32) NOT NULL,
                      redeem_code  VARCHAR(24) NOT NULL,
                      user_id      VARCHAR(32) NOT NULL,
                      gift_id      VARCHAR(16) NOT NULL,
                      gift_name    VARCHAR(64) NOT NULL,
                      gift_name_ko VARCHAR(64) DEFAULT NULL,
                      points_cost  INT         NOT NULL,
                      status       VARCHAR(16) NOT NULL DEFAULT 'PENDING',
                      created_at   DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
                      PRIMARY KEY (id),
                      UNIQUE KEY uk_redeem_code (redeem_code),
                      KEY idx_user_time (user_id, created_at)
                    ) ENGINE=InnoDB COMMENT='积分兑换核销单'
                    """);

            jdbcTemplate.execute("""
                    INSERT IGNORE INTO biz_point_gift
                      (id, name, name_ko, desc_text, desc_ko, category, points_cost, stock, redeemed_count, icon, tint, sort, status)
                    VALUES
                      ('g1', '品牌抽纸（3 包装）', '미용 티슈 (3팩)', '村部积分超市常备家庭日用装', '마을 포인트 마트 가정용 생필품', '日用品', 20, 40, 8, '🧻', '#FFF5EE', 1, 1),
                      ('g2', '无纺布环保购物袋', '친환경 장바구니', '加厚耐用，赶集买菜更省心', '튼튼한 다회용 장바구니', '环保用品', 15, 50, 12, '🛍️', '#EEF7F1', 2, 1),
                      ('g3', '家用洗衣液（2kg）', '세탁세제 (2kg)', '温和洁净不伤手，村委定点领取', '순한 가정용 세탁세제, 촌위원회 수령', '日用品', 45, 25, 6, '🧴', '#EEF3FB', 3, 1),
                      ('g4', '纯棉毛巾礼盒（2 条）', '순면 수건 세트 (2장)', '柔软吸水，适合家庭日常使用', '부드러운 순면 수건 2매 세트', '家纺', 35, 30, 5, '🧺', '#FDF2F2', 4, 1),
                      ('g5', '强光充电手电筒', '충전식 LED 손전등', '村里夜间出行、停电应急必备', '야간 외출 및 비상용 충전 손전등', '实用工具', 60, 18, 4, '🔦', '#FFF8E8', 5, 1),
                      ('g6', '东北压榨大豆油（1.8L）', '동북 압착 대두유 (1.8L)', '本地农家粮油，文明示范户热门兑换', '현지 농가 식용유, 인기 교환 품목', '粮油', 90, 15, 3, '🫗', '#FFF4E6', 6, 1)
                    """);

            jdbcTemplate.execute("""
                    INSERT IGNORE INTO biz_point_ledger (id, user_id, delta, biz_type, biz_id, title, title_ko) VALUES
                      ('pl_seed_u1001_1', 'u1001', 40, 'WELCOME', 'init_2026', '2026 年度文明示范户基础积分', '2026년 문명 모범 가정 기본 포인트'),
                      ('pl_seed_u1001_2', 'u1001', 20, 'REQUEST_SUBMIT', 'rq_seed_1', '热心反映村务诉求奖励', '마을 민원·건의 적극 참여 보상'),
                      ('pl_seed_u1002_1', 'u1002', 50, 'WELCOME', 'init_2026', '2026 年度网格志愿服务基础积分', '2026년 그리드 봉사 기본 포인트')
                    """);
            log.info("Points & tea signup tables verified");
        } catch (Exception e) {
            log.warn("PointsBootstrap ensureTables warning: {}", e.getMessage());
        }
    }
}
