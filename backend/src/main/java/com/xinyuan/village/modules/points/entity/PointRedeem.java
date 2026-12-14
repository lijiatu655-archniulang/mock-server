package com.xinyuan.village.modules.points.entity;

import lombok.Data;
import java.time.LocalDateTime;

@Data
public class PointRedeem {
    private String id;
    private String redeemCode;
    private String userId;
    private String giftId;
    private String giftName;
    private String giftNameKo;
    private Integer pointsCost;
    private String status;
    private LocalDateTime createdAt;
}
