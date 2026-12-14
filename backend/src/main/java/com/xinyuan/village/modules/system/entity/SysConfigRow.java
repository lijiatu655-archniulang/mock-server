package com.xinyuan.village.modules.system.entity;

import lombok.Data;


@Data
public class SysConfigRow {
    private String configKey;
    private String configValue;
    private String configGroup;
}
