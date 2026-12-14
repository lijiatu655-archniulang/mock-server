package com.xinyuan.village.modules.request.entity;

import lombok.Data;


@Data
public class BizRequestLog {
    private Long id;
    private String requestId;
    private String status;
    private String label;
    private String timeText;
    private String operator;
    private String note;
    private Integer sort;
}
