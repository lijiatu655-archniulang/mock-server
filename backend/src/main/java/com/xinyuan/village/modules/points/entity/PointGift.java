package com.xinyuan.village.modules.points.entity;

import lombok.Data;

@Data
public class PointGift {
    private String id;
    private String name;
    private String nameKo;
    private String descText;
    private String descKo;
    private String category;
    private Integer pointsCost;
    private Integer stock;
    private Integer redeemedCount;
    private String icon;
    private String tint;
    private Integer sort;
    private Integer status;
}
