package com.xinyuan.village.modules.gov.entity;

import lombok.Data;


@Data
public class GovApplyLog {
    private Long id;
    private String applyId;
    private String status;
    private String label;
    private String timeText;
    private String operator;
    private String note;
    private Integer sort;
}
