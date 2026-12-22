import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.data.redis.autoconfigure.DataRedisAutoConfiguration;
import org.springframework.boot.data.redis.autoconfigure.DataRedisReactiveAutoConfiguration;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Duration;

/** 使用网关构建产物中的依赖，整个切换过程复用同一个 Spring 上下文。 */
@Configuration(proxyBeanMethods = false)
@Import({DataRedisAutoConfiguration.class, DataRedisReactiveAutoConfiguration.class})
public class RedisSentinelProbe {

    public static void main(String[] args) throws InterruptedException {
        try (var context = new SpringApplicationBuilder(RedisSentinelProbe.class).
                web(WebApplicationType.NONE).run(args)) {
            var sync = context.getBean(StringRedisTemplate.class).opsForValue();
            var reactive = context.getBean(ReactiveStringRedisTemplate.class).opsForValue();
            var timeout = Duration.ofSeconds(3);
            for (int i = 1; i <= 600; i++) {
                try {
                    String value = Integer.toString(i);
                    sync.set("probe:sync", value);
                    if (!value.equals(reactive.get("probe:sync").block(timeout))) {
                        throw new AssertionError("Reactive read mismatch");
                    }
                    reactive.set("probe:reactive", value).block(timeout);
                    if (!value.equals(sync.get("probe:reactive"))) {
                        throw new AssertionError("Sync read mismatch");
                    }
                    System.out.println("PROBE_OK " + value);
                } catch (RuntimeException unavailable) {
                    System.out.println("PROBE_RETRY " + unavailable.getClass().getSimpleName());
                }
                Thread.sleep(250);
            }
        }
    }
}
