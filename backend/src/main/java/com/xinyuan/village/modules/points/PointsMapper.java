package com.xinyuan.village.modules.points;

import com.xinyuan.village.modules.points.entity.PointGift;
import com.xinyuan.village.modules.points.entity.PointLedger;
import com.xinyuan.village.modules.points.entity.PointRedeem;
import org.apache.ibatis.annotations.*;

import java.util.List;

@Mapper
public interface PointsMapper {

    @Select("SELECT COALESCE(SUM(delta), 0) FROM biz_point_ledger WHERE user_id = #{userId}")
    int balance(String userId);

    @Select("SELECT COALESCE(SUM(delta), 0) FROM biz_point_ledger WHERE user_id = #{userId} AND delta > 0")
    int totalEarned(String userId);

    @Select("SELECT COALESCE(SUM(-delta), 0) FROM biz_point_ledger WHERE user_id = #{userId} AND delta < 0")
    int totalRedeemed(String userId);

    @Select("SELECT COUNT(*) FROM biz_point_ledger WHERE user_id = #{userId} AND biz_type = #{bizType} AND DATE(created_at) = CURDATE()")
    int countTodayByType(@Param("userId") String userId, @Param("bizType") String bizType);

    @Select("SELECT COUNT(*) FROM biz_point_ledger WHERE user_id = #{userId} AND biz_type = #{bizType} AND biz_id = #{bizId}")
    int countByBiz(@Param("userId") String userId, @Param("bizType") String bizType, @Param("bizId") String bizId);

    @Select("SELECT * FROM biz_point_ledger WHERE user_id = #{userId} ORDER BY created_at DESC, id DESC LIMIT 30")
    List<PointLedger> recentLedger(String userId);

    @Insert("INSERT INTO biz_point_ledger (id, user_id, delta, biz_type, biz_id, title, title_ko) " +
            "VALUES (#{id}, #{userId}, #{delta}, #{bizType}, #{bizId}, #{title}, #{titleKo})")
    void insertLedger(PointLedger row);

    @Select("SELECT * FROM biz_point_gift WHERE status = 1 ORDER BY sort, id")
    List<PointGift> gifts();

    @Select("SELECT * FROM biz_point_gift WHERE id = #{id} AND status = 1")
    PointGift giftById(String id);

    @Update("UPDATE biz_point_gift SET stock = stock - 1, redeemed_count = redeemed_count + 1 WHERE id = #{id} AND stock > 0")
    int decrementGiftStock(String id);

    @Insert("INSERT INTO biz_point_redeem (id, redeem_code, user_id, gift_id, gift_name, gift_name_ko, points_cost, status) " +
            "VALUES (#{id}, #{redeemCode}, #{userId}, #{giftId}, #{giftName}, #{giftNameKo}, #{pointsCost}, #{status})")
    void insertRedeem(PointRedeem row);

    @Select("SELECT * FROM biz_point_redeem WHERE user_id = #{userId} ORDER BY created_at DESC, id DESC LIMIT 20")
    List<PointRedeem> redemptions(String userId);
}
