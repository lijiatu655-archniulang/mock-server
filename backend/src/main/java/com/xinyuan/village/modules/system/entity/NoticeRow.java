package com.xinyuan.village.modules.system.entity;

import lombok.Data;


@Data
public class NoticeRow {
    private String id;
    private String text;
    private String type;
    private String articleId;
    private String images;
    private Integer status;
}