package com.hp.springaiproject.config;

import jakarta.persistence.Index;
import jakarta.persistence.Table;

/**
 * @Author 123
 * @Description
 * @Date 2026/12/24 12:29
 * @Version 1.0
 */
@Table(
        name = "dws_111",
        indexes =
                {
                        @Index(name = "idx_111",columnList = "")
                }
)

public class DemoConfig {
}
