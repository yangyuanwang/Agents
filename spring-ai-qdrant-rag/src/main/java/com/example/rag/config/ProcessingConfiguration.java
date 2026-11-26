package com.example.rag.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * 处理链路配置绑定。调度开关复用 {@link FileStorageConfiguration} 上的 {@code @EnableScheduling}。
 */
@Configuration
@EnableConfigurationProperties(ProcessingProperties.class)
public class ProcessingConfiguration { }
