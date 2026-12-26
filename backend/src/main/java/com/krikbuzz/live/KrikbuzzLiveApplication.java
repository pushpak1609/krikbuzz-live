package com.krikbuzz.live;

import java.util.TimeZone;

import com.krikbuzz.live.ai.AppAiProperties;
import com.krikbuzz.live.match.AppSimulatorProperties;
import com.krikbuzz.live.push.AppPushProperties;
import com.krikbuzz.live.redis.AppRedisProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

@SpringBootApplication
@EnableConfigurationProperties({AppSimulatorProperties.class, AppAiProperties.class, AppPushProperties.class, AppRedisProperties.class})
public class KrikbuzzLiveApplication {

    public static void main(String[] args) {
        // Use UTC so JDBC does not send legacy OS timezone aliases (e.g. Asia/Calcutta) rejected by Postgres 17.
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
        SpringApplication.run(KrikbuzzLiveApplication.class, args);
    }
}
