package lab;

import java.io.IOException;

import org.springframework.boot.Banner;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.annotation.FullyQualifiedAnnotationBeanNameGenerator;

import lab.simulation.ExperimentCommand;

@SpringBootApplication(proxyBeanMethods = false)
public final class Main {
    public static void main(String[] args) throws IOException {
        var application = new SpringApplicationBuilder(Main.class)
                .beanNameGenerator(FullyQualifiedAnnotationBeanNameGenerator.INSTANCE)
                .bannerMode(Banner.Mode.OFF)
                .logStartupInfo(false);
        if (args.length == 1 && args[0].equals("--serve")) {
            application.web(WebApplicationType.SERVLET)
                    .properties("spring.web.resources.static-locations=classpath:/static/,file:./results/",
                            "spring.mvc.problemdetails.enabled=true",
                            "springdoc.paths-to-match=/api/cluster,/api/cluster/**")
                    .run();
            return;
        }

        int exitCode;
        try (var context = application.web(WebApplicationType.NONE).run()) {
            exitCode = context.getBean(ExperimentCommand.class).execute(args);
        }
        if (exitCode != 0) {
            System.exit(exitCode);
        }
    }
}
