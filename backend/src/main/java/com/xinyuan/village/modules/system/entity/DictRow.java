package com.xinyuan.village.modules.system.entity;

import lombok.Data;


@Data
public class DictRow {
    private String dictType;
    private String dictValue;
    private String dictLabel;
    private Integer sort;
}
