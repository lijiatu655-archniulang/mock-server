package com.xinyuan.village.modules.points.entity;

import lombok.Data;
import java.time.LocalDateTime;

@Data
public class PointLedger {
    private String id;
    private String userId;
    private Integer delta;
    private String bizType;
    private String bizId;
    private String title;
    private String titleKo;
    private LocalDateTime createdAt;
}
