package com.sparrow.sensitivefilter.start;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * 本地启动与端到端测试工程。
 *
 * <p>该模块 {@code maven.install.skip = true} / {@code maven.deploy.skip = true}：
 * 它只用于本地起服务、跑端到端验证，不进本地仓库、不发布，也不允许被其它工程依赖 ——
 * 一旦被依赖，就会出现"以为在跑自己那份代码"的错觉。
 */
@SpringBootApplication
public class SensitiveFilterStartApplication {

    public static void main(String[] args) {
        SpringApplication.run(SensitiveFilterStartApplication.class, args);
    }
}
