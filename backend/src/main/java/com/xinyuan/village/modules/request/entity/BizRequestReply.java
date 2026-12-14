package com.xinyuan.village.modules.request.entity;

import lombok.Data;


@Data
public class BizRequestReply {
    private Long id;
    private String requestId;
    private String timeText;
    private String operator;
    private String content;
    private String images;
    private Integer sort;
}