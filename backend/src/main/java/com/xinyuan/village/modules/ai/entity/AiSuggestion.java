package com.xinyuan.village.modules.ai.entity;

import lombok.Data;


@Data
public class AiSuggestion {
    private String id;
    private String text;
    private String icon;
    private Integer sort;
}
