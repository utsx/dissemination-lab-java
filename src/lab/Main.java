package lab;

import java.io.IOException;

import org.springframework.boot.Banner;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.annotation.FullyQualifiedAnnotationBeanNameGenerator;

@SpringBootApplication(proxyBeanMethods = false)
public final class Main {
    public static void main(String[] args) throws IOException {
        int exitCode;
        try (var context = new SpringApplicationBuilder(Main.class)
                .web(WebApplicationType.NONE)
                .beanNameGenerator(FullyQualifiedAnnotationBeanNameGenerator.INSTANCE)
                .bannerMode(Banner.Mode.OFF)
                .logStartupInfo(false)
                .run()) {
            exitCode = context.getBean(ExperimentCommand.class).execute(args);
        }
        if (exitCode != 0) {
            System.exit(exitCode);
        }
    }
}
