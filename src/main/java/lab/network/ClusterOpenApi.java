package lab.network;

import io.swagger.v3.oas.models.media.StringSchema;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
class ClusterOpenApi {
    @Bean
    OpenApiCustomizer networkAlgorithmOptions(ClusterCoordinator cluster) {
        return api -> {
            var run = api.getPaths().get("/api/cluster/runs");
            if (run == null || run.getPost() == null) {
                return;
            }
            run.getPost().getParameters().stream()
                    .filter(parameter -> parameter.getName().equals("method"))
                    .findFirst().ifPresent(parameter -> parameter.setSchema(
                            new StringSchema()._enum(cluster.networkMethods())._default("push-fanout")));
        };
    }
}
