package com.sia.analyzer.scan;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.core.io.FileSystemResource;

/** A scanned service's application.yml, with ${...} placeholders resolved from the file only. */
class ServiceConfig {

    /** Matches the innermost placeholder, so nested defaults resolve from the inside out. */
    private static final Pattern PLACEHOLDER = Pattern.compile("\\$\\{([^${}:]+)(?::([^${}]*))?}");

    private final Properties properties;

    private ServiceConfig(Properties properties) {
        this.properties = properties;
    }

    static ServiceConfig load(Path serviceDir) {
        Path yaml = serviceDir.resolve("src/main/resources/application.yml");
        if (!Files.exists(yaml)) {
            return new ServiceConfig(new Properties());
        }
        YamlPropertiesFactoryBean factory = new YamlPropertiesFactoryBean();
        factory.setResources(new FileSystemResource(yaml));
        return new ServiceConfig(factory.getObject());
    }

    Optional<String> get(String key) {
        return Optional.ofNullable(properties.getProperty(key)).flatMap(this::resolve);
    }

    /** Empty when a placeholder has neither a configured value nor a default. */
    Optional<String> resolve(String value) {
        String result = value;
        for (int depth = 0; depth < 20; depth++) {
            Matcher matcher = PLACEHOLDER.matcher(result);
            if (!matcher.find()) {
                return Optional.of(result);
            }
            String replacement = properties.getProperty(matcher.group(1), matcher.group(2));
            if (replacement == null) {
                return Optional.empty();
            }
            result = result.substring(0, matcher.start()) + replacement + result.substring(matcher.end());
        }
        return Optional.empty();
    }
}
